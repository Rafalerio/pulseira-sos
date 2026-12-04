import crypto from 'node:crypto';
import { EMAIL_REGEX, redactSecrets } from '../config.mjs';

const COORDINATE_PAIR_REGEX = /-?\d{1,2}\.\d{4,}\s*,\s*-?\d{1,3}\.\d{4,}/;

/**
 * Deriva um UUID determinístico (formato UUIDv5/RFC-4122) a partir da chave de idempotência lógica.
 * Usado pela API da Brevo (`headers.idempotencyKey`), que exige UUID válido.
 */
export function deriveDeterministicUuid(input) {
  const digest = crypto.createHash('sha256').update(String(input || ''), 'utf8').digest();
  digest[6] = (digest[6] & 0x0f) | 0x50;
  digest[8] = (digest[8] & 0x3f) | 0x80;
  const hex = digest.subarray(0, 16).toString('hex');
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20, 32)}`;
}

export function formatEventTimeBr(timestampMs) {
  const date = new Date(timestampMs);
  return new Intl.DateTimeFormat('pt-BR', {
    dateStyle: 'short',
    timeStyle: 'medium',
    timeZone: 'America/Sao_Paulo',
  }).format(date);
}

export function assertNoCoordinatesInMessage(text) {
  if (COORDINATE_PAIR_REGEX.test(String(text || ''))) {
    throw new Error('Mensagem de notificação não pode conter coordenadas geográficas completas');
  }
}

function escapeHtml(raw) {
  return String(raw || '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}

/**
 * Constrói o e-mail automático de emergência conforme Tarefa 10 §7.5:
 * - Assunto fixo: "Alerta de emergência — Pulseira SOS"
 * - Sem coordenadas no corpo do e-mail
 * - Link privado com fragmento `#token=...`
 */
export function buildEmergencyEmailPayload({
  triggeredAtMs,
  trackingUrl,
}) {
  const formattedTime = formatEventTimeBr(triggeredAtMs);
  const cleanUrl = String(trackingUrl || '').trim();
  const safeHref =
    cleanUrl.startsWith('https://') || cleanUrl.startsWith('http://localhost') || cleanUrl.startsWith('http://127.0.0.1')
      ? cleanUrl
      : '';

  const subject = 'Alerta de emergência — Pulseira SOS';
  const text = [
    'Olá,',
    '',
    'Um contato de segurança acionou uma emergência pela Pulseira SOS.',
    '',
    `A emergência foi registrada em ${formattedTime}.`,
    '',
    'Você pode acompanhar a localização pelo link privado abaixo:',
    '',
    cleanUrl,
    '',
    'A localização poderá ser atualizada enquanto a emergência estiver ativa.',
    '',
    'Este link é privado e temporário. Não o compartilhe com outras pessoas.',
    '',
    'Se a localização ainda não estiver disponível, o mapa será atualizado quando uma posição válida for recebida.',
    '',
    'Esta mensagem foi enviada automaticamente pelo sistema Pulseira SOS.',
  ].join('\n');

  assertNoCoordinatesInMessage(text);

  const escapedUrl = escapeHtml(safeHref || cleanUrl);
  const escapedTime = escapeHtml(formattedTime);
  const html = [
    '<div style="font-family:Arial,Helvetica,sans-serif;max-width:560px;margin:0 auto;color:#1f2937;line-height:1.5">',
    '<h2 style="color:#f0412e;margin-bottom:12px">Alerta de emergência — Pulseira SOS</h2>',
    '<p>Olá,</p>',
    '<p>Um contato de segurança acionou uma emergência pela <strong>Pulseira SOS</strong>.</p>',
    `<p>A emergência foi registrada em <strong>${escapedTime}</strong>.</p>`,
    '<p>Você pode acompanhar a localização pelo link privado abaixo:</p>',
    `<p style="margin:20px 0"><a href="${escapedUrl}" style="background:#f0412e;color:#ffffff;padding:12px 20px;border-radius:8px;text-decoration:none;font-weight:bold;display:inline-block">Acompanhar localização</a></p>`,
    `<p style="font-size:12px;color:#4b5563;word-break:break-all">${escapedUrl}</p>`,
    '<p>A localização poderá ser atualizada enquanto a emergência estiver ativa.</p>',
    '<p><strong>Este link é privado e temporário. Não o compartilhe com outras pessoas.</strong></p>',
    '<p>Se a localização ainda não estiver disponível, o mapa será atualizado quando uma posição válida for recebida.</p>',
    '<hr style="border:none;border-top:1px solid #e5e7eb;margin:20px 0"/>',
    '<p style="font-size:12px;color:#6b7280">Esta mensagem foi enviada automaticamente pelo sistema Pulseira SOS.</p>',
    '</div>',
  ].join('');

  assertNoCoordinatesInMessage(html);

  return {
    subject,
    formattedTime,
    trackingUrl: cleanUrl,
    text,
    bodyText: text,
    html,
  };
}

