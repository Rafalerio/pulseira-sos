import { hmacSha256Hex, redactSecrets, safeEqualHex, sha256Hex } from '../config.mjs';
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
 * Serviço autenticado de webhook de entrega de e-mail (ex.: Resend / Brevo).
 * - Exige assinatura HMAC-SHA256 (`X-Email-Signature-256: sha256=...`) com `EMAIL_WEBHOOK_SECRET`;
 * - Aplica janela anti-replay (`webhookMaxAgeSeconds`) e deduplicação atômica (`webhookEvents`);
 * - Diferencia estritamente: sent (`ALERT_SENT`), delivered (`ALERT_DELIVERED`), opened (somente auditoria,
 *   nunca inferindo entrega nem regredindo estado) e bounced/failed (`ALERT_FAILED`).
 */
export class EmailWebhookService {
  constructor({ storage, notificationQueue, config }) {
    this.storage = storage;
    this.notificationQueue = notificationQueue;
    this.config = config;
  }

  _verifySignature(rawBodyBuffer, signatureHeader) {
    const secret = this.config.email?.webhookSecret || '';
    if (!secret) {
      throw new ServiceError(503, 'EMAIL_WEBHOOK_SECRET_NOT_CONFIGURED', 'EMAIL_WEBHOOK_SECRET não configurado no servidor');
    }
    const header = String(signatureHeader || '').trim();
    if (!header.startsWith('sha256=')) {
      throw new ServiceError(401, 'MISSING_SIGNATURE', 'Cabeçalho X-Email-Signature-256 ausente ou malformado');
    }
    const providedHex = header.slice('sha256='.length).trim();
    const expectedHex = hmacSha256Hex(secret, rawBodyBuffer);
    if (!safeEqualHex(providedHex, expectedHex)) {
      throw new ServiceError(401, 'INVALID_SIGNATURE', 'Assinatura HMAC do webhook de e-mail inválida');
    }
  }

