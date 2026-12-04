import crypto from 'node:crypto';
import {
  DIGIT_OTP_REGEX,
  E164_REGEX,
  SAFE_ID_REGEX,
  generateNumericOtp6,
  hmacSha256Hex,
  safeEqualHex,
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

  _otpHmac(verificationId, phoneE164, code) {
    return hmacSha256Hex(
      this.config.otp.pepper,
      `${verificationId}:${phoneE164}:${String(code).trim()}`,
    );
  }

  async upsertContact(uid, input, nowMs = Date.now()) {
    const contactId = String(input?.contactId || '').trim();
    const name = String(input?.name || '').trim();
    const phoneE164 = String(input?.phoneE164 || '').trim();
    const notificationOptIn = Boolean(input?.notificationOptIn);
    const isPrimary = Boolean(input?.isPrimary);

    if (!SAFE_ID_REGEX.test(contactId)) {
      throw new ServiceError(400, 'INVALID_CONTACT_ID', 'Identificador do contato inválido');
    }
    if (!name || name.length > 100) {
      throw new ServiceError(400, 'INVALID_CONTACT_NAME', 'Nome do contato inválido');
    }
    if (!E164_REGEX.test(phoneE164)) {
      throw new ServiceError(400, 'INVALID_PHONE_E164', 'Telefone deve estar em formato E.164 válido');
    }

    return this.storage.runTransaction(async (tx) => {
      const existing = await tx.getContact(uid, contactId);
      const allContacts = await tx.listContacts(uid);

      // Segurança obrigatória: cliente nunca define isVerified = true; alteração de telefone exige nova verificação
      const keptVerified = Boolean(existing && existing.isVerified === true && existing.phoneE164 === phoneE164);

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
        phoneE164,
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
          'É necessário consentimento prévio (opt-in) antes de verificar o telefone',
        );
      }
      if (contact.isVerified) {
        return { alreadyVerified: true, contact };
      }

      const priorList = await tx.listContactVerificationsForOwner(uid);
      const recentWindowStart = nowMs - ONE_HOUR_MS;
      const sendsLastHour = priorList.filter(
        (v) =>
          v.createdAtMs >= recentWindowStart &&
          (v.contactId === cleanContactId || v.phoneE164 === contact.phoneE164),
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
      const record = {
        verificationId,
        ownerId: uid,
        contactId: cleanContactId,
        phoneE164: contact.phoneE164,
        codeHmac: this._otpHmac(verificationId, contact.phoneE164, code),
        status: 'PENDING',
        attemptCount: 0,
        maxAttempts: this.config.otp.maxAttempts,
        createdAtMs: nowMs,
        updatedAtMs: nowMs,
        expiresAtMs: nowMs + this.config.otp.ttlMs,
        providerMessageId: null,
      };
      await tx.saveContactVerification(verificationId, record);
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
    const gatewayResult = await this.alertGateway.sendPhoneVerificationCode({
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
      if (record.status === 'VERIFIED') {
        if (contact.phoneE164 !== record.phoneE164) {
          throw new ServiceError(409, 'PHONE_CHANGED', 'O telefone do contato foi alterado. Solicite novo código.');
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
      if (contact.phoneE164 !== record.phoneE164) {
        throw new ServiceError(409, 'PHONE_CHANGED', 'O telefone do contato foi alterado. Solicite novo código.');
      }

      const nextAttempts = (record.attemptCount || 0) + 1;
      const candidateHmac = this._otpHmac(cleanVerificationId, record.phoneE164, cleanCode);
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