export function buildEmailVerificationPayload({ code, ttlMinutes = 10 }) {
  const cleanCode = String(code || '').trim();
  const subject = 'Código de verificação — Pulseira SOS';
  const text = [
    'Olá,',
    '',
    `Seu código de verificação para autorizar o recebimento de alertas da Pulseira SOS é: ${cleanCode}`,
    '',
    `Este código expira em ${ttlMinutes} minutos.`,
    '',
    'Se você não reconhece esta solicitação, ignore esta mensagem.',
  ].join('\n');

  const html = [
    '<div style="font-family:Arial,Helvetica,sans-serif;max-width:520px;margin:0 auto;color:#1f2937;line-height:1.5">',
    '<h2 style="color:#f0412e">Verificação de contato — Pulseira SOS</h2>',
    '<p>Olá,</p>',
    `<p>Seu código para confirmar o recebimento de alertas de emergência é:</p>`,
    `<p style="font-size:26px;font-weight:bold;letter-spacing:4px;color:#111827">${escapeHtml(cleanCode)}</p>`,
    `<p>Válido por ${escapeHtml(String(ttlMinutes))} minutos.</p>`,
    '</div>',
  ].join('');

  return { subject, text, html };
}

class BaseHttpEmailGateway {
  constructor(emailConfig, fetchImpl = globalThis.fetch, providerName = 'EMAIL_PROVIDER') {
    this.config = emailConfig;
    this.fetchImpl = fetchImpl;
    this.providerName = providerName;
    this.isRealProviderConfigured = Boolean(
      emailConfig?.enabled &&
        emailConfig?.apiKey &&
        EMAIL_REGEX.test(String(emailConfig?.fromAddress || '').trim()),
    );
  }

  _validateDestination(contact) {
    if (!this.isRealProviderConfigured) {
      return {
        outcome: 'PERMANENT_FAILURE',
        provider: this.providerName,
        errorCode: 'EMAIL_NOT_CONFIGURED',
        sanitizedMessage: 'Provedor automático de e-mail não configurado ou desabilitado no ambiente',
      };
    }
    const email = String(contact?.email || '').trim().toLowerCase();
    if (!EMAIL_REGEX.test(email)) {
      return {
        outcome: 'PERMANENT_FAILURE',
        provider: this.providerName,
        errorCode: 'INVALID_RECIPIENT_EMAIL',
        sanitizedMessage: 'Endereço de e-mail do contato de emergência inválido ou ausente',
      };
    }
    return null;
  }

  async sendEmergencyAlert(args) {
    return this.sendEmergencyEmail(args);
  }

  async _dispatchHttp({ url, headers, bodyObj, extractMessageId, handleErrorPayload = null }) {
    try {
      const timeoutMs = this.config.requestTimeoutMs || 10_000;
      const response = await this.fetchImpl(url, {
        method: 'POST',
        headers,
        body: JSON.stringify(bodyObj),
        signal: AbortSignal.timeout(timeoutMs),
      });

      const rawText = await response.text();
      let parsed = null;
      try {
        parsed = rawText ? JSON.parse(rawText) : null;
      } catch (_) {
        parsed = null;
      }

      if (response.ok) {
        const providerMessageId = extractMessageId(parsed);
        if (!providerMessageId) {
          return {
            outcome: 'PERMANENT_FAILURE',
            provider: this.providerName,
            errorCode: 'MISSING_PROVIDER_MESSAGE_ID',
            sanitizedMessage: 'Resposta do provedor de e-mail sem identificador da mensagem',
          };
        }
        return {
          outcome: 'ACCEPTED',
          provider: this.providerName,
          providerMessageId,
          acceptedAtMs: Date.now(),
        };
      }

      if (typeof handleErrorPayload === 'function') {
        const customOutcome = handleErrorPayload({ status: response.status, parsed, rawText });
        if (customOutcome) return customOutcome;
      }

      const isTransient = response.status === 429 || response.status >= 500;
      const errCode = parsed?.name || parsed?.code || `HTTP_${response.status}`;
      const rawErrMsg = parsed?.message || `HTTP ${response.status}`;
      return {
        outcome: isTransient ? 'TRANSIENT_FAILURE' : 'PERMANENT_FAILURE',
        provider: this.providerName,
        errorCode: String(errCode),
        sanitizedMessage: redactSecrets(rawErrMsg).slice(0, 180),
      };
    } catch (err) {
      const isTimeout = err?.name === 'TimeoutError' || err?.name === 'AbortError';
      return {
        outcome: 'TRANSIENT_FAILURE',
        provider: this.providerName,
        errorCode: isTimeout ? 'REQUEST_TIMEOUT' : 'NETWORK_ERROR',
        sanitizedMessage: isTimeout
          ? 'Tempo limite excedido ao contatar o provedor de e-mail'
          : redactSecrets(err?.message || 'Falha de rede ao contatar provedor de e-mail').slice(0, 180),
      };
    }
  }
}