  async handleWebhookPost({ rawBodyBuffer, signatureHeader, nowMs = Date.now() }) {
    const rawBuf = Buffer.isBuffer(rawBodyBuffer) ? rawBodyBuffer : Buffer.from(String(rawBodyBuffer || ''), 'utf8');
    this._verifySignature(rawBuf, signatureHeader);

    let payload;
    try {
      payload = JSON.parse(rawBuf.toString('utf8'));
    } catch (_) {
      throw new ServiceError(400, 'INVALID_WEBHOOK_JSON', 'Payload JSON inválido no webhook de e-mail');
    }

    const events = Array.isArray(payload?.events) ? payload.events : [payload];
    const results = [];
    const touchedEmergencies = new Set();

    for (const evt of events) {
      const outcome = await this._processSingleEmailEvent(evt, nowMs);
      results.push(outcome);
      if (outcome.emergencyId) {
        touchedEmergencies.add(outcome.emergencyId);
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

  _normalizeTimestampSec(evt) {
    const raw = evt?.timestamp ?? evt?.created_at ?? evt?.ts_epoch;
    if (typeof raw === 'number' && Number.isFinite(raw)) {
      return raw > 1_000_000_000_000 ? Math.floor(raw / 1000) : Math.floor(raw);
    }
    if (typeof raw === 'string' && raw.trim()) {
      const num = Number(raw.trim());
      if (Number.isFinite(num) && num > 0) {
        return num > 1_000_000_000_000 ? Math.floor(num / 1000) : Math.floor(num);
      }
      const ms = Date.parse(raw.trim());
      if (Number.isFinite(ms) && ms > 0) {
        return Math.floor(ms / 1000);
      }
    }
    return NaN;
  }

  async _processSingleEmailEvent(evt, nowMs) {
    const rawType = String(evt?.type || evt?.event || '').trim().toLowerCase();
    const messageId = String(
      evt?.data?.email_id || evt?.data?.message_id || evt?.messageId || evt?.email_id || '',
    ).trim();
    const timestampSec = this._normalizeTimestampSec(evt);

    if (!rawType || !messageId) {
      return { applied: false, reason: 'MISSING_FIELDS' };
    }
    if (!Number.isFinite(timestampSec) || timestampSec <= 0) {
      throw new ServiceError(400, 'INVALID_WEBHOOK_TIMESTAMP', 'Timestamp do evento webhook de e-mail inválido');
    }

    const ageSec = Math.abs(Math.floor(nowMs / 1000) - timestampSec);
    if (ageSec > this.config.webhookMaxAgeSeconds) {
      throw new ServiceError(400, 'WEBHOOK_REPLAY_WINDOW_EXCEEDED', 'Evento de webhook fora da janela temporal permitida');
    }

    const dedupId = sha256Hex(`email:${messageId}:${rawType}:${timestampSec}`);
    const errText = evt?.data?.reason || evt?.reason || evt?.error || null;
    const sanitizedErr = errText ? redactSecrets(String(errText)).slice(0, 180) : null;

    return this.storage.runTransaction(async (tx) => {
      const alreadySeen = await tx.getWebhookEvent(dedupId);
      if (alreadySeen) {
        return {
          applied: false,
          duplicate: true,
          providerMessageId: messageId,
          type: rawType,
        };
      }

      const task = await tx.findNotificationTaskByProviderMessageId(messageId);
      if (!task) {
        await tx.saveWebhookEvent(dedupId, {
          dedupId,
          channel: 'EMAIL',
          providerMessageId: messageId,
          status: rawType,
          eventTimestampSec: timestampSec,
          receivedAtMs: nowMs,
          matchedTaskId: null,
        });
        return {
          applied: false,
          reason: 'UNKNOWN_MESSAGE_ID',
          providerMessageId: messageId,
        };
      }

      const freshTask = (await tx.getNotificationTask(task.taskId)) || task;
      const nextPatch = {
        ...freshTask,
        updatedAtMs: nowMs,
      };
      const currentRank = STATE_RANK[freshTask.alertState] ?? 1;

      if ((rawType === 'email.sent' || rawType === 'sent') && currentRank < STATE_RANK.ALERT_SENT) {
        nextPatch.alertState = 'ALERT_SENT';
        nextPatch.sentAtMs = timestampSec * 1000;
      } else if ((rawType === 'email.delivered' || rawType === 'delivered') && currentRank < STATE_RANK.ALERT_DELIVERED) {
        nextPatch.alertState = 'ALERT_DELIVERED';
        nextPatch.deliveredAtMs = timestampSec * 1000;
      } else if (rawType === 'email.opened' || rawType === 'opened') {
        // Nunca inferir entrega a partir de abertura; apenas registra timestamp informativo
        nextPatch.openedAtMs = timestampSec * 1000;
      } else if (
        ['email.bounced', 'email.failed', 'email.complained', 'bounced', 'failed'].includes(rawType) &&
        freshTask.alertState !== 'ALERT_DELIVERED'
      ) {
        nextPatch.alertState = 'ALERT_FAILED';
        nextPatch.queueState = 'FAILED_FINAL';
        nextPatch.lastErrorCode = 'EMAIL_PROVIDER_FAILED';
        nextPatch.lastErrorMessage = sanitizedErr || 'Falha ou rejeição reportada pelo provedor de e-mail';
      }

      await tx.saveNotificationTask(freshTask.taskId, nextPatch);
      await tx.saveWebhookEvent(dedupId, {
        dedupId,
        channel: 'EMAIL',
        providerMessageId: messageId,
        status: rawType,
        eventTimestampSec: timestampSec,
        receivedAtMs: nowMs,
        matchedTaskId: freshTask.taskId,
        emergencyId: freshTask.emergencyId,
      });

      if (typeof tx.saveAuditEvent === 'function') {
        const auditId = `aud_${sha256Hex(`${dedupId}:audit`).slice(0, 20)}`;
        await tx.saveAuditEvent(auditId, {
          auditId,
          emergencyId: freshTask.emergencyId,
          ownerId: freshTask.ownerId,
          eventType: `EMAIL_WEBHOOK_${nextPatch.alertState}`,
          occurredAtMs: nowMs,
          taskId: freshTask.taskId,
          provider: freshTask.provider || 'EMAIL',
        });
      }

      return {
        applied: true,
        duplicate: false,
        taskId: freshTask.taskId,
        emergencyId: freshTask.emergencyId,
        providerMessageId: messageId,
        type: rawType,
        alertState: nextPatch.alertState,
      };
    });
  }
}
