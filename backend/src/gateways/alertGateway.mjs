import { E164_REGEX, redactSecrets } from '../config.mjs';
import {
  BrevoEmailGateway,
  ResendEmailGateway,
  assertNoCoordinatesInMessage,
  buildEmailVerificationPayload,
  buildEmergencyEmailPayload,
  deriveDeterministicUuid,
  formatEventTimeBr,
} from './emailGateway.mjs';

export {
  BrevoEmailGateway,
  ResendEmailGateway,
  assertNoCoordinatesInMessage,
  buildEmailVerificationPayload,
  buildEmergencyEmailPayload,
  deriveDeterministicUuid,
  formatEventTimeBr,
};

/**
 * Constrói mensagem curta e clara de emergência SOS (legado / compatibilidade).
 * Para o canal oficial de e-mail da Tarefa 10, utiliza `buildEmergencyEmailPayload`.
 */
export function buildEmergencyAlertMessage({
  ownerDisplayName,
  ownerConsentGiven,
  triggeredAtMs,
  trackingUrl,
}) {
  const formattedTime = formatEventTimeBr(triggeredAtMs);
  const safeName =
    ownerConsentGiven && typeof ownerDisplayName === 'string' && ownerDisplayName.trim().length > 0
      ? ownerDisplayName.trim().slice(0, 60)
      : null;

  const ownerPart = safeName ? ` de ${safeName}` : '';
  const body =
    `Emergência acionada pela Pulseira SOS${ownerPart} em ${formattedTime}. ` +
    `Acompanhe o atendimento pelo link privado: ${trackingUrl}`;

  assertNoCoordinatesInMessage(body);
  return {
    ownerLabel: safeName || 'Proprietário Pulseira SOS',
    formattedTime,
    trackingUrl,
    bodyText: body,
  };
}

export function buildPhoneVerificationMessage({ code, ttlMinutes = 10 }) {
  return (
    `Pulseira SOS: seu código para autorizar e verificar este contato de emergência é ${code}. ` +
    `Válido por ${ttlMinutes} minutos.`
  );
}

/**
 * Gateway padrão quando nenhuma credencial real do provedor externo foi habilitada.
 * Nunca simula envio nem marca entrega como realizada.
 */
export class DisabledAlertGateway {
  constructor() {
    this.providerName = 'DISABLED';
    this.isRealProviderConfigured = false;
    this.idempotencySupport = {
      supported: false,
      strategy: 'NONE',
      ttlMs: 0,
      replaysOriginalResponse: false,
    };
  }

  async sendEmergencyEmail() {
    return {
      outcome: 'PERMANENT_FAILURE',
      provider: this.providerName,
      errorCode: 'PROVIDER_NOT_CONFIGURED',
      sanitizedMessage: 'Provedor automático de e-mail não configurado no ambiente do servidor',
    };
  }

  async sendEmergencyAlert() {
    return this.sendEmergencyEmail();
  }

  async sendEmailVerificationCode() {
    return {
      outcome: 'PERMANENT_FAILURE',
      provider: this.providerName,
      errorCode: 'PROVIDER_NOT_CONFIGURED',
      sanitizedMessage: 'Provedor de e-mail não configurado para envio de código OTP',
    };
  }

  async sendPhoneVerificationCode() {
    return {
      outcome: 'PERMANENT_FAILURE',
      provider: this.providerName,
      errorCode: 'PROVIDER_NOT_CONFIGURED',
      sanitizedMessage: 'Provedor externo de notificação não configurado para envio de código OTP',
    };
  }
}

/**
 * Gateway simulado isolado exclusivamente para testes automatizados e ambientes não produtivos.
 */
export class MockAlertGateway {
  constructor({ allowExecution = true, idempotencySupport = null } = {}) {
    this.allowExecution = allowExecution;
    this.providerName = 'MOCK_ALERT_GATEWAY';
    this.isRealProviderConfigured = false;
    this.idempotencySupport = idempotencySupport || {
      supported: false,
      strategy: 'NONE',
      ttlMs: 0,
      replaysOriginalResponse: false,
    };
    this.sentAlerts = [];
    this.sentEmails = [];
    this.sentVerifications = [];
    this.phoneBehaviors = new Map();
    this.contactBehaviors = new Map();
    this._seq = 0;
  }

  setPhoneBehavior(destinationKey, behavior) {
    this.phoneBehaviors.set(destinationKey, behavior);
    this.contactBehaviors.set(String(destinationKey || '').trim().toLowerCase(), behavior);
  }

  setEmailBehavior(email, behavior) {
    this.contactBehaviors.set(String(email || '').trim().toLowerCase(), behavior);
  }

  _nextId(prefix) {
    this._seq += 1;
    return `${prefix}_mock_${this._seq}`;
  }

