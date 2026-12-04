import crypto from 'node:crypto';
import {
  DIGIT_OTP_REGEX,
  E164_REGEX,
  EMAIL_REGEX,
  SAFE_ID_REGEX,
  generateNumericOtp6,
  hmacSha256Hex,
  safeEqualHex,
  sha256Hex,
} from '../config.mjs';

export class ServiceError extends Error {
  constructor(statusCode, code, message) {
    super(message);
    this.statusCode = statusCode;
    this.code = code;
  }
}

const ONE_HOUR_MS = 60 * 60 * 1000;

/**
 * Gerencia cadastro de contatos e verificação de telefone por OTP temporário (HMAC)
 * no backend confiável. O aplicativo Android jamais consegue auto-verificar um contato.
 */
export class ContactVerificationService {
  constructor({ storage, alertGateway, config }) {
    this.storage = storage;
    this.alertGateway = alertGateway;
    this.config = config;
  }

  _otpHmac(verificationId, destination, code) {
    return hmacSha256Hex(
      this.config.otp.pepper,
      `${verificationId}:${destination}:${String(code).trim()}`,
    );
  }

  _primaryDestination(contact) {
    const cleanEmail = String(contact?.email || '').trim().toLowerCase();
    if (EMAIL_REGEX.test(cleanEmail)) return cleanEmail;
    const cleanPhone = String(contact?.phoneE164 || '').trim();
    if (E164_REGEX.test(cleanPhone)) return cleanPhone;
    return '';
  }

  async upsertContact(uid, input, nowMs = Date.now()) {
    const contactId = String(input?.contactId || '').trim();
    const name = String(input?.name || '').trim();
    const email = String(input?.email || '').trim().toLowerCase();
    const phoneE164 = String(input?.phoneE164 || '').trim();
    const notificationOptIn = Boolean(input?.notificationOptIn);
    const isPrimary = Boolean(input?.isPrimary);

    if (!SAFE_ID_REGEX.test(contactId)) {
      throw new ServiceError(400, 'INVALID_CONTACT_ID', 'Identificador do contato inválido');
    }
    if (!name || name.length > 100) {
      throw new ServiceError(400, 'INVALID_CONTACT_NAME', 'Nome do contato inválido');
    }
    if (email && (!EMAIL_REGEX.test(email) || email.length > 254)) {
      throw new ServiceError(400, 'INVALID_CONTACT_EMAIL', 'Endereço de e-mail do contato inválido');
    }
    if (phoneE164 && !E164_REGEX.test(phoneE164)) {
      throw new ServiceError(400, 'INVALID_PHONE_E164', 'Telefone deve estar em formato E.164 válido');
    }
    if (!email && !phoneE164) {
      throw new ServiceError(400, 'INVALID_CONTACT_DESTINATION', 'Informe um e-mail válido para o contato de emergência');
    }

    return this.storage.runTransaction(async (tx) => {
      const existing = await tx.getContact(uid, contactId);
      const allContacts = await tx.listContacts(uid);

      // Segurança obrigatória: cliente nunca define isVerified = true; alterar e-mail ou telefone exige nova verificação
      const sameEmail = (existing?.email || '') === email;
      const samePhone = (existing?.phoneE164 || '') === phoneE164;
      const keptVerified = Boolean(existing && existing.isVerified === true && sameEmail && samePhone);

      if (isPrimary) {
        for (const other of allContacts) {
          if (other.contactId !== contactId && other.isPrimary) {
            await tx.saveContact(uid, other.contactId, {
              ...other,
              isPrimary: false,
              updatedAtMs: nowMs,
            });
          }
        }
      }

      const nextDoc = {
        contactId,
        ownerId: uid,
        name,
        ...(email ? { email } : {}),
        ...(phoneE164 ? { phoneE164 } : {}),
        isVerified: keptVerified,
        notificationOptIn,
        isPrimary,
        createdAtMs: existing?.createdAtMs ?? nowMs,
        updatedAtMs: nowMs,
      };
      await tx.saveContact(uid, contactId, nextDoc);
      return nextDoc;
    });
  }

