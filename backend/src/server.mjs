import http from 'node:http';
import { pathToFileURL } from 'node:url';
import { loadBackendConfig, redactSecrets } from './config.mjs';
import { createAlertGateway } from './gateways/alertGateway.mjs';
import { createHttpHandler } from './httpRouter.mjs';
import { ContactVerificationService } from './services/contactVerificationService.mjs';
import { EmailWebhookService } from './services/emailWebhookService.mjs';
import { EmergencyService } from './services/emergencyService.mjs';
import { NotificationQueueService } from './services/notificationQueueService.mjs';
import { WhatsAppWebhookService } from './services/whatsappWebhookService.mjs';
import {
  FirebaseAdminBackendStorage,
  createFirebaseAdminRuntime,
} from './storage/firebaseAdminStorage.mjs';
import { SqliteBackendStorage } from './storage/storagePort.mjs';

export async function createBackendApplication({
  config = loadBackendConfig(process.env),
  storageOverride = null,
  alertGatewayOverride = null,
  verifyIdTokenOverride = null,
  customTokenSignerOverride = null,
  fetchImpl = globalThis.fetch,
} = {}) {
  let storage = storageOverride;
  let verifyIdToken = verifyIdTokenOverride;
  let customTokenSigner = customTokenSignerOverride;

  if (!storage || !verifyIdToken || !customTokenSigner) {
    const useFirebaseAdmin =
      Boolean(config.firebaseServiceAccountPath || process.env.GOOGLE_APPLICATION_CREDENTIALS);
    if (useFirebaseAdmin) {
      const runtime = await createFirebaseAdminRuntime(config);
      storage = storage || new FirebaseAdminBackendStorage(runtime);
      verifyIdToken = verifyIdToken || ((idToken) => runtime.auth.verifyIdToken(idToken, true));
      customTokenSigner = customTokenSigner || ((uid, claims) => runtime.auth.createCustomToken(uid, claims));
    } else {
      if (config.isProduction) {
        throw new Error(
          'FIREBASE_SERVICE_ACCOUNT_PATH ou GOOGLE_APPLICATION_CREDENTIALS é obrigatório em NODE_ENV=production',
        );
      }
      storage = storage || new SqliteBackendStorage(config.sqliteStoragePath);
      verifyIdToken =
        verifyIdToken ||
        (async () => {
          throw new Error('Firebase Admin Auth não configurado neste ambiente local');
        });
      customTokenSigner =
        customTokenSigner ||
        (async () => {
          throw new Error('Firebase Admin Custom Token não configurado neste ambiente local');
        });
    }
  }

  const alertGateway = alertGatewayOverride || createAlertGateway(config, fetchImpl);
  const notificationQueue = new NotificationQueueService({ storage, alertGateway, config });
  const contactService = new ContactVerificationService({ storage, alertGateway, config });
  const emergencyService = new EmergencyService({
    storage,
    notificationQueue,
    customTokenSigner,
    config,
  });
  const webhookService = new WhatsAppWebhookService({
    storage,
    notificationQueue,
    config,
  });
  const emailWebhookService = new EmailWebhookService({
    storage,
    notificationQueue,
    config,
  });

  const handler = createHttpHandler({
    config,
    verifyIdToken,
    contactService,
    emergencyService,
    webhookService,
    emailWebhookService,
  });

  return {
    config,
    storage,
    alertGateway,
    notificationQueue,
    contactService,
    emergencyService,
    webhookService,
    emailWebhookService,
    handler,
    async runMaintenanceCycle(nowMs = Date.now()) {
      await emergencyService.expireOverdueSessions(nowMs);
      await notificationQueue.recoverAfterRestart(nowMs);
      await emergencyService.purgeExpiredCoordinates(nowMs);
    },
  };
}

const isMainEntrypoint =
  process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href;

if (isMainEntrypoint) {
  const app = await createBackendApplication();
  await app.runMaintenanceCycle();

  const server = http.createServer((req, res) => {
    app.handler(req, res);
  });

  const intervalId = setInterval(() => {
    app.runMaintenanceCycle().catch((err) => {
      console.error('[pulseira-worker-error]', redactSecrets(err?.message || 'Erro no worker'));
    });
  }, 15_000);

  server.listen(app.config.port, () => {
    console.log(
      `[pulseira-backend] escutando na porta ${app.config.port} (project=${app.config.firebaseProjectId}, gateway=${app.config.gatewayMode}, email=${app.config.email.enabled}, whatsapp=${app.config.whatsapp.enabled})`,
    );
  });

  process.on('SIGTERM', () => {
    clearInterval(intervalId);
    server.close(() => process.exit(0));
  });
}
