import { redactSecrets } from './config.mjs';
import { ServiceError } from './services/contactVerificationService.mjs';

const SECURITY_HEADERS = {
  'X-Content-Type-Options': 'nosniff',
  'X-Frame-Options': 'DENY',
  'Referrer-Policy': 'no-referrer',
};

function sendJson(res, statusCode, body, headers = {}) {
  const payload = JSON.stringify(body);
  res.writeHead(statusCode, {
    'Content-Type': 'application/json; charset=utf-8',
    'Cache-Control': 'no-store',
    ...SECURITY_HEADERS,
    ...headers,
  });
  res.end(payload);
}

function safeDecodePathParam(raw) {
  try {
    return decodeURIComponent(raw);
  } catch (_) {
    throw new ServiceError(400, 'INVALID_PATH_PARAM', 'Parâmetro de rota malformado');
  }
}

function parseJsonObject(rawBuf) {
  if (!rawBuf.length) return {};
  const parsed = JSON.parse(rawBuf.toString('utf8'));
  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
    throw new ServiceError(400, 'INVALID_JSON_OBJECT', 'Corpo JSON deve ser um objeto');
  }
  return parsed;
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
  emailWebhookService = null,
  publicRateLimiter = null,
  nowProvider = () => Date.now(),
}) {
  const corsHeaders = {
    'Access-Control-Allow-Origin': config.corsAllowedOrigin || '*',
    'Access-Control-Allow-Methods': 'GET, POST, OPTIONS',
    'Access-Control-Allow-Headers': 'Content-Type, Authorization',
  };
  const publicRateBuckets = new Map();

  async function enforcePublicRateLimit(req, nowMs) {
    const maxPerMinute = config.rateLimit?.publicTrackingMaxPerMinute || 60;
    const key = String(req.headers?.['cf-connecting-ip'] || req.headers?.['x-forwarded-for'] || req.socket?.remoteAddress || 'local')
      .split(',')[0]
      .trim();
    if (typeof publicRateLimiter === 'function') {
      const allowed = await publicRateLimiter({ key, maxPerMinute, nowMs });
      if (!allowed) {
        throw new ServiceError(429, 'RATE_LIMIT_EXCEEDED', 'Limite temporário de requisições excedido');
      }
      return;
    }
    const cutoff = nowMs - 60_000;
    const prev = (publicRateBuckets.get(key) || []).filter((ts) => ts > cutoff);
    if (prev.length >= maxPerMinute) {
      throw new ServiceError(429, 'RATE_LIMIT_EXCEEDED', 'Limite temporário de requisições excedido');
    }
    prev.push(nowMs);
    publicRateBuckets.set(key, prev);
  }

  async function authenticateBearer(req) {
    const authHeader = String(req.headers?.authorization || '');
    if (!authHeader.startsWith('Bearer ')) {
      throw new ServiceError(401, 'MISSING_BEARER_TOKEN', 'Token Bearer de autenticação ausente');
    }
    const idToken = authHeader.slice('Bearer '.length).trim();
    if (!idToken) {
      throw new ServiceError(401, 'EMPTY_BEARER_TOKEN', 'Token Bearer vazio');
    }
    let decoded;
    try {
      decoded = await verifyIdToken(idToken);
    } catch (_) {
      throw new ServiceError(401, 'INVALID_ID_TOKEN', 'Token Firebase Auth inválido ou expirado');
    }

    if (!decoded || typeof decoded.uid !== 'string' || !decoded.uid.trim()) {
      throw new ServiceError(401, 'INVALID_ID_TOKEN', 'Token Firebase Auth sem identificador de usuário');
    }

    const signInProvider = decoded.firebase?.sign_in_provider || 'unknown';
    if (decoded.role === 'tracking_contact' || signInProvider === 'custom') {
      throw new ServiceError(
        403,
        'TRACKING_TOKEN_FORBIDDEN',
        'Token temporário de acompanhamento não tem permissão administrativa ou de proprietário',
      );
    }
    if (config.requireNonAnonymousAuth && (signInProvider === 'anonymous' || signInProvider === 'unknown')) {
      throw new ServiceError(
        403,
        'ANONYMOUS_OR_UNVERIFIED_PROVIDER_FORBIDDEN',
        'Provedor de autenticação não autorizado para operações do proprietário',
      );
    }

    return {
      uid: decoded.uid.trim(),
      role: decoded.role || null,
      signInProvider,
      email: decoded.email || null,
    };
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
          emailConfigured: config.email?.enabled === true,
          emailProvider: config.email?.provider || 'resend',
          whatsappConfigured: config.whatsapp?.enabled === true,
        }, corsHeaders);
        return;
      }

      // Webhook autenticado de entregas de e-mail (geral ou específico por provedor: Resend/Svix e Brevo)
      if (
        method === 'POST' &&
        (pathname === '/v1/webhooks/email' ||
          pathname === '/v1/webhooks/email/resend' ||
          pathname === '/v1/webhooks/email/brevo')
      ) {
        if (!emailWebhookService) {
          throw new ServiceError(503, 'EMAIL_WEBHOOK_UNAVAILABLE', 'Serviço de webhook de e-mail não configurado');
        }
        const rawBuf = await readRawBody(req);
        const providerOverride = pathname.endsWith('/resend')
          ? 'resend'
          : pathname.endsWith('/brevo')
            ? 'brevo'
            : null;
        const result = await emailWebhookService.handleWebhookPost({
          rawBodyBuffer: rawBuf,
          headers: req.headers || {},
          providerOverride,
          nowMs,
        });
        sendJson(res, 200, result);
        return;
      }

      // Webhook WhatsApp Cloud API (GET desafio + POST assinado por HMAC X-Hub-Signature-256)
      if (pathname === '/v1/webhooks/whatsapp') {
        if (method === 'GET') {
          const query = Object.fromEntries(parsedUrl.searchParams.entries());
          const challenge = webhookService.verifyChallenge(query);
          res.writeHead(200, {
            'Content-Type': 'text/plain; charset=utf-8',
            'Cache-Control': 'no-store',
            ...SECURITY_HEADERS,
          });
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
        await enforcePublicRateLimit(req, nowMs);
        const rawBuf = await readRawBody(req);
        const body = parseJsonObject(rawBuf);
        const result = await emergencyService.exchangeTrackingToken(body, nowMs);
        sendJson(res, 200, result, corsHeaders);
        return;
      }

      // Consulta pública sanitizada de snapshot da sessão ativa (usada quando portal opera em fallback via backend)
      if (method === 'POST' && pathname === '/v1/public/tracking/snapshot') {
        await enforcePublicRateLimit(req, nowMs);
        const rawBuf = await readRawBody(req);
        const body = parseJsonObject(rawBuf);
        const result = await emergencyService.getPublicTrackingSnapshot(body, nowMs);
        sendJson(res, 200, result, corsHeaders);
        return;
      }

      // Rotas autenticadas do proprietário
      const authCtx = await authenticateBearer(req);

      if (method === 'POST' && pathname === '/v1/devices') {
        const rawBuf = await readRawBody(req);
        const body = parseJsonObject(rawBuf);
        const device = await emergencyService.syncDevice(authCtx.uid, body, nowMs);
        sendJson(res, 200, device, corsHeaders);
        return;
      }

      if (method === 'POST' && pathname === '/v1/contacts') {
        const rawBuf = await readRawBody(req);
        const body = parseJsonObject(rawBuf);
        const contact = await contactService.upsertContact(authCtx.uid, body, nowMs);
        sendJson(res, 200, contact, corsHeaders);
        return;
      }

      const verifyReqMatch = pathname.match(/^\/v1\/contacts\/([^/]+)\/verify\/request$/);
      if (method === 'POST' && verifyReqMatch) {
        const contactId = safeDecodePathParam(verifyReqMatch[1]);
        const result = await contactService.requestVerification(authCtx.uid, contactId, nowMs);
        sendJson(res, 200, result, corsHeaders);
        return;
      }

      const verifyConfirmMatch = pathname.match(/^\/v1\/contacts\/([^/]+)\/verify\/confirm$/);
      if (method === 'POST' && verifyConfirmMatch) {
        const contactId = safeDecodePathParam(verifyConfirmMatch[1]);
        const rawBuf = await readRawBody(req);
        const body = parseJsonObject(rawBuf);
        const result = await contactService.confirmVerification(authCtx.uid, contactId, body, nowMs);
        sendJson(res, 200, result, corsHeaders);
        return;
      }

      if (method === 'POST' && pathname === '/v1/emergencies') {
        const rawBuf = await readRawBody(req);
        const body = parseJsonObject(rawBuf);
        const result = await emergencyService.createEmergency(authCtx, body, nowMs);
        sendJson(res, result.idempotentReplay ? 200 : 201, result, corsHeaders);
        return;
      }

      const getEmergencyMatch = pathname.match(/^\/v1\/emergencies\/([^/]+)$/);
      if (method === 'GET' && getEmergencyMatch) {
        const emergencyId = safeDecodePathParam(getEmergencyMatch[1]);
        const session = await emergencyService.getEmergencyStatus(authCtx, emergencyId, nowMs);
        sendJson(res, 200, session, corsHeaders);
        return;
      }

      const closeEmergencyMatch = pathname.match(/^\/v1\/emergencies\/([^/]+)\/close$/);
      if (method === 'POST' && closeEmergencyMatch) {
        const emergencyId = safeDecodePathParam(closeEmergencyMatch[1]);
        const closed = await emergencyService.closeEmergency(authCtx, emergencyId, nowMs);
        sendJson(res, 200, closed, corsHeaders);
        return;
      }

      const publishLocationMatch = pathname.match(/^\/v1\/emergencies\/([^/]+)\/location$/);
      if (method === 'POST' && publishLocationMatch) {
        const emergencyId = safeDecodePathParam(publishLocationMatch[1]);
        const rawBuf = await readRawBody(req);
        const body = parseJsonObject(rawBuf);
        const published = await emergencyService.publishLocation(authCtx, emergencyId, body, nowMs);
        sendJson(res, 200, published, corsHeaders);
        return;
      }

      const listNotifMatch = pathname.match(/^\/v1\/emergencies\/([^/]+)\/notifications$/);
      if (method === 'GET' && listNotifMatch) {
        const emergencyId = safeDecodePathParam(listNotifMatch[1]);
        const report = await emergencyService.getEmergencyNotifications(authCtx, emergencyId);
        sendJson(res, 200, report, corsHeaders);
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
