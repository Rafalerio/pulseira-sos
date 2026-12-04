import { loadBackendConfig, redactSecrets, sha256Hex } from './config.mjs';
import { createAlertGateway } from './gateways/alertGateway.mjs';
import { createHttpHandler } from './httpRouter.mjs';
import { ContactVerificationService, ServiceError } from './services/contactVerificationService.mjs';
import { EmailWebhookService } from './services/emailWebhookService.mjs';
import { EmergencyService } from './services/emergencyService.mjs';
import { NotificationQueueService } from './services/notificationQueueService.mjs';
import { WhatsAppWebhookService } from './services/whatsappWebhookService.mjs';
import { FirebaseAdminBackendStorage } from './storage/firebaseAdminStorage.mjs';
import { createFirebaseRestRuntime } from './storage/firebaseRestRuntime.mjs';

const MAX_BODY_BYTES = 1_048_576;
let applicationPromise = null;

function readConfig(env) {
  const mapped = {
    NODE_ENV: 'production',
    FIREBASE_PROJECT_ID: env.FIREBASE_PROJECT_ID || '',
    FIREBASE_DATABASE_URL: env.FIREBASE_DATABASE_URL || '',
    PORTAL_BASE_URL: env.PORTAL_BASE_URL || 'https://pulseira-sos.web.app',
    CORS_ALLOWED_ORIGIN: env.CORS_ALLOWED_ORIGIN || 'https://pulseira-sos.web.app',
    REQUIRE_NON_ANONYMOUS_AUTH: env.REQUIRE_NON_ANONYMOUS_AUTH ?? 'true',
    RATE_LIMIT_PUBLIC_MAX_PER_MIN: env.RATE_LIMIT_PUBLIC_MAX_PER_MIN || '60',
    RATE_LIMIT_OWNER_MAX_PER_MIN: env.RATE_LIMIT_OWNER_MAX_PER_MIN || '120',
    OTP_PEPPER: env.OTP_PEPPER || '',
    OTP_TTL_SECONDS: env.OTP_TTL_SECONDS || '600',
    OTP_MAX_ATTEMPTS: env.OTP_MAX_ATTEMPTS || '5',
    OTP_RESEND_COOLDOWN_SECONDS: env.OTP_RESEND_COOLDOWN_SECONDS || '60',
    OTP_MAX_SENDS_PER_HOUR: env.OTP_MAX_SENDS_PER_HOUR || '5',
    ALERT_GATEWAY_MODE: env.ALERT_GATEWAY_MODE || 'disabled',
    EMAIL_ENABLED: env.EMAIL_ENABLED || 'false',
    EMAIL_PROVIDER: env.EMAIL_PROVIDER || 'resend',
    EMAIL_API_KEY: env.EMAIL_API_KEY || '',
    EMAIL_FROM_ADDRESS: env.EMAIL_FROM_ADDRESS || '',
    EMAIL_FROM_NAME: env.EMAIL_FROM_NAME || 'Pulseira SOS',
    EMAIL_REQUEST_TIMEOUT_MS: env.EMAIL_REQUEST_TIMEOUT_MS || '10000',
    WEBHOOK_MAX_AGE_SECONDS: env.WEBHOOK_MAX_AGE_SECONDS || '900',
    RESEND_WEBHOOK_SECRET: env.RESEND_WEBHOOK_SECRET || '',
    RESEND_WEBHOOK_TOLERANCE_SECONDS: env.RESEND_WEBHOOK_TOLERANCE_SECONDS || '300',
    BREVO_WEBHOOK_AUTH_MODE: env.BREVO_WEBHOOK_AUTH_MODE || 'auto',
    BREVO_WEBHOOK_BEARER_TOKEN: env.BREVO_WEBHOOK_BEARER_TOKEN || '',
    BREVO_WEBHOOK_BASIC_USER: env.BREVO_WEBHOOK_BASIC_USER || '',
    BREVO_WEBHOOK_BASIC_PASS: env.BREVO_WEBHOOK_BASIC_PASS || '',
    BREVO_WEBHOOK_HEADER_NAME: env.BREVO_WEBHOOK_HEADER_NAME || '',
    BREVO_WEBHOOK_HEADER_VALUE: env.BREVO_WEBHOOK_HEADER_VALUE || '',
    EMAIL_WEBHOOK_ALLOW_CUSTOM_HMAC: env.EMAIL_WEBHOOK_ALLOW_CUSTOM_HMAC || 'false',
    EMAIL_WEBHOOK_SECRET: env.EMAIL_WEBHOOK_SECRET || '',
    WHATSAPP_ENABLED: env.WHATSAPP_ENABLED || 'false',
    WHATSAPP_API_VERSION: env.WHATSAPP_API_VERSION || 'v21.0',
    WHATSAPP_PHONE_NUMBER_ID: env.WHATSAPP_PHONE_NUMBER_ID || '',
    WHATSAPP_ACCESS_TOKEN: env.WHATSAPP_ACCESS_TOKEN || '',
    WHATSAPP_APP_SECRET: env.WHATSAPP_APP_SECRET || '',
    WHATSAPP_WEBHOOK_VERIFY_TOKEN: env.WHATSAPP_WEBHOOK_VERIFY_TOKEN || '',
    WHATSAPP_SOS_TEMPLATE_NAME: env.WHATSAPP_SOS_TEMPLATE_NAME || 'pulseira_sos_alerta',
    WHATSAPP_VERIFY_TEMPLATE_NAME: env.WHATSAPP_VERIFY_TEMPLATE_NAME || 'pulseira_sos_codigo',
    WHATSAPP_TEMPLATE_LANGUAGE: env.WHATSAPP_TEMPLATE_LANGUAGE || 'pt_BR',
    WHATSAPP_REQUEST_TIMEOUT_MS: env.WHATSAPP_REQUEST_TIMEOUT_MS || '10000',
    QUEUE_BASE_DELAY_MS: env.QUEUE_BASE_DELAY_MS || '2000',
    QUEUE_MAX_DELAY_MS: env.QUEUE_MAX_DELAY_MS || '60000',
    QUEUE_MAX_ATTEMPTS: env.QUEUE_MAX_ATTEMPTS || '4',
  };
  return loadBackendConfig(mapped);
}

