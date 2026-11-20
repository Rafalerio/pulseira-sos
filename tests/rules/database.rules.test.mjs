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

const NINETY_SIX_HOURS_MS = 96 * 60 * 60_000;

function makeMeta(ownerId, overrides = {}) {
  const startedAt = Date.now() - 10_000;
  const expiresAt = startedAt + 60 * 60_000;
  return {
    ownerId,
    deviceId: 'WRIST-A1',
    status: 'ACTIVE',
    startedAt,
    expiresAt,
    coordinateRetentionUntil: expiresAt + NINETY_SIX_HOURS_MS,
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
      const initialSample = makeSample(1, {
        receivedAt: Math.max(meta.startedAt + 1_000, Date.now() - 2_000),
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
          lastUpdatedAt: Math.max(meta.startedAt + 1_000, Date.now() - 2_000),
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

  describe('4. Encerramento, expiração e retenção de 96 horas', () => {
    it('bloqueia encerramento definitivo direto pelo cliente, permite solicitar CLOSING e trava imediatamente novas coordenadas e leitura de contatos', async () => {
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

      // Proprietário NÃO pode gravar CLOSED nem endedAt diretamente (exclusivo backend)
      await assertFails(
        update(ref(dbA, 'trackingSessions/em-a1/meta'), {
          status: 'CLOSED',
          endedAt: Date.now(),
        }),
      );

      // Proprietário PODE solicitar encerramento (ACTIVE -> CLOSING + closeRequestedAt)
      await assertSucceeds(
        update(ref(dbA, 'trackingSessions/em-a1/meta'), {
          status: 'CLOSING',
          closeRequestedAt: serverTimestamp(),
        }),
      );

      // Imediatamente após CLOSING:
      // 1) Bloqueia novas escritas GNSS e publicStatus
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/current'), makeSample(2)));
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/samples/2'), makeSample(2)));
      await assertFails(
        set(ref(dbA, 'trackingSessions/em-a1/publicStatus'), {
          gnssState: 'STALE',
          lastUpdatedAt: Date.now(),
        }),
      );

      // 2) Proprietário não consegue reabrir para ACTIVE nem avançar para CLOSED
      await assertFails(update(ref(dbA, 'trackingSessions/em-a1/meta'), { status: 'ACTIVE' }));
      await assertFails(
        update(ref(dbA, 'trackingSessions/em-a1/meta'), { status: 'CLOSED', endedAt: Date.now() }),
      );

      // 3) Contato externo perde acesso imediato
      await assertFails(get(ref(contactByTokenDb, 'trackingSessions/em-a1/current')));
      await assertFails(get(ref(contactByTokenDb, 'trackingSessions/em-a1/samples')));
      await assertFails(get(ref(contactByTokenDb, 'trackingSessions/em-a1/publicStatus')));
      await assertFails(get(ref(contactByTokenDb, 'trackingSessions/em-a1/serviceStatus')));
      await assertFails(get(ref(contactByUidDb, 'trackingSessions/em-a1/current')));

      // 4) Proprietário ainda lê seu histórico dentro do prazo de 96h, mas não pode deletá-lo prematuramente
      await assertSucceeds(get(ref(dbA, 'trackingSessions/em-a1/meta')));
      await assertSucceeds(get(ref(dbA, 'trackingSessions/em-a1/samples')));
      await assertFails(remove(ref(dbA, 'trackingSessions/em-a1/samples')));
    });

    it('bloqueia publicação e leitura de contato externo quando a sessão já expirou (expiresAt <= now)', async () => {
      const expiredStart = Date.now() - 2 * 60 * 60_000;
      await seedTrackingSession('em-expired', {
        startedAt: expiredStart,
        expiresAt: expiredStart + 60 * 60_000,
      });

      const dbA = testEnv.authenticatedContext(USER_A).database();
      const contactByTokenDb = testEnv
        .authenticatedContext(CONTACT_CUSTOM_UID, {
          role: 'tracking_contact',
          emergencyId: 'em-expired',
          tokenId: ACTIVE_TOKEN_ID,
        })
        .database();

      await assertFails(set(ref(dbA, 'trackingSessions/em-expired/current'), makeSample(2)));
      await assertFails(get(ref(contactByTokenDb, 'trackingSessions/em-expired/current')));
    });

    it('após 96h do encerramento (coordinateRetentionUntil <= now), bloqueia leitura de coordenadas e permite expurgo físico controlado de current/samples sem afetar meta', async () => {
      const closedLongAgo = Date.now() - (NINETY_SIX_HOURS_MS + 60_000);
      await seedTrackingSession('em-past-96h', {
        status: 'CLOSED',
        startedAt: closedLongAgo - 30 * 60_000,
        expiresAt: closedLongAgo + 30 * 60_000,
        endedAt: closedLongAgo,
        coordinateRetentionUntil: closedLongAgo + NINETY_SIX_HOURS_MS,
      });

      const dbA = testEnv.authenticatedContext(USER_A).database();

      // Expiração lógica: nem o proprietário lê coordenadas vencidas (> 96h)
      await assertFails(get(ref(dbA, 'trackingSessions/em-past-96h/current')));
      await assertFails(get(ref(dbA, 'trackingSessions/em-past-96h/samples')));

      // Metadados da sessão continuam legíveis para auditoria e protegidos contra exclusão
      await assertSucceeds(get(ref(dbA, 'trackingSessions/em-past-96h/meta')));
      await assertFails(remove(ref(dbA, 'trackingSessions/em-past-96h/meta')));

      // Expurgo físico compatível com Spark: proprietário pode remover apenas current e samples vencidos
      await assertSucceeds(remove(ref(dbA, 'trackingSessions/em-past-96h/current')));
      await assertSucceeds(remove(ref(dbA, 'trackingSessions/em-past-96h/samples')));
    });
  });
});
