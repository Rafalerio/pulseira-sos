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

const nowMs = Date.now();
const ts = (offsetMs = 0) => Timestamp.fromMillis(nowMs + offsetMs);

function makeUserDoc(uid, email, overrides = {}) {
  return {
    uid,
    displayName: `Usuário ${uid}`,
    email,
    consentAcceptedAt: ts(-60_000),
    consentVersion: 'v1.1',
    retentionHours: 96,
    createdAt: ts(-60_000),
    updatedAt: ts(0),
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
    createdAt: ts(-30_000),
    updatedAt: ts(0),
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
    createdAt: ts(-30_000),
    updatedAt: ts(0),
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
    createdAt: ts(-10_000),
    ...overrides,
  };
}

function makeSessionDoc(ownerId, emergencyId, eventId, deviceId, contactId, overrides = {}) {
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
    updatedAt: ts(0),
    ...overrides,
  };
}

let testEnv;

describe('Cloud Firestore Security Rules — Pulseira SOS', () => {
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

  async function seedUserAEntities() {
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      const db = ctx.firestore();
      await setDoc(doc(db, 'users', USER_A), makeUserDoc(USER_A, EMAIL_A));
      await setDoc(
        doc(db, 'users', USER_A, 'contacts', 'contact-a1'),
        makeContactDoc(USER_A, 'contact-a1'),
      );
      await setDoc(doc(db, 'devices', 'WRIST-A1'), makeDeviceDoc(USER_A, 'WRIST-A1'));
      await setDoc(
        doc(db, 'sosEvents', 'evt-a1'),
        makeSosEventDoc(USER_A, 'WRIST-A1', 'evt-a1'),
      );
      await setDoc(
        doc(db, 'emergencySessions', 'em-a1'),
        makeSessionDoc(USER_A, 'em-a1', 'evt-a1', 'WRIST-A1', 'contact-a1'),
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
    it('nega leitura e escrita em todas as coleções para usuário anônimo/não autenticado', async () => {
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

      // Leituras diretas negadas
      await assertFails(getDoc(doc(dbB, 'users', USER_A)));
      await assertFails(getDoc(doc(dbB, 'users', USER_A, 'contacts', 'contact-a1')));
      await assertFails(getDoc(doc(dbB, 'devices', 'WRIST-A1')));
      await assertFails(getDoc(doc(dbB, 'sosEvents', 'evt-a1')));
      await assertFails(getDoc(doc(dbB, 'emergencySessions', 'em-a1')));

      // Consultas buscando ownerId de A negadas
      await assertFails(
        getDocs(query(collection(dbB, 'devices'), where('ownerId', '==', USER_A))),
      );
      await assertFails(
        getDocs(query(collection(dbB, 'emergencySessions'), where('ownerId', '==', USER_A))),
      );

      // Modificações e exclusões negadas
      await assertFails(updateDoc(doc(dbB, 'users', USER_A), { displayName: 'Invadido' }));
      await assertFails(deleteDoc(doc(dbB, 'users', USER_A, 'contacts', 'contact-a1')));
      await assertFails(updateDoc(doc(dbB, 'devices', 'WRIST-A1'), { displayName: 'Invadida' }));
      await assertFails(deleteDoc(doc(dbB, 'devices', 'WRIST-A1')));
      await assertFails(
        updateDoc(doc(dbB, 'emergencySessions', 'em-a1'), {
          sessionState: 'CLOSED',
          endedAt: ts(1_000),
          updatedAt: ts(1_000),
        }),
      );
    });
  });

  describe('3. Acesso autorizado aos próprios dados e bloqueio de campos/coleções privilegiadas', () => {
    it('permite que Usuário A gerencie somente seus próprios dados válidos', async () => {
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
      await assertSucceeds(
        setDoc(
          doc(dbA, 'emergencySessions', 'em-a1'),
          makeSessionDoc(USER_A, 'em-a1', 'evt-a1', 'WRIST-A1', 'contact-a1'),
        ),
      );

      // Leitura e queries filtradas por ownerId do próprio usuário funcionam
      const ownDevices = await assertSucceeds(
        getDocs(query(collection(dbA, 'devices'), where('ownerId', '==', USER_A))),
      );
      assert.equal(ownDevices.size, 1);

      const ownSessions = await assertSucceeds(
        getDocs(query(collection(dbA, 'emergencySessions'), where('ownerId', '==', USER_A))),
      );
      assert.equal(ownSessions.size, 1);

      // Atualização legítima do dispositivo e contato
      await assertSucceeds(
        updateDoc(doc(dbA, 'devices', 'WRIST-A1'), {
          lastKnownBattery: 79,
          updatedAt: ts(2_000),
        }),
      );
      await assertSucceeds(
        updateDoc(doc(dbA, 'users', USER_A, 'contacts', 'contact-a1'), {
          notificationOptIn: false,
          updatedAt: ts(2_000),
        }),
      );
    });

    it('impede usuário comum de criar, ler ou revogar trackingTokens e de adulterar isVerified/alertState', async () => {
      await seedUserAEntities();
      const dbA = testEnv
        .authenticatedContext(USER_A, { email: EMAIL_A, email_verified: true })
        .firestore();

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
          updatedAt: ts(2_000),
        }),
      );

      // Não pode forjar entrega de alerta (alertState)
      await assertFails(
        updateDoc(doc(dbA, 'emergencySessions', 'em-a1'), {
          alertState: 'ALERT_DELIVERED',
          updatedAt: ts(2_000),
        }),
      );
    });
  });

  describe('4. Proteção de propriedade de dispositivos e rejeição de ownerId forjado', () => {
    it('impede alteração de ownerId de dispositivo, criação com ownerId de terceiro e uso de dispositivo alheio', async () => {
      await seedUserAEntities();
      await testEnv.withSecurityRulesDisabled(async (ctx) => {
        const db = ctx.firestore();
        await setDoc(doc(db, 'users', USER_B), makeUserDoc(USER_B, EMAIL_B));
        await setDoc(
          doc(db, 'users', USER_B, 'contacts', 'contact-b1'),
          makeContactDoc(USER_B, 'contact-b1'),
        );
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
          updatedAt: ts(3_000),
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

      // Usuário A não consegue forjar campo extra (schema pollution) nem retentionHours > 96
      await assertFails(
        updateDoc(doc(dbA, 'users', USER_A), {
          role: 'admin',
          updatedAt: ts(3_000),
        }),
      );
      await assertFails(
        updateDoc(doc(dbA, 'users', USER_A), {
          retentionHours: 120,
          updatedAt: ts(3_000),
        }),
      );
    });
  });

  describe('5. Encerramento de sessão e integridade da máquina de estados no Firestore', () => {
    it('permite encerramento legítimo pelo proprietário e bloqueia qualquer reabertura ou edição posterior', async () => {
      await seedUserAEntities();
      const dbA = testEnv
        .authenticatedContext(USER_A, { email: EMAIL_A, email_verified: true })
        .firestore();

      // Encerramento exige endedAt quando sessionState == CLOSED
      await assertFails(
        updateDoc(doc(dbA, 'emergencySessions', 'em-a1'), {
          sessionState: 'CLOSED',
          updatedAt: ts(4_000),
        }),
      );

      // Encerramento válido com endedAt
      await assertSucceeds(
        updateDoc(doc(dbA, 'emergencySessions', 'em-a1'), {
          sessionState: 'CLOSED',
          endedAt: ts(4_000),
          updatedAt: ts(4_000),
        }),
      );

      // Após CLOSED, não pode reabrir nem atualizar sequência ou estado
      await assertFails(
        updateDoc(doc(dbA, 'emergencySessions', 'em-a1'), {
          sessionState: 'ACTIVE',
          updatedAt: ts(5_000),
        }),
      );
      await assertFails(
        updateDoc(doc(dbA, 'emergencySessions', 'em-a1'), {
          lastGnssSequence: 99,
          updatedAt: ts(5_000),
        }),
      );
      await assertFails(deleteDoc(doc(dbA, 'emergencySessions', 'em-a1')));
    });
  });
});
