import { hmacSha256Hex, redactSecrets, safeEqualHex, safeEqualSecret, sha256Hex } from '../config.mjs';
import { ServiceError } from './contactVerificationService.mjs';

const STATE_RANK = {
  ALERT_FAILED: 0,
  FAILED: 0,
  ALERT_PENDING: 1,
  ALERT_ACCEPTED: 2,
  ALERT_SENT: 3,
  ALERT_DELIVERED: 4,
};

/**
 * Endpoint/serviço para webhooks do WhatsApp Cloud API (Meta):
 * - Valida desafio GET (`hub.verify_token`);
 * - Exige `X-Hub-Signature-256: sha256=...` válido com `WHATSAPP_APP_SECRET`;
 * - Aplica proteção contra replay (janela temporal) e deduplicação persistente (`webhookEvents`);
 * - Atualiza exclusivamente a entrega individual correspondente e recalcula o estado da sessão.
 */
export class WhatsAppWebhookService {
  constructor({ storage, notificationQueue, config }) {
    this.storage = storage;
    this.notificationQueue = notificationQueue;
    this.config = config;
  }

  verifyChallenge(query) {
    const mode = String(query?.['hub.mode'] || '');
    const token = String(query?.['hub.verify_token'] || '');
    const challenge = String(query?.['hub.challenge'] || '');
    const expected = this.config.whatsapp?.webhookVerifyToken || '';

    if (mode !== 'subscribe' || !expected || !safeEqualSecret(token, expected)) {
      throw new ServiceError(403, 'WEBHOOK_VERIFY_FAILED', 'Token de verificação do webhook inválido');
    }
    if (!/^[A-Za-z0-9._-]{1,128}$/.test(challenge)) {
      throw new ServiceError(400, 'INVALID_WEBHOOK_CHALLENGE', 'Parâmetro hub.challenge inválido');
    }
    return challenge;
  }

  _verifySignature(rawBodyBuffer, signatureHeader) {
    const appSecret = this.config.whatsapp?.appSecret || '';
    if (!appSecret) {
      throw new ServiceError(503, 'WEBHOOK_SECRET_NOT_CONFIGURED', 'WHATSAPP_APP_SECRET não configurado no servidor');
    }
    const header = String(signatureHeader || '').trim();
    if (!header.startsWith('sha256=')) {
      throw new ServiceError(401, 'MISSING_SIGNATURE', 'Cabeçalho X-Hub-Signature-256 ausente ou malformado');
    }
    const providedHex = header.slice('sha256='.length).trim();
    const expectedHex = hmacSha256Hex(appSecret, rawBodyBuffer);
    if (!safeEqualHex(providedHex, expectedHex)) {
      throw new ServiceError(401, 'INVALID_SIGNATURE', 'Assinatura HMAC do webhook inválida');
    }
  }

  async handleWebhookPost({ rawBodyBuffer, signatureHeader, nowMs = Date.now() }) {
    const rawBuf = Buffer.isBuffer(rawBodyBuffer) ? rawBodyBuffer : Buffer.from(String(rawBodyBuffer || ''), 'utf8');
    this._verifySignature(rawBuf, signatureHeader);

    let payload;
    try {
      payload = JSON.parse(rawBuf.toString('utf8'));
    } catch (_) {
      throw new ServiceError(400, 'INVALID_WEBHOOK_JSON', 'Payload JSON inválido no webhook');
    }

    const entries = Array.isArray(payload?.entry) ? payload.entry : [];
    const results = [];
    const touchedEmergencies = new Set();

    for (const entry of entries) {
      const changes = Array.isArray(entry?.changes) ? entry.changes : [];
      for (const change of changes) {
        const statuses = Array.isArray(change?.value?.statuses) ? change.value.statuses : [];
        for (const statusItem of statuses) {
          const outcome = await this._processSingleStatusEvent(statusItem, nowMs);
          results.push(outcome);
          if (outcome.emergencyId) {
            touchedEmergencies.add(outcome.emergencyId);
          }
        }
      }
    }

    for (const emergencyId of touchedEmergencies) {
      await this.notificationQueue.syncSessionAggregateAlertState(emergencyId, nowMs);
    }

    return {
      accepted: true,
      processedCount: results.length,
      results,
    };
  }