  _resolveScripted(contact) {
    const emailKey = String(contact?.email || '').trim().toLowerCase();
    const phoneKey = String(contact?.phoneE164 || '').trim();
    return (
      (emailKey ? this.contactBehaviors.get(emailKey) : null) ||
      (phoneKey ? this.phoneBehaviors.get(phoneKey) : null)
    );
  }

  async sendEmergencyEmail({ emergencyId, contact, message, idempotencyKey }) {
    if (!this.allowExecution) {
      return {
        outcome: 'PERMANENT_FAILURE',
        provider: this.providerName,
        errorCode: 'MOCK_DISABLED',
        sanitizedMessage: 'MockAlertGateway bloqueado em produção',
      };
    }
    const behavior = this._resolveScripted(contact);
    const scripted = typeof behavior === 'function' ? behavior({ emergencyId, contact, idempotencyKey }) : behavior;
    if (scripted && scripted.outcome) {
      return {
        provider: this.providerName,
        ...scripted,
      };
    }

    const providerMessageId = this._nextId('email');
    const record = {
      emergencyId,
      contactId: contact.contactId,
      email: contact.email || null,
      phoneE164: contact.phoneE164 || null,
      idempotencyKey,
      subject: message?.subject || 'Alerta de emergência — Pulseira SOS',
      message,
      providerMessageId,
    };
    this.sentEmails.push(record);
    this.sentAlerts.push(record);
    return {
      outcome: 'ACCEPTED',
      provider: this.providerName,
      providerMessageId,
      acceptedAtMs: Date.now(),
    };
  }

  async sendEmergencyAlert(args) {
    return this.sendEmergencyEmail(args);
  }

  async sendEmailVerificationCode({ verificationId, contact, code, ttlMinutes }) {
    if (!this.allowExecution) {
      return {
        outcome: 'PERMANENT_FAILURE',
        provider: this.providerName,
        errorCode: 'MOCK_DISABLED',
        sanitizedMessage: 'MockAlertGateway bloqueado em produção',
      };
    }
    const providerMessageId = this._nextId('otp_email');
    const payload = buildEmailVerificationPayload({ code, ttlMinutes });
    this.sentVerifications.push({
      verificationId,
      contactId: contact.contactId,
      email: contact.email || null,
      phoneE164: contact.phoneE164 || null,
      code,
      subject: payload.subject,
      bodyText: payload.text,
      providerMessageId,
    });
    return {
      outcome: 'ACCEPTED',
      provider: this.providerName,
      providerMessageId,
      acceptedAtMs: Date.now(),
    };
  }

  async sendPhoneVerificationCode({ verificationId, contact, code, ttlMinutes }) {
    if (!this.allowExecution) {
      return {
        outcome: 'PERMANENT_FAILURE',
        provider: this.providerName,
        errorCode: 'MOCK_DISABLED',
        sanitizedMessage: 'MockAlertGateway bloqueado em produção',
      };
    }
    const providerMessageId = this._nextId('otp');
    const bodyText = buildPhoneVerificationMessage({ code, ttlMinutes });
    this.sentVerifications.push({
      verificationId,
      contactId: contact.contactId,
      phoneE164: contact.phoneE164,
      code,
      bodyText,
      providerMessageId,
    });
    return {
      outcome: 'ACCEPTED',
      provider: this.providerName,
      providerMessageId,
      acceptedAtMs: Date.now(),
    };
  }
}

const TRANSIENT_META_ERROR_CODES = new Set([1, 2, 4, 17, 130429, 131000, 131048, 131056]);

/**
 * Primeiro canal real de notificação: WhatsApp Business Cloud API (Meta Graph API).
 * Credenciais permanecem exclusivamente no servidor.
 */
export class WhatsAppCloudApiGateway {
  constructor(whatsappConfig, fetchImpl = globalThis.fetch) {
    this.config = whatsappConfig;
    this.fetchImpl = fetchImpl;
    this.providerName = 'WHATSAPP_CLOUD_API';
    this.idempotencySupport = {
      supported: false,
      strategy: 'NONE',
      ttlMs: 0,
      replaysOriginalResponse: false,
    };
    this.isRealProviderConfigured = Boolean(
      whatsappConfig?.enabled &&
        whatsappConfig?.phoneNumberId &&
        whatsappConfig?.accessToken &&
        whatsappConfig?.appSecret,
    );
  }

  _endpointUrl() {
    return `https://graph.facebook.com/${this.config.apiVersion}/${this.config.phoneNumberId}/messages`;
  }

