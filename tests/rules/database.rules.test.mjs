import fs from 'node:fs';
import path from 'node:path';
import { after, before, beforeEach, describe, it } from 'node:test';
import {
  assertFails,
  assertSucceeds,
  initializeTestEnvironment,
} from '@firebase/rules-unit-testing';
import { get, ref, remove, set, update } from 'firebase/database';

const PROJECT_ID = 'demo-pulseira-sos';
const RULES_PATH = path.resolve(process.cwd(), 'database.rules.json');

const USER_A = 'user-a-test';
const USER_B = 'user-b-test';
const CONTACT_USER = 'contact-google-test';
const CONTACT_CUSTOM_UID = 'contact-token-session-1';
const ACTIVE_TOKEN_ID = 'sha256-fictitious-active-token-id-0001';
const REVOKED_TOKEN_ID = 'sha256-fictitious-revoked-token-id-9999';

function makeMeta(ownerId, overrides = {}) {
  const startedAt = Date.now() - 10_000;
  const expiresAt = startedAt + 60 * 60_000;
  return {
    ownerId,
    deviceId: 'WRIST-A1',
    status: 'ACTIVE',
    startedAt,
    expiresAt,
    retentionUntil: expiresAt + 96 * 60 * 60_000,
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

describe('Realtime Database Security Rules — Pulseira SOS', () => {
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

  async function seedActiveTrackingSession(emergencyId = 'em-a1', metaOverrides = {}) {
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      const db = ctx.database();
      await set(ref(db, `trackingSessions/${emergencyId}`), {
        meta: makeMeta(USER_A, metaOverrides),
        tokenControl: {
          activeTokenId: ACTIVE_TOKEN_ID,
        },
        authorizedContacts: {
          [CONTACT_USER]: true,
        },
        publicStatus: {
          gnssState: 'VALID',
          batteryPercentage: 84,
          lastUpdatedAt: Date.now(),
        },
        current: makeSample(1),
        samples: {
          '1': makeSample(1),
        },
      });
    });
  }

  describe('1. Acesso negado a usuários não autenticados', () => {
    it('nega leitura e escrita em todos os nós para usuário não autenticado', async () => {
      await seedActiveTrackingSession();
      const unauthDb = testEnv.unauthenticatedContext().database();

      await assertFails(get(ref(unauthDb, '/')));
      await assertFails(get(ref(unauthDb, 'trackingSessions')));
      await assertFails(get(ref(unauthDb, 'trackingSessions/em-a1')));
      await assertFails(get(ref(unauthDb, 'trackingSessions/em-a1/meta')));
      await assertFails(get(ref(unauthDb, 'trackingSessions/em-a1/publicStatus')));
      await assertFails(get(ref(unauthDb, 'trackingSessions/em-a1/current')));
      await assertFails(get(ref(unauthDb, 'trackingSessions/em-a1/samples')));
      await assertFails(get(ref(unauthDb, 'trackingSessions/em-a1/tokenControl')));
      await assertFails(set(ref(unauthDb, 'trackingSessions/em-a1/current'), makeSample(2)));
    });
  });

  describe('2. Isolamento entre usuários e acesso não autorizado às coordenadas', () => {
    it('impede que Usuário B leia ou modifique qualquer dado ou coordenada da sessão do Usuário A', async () => {
      await seedActiveTrackingSession();
      const dbB = testEnv.authenticatedContext(USER_B).database();

      await assertFails(get(ref(dbB, 'trackingSessions/em-a1/meta')));
      await assertFails(get(ref(dbB, 'trackingSessions/em-a1/publicStatus')));
      await assertFails(get(ref(dbB, 'trackingSessions/em-a1/current')));
      await assertFails(get(ref(dbB, 'trackingSessions/em-a1/samples')));
      await assertFails(get(ref(dbB, 'trackingSessions/em-a1/tokenControl')));
      await assertFails(get(ref(dbB, 'trackingSessions/em-a1/authorizedContacts')));

      await assertFails(set(ref(dbB, 'trackingSessions/em-a1/current'), makeSample(2)));
      await assertFails(set(ref(dbB, 'trackingSessions/em-a1/samples/2'), makeSample(2)));
      await assertFails(
        update(ref(dbB, 'trackingSessions/em-a1/meta'), { status: 'CLOSED', endedAt: Date.now() }),
      );
    });

    it('impede contato externo com claim de outra sessão ou token revogado de ler coordenadas', async () => {
      await seedActiveTrackingSession();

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
      await assertFails(get(ref(revokedTokenContactDb, 'trackingSessions/em-a1/current')));
      await assertFails(get(ref(revokedTokenContactDb, 'trackingSessions/em-a1/publicStatus')));
    });
  });

  describe('3. Separação entre proprietário autenticado e contato externo autorizado', () => {
    it('permite ao proprietário criar sessão, publicar amostras válidas e bloqueia manipulação de tokens/ACL', async () => {
      const dbA = testEnv.authenticatedContext(USER_A).database();

      // Proprietário não pode criar meta com ownerId de terceiro
      await assertFails(set(ref(dbA, 'trackingSessions/em-spoof/meta'), makeMeta(USER_B)));

      // Criação legítima de meta + status + primeira amostra
      await assertSucceeds(set(ref(dbA, 'trackingSessions/em-own/meta'), makeMeta(USER_A)));
      await assertSucceeds(
        set(ref(dbA, 'trackingSessions/em-own/publicStatus'), {
          gnssState: 'VALID',
          batteryPercentage: 90,
          lastUpdatedAt: Date.now(),
        }),
      );
      await assertSucceeds(set(ref(dbA, 'trackingSessions/em-own/samples/1'), makeSample(1)));
      await assertSucceeds(set(ref(dbA, 'trackingSessions/em-own/current'), makeSample(1)));

      // Próxima amostra monotônica aceita
      await assertSucceeds(set(ref(dbA, 'trackingSessions/em-own/samples/2'), makeSample(2)));
      await assertSucceeds(set(ref(dbA, 'trackingSessions/em-own/current'), makeSample(2)));

      // Rejeita sequência repetida/regressiva, coordenadas inválidas e NO_FIX em current
      await assertFails(set(ref(dbA, 'trackingSessions/em-own/current'), makeSample(2)));
      await assertFails(set(ref(dbA, 'trackingSessions/em-own/samples/1'), makeSample(1)));
      await assertFails(set(ref(dbA, 'trackingSessions/em-own/current'), makeSample(3, { latitude: 95 })));
      await assertFails(set(ref(dbA, 'trackingSessions/em-own/current'), makeSample(3, { fixType: 'NO_FIX' })));

      // Proprietário NÃO pode criar, ler ou revogar tokenControl nem authorizedContacts
      await assertFails(
        set(ref(dbA, 'trackingSessions/em-own/tokenControl'), { activeTokenId: 'forged-token' }),
      );
      await assertFails(
        set(ref(dbA, 'trackingSessions/em-own/authorizedContacts/user-x'), true),
      );
      await assertFails(get(ref(dbA, 'trackingSessions/em-own/tokenControl')));
      await assertFails(get(ref(dbA, 'trackingSessions/em-own/authorizedContacts')));

      // Proprietário NÃO pode transferir ownerId em meta
      await assertFails(update(ref(dbA, 'trackingSessions/em-own/meta'), { ownerId: USER_B }));
    });

    it('permite ao contato externo autorizado apenas leitura de publicStatus, current e samples (nunca meta nem escrita)', async () => {
      await seedActiveTrackingSession();

      // Via Custom Auth Token (claim confiável)
      const contactByTokenDb = testEnv
        .authenticatedContext(CONTACT_CUSTOM_UID, {
          role: 'tracking_contact',
          emergencyId: 'em-a1',
          tokenId: ACTIVE_TOKEN_ID,
        })
        .database();

      await assertSucceeds(get(ref(contactByTokenDb, 'trackingSessions/em-a1/publicStatus')));
      await assertSucceeds(get(ref(contactByTokenDb, 'trackingSessions/em-a1/current')));
      await assertSucceeds(get(ref(contactByTokenDb, 'trackingSessions/em-a1/samples')));

      // Contato externo NÃO lê meta (ownerId), tokenControl, nem consegue escrever/excluir
      await assertFails(get(ref(contactByTokenDb, 'trackingSessions/em-a1/meta')));
      await assertFails(get(ref(contactByTokenDb, 'trackingSessions/em-a1/tokenControl')));
      await assertFails(set(ref(contactByTokenDb, 'trackingSessions/em-a1/current'), makeSample(2)));
      await assertFails(remove(ref(contactByTokenDb, 'trackingSessions/em-a1/samples/1')));

      // Via conta Google autorizada em authorizedContacts
      const contactByUidDb = testEnv.authenticatedContext(CONTACT_USER).database();
      await assertSucceeds(get(ref(contactByUidDb, 'trackingSessions/em-a1/current')));
      await assertFails(get(ref(contactByUidDb, 'trackingSessions/em-a1/meta')));
      await assertFails(set(ref(contactByUidDb, 'trackingSessions/em-a1/current'), makeSample(2)));
    });
  });

  describe('4. Encerramento e expiração de sessão bloqueiam novas operações de rastreamento', () => {
    it('após encerramento (CLOSED), bloqueia novas coordenadas, reabertura e acesso de leitura do contato externo', async () => {
      await seedActiveTrackingSession();
      const dbA = testEnv.authenticatedContext(USER_A).database();
      const contactByTokenDb = testEnv
        .authenticatedContext(CONTACT_CUSTOM_UID, {
          role: 'tracking_contact',
          emergencyId: 'em-a1',
          tokenId: ACTIVE_TOKEN_ID,
        })
        .database();
      const contactByUidDb = testEnv.authenticatedContext(CONTACT_USER).database();

      // Antes do encerramento, contato consegue ler
      await assertSucceeds(get(ref(contactByTokenDb, 'trackingSessions/em-a1/current')));

      // Proprietário encerra a sessão com status CLOSED + endedAt
      await assertSucceeds(
        update(ref(dbA, 'trackingSessions/em-a1/meta'), {
          status: 'CLOSED',
          endedAt: Date.now(),
        }),
      );

      // Após CLOSED:
      // 1) Proprietário não consegue publicar novas coordenadas nem alterar publicStatus
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/current'), makeSample(2)));
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/samples/2'), makeSample(2)));
      await assertFails(
        set(ref(dbA, 'trackingSessions/em-a1/publicStatus'), {
          gnssState: 'STALE',
          lastUpdatedAt: Date.now(),
        }),
      );

      // 2) Proprietário não consegue reabrir a sessão
      await assertFails(update(ref(dbA, 'trackingSessions/em-a1/meta'), { status: 'ACTIVE' }));

      // 3) Contato externo perde acesso imediato às coordenadas e status
      await assertFails(get(ref(contactByTokenDb, 'trackingSessions/em-a1/current')));
      await assertFails(get(ref(contactByTokenDb, 'trackingSessions/em-a1/samples')));
      await assertFails(get(ref(contactByTokenDb, 'trackingSessions/em-a1/publicStatus')));
      await assertFails(get(ref(contactByUidDb, 'trackingSessions/em-a1/current')));

      // 4) Proprietário ainda pode consultar seu próprio histórico encerrado
      await assertSucceeds(get(ref(dbA, 'trackingSessions/em-a1/meta')));
      await assertSucceeds(get(ref(dbA, 'trackingSessions/em-a1/samples')));
    });

    it('bloqueia publicação e leitura de contato externo quando a sessão já expirou (expiresAt <= now)', async () => {
      const expiredStart = Date.now() - 2 * 60 * 60_000;
      await seedActiveTrackingSession('em-expired', {
        startedAt: expiredStart,
        expiresAt: expiredStart + 60 * 60_000, // já expirada há 1h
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
  });
});
