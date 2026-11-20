import fs from 'node:fs';
import path from 'node:path';
import { after, before, beforeEach, describe, it } from 'node:test';
import {
  assertFails,
  assertSucceeds,
  initializeTestEnvironment,
} from '@firebase/rules-unit-testing';
import { get, ref, remove, serverTimestamp, set, update } from 'firebase/database';

const PROJECT_ID = 'demo-pulseira-sos';
const RULES_PATH = path.resolve(process.cwd(), 'database.rules.json');

const USER_A = 'user-a-test';
const USER_B = 'user-b-test';
const CONTACT_USER = 'contact-google-test';
const CONTACT_CUSTOM_UID = 'contact-token-session-1';
const ACTIVE_TOKEN_ID = 'sha256-fictitious-active-token-id-0001';
const REVOKED_TOKEN_ID = 'sha256-fictitious-revoked-token-id-9999';

const ONE_HOUR_MS = 60 * 60_000;
const TWENTY_FOUR_HOURS_MS = 24 * ONE_HOUR_MS;
const NINETY_SIX_HOURS_MS = 96 * ONE_HOUR_MS;
const NINETY_FIVE_HOURS_59_MIN_MS = (95 * 60 + 59) * 60_000;

function makeMeta(ownerId, overrides = {}) {
  const startedAt = Date.now() - 10_000;
  const expiresAt = startedAt + ONE_HOUR_MS;
  return {
    ownerId,
    deviceId: 'WRIST-A1',
    status: 'ACTIVE',
    startedAt,
    expiresAt,
    ...overrides,
  };
}

function makeSample(sequence, overrides = {}) {
  return {
    deviceId: 'WRIST-A1',
    latitude: -23.55052,
    longitude: -46.633308,
    accuracyMeters: 5.2,
    hdop: 1.1,
    satellitesUsed: 8,
    fixType: '3D',
    capturedAtUtc: Date.now() - 1_000,
    receivedAt: Date.now(),
    sequence,
    ...overrides,
  };
}

let testEnv;