/**
 * Integração real com Resend API (`POST https://api.resend.com/emails`).
 * Credenciais permanecem estritamente em variáveis de ambiente no backend.
 * Proteção contra duplicidade documentada pela Resend: cabeçalho `Idempotency-Key`
 * (até 256 caracteres, TTL de 24h), retornando a resposta original em retries com o mesmo payload.
 */
export class ResendEmailGateway extends BaseHttpEmailGateway {
  constructor(emailConfig, fetchImpl = globalThis.fetch) {
    super(emailConfig, fetchImpl, 'RESEND_EMAIL');
    this.idempotencySupport = {
      supported: true,
      strategy: 'HTTP_IDEMPOTENCY_KEY',
      ttlMs: 24 * 60 * 60 * 1000,
      replaysOriginalResponse: true,
    };
  }

  resolveProviderIdempotencyKey(idempotencyKey) {
    const clean = String(idempotencyKey || '').trim();
    return clean ? clean.slice(0, 256) : null;
  }

  async sendEmergencyEmail({ contact, message, idempotencyKey }) {
    const invalid = this._validateDestination(contact);
    if (invalid) return invalid;

    const subject = message?.subject || 'Alerta de emergência — Pulseira SOS';
    const text = message?.text || message?.bodyText || '';
    const html = message?.html || message?.htmlBody || undefined;
    assertNoCoordinatesInMessage(text);
    if (html) assertNoCoordinatesInMessage(html);

    const fromHeader = this.config.fromName
      ? `${this.config.fromName} <${this.config.fromAddress}>`
      : this.config.fromAddress;
    const providerKey = this.resolveProviderIdempotencyKey(idempotencyKey);

    return this._dispatchHttp({
      url: 'https://api.resend.com/emails',
      headers: {
        Authorization: `Bearer ${this.config.apiKey}`,
        'Content-Type': 'application/json',
        ...(providerKey ? { 'Idempotency-Key': providerKey } : {}),
      },
      bodyObj: {
        from: fromHeader,
        to: [String(contact.email).trim().toLowerCase()],
        subject,
        text,
        ...(html ? { html } : {}),
      },
      extractMessageId: (parsed) => parsed?.id || null,
      handleErrorPayload: ({ status, parsed }) => {
        if (status === 409) {
          const errName = String(parsed?.name || '').toLowerCase();
          if (errName === 'concurrent_idempotent_requests') {
            return {
              outcome: 'TRANSIENT_FAILURE',
              provider: this.providerName,
              errorCode: 'RESEND_CONCURRENT_IDEMPOTENT_REQUEST',
              sanitizedMessage: 'Requisição idempotente ainda em processamento concorrente na Resend',
            };
          }
          if (errName === 'invalid_idempotent_request') {
            return {
              outcome: 'PERMANENT_FAILURE',
              provider: this.providerName,
              errorCode: 'RESEND_INVALID_IDEMPOTENT_REQUEST',
              sanitizedMessage: 'Idempotency-Key reutilizada na Resend com payload divergente',
            };
          }
        }
        return null;
      },
    });
  }

  async sendEmailVerificationCode({ contact, code, ttlMinutes = 10 }) {
    const invalid = this._validateDestination(contact);
    if (invalid) return invalid;
    const { subject, text, html } = buildEmailVerificationPayload({ code, ttlMinutes });
    const fromHeader = this.config.fromName
      ? `${this.config.fromName} <${this.config.fromAddress}>`
      : this.config.fromAddress;

    return this._dispatchHttp({
      url: 'https://api.resend.com/emails',
      headers: {
        Authorization: `Bearer ${this.config.apiKey}`,
        'Content-Type': 'application/json',
      },
      bodyObj: {
        from: fromHeader,
        to: [String(contact.email).trim().toLowerCase()],
        subject,
        text,
        html,
      },
      extractMessageId: (parsed) => parsed?.id || null,
    });
  }
}

