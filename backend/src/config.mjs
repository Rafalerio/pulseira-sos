import crypto from 'node:crypto';

export const FIXED_COORDINATE_RETENTION_MS = 24 * 60 * 60 * 1000;
export const MAX_SESSION_DURATION_MS = 60 * 60 * 1000;
export const TOKEN_REGEX = /^[A-Za-z0-9_-]{22,128}$/;
export const E164_REGEX = /^\+[1-9]\d{7,14}$/;
export const EMAIL_REGEX = /^[^\s@]+@[^\s@]+\.[^\s@]{2,}$/;
export const DIGIT_OTP_REGEX = /^\d{6}$/;
export const SAFE_ID_REGEX = /^[A-Za-z0-9_-]{1,64}$/;
export const SAFE_EMERGENCY_ID_REGEX = /^[A-Za-z0-9_-]{1,80}$/;

function parsePositiveInt(raw, fallback, minVal = 1) {
  const num = Number.parseInt(String(raw ?? ''), 10);
  if (!Number.isFinite(num) || num < minVal) return fallback;
  return num;
}

function parseBool(raw, fallback = false) {
  if (raw === undefined || raw === null || raw === '') return fallback;
  return String(raw).trim().toLowerCase() === 'true';
}

export function loadBackendConfig(env = process.env) {
  const nodeEnv = String(env.NODE_ENV || 'development').trim().toLowerCase();
  const isProduction = nodeEnv === 'production';

  const rawGatewayMode = String(env.ALERT_GATEWAY_MODE || 'disabled').trim().toLowerCase();
  if (isProduction && rawGatewayMode === 'mock') {
    throw new Error('ALERT_GATEWAY_MODE=mock é proibido quando NODE_ENV=production');
  }

  const webhookMaxAgeSeconds = parsePositiveInt(env.WEBHOOK_MAX_AGE_SECONDS, 900, 30);

  const emailProvider = String(env.EMAIL_PROVIDER || 'resend').trim().toLowerCase();
  const emailEnabled = parseBool(env.EMAIL_ENABLED, false);
  const legacyEmailWebhookSecret = String(env.EMAIL_WEBHOOK_SECRET || '').trim();
  const emailConfig = {
    enabled: emailEnabled && rawGatewayMode === 'email',
    provider: emailProvider,
    apiKey: String(env.EMAIL_API_KEY || '').trim(),
    fromAddress: String(env.EMAIL_FROM_ADDRESS || '').trim(),
    fromName: String(env.EMAIL_FROM_NAME || 'Pulseira SOS').trim(),
    webhookSecret: legacyEmailWebhookSecret,
    resendWebhookSecret: String(env.RESEND_WEBHOOK_SECRET || legacyEmailWebhookSecret || '').trim(),
    resendWebhookToleranceSeconds: parsePositiveInt(
      env.RESEND_WEBHOOK_TOLERANCE_SECONDS,
      Math.min(webhookMaxAgeSeconds, 300),
      30,
    ),
    brevoWebhookAuthMode: String(env.BREVO_WEBHOOK_AUTH_MODE || 'auto').trim().toLowerCase(),
    brevoWebhookBearerToken: String(
      env.BREVO_WEBHOOK_BEARER_TOKEN || (emailProvider === 'brevo' ? legacyEmailWebhookSecret : '') || '',
    ).trim(),
    brevoWebhookBasicUser: String(env.BREVO_WEBHOOK_BASIC_USER || '').trim(),
    brevoWebhookBasicPass: String(env.BREVO_WEBHOOK_BASIC_PASS || '').trim(),
    brevoWebhookHeaderName: String(env.BREVO_WEBHOOK_HEADER_NAME || '').trim().toLowerCase(),
    brevoWebhookHeaderValue: String(env.BREVO_WEBHOOK_HEADER_VALUE || '').trim(),
    allowCustomProxyHmac: parseBool(env.EMAIL_WEBHOOK_ALLOW_CUSTOM_HMAC, false),
    requestTimeoutMs: parsePositiveInt(env.EMAIL_REQUEST_TIMEOUT_MS, 10_000, 100),
  };

  if (!['auto', 'bearer', 'basic', 'header'].includes(emailConfig.brevoWebhookAuthMode)) {
    throw new Error('BREVO_WEBHOOK_AUTH_MODE deve ser "auto", "bearer", "basic" ou "header"');
  }

  if (rawGatewayMode === 'email' && emailEnabled) {
    if (!['resend', 'brevo'].includes(emailConfig.provider)) {
      throw new Error('EMAIL_PROVIDER deve ser "resend" ou "brevo"');
    }
    if (!emailConfig.apiKey || !EMAIL_REGEX.test(emailConfig.fromAddress)) {
      throw new Error(
        'EMAIL_API_KEY e EMAIL_FROM_ADDRESS válido são obrigatórios quando ALERT_GATEWAY_MODE=email e EMAIL_ENABLED=true',
      );
    }
  }

  const whatsappEnabled = parseBool(env.WHATSAPP_ENABLED, false);
  const whatsappConfig = {
    enabled: whatsappEnabled && rawGatewayMode === 'whatsapp',
    apiVersion: String(env.WHATSAPP_API_VERSION || 'v21.0').trim(),
    phoneNumberId: String(env.WHATSAPP_PHONE_NUMBER_ID || '').trim(),
    accessToken: String(env.WHATSAPP_ACCESS_TOKEN || '').trim(),
    appSecret: String(env.WHATSAPP_APP_SECRET || '').trim(),
    webhookVerifyToken: String(env.WHATSAPP_WEBHOOK_VERIFY_TOKEN || '').trim(),
    sosTemplateName: String(env.WHATSAPP_SOS_TEMPLATE_NAME || 'pulseira_sos_alerta').trim(),
    verifyTemplateName: String(env.WHATSAPP_VERIFY_TEMPLATE_NAME || 'pulseira_sos_codigo').trim(),
    templateLanguage: String(env.WHATSAPP_TEMPLATE_LANGUAGE || 'pt_BR').trim(),
    requestTimeoutMs: parsePositiveInt(env.WHATSAPP_REQUEST_TIMEOUT_MS, 10_000, 100),
  };

  if (rawGatewayMode === 'whatsapp' && whatsappEnabled) {
    if (!whatsappConfig.phoneNumberId || !whatsappConfig.accessToken || !whatsappConfig.appSecret) {
      throw new Error(
        'WHATSAPP_PHONE_NUMBER_ID, WHATSAPP_ACCESS_TOKEN e WHATSAPP_APP_SECRET são obrigatórios com gateway WhatsApp ativo',
      );
    }
  }

  const otpPepper = String(env.OTP_PEPPER || 'dev-only-otp-pepper-change-in-production').trim();
  if (isProduction && (otpPepper.length < 24 || otpPepper.startsWith('dev-only') || otpPepper.startsWith('replace-with'))) {
    throw new Error('OTP_PEPPER seguro é obrigatório em NODE_ENV=production');
  }

  const portalBaseUrl = String(env.PORTAL_BASE_URL || 'https://pulseira-sos.web.app').trim().replace(/\/+$/, '');
  const rawCors = String(env.CORS_ALLOWED_ORIGIN || '').trim();
  if (isProduction && rawCors === '*') {
    throw new Error('CORS_ALLOWED_ORIGIN=* é proibido quando NODE_ENV=production');
  }
  const corsAllowedOrigin = isProduction ? (rawCors || portalBaseUrl) : (rawCors || '*');

  return {
    nodeEnv,
    isProduction,
    port: parsePositiveInt(env.PORT, 8080, 1),
    firebaseProjectId: String(env.FIREBASE_PROJECT_ID || 'pulseira-sos').trim(),
    firebaseDatabaseUrl: String(env.FIREBASE_DATABASE_URL || 'https://pulseira-sos-default-rtdb.firebaseio.com').trim(),
    firebaseServiceAccountPath: String(env.FIREBASE_SERVICE_ACCOUNT_PATH || '').trim(),
    portalBaseUrl,
    corsAllowedOrigin,
    requireNonAnonymousAuth: parseBool(env.REQUIRE_NON_ANONYMOUS_AUTH, true),
    otp: {
      pepper: otpPepper,
      ttlMs: parsePositiveInt(env.OTP_TTL_SECONDS, 600, 30) * 1000,
      maxAttempts: parsePositiveInt(env.OTP_MAX_ATTEMPTS, 5, 1),
      resendCooldownMs: parsePositiveInt(env.OTP_RESEND_COOLDOWN_SECONDS, 60, 0) * 1000,
      maxSendsPerHour: parsePositiveInt(env.OTP_MAX_SENDS_PER_HOUR, 5, 1),
    },
    gatewayMode: rawGatewayMode,
    email: emailConfig,
    whatsapp: whatsappConfig,
    webhookMaxAgeSeconds,
    rateLimit: {
      publicTrackingMaxPerMinute: parsePositiveInt(env.RATE_LIMIT_PUBLIC_MAX_PER_MIN, 60, 1),
      ownerMaxPerMinute: parsePositiveInt(env.RATE_LIMIT_OWNER_MAX_PER_MIN, 120, 1),
    },
    queue: {
      baseDelayMs: parsePositiveInt(env.QUEUE_BASE_DELAY_MS, 2000, 10),
      maxDelayMs: parsePositiveInt(env.QUEUE_MAX_DELAY_MS, 60000, 100),
      maxAttempts: parsePositiveInt(env.QUEUE_MAX_ATTEMPTS, 4, 1),
    },
    sqliteStoragePath: String(env.SQLITE_STORAGE_PATH || './data/pulseira-backend.sqlite').trim(),
  };
}