function createNodeRequestAdapter(request, context) {
  const headerObject = {};
  for (const [key, value] of request.headers.entries()) headerObject[key.toLowerCase()] = value;
  const req = {
    url: request.url,
    method: request.method,
    headers: headerObject,
    socket: { remoteAddress: request.headers.get('CF-Connecting-IP') || 'cloudflare' },
    async *[Symbol.asyncIterator]() {
      if (request.method === 'GET' || request.method === 'HEAD' || request.method === 'OPTIONS' || !request.body) return;
      const contentLength = Number(request.headers.get('Content-Length') || 0);
      if (contentLength > MAX_BODY_BYTES) {
        throw new ServiceError(413, 'PAYLOAD_TOO_LARGE', 'Corpo da requisição excedeu o limite permitido');
      }
      const reader = request.body.getReader();
      let total = 0;
      try {
        while (true) {
          const { done, value } = await reader.read();
          if (done) break;
          total += value.byteLength;
          if (total > MAX_BODY_BYTES) {
            throw new ServiceError(413, 'PAYLOAD_TOO_LARGE', 'Corpo da requisição excedeu o limite permitido');
          }
          yield value;
        }
      } finally {
        reader.releaseLock();
      }
    },
  };
  return { req, context };
}

function createNodeResponseAdapter(corsOrigin) {
  let statusCode = 200;
  const headers = new Headers();
  let body = '';
  return {
    writeHead(status, supplied = {}) {
      statusCode = status;
      for (const [key, value] of Object.entries(supplied)) headers.set(key, String(value));
      return this;
    },
    end(value = '') {
      body = value === undefined || value === null ? '' : String(value);
      if (corsOrigin && !headers.has('Access-Control-Allow-Origin')) {
        headers.set('Access-Control-Allow-Origin', corsOrigin);
      }
    },
    toResponse() {
      return new Response(body || null, { status: statusCode, headers });
    },
  };
}

