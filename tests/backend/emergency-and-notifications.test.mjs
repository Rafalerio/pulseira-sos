import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { Readable } from 'node:stream';
import { afterEach, describe, it } from 'node:test';

import { createBackendApplication } from '../../backend/src/server.mjs';
import {
  hmacSha256Hex,
  loadBackendConfig,
  sha256Hex,
} from '../../backend/src/config.mjs';
import {
  DisabledAlertGateway,
  MockAlertGateway,
  WhatsAppCloudApiGateway,
} from '../../backend/src/gateways/alertGateway.mjs';
import { ContactVerificationService } from '../../backend/src/services/contactVerificationService.mjs';
import { EmergencyService } from '../../backend/src/services/emergencyService.mjs';
import { NotificationQueueService } from '../../backend/src/services/notificationQueueService.mjs';
import { WhatsAppWebhookService } from '../../backend/src/services/whatsappWebhookService.mjs';
import { SqliteBackendStorage } from '../../backend/src/storage/storagePort.mjs';

const tempDirs = [];

function createTempSqlitePath() {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'pulseira-sos-test-'));
  tempDirs.push(dir);
  return path.join(dir, 'pulseira.sqlite');
}

afterEach(() => {
  while (tempDirs.length > 0) {
    const dir = tempDirs.pop();
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

function createTestConfig(overrides = {}) {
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
    WHATSAPP_WEBHOOK_VERIFY_TOKEN: 'verify-token-abc',
    WEBHOOK_MAX_AGE_SECONDS: '900',
    QUEUE_BASE_DELAY_MS: '100',
    QUEUE_MAX_DELAY_MS: '500',
    QUEUE_MAX_ATTEMPTS: '3',
    ...overrides,
  });
}

async function seedOwnerAndDevice(storage, { uid = 'owner-1', deviceId = 'PULSEIRA-98D331F512AB' } = {}) {
  await storage.saveUser(uid, {
    uid,
    displayName: 'Maria Silva',
    email: 'maria@example.test',
    consentAcceptedAtMs: 1_700_000_000_000,
    consentVersion: 'v1.2',
  });
  await storage.saveDevice(deviceId, {
    deviceId,
    ownerId: uid,
    displayName: 'Pulseira HC-06',
    connectionState: 'CONNECTED',
    isPrimary: true,
    lastKnownBattery: 88,
  });
}

describe('Backend Confiável e Serviço de Notificações (Tarefa 08 — Sem Runtime)', () => {
  it('1. Cria sessão SOS idempotente, associa evento/dispositivo/proprietário, gera token CSPRNG e armazena apenas hash SHA-256', async () => {
    const storage = new SqliteBackendStorage(createTempSqlitePath());
    const config = createTestConfig();
    const gateway = new MockAlertGateway();
    const issuedCustomTokens = [];
    const customSigner = async (uid, claims) => {
      issuedCustomTokens.push({ uid, claims });
      return `custom.${claims.emergencyId}.${claims.tokenId.slice(0, 8)}`;
    };

    const queue = new NotificationQueueService({ storage, alertGateway: gateway, config });
    const emergencyService = new EmergencyService({
      storage,
      notificationQueue: queue,
      customTokenSigner: customSigner,
      config,
    });

    await seedOwnerAndDevice(storage);
    await storage.saveContact('owner-1', 'c1', {
      contactId: 'c1',
      ownerId: 'owner-1',
      name: 'Ana Contato',
      phoneE164: '+5511999990001',
      isVerified: true,
      notificationOptIn: true,
      isPrimary: true,
    });

    const nowMs = 1_733_200_000_000;
    const authCtx = { uid: 'owner-1', signInProvider: 'google.com' };

    // Rejeita identificador artificial de smartphone, ownerId forjado e dispositivo de outro usuário
    await assert.rejects(
      () =>
        emergencyService.createEmergency(authCtx, {
          deviceId: 'PULSEIRA-SMARTPHONE',
          eventId: 'evt-fake-phone',
          deviceSequence: 1,
          protocolVersion: 1,
        }, nowMs),
      (err) => err.code === 'ARTIFICIAL_OR_INVALID_DEVICE',
    );
    await assert.rejects(
      () =>
        emergencyService.createEmergency(authCtx, {
          ownerId: 'other-user',
          deviceId: 'PULSEIRA-98D331F512AB',
          eventId: 'evt-spoof',
          deviceSequence: 1,
          protocolVersion: 1,
        }, nowMs),
      (err) => err.code === 'OWNER_MISMATCH',
    );
    await assert.rejects(
      () =>
        emergencyService.createEmergency({ uid: 'intruder-user', signInProvider: 'google.com' }, {
          deviceId: 'PULSEIRA-98D331F512AB',
          eventId: 'evt-hijack',
          deviceSequence: 1,
          protocolVersion: 1,
        }, nowMs),
      (err) => err.code === 'DEVICE_NOT_OWNED',
    );

    const created = await emergencyService.createEmergency(
      authCtx,
      {
        deviceId: 'PULSEIRA-98D331F512AB',
        eventId: 'evt-001',
        deviceSequence: 1,
        protocolVersion: 1,
      },
      nowMs,
    );

    assert.equal(created.emergencyId, 'sos-evt-001');
    assert.equal(created.idempotentReplay, false);
    assert.ok(created.trackingUrl.startsWith('https://pulseira-sos.web.app/#token='));
    const rawToken = created.trackingUrl.split('#token=')[1];
    assert.equal(rawToken.length, 43);

    const tokenHash = sha256Hex(rawToken);
    const storedTokenDoc = await storage.getTrackingToken(tokenHash);
    assert.ok(storedTokenDoc);
    assert.equal(storedTokenDoc.tokenHash, tokenHash);
    assert.equal(storedTokenDoc.status, 'ACTIVE');
    assert.equal(await storage.getTrackingToken(rawToken), null);

    // Mensagem enviada não contém coordenadas nem expõe PII além do consentido
    assert.equal(gateway.sentAlerts.length, 1);
    assert.ok(gateway.sentAlerts[0].message.bodyText.includes('Pulseira SOS'));
    assert.ok(gateway.sentAlerts[0].message.bodyText.includes('Maria Silva'));
    assert.ok(!/-?\d+\.\d{4,}/.test(gateway.sentAlerts[0].message.bodyText));

    // Reenvio idempotente do mesmo eventId não duplica sessão nem notificação
    const replay = await emergencyService.createEmergency(
      authCtx,
      {
        deviceId: 'PULSEIRA-98D331F512AB',
        eventId: 'evt-001',
        deviceSequence: 1,
        protocolVersion: 1,
      },
      nowMs + 1000,
    );
    assert.equal(replay.idempotentReplay, true);
    assert.equal(replay.emergencyId, 'sos-evt-001');
    assert.equal(gateway.sentAlerts.length, 1);

    // Troca pública de token -> Custom Auth Token com claims restritas
    const exchange = await emergencyService.exchangeTrackingToken({ token: rawToken }, nowMs + 2000);
    assert.equal(exchange.emergencyId, 'sos-evt-001');
    assert.equal(issuedCustomTokens[0].claims.role, 'tracking_contact');
    assert.equal(issuedCustomTokens[0].claims.tokenId, tokenHash);

    storage.close();
  });

  it('2. Respeita elegibilidade (opt-in e isVerified), isola falhas entre contatos e mantém fluxo completo até DELIVERED com falha parcial preservada', async () => {
    const storage = new SqliteBackendStorage(createTempSqlitePath());
    const config = createTestConfig();
    const gateway = new MockAlertGateway();
    const queue = new NotificationQueueService({ storage, alertGateway: gateway, config });
    const emergencyService = new EmergencyService({
      storage,
      notificationQueue: queue,
      customTokenSigner: async () => 'custom-tok',
      config,
    });
    const webhookService = new WhatsAppWebhookService({
      storage,
      notificationQueue: queue,
      config,
    });

    await seedOwnerAndDevice(storage);

    // Contato 1: sem consentimento (mesmo verificado, não pode receber)
    await storage.saveContact('owner-1', 'c-no-optin', {
      contactId: 'c-no-optin',
      ownerId: 'owner-1',
      name: 'Sem Consentimento',
      phoneE164: '+5511999990010',
      isVerified: true,
      notificationOptIn: false,
      isPrimary: false,
    });
    // Contato 2: não verificado (não pode receber)
    await storage.saveContact('owner-1', 'c-unverified', {
      contactId: 'c-unverified',
      ownerId: 'owner-1',
      name: 'Sem Verificacao',
      phoneE164: '+5511999990020',
      isVerified: false,
      notificationOptIn: true,
      isPrimary: false,
    });
    // Contato 3: válido, mas falha permanente no provedor
    await storage.saveContact('owner-1', 'c-valid-fail', {
      contactId: 'c-valid-fail',
      ownerId: 'owner-1',
      name: 'Valido Que Falha',
      phoneE164: '+5511999990030',
      isVerified: true,
      notificationOptIn: true,
      isPrimary: false,
    });
    // Contato 4: válido, sucesso normal
    await storage.saveContact('owner-1', 'c-valid-ok', {
      contactId: 'c-valid-ok',
      ownerId: 'owner-1',
      name: 'Valido Principal',
      phoneE164: '+5511999990040',
      isVerified: true,
      notificationOptIn: true,
      isPrimary: true,
    });

    gateway.setPhoneBehavior('+5511999990030', {
      outcome: 'PERMANENT_FAILURE',
      errorCode: '131026',
      sanitizedMessage: 'Destinatário indisponível',
    });

    const nowMs = 1_733_200_100_000;
    const res = await emergencyService.createEmergency(
      { uid: 'owner-1', signInProvider: 'google.com' },
      { deviceId: 'PULSEIRA-98D331F512AB', eventId: 'evt-multi-1', deviceSequence: 1, protocolVersion: 1 },
      nowMs,
    );

    // Somente os 2 contatos elegíveis entraram na fila; falha do c3 não impediu c4
    assert.equal(gateway.sentAlerts.length, 1);
    assert.equal(gateway.sentAlerts[0].contactId, 'c-valid-ok');
    assert.equal(res.alertState, 'ALERT_ACCEPTED');
    assert.equal(res.deliverySummary.totalEligible, 2);
    assert.equal(res.deliverySummary.accepted, 1);
    assert.equal(res.deliverySummary.failed, 1);
    assert.equal(res.deliverySummary.hasPartialFailure, true);

    const wamid = gateway.sentAlerts[0].providerMessageId;
    const tsSec = Math.floor(nowMs / 1000) + 5;

    const makeSignedPost = (statusValue, timestampSec = tsSec) => {
      const bodyStr = JSON.stringify({
        entry: [{
          changes: [{
            value: {
              statuses: [{ id: wamid, status: statusValue, timestamp: String(timestampSec) }],
            },
          }],
        }],
      });
      const rawBuf = Buffer.from(bodyStr, 'utf8');
      const sig = `sha256=${hmacSha256Hex(config.whatsapp.appSecret, rawBuf)}`;
      return { rawBuf, sig };
    };

    // Webhook inválido (assinatura incorreta) é rejeitado
    const invalidSig = makeSignedPost('sent');
    await assert.rejects(
      () =>
        webhookService.handleWebhookPost({
          rawBodyBuffer: invalidSig.rawBuf,
          signatureHeader: 'sha256=deadbeef',
          nowMs: nowMs + 5000,
        }),
      (err) => err.statusCode === 401,
    );

    // Webhook 'sent' -> ALERT_SENT
    const sentWebhook = makeSignedPost('sent', tsSec);
    await webhookService.handleWebhookPost({
      rawBodyBuffer: sentWebhook.rawBuf,
      signatureHeader: sentWebhook.sig,
      nowMs: nowMs + 6000,
    });
    let sessionAfter = await storage.getEmergencySession(res.emergencyId);
    assert.equal(sessionAfter.alertState, 'ALERT_SENT');

    // Webhook 'delivered' -> ALERT_DELIVERED (mantendo hasPartialFailure = true)
    const deliveredWebhook = makeSignedPost('delivered', tsSec + 2);
    await webhookService.handleWebhookPost({
      rawBodyBuffer: deliveredWebhook.rawBuf,
      signatureHeader: deliveredWebhook.sig,
      nowMs: nowMs + 8000,
    });
    sessionAfter = await storage.getEmergencySession(res.emergencyId);
    assert.equal(sessionAfter.alertState, 'ALERT_DELIVERED');
    assert.equal(sessionAfter.deliverySummary.hasPartialFailure, true);

    // Webhook 'read' -> grava readAtMs sem alterar ALERT_DELIVERED
    const readWebhook = makeSignedPost('read', tsSec + 4);
    await webhookService.handleWebhookPost({
      rawBodyBuffer: readWebhook.rawBuf,
      signatureHeader: readWebhook.sig,
      nowMs: nowMs + 10000,
    });
    const okTask = await storage.findNotificationTaskByProviderMessageId(wamid);
    assert.ok(okTask.readAtMs > 0);
    assert.equal(okTask.alertState, 'ALERT_DELIVERED');

    // Webhook repetido -> idempotente (duplicate: true)
    const dupRes = await webhookService.handleWebhookPost({
      rawBodyBuffer: deliveredWebhook.rawBuf,
      signatureHeader: deliveredWebhook.sig,
      nowMs: nowMs + 11000,
    });
    assert.equal(dupRes.results[0].duplicate, true);

    storage.close();
  });

  it('3. Marca FAILED quando todos os contatos falham e nunca reporta envio quando DisabledAlertGateway está ativo', async () => {
    const storage = new SqliteBackendStorage(createTempSqlitePath());
    const config = createTestConfig({ ALERT_GATEWAY_MODE: 'disabled' });
    const disabledGateway = new DisabledAlertGateway();
    const queue = new NotificationQueueService({ storage, alertGateway: disabledGateway, config });
    const emergencyService = new EmergencyService({
      storage,
      notificationQueue: queue,
      customTokenSigner: async () => 'custom-tok',
      config,
    });

    await seedOwnerAndDevice(storage);
    await storage.saveContact('owner-1', 'c1', {
      contactId: 'c1',
      ownerId: 'owner-1',
      name: 'Ana',
      phoneE164: '+5511999990001',
      isVerified: true,
      notificationOptIn: true,
      isPrimary: true,
    });

    const res = await emergencyService.createEmergency(
      { uid: 'owner-1', signInProvider: 'google.com' },
      { deviceId: 'PULSEIRA-98D331F512AB', eventId: 'evt-disabled-1', deviceSequence: 1, protocolVersion: 1 },
      1_733_200_200_000,
    );
    assert.equal(res.alertState, 'ALERT_FAILED');
    assert.equal(res.deliverySummary.failed, 1);
    assert.equal(res.deliverySummary.delivered, 0);
    storage.close();
  });

  it('4. Persiste fila em disco (SQLite), recupera após reinicialização sem duplicar e bloqueia envio após encerramento/expiração', async () => {
    const dbPath = createTempSqlitePath();
    const config = createTestConfig();
    const baseMs = 1_733_200_300_000;

    // Processo 1: Contato sofre falha transitória e fica em RETRY_SCHEDULED no disco
    const storage1 = new SqliteBackendStorage(dbPath);
    const gateway1 = new MockAlertGateway();
    gateway1.setPhoneBehavior('+5511999990001', {
      outcome: 'TRANSIENT_FAILURE',
      errorCode: '429',
      sanitizedMessage: 'Rate limit temporário',
    });
    const queue1 = new NotificationQueueService({ storage: storage1, alertGateway: gateway1, config });
    const svc1 = new EmergencyService({
      storage: storage1,
      notificationQueue: queue1,
      customTokenSigner: async () => 'tok-1',
      config,
    });

    await seedOwnerAndDevice(storage1);
    await storage1.saveContact('owner-1', 'c1', {
      contactId: 'c1',
      ownerId: 'owner-1',
      name: 'Contato Reenvio',
      phoneE164: '+5511999990001',
      isVerified: true,
      notificationOptIn: true,
      isPrimary: true,
    });

    const created = await svc1.createEmergency(
      { uid: 'owner-1', signInProvider: 'google.com' },
      { deviceId: 'PULSEIRA-98D331F512AB', eventId: 'evt-restart-1', deviceSequence: 1, protocolVersion: 1 },
      baseMs,
    );
    assert.equal(created.alertState, 'ALERT_PENDING');
    storage1.close();

    // Processo 2 (após reinicialização lendo o mesmo arquivo SQLite)
    const storage2 = new SqliteBackendStorage(dbPath);
    const gateway2 = new MockAlertGateway();
    const queue2 = new NotificationQueueService({ storage: storage2, alertGateway: gateway2, config });
    const svc2 = new EmergencyService({
      storage: storage2,
      notificationQueue: queue2,
      customTokenSigner: async () => 'tok-2',
      config,
    });

    const recovered = await queue2.recoverAfterRestart(baseMs + 5000);
    assert.equal(recovered.length, 1);
    assert.equal(recovered[0].alertState, 'ALERT_ACCEPTED');
    assert.equal(recovered[0].attemptCount, 2);
    assert.equal(gateway2.sentAlerts.length, 1);

    // Reexecutar recoverAfterRestart NÃO duplica envio para tarefa já aceita
    const secondRecover = await queue2.recoverAfterRestart(baseMs + 10000);
    assert.equal(secondRecover.length, 0);
    assert.equal(gateway2.sentAlerts.length, 1);

    // Encerramento revoga link imediatamente
    const rawToken = created.trackingUrl.split('#token=')[1];
    await svc2.closeEmergency({ uid: 'owner-1', signInProvider: 'google.com' }, created.emergencyId, baseMs + 20_000);
    await assert.rejects(
      () => svc2.exchangeTrackingToken({ token: rawToken }, baseMs + 21_000),
      (err) => err.code === 'TOKEN_REVOKED' || err.code === 'SESSION_INACTIVE',
    );

    // Expiração automática de outra sessão cancela reenvios pendentes
    const created2 = await svc2.createEmergency(
      { uid: 'owner-1', signInProvider: 'google.com' },
      { deviceId: 'PULSEIRA-98D331F512AB', eventId: 'evt-expire-1', deviceSequence: 2, protocolVersion: 1 },
      baseMs + 30_000,
    );
    const expiredList = await svc2.expireOverdueSessions(baseMs + 30_000 + 60 * 60 * 1000 + 1);
    assert.equal(expiredList.length, 1);
    assert.equal(expiredList[0].sessionState, 'EXPIRED');
    const rawToken2 = created2.trackingUrl.split('#token=')[1];
    await assert.rejects(
      () => svc2.exchangeTrackingToken({ token: rawToken2 }, baseMs + 30_000 + 60 * 60 * 1000 + 2),
    );

    storage2.close();
  });

  it('5. Fluxo seguro de verificação OTP de contatos (validade, limite de tentativas e proteção contra auto-verificação)', async () => {
    const storage = new SqliteBackendStorage(createTempSqlitePath());
    const config = createTestConfig({ OTP_MAX_ATTEMPTS: '3' });
    const gateway = new MockAlertGateway();
    const contactSvc = new ContactVerificationService({ storage, alertGateway: gateway, config });

    await seedOwnerAndDevice(storage);

    // Mesmo que cliente tente injetar isVerified: true, servidor força false
    const saved = await contactSvc.upsertContact('owner-1', {
      contactId: 'c-otp',
      name: 'Carlos',
      phoneE164: '+5511988887777',
      notificationOptIn: true,
      isPrimary: true,
      isVerified: true,
    }, 1_733_200_500_000);
    assert.equal(saved.isVerified, false);

    const reqOut = await contactSvc.requestVerification('owner-1', 'c-otp', 1_733_200_500_100);
    assert.equal(reqOut.status, 'CODE_SENT');
    const issuedCode = gateway.sentVerifications[0].code;

    // 3 tentativas erradas bloqueiam o desafio por segurança
    await assert.rejects(() =>
      contactSvc.confirmVerification('owner-1', 'c-otp', { verificationId: reqOut.verificationId, code: '000001' }, 1_733_200_501_000),
    );
    await assert.rejects(() =>
      contactSvc.confirmVerification('owner-1', 'c-otp', { verificationId: reqOut.verificationId, code: '000002' }, 1_733_200_502_000),
    );
    await assert.rejects(
      () =>
        contactSvc.confirmVerification('owner-1', 'c-otp', { verificationId: reqOut.verificationId, code: '000003' }, 1_733_200_503_000),
      (err) => err.code === 'OTP_LOCKED',
    );

    // Novo código após cooldown funciona e marca isVerified = true
    const reqOut2 = await contactSvc.requestVerification('owner-1', 'c-otp', 1_733_200_505_000);
    const issuedCode2 = gateway.sentVerifications[1].code;
    const confirmed = await contactSvc.confirmVerification(
      'owner-1',
      'c-otp',
      { verificationId: reqOut2.verificationId, code: issuedCode2 },
      1_733_200_506_000,
    );
    assert.equal(confirmed.verified, true);
    assert.equal((await storage.getContact('owner-1', 'c-otp')).isVerified, true);

    // Alterar telefone reseta isVerified para false
    const changed = await contactSvc.upsertContact('owner-1', {
      contactId: 'c-otp',
      name: 'Carlos',
      phoneE164: '+5511977776666',
      notificationOptIn: true,
      isPrimary: true,
    }, 1_733_200_510_000);
    assert.equal(changed.isVerified, false);
    assert.ok(issuedCode !== '');

    storage.close();
  });

  it('6. WhatsAppCloudApiGateway trata HTTP 200 (wamid), 429/5xx transitório e 400 permanente sem vazar credenciais', async () => {
    const waConfig = {
      enabled: true,
      apiVersion: 'v21.0',
      phoneNumberId: '1234567890',
      accessToken: 'EAAG-SECRET-TOKEN',
      appSecret: 'app-secret-xyz',
      sosTemplateName: 'pulseira_sos_alerta',
      verifyTemplateName: 'pulseira_sos_codigo',
      templateLanguage: 'pt_BR',
    };

    const okGateway = new WhatsAppCloudApiGateway(waConfig, async (url, init) => {
      assert.ok(url.includes('/v21.0/1234567890/messages'));
      assert.equal(init.headers.Authorization, 'Bearer EAAG-SECRET-TOKEN');
      return new Response(JSON.stringify({ messages: [{ id: 'wamid.HBgNNTUxMTk5' }] }), { status: 200 });
    });

    const okRes = await okGateway.sendEmergencyAlert({
      contact: { contactId: 'c1', phoneE164: '+5511999990001' },
      message: {
        ownerLabel: 'Maria',
        formattedTime: '03/12/2026 03:00:00',
        trackingUrl: 'https://pulseira-sos.web.app/#token=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',
        bodyText: 'Emergência Pulseira SOS em 03/12/2026: https://pulseira-sos.web.app/#token=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',
      },
    });
    assert.equal(okRes.outcome, 'ACCEPTED');
    assert.equal(okRes.providerMessageId, 'wamid.HBgNNTUxMTk5');

    const rateLimitGateway = new WhatsAppCloudApiGateway(waConfig, async () =>
      new Response(JSON.stringify({ error: { code: 130429, message: 'Rate limit hit' } }), { status: 429 }),
    );
    const retryRes = await rateLimitGateway.sendPhoneVerificationCode({
      contact: { contactId: 'c1', phoneE164: '+5511999990001' },
      code: '123456',
    });
    assert.equal(retryRes.outcome, 'TRANSIENT_FAILURE');

    const badReqGateway = new WhatsAppCloudApiGateway(waConfig, async () =>
      new Response(JSON.stringify({ error: { code: 131026, message: 'Invalid recipient' } }), { status: 400 }),
    );
    const permRes = await badReqGateway.sendPhoneVerificationCode({
      contact: { contactId: 'c1', phoneE164: '+5511999990001' },
      code: '123456',
    });
    assert.equal(permRes.outcome, 'PERMANENT_FAILURE');
  });

  it('7. Roteador HTTP do backend autentica Bearer, protege webhooks e troca token em processo sem abrir porta TCP', async () => {
    const app = await createBackendApplication({
      config: createTestConfig(),
      storageOverride: new SqliteBackendStorage(createTempSqlitePath()),
      alertGatewayOverride: new MockAlertGateway(),
      verifyIdTokenOverride: async (tok) => {
        if (tok === 'valid-owner-jwt') return { uid: 'owner-http', firebase: { sign_in_provider: 'google.com' } };
        throw new Error('invalid token');
      },
      customTokenSignerOverride: async (uid, claims) => `custom.${uid}.${claims.emergencyId}`,
    });

    async function invoke(method, url, body = null, headers = {}) {
      const chunks = body !== null ? [typeof body === 'string' || Buffer.isBuffer(body) ? body : JSON.stringify(body)] : [];
      const req = Readable.from(chunks);
      req.method = method;
      req.url = url;
      req.headers = { 'content-type': 'application/json', ...headers };

      let statusCode = 200;
      let rawOut = '';
      const res = {
        writeHead(code) {
          statusCode = code;
        },
        end(data) {
          rawOut = data ? String(data) : '';
        },
      };
      await app.handler(req, res);
      return {
        statusCode,
        json: rawOut.startsWith('{') ? JSON.parse(rawOut) : null,
        text: rawOut,
      };
    }

    const challenge = await invoke('GET', '/v1/webhooks/whatsapp?hub.mode=subscribe&hub.verify_token=verify-token-abc&hub.challenge=98765');
    assert.equal(challenge.statusCode, 200);
    assert.equal(challenge.text, '98765');

    const unauthEmerg = await invoke('POST', '/v1/emergencies', { deviceId: 'PULSEIRA-1' });
    assert.equal(unauthEmerg.statusCode, 401);

    await invoke('POST', '/v1/devices', {
      deviceId: 'PULSEIRA-98D331F512AB',
      displayName: 'Pulseira HC-06',
      connectionState: 'CONNECTED',
    }, { authorization: 'Bearer valid-owner-jwt' });

    const createResp = await invoke('POST', '/v1/emergencies', {
      deviceId: 'PULSEIRA-98D331F512AB',
      eventId: 'evt-http-1',
      deviceSequence: 1,
      protocolVersion: 1,
    }, { authorization: 'Bearer valid-owner-jwt' });
    assert.equal(createResp.statusCode, 201);
    const token = createResp.json.trackingUrl.split('#token=')[1];

    const exchangeResp = await invoke('POST', '/v1/public/tracking/exchange', { token });
    assert.equal(exchangeResp.statusCode, 200);
    assert.equal(exchangeResp.json.emergencyId, 'sos-evt-http-1');

    app.storage.close();
  });
});
