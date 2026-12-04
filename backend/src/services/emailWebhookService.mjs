import crypto from 'node:crypto';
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

function normalizeHeaders(headers = {}) {
  const out = {};
  if (!headers || typeof headers !== 'object') return out;
  for (const [k, v] of Object.entries(headers)) {
    const key = String(k || '').trim().toLowerCase();
    if (!key) continue;
    out[key] = Array.isArray(v) ? v.join(',') : v;
  }
  return out;
}

function decodeSvixSecretBytes(secret) {
  const clean = String(secret || '').trim();
  const base64Part = clean.startsWith('whsec_') ? clean.slice('whsec_'.length) : clean;
  return Buffer.from(base64Part, 'base64');
}

/**
 * Assina um payload no formato oficial Svix/Resend (`v1,<base64>` sobre `${svixId}.${svixTimestamp}.${rawBody}`).
 */
export function signResendSvixPayload({ svixId, svixTimestamp, rawBody, secret }) {
  const bodyStr = Buffer.isBuffer(rawBody) ? rawBody.toString('utf8') : String(rawBody || '');
  const signedContent = `${String(svixId)}.${String(svixTimestamp)}.${bodyStr}`;
  const keyBytes = decodeSvixSecretBytes(secret);
  const sigB64 = crypto.createHmac('sha256', keyBytes).update(signedContent, 'utf8').digest('base64');
  return `v1,${sigB64}`;
}

/**
 * Serviço autenticado de webhook de entrega de e-mail para os mecanismos reais dos provedores:
 * - Resend (via Svix): `svix-id`, `svix-timestamp` e `svix-signature` (`v1,<base64>`) validados com segredo `whsec_...`;
 * - Brevo (sem assinatura HMAC nativa): Bearer Token, Basic Auth ou cabeçalho customizado configurado no painel/API Brevo;
 * - Opcional (somente opt-in `EMAIL_WEBHOOK_ALLOW_CUSTOM_HMAC=true`): HMAC-SHA256 `X-Email-Signature-256` de proxy reverso próprio;
 * - Janela anti-replay e deduplicação atômica (`webhookEvents`), nunca inferindo entrega a partir de `opened`.
 */
export class EmailWebhookService {
  constructor({ storage, notificationQueue, config }) {
    this.storage = storage;
    this.notificationQueue = notificationQueue;
    this.config = config;
  }

  _resolveProvider(headers, providerOverride) {
    const cleanOverride = providerOverride ? String(providerOverride).trim().toLowerCase() : null;
    if (cleanOverride === 'resend' || cleanOverride === 'brevo') {
      return cleanOverride;
    }
    if (headers['svix-id'] || headers['svix-timestamp'] || headers['svix-signature']) {
      return 'resend';
    }
    if (this.config.email?.allowCustomProxyHmac === true && headers['x-email-signature-256']) {
      return 'custom_hmac';
    }
    const configured = String(this.config.email?.provider || 'resend').trim().toLowerCase();
    return configured === 'brevo' ? 'brevo' : 'resend';
  }

  _verifyResendSvix(rawBuf, headers, nowMs) {
    const secret = String(this.config.email?.resendWebhookSecret || '').trim();
    if (!secret) {
      throw new ServiceError(
        503,
        'RESEND_WEBHOOK_SECRET_NOT_CONFIGURED',
        'RESEND_WEBHOOK_SECRET não configurado no servidor',
      );
    }

    const svixId = String(headers['svix-id'] || '').trim();
    const svixTimestampRaw = String(headers['svix-timestamp'] || '').trim();
    const svixSignature = String(headers['svix-signature'] || '').trim();
    if (!svixId || !svixTimestampRaw || !svixSignature) {
      throw new ServiceError(
        401,
        'MISSING_SVIX_HEADERS',
        'Cabeçalhos Svix (svix-id, svix-timestamp, svix-signature) obrigatórios para webhook Resend',
      );
    }

    const svixTimestampSec = Number(svixTimestampRaw);
    if (!Number.isInteger(svixTimestampSec) || svixTimestampSec <= 0) {
      throw new ServiceError(400, 'INVALID_SVIX_TIMESTAMP', 'Cabeçalho svix-timestamp inválido');
    }

    const toleranceSec = this.config.email?.resendWebhookToleranceSeconds ?? 300;
    const ageSec = Math.abs(Math.floor(nowMs / 1000) - svixTimestampSec);
    if (ageSec > toleranceSec) {
      throw new ServiceError(
        400,
        'WEBHOOK_REPLAY_WINDOW_EXCEEDED',
        'Timestamp Svix do webhook Resend fora da janela de tolerância permitida',
      );
    }

    const signedContent = `${svixId}.${svixTimestampRaw}.${rawBuf.toString('utf8')}`;
    const keyBytes = decodeSvixSecretBytes(secret);
    const expectedB64 = crypto.createHmac('sha256', keyBytes).update(signedContent, 'utf8').digest('base64');

    const signatureTokens = svixSignature.split(/\s+/).filter(Boolean);
    let matched = false;
    for (const token of signatureTokens) {
      if (!token.startsWith('v1,')) continue;
      const providedB64 = token.slice(3).trim();
      if (providedB64 && safeEqualSecret(providedB64, expectedB64)) {
        matched = true;
        break;
      }
    }

    if (!matched) {
      throw new ServiceError(401, 'INVALID_SVIX_SIGNATURE', 'Assinatura Svix (Resend) inválida');
    }

    return {
      provider: 'resend',
      authMechanism: 'RESEND_SVIX',
      svixId,
      svixTimestampSec,
    };
  }

