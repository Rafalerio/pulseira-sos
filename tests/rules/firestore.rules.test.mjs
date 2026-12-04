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
  Timestamp,
  collection,
  deleteDoc,
  doc,
  getDoc,
  getDocs,
  query,
  serverTimestamp,
  setDoc,
  updateDoc,
  where,
} from 'firebase/firestore';

const PROJECT_ID = 'demo-pulseira-sos';
const RULES_PATH = path.resolve(process.cwd(), 'firestore.rules');

const USER_A = 'user-a-test';
const USER_B = 'user-b-test';
const EMAIL_A = 'user-a@example.test';
const EMAIL_B = 'user-b@example.test';

const TWENTY_FOUR_HOURS_MS = 24 * 60 * 60_000;
const TWELVE_HOURS_MS = 12 * 60 * 60_000;
const ts = (offsetMs = 0) => Timestamp.fromMillis(Date.now() + offsetMs);

function makeUserDoc(uid, email, overrides = {}) {
  return {
    uid,
    displayName: `Usuário ${uid}`,
    email,
    consentAcceptedAt: ts(-60_000),
    consentVersion: 'v1.2',
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
    ...overrides,
  };
}

function makeSeededUserDoc(uid, email, overrides = {}) {
  return {
    uid,
    displayName: `Usuário ${uid}`,
    email,
    consentAcceptedAt: ts(-60_000),
    consentVersion: 'v1.2',
    createdAt: ts(-60_000),
    updatedAt: ts(-10_000),
    ...overrides,
  };
}

function makeContactDoc(ownerId, contactId, overrides = {}) {
  return {
    contactId,
    ownerId,
    name: 'Contato de Segurança Fictício',
    email: 'contato-a1@example.test',
    phoneE164: '+5511999990001',
    isVerified: false,
    notificationOptIn: true,
    isPrimary: true,
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
    ...overrides,
  };
}

function makeSeededContactDoc(ownerId, contactId, overrides = {}) {
  return {
    contactId,
    ownerId,
    name: 'Contato de Segurança Fictício',
    email: 'contato-a1@example.test',
    phoneE164: '+5511999990001',
    isVerified: false,
    notificationOptIn: true,
    isPrimary: true,
    createdAt: ts(-30_000),
    updatedAt: ts(-10_000),
    ...overrides,
  };
}

function makeDeviceDoc(ownerId, deviceId, overrides = {}) {
  return {
    deviceId,
    ownerId,
    displayName: 'Pulseira SOS Arduino Uno R3',
    firmwareVersion: '0.4.0-ext-ble',
    lastKnownBattery: 85,
    connectionState: 'CONNECTED',
    isPrimary: true,
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
    ...overrides,
  };
}

function makeSeededDeviceDoc(ownerId, deviceId, overrides = {}) {
  return {
    deviceId,
    ownerId,
    displayName: 'Pulseira SOS Arduino Uno R3',
    firmwareVersion: '0.4.0-ext-ble',
    lastKnownBattery: 85,
    connectionState: 'CONNECTED',
    isPrimary: true,
    createdAt: ts(-30_000),
    updatedAt: ts(-10_000),
    ...overrides,
  };
}

function makeSosEventDoc(ownerId, deviceId, eventId, overrides = {}) {
  return {
    eventId,
    ownerId,
    deviceId,
    deviceSequence: 1,
    protocolVersion: 1,
    locationAvailable: true,
    receivedAt: ts(-10_000),
    processingState: 'TRIGGER_RECEIVED',
    createdAt: serverTimestamp(),
    ...overrides,
  };
}

function makeSeededSosEventDoc(ownerId, deviceId, eventId, overrides = {}) {
  return {
    eventId,
    ownerId,
    deviceId,
    deviceSequence: 1,
    protocolVersion: 1,
    locationAvailable: true,
    receivedAt: ts(-10_000),
    processingState: 'TRIGGER_RECEIVED',
    createdAt: ts(-10_000),
    ...overrides,
  };
}