export function sha256Hex(input) {
  return crypto.createHash('sha256').update(String(input), 'utf8').digest('hex');
}

export function hmacSha256Hex(secret, input) {
  return crypto.createHmac('sha256', String(secret)).update(input).digest('hex');
}

export function safeEqualHex(a, b) {
  if (typeof a !== 'string' || typeof b !== 'string') return false;
  const cleanA = a.trim().toLowerCase();
  const cleanB = b.trim().toLowerCase();
  if (cleanA.length === 0 || cleanA.length !== cleanB.length) return false;
  const bufA = Buffer.from(cleanA, 'utf8');
  const bufB = Buffer.from(cleanB, 'utf8');
  return bufA.length === bufB.length && crypto.timingSafeEqual(bufA, bufB);
}

export function safeEqualSecret(a, b) {
  if (typeof a !== 'string' || typeof b !== 'string') return false;
  if (a.length === 0 || b.length === 0) return false;
  const bufA = Buffer.from(a, 'utf8');
  const bufB = Buffer.from(b, 'utf8');
  return bufA.length === bufB.length && crypto.timingSafeEqual(bufA, bufB);
}

export function generateAccessToken256() {
  return crypto.randomBytes(32).toString('base64url');
}

export function generateNumericOtp6() {
  const value = crypto.randomInt(0, 1_000_000);
  return String(value).padStart(6, '0');
}

