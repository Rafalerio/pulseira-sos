import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { Readable } from 'node:stream';
import { afterEach, describe, it } from 'node:test';

import { hmacSha256Hex, loadBackendConfig } from '../../backend/src/config.mjs';
import { MockAlertGateway } from '../../backend/src/gateways/alertGateway.mjs';
import {
  BrevoEmailGateway,
  ResendEmailGateway,
  buildEmergencyEmailPayload,
  deriveDeterministicUuid,
} from '../../backend/src/gateways/emailGateway.mjs';
import { createBackendApplication } from '../../backend/src/server.mjs';
import {
  EmailWebhookService,
  signResendSvixPayload,
} from '../../backend/src/services/emailWebhookService.mjs';
import { EmergencyService } from '../../backend/src/services/emergencyService.mjs';
import { NotificationQueueService } from '../../backend/src/services/notificationQueueService.mjs';
import { SqliteBackendStorage } from '../../backend/src/storage/storagePort.mjs';

const tempDirs = [];

function createTempSqlitePath() {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'pulseira-revfix-'));
  tempDirs.push(dir);
  return path.join(dir, 'pulseira.sqlite');
}

afterEach(() => {
  while (tempDirs.length > 0) {
    const dir = tempDirs.pop();
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

const RESEND_SECRET_CURRENT = `whsec_${Buffer.from('current-svix-secret-32-bytes-ok!').toString('base64')}`;
const RESEND_SECRET_OLD = `whsec_${Buffer.from('previous-rotated-secret-32bytes!').toString('base64')}`;

function createConfig(overrides = {}) {
  return loadBackendConfig({
    NODE_ENV: 'test',
    PORTAL_BASE_URL: 'https://pulseira-sos.web.app',
    OTP_PEPPER: 'test-pepper-at-least-24-chars-long',
    ALERT_GATEWAY_MODE: 'mock',
    EMAIL_PROVIDER: 'resend',
    RESEND_WEBHOOK_SECRET: RESEND_SECRET_CURRENT,
    RESEND_WEBHOOK_TOLERANCE_SECONDS: '300',
    BREVO_WEBHOOK_AUTH_MODE: 'auto',
    BREVO_WEBHOOK_BEARER_TOKEN: 'brevo-bearer-secret-token-123',
    BREVO_WEBHOOK_BASIC_USER: 'brevo-hook-user',
    BREVO_WEBHOOK_BASIC_PASS: 'brevo-hook-pass-xyz',
    BREVO_WEBHOOK_HEADER_NAME: 'X-Brevo-Custom-Token',
    BREVO_WEBHOOK_HEADER_VALUE: 'brevo-header-secret-999',
    WEBHOOK_MAX_AGE_SECONDS: '900',
    QUEUE_BASE_DELAY_MS: '100',
    QUEUE_MAX_DELAY_MS: '1000',
    QUEUE_MAX_ATTEMPTS: '3',
    ...overrides,
  });
}

async function seedOwnerDeviceAndContact(storage, { email = 'contato@example.com' } = {}) {
  await storage.saveDevice('PULSEIRA-A1B2C3', {
    deviceId: 'PULSEIRA-A1B2C3',
    ownerId: 'owner-1',
    displayName: 'Pulseira da Maria',
    isPrimary: true,
  });
  await storage.saveContact('owner-1', 'c1', {
    contactId: 'c1',
    ownerId: 'owner-1',
    name: 'Ana',
    email,
    isVerified: true,
    notificationOptIn: true,
    isPrimary: true,
  });
}

async function createHttpHarness({ config, dbPath = createTempSqlitePath() }) {
  const storage = new SqliteBackendStorage(dbPath);
  const gateway = new MockAlertGateway();
  const app = await createBackendApplication({
    config,
    storageOverride: storage,
    alertGatewayOverride: gateway,
    verifyIdTokenOverride: async (tok) => {
      if (tok === 'jwt-owner-1') return { uid: 'owner-1', firebase: { sign_in_provider: 'google.com' } };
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
    req.socket = { remoteAddress: '198.51.100.20' };
    req.headers = { 'content-type': 'application/json', ...headers };

    let statusCode = 200;
    let rawOut = '';
    const res = {
      writeHead(code) {
        statusCode = code;
      },
      end(data) {
        if (data) rawOut += Buffer.isBuffer(data) ? data.toString('utf8') : String(data);
      },
    };
    await app.handler(req, res);
    return { statusCode, json: rawOut ? JSON.parse(rawOut) : null };
  }

  return { app, storage, gateway, invoke };
}

describe('Webhooks reais Resend/Brevo, Idempotência e Recuperação Segura da Fila', () => {
  it('1. Autentica webhooks Resend via Svix (assinatura única, rotação multi-v1, rejeição de spoofing/X-Email-Signature-256) e deduplica svix-id', async () => {
    const config = createConfig({ EMAIL_PROVIDER: 'resend' });
    const { app, storage, gateway, invoke } = await createHttpHarness({ config });

    try {
      await seedOwnerDeviceAndContact(storage);
      const baseMs = 1_700_100_000_000;
      const emSvc = new EmergencyService({
        storage,
        notificationQueue: app.notificationQueue,
        customTokenSigner: async () => 'tok-1',
        config,
      });
      const created = await emSvc.createEmergency(
        { uid: 'owner-1', signInProvider: 'google.com' },
        { deviceId: 'PULSEIRA-A1B2C3', eventId: 'evt-svix-1', deviceSequence: 1, protocolVersion: 1 },
        baseMs,
      );
      await app.notificationQueue.processPendingForEmergency(created.emergencyId, baseMs + 10);
      const msgId = gateway.sentEmails[0].providerMessageId;
      const nowSec = Math.floor(Date.now() / 1000);

      // Rejeita cabeçalho inventado X-Email-Signature-256 por padrão
      const spoofedBody = Buffer.from(JSON.stringify({ type: 'email.delivered', data: { email_id: msgId }, timestamp: nowSec }));
      const spoofedRes = await invoke('POST', '/v1/webhooks/email/resend', spoofedBody, {
        'x-email-signature-256': `sha256=${hmacSha256Hex('any-secret', spoofedBody)}`,
      });
      assert.equal(spoofedRes.statusCode, 401);
      assert.equal(spoofedRes.json.error, 'MISSING_SVIX_HEADERS');

      // Rejeita assinatura Svix inválida
      const badSigRes = await invoke('POST', '/v1/webhooks/email/resend', spoofedBody, {
        'svix-id': 'msg_bad_1',
        'svix-timestamp': String(nowSec),
        'svix-signature': 'v1,aW52YWxpZHNpZw==',
      });
      assert.equal(badSigRes.statusCode, 401);
      assert.equal(badSigRes.json.error, 'INVALID_SVIX_SIGNATURE');

      // Aceita assinatura Svix válida com rotação múltipla ("v1,<old> v1,<current>")
      const sentPayload = JSON.stringify({
        type: 'email.sent',
        created_at: new Date(nowSec * 1000).toISOString(),
        data: { email_id: msgId },
      });
      const oldSig = signResendSvixPayload({
        svixId: 'msg_rot_1',
        svixTimestamp: String(nowSec),
        rawBody: sentPayload,
        secret: RESEND_SECRET_OLD,
      });
      const currentSig = signResendSvixPayload({
        svixId: 'msg_rot_1',
        svixTimestamp: String(nowSec),
        rawBody: sentPayload,
        secret: RESEND_SECRET_CURRENT,
      });

      const okSent = await invoke('POST', '/v1/webhooks/email/resend', sentPayload, {
        'svix-id': 'msg_rot_1',
        'svix-timestamp': String(nowSec),
        'svix-signature': `${oldSig} ${currentSig}`,
      });
      assert.equal(okSent.statusCode, 200);
      assert.equal(okSent.json.authMechanism, 'RESEND_SVIX');
      assert.equal(okSent.json.results[0].applied, true);
      assert.equal(okSent.json.results[0].alertState, 'ALERT_SENT');

      // Reentrega com mesmo svix-id é deduplicada sem mutação nem duplicar auditoria
      const auditsBeforeDup = await storage.listAuditEventsByEmergency(created.emergencyId);
      const dupResend = await invoke('POST', '/v1/webhooks/email/resend', sentPayload, {
        'svix-id': 'msg_rot_1',
        'svix-timestamp': String(nowSec),
        'svix-signature': currentSig,
      });
      assert.equal(dupResend.statusCode, 200);
      assert.equal(dupResend.json.results[0].applied, false);
      assert.equal(dupResend.json.results[0].duplicate, true);
      assert.equal(dupResend.json.results[0].duplicateScope, 'SVIX_ID');
      assert.equal((await storage.listAuditEventsByEmergency(created.emergencyId)).length, auditsBeforeDup.length);
    } finally {
      storage.close();
    }
  });

  it('2. Autentica webhooks Brevo via Bearer, Basic Auth e header customizado, rejeita HMAC falso e interpreta payload Brevo', async () => {
    const config = createConfig({ EMAIL_PROVIDER: 'brevo' });
    const { app, storage, gateway, invoke } = await createHttpHarness({ config });

    try {
      await seedOwnerDeviceAndContact(storage);
      const baseMs = 1_700_100_000_000;
      const emSvc = new EmergencyService({
        storage,
        notificationQueue: app.notificationQueue,
        customTokenSigner: async () => 'tok-1',
        config,
      });
      const created = await emSvc.createEmergency(
        { uid: 'owner-1', signInProvider: 'google.com' },
        { deviceId: 'PULSEIRA-A1B2C3', eventId: 'evt-brevo-wh-1', deviceSequence: 1, protocolVersion: 1 },
        baseMs,
      );
      await app.notificationQueue.processPendingForEmergency(created.emergencyId, baseMs + 10);
      const msgId = gateway.sentEmails[0].providerMessageId;
      const nowSec = Math.floor(Date.now() / 1000);

      // X-Email-Signature-256 sem credencial Brevo é rejeitado (401)
      const forged = Buffer.from(JSON.stringify({ event: 'delivered', 'message-id': msgId, ts_epoch: nowSec * 1000 }));
      const forgedRes = await invoke('POST', '/v1/webhooks/email/brevo', forged, {
        'x-email-signature-256': `sha256=${hmacSha256Hex('secret', forged)}`,
      });
      assert.equal(forgedRes.statusCode, 401);
      assert.equal(forgedRes.json.error, 'INVALID_BREVO_WEBHOOK_AUTH');

      // Credencial inválida
      const badBearer = await invoke('POST', '/v1/webhooks/email/brevo', forged, {
        authorization: 'Bearer wrong-token',
      });
      assert.equal(badBearer.statusCode, 401);

      // 1) Auth Bearer no evento Brevo `request` -> ALERT_SENT
      const reqEvt = JSON.stringify({ event: 'request', 'message-id': msgId, ts_epoch: nowSec * 1000 });
      const okReq = await invoke('POST', '/v1/webhooks/email/brevo', reqEvt, {
        authorization: 'Bearer brevo-bearer-secret-token-123',
      });
      assert.equal(okReq.statusCode, 200);
      assert.equal(okReq.json.authMechanism, 'BREVO_BEARER');
      assert.equal(okReq.json.results[0].alertState, 'ALERT_SENT');

      // 2) Auth Basic no evento Brevo `soft_bounce` -> não promove a entregue nem falha definitiva
      const softEvt = JSON.stringify({
        event: 'soft_bounce',
        'message-id': msgId,
        ts_event: nowSec + 1,
        reason: 'mailbox temporarily busy',
      });
      const basicToken = Buffer.from('brevo-hook-user:brevo-hook-pass-xyz', 'utf8').toString('base64');
      const okSoft = await invoke('POST', '/v1/webhooks/email/brevo', softEvt, {
        authorization: `Basic ${basicToken}`,
      });
      assert.equal(okSoft.statusCode, 200);
      assert.equal(okSoft.json.authMechanism, 'BREVO_BASIC');
      assert.equal(okSoft.json.results[0].alertState, 'ALERT_SENT');

      // 3) Auth por cabeçalho customizado no evento Brevo `delivered` -> ALERT_DELIVERED
      const delivEvt = JSON.stringify({ event: 'delivered', 'message-id': msgId, ts_epoch: (nowSec + 2) * 1000 });
      const okDeliv = await invoke('POST', '/v1/webhooks/email/brevo', delivEvt, {
        'x-brevo-custom-token': 'brevo-header-secret-999',
      });
      assert.equal(okDeliv.statusCode, 200);
      assert.equal(okDeliv.json.authMechanism, 'BREVO_CUSTOM_HEADER');
      assert.equal(okDeliv.json.results[0].alertState, 'ALERT_DELIVERED');

      // Evento duplicado Brevo (mesmo evento/timestamp) é deduplicado atomicamente
      const dupBrevo = await invoke('POST', '/v1/webhooks/email/brevo', delivEvt, {
        'x-brevo-custom-token': 'brevo-header-secret-999',
      });
      assert.equal(dupBrevo.statusCode, 200);
      assert.equal(dupBrevo.json.results[0].duplicate, true);
      assert.equal(dupBrevo.json.results[0].duplicateScope, 'EVENT_SEMANTIC');

      // Sem credencial configurada no servidor deve retornar 503 fail-closed
      const unconfiguredWebhook = new EmailWebhookService({
        storage,
        notificationQueue: app.notificationQueue,
        config: createConfig({
          EMAIL_PROVIDER: 'brevo',
          BREVO_WEBHOOK_BEARER_TOKEN: '',
          BREVO_WEBHOOK_BASIC_USER: '',
          BREVO_WEBHOOK_BASIC_PASS: '',
          BREVO_WEBHOOK_HEADER_NAME: '',
          BREVO_WEBHOOK_HEADER_VALUE: '',
        }),
      });
      await assert.rejects(
        () => unconfiguredWebhook.handleWebhookPost({ rawBodyBuffer: delivEvt, headers: {}, nowMs: Date.now() }),
        (err) => err.statusCode === 503 && err.code === 'BREVO_WEBHOOK_AUTH_NOT_CONFIGURED',
      );
    } finally {
      storage.close();
    }
  });

  it('3. BrevoEmailGateway envia UUID determinístico em headers.idempotencyKey, trata duplicate_parameter sem reenvio e ResendEmailGateway trata 409', async () => {
    const emailPayload = buildEmergencyEmailPayload({
      triggeredAtMs: 1_700_100_000_000,
      trackingUrl: 'https://pulseira-sos.web.app/#token=pSos_AbCdEfGh1234567890',
    });
    const idemKey = 'sos-evt-1:c1:EMERGENCY_SOS';
    const expectedUuid = deriveDeterministicUuid(idemKey);
    assert.match(expectedUuid, /^[0-9a-f]{8}-[0-9a-f]{4}-5[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
    assert.equal(expectedUuid, deriveDeterministicUuid(idemKey));

    let callIndex = 0;
    const brevoGw = new BrevoEmailGateway(
      {
        enabled: true,
        provider: 'brevo',
        apiKey: 'xkeysib-test-brevo-key-0001',
        fromAddress: 'alertas@pulseirasos.edu.br',
        fromName: 'Pulseira SOS',
        requestTimeoutMs: 5_000,
      },
      async (_url, opts) => {
        callIndex += 1;
        const body = JSON.parse(opts.body);
        assert.equal(body.headers.idempotencyKey, expectedUuid);
        if (callIndex === 1) {
          return new Response(JSON.stringify({ messageId: '<brevo-1@smtp.brevo.com>' }), { status: 201 });
        }
        return new Response(JSON.stringify({ code: 'duplicate_parameter', message: 'Duplicate key' }), { status: 400 });
      },
    );

    const first = await brevoGw.sendEmergencyEmail({
      contact: { name: 'Ana', email: 'ana@example.com' },
      message: emailPayload,
      idempotencyKey: idemKey,
    });
    assert.equal(first.outcome, 'ACCEPTED');
    assert.equal(first.providerMessageId, '<brevo-1@smtp.brevo.com>');

    const dup = await brevoGw.sendEmergencyEmail({
      contact: { name: 'Ana', email: 'ana@example.com' },
      message: emailPayload,
      idempotencyKey: idemKey,
    });
    assert.equal(dup.outcome, 'ALREADY_ACCEPTED_DUPLICATE');
    assert.equal(dup.providerMessageId, null);
    assert.equal(dup.errorCode, 'BREVO_DUPLICATE_PARAMETER');

    const resendGw = new ResendEmailGateway(
      {
        enabled: true,
        provider: 'resend',
        apiKey: 're_test_key_123456',
        fromAddress: 'alertas@pulseirasos.edu.br',
        fromName: 'Pulseira SOS',
        requestTimeoutMs: 5_000,
      },
      async (_url, opts) => {
        assert.equal(opts.headers['Idempotency-Key'], idemKey);
        return new Response(JSON.stringify({ name: 'concurrent_idempotent_requests', message: 'In flight' }), {
          status: 409,
        });
      },
    );
    const conflict = await resendGw.sendEmergencyEmail({
      contact: { name: 'Ana', email: 'ana@example.com' },
      message: emailPayload,
      idempotencyKey: idemKey,
    });
    assert.equal(conflict.outcome, 'TRANSIENT_FAILURE');
    assert.equal(conflict.errorCode, 'RESEND_CONCURRENT_IDEMPOTENT_REQUEST');
  });

  it('4. NotificationQueueService.recoverAfterRestart NÃO faz reenvio cego de IN_PROGRESS sem ID em provedor não idempotente (marca OUTCOME_UNCERTAIN)', async () => {
    const dbPath = createTempSqlitePath();
    const config = createConfig();
    const baseMs = 1_700_200_000_000;

    // Processo 1 trava no meio da chamada HTTP antes de gravar resposta (task fica IN_PROGRESS sem providerMessageId)
    const storage1 = new SqliteBackendStorage(dbPath);
    const gateway1 = new MockAlertGateway(); // idempotencySupport.supported = false
    const queue1 = new NotificationQueueService({ storage: storage1, alertGateway: gateway1, config });
    const emSvc1 = new EmergencyService({
      storage: storage1,
      notificationQueue: queue1,
      customTokenSigner: async () => 'tok-1',
      config,
    });

    await seedOwnerDeviceAndContact(storage1);
    const created = await emSvc1.createEmergency(
      { uid: 'owner-1', signInProvider: 'google.com' },
      { deviceId: 'PULSEIRA-A1B2C3', eventId: 'evt-crash-non-idemp', deviceSequence: 1, protocolVersion: 1 },
      baseMs,
    );
    const tasks = await storage1.listNotificationTasksByEmergency(created.emergencyId);
    const taskId = tasks[0].taskId;
    await storage1.saveNotificationTask(taskId, {
      ...tasks[0],
      queueState: 'IN_PROGRESS',
      alertState: 'ALERT_PENDING',
      inFlightProvider: gateway1.providerName,
      inFlightDispatchStartedAtMs: baseMs + 100,
      inFlightIdempotencyKey: tasks[0].idempotencyKey,
      inFlightIdempotencySupported: false,
      inFlightIdempotencyTtlMs: 0,
      providerMessageId: null,
      acceptedAtMs: null,
    });
    storage1.close();

    // Processo 2 reinicia: NÃO pode reenviar automaticamente para provedor não idempotente
    const storage2 = new SqliteBackendStorage(dbPath);
    const gateway2 = new MockAlertGateway();
    const queue2 = new NotificationQueueService({ storage: storage2, alertGateway: gateway2, config });

    try {
      const recovered = await queue2.recoverAfterRestart(baseMs + 5_000);
      assert.equal(gateway2.sentEmails.length, 0);
      assert.equal(gateway2.sentAlerts.length, 0);
      assert.equal(recovered.length, 1);
      assert.equal(recovered[0].queueState, 'OUTCOME_UNCERTAIN');
      assert.equal(recovered[0].uncertainOutcome, true);
      assert.equal(recovered[0].alertState, 'ALERT_PENDING');

      const sessionAfter = await storage2.getEmergencySession(created.emergencyId);
      assert.equal(sessionAfter.deliverySummary.uncertain, 1);
      assert.equal(sessionAfter.deliverySummary.hasUncertainOutcome, true);
      assert.equal(sessionAfter.alertState, 'ALERT_PENDING');

      // Nova chamada de recoverAfterRestart continua bloqueada sem gerar duplicidade
      const secondPass = await queue2.recoverAfterRestart(baseMs + 10_000);
      assert.equal(secondPass.length, 0);
      assert.equal(gateway2.sentEmails.length, 0);
    } finally {
      storage2.close();
    }
  });

  it('5. recoverAfterRestart promove tarefa já aceita (com providerMessageId) e reconcilia IN_PROGRESS de Resend (24h) / Brevo (30m) com mesma chave respeitando TTL', async () => {
    const dbPath = createTempSqlitePath();
    const config = createConfig({ ALERT_GATEWAY_MODE: 'mock' });
    const baseMs = 1_700_300_000_000;

    // Caso A: queda após aceitação COM providerMessageId gravado enquanto IN_PROGRESS -> promove sem reenviar
    {
      const storageA = new SqliteBackendStorage(dbPath);
      const gwA = new MockAlertGateway();
      const queueA = new NotificationQueueService({ storage: storageA, alertGateway: gwA, config });
      const emA = new EmergencyService({
        storage: storageA,
        notificationQueue: queueA,
        customTokenSigner: async () => 'tok-a',
        config,
      });
      await seedOwnerDeviceAndContact(storageA);
      const created = await emA.createEmergency(
        { uid: 'owner-1', signInProvider: 'google.com' },
        { deviceId: 'PULSEIRA-A1B2C3', eventId: 'evt-crash-with-id', deviceSequence: 1, protocolVersion: 1 },
        baseMs,
      );
      gwA.sentEmails.length = 0; // zera contador do setup antes de simular o crash pós-aceitação
      const [task] = await storageA.listNotificationTasksByEmergency(created.emergencyId);
      await storageA.saveNotificationTask(task.taskId, {
        ...task,
        queueState: 'IN_PROGRESS',
        provider: 'RESEND_EMAIL',
        providerMessageId: 're_accepted_before_crash',
        alertState: 'ALERT_PENDING',
      });

      await queueA.recoverAfterRestart(baseMs + 2_000);
      assert.equal(gwA.sentEmails.length, 0);
      const saved = await storageA.getNotificationTask(task.taskId);
      assert.equal(saved.queueState, 'DISPATCHED');
      assert.equal(saved.alertState, 'ALERT_ACCEPTED');
      storageA.close();
    }

    // Caso B: queda em Resend SEM providerMessageId dentro do TTL (24h) -> reconcilia com a mesma Idempotency-Key e recupera ID
    {
      const dbResend = createTempSqlitePath();
      const storageR = new SqliteBackendStorage(dbResend);
      const resendRequests = [];
      const resendGw = new ResendEmailGateway(
        {
          enabled: true,
          provider: 'resend',
          apiKey: 're_live_mock_key_1234',
          fromAddress: 'alertas@pulseirasos.edu.br',
          fromName: 'Pulseira SOS',
          requestTimeoutMs: 5_000,
        },
        async (_url, opts) => {
          resendRequests.push(opts.headers['Idempotency-Key']);
          return new Response(JSON.stringify({ id: 're_reconciled_999' }), { status: 200 });
        },
      );
      const queueR = new NotificationQueueService({ storage: storageR, alertGateway: resendGw, config });
      const emR = new EmergencyService({
        storage: storageR,
        notificationQueue: queueR,
        customTokenSigner: async () => 'tok-r',
        config,
      });
      await seedOwnerDeviceAndContact(storageR);
      const created = await emR.createEmergency(
        { uid: 'owner-1', signInProvider: 'google.com' },
        { deviceId: 'PULSEIRA-A1B2C3', eventId: 'evt-resend-reconcile', deviceSequence: 1, protocolVersion: 1 },
        baseMs,
      );
      resendRequests.length = 0; // zera contador do setup antes do crash simulado
      const [task] = await storageR.listNotificationTasksByEmergency(created.emergencyId);
      await storageR.saveNotificationTask(task.taskId, {
        ...task,
        queueState: 'IN_PROGRESS',
        inFlightProvider: 'RESEND_EMAIL',
        inFlightDispatchStartedAtMs: baseMs,
        inFlightIdempotencyKey: task.idempotencyKey,
        inFlightIdempotencySupported: true,
        inFlightIdempotencyTtlMs: 24 * 60 * 60 * 1000,
        providerMessageId: null,
      });

      const reconciled = await queueR.recoverAfterRestart(baseMs + 30_000);
      assert.equal(resendRequests.length, 1);
      assert.equal(resendRequests[0], task.idempotencyKey);
      assert.equal(reconciled[0].queueState, 'DISPATCHED');
      assert.equal(reconciled[0].alertState, 'ALERT_ACCEPTED');
      assert.equal(reconciled[0].providerMessageId, 're_reconciled_999');
      storageR.close();
    }

    // Caso C: queda em Brevo SEM providerMessageId:
    //  - Dentro de 30 min com duplicate_parameter -> marca OUTCOME_UNCERTAIN (providerConfirmedDuplicate=true) sem repetir
    //  - Fora da margem de 30 min -> bloqueia chamada HTTP e marca OUTCOME_UNCERTAIN imediatamente
    {
      const dbBrevo = createTempSqlitePath();
      const storageB = new SqliteBackendStorage(dbBrevo);
      let brevoCalls = 0;
      const brevoGw = new BrevoEmailGateway(
        {
          enabled: true,
          provider: 'brevo',
          apiKey: 'xkeysib-test-brevo-key-0002',
          fromAddress: 'alertas@pulseirasos.edu.br',
          fromName: 'Pulseira SOS',
          requestTimeoutMs: 5_000,
        },
        async () => {
          brevoCalls += 1;
          return new Response(JSON.stringify({ code: 'duplicate_parameter', message: 'Duplicate UUID' }), { status: 400 });
        },
      );
      const queueB = new NotificationQueueService({ storage: storageB, alertGateway: brevoGw, config });
      const emB = new EmergencyService({
        storage: storageB,
        notificationQueue: queueB,
        customTokenSigner: async () => 'tok-b',
        config,
      });
      await seedOwnerDeviceAndContact(storageB);
      const emWithin = await emB.createEmergency(
        { uid: 'owner-1', signInProvider: 'google.com' },
        { deviceId: 'PULSEIRA-A1B2C3', eventId: 'evt-brevo-within', deviceSequence: 1, protocolVersion: 1 },
        baseMs,
      );
      brevoCalls = 0; // zera contador do setup antes do crash simulado
      const [tWithin] = await storageB.listNotificationTasksByEmergency(emWithin.emergencyId);
      await storageB.saveNotificationTask(tWithin.taskId, {
        ...tWithin,
        queueState: 'IN_PROGRESS',
        inFlightProvider: 'BREVO_EMAIL',
        inFlightDispatchStartedAtMs: baseMs,
        inFlightIdempotencyKey: deriveDeterministicUuid(tWithin.idempotencyKey),
        inFlightIdempotencySupported: true,
        inFlightIdempotencyTtlMs: 30 * 60 * 1000,
        providerMessageId: null,
      });

      const resWithin = await queueB.recoverAfterRestart(baseMs + 60_000);
      assert.equal(brevoCalls, 1);
      assert.equal(resWithin[0].queueState, 'OUTCOME_UNCERTAIN');
      assert.equal(resWithin[0].providerConfirmedDuplicate, true);
      assert.equal(resWithin[0].uncertainOutcome, true);

      // Tarefa cujo TTL seguro de 30 min na Brevo já expirou: não faz NENHUMA chamada HTTP
      const emExpired = await emB.createEmergency(
        { uid: 'owner-1', signInProvider: 'google.com' },
        { deviceId: 'PULSEIRA-A1B2C3', eventId: 'evt-brevo-expired-ttl', deviceSequence: 2, protocolVersion: 1 },
        baseMs,
      );
      brevoCalls = 1; // mantém baseline=1 após criação de setup para garantir zero chamadas no recover
      const [tExpired] = await storageB.listNotificationTasksByEmergency(emExpired.emergencyId);
      await storageB.saveNotificationTask(tExpired.taskId, {
        ...tExpired,
        queueState: 'IN_PROGRESS',
        inFlightProvider: 'BREVO_EMAIL',
        inFlightDispatchStartedAtMs: baseMs - 29 * 60 * 1000, // resta < margem de segurança de 3 min
        inFlightIdempotencyKey: deriveDeterministicUuid(tExpired.idempotencyKey),
        inFlightIdempotencySupported: true,
        inFlightIdempotencyTtlMs: 30 * 60 * 1000,
        providerMessageId: null,
      });

      await queueB.recoverAfterRestart(baseMs + 60_000);
      assert.equal(brevoCalls, 1); // zero chamadas adicionais
      const savedExpired = await storageB.getNotificationTask(tExpired.taskId);
      assert.equal(savedExpired.queueState, 'OUTCOME_UNCERTAIN');
      assert.equal(savedExpired.lastErrorCode, 'CRASH_DURING_IN_PROGRESS_UNCERTAIN');
      storageB.close();
    }
  });
});