  async requestVerification(uid, contactId, nowMs = Date.now()) {
    const cleanContactId = String(contactId || '').trim();
    if (!SAFE_ID_REGEX.test(cleanContactId)) {
      throw new ServiceError(400, 'INVALID_CONTACT_ID', 'contactId inválido');
    }

    const prep = await this.storage.runTransaction(async (tx) => {
      const contact = await tx.getContact(uid, cleanContactId);
      if (!contact || contact.ownerId !== uid) {
        throw new ServiceError(404, 'CONTACT_NOT_FOUND', 'Contato não encontrado para o proprietário');
      }
      if (!contact.notificationOptIn) {
        throw new ServiceError(
          400,
          'OPT_IN_REQUIRED',
          'É necessário consentimento prévio (opt-in) antes de verificar o contato',
        );
      }
      const destination = this._primaryDestination(contact);
      if (!destination) {
        throw new ServiceError(400, 'INVALID_CONTACT_DESTINATION', 'Contato sem e-mail válido para verificação');
      }
      if (contact.isVerified) {
        return { alreadyVerified: true, contact };
      }

      const priorList = await tx.listContactVerificationsForOwner(uid);
      const recentWindowStart = nowMs - ONE_HOUR_MS;
      const sendsLastHour = priorList.filter(
        (v) =>
          v.createdAtMs >= recentWindowStart &&
          (v.contactId === cleanContactId ||
            (v.destination || v.phoneE164) === destination),
      );
      if (sendsLastHour.length >= this.config.otp.maxSendsPerHour) {
        throw new ServiceError(
          429,
          'OTP_HOURLY_LIMIT_EXCEEDED',
          'Limite horário de envios de verificação atingido. Aguarde antes de tentar novamente.',
        );
      }

      const lastSent = sendsLastHour.reduce((max, item) => Math.max(max, item.createdAtMs || 0), 0);
      if (lastSent > 0 && nowMs - lastSent < this.config.otp.resendCooldownMs) {
        throw new ServiceError(
          429,
          'OTP_COOLDOWN_ACTIVE',
          'Aguarde alguns segundos antes de solicitar um novo código de verificação.',
        );
      }

      // Revoga desafios pendentes anteriores deste mesmo contato
      for (const old of priorList) {
        if (old.contactId === cleanContactId && old.status === 'PENDING') {
          await tx.saveContactVerification(old.verificationId, {
            ...old,
            status: 'SUPERSEDED',
            updatedAtMs: nowMs,
          });
        }
      }

      const verificationId = `ver_${crypto.randomBytes(12).toString('hex')}`;
      const code = generateNumericOtp6();
      const channel = contact.email ? 'EMAIL' : 'WHATSAPP';
      const record = {
        verificationId,
        ownerId: uid,
        contactId: cleanContactId,
        channel,
        destination,
        ...(contact.email ? { email: contact.email } : {}),
        ...(contact.phoneE164 ? { phoneE164: contact.phoneE164 } : {}),
        codeHmac: this._otpHmac(verificationId, destination, code),
        status: 'PENDING',
        attemptCount: 0,
        maxAttempts: this.config.otp.maxAttempts,
        createdAtMs: nowMs,
        updatedAtMs: nowMs,
        expiresAtMs: nowMs + this.config.otp.ttlMs,
        providerMessageId: null,
      };
      await tx.saveContactVerification(verificationId, record);
      if (typeof tx.saveAuditEvent === 'function') {
        const auditId = `aud_${sha256Hex(`${verificationId}:req`).slice(0, 20)}`;
        await tx.saveAuditEvent(auditId, {
          auditId,
          ownerId: uid,
          contactId: cleanContactId,
          channel,
          eventType: 'CONTACT_VERIFICATION_REQUESTED',
          occurredAtMs: nowMs,
        });
      }
      return { alreadyVerified: false, contact, record, code };
    });

    if (prep.alreadyVerified) {
      return {
        status: 'ALREADY_VERIFIED',
        contactId: prep.contact.contactId,
        isVerified: true,
      };
    }

    const ttlMinutes = Math.max(1, Math.round(this.config.otp.ttlMs / 60_000));
    const gatewayResult =
      prep.record.channel === 'EMAIL' && typeof this.alertGateway.sendEmailVerificationCode === 'function'
        ? await this.alertGateway.sendEmailVerificationCode({
            verificationId: prep.record.verificationId,
            contact: prep.contact,
            code: prep.code,
            ttlMinutes,
          })
        : await this.alertGateway.sendPhoneVerificationCode({
            verificationId: prep.record.verificationId,
            contact: prep.contact,
            code: prep.code,
            ttlMinutes,
          });

    await this.storage.saveContactVerification(prep.record.verificationId, {
      ...prep.record,
      provider: gatewayResult.provider,
      providerMessageId: gatewayResult.providerMessageId || null,
      deliveryOutcome: gatewayResult.outcome,
      errorCode: gatewayResult.errorCode || null,
      updatedAtMs: nowMs,
    });

    if (gatewayResult.outcome !== 'ACCEPTED') {
      throw new ServiceError(
        503,
        gatewayResult.errorCode || 'VERIFICATION_DELIVERY_FAILED',
        gatewayResult.sanitizedMessage || 'Não foi possível enviar o código de verificação',
      );
    }

    return {
      status: 'CODE_SENT',
      verificationId: prep.record.verificationId,
      contactId: prep.contact.contactId,
      expiresAtMs: prep.record.expiresAtMs,
      maxAttempts: prep.record.maxAttempts,
    };
  }

