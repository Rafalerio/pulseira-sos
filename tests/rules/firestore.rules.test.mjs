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

const ts = (offsetMs = 0) => Timestamp.fromMillis(Date.now() + offsetMs);

function makeUserDoc(uid, email, overrides = {}) {
  return {
    uid,
    displayName: `Usuário ${uid}`,
    email,
    consentAcceptedAt: ts(-60_000),
    consentVersion: 'v1.1',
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
    consentVersion: 'v1.1',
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
    displayName: 'Pulseira SOS Protótipo',
    firmwareVersion: '0.1.0-test',
    lastKnownBattery: 85,
    lastGnssFixState: 'FIX_3D',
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
    displayName: 'Pulseira SOS Protótipo',
    firmwareVersion: '0.1.0-test',
    lastKnownBattery: 85,
    lastGnssFixState: 'FIX_3D',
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
    batteryPercentage: 84,
    gnssFixValid: true,
    lastLocationSequence: 10,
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
    batteryPercentage: 84,
    gnssFixValid: true,
    lastLocationSequence: 10,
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
    sessionState: 'ACTIVE',
    gnssState: 'WAITING_GNSS',
    alertState: 'ALERT_PENDING',
    startedAt: ts(-5_000),
    expiresAt: ts(55 * 60_000),
    updatedAt: ts(-5_000),
    ...overrides,
  };
}

let testEnv;

describe('Cloud Firestore Security Rules — Pulseira SOS (Etapa 01.1)', () => {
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

      await assertFails(setDoc(doc(unauthDb, 'users', 'anon-1'), makeUserDoc('anon-1', 'anon@example.test')));
      await assertFails(setDoc(doc(unauthDb, 'devices', 'WRIST-ANON'), makeDeviceDoc('anon-1', 'WRIST-ANON')));
      await assertFails(getDoc(doc(unauthDb, 'unknownCollection', 'doc1')));
    });
  });

  describe('2. Isolamento entre usuários (Usuário A vs. Usuário B)', () => {
    it('impede que Usuário B leia, liste, altere ou exclua dados privados do Usuário A', async () => {
      await seedUserAEntities();
      const dbB = testEnv
        .authenticatedContext(USER_B, { email: EMAIL_B, email_verified: true })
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

  describe('3. Acesso autorizado aos próprios dados e bloqueio da fronteira de confiança', () => {
    it('permite ao Usuário A gerenciar apenas dados autorizados e ler/atualizar telemetria de sessão criada pelo backend', async () => {
      const dbA = testEnv
        .authenticatedContext(USER_A, { email: EMAIL_A, email_verified: true })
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

      // Atualização legítima de telemetria GNSS não-privilegiada na sessão ativa
      await assertSucceeds(
        updateDoc(doc(dbA, 'emergencySessions', 'em-a1'), {
          gnssState: 'VALID',
          lastGnssSequence: 11,
          lastGnssFixState: 'FIX_3D',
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

    it('bloqueia criação fraudulenta de sessões, forjamento de SESSION_CREATED/emergencyId, tokens, isVerified e alertState', async () => {
      await seedUserAEntities();
      const dbA = testEnv
        .authenticatedContext(USER_A, { email: EMAIL_A, email_verified: true })
        .firestore();

      // Cliente NÃO pode criar emergencySessions diretamente (evita fraude e duplicação por eventId)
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
          gnssFixValid: false,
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

      // Não pode forjar entrega de alerta (alertState)
      await assertFails(
        updateDoc(doc(dbA, 'emergencySessions', 'em-a1'), {
          alertState: 'ALERT_DELIVERED',
          updatedAt: serverTimestamp(),
        }),
      );
    });
  });

  describe('4. Proteção de propriedade, timestamps e integridade de esquema', () => {
    it('impede alteração de ownerId, spoofing de dispositivo, timestamps forjados, schema pollution e tentativa de configurar/reduzir retenção', async () => {
      await seedUserAEntities();
      await testEnv.withSecurityRulesDisabled(async (ctx) => {
        const db = ctx.firestore();
        await setDoc(doc(db, 'users', USER_B), makeSeededUserDoc(USER_B, EMAIL_B));
      });

      const dbA = testEnv
        .authenticatedContext(USER_A, { email: EMAIL_A, email_verified: true })
        .firestore();
      const dbB = testEnv
        .authenticatedContext(USER_B, { email: EMAIL_B, email_verified: true })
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

      // Rejeita falsificação de relógio (updatedAt no futuro ou fora de serverTimestamp)
      await assertFails(
        updateDoc(doc(dbA, 'users', USER_A), {
          displayName: 'Clock Spoof',
          updatedAt: ts(365 * 24 * 60 * 60_000),
        }),
      );

      // Rejeita schema pollution e tentativa de configurar/reduzir retenção (política fixa de 96h)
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
          coordinateRetentionHours: 96,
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

  describe('5. Solicitação de encerramento (CLOSING) vs. encerramento definitivo (CLOSED/EXPIRED)', () => {
    it('impede cliente de definir CLOSED/EXPIRED/endedAt diretamente, permite solicitar CLOSING e bloqueia qualquer alteração posterior', async () => {
      await seedUserAEntities();
      const dbA = testEnv
        .authenticatedContext(USER_A, { email: EMAIL_A, email_verified: true })
        .firestore();

      // Cliente NÃO pode fazer encerramento definitivo (CLOSED ou EXPIRED) diretamente
      await assertFails(
        updateDoc(doc(dbA, 'emergencySessions', 'em-a1'), {
          sessionState: 'CLOSED',
          endedAt: serverTimestamp(),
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
          lastGnssSequence: 99,
          updatedAt: serverTimestamp(),
        }),
      );
      await assertFails(deleteDoc(doc(dbA, 'emergencySessions', 'em-a1')));
    });

    it('bloqueia atualizações do cliente quando a sessão já está expirada (expiresAt <= request.time)', async () => {
      await seedUserAEntities({
        startedAt: ts(-2 * 60 * 60_000),
        expiresAt: ts(-60 * 60_000),
      });
      const dbA = testEnv
        .authenticatedContext(USER_A, { email: EMAIL_A, email_verified: true })
        .firestore();

      await assertFails(
        updateDoc(doc(dbA, 'emergencySessions', 'em-a1'), {
          gnssState: 'VALID',
          lastGnssSequence: 5,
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
});
