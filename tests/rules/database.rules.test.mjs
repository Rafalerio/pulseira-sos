import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { after, before, beforeEach, describe, it } from 'node:test';
import {
  assertFails,
  assertSucceeds,
  initializeTestEnvironment,
} from '@firebase/rules-unit-testing';
import {
  get,
  limitToFirst,
  orderByKey,
  query,
  ref,
  remove,
  serverTimestamp,
  set,
  update,
} from 'firebase/database';

const PROJECT_ID = 'demo-pulseira-sos';
const RULES_PATH = path.resolve(process.cwd(), 'database.rules.json');

const USER_A = 'user-a-test';
const USER_B = 'user-b-test';
const CONTACT_USER = 'contact-google-test';
const CONTACT_CUSTOM_UID = 'contact-token-session-1';
const ACTIVE_TOKEN_ID = 'sha256-fictitious-active-token-id-0001';
const REVOKED_TOKEN_ID = 'sha256-fictitious-revoked-token-id-9999';
const DEFAULT_EVENT_ID = 'evt-a1';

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
    eventId: DEFAULT_EVENT_ID,
    status: 'ACTIVE',
    startedAt,
    expiresAt,
    ...overrides,
  };
}

/**
 * Amostra alinhada integralmente a `PhoneLocationSample` (`SosModels.kt` — v1.2).
 */
function makePhoneSample(sequence, overrides = {}) {
  const receivedAt = Date.now();
  return {
    latitude: -23.55052,
    longitude: -46.633308,
    accuracyMeters: 6.5,
    capturedAt: receivedAt - 1_000,
    receivedAt,
    provider: 'fused',
    isMock: false,
    origin: 'PHONE',
    sequence,
    sessionEventId: DEFAULT_EVENT_ID,
    ...overrides,
  };
}

let testEnv;