  async sendEmergencyAlert({ contact, message }) {
    if (!this.isRealProviderConfigured) {
      return {
        outcome: 'PERMANENT_FAILURE',
        provider: this.providerName,
        errorCode: 'WHATSAPP_NOT_CONFIGURED',
        sanitizedMessage: 'Credenciais do WhatsApp Cloud API ausentes ou desabilitadas',
      };
    }
    if (!E164_REGEX.test(String(contact?.phoneE164 || ''))) {
      return {
        outcome: 'PERMANENT_FAILURE',
        provider: this.providerName,
        errorCode: 'INVALID_RECIPIENT_E164',
        sanitizedMessage: 'Telefone de destino inválido para WhatsApp Cloud API',
      };
    }
    assertNoCoordinatesInMessage(message.bodyText);

    const payload = {
      messaging_product: 'whatsapp',
      recipient_type: 'individual',
      to: contact.phoneE164.replace(/^\+/, ''),
      type: 'template',
      template: {
        name: this.config.sosTemplateName,
        language: { code: this.config.templateLanguage || 'pt_BR' },
        components: [
          {
            type: 'body',
            parameters: [
              { type: 'text', text: message.ownerLabel },
              { type: 'text', text: message.formattedTime },
              { type: 'text', text: message.trackingUrl },
            ],
          },
        ],
      },
    };

    return this._postGraphMessage(payload);
  }

  async sendPhoneVerificationCode({ contact, code }) {
    if (!this.isRealProviderConfigured) {
      return {
        outcome: 'PERMANENT_FAILURE',
        provider: this.providerName,
        errorCode: 'WHATSAPP_NOT_CONFIGURED',
        sanitizedMessage: 'Credenciais do WhatsApp Cloud API ausentes ou desabilitadas',
      };
    }
    const payload = {
      messaging_product: 'whatsapp',
      recipient_type: 'individual',
      to: contact.phoneE164.replace(/^\+/, ''),
      type: 'template',
      template: {
        name: this.config.verifyTemplateName,
        language: { code: this.config.templateLanguage || 'pt_BR' },
        components: [
          {
            type: 'body',
            parameters: [{ type: 'text', text: String(code) }],
          },
        ],
      },
    };
    return this._postGraphMessage(payload);
  }

  async _postGraphMessage(payload) {
    try {
      const timeoutMs = this.config.requestTimeoutMs || 10_000;
      const response = await this.fetchImpl(this._endpointUrl(), {
        method: 'POST',
        headers: {
          Authorization: `Bearer ${this.config.accessToken}`,
          'Content-Type': 'application/json',
        },
        body: JSON.stringify(payload),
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
        const wamid = parsed?.messages?.[0]?.id || null;
        if (!wamid) {
          return {
            outcome: 'PERMANENT_FAILURE',
            provider: this.providerName,
            errorCode: 'MISSING_PROVIDER_MESSAGE_ID',
            sanitizedMessage: 'Resposta do WhatsApp sem identificador de mensagem',
          };
        }
        return {
          outcome: 'ACCEPTED',
          provider: this.providerName,
          providerMessageId: wamid,
          acceptedAtMs: Date.now(),
        };
      }

      const metaCode = parsed?.error?.code;
      const isTransient =
        response.status === 429 ||
        response.status >= 500 ||
        TRANSIENT_META_ERROR_CODES.has(Number(metaCode));

      const rawErrMsg = parsed?.error?.message || `HTTP ${response.status}`;
      return {
        outcome: isTransient ? 'TRANSIENT_FAILURE' : 'PERMANENT_FAILURE',
        provider: this.providerName,
        errorCode: String(metaCode ?? `HTTP_${response.status}`),
        sanitizedMessage: redactSecrets(rawErrMsg).slice(0, 180),
      };
    } catch (err) {
      const isTimeout = err?.name === 'TimeoutError' || err?.name === 'AbortError';
      return {
        outcome: 'TRANSIENT_FAILURE',
        provider: this.providerName,
        errorCode: isTimeout ? 'REQUEST_TIMEOUT' : 'NETWORK_ERROR',
        sanitizedMessage: isTimeout
          ? 'Tempo limite excedido ao contatar WhatsApp Cloud API'
          : redactSecrets(err?.message || 'Falha de rede ao contatar WhatsApp Cloud API').slice(0, 180),
      };
    }
  }
}

export function createAlertGateway(config, fetchImpl = globalThis.fetch) {
  if (config.gatewayMode === 'email' && config.email?.enabled) {
    if (config.email.provider === 'brevo') {
      return new BrevoEmailGateway(config.email, fetchImpl);
    }
    return new ResendEmailGateway(config.email, fetchImpl);
  }
  if (config.gatewayMode === 'whatsapp' && config.whatsapp?.enabled) {
    return new WhatsAppCloudApiGateway(config.whatsapp, fetchImpl);
  }
  if (config.gatewayMode === 'mock' && !config.isProduction) {
    return new MockAlertGateway({ allowExecution: true });
  }
  return new DisabledAlertGateway();
}
