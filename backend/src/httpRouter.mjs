import { redactSecrets } from './config.mjs';
import { ServiceError } from './services/contactVerificationService.mjs';

function sendJson(res, statusCode, body, headers = {}) {
  const payload = JSON.stringify(body);
  res.writeHead(statusCode, {
    'Content-Type': 'application/json; charset=utf-8',
    'Cache-Control': 'no-store',
    ...headers,
  });
  res.end(payload);
}

async function readRawBody(req, maxBytes = 1_048_576) {
  const chunks = [];
  let total = 0;
  for await (const chunk of req) {
    const buf = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk);
    total += buf.length;
    if (total > maxBytes) {
      throw new ServiceError(413, 'PAYLOAD_TOO_LARGE', 'Corpo da requisição excedeu o limite permitido');
    }
    chunks.push(buf);
  }
  return Buffer.concat(chunks);
}

export function createHttpHandler({
  config,
  verifyIdToken,
  contactService,
  emergencyService,
  webhookService,
  nowProvider = () => Date.now(),
}) {
  const corsHeaders = {
    'Access-Control-Allow-Origin': config.corsAllowedOrigin || '*',
    'Access-Control-Allow-Methods': 'GET, POST, OPTIONS',
    'Access-Control-Allow-Headers': 'Content-Type, Authorization',
  };

  async function authenticateBearer(req) {
    const authHeader = String(req.headers?.authorization || '');
    if (!authHeader.startsWith('Bearer ')) {
      throw new ServiceError(401, 'MISSING_BEARER_TOKEN', 'Token Bearer de autenticação ausente');
    }
    const idToken = authHeader.slice('Bearer '.length).trim();
    if (!idToken) {
      throw new ServiceError(401, 'EMPTY_BEARER_TOKEN', 'Token Bearer vazio');
    }
    try {
      const decoded = await verifyIdToken(idToken);
      return {
        uid: decoded.uid,
        signInProvider: decoded.firebase?.sign_in_provider || 'google.com',
        email: decoded.email || null,
      };
    } catch (_) {
      throw new ServiceError(401, 'INVALID_ID_TOKEN', 'Token Firebase Auth inválido ou expirado');
    }
  }

  return async function handleRequest(req, res) {
    const nowMs = nowProvider();
    try {
      const parsedUrl = new URL(req.url || '/', 'http://localhost');
      const pathname = parsedUrl.pathname;
      const method = String(req.method || 'GET').toUpperCase();

      if (method === 'OPTIONS') {
        res.writeHead(204, corsHeaders);
        res.end();
        return;
      }

      if (method === 'GET' && pathname === '/health') {
        sendJson(res, 200, {
          ok: true,
          service: 'pulseira-sos-trusted-backend',
          gatewayMode: config.gatewayMode,
          whatsappConfigured: config.whatsapp?.enabled === true,
        }, corsHeaders);
        return;
      }

      // Webhook WhatsApp Cloud API (GET desafio + POST assinado por HMAC X-Hub-Signature-256)
      if (pathname === '/v1/webhooks/whatsapp') {
        if (method === 'GET') {
          const query = Object.fromEntries(parsedUrl.searchParams.entries());
          const challenge = webhookService.verifyChallenge(query);
          res.writeHead(200, { 'Content-Type': 'text/plain; charset=utf-8' });
          res.end(challenge);
          return;
        }
        if (method === 'POST') {
          const rawBuf = await readRawBody(req);
          const signature = req.headers?.['x-hub-signature-256'];
          const result = await webhookService.handleWebhookPost({
            rawBodyBuffer: rawBuf,
            signatureHeader: signature,
            nowMs,
          });
          sendJson(res, 200, result);
          return;
        }
      }

      // Troca pública de link privado por Custom Token do Firebase Auth (sem expor PII)
      if (method === 'POST' && pathname === '/v1/public/tracking/exchange') {
        const rawBuf = await readRawBody(req);
        const body = rawBuf.length ? JSON.parse(rawBuf.toString('utf8')) : {};
        const result = await emergencyService.exchangeTrackingToken(body, nowMs);
        sendJson(res, 200, result, corsHeaders);
        return;
      }

      // Rotas autenticadas do proprietário
      const authCtx = await authenticateBearer(req);

      if (method === 'POST' && pathname === '/v1/devices') {
        const rawBuf = await readRawBody(req);
        const body = rawBuf.length ? JSON.parse(rawBuf.toString('utf8')) : {};
        const device = await emergencyService.syncDevice(authCtx.uid, body, nowMs);
        sendJson(res, 200, device, corsHeaders);
        return;
      }

      if (method === 'POST' && pathname === '/v1/contacts') {
        const rawBuf = await readRawBody(req);
        const body = rawBuf.length ? JSON.parse(rawBuf.toString('utf8')) : {};
        const contact = await contactService.upsertContact(authCtx.uid, body, nowMs);
        sendJson(res, 200, contact, corsHeaders);
        return;
      }

      const verifyReqMatch = pathname.match(/^\/v1\/contacts\/([^/]+)\/verify\/request$/);
      if (method === 'POST' && verifyReqMatch) {
        const contactId = decodeURIComponent(verifyReqMatch[1]);
        const result = await contactService.requestVerification(authCtx.uid, contactId, nowMs);
        sendJson(res, 200, result, corsHeaders);
        return;
      }

      const verifyConfirmMatch = pathname.match(/^\/v1\/contacts\/([^/]+)\/verify\/confirm$/);
      if (method === 'POST' && verifyConfirmMatch) {
        const contactId = decodeURIComponent(verifyConfirmMatch[1]);
        const rawBuf = await readRawBody(req);
        const body = rawBuf.length ? JSON.parse(rawBuf.toString('utf8')) : {};
        const result = await contactService.confirmVerification(authCtx.uid, contactId, body, nowMs);
        sendJson(res, 200, result, corsHeaders);
        return;
      }

      if (method === 'POST' && pathname === '/v1/emergencies') {
        const rawBuf = await readRawBody(req);
        const body = rawBuf.length ? JSON.parse(rawBuf.toString('utf8')) : {};
        const result = await emergencyService.createEmergency(authCtx, body, nowMs);
        sendJson(res, result.idempotentReplay ? 200 : 201, result, corsHeaders);
        return;
      }

      const getEmergencyMatch = pathname.match(/^\/v1\/emergencies\/([^/]+)$/);
      if (method === 'GET' && getEmergencyMatch) {
        const emergencyId = decodeURIComponent(getEmergencyMatch[1]);
        const session = await emergencyService.getEmergencyStatus(authCtx, emergencyId, nowMs);
        sendJson(res, 200, session, corsHeaders);
        return;
      }

      const closeEmergencyMatch = pathname.match(/^\/v1\/emergencies\/([^/]+)\/close$/);
      if (method === 'POST' && closeEmergencyMatch) {
        const emergencyId = decodeURIComponent(closeEmergencyMatch[1]);
        const closed = await emergencyService.closeEmergency(authCtx, emergencyId, nowMs);
        sendJson(res, 200, closed, corsHeaders);
        return;
      }

      sendJson(res, 404, { error: 'NOT_FOUND', message: 'Endpoint não encontrado' }, corsHeaders);
    } catch (err) {
      if (err instanceof ServiceError) {
        sendJson(res, err.statusCode, { error: err.code, message: err.message }, corsHeaders);
        return;
      }
      if (err instanceof SyntaxError) {
        sendJson(res, 400, { error: 'INVALID_JSON', message: 'JSON inválido' }, corsHeaders);
        return;
      }
      console.error('[pulseira-backend-error]', redactSecrets(err?.message || 'Erro interno'));
      sendJson(res, 500, { error: 'INTERNAL_ERROR', message: 'Erro interno no serviço confiável' }, corsHeaders);
    }
  };
}