describe('Realtime Database Security Rules — Pulseira SOS (Etapa 05.1 — PhoneLocationSample v1.2)', () => {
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
      const initialSample = makePhoneSample(1, {
        capturedAt: sampleTimestamp - 500,
        receivedAt: sampleTimestamp,
        sessionEventId: meta.eventId,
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
          phoneLocationState: 'VALID',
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
      await assertFails(set(ref(unauthDb, 'trackingSessions/em-a1/current'), makePhoneSample(2)));
    });
  });

  describe('2. Isolamento entre usuários e acesso externo controlado', () => {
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

      await assertFails(set(ref(dbB, 'trackingSessions/em-a1/current'), makePhoneSample(2)));
      await assertFails(set(ref(dbB, 'trackingSessions/em-a1/samples/2'), makePhoneSample(2)));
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

  describe('3. Publicação de PhoneLocationSample, validação de origem PHONE e fronteira de confiança', () => {
    it('bloqueia publicação sem sessão criada pelo backend, criação de meta e manipulação de tokens/serviceStatus', async () => {
      await seedTrackingSession('em-a1');
      const dbA = testEnv.authenticatedContext(USER_A).database();

      // Cenário 4 e 5: criação direta de meta negada e publicação sem sessão prévia negada
      await assertFails(set(ref(dbA, 'trackingSessions/em-new-client/meta'), makeMeta(USER_A)));
      await assertFails(set(ref(dbA, 'trackingSessions/em-sem-sessao/current'), makePhoneSample(1)));
      await assertFails(set(ref(dbA, 'trackingSessions/em-sem-sessao/samples/1'), makePhoneSample(1)));

      // Proprietário NÃO pode manipular serviceStatus, tokenControl, authorizedContacts nem ownerId
      await assertFails(
        update(ref(dbA, 'trackingSessions/em-a1/serviceStatus'), { alertState: 'ALERT_DELIVERED' }),
      );
      await assertFails(
        set(ref(dbA, 'trackingSessions/em-a1/tokenControl'), { activeTokenId: 'forged-token' }),
      );
      await assertFails(
        set(ref(dbA, 'trackingSessions/em-a1/authorizedContacts/user-x'), true),
      );
      await assertFails(get(ref(dbA, 'trackingSessions/em-a1/tokenControl')));
      await assertFails(get(ref(dbA, 'trackingSessions/em-a1/authorizedContacts')));
      await assertFails(update(ref(dbA, 'trackingSessions/em-a1/meta'), { ownerId: USER_B }));

      // Atualização atômica (multi-path) e sequencial com PhoneLocationSample válido (origin='PHONE', isMock=false)
      const sample2 = makePhoneSample(2, { latitude: -23.551 });
      await assertSucceeds(
        update(ref(dbA, 'trackingSessions/em-a1'), {
          current: sample2,
          'samples/2': sample2,
        }),
      );

      const sample3 = makePhoneSample(3, { latitude: -23.552, accuracyMeters: undefined, provider: 'gps' });
      const sample3Clean = Object.fromEntries(Object.entries(sample3).filter(([, v]) => v !== undefined));
      await assertSucceeds(set(ref(dbA, 'trackingSessions/em-a1/current'), sample3Clean));
      await assertSucceeds(set(ref(dbA, 'trackingSessions/em-a1/samples/3'), sample3Clean));

      // Atualização válida de publicStatus com phoneLocationState
      await assertSucceeds(
        set(ref(dbA, 'trackingSessions/em-a1/publicStatus'), {
          phoneLocationState: 'VALID',
          batteryPercentage: 82,
          lastUpdatedAt: Date.now(),
        }),
      );
      // Rejeita gnssState legado em publicStatus e campo não autorizado
      await assertFails(
        set(ref(dbA, 'trackingSessions/em-a1/publicStatus'), {
          gnssState: 'VALID',
          lastUpdatedAt: Date.now(),
        }),
      );

      // Proprietário NÃO pode excluir coordenadas enquanto sessão está ativa
      await assertFails(remove(ref(dbA, 'trackingSessions/em-a1/current')));
      await assertFails(remove(ref(dbA, 'trackingSessions/em-a1/samples')));
    });

    it('rejeita coordenadas inválidas, isMock=true, DEMO_MOCK, origem diferente de PHONE, sequência regressiva/repetida, campos GNSS legados e timestamps inválidos', async () => {
      await seedTrackingSession('em-a1');
      const dbA = testEnv.authenticatedContext(USER_A).database();

      // Prepara current na sequência 2
      const sample2 = makePhoneSample(2, { latitude: -23.551 });
      await assertSucceeds(
        update(ref(dbA, 'trackingSessions/em-a1'), {
          current: sample2,
          'samples/2': sample2,
        }),
      );

      // Cenário 7: Coordenadas e precisão inválidas
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/current'), makePhoneSample(3, { latitude: 95 })));
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/current'), makePhoneSample(3, { latitude: -91 })));
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/current'), makePhoneSample(3, { longitude: 181 })));
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/current'), makePhoneSample(3, { accuracyMeters: 0 })));
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/current'), makePhoneSample(3, { accuracyMeters: -3 })));

      // Campos GNSS legados rejeitados
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/current'), makePhoneSample(3, { fixType: '3D' })));
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/current'), makePhoneSample(3, { hdop: 1.2 })));
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/current'), makePhoneSample(3, { satellitesUsed: 8 })));
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/current'), makePhoneSample(3, { deviceId: 'WRIST-A1' })));

      // Cenário 8: isMock=true ou provedor DEMO_MOCK rejeitados no Firebase real
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/current'), makePhoneSample(3, { isMock: true })));
      await assertFails(
        set(ref(dbA, 'trackingSessions/em-a1/current'), makePhoneSample(3, { provider: 'DEMO_MOCK_PHONE' })),
      );
      const noMockFlag = makePhoneSample(3);
      delete noMockFlag.isMock;
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/current'), noMockFlag));

      // Cenário 9: origem diferente de PHONE rejeitada
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/current'), makePhoneSample(3, { origin: 'WRISTBAND' })));
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/current'), makePhoneSample(3, { origin: 'ARDUINO' })));
      const noOrigin = makePhoneSample(3);
      delete noOrigin.origin;
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/current'), noOrigin));

      // sessionEventId divergente do meta/eventId rejeitado
      await assertFails(
        set(ref(dbA, 'trackingSessions/em-a1/current'), makePhoneSample(3, { sessionEventId: 'evt-other' })),
      );

      // Cenário 10: sequência repetida, regressiva ou divergência entre current e samples/$sequence rejeitadas
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/current'), makePhoneSample(2)));
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/current'), makePhoneSample(1)));
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/samples/4'), makePhoneSample(4)));
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/samples/1'), makePhoneSample(1)));
      const sample3 = makePhoneSample(3, { latitude: -23.553 });
      await assertSucceeds(set(ref(dbA, 'trackingSessions/em-a1/current'), sample3));
      await assertFails(
        set(
          ref(dbA, 'trackingSessions/em-a1/samples/3'),
          makePhoneSample(3, { latitude: -23.999, receivedAt: sample3.receivedAt, capturedAt: sample3.capturedAt }),
        ),
      );

      // Cenário 11: timestamps inválidos, futuros ou anteriores ao permitido rejeitados
      await assertFails(
        set(ref(dbA, 'trackingSessions/em-a1/current'), makePhoneSample(4, { capturedAt: 0 })),
      );
      await assertFails(
        set(ref(dbA, 'trackingSessions/em-a1/current'), makePhoneSample(4, { capturedAt: Date.now() - 60 * 60_000 })),
      );
      await assertFails(
        set(ref(dbA, 'trackingSessions/em-a1/current'), makePhoneSample(4, { capturedAt: Date.now() + 10 * 60_000 })),
      );
      await assertFails(
        set(ref(dbA, 'trackingSessions/em-a1/current'), makePhoneSample(4, { receivedAt: Date.now() + 10 * 60_000 })),
      );
      await assertFails(
        set(ref(dbA, 'trackingSessions/em-a1/current'), makePhoneSample(4, { receivedAt: Date.now() - 60 * 60_000 })),
      );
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
      await assertFails(set(ref(contactByTokenDb, 'trackingSessions/em-a1/current'), makePhoneSample(2)));
      await assertFails(remove(ref(contactByTokenDb, 'trackingSessions/em-a1/samples/1')));

      const contactByUidDb = testEnv.authenticatedContext(CONTACT_USER).database();
      await assertSucceeds(get(ref(contactByUidDb, 'trackingSessions/em-a1/serviceStatus')));
      await assertSucceeds(get(ref(contactByUidDb, 'trackingSessions/em-a1/current')));
      await assertFails(get(ref(contactByUidDb, 'trackingSessions/em-a1/meta')));
      await assertFails(set(ref(contactByUidDb, 'trackingSessions/em-a1/current'), makePhoneSample(2)));
    });
  });

  describe('4. Encerramento, revogação imediata e retenção fixa de 96 horas (endedAt + 96h)', () => {
    it('revoga imediatamente o contato externo ao entrar em CLOSING, bloqueia escrita, protege endedAt/retenção e rejeita timestamps pós-encerramento', async () => {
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

      // Cenário 15: Proprietário NÃO pode gravar CLOSED, endedAt nem coordinateRetentionUntil diretamente
      await assertFails(
        update(ref(dbA, 'trackingSessions/em-a1/meta'), {
          status: 'CLOSED',
          endedAt: Date.now(),
        }),
      );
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

      // Cenário 12: Contato externo (token e conta Google) perde acesso imediato após CLOSING
      await assertFails(get(ref(contactByTokenDb, 'trackingSessions/em-a1/current')));
      await assertFails(get(ref(contactByTokenDb, 'trackingSessions/em-a1/samples')));
      await assertFails(get(ref(contactByTokenDb, 'trackingSessions/em-a1/publicStatus')));
      await assertFails(get(ref(contactByTokenDb, 'trackingSessions/em-a1/serviceStatus')));
      await assertFails(get(ref(contactByUidDb, 'trackingSessions/em-a1/current')));
      await assertFails(get(ref(contactByUidDb, 'trackingSessions/em-a1/samples')));

      // Cenário 6: Bloqueia novas escritas de localização e publicStatus após CLOSING
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/current'), makePhoneSample(2)));
      await assertFails(set(ref(dbA, 'trackingSessions/em-a1/samples/2'), makePhoneSample(2)));
      await assertFails(
        set(ref(dbA, 'trackingSessions/em-a1/publicStatus'), {
          phoneLocationState: 'STALE',
          lastUpdatedAt: Date.now(),
        }),
      );

      // Proprietário não consegue reabrir para ACTIVE nem avançar para CLOSED
      await assertFails(update(ref(dbA, 'trackingSessions/em-a1/meta'), { status: 'ACTIVE' }));
      await assertFails(
        update(ref(dbA, 'trackingSessions/em-a1/meta'), { status: 'CLOSED', endedAt: Date.now() }),
      );

      // Enquanto CLOSING e expiresAt > now, proprietário ainda consulta, mas não pode excluir prematuramente
      await assertSucceeds(get(ref(dbA, 'trackingSessions/em-a1/meta')));
      await assertSucceeds(get(ref(dbA, 'trackingSessions/em-a1/current')));
      await assertSucceeds(get(ref(dbA, 'trackingSessions/em-a1/samples')));
      await assertFails(remove(ref(dbA, 'trackingSessions/em-a1/samples')));

      // Sessão CLOSED com endedAt presente também rejeita amostras mesmo se timestamp tentar burlar limite
      const endedAt = Date.now() - 30_000;
      await seedTrackingSession('em-closed-now', {
        status: 'CLOSED',
        startedAt: endedAt - 5 * 60_000,
        expiresAt: Date.now() + 50 * 60_000,
        endedAt,
        coordinateRetentionUntil: endedAt + NINETY_SIX_HOURS_MS,
      });
      await assertFails(
        set(ref(dbA, 'trackingSessions/em-closed-now/current'), makePhoneSample(2, { receivedAt: Date.now() })),
      );
      await assertFails(
        set(
          ref(dbA, 'trackingSessions/em-closed-now/current'),
          makePhoneSample(2, { capturedAt: endedAt + 5_000, receivedAt: endedAt + 5_000 }),
        ),
      );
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

      // Cenário 13: Proprietário ainda lê em 95h59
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

      // Cenário 14: Leitura bloqueada inclusive para o proprietário após 96h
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

      await seedTrackingSession('em-closed-no-retention', {
        status: 'CLOSED',
        startedAt: recentEndedAt - 30 * 60_000,
        expiresAt: recentEndedAt + 30 * 60_000,
        endedAt: recentEndedAt,
      });
      await assertFails(get(ref(dbA, 'trackingSessions/em-closed-no-retention/current')));
      await assertFails(get(ref(dbA, 'trackingSessions/em-closed-no-retention/samples')));
      await assertFails(remove(ref(dbA, 'trackingSessions/em-closed-no-retention/samples')));

      await seedTrackingSession('em-expired-no-retention', {
        status: 'EXPIRED',
        startedAt: recentEndedAt - ONE_HOUR_MS,
        expiresAt: recentEndedAt,
        endedAt: recentEndedAt,
      });
      await assertFails(get(ref(dbA, 'trackingSessions/em-expired-no-retention/current')));
      await assertFails(get(ref(dbA, 'trackingSessions/em-expired-no-retention/samples')));
      await assertFails(remove(ref(dbA, 'trackingSessions/em-expired-no-retention/samples')));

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

      await assertFails(set(ref(dbA, 'trackingSessions/em-active-stale/current'), makePhoneSample(2)));
      await assertFails(get(ref(dbA, 'trackingSessions/em-active-stale/current')));
      await assertFails(get(ref(dbA, 'trackingSessions/em-active-stale/samples')));
      await assertFails(get(ref(contactByTokenStale, 'trackingSessions/em-active-stale/current')));
    });

    it('rejeita tentativa de reduzir a retenção (fórmula divergente de endedAt + 96h)', async () => {
      const endedAt = Date.now() - 5 * 60_000;
      const dbA = testEnv.authenticatedContext(USER_A).database();

      await seedTrackingSession('em-reduced-retention', {
        status: 'CLOSED',
        startedAt: endedAt - 30 * 60_000,
        expiresAt: endedAt + 30 * 60_000,
        endedAt,
        coordinateRetentionUntil: endedAt + TWENTY_FOUR_HOURS_MS,
      });
      await assertFails(get(ref(dbA, 'trackingSessions/em-reduced-retention/current')));
      await assertFails(get(ref(dbA, 'trackingSessions/em-reduced-retention/samples')));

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

  describe('5. Acesso estrito por link privado vinculado à pulseira (/privateSessions/$accessToken)', () => {
    const VALID_TOKEN_A = 'pSos_9fK3vR8xL2mN7qW4zT6yB1cD5gH0jP8sU3vX6a';
    const VALID_TOKEN_B = 'pSos_2bM9nQ4wE7rT1yU6iO0pA5sD8fG3hJ7kL4zX9c';
    const NON_EXISTENT_TOKEN = 'pSos_00000000000000000000000000000000000000';

    function makePrivateSample(sequence, deviceId = 'WRIST-A1', eventId = DEFAULT_EVENT_ID, overrides = {}) {
      return {
        ...makePhoneSample(sequence, { sessionEventId: eventId }),
        deviceId,
        ...overrides,
      };
    }

    async function createPrivateSessionAsOwner({
      ownerUid = USER_A,
      token = VALID_TOKEN_A,
      emergencyId = 'sos-evt-a1',
      deviceId = 'WRIST-A1',
      eventId = DEFAULT_EVENT_ID,
      startedAt = Date.now() - 5_000,
      expiresAt = startedAt + ONE_HOUR_MS,
    } = {}) {
      const ownerDb = testEnv.authenticatedContext(ownerUid).database();
      await assertSucceeds(
        set(ref(ownerDb, `privateSessions/${token}/authMeta`), {
          ownerId: ownerUid,
          emergencyId,
          deviceId,
          eventId,
          createdAt: Date.now(),
        }),
      );
      await assertSucceeds(
        set(ref(ownerDb, `privateSessions/${token}/session`), {
          emergencyId,
          deviceId,
          deviceName: `Pulseira ${deviceId}`,
          eventId,
          status: 'ACTIVE',
          phoneLocationState: 'WAITING_PROVIDER',
          batteryPercentage: 88,
          startedAt,
          expiresAt,
          updatedAt: startedAt,
          revoked: false,
        }),
      );
      const sample1 = makePrivateSample(1, deviceId, eventId, {
        capturedAt: startedAt + 1_000,
        receivedAt: startedAt + 1_500,
      });
      await assertSucceeds(
        update(ref(ownerDb, `privateSessions/${token}`), {
          current: sample1,
          'samples/1': sample1,
          'session/phoneLocationState': 'VALID',
          'session/updatedAt': sample1.receivedAt,
        }),
      );
    }

    it('impede terceiro sem o token (autenticado ou anônimo) de ler raiz, listar sessões ou sondar tokens inexistentes', async () => {
      await createPrivateSessionAsOwner();

      const unauthDb = testEnv.unauthenticatedContext().database();
      const thirdPartyDb = testEnv.authenticatedContext(USER_B).database();

      // Bloqueia leitura na raiz e listagem/queries na coleção pai privateSessions
      await assertFails(get(ref(unauthDb, '/')));
      await assertFails(get(ref(unauthDb, 'privateSessions')));
      await assertFails(get(query(ref(unauthDb, 'privateSessions'), orderByKey(), limitToFirst(1))));

      await assertFails(get(ref(thirdPartyDb, '/')));
      await assertFails(get(ref(thirdPartyDb, 'privateSessions')));
      await assertFails(get(query(ref(thirdPartyDb, 'privateSessions'), orderByKey(), limitToFirst(1))));

      // Bloqueia leitura do nó pai $accessToken (protege authMeta/ownerId) e de tokens inexistentes/curtos
      await assertFails(get(ref(unauthDb, `privateSessions/${VALID_TOKEN_A}`)));
      await assertFails(get(ref(unauthDb, `privateSessions/${VALID_TOKEN_A}/authMeta`)));
      await assertFails(get(ref(thirdPartyDb, `privateSessions/${VALID_TOKEN_A}/authMeta`)));

      await assertFails(get(ref(unauthDb, `privateSessions/${NON_EXISTENT_TOKEN}/session`)));
      await assertFails(get(ref(unauthDb, `privateSessions/${NON_EXISTENT_TOKEN}/current`)));
      await assertFails(get(ref(unauthDb, `privateSessions/${NON_EXISTENT_TOKEN}/samples`)));
      await assertFails(get(ref(unauthDb, 'privateSessions/curto/session')));
    });

    it('permite a quem possui o token válido ler exclusivamente os dados daquela sessão vinculada à pulseira (sem escrita e sem ler outras pulseiras)', async () => {
      await createPrivateSessionAsOwner({
        ownerUid: USER_A,
        token: VALID_TOKEN_A,
        emergencyId: 'sos-evt-a1',
        deviceId: 'WRIST-A1',
        eventId: 'evt-a1',
      });
      await createPrivateSessionAsOwner({
        ownerUid: USER_B,
        token: VALID_TOKEN_B,
        emergencyId: 'sos-evt-b2',
        deviceId: 'WRIST-B2',
        eventId: 'evt-b2',
      });

      const visitorWithTokenADb = testEnv.unauthenticatedContext().database();

      // Leitura permitida apenas para os subnós públicos autorizados pelo VALID_TOKEN_A
      const sessionSnap = await assertSucceeds(
        get(ref(visitorWithTokenADb, `privateSessions/${VALID_TOKEN_A}/session`)),
      );
      const currentSnap = await assertSucceeds(
        get(ref(visitorWithTokenADb, `privateSessions/${VALID_TOKEN_A}/current`)),
      );
      const samplesSnap = await assertSucceeds(
        get(ref(visitorWithTokenADb, `privateSessions/${VALID_TOKEN_A}/samples`)),
      );

      assert.equal(sessionSnap.val().deviceId, 'WRIST-A1');
      assert.equal(sessionSnap.val().status, 'ACTIVE');
      assert.equal(currentSnap.val().deviceId, 'WRIST-A1');
      assert.equal(currentSnap.val().latitude, -23.55052);
      assert.ok(samplesSnap.val()['1']);

      // Mesmo com VALID_TOKEN_A em mãos, NÃO pode ler authMeta (ownerId), NÃO pode listar privateSessions e NÃO pode escrever/excluir
      await assertFails(get(ref(visitorWithTokenADb, `privateSessions/${VALID_TOKEN_A}/authMeta`)));
      await assertFails(get(ref(visitorWithTokenADb, 'privateSessions')));
      await assertFails(
        set(
          ref(visitorWithTokenADb, `privateSessions/${VALID_TOKEN_A}/current`),
          makePrivateSample(2, 'WRIST-A1', 'evt-a1'),
        ),
      );
      await assertFails(
        update(ref(visitorWithTokenADb, `privateSessions/${VALID_TOKEN_A}/session`), {
          status: 'CLOSED',
        }),
      );
      await assertFails(remove(ref(visitorWithTokenADb, `privateSessions/${VALID_TOKEN_A}/current`)));
    });

    it('rejeita tokens fracos, escritas por terceiros, coordenadas fora de faixa, isMock=true, origem inválida e sequência regressiva', async () => {
      await createPrivateSessionAsOwner();
      const dbA = testEnv.authenticatedContext(USER_A).database();
      const dbB = testEnv.authenticatedContext(USER_B).database();

      // Rejeita token curto (< 22 chars / baixa entropia)
      await assertFails(
        set(ref(dbA, 'privateSessions/token-curto-123/authMeta'), {
          ownerId: USER_A,
          emergencyId: 'sos-weak',
          deviceId: 'WRIST-A1',
          eventId: 'evt-weak',
          createdAt: Date.now(),
        }),
      );

      // Impede Usuário B de sobrescrever authMeta, encerrar sessão ou injetar coordenadas no token do Usuário A
      await assertFails(
        set(ref(dbB, `privateSessions/${VALID_TOKEN_A}/authMeta`), {
          ownerId: USER_B,
          emergencyId: 'sos-evt-a1',
          deviceId: 'WRIST-A1',
          eventId: DEFAULT_EVENT_ID,
          createdAt: Date.now(),
        }),
      );
      await assertFails(
        set(
          ref(dbB, `privateSessions/${VALID_TOKEN_A}/current`),
          makePrivateSample(2, 'WRIST-A1', DEFAULT_EVENT_ID),
        ),
      );

      // Rejeita coordenadas fora dos limites [-90..90] e [-180..180] e precisão inválida
      await assertFails(
        set(
          ref(dbA, `privateSessions/${VALID_TOKEN_A}/current`),
          makePrivateSample(2, 'WRIST-A1', DEFAULT_EVENT_ID, { latitude: 91.5 }),
        ),
      );
      await assertFails(
        set(
          ref(dbA, `privateSessions/${VALID_TOKEN_A}/current`),
          makePrivateSample(2, 'WRIST-A1', DEFAULT_EVENT_ID, { latitude: -90.1 }),
        ),
      );
      await assertFails(
        set(
          ref(dbA, `privateSessions/${VALID_TOKEN_A}/current`),
          makePrivateSample(2, 'WRIST-A1', DEFAULT_EVENT_ID, { longitude: 180.5 }),
        ),
      );
      await assertFails(
        set(
          ref(dbA, `privateSessions/${VALID_TOKEN_A}/current`),
          makePrivateSample(2, 'WRIST-A1', DEFAULT_EVENT_ID, { longitude: -181 }),
        ),
      );
      await assertFails(
        set(
          ref(dbA, `privateSessions/${VALID_TOKEN_A}/current`),
          makePrivateSample(2, 'WRIST-A1', DEFAULT_EVENT_ID, { accuracyMeters: -5 }),
        ),
      );

      // Rejeita isMock=true, DEMO_MOCK_PHONE, origem diferente de PHONE, deviceId divergente e sequência repetida
      await assertFails(
        set(
          ref(dbA, `privateSessions/${VALID_TOKEN_A}/current`),
          makePrivateSample(2, 'WRIST-A1', DEFAULT_EVENT_ID, { isMock: true }),
        ),
      );
      await assertFails(
        set(
          ref(dbA, `privateSessions/${VALID_TOKEN_A}/current`),
          makePrivateSample(2, 'WRIST-A1', DEFAULT_EVENT_ID, { provider: 'DEMO_MOCK_PHONE' }),
        ),
      );
      await assertFails(
        set(
          ref(dbA, `privateSessions/${VALID_TOKEN_A}/current`),
          makePrivateSample(2, 'WRIST-A1', DEFAULT_EVENT_ID, { origin: 'ARDUINO' }),
        ),
      );
      await assertFails(
        set(
          ref(dbA, `privateSessions/${VALID_TOKEN_A}/current`),
          makePrivateSample(2, 'WRIST-OUTRA', DEFAULT_EVENT_ID),
        ),
      );
      await assertFails(
        set(
          ref(dbA, `privateSessions/${VALID_TOKEN_A}/current`),
          makePrivateSample(1, 'WRIST-A1', DEFAULT_EVENT_ID),
        ),
      );

      // Aceita nova amostra real válida com atualização atômica multi-path
      const validSample2 = makePrivateSample(2, 'WRIST-A1', DEFAULT_EVENT_ID, {
        latitude: -23.5512,
        longitude: -46.6341,
        accuracyMeters: 4.8,
      });
      await assertSucceeds(
        update(ref(dbA, `privateSessions/${VALID_TOKEN_A}`), {
          current: validSample2,
          'samples/2': validSample2,
          'session/phoneLocationState': 'VALID',
          'session/updatedAt': validSample2.receivedAt,
        }),
      );
    });

    it('revoga imediatamente a leitura pelo link privado ao encerrar o SOS e bloqueia novas escritas', async () => {
      await createPrivateSessionAsOwner();
      const dbA = testEnv.authenticatedContext(USER_A).database();
      const visitorDb = testEnv.unauthenticatedContext().database();

      // Antes de encerrar: leitura permitida pelo token válido
      await assertSucceeds(get(ref(visitorDb, `privateSessions/${VALID_TOKEN_A}/current`)));

      // Proprietário encerra a sessão SOS
      const endedAt = Date.now();
      await assertSucceeds(
        update(ref(dbA, `privateSessions/${VALID_TOKEN_A}/session`), {
          status: 'CLOSED',
          phoneLocationState: 'INACTIVE_OUTSIDE_SOS',
          revoked: true,
          endedAt,
          coordinateRetentionUntil: endedAt + NINETY_SIX_HOURS_MS,
          updatedAt: endedAt,
        }),
      );

      // Leitura externa revogada no mesmo instante (inclusive para quem tinha o link)
      await assertFails(get(ref(visitorDb, `privateSessions/${VALID_TOKEN_A}/session`)));
      await assertFails(get(ref(visitorDb, `privateSessions/${VALID_TOKEN_A}/current`)));
      await assertFails(get(ref(visitorDb, `privateSessions/${VALID_TOKEN_A}/samples`)));

      // Novas coordenadas e reabertura da sessão bloqueadas
      await assertFails(
        set(
          ref(dbA, `privateSessions/${VALID_TOKEN_A}/current`),
          makePrivateSample(3, 'WRIST-A1', DEFAULT_EVENT_ID),
        ),
      );
      await assertFails(
        update(ref(dbA, `privateSessions/${VALID_TOKEN_A}/session`), {
          status: 'ACTIVE',
          revoked: false,
          updatedAt: Date.now(),
        }),
      );
    });
  });
});