  _verifyBrevoAuth(headers) {
    const emailCfg = this.config.email || {};
    const mode = String(emailCfg.brevoWebhookAuthMode || 'auto').trim().toLowerCase();
    const expectedBearer = String(emailCfg.brevoWebhookBearerToken || '').trim();
    const expectedUser = String(emailCfg.brevoWebhookBasicUser || '').trim();
    const expectedPass = String(emailCfg.brevoWebhookBasicPass || '').trim();
    const hasBasic = expectedUser.length > 0 && expectedPass.length > 0;
    const expectedHeaderName = String(emailCfg.brevoWebhookHeaderName || '').trim().toLowerCase();
    const expectedHeaderVal = String(emailCfg.brevoWebhookHeaderValue || '').trim();
    const hasHeader = expectedHeaderName.length > 0 && expectedHeaderVal.length > 0;

    if (
      (mode === 'bearer' && !expectedBearer) ||
      (mode === 'basic' && !hasBasic) ||
      (mode === 'header' && !hasHeader) ||
      (mode === 'auto' && !expectedBearer && !hasBasic && !hasHeader)
    ) {
      throw new ServiceError(
        503,
        'BREVO_WEBHOOK_AUTH_NOT_CONFIGURED',
        'Credenciais do webhook Brevo (Bearer Token, Basic Auth ou cabeçalho customizado) não configuradas no servidor',
      );
    }

    const authHeader = String(headers.authorization || '').trim();
    let bearerMatched = false;
    if ((mode === 'auto' || mode === 'bearer') && expectedBearer && authHeader.startsWith('Bearer ')) {
      const token = authHeader.slice('Bearer '.length).trim();
      bearerMatched = safeEqualSecret(token, expectedBearer);
    }

    let basicMatched = false;
    if ((mode === 'auto' || mode === 'basic') && hasBasic && authHeader.startsWith('Basic ')) {
      const b64 = authHeader.slice('Basic '.length).trim();
      let decoded = '';
      try {
        decoded = Buffer.from(b64, 'base64').toString('utf8');
      } catch (_) {
        decoded = '';
      }
      const sepIdx = decoded.indexOf(':');
      if (sepIdx >= 0) {
        const user = decoded.slice(0, sepIdx);
        const pass = decoded.slice(sepIdx + 1);
        basicMatched = safeEqualSecret(user, expectedUser) && safeEqualSecret(pass, expectedPass);
      }
    }

    let headerMatched = false;
    if ((mode === 'auto' || mode === 'header') && hasHeader) {
      const incomingHeaderVal = String(headers[expectedHeaderName] || '').trim();
      if (incomingHeaderVal) {
        headerMatched = safeEqualSecret(incomingHeaderVal, expectedHeaderVal);
      }
    }

    const authorized =
      mode === 'bearer'
        ? bearerMatched
        : mode === 'basic'
          ? basicMatched
          : mode === 'header'
            ? headerMatched
            : bearerMatched || basicMatched || headerMatched;

    if (!authorized) {
      throw new ServiceError(
        401,
        'INVALID_BREVO_WEBHOOK_AUTH',
        'Autenticação do webhook Brevo ausente ou inválida (Bearer, Basic Auth ou cabeçalho customizado)',
      );
    }

    return {
      provider: 'brevo',
      authMechanism: bearerMatched
        ? 'BREVO_BEARER'
        : basicMatched
          ? 'BREVO_BASIC'
          : 'BREVO_CUSTOM_HEADER',
      svixId: null,
      svixTimestampSec: null,
    };
  }

