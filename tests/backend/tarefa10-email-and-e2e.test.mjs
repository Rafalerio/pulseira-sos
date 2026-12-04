import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { Readable } from 'node:stream';
import { afterEach, describe, it } from 'node:test';

import {
  FIXED_COORDINATE_RETENTION_MS,
  loadBackendConfig,
} from '../../backend/src/config.mjs';
import { MockAlertGateway } from '../../backend/src/gateways/alertGateway.mjs';
import {
  BrevoEmailGateway,
  ResendEmailGateway,
  buildEmergencyEmailPayload,
  buildEmailVerificationPayload,
} from '../../backend/src/gateways/emailGateway.mjs';
import { createBackendApplication } from '../../backend/src/server.mjs';
import { signResendSvixPayload } from '../../backend/src/services/emailWebhookService.mjs';
import { SqliteBackendStorage } from '../../backend/src/storage/storagePort.mjs';

const tempDirs = [];

function createTempSqlitePath() {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'pulseira-t10-'));
  tempDirs.push(dir);
  return path.join(dir, 'pulseira.sqlite');
}

afterEach(() => {
  while (tempDirs.length > 0) {
    const dir = tempDirs.pop();
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

function createEmailTestConfig(overrides = {}) {
  return loadBackendConfig({
    NODE_ENV: 'test',
    PORTAL_BASE_URL: 'https://pulseira-sos.web.app',
    OTP_PEPPER: 'test-pepper-at-least-24-chars-long',
    OTP_TTL_SECONDS: '600',
    OTP_MAX_ATTEMPTS: '5',
    OTP_RESEND_COOLDOWN_SECONDS: '1',
    OTP_MAX_SENDS_PER_HOUR: '5',
    ALERT_GATEWAY_MODE: 'mock',
    EMAIL_PROVIDER: 'resend',
    RESEND_WEBHOOK_SECRET: `whsec_${Buffer.from('pulseira-sos-resend-svix-secret-32b').toString('base64')}`,
    RESEND_WEBHOOK_TOLERANCE_SECONDS: '300',
    WEBHOOK_MAX_AGE_SECONDS: '900',
    QUEUE_BASE_DELAY_MS: '80',
    QUEUE_MAX_DELAY_MS: '400',
    QUEUE_MAX_ATTEMPTS: '3',
    RATE_LIMIT_PUBLIC_TRACKING_MAX: '20',
    RATE_LIMIT_PUBLIC_TRACKING_WINDOW_MS: '60000',
    ...overrides,
  });
}

async function createHttpHarness({
  dbPath = createTempSqlitePath(),
  alertGatewayOverride = new MockAlertGateway(),
  config = createEmailTestConfig(),
} = {}) {
  const storage = new SqliteBackendStorage(dbPath);
  const app = await createBackendApplication({
    config,
    storageOverride: storage,
    alertGatewayOverride,
    verifyIdTokenOverride: async (tok) => {
      if (tok === 'jwt-owner-a') return { uid: 'owner-a', firebase: { sign_in_provider: 'google.com' } };
      if (tok === 'jwt-owner-b') return { uid: 'owner-b', firebase: { sign_in_provider: 'password' } };
      throw new Error('invalid token');
    },
    customTokenSignerOverride: async (uid, claims) => `custom.${uid}.${claims.emergencyId}`,
  });

  async function invoke(method, url, body = null, headers = {}, remoteAddress = '198.51.100.10') {
    const chunks =
      body !== null ? [typeof body === 'string' || Buffer.isBuffer(body) ? body : JSON.stringify(body)] : [];
    const req = Readable.from(chunks);
    req.method = method;
    req.url = url;
    req.socket = { remoteAddress };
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
        if (data) rawOut += Buffer.isBuffer(data) ? data.toString('utf8') : String(data);
      },
    };
    await app.handler(req, res);
    let json = null;
    try {
      json = rawOut ? JSON.parse(rawOut) : null;
    } catch (_) {
      json = rawOut;
    }
    return { statusCode, headers: responseHeaders, json, rawOut };
  }

  return { app, storage, invoke };
}

describe('Tarefa 10 — Notificações por E-mail, Webhooks, Snapshot Público e Fluxo E2E', () => {
  it('1. Constrói payloads de e-mail em português sem coordenadas e valida gateways Resend e Brevo sem vazar chaves', async () => {
    const payload = buildEmergencyEmailPayload({
      triggeredAtMs: 1_700_000_000_000,
      trackingUrl: 'https://pulseira-sos.web.app/#token=pSos_AbCdEfGh1234567890',
    });
    assert.equal(payload.subject, 'Alerta de emergência — Pulseira SOS');
    assert.ok(payload.text.includes('Um contato de segurança acionou uma emergência pela Pulseira SOS.'));
    assert.ok(payload.text.includes('https://pulseira-sos.web.app/#token=pSos_AbCdEfGh1234567890'));
    assert.ok(!/-?\d{1,2}\.\d{4,}/.test(payload.text));
    assert.ok(!/-?\d{1,2}\.\d{4,}/.test(payload.html));

    const otpPayload = buildEmailVerificationPayload({ code: '123456', ttlMinutes: 10 });
    assert.ok(otpPayload.text.includes('123456'));

    const resendGw = new ResendEmailGateway(
      {
        enabled: true,
        provider: 'resend',
        apiKey: 're_live_secret_super_token_999',
        fromAddress: 'alertas@pulseirasos.edu.br',
        fromName: 'Pulseira SOS',
        requestTimeoutMs: 5_000,
      },
      async (url, opts) => {
        assert.equal(url, 'https://api.resend.com/emails');
        assert.equal(opts.headers.Authorization, 'Bearer re_live_secret_super_token_999');
        const parsedBody = JSON.parse(opts.body);
        assert.deepEqual(parsedBody.to, ['contato@example.com']);
        return new Response(JSON.stringify({ id: 're_msg_101' }), { status: 200 });
      },
    );

    const resendOk = await resendGw.sendEmergencyEmail({
      contact: { name: 'Ana', email: 'CONTATO@example.com' },
      message: payload,
    });
    assert.equal(resendOk.outcome, 'ACCEPTED');
    assert.equal(resendOk.providerMessageId, 're_msg_101');

    const brevoGw = new BrevoEmailGateway(
      {
        enabled: true,
        provider: 'brevo',
        apiKey: 'xkeysib-secret-key-999999',
        fromAddress: 'alertas@pulseirasos.edu.br',
        fromName: 'Pulseira SOS',
        requestTimeoutMs: 5_000,
      },
      async (url, opts) => {
        assert.equal(url, 'https://api.brevo.com/v3/smtp/email');
        assert.equal(opts.headers['api-key'], 'xkeysib-secret-key-999999');
        return new Response(
          JSON.stringify({ message: 'rate limit para re_live_secret_super_token_999 / xkeysib-secret-key-999999' }),
          { status: 429 },
        );
      },
    );
    const brevoTransient = await brevoGw.sendEmergencyEmail({
      contact: { name: 'Ana', email: 'contato@example.com' },
      message: payload,
    });
    assert.equal(brevoTransient.outcome, 'TRANSIENT_FAILURE');
    assert.ok(!brevoTransient.sanitizedMessage.includes('xkeysib-secret-key-999999'));
  });

  it('2. Fluxo E2E completo: OTP por e-mail, re-verificação ao alterar e-mail, criação de SOS, webhook assinado (sent/delivered/opened/bounced), localização, snapshot público e encerramento', async () => {
    const mockGateway = new MockAlertGateway();
    const config = createEmailTestConfig();
    const { app, storage, invoke } = await createHttpHarness({
      alertGatewayOverride: mockGateway,
      config,
    });

    try {
      assert.equal(FIXED_COORDINATE_RETENTION_MS, 24 * 60 * 60 * 1000);

      // 1. Registra pulseira física do owner-a
      const devRes = await invoke(
        'POST',
        '/v1/devices',
        { deviceId: 'PULSEIRA-A1B2C3', displayName: 'Pulseira da Maria', isPrimary: true },
        { authorization: 'Bearer jwt-owner-a' },
      );
      assert.equal(devRes.statusCode, 200);

      // 2. Cadastra contato por e-mail e verifica por OTP enviado via MockAlertGateway
      const contactRes = await invoke(
        'POST',
        '/v1/contacts',
        {
          contactId: 'c-email-1',
          name: 'Ana Souza',
          email: 'ANA.SOUZA@Example.COM',
          notificationOptIn: true,
          isPrimary: true,
        },
        { authorization: 'Bearer jwt-owner-a' },
      );
      assert.equal(contactRes.statusCode, 200);
      assert.equal(contactRes.json.email, 'ana.souza@example.com');
      assert.equal(contactRes.json.isVerified, false);

      const reqOtpRes = await invoke(
        'POST',
        '/v1/contacts/c-email-1/verify/request',
        {},
        { authorization: 'Bearer jwt-owner-a' },
      );
      assert.equal(reqOtpRes.statusCode, 200);
      assert.equal(mockGateway.sentVerifications.length, 1);
      const otpCode = mockGateway.sentVerifications[0].code;
      assert.match(otpCode, /^\d{6}$/);

      const confirmOtpRes = await invoke(
        'POST',
        '/v1/contacts/c-email-1/verify/confirm',
        { verificationId: reqOtpRes.json.verificationId, code: otpCode },
        { authorization: 'Bearer jwt-owner-a' },
      );
      assert.equal(confirmOtpRes.statusCode, 200);
      assert.equal(confirmOtpRes.json.verified, true);

      // Alterar e-mail deve invalidar isVerified automaticamente e exigir novo OTP
      const updateEmailRes = await invoke(
        'POST',
        '/v1/contacts',
        {
          contactId: 'c-email-1',
          name: 'Ana Souza',
          email: 'ana.novo@example.com',
          notificationOptIn: true,
          isPrimary: true,
        },
        { authorization: 'Bearer jwt-owner-a' },
      );
      assert.equal(updateEmailRes.statusCode, 200);
      assert.equal(updateEmailRes.json.isVerified, false);

      // Revalida novo e-mail após cooldown (usando relógio interno ou aguarda 1s conforme config)
      await new Promise((r) => setTimeout(r, 1050));
      const reqOtp2 = await invoke(
        'POST',
        '/v1/contacts/c-email-1/verify/request',
        {},
        { authorization: 'Bearer jwt-owner-a' },
      );
      assert.equal(reqOtp2.statusCode, 200);
      const otpCode2 = mockGateway.sentVerifications[1].code;
      const confirmOtp2 = await invoke(
        'POST',
        '/v1/contacts/c-email-1/verify/confirm',
        { verificationId: reqOtp2.json.verificationId, code: otpCode2 },
        { authorization: 'Bearer jwt-owner-a' },
      );
      assert.equal(confirmOtp2.json.verified, true);

      // Segundo contato para testar falha isolada via bounced webhook
      const contact2Res = await invoke(
        'POST',
        '/v1/contacts',
        {
          contactId: 'c-email-2',
          name: 'Carlos',
          email: 'carlos@example.com',
          notificationOptIn: true,
          isPrimary: false,
        },
        { authorization: 'Bearer jwt-owner-a' },
      );
      assert.equal(contact2Res.statusCode, 200);
      const reqOtp3 = await invoke(
        'POST',
        '/v1/contacts/c-email-2/verify/request',
        {},
        { authorization: 'Bearer jwt-owner-a' },
      );
      await invoke(
        'POST',
        '/v1/contacts/c-email-2/verify/confirm',
        { verificationId: reqOtp3.json.verificationId, code: mockGateway.sentVerifications[2].code },
        { authorization: 'Bearer jwt-owner-a' },
      );

      // 3. Dispara SOS real da pulseira associada
      const emRes = await invoke(
        'POST',
        '/v1/emergencies',
        {
          deviceId: 'PULSEIRA-A1B2C3',
          deviceName: 'Pulseira da Maria',
          eventId: 'evt-t10-e2e-1',
          protocolVersion: 1,
          deviceSequence: 101,
          contactId: 'c-email-1',
        },
        { authorization: 'Bearer jwt-owner-a' },
      );
      assert.equal(emRes.statusCode, 201);
      const emergencyId = emRes.json.emergencyId;
      const trackingUrl = emRes.json.trackingUrl;
      assert.ok(trackingUrl.includes('#token='));
      const rawToken = trackingUrl.split('#token=')[1];

      // Aguarda processamento da fila automática de e-mails
      await app.notificationQueue.recoverAfterRestart(Date.now());
      assert.equal(mockGateway.sentEmails.length, 2);
      assert.equal(mockGateway.sentEmails[0].message.subject, 'Alerta de emergência — Pulseira SOS');

      const notifBefore = await invoke(
        'GET',
        `/v1/emergencies/${emergencyId}/notifications`,
        null,
        { authorization: 'Bearer jwt-owner-a' },
      );
      assert.equal(notifBefore.statusCode, 200);
      assert.equal(notifBefore.json.alertState, 'ALERT_ACCEPTED');
      assert.equal(notifBefore.json.notifications.length, 2);
      const msg1 = mockGateway.sentEmails.find((e) => e.email === 'ana.novo@example.com').providerMessageId;
      const msg2 = mockGateway.sentEmails.find((e) => e.email === 'carlos@example.com').providerMessageId;

      // 4. Webhook Resend (Svix real): X-Email-Signature-256 sem cabeçalhos Svix deve ser rejeitado (401)
      const nowSec = Math.floor(Date.now() / 1000);
      const badWebhook = await invoke(
        'POST',
        '/v1/webhooks/email',
        { type: 'email.delivered', data: { email_id: msg1 }, created_at: new Date(nowSec * 1000).toISOString() },
        { 'x-email-signature-256': 'sha256=deadbeef' },
      );
      assert.equal(badWebhook.statusCode, 401);

      // Webhook autenticado Resend/Svix: sent -> delivered -> opened (não altera ALERT_DELIVERED) e msg2 bounced
      let svixCounter = 0;
      const signSvix = (bodyObj, tsSec = nowSec) => {
        svixCounter += 1;
        const raw = Buffer.from(JSON.stringify(bodyObj), 'utf8');
        const svixId = `msg_t10_${svixCounter}`;
        const svixTimestamp = String(tsSec);
        const svixSignature = signResendSvixPayload({
          svixId,
          svixTimestamp,
          rawBody: raw,
          secret: config.email.resendWebhookSecret,
        });
        return {
          raw,
          headers: {
            'svix-id': svixId,
            'svix-timestamp': svixTimestamp,
            'svix-signature': svixSignature,
          },
        };
      };

      const sentEvt = { type: 'email.sent', data: { email_id: msg1 }, timestamp: nowSec };
      const signedSent = signSvix(sentEvt);
      assert.equal(
        (await invoke('POST', '/v1/webhooks/email/resend', signedSent.raw, signedSent.headers)).statusCode,
        200,
      );

      const delivEvt = { type: 'email.delivered', data: { email_id: msg1 }, timestamp: nowSec + 1 };
      const signedDeliv = signSvix(delivEvt);
      assert.equal(
        (await invoke('POST', '/v1/webhooks/email/resend', signedDeliv.raw, signedDeliv.headers)).statusCode,
        200,
      );

      const openEvt = { type: 'email.opened', data: { email_id: msg1 }, timestamp: nowSec + 2 };
      const signedOpen = signSvix(openEvt);
      assert.equal(
        (await invoke('POST', '/v1/webhooks/email/resend', signedOpen.raw, signedOpen.headers)).statusCode,
        200,
      );

      const bounceEvt = { type: 'email.bounced', data: { email_id: msg2, reason: 'mailbox full' }, timestamp: nowSec + 3 };
      const signedBounce = signSvix(bounceEvt);
      assert.equal(
        (await invoke('POST', '/v1/webhooks/email/resend', signedBounce.raw, signedBounce.headers)).statusCode,
        200,
      );

      const notifAfter = await invoke(
        'GET',
        `/v1/emergencies/${emergencyId}/notifications`,
        null,
        { authorization: 'Bearer jwt-owner-a' },
      );
      assert.equal(notifAfter.statusCode, 200);
      assert.equal(notifAfter.json.alertState, 'ALERT_DELIVERED');
      const item1 = notifAfter.json.notifications.find((n) => n.contactId === 'c-email-1');
      const item2 = notifAfter.json.notifications.find((n) => n.contactId === 'c-email-2');
      assert.equal(item1.alertState, 'ALERT_DELIVERED');
      assert.ok(item1.openedAtMs > 0);
      assert.ok(item1.maskedDestination.includes('@example.com'));
      assert.equal(item2.alertState, 'ALERT_FAILED');

      // Replay fora da janela (svix-timestamp muito antigo) deve falhar com 400
      const staleEvt = { type: 'email.delivered', data: { email_id: msg1 }, timestamp: nowSec - 3600 };
      const signedStale = signSvix(staleEvt, nowSec - 3600);
      assert.equal(
        (await invoke('POST', '/v1/webhooks/email/resend', signedStale.raw, signedStale.headers)).statusCode,
        400,
      );

      // 5. Publica coordenada real do smartphone via backend fallback
      const locRes = await invoke(
        'POST',
        `/v1/emergencies/${emergencyId}/location`,
        {
          latitude: -23.55052,
          longitude: -46.633308,
          accuracyMeters: 12,
          capturedAt: Date.now(),
          receivedAt: Date.now(),
          sequence: 1,
          origin: 'PHONE',
          isMock: false,
          batteryPercentage: 87,
        },
        { authorization: 'Bearer jwt-owner-a' },
      );
      assert.equal(locRes.statusCode, 200);
      assert.equal(locRes.json.phoneLocationState, 'VALID');
      assert.equal(locRes.json.sequence, 1);

      // Coordenada simulada (isMock=true) deve ser rejeitada com 400
      const mockLocRes = await invoke(
        'POST',
        `/v1/emergencies/${emergencyId}/location`,
        {
          latitude: -23.55052,
          longitude: -46.633308,
          sequence: 2,
          origin: 'PHONE',
          isMock: true,
        },
        { authorization: 'Bearer jwt-owner-a' },
      );
      assert.equal(mockLocRes.statusCode, 400);

      // 6. Consulta snapshot público sem expor dados sensíveis internos (sem ownerUid, deviceId, email, contactId ou tokenHash)
      const snapRes = await invoke('POST', '/v1/public/tracking/snapshot', { token: rawToken });
      assert.equal(snapRes.statusCode, 200);
      assert.equal(snapRes.json.deviceLabel, 'Pulseira da Maria');
      assert.equal(snapRes.json.serviceStatus.deviceName, 'Pulseira da Maria');
      assert.equal(snapRes.json.publicStatus.phoneLocationState, 'VALID');
      assert.equal(snapRes.json.publicStatus.batteryPercentage, 87);
      assert.equal(snapRes.json.current.latitude, -23.55052);
      assert.equal(snapRes.json.current.longitude, -46.633308);
      assert.ok(!snapRes.rawOut.includes('owner-a'));
      assert.ok(!snapRes.rawOut.includes('ana.novo@example.com'));
      assert.ok(!snapRes.rawOut.includes('PULSEIRA-A1B2C3'));
      assert.ok(!snapRes.rawOut.includes('c-email-1'));

      // 7. Encerramento revoga token e snapshot imediatamente
      const closeRes = await invoke(
        'POST',
        `/v1/emergencies/${emergencyId}/close`,
        {},
        { authorization: 'Bearer jwt-owner-a' },
      );
      assert.equal(closeRes.statusCode, 200);

      const snapAfterClose = await invoke('POST', '/v1/public/tracking/snapshot', { token: rawToken });
      assert.equal(snapAfterClose.statusCode, 403);

      const audits = await storage.listAuditEventsByEmergency(emergencyId);
      assert.ok(audits.length >= 3);
    } finally {
      storage.close();
    }
  });

  it('3. Aplica rate limiting em /v1/public/tracking/* retornando 429 sem bloquear outro IP', async () => {
    const config = createEmailTestConfig({
      RATE_LIMIT_PUBLIC_MAX_PER_MIN: '2',
    });
    const { storage, invoke } = await createHttpHarness({ config });

    try {
      const r1 = await invoke('POST', '/v1/public/tracking/snapshot', { token: 'invalid' }, {}, '203.0.113.5');
      const r2 = await invoke('POST', '/v1/public/tracking/snapshot', { token: 'invalid' }, {}, '203.0.113.5');
      const r3 = await invoke('POST', '/v1/public/tracking/snapshot', { token: 'invalid' }, {}, '203.0.113.5');
      assert.notEqual(r1.statusCode, 429);
      assert.notEqual(r2.statusCode, 429);
      assert.equal(r3.statusCode, 429);
      assert.equal(r3.json.error, 'RATE_LIMIT_EXCEEDED');

      // Outro endereço não é bloqueado pela janela do primeiro
      const rOtherIp = await invoke('POST', '/v1/public/tracking/snapshot', { token: 'invalid' }, {}, '203.0.113.99');
      assert.notEqual(rOtherIp.statusCode, 429);
    } finally {
      storage.close();
    }
  });
});