/**
 * Integração com Brevo Transactional Email API (`POST https://api.brevo.com/v3/smtp/email`).
 *
 * Proteção contra duplicidade suportada pela API Brevo:
 * - Envio de `body.headers.idempotencyKey` em formato UUID válido, derivado deterministicamente de `idempotencyKey`.
 * Limitações documentadas da Brevo (sem garantia matemática de delivery exactly-once):
 * - A janela de idempotência da Brevo é de apenas 30 minutos; após esse prazo, uma nova tentativa enviará outro e-mail;
 * - Quando um UUID repetido é detectado dentro dos 30 minutos, a Brevo recusa a requisição com erro `duplicate_parameter`
 *   e NÃO devolve o `messageId` da mensagem original (este gateway retorna `outcome: 'ALREADY_ACCEPTED_DUPLICATE'` para que
 *   a fila marque reconciliação sem disparar reenvio cego).
 */
export class BrevoEmailGateway extends BaseHttpEmailGateway {
  constructor(emailConfig, fetchImpl = globalThis.fetch) {
    super(emailConfig, fetchImpl, 'BREVO_EMAIL');
    this.idempotencySupport = {
      supported: true,
      strategy: 'BODY_HEADER_UUID_IDEMPOTENCY_KEY',
      ttlMs: 30 * 60 * 1000,
      replaysOriginalResponse: false,
      duplicateErrorCode: 'duplicate_parameter',
    };
  }

  resolveProviderIdempotencyKey(idempotencyKey) {
    const clean = String(idempotencyKey || '').trim();
    return clean ? deriveDeterministicUuid(clean) : null;
  }

  async sendEmergencyEmail({ contact, message, idempotencyKey }) {
    const invalid = this._validateDestination(contact);
    if (invalid) return invalid;

    const subject = message?.subject || 'Alerta de emergência — Pulseira SOS';
    const text = message?.text || message?.bodyText || '';
    const html = message?.html || message?.htmlBody || `<pre>${escapeHtml(text)}</pre>`;
    assertNoCoordinatesInMessage(text);
    assertNoCoordinatesInMessage(html);

    const providerUuid = this.resolveProviderIdempotencyKey(idempotencyKey);

    return this._dispatchHttp({
      url: 'https://api.brevo.com/v3/smtp/email',
      headers: {
        'api-key': this.config.apiKey,
        'Content-Type': 'application/json',
      },
      bodyObj: {
        sender: {
          name: this.config.fromName || 'Pulseira SOS',
          email: this.config.fromAddress,
        },
        to: [{ email: String(contact.email).trim().toLowerCase(), name: contact.name || undefined }],
        ...(providerUuid ? { headers: { idempotencyKey: providerUuid } } : {}),
        subject,
        textContent: text,
        htmlContent: html,
      },
      extractMessageId: (parsed) => parsed?.messageId || null,
      handleErrorPayload: ({ parsed }) => {
        if (providerUuid && String(parsed?.code || '').trim().toLowerCase() === 'duplicate_parameter') {
          return {
            outcome: 'ALREADY_ACCEPTED_DUPLICATE',
            provider: this.providerName,
            providerMessageId: null,
            errorCode: 'BREVO_DUPLICATE_PARAMETER',
            sanitizedMessage:
              'Brevo recusou reenvio duplicado (duplicate_parameter na janela de 30 min); envio anterior aceito sem retorno do messageId original',
          };
        }
        return null;
      },
    });
  }

  async sendEmailVerificationCode({ contact, code, ttlMinutes = 10 }) {
    const invalid = this._validateDestination(contact);
    if (invalid) return invalid;
    const { subject, text, html } = buildEmailVerificationPayload({ code, ttlMinutes });

    return this._dispatchHttp({
      url: 'https://api.brevo.com/v3/smtp/email',
      headers: {
        'api-key': this.config.apiKey,
        'Content-Type': 'application/json',
      },
      bodyObj: {
        sender: {
          name: this.config.fromName || 'Pulseira SOS',
          email: this.config.fromAddress,
        },
        to: [{ email: String(contact.email).trim().toLowerCase(), name: contact.name || undefined }],
        subject,
        textContent: text,
        htmlContent: html,
      },
      extractMessageId: (parsed) => parsed?.messageId || null,
    });
  }
}