  _verifyCustomProxyHmac(rawBuf, headers) {
    const secret = String(this.config.email?.webhookSecret || '').trim();
    if (!secret) {
      throw new ServiceError(
        503,
        'EMAIL_WEBHOOK_SECRET_NOT_CONFIGURED',
        'EMAIL_WEBHOOK_SECRET não configurado no servidor',
      );
    }
    const header = String(headers['x-email-signature-256'] || '').trim();
    if (!header.startsWith('sha256=')) {
      throw new ServiceError(401, 'MISSING_SIGNATURE', 'Cabeçalho X-Email-Signature-256 ausente ou malformado');
    }
    const providedHex = header.slice('sha256='.length).trim();
    const expectedHex = hmacSha256Hex(secret, rawBuf);
    if (!safeEqualHex(providedHex, expectedHex)) {
      throw new ServiceError(401, 'INVALID_SIGNATURE', 'Assinatura HMAC do proxy webhook inválida');
    }
    return {
      provider: 'custom_hmac',
      authMechanism: 'CUSTOM_PROXY_HMAC_SHA256',
      svixId: null,
      svixTimestampSec: null,
    };
  }

  async handleWebhookPost({
    rawBodyBuffer,
    headers = {},
    signatureHeader = null,
    providerOverride = null,
    nowMs = Date.now(),
  }) {
    const rawBuf = Buffer.isBuffer(rawBodyBuffer) ? rawBodyBuffer : Buffer.from(String(rawBodyBuffer || ''), 'utf8');
    const normalized = normalizeHeaders(headers);
    if (signatureHeader && !normalized['x-email-signature-256']) {
      normalized['x-email-signature-256'] = String(signatureHeader);
    }

    const provider = this._resolveProvider(normalized, providerOverride);
    const authMeta =
      provider === 'resend'
        ? this._verifyResendSvix(rawBuf, normalized, nowMs)
        : provider === 'brevo'
          ? this._verifyBrevoAuth(normalized)
          : this._verifyCustomProxyHmac(rawBuf, normalized);

    let payload;
    try {
      payload = JSON.parse(rawBuf.toString('utf8'));
    } catch (_) {
      throw new ServiceError(400, 'INVALID_WEBHOOK_JSON', 'Payload JSON inválido no webhook de e-mail');
    }

    const events = Array.isArray(payload?.events) ? payload.events : [payload];
    const results = [];
    const touchedEmergencies = new Set();

    for (let i = 0; i < events.length; i += 1) {
      const outcome = await this._processSingleEmailEvent(events[i], {
        nowMs,
        authMeta,
        eventIndex: i,
      });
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
      provider: authMeta.provider,
      authMechanism: authMeta.authMechanism,
      processedCount: results.length,
      results,
    };
  }

  _normalizeTimestampSec(evt, fallbackSec = null) {
    const raw = evt?.timestamp ?? evt?.ts_epoch ?? evt?.ts_event ?? evt?.ts ?? evt?.created_at ?? evt?.date;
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
    if (typeof fallbackSec === 'number' && Number.isFinite(fallbackSec) && fallbackSec > 0) {
      return fallbackSec;
    }
    return NaN;
  }

