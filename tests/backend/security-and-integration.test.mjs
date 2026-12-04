import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { Readable } from 'node:stream';
import { afterEach, describe, it } from 'node:test';

import {
  FIXED_COORDINATE_RETENTION_MS,
  MAX_SESSION_DURATION_MS,
  hmacSha256Hex,
  loadBackendConfig,
  redactSecrets,
  safeEqualSecret,
  sha256Hex,
} from '../../backend/src/config.mjs';
import { MockAlertGateway, WhatsAppCloudApiGateway } from '../../backend/src/gateways/alertGateway.mjs';
import { createBackendApplication } from '../../backend/src/server.mjs';
import { SqliteBackendStorage } from '../../backend/src/storage/storagePort.mjs';

const tempDirs = [];

function createTempSqlitePath() {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'pulseira-t09-'));
  tempDirs.push(dir);
  return path.join(dir, 'pulseira.sqlite');
}

afterEach(() => {
  while (tempDirs.length > 0) {
    const dir = tempDirs.pop();
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

function createConfig(overrides = {}) {
  return loadBackendConfig({
    NODE_ENV: 'test',
    PORTAL_BASE_URL: 'https://pulseira-sos.web.app',
    OTP_PEPPER: 'test-pepper-at-least-24-chars-long',
    OTP_TTL_SECONDS: '600',
    OTP_MAX_ATTEMPTS: '5',
    OTP_RESEND_COOLDOWN_SECONDS: '1',
    OTP_MAX_SENDS_PER_HOUR: '5',
    ALERT_GATEWAY_MODE: 'mock',
    WHATSAPP_APP_SECRET: 'test-whatsapp-app-secret-123456',
    WHATSAPP_WEBHOOK_VERIFY_TOKEN: 'VerifyToken_MixedCase_123',
    WEBHOOK_MAX_AGE_SECONDS: '900',
    QUEUE_BASE_DELAY_MS: '100',
    QUEUE_MAX_DELAY_MS: '500',
    QUEUE_MAX_ATTEMPTS: '3',
    ...overrides,
  });
}

async function createHttpHarness({
  dbPath = createTempSqlitePath(),
  alertGatewayOverride = new MockAlertGateway(),
  config = createConfig(),
} = {}) {
  const storage = new SqliteBackendStorage(dbPath);
  const app = await createBackendApplication({
    config,
    storageOverride: storage,
    alertGatewayOverride,
    verifyIdTokenOverride: async (tok) => {
      if (tok === 'jwt-owner-a') return { uid: 'owner-a', firebase: { sign_in_provider: 'google.com' } };
      if (tok === 'jwt-owner-b') return { uid: 'owner-b', firebase: { sign_in_provider: 'password' } };
      if (tok === 'jwt-anon') return { uid: 'anon-1', firebase: { sign_in_provider: 'anonymous' } };
      if (tok === 'jwt-custom-contact') {
        return {
          uid: 'contact-token-sos-evt-1-abc',
          role: 'tracking_contact',
          emergencyId: 'sos-evt-1',
          firebase: { sign_in_provider: 'custom' },
        };
      }
      if (tok === 'jwt-no-provider') return { uid: 'owner-x' };
      throw new Error('invalid token');
    },
    customTokenSignerOverride: async (uid, claims) => `custom.${uid}.${claims.emergencyId}`,
  });

  async function invoke(method, url, body = null, headers = {}) {
    const chunks =
      body !== null ? [typeof body === 'string' || Buffer.isBuffer(body) ? body : JSON.stringify(body)] : [];
    const req = Readable.from(chunks);
    req.method = method;
    req.url = url;
    req.headers = { 'content-type': 'application/json', ...headers };

    let statusCode = 200;
    let responseHeaders = {};
    let rawOut = '';
    const res = {
      writeHead(code, hdrs = {}) {
        statusCode = code;
        responseHeaders = hdrs;
      },
      end(data) {
        rawOut = data ? String(data) : '';
      },
    };
    await app.handler(req, res);
    let json = null;
    try {
      json = rawOut.startsWith('{') ? JSON.parse(rawOut) : null;
    } catch (_) {
      json = null;
    }
    return { statusCode, headers: responseHeaders, json, text: rawOut };
  }

  return { app, storage, invoke };
}

describe('Tarefa 09 — Segurança e Testes Integrados (Backend e Notificações)', () => {
  it('1. Valida configurações seguras de produção (CORS, gateway mock e OTP_PEPPER) e sigilo de logs', () => {
    assert.throws(
      () =>
        loadBackendConfig({
          NODE_ENV: 'production',
          PORTAL_BASE_URL: 'https://pulseira-sos.web.app',
          CORS_ALLOWED_ORIGIN: '*',
          OTP_PEPPER: 'prod-secret-pepper-longer-than-24-chars',
          ALERT_GATEWAY_MODE: 'disabled',
        }),
      /CORS_ALLOWED_ORIGIN=\*/,
    );

    assert.throws(
      () =>
        loadBackendConfig({
          NODE_ENV: 'production',
          PORTAL_BASE_URL: 'https://pulseira-sos.web.app',
          OTP_PEPPER: 'prod-secret-pepper-longer-than-24-chars',
          ALERT_GATEWAY_MODE: 'mock',
        }),
      /mock/,
    );

    const prodCfg = loadBackendConfig({
      NODE_ENV: 'production',
      PORTAL_BASE_URL: 'https://pulseira-sos.web.app',
      OTP_PEPPER: 'prod-secret-pepper-longer-than-24-chars',
      ALERT_GATEWAY_MODE: 'disabled',
    });
    assert.equal(prodCfg.corsAllowedOrigin, 'https://pulseira-sos.web.app');

    // Verificação sensível a maiúsculas/minúsculas para token de webhook
    assert.equal(safeEqualSecret('VerifyToken_MixedCase_123', 'verifytoken_mixedcase_123'), false);
    assert.equal(safeEqualSecret('VerifyToken_MixedCase_123', 'VerifyToken_MixedCase_123'), true);

    const leaked = redactSecrets(
      'https://pulseira-sos.web.app/#token=pSos_1234567890123456789012 Bearer eyJhbGci.payload.sig -23.550520, -46.633308',
    );
    assert.ok(!leaked.includes('pSos_1234567890123456789012'));
    assert.ok(!leaked.includes('eyJhbGci'));
    assert.ok(!leaked.includes('-23.550520'));
  });

  it('2. Bloqueia Custom Token de contato, auth anônima, acesso cruzado, dispositivo não associado e traversal de rota', async () => {
    const { app, invoke } = await createHttpHarness();

    // Token ausente / inválido
    assert.equal((await invoke('POST', '/v1/devices', { deviceId: 'WRIST-01' })).statusCode, 401);
    assert.equal(
      (await invoke('POST', '/v1/devices', { deviceId: 'WRIST-01' }, { authorization: 'Bearer invalid-jwt' })).statusCode,
      401,
    );

    // Custom Auth Token emitido para contato no portal jamais pode acessar rotas de proprietário
    for (const [method, route, payload] of [
      ['POST', '/v1/devices', { deviceId: 'WRIST-01', displayName: 'Pulseira', connectionState: 'CONNECTED' }],
      ['POST', '/v1/contacts', { contactId: 'c1', name: 'Ana', phoneE164: '+5511999990001', notificationOptIn: true, isPrimary: true }],
      ['POST', '/v1/emergencies', { deviceId: 'WRIST-01', eventId: 'evt-1', deviceSequence: 1 }],
      ['GET', '/v1/emergencies/sos-evt-1', null],
      ['POST', '/v1/emergencies/sos-evt-1/close', {}],
    ]) {
      const res = await invoke(method, route, payload, { authorization: 'Bearer jwt-custom-contact' });
      assert.equal(res.statusCode, 403, `${method} ${route} deve rejeitar tracking_contact`);
      assert.equal(res.json.error, 'TRACKING_TOKEN_FORBIDDEN');
      assert.equal(res.headers['X-Content-Type-Options'], 'nosniff');
      assert.equal(res.headers['X-Frame-Options'], 'DENY');
      assert.equal(res.headers['Referrer-Policy'], 'no-referrer');
    }

    // Token anônimo e token sem sign_in_provider explícito também são bloqueados
    assert.equal(
      (await invoke('POST', '/v1/devices', { deviceId: 'WRIST-01', displayName: 'P', connectionState: 'CONNECTED' }, { authorization: 'Bearer jwt-anon' })).statusCode,
      403,
    );
    assert.equal(
      (await invoke('POST', '/v1/devices', { deviceId: 'WRIST-01', displayName: 'P', connectionState: 'CONNECTED' }, { authorization: 'Bearer jwt-no-provider' })).statusCode,
      403,
    );

    // Payload JSON array, JSON quebrado e parâmetro de URI malformado devolvem 400 limpo (nunca 500)
    assert.equal(
      (await invoke('POST', '/v1/devices', '[1,2,3]', { authorization: 'Bearer jwt-owner-a' })).statusCode,
      400,
    );
    assert.equal(
      (await invoke('POST', '/v1/devices', '{broken', { authorization: 'Bearer jwt-owner-a' })).statusCode,
      400,
    );
    assert.equal(
      (await invoke('GET', '/v1/emergencies/%E0%A4%A', null, { authorization: 'Bearer jwt-owner-a' })).statusCode,
      400,
    );
    assert.equal(
      (await invoke('POST', '/v1/devices', { deviceId: '../victim', displayName: 'Evil', connectionState: 'CONNECTED' }, { authorization: 'Bearer jwt-owner-a' })).statusCode,
      400,
    );

    // Owner A associa pulseira e abre emergência
    await invoke(
      'POST',
      '/v1/devices',
      { deviceId: 'PULSEIRA-AABB11223344', displayName: 'Pulseira Dona A', connectionState: 'CONNECTED' },
      { authorization: 'Bearer jwt-owner-a' },
    );

    // Owner B tenta usar a pulseira de A ou abrir emergência com dispositivo não associado
    const crossDeviceSync = await invoke(
      'POST',
      '/v1/devices',
      { deviceId: 'PULSEIRA-AABB11223344', displayName: 'Sequestro', connectionState: 'CONNECTED' },
      { authorization: 'Bearer jwt-owner-b' },
    );
    assert.equal(crossDeviceSync.statusCode, 403);

    const crossEmerg = await invoke(
      'POST',
      '/v1/emergencies',
      { deviceId: 'PULSEIRA-AABB11223344', eventId: 'evt-hijack', deviceSequence: 1 },
      { authorization: 'Bearer jwt-owner-b' },
    );
    assert.equal(crossEmerg.statusCode, 403);

    const unassocEmerg = await invoke(
      'POST',
      '/v1/emergencies',
      { deviceId: 'PULSEIRA-UNASSOCIATED', eventId: 'evt-unassoc', deviceSequence: 1 },
      { authorization: 'Bearer jwt-owner-b' },
    );
    assert.equal(unassocEmerg.statusCode, 404);

    // Owner A abre emergência válida e Owner B não pode ler nem encerrar
    const created = await invoke(
      'POST',
      '/v1/emergencies',
      { deviceId: 'PULSEIRA-AABB11223344', eventId: 'evt-a-01', deviceSequence: 1, protocolVersion: 1 },
      { authorization: 'Bearer jwt-owner-a' },
    );
    assert.equal(created.statusCode, 201);
    const emergencyId = created.json.emergencyId;

    assert.equal(
      (await invoke('GET', `/v1/emergencies/${emergencyId}`, null, { authorization: 'Bearer jwt-owner-b' })).statusCode,
      404,
    );
    assert.equal(
      (await invoke('POST', `/v1/emergencies/${emergencyId}/close`, {}, { authorization: 'Bearer jwt-owner-b' })).statusCode,
      404,
    );

    app.storage.close();
  });

  it('3. Controla ciclo completo: contato elegível vs não autorizado, encerramento, revogação, expiração e expurgo de 24h', async () => {
    const { app, storage, invoke } = await createHttpHarness();
    const t0 = 1_733_200_000_000;

    await storage.saveUser('owner-a', {
      uid: 'owner-a',
      displayName: 'Maria',
      consentAcceptedAtMs: t0 - 10_000,
    });
    await invoke(
      'POST',
      '/v1/devices',
      { deviceId: 'PULSEIRA-112233445566', displayName: 'Pulseira HC-06', connectionState: 'CONNECTED' },
      { authorization: 'Bearer jwt-owner-a' },
    );
    await storage.saveContact('owner-a', 'c-verified', {
      contactId: 'c-verified',
      ownerId: 'owner-a',
      name: 'Contato Autorizado',
      phoneE164: '+5511999990001',
      isVerified: true,
      notificationOptIn: true,
      isPrimary: true,
    });
    await storage.saveContact('owner-a', 'c-no-optin', {
      contactId: 'c-no-optin',
      ownerId: 'owner-a',
      name: 'Sem OptIn',
      phoneE164: '+5511999990002',
      isVerified: true,
      notificationOptIn: false,
      isPrimary: false,
    });
    await storage.saveContact('owner-a', 'c-unverified', {
      contactId: 'c-unverified',
      ownerId: 'owner-a',
      name: 'Nao Verificado',
      phoneE164: '+5511999990003',
      isVerified: false,
      notificationOptIn: true,
      isPrimary: false,
    });

    const res = await invoke(
      'POST',
      '/v1/emergencies',
      { deviceId: 'PULSEIRA-112233445566', eventId: 'evt-sec-cycle', deviceSequence: 1, protocolVersion: 1 },
      { authorization: 'Bearer jwt-owner-a' },
    );
    assert.equal(res.statusCode, 201);
    assert.equal(res.json.deliverySummary.totalEligible, 1);
    assert.equal(res.json.deliverySummary.accepted, 1);
    const token = res.json.trackingUrl.split('#token=')[1];
    const tokenDoc = await storage.getTrackingToken(sha256Hex(token));
    assert.ok(tokenDoc);
    assert.equal(tokenDoc.status, 'ACTIVE');

    // Simula coordenadas gravadas durante SOS ativo
    await storage.patchTrackingSessionRtdb(res.json.emergencyId, (rtdb) => ({
      ...rtdb,
      current: { latitude: -23.55052, longitude: -46.633308, sequence: 1 },
      samples: { 1: { latitude: -23.55052, longitude: -46.633308, sequence: 1 } },
    }));

    // Troca válida de token funciona antes de encerrar
    const ex1 = await invoke('POST', '/v1/public/tracking/exchange', { token });
    assert.equal(ex1.statusCode, 200);

    // Encerramento revoga token imediatamente, preserva retenção fixa de 96h e bloqueia novas trocas
    const closed = await app.emergencyService.closeEmergency(
      { uid: 'owner-a', signInProvider: 'google.com' },
      res.json.emergencyId,
      t0 + 120_000,
    );
    assert.equal(closed.sessionState, 'CLOSED');
    assert.equal(closed.coordinateRetentionUntilMs - closed.endedAtMs, FIXED_COORDINATE_RETENTION_MS);

    await assert.rejects(
      () => app.emergencyService.exchangeTrackingToken({ token }, t0 + 125_000),
      (err) => err.code === 'TOKEN_REVOKED' || err.code === 'SESSION_INACTIVE',
    );

    // Após 96h completas, expurgo remove current e samples do RTDB
    await app.emergencyService.purgeExpiredCoordinates(closed.coordinateRetentionUntilMs - 1);
    assert.ok((await storage.getTrackingSessionRtdb(res.json.emergencyId)).current);
    await app.emergencyService.purgeExpiredCoordinates(closed.coordinateRetentionUntilMs + 1);
    const rtdbAfter = await storage.getTrackingSessionRtdb(res.json.emergencyId);
    assert.equal(rtdbAfter.current, undefined);
    assert.equal(rtdbAfter.samples, undefined);

    // Segunda emergência expirada pelo tempo limite (60 min) também é bloqueada na troca de token
    const created2 = await app.emergencyService.createEmergency(
      { uid: 'owner-a', signInProvider: 'google.com' },
      { deviceId: 'PULSEIRA-112233445566', eventId: 'evt-sec-expire', deviceSequence: 2, protocolVersion: 1 },
      t0,
    );
    const token2 = created2.trackingUrl.split('#token=')[1];
    await assert.rejects(
      () => app.emergencyService.exchangeTrackingToken({ token: token2 }, t0 + MAX_SESSION_DURATION_MS + 1),
      (err) => err.code === 'TOKEN_EXPIRED',
    );

    app.storage.close();
  });

  it('4. Trata timeout no WhatsAppCloudApiGateway, cancela retentativa se sessão encerrar no meio e deduplica webhooks concorrentes', async () => {
    const config = createConfig({
      WHATSAPP_ENABLED: 'true',
      ALERT_GATEWAY_MODE: 'whatsapp',
      WHATSAPP_PHONE_NUMBER_ID: '99887766',
      WHATSAPP_ACCESS_TOKEN: 'EAAG-SECRET-ACCESS',
      WHATSAPP_APP_SECRET: 'super-secret-hmac-key',
      WHATSAPP_REQUEST_TIMEOUT_MS: '150',
    });

    // Timeout na chamada HTTP do provedor -> TRANSIENT_FAILURE com código REQUEST_TIMEOUT sem vazar token
    const timeoutGateway = new WhatsAppCloudApiGateway(config.whatsapp, async () => {
      const err = new Error('The operation was aborted due to timeout Bearer EAAG-SECRET-ACCESS');
      err.name = 'TimeoutError';
      throw err;
    });
    const timeoutOutcome = await timeoutGateway.sendEmergencyAlert({
      contact: { contactId: 'c1', phoneE164: '+5511999990001' },
      message: {
        ownerLabel: 'Maria',
        formattedTime: '04/12/2026 00:00:00',
        trackingUrl: 'https://pulseira-sos.web.app/#token=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',
        bodyText: 'Emergência Pulseira SOS: https://pulseira-sos.web.app/#token=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',
      },
    });
    assert.equal(timeoutOutcome.outcome, 'TRANSIENT_FAILURE');
    assert.equal(timeoutOutcome.errorCode, 'REQUEST_TIMEOUT');
    assert.ok(!timeoutOutcome.sanitizedMessage.includes('EAAG-SECRET-ACCESS'));

    // Encerramento da sessão durante chamada em andamento impede agendamento de nova tentativa
    let releaseGateway;
    const inFlightGate = new Promise((resolve) => {
      releaseGateway = resolve;
    });
    const slowTransientGateway = {
      providerName: 'SLOW_GW',
      async sendEmergencyAlert() {
        await inFlightGate;
        return {
          outcome: 'TRANSIENT_FAILURE',
          provider: 'SLOW_GW',
          errorCode: 'HTTP_503',
          sanitizedMessage: 'Indisponível temporariamente',
        };
      },
    };
    const { app, storage } = await createHttpHarness({
      config: createConfig({ ALERT_GATEWAY_MODE: 'mock' }),
      alertGatewayOverride: slowTransientGateway,
    });
    const t0 = 1_733_200_000_000;
    await storage.saveDevice('WRIST-RACE', {
      deviceId: 'WRIST-RACE',
      ownerId: 'owner-a',
      displayName: 'Pulseira Race',
      connectionState: 'CONNECTED',
      isPrimary: true,
    });
    await storage.saveContact('owner-a', 'c1', {
      contactId: 'c1',
      ownerId: 'owner-a',
      name: 'Contato 1',
      phoneE164: '+5511999990001',
      isVerified: true,
      notificationOptIn: true,
      isPrimary: true,
    });

    const createPromise = app.emergencyService.createEmergency(
      { uid: 'owner-a', signInProvider: 'google.com' },
      { deviceId: 'WRIST-RACE', eventId: 'evt-race-1', deviceSequence: 1, protocolVersion: 1 },
      t0,
    );
    // Aguarda criação da tarefa antes de encerrar a sessão concorrentemente
    await new Promise((r) => setTimeout(r, 25));
    await app.emergencyService.closeEmergency({ uid: 'owner-a', signInProvider: 'google.com' }, 'sos-evt-race-1', t0 + 100);
    releaseGateway();

    const created = await createPromise;
    assert.equal(created.sessionState, 'CLOSED');
    const tasks = await storage.listNotificationTasksByEmergency('sos-evt-race-1');
    assert.equal(tasks[0].queueState, 'CANCELLED_SESSION_ENDED');
    assert.equal(tasks[0].alertState, 'ALERT_FAILED');
    app.storage.close();

    // Webhooks concorrentes idênticos (mesmo wamid/status/timestamp): apenas 1 aplica, outro deduplica atomicamente
    const { app: whApp, storage: whStorage } = await createHttpHarness();
    const whNow = Math.floor(Date.now() / 1000);
    await whStorage.saveEmergencySession('sos-evt-wh', {
      emergencyId: 'sos-evt-wh',
      ownerId: 'owner-a',
      eventId: 'evt-wh',
      deviceId: 'WRIST-WH',
      contactId: 'c1',
      sessionState: 'ACTIVE',
      alertState: 'ALERT_ACCEPTED',
      startedAtMs: (whNow - 30) * 1000,
      expiresAtMs: (whNow + 3500) * 1000,
    });
    await whStorage.saveNotificationTask('task-wh-1', {
      taskId: 'task-wh-1',
      idempotencyKey: 'sos-evt-wh:c1:EMERGENCY_SOS',
      emergencyId: 'sos-evt-wh',
      ownerId: 'owner-a',
      contactId: 'c1',
      queueState: 'DISPATCHED',
      alertState: 'ALERT_ACCEPTED',
      providerMessageId: 'wamid.CONCURRENT.1',
    });

    const rawBody = Buffer.from(
      JSON.stringify({
        entry: [
          {
            changes: [
              {
                value: {
                  statuses: [{ id: 'wamid.CONCURRENT.1', status: 'delivered', timestamp: String(whNow) }],
                },
              },
            ],
          },
        ],
      }),
    );
    const sigHeader = `sha256=${hmacSha256Hex('test-whatsapp-app-secret-123456', rawBody)}`;

    const [r1, r2] = await Promise.all([
      whApp.webhookService.handleWebhookPost({ rawBodyBuffer: rawBody, signatureHeader: sigHeader, nowMs: whNow * 1000 }),
      whApp.webhookService.handleWebhookPost({ rawBodyBuffer: rawBody, signatureHeader: sigHeader, nowMs: whNow * 1000 }),
    ]);
    const appliedCount = [r1, r2].filter((r) => r.results[0]?.applied).length;
    const duplicateCount = [r1, r2].filter((r) => r.results[0]?.duplicate).length;
    assert.equal(appliedCount, 1);
    assert.equal(duplicateCount, 1);
    assert.equal((await whStorage.getEmergencySession('sos-evt-wh')).alertState, 'ALERT_DELIVERED');
    whApp.storage.close();
  });
});