  async _processSingleStatusEvent(statusItem, nowMs) {
    const wamid = String(statusItem?.id || '').trim();
    const rawStatus = String(statusItem?.status || '').trim().toLowerCase();
    const rawTimestampSec = Number.parseInt(String(statusItem?.timestamp ?? ''), 10);

    if (!wamid || !rawStatus) {
      return { applied: false, reason: 'MISSING_FIELDS' };
    }
    if (!Number.isFinite(rawTimestampSec) || rawTimestampSec <= 0) {
      throw new ServiceError(400, 'INVALID_WEBHOOK_TIMESTAMP', 'Timestamp do evento webhook inválido');
    }

    const ageSec = Math.abs(Math.floor(nowMs / 1000) - rawTimestampSec);
    if (ageSec > this.config.webhookMaxAgeSeconds) {
      throw new ServiceError(400, 'WEBHOOK_REPLAY_WINDOW_EXCEEDED', 'Evento de webhook fora da janela temporal permitida');
    }

    const dedupId = sha256Hex(`${wamid}:${rawStatus}:${rawTimestampSec}`);
    const sanitizedErr = Array.isArray(statusItem?.errors) && statusItem.errors.length > 0
      ? redactSecrets(`${statusItem.errors[0].code || 'ERR'}: ${statusItem.errors[0].title || statusItem.errors[0].message || ''}`).slice(0, 180)
      : null;

    return this.storage.runTransaction(async (tx) => {
      const alreadySeen = await tx.getWebhookEvent(dedupId);
      if (alreadySeen) {
        return {
          applied: false,
          duplicate: true,
          providerMessageId: wamid,
          status: rawStatus,
        };
      }

      const task = await tx.findNotificationTaskByProviderMessageId(wamid);
      if (!task) {
        await tx.saveWebhookEvent(dedupId, {
          dedupId,
          providerMessageId: wamid,
          status: rawStatus,
          eventTimestampSec: rawTimestampSec,
          receivedAtMs: nowMs,
          matchedTaskId: null,
        });
        return {
          applied: false,
          reason: 'UNKNOWN_MESSAGE_ID',
          providerMessageId: wamid,
        };
      }

      const freshTask = (await tx.getNotificationTask(task.taskId)) || task;
      const nextPatch = {
        ...freshTask,
        updatedAtMs: nowMs,
      };

      const currentRank = STATE_RANK[freshTask.alertState] ?? 1;
      if (rawStatus === 'sent' && currentRank < STATE_RANK.ALERT_SENT) {
        nextPatch.alertState = 'ALERT_SENT';
        nextPatch.sentAtMs = rawTimestampSec * 1000;
      } else if (rawStatus === 'delivered' && currentRank < STATE_RANK.ALERT_DELIVERED) {
        nextPatch.alertState = 'ALERT_DELIVERED';
        nextPatch.deliveredAtMs = rawTimestampSec * 1000;
      } else if (rawStatus === 'read') {
        // Preserva distinção entre entrega (ALERT_DELIVERED) e leitura, sem sobrescrever nem confundir os estados
        nextPatch.readAtMs = rawTimestampSec * 1000;
      } else if (rawStatus === 'failed' && freshTask.alertState !== 'ALERT_DELIVERED') {
        nextPatch.alertState = 'ALERT_FAILED';
        nextPatch.queueState = 'FAILED_FINAL';
        nextPatch.lastErrorCode = statusItem?.errors?.[0]?.code ? String(statusItem.errors[0].code) : 'WEBHOOK_FAILED';
        nextPatch.lastErrorMessage = sanitizedErr || 'Falha reportada pelo provedor WhatsApp';
      }

      await tx.saveNotificationTask(freshTask.taskId, nextPatch);
      await tx.saveWebhookEvent(dedupId, {
        dedupId,
        providerMessageId: wamid,
        status: rawStatus,
        eventTimestampSec: rawTimestampSec,
        receivedAtMs: nowMs,
        matchedTaskId: freshTask.taskId,
        emergencyId: freshTask.emergencyId,
      });

      return {
        applied: true,
        duplicate: false,
        taskId: freshTask.taskId,
        emergencyId: freshTask.emergencyId,
        providerMessageId: wamid,
        status: rawStatus,
      };
    });
  }
}
