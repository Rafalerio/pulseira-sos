import { loadBackendConfig, redactSecrets } from "../config.mjs";
import { createAlertGateway } from "../gateways/alertGateway.mjs";
import { createHttpHandler } from "../httpRouter.mjs";
import { ContactVerificationService } from "../services/contactVerificationService.mjs";
import { EmailWebhookService } from "../services/emailWebhookService.mjs";
import { EmergencyService } from "../services/emergencyService.mjs";
import { NotificationQueueService } from "../services/notificationQueueService.mjs";
import { WhatsAppWebhookService } from "../services/whatsappWebhookService.mjs";
import { createFirebaseWorkerRuntime } from "./firebaseRestRuntime.mjs";

let appPromise;

function toNodeRequest(request) {
  const headers = Object.fromEntries(request.headers.entries());
  let bodyPromise;
  return {
    url: request.url,
    method: request.method,
    headers,
    async *[Symbol.asyncIterator]() {
      if (request.method === "GET" || request.method === "HEAD") return;
      bodyPromise ||= request.arrayBuffer();
      const body = await bodyPromise;
      if (body.byteLength) yield Buffer.from(body);
    },
  };
}

function createNodeResponse() {
  let statusCode = 200;
  const headers = {};
  let body = "";
  return {
    writeHead(status, nextHeaders = {}) {
      statusCode = status;
      Object.assign(headers, nextHeaders);
    },
    end(value = "") {
      body = value;
    },
    toResponse() {
      return new Response(body || null, { status: statusCode, headers });
    },
  };
}

async function createApp(env) {
  const config = loadBackendConfig({
    ...env,
    NODE_ENV: "production",
    FIREBASE_PROJECT_ID: env.FIREBASE_PROJECT_ID || "pulseira-sos",
    FIREBASE_DATABASE_URL: env.FIREBASE_DATABASE_URL || "https://pulseira-sos-default-rtdb.firebaseio.com",
  });
  const runtime = await createFirebaseWorkerRuntime(env);
  const storage = runtime.storage;
  const alertGateway = createAlertGateway(config, fetch);
  const notificationQueue = new NotificationQueueService({ storage, alertGateway, config });
  const contactService = new ContactVerificationService({ storage, alertGateway, config });
  const emergencyService = new EmergencyService({
    storage,
    notificationQueue,
    customTokenSigner: runtime.customTokenSigner,
    config,
  });
  const webhookService = new WhatsAppWebhookService({ storage, notificationQueue, config });
  const emailWebhookService = new EmailWebhookService({ storage, notificationQueue, config });
  const handler = createHttpHandler({
    config,
    verifyIdToken: runtime.verifyIdToken,
    contactService,
    emergencyService,
    webhookService,
    emailWebhookService,
  });
  return {
    handler,
    async runMaintenanceCycle(nowMs = Date.now()) {
      await emergencyService.expireOverdueSessions(nowMs);
      await notificationQueue.recoverAfterRestart(nowMs);
      await emergencyService.purgeExpiredCoordinates(nowMs);
    },
  };
}

async function getApp(env) {
  appPromise ||= createApp(env).catch((error) => {
    appPromise = null;
    throw error;
  });
  return appPromise;
}

async function handleApi(request, env) {
  try {
    const app = await getApp(env);
    const req = toNodeRequest(request);
    const res = createNodeResponse();
    await app.handler(req, res);
    return res.toResponse();
  } catch (error) {
    console.error("[pulseira-worker-init]", redactSecrets(error?.message || "Falha ao inicializar backend"));
    return Response.json(
      { error: "BACKEND_UNAVAILABLE", message: "Backend não conseguiu inicializar. Verifique os bindings e segredos." },
      { status: 503, headers: { "Cache-Control": "no-store" } },
    );
  }
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (url.pathname === "/health" || url.pathname.startsWith("/v1/")) {
      return handleApi(request, env);
    }
    if (env.ASSETS) return env.ASSETS.fetch(request);
    return new Response("Pulseira SOS Worker ativo", { status: 200 });
  },

  async scheduled(_controller, env, ctx) {
    ctx.waitUntil((async () => {
      const app = await getApp(env);
      await app.runMaintenanceCycle();
    })().catch((error) => {
      console.error("[pulseira-worker-maintenance]", redactSecrets(error?.message || "Falha na manutenção"));
    }));
  },
};