function makeSeededSessionDoc(ownerId, emergencyId, eventId, deviceId, contactId, overrides = {}) {
  return {
    emergencyId,
    ownerId,
    eventId,
    deviceId,
    contactId,
    sessionState: 'WAITING_LOCATION',
    phoneLocationState: 'WAITING_PROVIDER',
    alertState: 'ALERT_PENDING',
    startedAt: ts(-5_000),
    expiresAt: ts(55 * 60_000),
    updatedAt: ts(-5_000),
    ...overrides,
  };
}

let testEnv;

describe('Cloud Firestore Security Rules — Pulseira SOS (Etapa 05.1 — Contrato v1.2 PHONE)', () => {
  before(async () => {
    const [host, portStr] = (process.env.FIRESTORE_EMULATOR_HOST || '127.0.0.1:8088').split(':');
    testEnv = await initializeTestEnvironment({
      projectId: PROJECT_ID,
      firestore: {
        host,
        port: Number(portStr),
        rules: fs.readFileSync(RULES_PATH, 'utf8'),
      },
    });
  });

  beforeEach(async () => {
    await testEnv.clearFirestore();
  });

  after(async () => {
    await testEnv.cleanup();
  });

  async function seedUserAEntities(sessionOverrides = {}) {
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      const db = ctx.firestore();
      await setDoc(doc(db, 'users', USER_A), makeSeededUserDoc(USER_A, EMAIL_A));
      await setDoc(
        doc(db, 'users', USER_A, 'contacts', 'contact-a1'),
        makeSeededContactDoc(USER_A, 'contact-a1'),
      );
      await setDoc(doc(db, 'devices', 'WRIST-A1'), makeSeededDeviceDoc(USER_A, 'WRIST-A1'));
      await setDoc(
        doc(db, 'sosEvents', 'evt-a1'),
        makeSeededSosEventDoc(USER_A, 'WRIST-A1', 'evt-a1'),
      );
      await setDoc(
        doc(db, 'emergencySessions', 'em-a1'),
        makeSeededSessionDoc(USER_A, 'em-a1', 'evt-a1', 'WRIST-A1', 'contact-a1', sessionOverrides),
      );
      await setDoc(doc(db, 'trackingTokens', 'a'.repeat(64)), {
        tokenHash: 'a'.repeat(64),
        emergencyId: 'em-a1',
        ownerId: USER_A,
        contactId: 'contact-a1',
        status: 'ACTIVE',
        createdAt: ts(-5_000),
        expiresAt: ts(55 * 60_000),
      });
    });
  }

  describe('1. Acesso negado a usuários não autenticados', () => {
    it('nega leitura e escrita em todas as coleções para usuário não autenticado', async () => {
      await seedUserAEntities();
      const unauthDb = testEnv.unauthenticatedContext().firestore();

      await assertFails(getDoc(doc(unauthDb, 'users', USER_A)));
      await assertFails(getDoc(doc(unauthDb, 'users', USER_A, 'contacts', 'contact-a1')));
      await assertFails(getDoc(doc(unauthDb, 'devices', 'WRIST-A1')));
      await assertFails(getDoc(doc(unauthDb, 'sosEvents', 'evt-a1')));
      await assertFails(getDoc(doc(unauthDb, 'emergencySessions', 'em-a1')));
      await assertFails(getDoc(doc(unauthDb, 'trackingTokens', 'a'.repeat(64))));

      // Bloqueia listagem pública de qualquer coleção raiz
      await assertFails(getDocs(collection(unauthDb, 'users')));
      await assertFails(getDocs(collection(unauthDb, 'devices')));
      await assertFails(getDocs(collection(unauthDb, 'sosEvents')));
      await assertFails(getDocs(collection(unauthDb, 'emergencySessions')));
      await assertFails(getDocs(collection(unauthDb, 'trackingTokens')));

      await assertFails(setDoc(doc(unauthDb, 'users', 'anon-1'), makeUserDoc('anon-1', 'anon@example.test')));
      await assertFails(setDoc(doc(unauthDb, 'devices', 'WRIST-ANON'), makeDeviceDoc('anon-1', 'WRIST-ANON')));
      await assertFails(getDoc(doc(unauthDb, 'unknownCollection', 'doc1')));
    });
  });

  describe('2. Isolamento entre usuários (Usuário A vs. Usuário B)', () => {
    it('impede que Usuário B leia, liste, altere ou exclua dados privados do Usuário A', async () => {
      await seedUserAEntities();
      const dbB = testEnv
        .authenticatedContext(USER_B, { email: EMAIL_B, email_verified: true, firebase: { sign_in_provider: 'password' } })
        .firestore();

      await assertFails(getDoc(doc(dbB, 'users', USER_A)));
      await assertFails(getDoc(doc(dbB, 'users', USER_A, 'contacts', 'contact-a1')));
      await assertFails(getDoc(doc(dbB, 'devices', 'WRIST-A1')));
      await assertFails(getDoc(doc(dbB, 'sosEvents', 'evt-a1')));
      await assertFails(getDoc(doc(dbB, 'emergencySessions', 'em-a1')));

      await assertFails(
        getDocs(query(collection(dbB, 'devices'), where('ownerId', '==', USER_A))),
      );
      await assertFails(
        getDocs(query(collection(dbB, 'emergencySessions'), where('ownerId', '==', USER_A))),
      );

      await assertFails(
        updateDoc(doc(dbB, 'users', USER_A), { displayName: 'Invadido', updatedAt: serverTimestamp() }),
      );
      await assertFails(deleteDoc(doc(dbB, 'users', USER_A, 'contacts', 'contact-a1')));
      await assertFails(
        updateDoc(doc(dbB, 'devices', 'WRIST-A1'), { displayName: 'Invadida', updatedAt: serverTimestamp() }),
      );
      await assertFails(deleteDoc(doc(dbB, 'devices', 'WRIST-A1')));
      await assertFails(
        updateDoc(doc(dbB, 'emergencySessions', 'em-a1'), {
          sessionState: 'CLOSING',
          closeRequestedAt: serverTimestamp(),
          updatedAt: serverTimestamp(),
        }),
      );
    });
  });

  describe('3. Contrato v1.2 PHONE, fluxo autorizado e bloqueio da fronteira de confiança', () => {
    it('permite ao Usuário A gerenciar cadastro, pulseira sem GNSS, evento SOS e atualizar estado resumido de localização do smartphone', async () => {
      const dbA = testEnv
        .authenticatedContext(USER_A, { email: EMAIL_A, email_verified: true, firebase: { sign_in_provider: 'password' } })
        .firestore();

      await assertSucceeds(setDoc(doc(dbA, 'users', USER_A), makeUserDoc(USER_A, EMAIL_A)));
      await assertSucceeds(
        setDoc(doc(dbA, 'users', USER_A, 'contacts', 'contact-a1'), makeContactDoc(USER_A, 'contact-a1')),
      );
      await assertSucceeds(setDoc(doc(dbA, 'devices', 'WRIST-A1'), makeDeviceDoc(USER_A, 'WRIST-A1')));
      await assertSucceeds(
        setDoc(doc(dbA, 'sosEvents', 'evt-a1'), makeSosEventDoc(USER_A, 'WRIST-A1', 'evt-a1')),
      );

      // Transição local permitida em sosEvents (TRIGGER_RECEIVED -> LOCAL_EVENT_SAVED)
      await assertSucceeds(
        updateDoc(doc(dbA, 'sosEvents', 'evt-a1'), { processingState: 'LOCAL_EVENT_SAVED' }),
      );

      // Backend confiável (simulado no emulador) cria a sessão SOS
      await testEnv.withSecurityRulesDisabled(async (ctx) => {
        await setDoc(
          doc(ctx.firestore(), 'emergencySessions', 'em-a1'),
          makeSeededSessionDoc(USER_A, 'em-a1', 'evt-a1', 'WRIST-A1', 'contact-a1'),
        );
      });

      const ownDevices = await assertSucceeds(
        getDocs(query(collection(dbA, 'devices'), where('ownerId', '==', USER_A))),
      );
      assert.equal(ownDevices.size, 1);

      const ownSessions = await assertSucceeds(
        getDocs(query(collection(dbA, 'emergencySessions'), where('ownerId', '==', USER_A))),
      );
      assert.equal(ownSessions.size, 1);

      // Atualização legítima de telemetria resumida da localização do smartphone (v1.2)
      await assertSucceeds(
        updateDoc(doc(dbA, 'emergencySessions', 'em-a1'), {
          phoneLocationState: 'VALID',
          lastLocationSequence: 11,
          lastPhoneLocationState: 'VALID',
          updatedAt: serverTimestamp(),
        }),
      );

      // Atualização de estado sem alterar sequência deve continuar permitida, mas sequência repetida/regressiva deve falhar
      await assertSucceeds(
        updateDoc(doc(dbA, 'emergencySessions', 'em-a1'), {
          phoneLocationState: 'STALE',
          lastPhoneLocationState: 'STALE',
          updatedAt: serverTimestamp(),
        }),
      );
      await assertFails(
        updateDoc(doc(dbA, 'emergencySessions', 'em-a1'), {
          phoneLocationState: 'VALID',
          lastLocationSequence: 11,
          updatedAt: serverTimestamp(),
        }),
      );
      await assertFails(
        updateDoc(doc(dbA, 'emergencySessions', 'em-a1'), {
          phoneLocationState: 'VALID',
          lastLocationSequence: 10,
          updatedAt: serverTimestamp(),
        }),
      );

      // Atualização legítima do dispositivo e contato
      await assertSucceeds(
        updateDoc(doc(dbA, 'devices', 'WRIST-A1'), {
          lastKnownBattery: 79,
          updatedAt: serverTimestamp(),
        }),
      );
      await assertSucceeds(
        updateDoc(doc(dbA, 'users', USER_A, 'contacts', 'contact-a1'), {
          notificationOptIn: false,
          updatedAt: serverTimestamp(),
        }),
      );
    });

    it('rejeita campos GNSS obsoletos, coordenadas na pulseira/Firestore e simulação DEMO no Firebase real', async () => {
      await seedUserAEntities();
      const dbA = testEnv
        .authenticatedContext(USER_A, { email: EMAIL_A, email_verified: true, firebase: { sign_in_provider: 'password' } })
        .firestore();

      // Rejeita campos GNSS obsoletos ou coordenadas em devices
      await assertFails(
        setDoc(
          doc(dbA, 'devices', 'WRIST-GNSS-OLD'),
          makeDeviceDoc(USER_A, 'WRIST-GNSS-OLD', { lastGnssFixState: 'FIX_3D' }),
        ),
      );
      await assertFails(
        updateDoc(doc(dbA, 'devices', 'WRIST-A1'), {
          lastGnssSampleReceivedAt: serverTimestamp(),
          updatedAt: serverTimestamp(),
        }),
      );
      await assertFails(
        updateDoc(doc(dbA, 'devices', 'WRIST-A1'), {
          latitude: -23.55052,
          longitude: -46.633308,
          updatedAt: serverTimestamp(),
        }),
      );
      await assertFails(
        setDoc(
          doc(dbA, 'devices', 'WRIST-DEMO-LEAK'),
          makeDeviceDoc(USER_A, 'WRIST-DEMO-LEAK', { isSimulatedDemo: true }),
        ),
      );

      // Rejeita campos obsoletos em sosEvents (gnssFixValid, lastLocationSequence, batteryPercentage)
      await assertFails(
        setDoc(
          doc(dbA, 'sosEvents', 'evt-gnss-old'),
          makeSosEventDoc(USER_A, 'WRIST-A1', 'evt-gnss-old', { gnssFixValid: true }),
        ),
      );
      await assertFails(
        setDoc(
          doc(dbA, 'sosEvents', 'evt-seq-old'),
          makeSosEventDoc(USER_A, 'WRIST-A1', 'evt-seq-old', { lastLocationSequence: 4 }),
        ),
      );

      // Rejeita campos GNSS obsoletos ou coordenadas em emergencySessions
      await assertFails(
        updateDoc(doc(dbA, 'emergencySessions', 'em-a1'), {
          gnssState: 'VALID',
          updatedAt: serverTimestamp(),
        }),
      );
      await assertFails(
        updateDoc(doc(dbA, 'emergencySessions', 'em-a1'), {
          lastGnssSequence: 2,
          updatedAt: serverTimestamp(),
        }),
      );
      await assertFails(
        updateDoc(doc(dbA, 'emergencySessions', 'em-a1'), {
          latitude: -23.55052,
          updatedAt: serverTimestamp(),
        }),
      );
    });

    it('bloqueia criação fraudulenta de sessões, forjamento de SESSION_CREATED/emergencyId, tokens, isVerified e alertState', async () => {
      await seedUserAEntities();
      const dbA = testEnv
        .authenticatedContext(USER_A, { email: EMAIL_A, email_verified: true, firebase: { sign_in_provider: 'password' } })
        .firestore();

      // Cliente NÃO pode criar emergencySessions diretamente
      await assertFails(
        setDoc(
          doc(dbA, 'emergencySessions', 'em-fraudulent'),
          makeSeededSessionDoc(USER_A, 'em-fraudulent', 'evt-a1', 'WRIST-A1', 'contact-a1', {
            updatedAt: serverTimestamp(),
          }),
        ),
      );

      // Cliente NÃO pode criar sosEvent já em SESSION_CREATED ou com emergencyId
      await assertFails(
        setDoc(
          doc(dbA, 'sosEvents', 'evt-forged-1'),
          makeSosEventDoc(USER_A, 'WRIST-A1', 'evt-forged-1', {
            processingState: 'SESSION_CREATED',
          }),
        ),
      );
      await assertFails(
        setDoc(
          doc(dbA, 'sosEvents', 'evt-forged-2'),
          makeSosEventDoc(USER_A, 'WRIST-A1', 'evt-forged-2', {
            emergencyId: 'em-fake',
          }),
        ),
      );

      // Cliente NÃO pode transitar sosEvent existente para SESSION_CREATED nem adulterar campos imutáveis
      await assertFails(
        updateDoc(doc(dbA, 'sosEvents', 'evt-a1'), {
          processingState: 'SESSION_CREATED',
          emergencyId: 'em-a1',
        }),
      );
      await assertFails(
        updateDoc(doc(dbA, 'sosEvents', 'evt-a1'), {
          processingState: 'LOCAL_EVENT_SAVED',
          locationAvailable: false,
        }),
      );

      // trackingTokens completamente inacessível a clientes
      await assertFails(getDoc(doc(dbA, 'trackingTokens', 'a'.repeat(64))));
      await assertFails(
        setDoc(doc(dbA, 'trackingTokens', 'b'.repeat(64)), {
          tokenHash: 'b'.repeat(64),
          emergencyId: 'em-a1',
          ownerId: USER_A,
          contactId: 'contact-a1',
          status: 'ACTIVE',
          createdAt: ts(0),
          expiresAt: ts(30 * 60_000),
        }),
      );
      await assertFails(
        updateDoc(doc(dbA, 'trackingTokens', 'a'.repeat(64)), { status: 'REVOKED' }),
      );
      await assertFails(deleteDoc(doc(dbA, 'trackingTokens', 'a'.repeat(64))));

      // Não pode criar contato já verificado nem alterar isVerified
      await assertFails(
        setDoc(
          doc(dbA, 'users', USER_A, 'contacts', 'contact-a2'),
          makeContactDoc(USER_A, 'contact-a2', { isVerified: true }),
        ),
      );
      await assertFails(
        updateDoc(doc(dbA, 'users', USER_A, 'contacts', 'contact-a1'), {
          isVerified: true,
          updatedAt: serverTimestamp(),
        }),
      );

      // Não pode forjar entrega de alerta (alertState) ou deliverySummary
      await assertFails(
        updateDoc(doc(dbA, 'emergencySessions', 'em-a1'), {
          alertState: 'ALERT_DELIVERED',
          updatedAt: serverTimestamp(),
        }),
      );
      await assertFails(
        updateDoc(doc(dbA, 'emergencySessions', 'em-a1'), {
          deliverySummary: { totalEligible: 1, delivered: 1 },
          updatedAt: serverTimestamp(),
        }),
      );

      // Coleções exclusivas do backend (verificação OTP, fila e webhooks) permanecem bloqueadas para clientes
      await assertFails(getDoc(doc(dbA, 'contactVerifications', 'ver-1')));
      await assertFails(setDoc(doc(dbA, 'contactVerifications', 'ver-1'), { status: 'VERIFIED' }));
      await assertFails(getDoc(doc(dbA, 'notificationTasks', 'task-1')));
      await assertFails(setDoc(doc(dbA, 'notificationTasks', 'task-1'), { alertState: 'ALERT_DELIVERED' }));
      await assertFails(getDoc(doc(dbA, 'webhookEvents', 'evt-1')));
      await assertFails(setDoc(doc(dbA, 'webhookEvents', 'evt-1'), { applied: true }));
      await assertFails(getDoc(doc(dbA, 'auditEvents', 'aud-1')));
      await assertFails(setDoc(doc(dbA, 'auditEvents', 'aud-1'), { eventType: 'FORGED' }));

      // Se contato verificado tentar alterar e-mail ou telefone mantendo isVerified=true, regra rejeita
      await testEnv.withSecurityRulesDisabled(async (ctx) => {
        await updateDoc(doc(ctx.firestore(), 'users', USER_A, 'contacts', 'contact-a1'), {
          isVerified: true,
        });
      });
      await assertFails(
        updateDoc(doc(dbA, 'users', USER_A, 'contacts', 'contact-a1'), {
          email: 'novo-email@example.test',
          isVerified: true,
          updatedAt: serverTimestamp(),
        }),
      );
      await assertSucceeds(
        updateDoc(doc(dbA, 'users', USER_A, 'contacts', 'contact-a1'), {
          email: 'novo-email@example.test',
          isVerified: false,
          updatedAt: serverTimestamp(),
        }),
      );
    });
  });

  describe('4. Proteção de propriedade, timestamps e integridade de esquema', () => {
    it('impede alteração de ownerId, dispositivo com dono incorreto, timestamps forjados e tentativa de configurar retenção', async () => {
      await seedUserAEntities();
      await testEnv.withSecurityRulesDisabled(async (ctx) => {
        const db = ctx.firestore();
        await setDoc(doc(db, 'users', USER_B), makeSeededUserDoc(USER_B, EMAIL_B));
      });

      const dbA = testEnv
        .authenticatedContext(USER_A, { email: EMAIL_A, email_verified: true, firebase: { sign_in_provider: 'password' } })
        .firestore();
      const dbB = testEnv
        .authenticatedContext(USER_B, { email: EMAIL_B, email_verified: true, firebase: { sign_in_provider: 'password' } })
        .firestore();

      // Usuário A não consegue transferir posse da pulseira para B
      await assertFails(
        updateDoc(doc(dbA, 'devices', 'WRIST-A1'), {
          ownerId: USER_B,
          updatedAt: serverTimestamp(),
        }),
      );

      // Usuário B não consegue cadastrar pulseira atribuindo ownerId = USER_A
      await assertFails(
        setDoc(doc(dbB, 'devices', 'WRIST-SPOOF'), makeDeviceDoc(USER_A, 'WRIST-SPOOF')),
      );

      // Usuário B não consegue registrar sosEvent usando WRIST-A1 do Usuário A
      await assertFails(
        setDoc(doc(dbB, 'sosEvents', 'evt-hijack'), makeSosEventDoc(USER_B, 'WRIST-A1', 'evt-hijack')),
      );

      // Rejeita falsificação de relógio (updatedAt no futuro)
      await assertFails(
        updateDoc(doc(dbA, 'users', USER_A), {
          displayName: 'Clock Spoof',
          updatedAt: ts(365 * 24 * 60 * 60_000),
        }),
      );

      // Rejeita schema pollution e tentativa de configurar retenção (política fixa de 24h)
      await assertFails(
        updateDoc(doc(dbA, 'users', USER_A), {
          role: 'admin',
          updatedAt: serverTimestamp(),
        }),
      );
      await assertFails(
        updateDoc(doc(dbA, 'users', USER_A), {
          coordinateRetentionHours: 24,
          updatedAt: serverTimestamp(),
        }),
      );
      await assertFails(
        updateDoc(doc(dbA, 'users', USER_A), {
          retentionHours: 12,
          updatedAt: serverTimestamp(),
        }),
      );
    });
  });

  describe('5. Solicitação de encerramento (CLOSING) vs. encerramento definitivo (CLOSED/EXPIRED) e imutabilidade de endedAt/retenção', () => {
    it('impede cliente de definir CLOSED/EXPIRED/endedAt/coordinateRetentionUntil, permite solicitar CLOSING e trava updates depois', async () => {
      await seedUserAEntities();
      const dbA = testEnv
        .authenticatedContext(USER_A, { email: EMAIL_A, email_verified: true, firebase: { sign_in_provider: 'password' } })
        .firestore();

      // Cliente NÃO pode alterar endedAt nem coordinateRetentionUntil nem gravar CLOSED/EXPIRED
      await assertFails(
        updateDoc(doc(dbA, 'emergencySessions', 'em-a1'), {
          sessionState: 'CLOSED',
          endedAt: serverTimestamp(),
          updatedAt: serverTimestamp(),
        }),
      );
      await assertFails(
        updateDoc(doc(dbA, 'emergencySessions', 'em-a1'), {
          endedAt: serverTimestamp(),
          coordinateRetentionUntil: ts(TWENTY_FOUR_HOURS_MS),
          updatedAt: serverTimestamp(),
        }),
      );
      await assertFails(
        updateDoc(doc(dbA, 'emergencySessions', 'em-a1'), {
          coordinateRetentionUntil: ts(TWELVE_HOURS_MS),
          updatedAt: serverTimestamp(),
        }),
      );
      await assertFails(
        updateDoc(doc(dbA, 'emergencySessions', 'em-a1'), {
          sessionState: 'EXPIRED',
          updatedAt: serverTimestamp(),
        }),
      );

      // Cliente PODE solicitar encerramento via CLOSING + closeRequestedAt
      await assertSucceeds(
        updateDoc(doc(dbA, 'emergencySessions', 'em-a1'), {
          sessionState: 'CLOSING',
          closeRequestedAt: serverTimestamp(),
          updatedAt: serverTimestamp(),
        }),
      );

      // Após CLOSING, cliente NÃO pode reabrir, atualizar telemetria, fechar definitivamente nem excluir
      await assertFails(
        updateDoc(doc(dbA, 'emergencySessions', 'em-a1'), {
          sessionState: 'ACTIVE',
          updatedAt: serverTimestamp(),
        }),
      );
      await assertFails(
        updateDoc(doc(dbA, 'emergencySessions', 'em-a1'), {
          lastLocationSequence: 99,
          updatedAt: serverTimestamp(),
        }),
      );
      await assertFails(deleteDoc(doc(dbA, 'emergencySessions', 'em-a1')));
    });

    it('bloqueia atualizações do cliente quando a sessão já está encerrada ou expirada (expiresAt <= request.time)', async () => {
      await seedUserAEntities({
        startedAt: ts(-2 * 60 * 60_000),
        expiresAt: ts(-60 * 60_000),
      });
      const dbA = testEnv
        .authenticatedContext(USER_A, { email: EMAIL_A, email_verified: true, firebase: { sign_in_provider: 'password' } })
        .firestore();

      await assertFails(
        updateDoc(doc(dbA, 'emergencySessions', 'em-a1'), {
          phoneLocationState: 'VALID',
          lastLocationSequence: 5,
          updatedAt: serverTimestamp(),
        }),
      );
      await assertFails(
        updateDoc(doc(dbA, 'emergencySessions', 'em-a1'), {
          sessionState: 'CLOSING',
          closeRequestedAt: serverTimestamp(),
          updatedAt: serverTimestamp(),
        }),
      );
    });
  });

  describe('6. Bloqueio de tracking_contact, auth anônima e identificadores artificiais/DEMO no Firestore (Tarefa 09)', () => {
    it('rejeita leitura e escrita de usuário, dispositivo ou evento por contato temporário ou anônimo', async () => {
      await seedUserAEntities();
      const contactCtx = testEnv
        .authenticatedContext('contact-token-em-a1-1234', {
          role: 'tracking_contact',
          emergencyId: 'em-a1',
          firebase: { sign_in_provider: 'password' },
        })
        .firestore();
      const anonCtx = testEnv
        .authenticatedContext('anon-user-1', {
          firebase: { sign_in_provider: 'anonymous' },
        })
        .firestore();
      const customCtx = testEnv
        .authenticatedContext('custom-user-1', {
          firebase: { sign_in_provider: 'custom' },
        })
        .firestore();

      await assertFails(getDoc(doc(contactCtx, 'users', USER_A)));
      await assertFails(getDoc(doc(contactCtx, 'devices', 'WRIST-A1')));
      await assertFails(getDoc(doc(contactCtx, 'emergencySessions', 'em-a1')));
      await assertFails(
        setDoc(
          doc(contactCtx, 'devices', 'WRIST-EVIL'),
          makeDeviceDoc('contact-token-em-a1-1234', 'WRIST-EVIL'),
        ),
      );
      await assertFails(
        setDoc(doc(anonCtx, 'users', 'anon-user-1'), makeUserDoc('anon-user-1', 'anon@example.test')),
      );
      await assertFails(getDoc(doc(customCtx, 'users', USER_A)));
      await assertFails(getDoc(doc(customCtx, 'emergencySessions', 'em-a1')));
      await assertFails(
        setDoc(doc(customCtx, 'users', 'custom-user-1'), makeUserDoc('custom-user-1', 'custom@example.test')),
      );
    });

    it('impede cadastro de dispositivo PULSEIRA-SMARTPHONE ou DEMO-* e evento sos-app-* no Firestore', async () => {
      await seedUserAEntities();
      const dbA = testEnv
        .authenticatedContext(USER_A, { email: EMAIL_A, email_verified: true, firebase: { sign_in_provider: 'password' } })
        .firestore();

      await assertFails(
        setDoc(doc(dbA, 'devices', 'PULSEIRA-SMARTPHONE'), makeDeviceDoc(USER_A, 'PULSEIRA-SMARTPHONE')),
      );
      await assertFails(
        setDoc(doc(dbA, 'devices', 'DEMO-WRIST-001'), makeDeviceDoc(USER_A, 'DEMO-WRIST-001')),
      );
      await assertFails(
        setDoc(
          doc(dbA, 'sosEvents', 'sos-app-12345'),
          makeSosEventDoc(USER_A, 'WRIST-A1', 'sos-app-12345', 2),
        ),
      );
    });
  });
});