async function createWorkerApplication(env) {
  const config = readConfig(env);
  if (!env.FIREBASE_DATABASE_URL) {
    throw new Error('FIREBASE_DATABASE_URL deve ser configurada com a URL exata do Realtime Database');
  }
  const runtime = await createFirebaseRestRuntime({
    serviceAccountJson: env.FIREBASE_SERVICE_ACCOUNT_JSON,
    projectId: config.firebaseProjectId,
    databaseUrl: config.firebaseDatabaseUrl,
  });
  const storage = new FirebaseAdminBackendStorage(runtime);
  const alertGateway = createAlertGateway(config, fetch);
  const notificationQueue = new NotificationQueueService({ storage, alertGateway, config });
  const contactService = new ContactVerificationService({ storage, alertGateway, config });
  const emergencyService = new EmergencyService({
    storage,
    notificationQueue,
    customTokenSigner: (uid, claims) => runtime.auth.createCustomToken(uid, claims),
    config,
  });
  const webhookService = new WhatsAppWebhookService({ storage, notificationQueue, config });
  const emailWebhookService = new EmailWebhookService({ storage, notificationQueue, config });
  const publicRateLimiter = async ({ key, maxPerMinute, nowMs }) => {
    const bucket = Math.floor(nowMs / 60_000);
    const documentId = sha256Hex(key || 'unknown');
    const reference = runtime.firestore.collection('publicRateLimits').doc(documentId);
    return runtime.firestore.runTransaction(async (transaction) => {
      const snapshot = await transaction.get(reference);
      const previous = snapshot.exists ? snapshot.data() : null;
      const currentCount = previous?.bucket === bucket ? Number(previous.count || 0) : 0;
      if (currentCount >= maxPerMinute) return false;
      transaction.set(reference, {
        bucket,
        count: currentCount + 1,
        updatedAtMs: nowMs,
      });
      return true;
    });
  };

  const handler = createHttpHandler({
    config,
    verifyIdToken: (token) => runtime.auth.verifyIdToken(token, true),
    contactService,
    emergencyService,
    webhookService,
    emailWebhookService,
    publicRateLimiter,
  });

  return {
    config,
    handler,
    async runMaintenanceCycle(nowMs = Date.now()) {
      await emergencyService.expireOverdueSessions(nowMs);
      await notificationQueue.recoverAfterRestart(nowMs);
      await emergencyService.purgeExpiredCoordinates(nowMs);
    },
  };
}

async function getApplication(env) {
  if (!applicationPromise) {
    applicationPromise = createWorkerApplication(env).catch((error) => {
      applicationPromise = null;
      throw error;
    });
  }
  return applicationPromise;
}

export default {
  async fetch(request, env, executionContext) {
    const url = new URL(request.url);
    if (!url.pathname.startsWith('/v1/') && url.pathname !== '/health' && env.ASSETS) {
      return env.ASSETS.fetch(request);
    }

    try {
      const app = await getApplication(env);
      const { req } = createNodeRequestAdapter(request, executionContext);
      const res = createNodeResponseAdapter(app.config.corsAllowedOrigin);
      await app.handler(req, res);
      return res.toResponse();
    } catch (error) {
      console.error('[pulseira-worker-bootstrap]', redactSecrets(error?.message || 'Falha ao iniciar backend'));
      return Response.json(
        { error: 'BACKEND_UNAVAILABLE', message: 'Serviço temporariamente indisponível' },
        { status: 503, headers: { 'Cache-Control': 'no-store', 'X-Content-Type-Options': 'nosniff' } },
      );
    }
  },

  async scheduled(_event, env, executionContext) {
    executionContext.waitUntil((async () => {
      const app = await getApplication(env);
      await app.runMaintenanceCycle();
    })().catch((error) => {
      console.error('[pulseira-worker-maintenance]', redactSecrets(error?.message || 'Falha na manutenção'));
    }));
  },
};