  async confirmVerification(uid, contactId, { verificationId, code }, nowMs = Date.now()) {
    const cleanContactId = String(contactId || '').trim();
    const cleanVerificationId = String(verificationId || '').trim();
    const cleanCode = String(code || '').trim();

    if (!SAFE_ID_REGEX.test(cleanContactId) || !SAFE_ID_REGEX.test(cleanVerificationId) || !DIGIT_OTP_REGEX.test(cleanCode)) {
      throw new ServiceError(400, 'INVALID_OTP_INPUT', 'Informe verificationId válido e código numérico de 6 dígitos');
    }

    const txOutcome = await this.storage.runTransaction(async (tx) => {
      const contact = await tx.getContact(uid, cleanContactId);
      if (!contact || contact.ownerId !== uid) {
        throw new ServiceError(404, 'CONTACT_NOT_FOUND', 'Contato não encontrado');
      }
      const record = await tx.getContactVerification(cleanVerificationId);
      if (!record || record.ownerId !== uid || record.contactId !== cleanContactId) {
        throw new ServiceError(404, 'VERIFICATION_NOT_FOUND', 'Desafio de verificação não encontrado');
      }
      const currentDestination = this._primaryDestination(contact);
      const recordDestination = record.destination || record.phoneE164 || record.email;
      if (record.status === 'VERIFIED') {
        if (currentDestination !== recordDestination) {
          throw new ServiceError(409, 'DESTINATION_CHANGED', 'O endereço do contato foi alterado. Solicite novo código.');
        }
        return { result: { verified: true, contactId: cleanContactId } };
      }
      if (record.status === 'LOCKED') {
        throw new ServiceError(423, 'OTP_LOCKED', 'Limite de tentativas excedido. Solicite novo código.');
      }
      if (record.status !== 'PENDING') {
        throw new ServiceError(409, 'OTP_NOT_ACTIVE', 'Este código não está mais ativo. Solicite um novo.');
      }
      if (nowMs >= record.expiresAtMs) {
        await tx.saveContactVerification(cleanVerificationId, {
          ...record,
          status: 'EXPIRED',
          updatedAtMs: nowMs,
        });
        return { error: new ServiceError(410, 'OTP_EXPIRED', 'Código expirado. Solicite um novo código.') };
      }
      if (currentDestination !== recordDestination) {
        throw new ServiceError(409, 'DESTINATION_CHANGED', 'O endereço do contato foi alterado. Solicite novo código.');
      }

      const nextAttempts = (record.attemptCount || 0) + 1;
      const candidateHmac = this._otpHmac(cleanVerificationId, recordDestination, cleanCode);
      const matches = safeEqualHex(candidateHmac, record.codeHmac);

      if (!matches) {
        const locked = nextAttempts >= (record.maxAttempts || this.config.otp.maxAttempts);
        await tx.saveContactVerification(cleanVerificationId, {
          ...record,
          attemptCount: nextAttempts,
          status: locked ? 'LOCKED' : 'PENDING',
          updatedAtMs: nowMs,
        });
        return {
          error: locked
            ? new ServiceError(423, 'OTP_LOCKED', 'Limite máximo de tentativas excedido. Solicite novo código.')
            : new ServiceError(400, 'OTP_MISMATCH', 'Código de verificação incorreto'),
        };
      }

      await tx.saveContactVerification(cleanVerificationId, {
        ...record,
        attemptCount: nextAttempts,
        status: 'VERIFIED',
        verifiedAtMs: nowMs,
        updatedAtMs: nowMs,
      });
      await tx.saveContact(uid, cleanContactId, {
        ...contact,
        isVerified: true,
        updatedAtMs: nowMs,
      });
      if (typeof tx.saveAuditEvent === 'function') {
        const auditId = `aud_${sha256Hex(`${cleanVerificationId}:ok`).slice(0, 20)}`;
        await tx.saveAuditEvent(auditId, {
          auditId,
          ownerId: uid,
          contactId: cleanContactId,
          channel: record.channel || 'EMAIL',
          eventType: 'CONTACT_VERIFIED',
          occurredAtMs: nowMs,
        });
      }

      return {
        result: {
          verified: true,
          contactId: cleanContactId,
          isVerified: true,
        },
      };
    });

    if (txOutcome?.error) {
      throw txOutcome.error;
    }
    return txOutcome.result;
  }
}