export function maskPhoneE164(phone) {
  const clean = String(phone || '').trim();
  if (clean.length <= 6) return '***';
  return `${clean.slice(0, 5)}***${clean.slice(-4)}`;
}

export function maskEmail(email) {
  const clean = String(email || '').trim().toLowerCase();
  const atIdx = clean.indexOf('@');
  if (atIdx <= 0) return '***';
  const local = clean.slice(0, atIdx);
  const domain = clean.slice(atIdx + 1);
  const visibleLocal = local.length <= 2 ? local[0] : local.slice(0, 2);
  return `${visibleLocal}***@${domain}`;
}

export function redactSecrets(message) {
  return String(message || '')
    .replace(/(#token=|\?token=)([A-Za-z0-9_-]+)/gi, '$1[REDACTED]')
    .replace(/(Bearer\s+)[A-Za-z0-9._-]+/gi, '$1[REDACTED]')
    .replace(/(Basic\s+)[A-Za-z0-9+/=]+/gi, '$1[REDACTED]')
    .replace(/(api[-_]?key\s*[:=]\s*)[A-Za-z0-9._-]+/gi, '$1[REDACTED]')
    .replace(/\b(re_[A-Za-z0-9_-]{8,}|xkeysib-[A-Za-z0-9_-]{8,}|whsec_[A-Za-z0-9+/=_-]{8,})\b/g, '[REDACTED]')
    .replace(/(access_token=)[^&\s]+/gi, '$1[REDACTED]')
    .replace(/("customToken"\s*:\s*")[^"]+(")/gi, '$1[REDACTED]$2')
    .replace(/(sha256=)[0-9a-f]{16,}/gi, '$1[REDACTED]')
    .replace(/(-?\d{1,2}\.\d{4,},\s*-?\d{1,3}\.\d{4,})/g, '[COORDS_REDACTED]');
}