  async _processSingleEmailEvent(evt, { nowMs, authMeta, eventIndex }) {
    const rawType = String(evt?.type || evt?.event || '').trim().toLowerCase();
    const messageId = String(
      evt?.data?.email_id ||
        evt?.['message-id'] ||
        evt?.data?.message_id ||
        evt?.messageId ||
        evt?.email_id ||
        '',
    ).trim();
    const timestampSec = this._normalizeTimestampSec(evt, authMeta.svixTimestampSec);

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

    const svixDedupId = authMeta.svixId ? sha256Hex(`email:svix:${authMeta.svixId}:${eventIndex}`) : null;
    const semanticDedupId = sha256Hex(`email:${authMeta.provider}:${messageId}:${rawType}:${timestampSec}`);
    const errText = evt?.data?.reason || evt?.reason || evt?.error || null;
    const sanitizedErr = errText ? redactSecrets(String(errText)).slice(0, 180) : null;

    return this.storage.runTransaction(async (tx) => {
      if (svixDedupId) {
        const seenTransport = await tx.getWebhookEvent(svixDedupId);
        if (seenTransport) {
          return {
            applied: false,
            duplicate: true,
            duplicateScope: 'SVIX_ID',
            providerMessageId: messageId,
            type: rawType,
          };
        }
      }

      const alreadySeen = await tx.getWebhookEvent(semanticDedupId);
      if (alreadySeen) {
        return {
          applied: false,
          duplicate: true,
          duplicateScope: 'EVENT_SEMANTIC',
          providerMessageId: messageId,
          type: rawType,
        };
      }

      const task = await tx.findNotificationTaskByProviderMessageId(messageId);
      if (!task) {
        const unknownPayload = {
          dedupId: semanticDedupId,
          channel: 'EMAIL',
          provider: authMeta.provider,
          providerMessageId: messageId,
          status: rawType,
          eventTimestampSec: timestampSec,
          receivedAtMs: nowMs,
          matchedTaskId: null,
        };
        await tx.saveWebhookEvent(semanticDedupId, unknownPayload);
        if (svixDedupId) {
          await tx.saveWebhookEvent(svixDedupId, { ...unknownPayload, dedupId: svixDedupId });
        }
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

      if (['email.sent', 'sent', 'request'].includes(rawType) && currentRank < STATE_RANK.ALERT_SENT) {
        nextPatch.alertState = 'ALERT_SENT';
        nextPatch.sentAtMs = timestampSec * 1000;
      } else if (['email.delivered', 'delivered'].includes(rawType) && currentRank < STATE_RANK.ALERT_DELIVERED) {
        nextPatch.alertState = 'ALERT_DELIVERED';
        nextPatch.deliveredAtMs = timestampSec * 1000;
        nextPatch.uncertainOutcome = false;
      } else if (['email.opened', 'opened', 'unique_opened', 'proxy_open'].includes(rawType)) {
        // Nunca inferir entrega a partir de abertura; apenas registra timestamp informativo
        nextPatch.openedAtMs = nextPatch.openedAtMs || timestampSec * 1000;
      } else if (
        ['soft_bounce', 'softbounce', 'deferred', 'email.delivery_delayed'].includes(rawType) &&
        freshTask.alertState !== 'ALERT_DELIVERED'
      ) {
        nextPatch.lastErrorCode = 'EMAIL_DELIVERY_DELAYED';
        nextPatch.lastErrorMessage = sanitizedErr || 'Atraso ou rejeição temporária reportada pelo provedor de e-mail';
      } else if (
        [
          'email.bounced',
          'email.failed',
          'email.complained',
          'bounced',
          'failed',
          'hard_bounce',
          'hardbounce',
          'blocked',
          'invalid_email',
          'error',
          'spam',
        ].includes(rawType) &&
        freshTask.alertState !== 'ALERT_DELIVERED'
      ) {
        nextPatch.alertState = 'ALERT_FAILED';
        nextPatch.queueState = 'FAILED_FINAL';
        nextPatch.uncertainOutcome = false;
        nextPatch.lastErrorCode = 'EMAIL_PROVIDER_FAILED';
        nextPatch.lastErrorMessage = sanitizedErr || 'Falha ou rejeição reportada pelo provedor de e-mail';
      }

      await tx.saveNotificationTask(freshTask.taskId, nextPatch);
      const webhookRecord = {
        dedupId: semanticDedupId,
        channel: 'EMAIL',
        provider: authMeta.provider,
        providerMessageId: messageId,
        status: rawType,
        eventTimestampSec: timestampSec,
        receivedAtMs: nowMs,
        matchedTaskId: freshTask.taskId,
        emergencyId: freshTask.emergencyId,
      };
      await tx.saveWebhookEvent(semanticDedupId, webhookRecord);
      if (svixDedupId) {
        await tx.saveWebhookEvent(svixDedupId, { ...webhookRecord, dedupId: svixDedupId });
      }

      if (typeof tx.saveAuditEvent === 'function') {
        const auditId = `aud_${sha256Hex(`${semanticDedupId}:audit`).slice(0, 20)}`;
        await tx.saveAuditEvent(auditId, {
          auditId,
          emergencyId: freshTask.emergencyId,
          ownerId: freshTask.ownerId,
          eventType: `EMAIL_WEBHOOK_${nextPatch.alertState}`,
          occurredAtMs: nowMs,
          taskId: freshTask.taskId,
          provider: freshTask.provider || authMeta.provider.toUpperCase(),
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