describe('Realtime Database Security Rules — Pulseira SOS (Etapa 01.1)', () => {
  before(async () => {
    const [host, portStr] = (process.env.FIREBASE_DATABASE_EMULATOR_HOST || '127.0.0.1:9000').split(':');
    testEnv = await initializeTestEnvironment({
      projectId: PROJECT_ID,
      database: {
        host,
        port: Number(portStr),
        rules: fs.readFileSync(RULES_PATH, 'utf8'),
      },
    });
  });

  beforeEach(async () => {
    await testEnv.clearDatabase();
  });

  after(async () => {
    await testEnv.cleanup();
  });

  async function seedTrackingSession(emergencyId = 'em-a1', metaOverrides = {}) {
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      const db = ctx.database();
      const meta = makeMeta(USER_A, metaOverrides);
      const sampleTimestamp = Math.min(meta.startedAt + 1_000, Date.now() - 1_000);
      const initialSample = makeSample(1, {
        capturedAtUtc: sampleTimestamp - 500,
        receivedAt: sampleTimestamp,
      });
      await set(ref(db, `trackingSessions/${emergencyId}`), {
        meta,
        serviceStatus: {
          status: meta.status,
          alertState: 'ALERT_PENDING',
          startedAt: meta.startedAt,
          expiresAt: meta.expiresAt,
        },
        tokenControl: {
          activeTokenId: ACTIVE_TOKEN_ID,
        },
        authorizedContacts: {
          [CONTACT_USER]: true,
        },
        publicStatus: {
          gnssState: 'VALID',
          batteryPercentage: 84,
          lastUpdatedAt: sampleTimestamp,
        },
        current: initialSample,
        samples: {
          '1': initialSample,
        },
      });
    });
  }

  describe('1. Acesso negado a usuários não autenticados', () => {
    it('nega leitura e escrita em todos os nós para usuário não autenticado', async () => {
      await seedTrackingSession();
      const unauthDb = testEnv.unauthenticatedContext().database();

      await assertFails(get(ref(unauthDb, '/')));
      await assertFails(get(ref(unauthDb, 'trackingSessions')));
      await assertFails(get(ref(unauthDb, 'trackingSessions/em-a1')));
      await assertFails(get(ref(unauthDb, 'trackingSessions/em-a1/meta')));
      await assertFails(get(ref(unauthDb, 'trackingSessions/em-a1/serviceStatus')));
      await assertFails(get(ref(unauthDb, 'trackingSessions/em-a1/publicStatus')));
      await assertFails(get(ref(unauthDb, 'trackingSessions/em-a1/current')));
      await assertFails(get(ref(unauthDb, 'trackingSessions/em-a1/samples')));
      await assertFails(get(ref(unauthDb, 'trackingSessions/em-a1/tokenControl')));
      await assertFails(set(ref(unauthDb, 'trackingSessions/em-a1/current'), makeSample(2)));
    });
  });

  describe('2. Isolamento entre usuários e acesso não autorizado às coordenadas', () => {
    it('impede que Usuário B leia ou modifique qualquer nó da sessão do Usuário A', async () => {
      await seedTrackingSession();
      const dbB = testEnv.authenticatedContext(USER_B).database();

      await assertFails(get(ref(dbB, 'trackingSessions/em-a1/meta')));
      await assertFails(get(ref(dbB, 'trackingSessions/em-a1/serviceStatus')));
      await assertFails(get(ref(dbB, 'trackingSessions/em-a1/publicStatus')));
      await assertFails(get(ref(dbB, 'trackingSessions/em-a1/current')));
      await assertFails(get(ref(dbB, 'trackingSessions/em-a1/samples')));
      await assertFails(get(ref(dbB, 'trackingSessions/em-a1/tokenControl')));
      await assertFails(get(ref(dbB, 'trackingSessions/em-a1/authorizedContacts')));

      await assertFails(set(ref(dbB, 'trackingSessions/em-a1/current'), makeSample(2)));
      await assertFails(set(ref(dbB, 'trackingSessions/em-a1/samples/2'), makeSample(2)));
      await assertFails(
        update(ref(dbB, 'trackingSessions/em-a1/meta'), {
          status: 'CLOSING',
          closeRequestedAt: serverTimestamp(),
        }),
      );
    });

    it('impede contato externo com claim de outra sessão ou token revogado de ler coordenadas', async () => {
      await seedTrackingSession();

      const wrongSessionContactDb = testEnv
        .authenticatedContext(CONTACT_CUSTOM_UID, {
          role: 'tracking_contact',
          emergencyId: 'em-other',
          tokenId: ACTIVE_TOKEN_ID,
        })
        .database();

      const revokedTokenContactDb = testEnv
        .authenticatedContext(CONTACT_CUSTOM_UID, {
          role: 'tracking_contact',
          emergencyId: 'em-a1',
          tokenId: REVOKED_TOKEN_ID,
        })
        .database();

      await assertFails(get(ref(wrongSessionContactDb, 'trackingSessions/em-a1/current')));
      await assertFails(get(ref(wrongSessionContactDb, 'trackingSessions/em-a1/samples')));
      await assertFails(get(ref(wrongSessionContactDb, 'trackingSessions/em-a1/serviceStatus')));
      await assertFails(get(ref(revokedTokenContactDb, 'trackingSessions/em-a1/current')));
      await assertFails(get(ref(revokedTokenContactDb, 'trackingSessions/em-a1/publicStatus')));
    });
  });

  describe('3. Fronteira de confiança, integridade GNSS e separação proprietário vs. contato', () => {
    it('bloqueia criação fraudulenta de meta e adulteração de serviceStatus/tokens pelo proprietário, permitindo apenas telemetria e GNSS válidos', async () => {
      await seedTrackingSession('em-a1');
      const dbA = testEnv.authenticatedContext(USER_A).database();

      // Proprietário NÃO pode criar meta de nova sessão diretamente (exclusivo backend)
      await assertFails(set(ref(dbA, 'trackingSessions/em-new-client/meta'), makeMeta(USER_A)));
      await assertFails(set(ref(dbA, 'trackingSessions/em-spoof/meta'), makeMeta(USER_B)));

      // Proprietário NÃO pode alterar confirmações de serviço confiável (serviceStatus)
      await assertFails(
        update(ref(dbA, 'trackingSessions/em-a1/serviceStatus'), { alertState: 'ALERT_DELIVERED' }),
      );
      await assertFails(
        set(ref(dbA, 'trackingSessions/em-a1/publicStatus'), {
          gnssState: 'VALID',
          lastUpdatedAt: Date.now(),
          alertConfirmed: true,
        }),
      );

      // Atualização atômica (multi-path) de current + samples/2 aceita
      const sample2 = makeSample(2, { latitude: -23.551 });
      await assertSucceeds(
        update(ref(dbA, 'trackingSessions/em-a1'), {
          current: sample2,
          'samples/2': sample2,
        }),
      );

      // Atualização sequencial (current -> samples/3) também aceita
      const sample3 = makeSample(3, { latitude: -23.552 });
      await assertSucceeds(set(ref(dbA, 'trackingSessions/em-a1/current'), sample3));
      await assertSucceeds(set(ref(dbA, 'trackingSessions/em-a1/samples/3'), sample3));

      // Atualização válida de publicStatus (telemetria declarada)
      await assertSucceeds(
        set(ref(dbA, 'trackingSessions/em-a1/publicStatus'), {
          gnssState: 'VALID',
          batteryPercentage: 82,
          lastUpdatedAt: Date.now(),
        }),
      );

      // Rejeita sequência repetida/regressiva em current
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/current'), makeSample(3)));
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/current'), makeSample(2)));

      // Rejeita sample fora de sincronia com current (antes de atualizar current ou com coords divergentes)
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/samples/4'), makeSample(4)));
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/samples/1'), makeSample(1)));
      const sample4 = makeSample(4, { latitude: -23.553 });
      await assertSucceeds(set(ref(dbA, 'trackingSessions/em-a1/current'), sample4));
      await assertFails(
        set(ref(dbA, 'trackingSessions/em-a1/samples/4'), makeSample(4, { latitude: -23.999 })),
      );

      // Rejeita coordenadas fora de faixa, NO_FIX e timestamps no futuro distante
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/current'), makeSample(5, { latitude: 95 })));
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/current'), makeSample(5, { fixType: 'NO_FIX' })));
      await assertFails(
        set(
          ref(dbA, 'trackingSessions/em-a1/current'),
          makeSample(5, { receivedAt: Date.now() + 10 * 60_000 }),
        ),
      );
      await assertFails(
        set(
          ref(dbA, 'trackingSessions/em-a1/current'),
          makeSample(5, { capturedAtUtc: Date.now() + 10 * 60_000 }),
        ),
      );

      // Proprietário NÃO pode criar/ler/revogar tokenControl, authorizedContacts nem transferir ownerId
      await assertFails(
        set(ref(dbA, 'trackingSessions/em-a1/tokenControl'), { activeTokenId: 'forged-token' }),
      );
      await assertFails(
        set(ref(dbA, 'trackingSessions/em-a1/authorizedContacts/user-x'), true),
      );
      await assertFails(get(ref(dbA, 'trackingSessions/em-a1/tokenControl')));
      await assertFails(get(ref(dbA, 'trackingSessions/em-a1/authorizedContacts')));
      await assertFails(update(ref(dbA, 'trackingSessions/em-a1/meta'), { ownerId: USER_B }));

      // Proprietário NÃO pode excluir coordenadas enquanto sessão está ativa
      await assertFails(remove(ref(dbA, 'trackingSessions/em-a1/current')));
      await assertFails(remove(ref(dbA, 'trackingSessions/em-a1/samples')));
    });

    it('permite ao contato externo autorizado apenas leitura de serviceStatus, publicStatus, current e samples (nunca meta nem escrita)', async () => {
      await seedTrackingSession();

      const contactByTokenDb = testEnv
        .authenticatedContext(CONTACT_CUSTOM_UID, {
          role: 'tracking_contact',
          emergencyId: 'em-a1',
          tokenId: ACTIVE_TOKEN_ID,
        })
        .database();

      await assertSucceeds(get(ref(contactByTokenDb, 'trackingSessions/em-a1/serviceStatus')));
      await assertSucceeds(get(ref(contactByTokenDb, 'trackingSessions/em-a1/publicStatus')));
      await assertSucceeds(get(ref(contactByTokenDb, 'trackingSessions/em-a1/current')));
      await assertSucceeds(get(ref(contactByTokenDb, 'trackingSessions/em-a1/samples')));

      await assertFails(get(ref(contactByTokenDb, 'trackingSessions/em-a1/meta')));
      await assertFails(get(ref(contactByTokenDb, 'trackingSessions/em-a1/tokenControl')));
      await assertFails(set(ref(contactByTokenDb, 'trackingSessions/em-a1/current'), makeSample(2)));
      await assertFails(remove(ref(contactByTokenDb, 'trackingSessions/em-a1/samples/1')));

      const contactByUidDb = testEnv.authenticatedContext(CONTACT_USER).database();
      await assertSucceeds(get(ref(contactByUidDb, 'trackingSessions/em-a1/serviceStatus')));
      await assertSucceeds(get(ref(contactByUidDb, 'trackingSessions/em-a1/current')));
      await assertFails(get(ref(contactByUidDb, 'trackingSessions/em-a1/meta')));
      await assertFails(set(ref(contactByUidDb, 'trackingSessions/em-a1/current'), makeSample(2)));
    });
  });

  describe('4. Encerramento, revogação imediata e retenção fixa de 96 horas (endedAt + 96h)', () => {
    it('revoga imediatamente o contato externo ao entrar em CLOSING, bloqueia escrita e impede acesso após expiresAt sem backend', async () => {
      await seedTrackingSession();
      const dbA = testEnv.authenticatedContext(USER_A).database();
      const contactByTokenDb = testEnv
        .authenticatedContext(CONTACT_CUSTOM_UID, {
          role: 'tracking_contact',
          emergencyId: 'em-a1',
          tokenId: ACTIVE_TOKEN_ID,
        })
        .database();
      const contactByUidDb = testEnv.authenticatedContext(CONTACT_USER).database();

      // Antes de encerrar, contato consegue ler
      await assertSucceeds(get(ref(contactByTokenDb, 'trackingSessions/em-a1/current')));
      await assertSucceeds(get(ref(contactByUidDb, 'trackingSessions/em-a1/current')));

      // Proprietário NÃO pode gravar CLOSED nem endedAt diretamente (exclusivo backend)
      await assertFails(
        update(ref(dbA, 'trackingSessions/em-a1/meta'), {
          status: 'CLOSED',
          endedAt: Date.now(),
        }),
      );

      // Proprietário NÃO pode escrever ou reduzir coordinateRetentionUntil
      await assertFails(
        update(ref(dbA, 'trackingSessions/em-a1/meta'), {
          status: 'CLOSING',
          closeRequestedAt: serverTimestamp(),
          coordinateRetentionUntil: Date.now() + TWENTY_FOUR_HOURS_MS,
        }),
      );

      // Proprietário PODE solicitar encerramento (ACTIVE -> CLOSING + closeRequestedAt)
      await assertSucceeds(
        update(ref(dbA, 'trackingSessions/em-a1/meta'), {
          status: 'CLOSING',
          closeRequestedAt: serverTimestamp(),
        }),
      );

      // Imediatamente após CLOSING (sem aguardar 96h):
      // 1) Contato externo (token e conta Google) perde acesso imediato a todos os nós legíveis
      await assertFails(get(ref(contactByTokenDb, 'trackingSessions/em-a1/current')));
      await assertFails(get(ref(contactByTokenDb, 'trackingSessions/em-a1/samples')));
      await assertFails(get(ref(contactByTokenDb, 'trackingSessions/em-a1/publicStatus')));
      await assertFails(get(ref(contactByTokenDb, 'trackingSessions/em-a1/serviceStatus')));
      await assertFails(get(ref(contactByUidDb, 'trackingSessions/em-a1/current')));
      await assertFails(get(ref(contactByUidDb, 'trackingSessions/em-a1/samples')));

      // 2) Bloqueia novas escritas GNSS e publicStatus
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/current'), makeSample(2)));
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/samples/2'), makeSample(2)));
      await assertFails(
        set(ref(dbA, 'trackingSessions/em-a1/publicStatus'), {
          gnssState: 'STALE',
          lastUpdatedAt: Date.now(),
        }),
      );

      // 3) Proprietário não consegue reabrir para ACTIVE nem avançar para CLOSED
      await assertFails(update(ref(dbA, 'trackingSessions/em-a1/meta'), { status: 'ACTIVE' }));
      await assertFails(
        update(ref(dbA, 'trackingSessions/em-a1/meta'), { status: 'CLOSED', endedAt: Date.now() }),
      );

      // 4) Enquanto CLOSING e expiresAt > now, proprietário ainda consulta, mas não pode excluir prematuramente
      await assertSucceeds(get(ref(dbA, 'trackingSessions/em-a1/meta')));
      await assertSucceeds(get(ref(dbA, 'trackingSessions/em-a1/current')));
      await assertSucceeds(get(ref(dbA, 'trackingSessions/em-a1/samples')));
      await assertFails(remove(ref(dbA, 'trackingSessions/em-a1/samples')));
    });

    it('95h59 após encerramento normal (CLOSED): permite leitura ao proprietário, bloqueia contato externo e bloqueia expurgo físico', async () => {
      const endedAt = Date.now() - NINETY_FIVE_HOURS_59_MIN_MS;
      await seedTrackingSession('em-closed-95h59', {
        status: 'CLOSED',
        startedAt: endedAt - 30 * 60_000,
        expiresAt: endedAt + 30 * 60_000,
        endedAt,
        coordinateRetentionUntil: endedAt + NINETY_SIX_HOURS_MS,
      });

      const dbA = testEnv.authenticatedContext(USER_A).database();
      const contactByTokenDb = testEnv
        .authenticatedContext(CONTACT_CUSTOM_UID, {
          role: 'tracking_contact',
          emergencyId: 'em-closed-95h59',
          tokenId: ACTIVE_TOKEN_ID,
        })
        .database();

      // Proprietário ainda lê em 95h59
      await assertSucceeds(get(ref(dbA, 'trackingSessions/em-closed-95h59/current')));
      await assertSucceeds(get(ref(dbA, 'trackingSessions/em-closed-95h59/samples')));
      await assertSucceeds(get(ref(dbA, 'trackingSessions/em-closed-95h59/meta')));

      // Contato externo continua bloqueado após encerramento (sem aguardar 96h)
      await assertFails(get(ref(contactByTokenDb, 'trackingSessions/em-closed-95h59/current')));
      await assertFails(get(ref(contactByTokenDb, 'trackingSessions/em-closed-95h59/samples')));

      // Expurgo físico ainda proibido antes de completar 96h
      await assertFails(remove(ref(dbA, 'trackingSessions/em-closed-95h59/current')));
      await assertFails(remove(ref(dbA, 'trackingSessions/em-closed-95h59/samples')));
    });

    it('96h após encerramento normal (CLOSED): bloqueia leitura inclusive ao proprietário e permite expurgo físico de current/samples preservando meta', async () => {
      const endedAt = Date.now() - (NINETY_SIX_HOURS_MS + 1_000);
      await seedTrackingSession('em-closed-96h', {
        status: 'CLOSED',
        startedAt: endedAt - 30 * 60_000,
        expiresAt: endedAt + 30 * 60_000,
        endedAt,
        coordinateRetentionUntil: endedAt + NINETY_SIX_HOURS_MS,
      });

      const dbA = testEnv.authenticatedContext(USER_A).database();

      // Leitura bloqueada inclusive para o proprietário após 96h
      await assertFails(get(ref(dbA, 'trackingSessions/em-closed-96h/current')));
      await assertFails(get(ref(dbA, 'trackingSessions/em-closed-96h/samples')));

      // Metadados da sessão continuam legíveis para auditoria e protegidos contra remoção
      await assertSucceeds(get(ref(dbA, 'trackingSessions/em-closed-96h/meta')));
      await assertFails(remove(ref(dbA, 'trackingSessions/em-closed-96h/meta')));

      // Expurgo físico permitido exclusivamente para current e samples após 96h
      await assertSucceeds(remove(ref(dbA, 'trackingSessions/em-closed-96h/current')));
      await assertSucceeds(remove(ref(dbA, 'trackingSessions/em-closed-96h/samples')));
    });

    it('encerramento por expiração (EXPIRED, endedAt == expiresAt): aplica exatamente a janela fixa de 96h (95h59 lê, 96h bloqueia e libera expurgo)', async () => {
      // Caso A: EXPIRED há 95h59
      const expired95h59 = Date.now() - NINETY_FIVE_HOURS_59_MIN_MS;
      await seedTrackingSession('em-expired-95h59', {
        status: 'EXPIRED',
        startedAt: expired95h59 - ONE_HOUR_MS,
        expiresAt: expired95h59,
        endedAt: expired95h59,
        coordinateRetentionUntil: expired95h59 + NINETY_SIX_HOURS_MS,
      });

      const dbA = testEnv.authenticatedContext(USER_A).database();
      const contactByToken95 = testEnv
        .authenticatedContext(CONTACT_CUSTOM_UID, {
          role: 'tracking_contact',
          emergencyId: 'em-expired-95h59',
          tokenId: ACTIVE_TOKEN_ID,
        })
        .database();

      await assertSucceeds(get(ref(dbA, 'trackingSessions/em-expired-95h59/current')));
      await assertSucceeds(get(ref(dbA, 'trackingSessions/em-expired-95h59/samples')));
      await assertFails(get(ref(contactByToken95, 'trackingSessions/em-expired-95h59/current')));
      await assertFails(remove(ref(dbA, 'trackingSessions/em-expired-95h59/current')));
      await assertFails(remove(ref(dbA, 'trackingSessions/em-expired-95h59/samples')));

      // Caso B: EXPIRED há >= 96h
      const expired96h = Date.now() - (NINETY_SIX_HOURS_MS + 1_000);
      await seedTrackingSession('em-expired-96h', {
        status: 'EXPIRED',
        startedAt: expired96h - ONE_HOUR_MS,
        expiresAt: expired96h,
        endedAt: expired96h,
        coordinateRetentionUntil: expired96h + NINETY_SIX_HOURS_MS,
      });

      await assertFails(get(ref(dbA, 'trackingSessions/em-expired-96h/current')));
      await assertFails(get(ref(dbA, 'trackingSessions/em-expired-96h/samples')));
      await assertSucceeds(get(ref(dbA, 'trackingSessions/em-expired-96h/meta')));
      await assertFails(remove(ref(dbA, 'trackingSessions/em-expired-96h/meta')));
      await assertSucceeds(remove(ref(dbA, 'trackingSessions/em-expired-96h/current')));
      await assertSucceeds(remove(ref(dbA, 'trackingSessions/em-expired-96h/samples')));
    });

    it('ausência de coordinateRetentionUntil ou expiresAt vencido sem transição: NUNCA concede acesso indefinido', async () => {
      const recentEndedAt = Date.now() - 5 * 60_000;
      const dbA = testEnv.authenticatedContext(USER_A).database();

      // 1) CLOSED sem coordinateRetentionUntil
      await seedTrackingSession('em-closed-no-retention', {
        status: 'CLOSED',
        startedAt: recentEndedAt - 30 * 60_000,
        expiresAt: recentEndedAt + 30 * 60_000,
        endedAt: recentEndedAt,
      });
      await assertFails(get(ref(dbA, 'trackingSessions/em-closed-no-retention/current')));
      await assertFails(get(ref(dbA, 'trackingSessions/em-closed-no-retention/samples')));
      await assertFails(remove(ref(dbA, 'trackingSessions/em-closed-no-retention/samples')));

      // 2) EXPIRED sem coordinateRetentionUntil
      await seedTrackingSession('em-expired-no-retention', {
        status: 'EXPIRED',
        startedAt: recentEndedAt - ONE_HOUR_MS,
        expiresAt: recentEndedAt,
        endedAt: recentEndedAt,
      });
      await assertFails(get(ref(dbA, 'trackingSessions/em-expired-no-retention/current')));
      await assertFails(get(ref(dbA, 'trackingSessions/em-expired-no-retention/samples')));
      await assertFails(remove(ref(dbA, 'trackingSessions/em-expired-no-retention/samples')));

      // 3) ACTIVE com expiresAt <= now (ainda sem transição para EXPIRED e sem coordinateRetentionUntil)
      const expiredStart = Date.now() - 2 * ONE_HOUR_MS;
      await seedTrackingSession('em-active-stale', {
        status: 'ACTIVE',
        startedAt: expiredStart,
        expiresAt: expiredStart + ONE_HOUR_MS,
      });
      const contactByTokenStale = testEnv
        .authenticatedContext(CONTACT_CUSTOM_UID, {
          role: 'tracking_contact',
          emergencyId: 'em-active-stale',
          tokenId: ACTIVE_TOKEN_ID,
        })
        .database();

      await assertFails(set(ref(dbA, 'trackingSessions/em-active-stale/current'), makeSample(2)));
      await assertFails(get(ref(dbA, 'trackingSessions/em-active-stale/current')));
      await assertFails(get(ref(dbA, 'trackingSessions/em-active-stale/samples')));
      await assertFails(get(ref(contactByTokenStale, 'trackingSessions/em-active-stale/current')));
    });

    it('rejeita tentativa de reduzir a retenção (fórmula divergente de endedAt + 96h)', async () => {
      const endedAt = Date.now() - 5 * 60_000;
      const dbA = testEnv.authenticatedContext(USER_A).database();

      // Mesmo dentro das 24h, se coordinateRetentionUntil foi reduzido (!== endedAt + 96h), leitura e expurgo são negados
      await seedTrackingSession('em-reduced-retention', {
        status: 'CLOSED',
        startedAt: endedAt - 30 * 60_000,
        expiresAt: endedAt + 30 * 60_000,
        endedAt,
        coordinateRetentionUntil: endedAt + TWENTY_FOUR_HOURS_MS,
      });
      await assertFails(get(ref(dbA, 'trackingSessions/em-reduced-retention/current')));
      await assertFails(get(ref(dbA, 'trackingSessions/em-reduced-retention/samples')));

      // Também bloqueia expurgo prematuro se retenção foi falsificada no passado (!== endedAt + 96h)
      const endedTwoDaysAgo = Date.now() - 48 * ONE_HOUR_MS;
      await seedTrackingSession('em-reduced-past', {
        status: 'CLOSED',
        startedAt: endedTwoDaysAgo - 30 * 60_000,
        expiresAt: endedTwoDaysAgo + 30 * 60_000,
        endedAt: endedTwoDaysAgo,
        coordinateRetentionUntil: endedTwoDaysAgo + TWENTY_FOUR_HOURS_MS,
      });
      await assertFails(remove(ref(dbA, 'trackingSessions/em-reduced-past/current')));
      await assertFails(remove(ref(dbA, 'trackingSessions/em-reduced-past/samples')));
    });
  });
});
