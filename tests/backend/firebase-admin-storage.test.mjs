import assert from 'node:assert/strict';
import { describe, it } from 'node:test';

import { loadBackendConfig } from '../../backend/src/config.mjs';
import { MockAlertGateway } from '../../backend/src/gateways/alertGateway.mjs';
import { EmergencyService } from '../../backend/src/services/emergencyService.mjs';
import { NotificationQueueService } from '../../backend/src/services/notificationQueueService.mjs';
import {
  FirebaseAdminBackendStorage,
  createFirebaseAdminRuntime,
} from '../../backend/src/storage/firebaseAdminStorage.mjs';

class FakeTimestamp {
  constructor(ms) {
    this._ms = ms;
  }

  toMillis() {
    return this._ms;
  }

  static fromMillis(ms) {
    return new FakeTimestamp(ms);
  }
}

/**
 * Mock fiel do Cloud Firestore Admin SDK que:
 * - Exige estritamente "todas as leituras antes de todas as escritas" dentro de `runTransaction`.
 * - Suporta retry por contenção otimista (`failFirstAttempts`).
 * - Registra consultas compostas executadas (`queryLog`) para validação de índices.
 */
function createStrictFakeFirestore({ failFirstAttempts = 0 } = {}) {
  const docs = new Map();
  const queryLog = [];
  let remainingContentionFailures = failFirstAttempts;
  let transactionCalls = 0;

  const cloneValue = (val) => {
    if (val instanceof FakeTimestamp) return FakeTimestamp.fromMillis(val.toMillis());
    if (Array.isArray(val)) return val.map(cloneValue);
    if (val && typeof val === 'object') {
      const out = {};
      for (const [k, v] of Object.entries(val)) out[k] = cloneValue(v);
      return out;
    }
    return val;
  };

  const makeDocRef = (docPath) => ({
    path: docPath,
    id: docPath.split('/').pop(),
    collection(subName) {
      return makeCollectionRef(`${docPath}/${subName}`);
    },
    async get() {
      const data = docs.get(docPath);
      return {
        exists: data !== undefined,
        id: docPath.split('/').pop(),
        ref: makeDocRef(docPath),
        data: () => (data !== undefined ? cloneValue(data) : undefined),
      };
    },
    async set(data, options = {}) {
      const prev = options?.merge && docs.has(docPath) ? docs.get(docPath) : {};
      docs.set(docPath, { ...cloneValue(prev), ...cloneValue(data) });
    },
  });

  const makeQuery = (colPath, filters = [], orderBys = [], limitCount = null) => ({
    _colPath: colPath,
    _filters: filters,
    _orderBys: orderBys,
    _limitCount: limitCount,
    where(field, op, value) {
      return makeQuery(colPath, [...filters, { field, op, value }], orderBys, limitCount);
    },
    orderBy(field, direction = 'asc') {
      return makeQuery(colPath, filters, [...orderBys, { field, direction }], limitCount);
    },
    limit(n) {
      return makeQuery(colPath, filters, orderBys, n);
    },
    async get() {
      queryLog.push({ colPath, filters, orderBys, limitCount });
      const prefix = `${colPath}/`;
      const matched = [];
      for (const [docPath, data] of docs.entries()) {
        if (!docPath.startsWith(prefix)) continue;
        const remainder = docPath.slice(prefix.length);
        if (remainder.includes('/')) continue;
        const ok = filters.every(({ field, op, value }) => {
          const actual = data[field];
          if (op === '==') return actual === value;
          if (op === 'in') return Array.isArray(value) && value.includes(actual);
          throw new Error(`Operador não suportado no mock: ${op}`);
        });
        if (ok) {
          matched.push({ docPath, data: cloneValue(data) });
        }
      }
      for (const { field, direction } of [...orderBys].reverse()) {
        matched.sort((a, b) => {
          const av = a.data[field];
          const bv = b.data[field];
          const cmp = av === bv ? 0 : av < bv ? -1 : 1;
          return direction === 'desc' ? -cmp : cmp;
        });
      }
      const sliced = typeof limitCount === 'number' ? matched.slice(0, limitCount) : matched;
      return {
        docs: sliced.map(({ docPath, data }) => ({
          exists: true,
          id: docPath.split('/').pop(),
          ref: makeDocRef(docPath),
          data: () => cloneValue(data),
        })),
      };
    },
  });

  const makeCollectionRef = (colPath) => {
    const baseQuery = makeQuery(colPath);
    return {
      ...baseQuery,
      doc(id) {
        return makeDocRef(`${colPath}/${id}`);
      },
    };
  };

  return {
    docs,
    queryLog,
    getTransactionCalls: () => transactionCalls,
    collection(name) {
      return makeCollectionRef(name);
    },
    async runTransaction(updateFn) {
      transactionCalls += 1;
      for (let attempt = 0; attempt < 5; attempt += 1) {
        let wroteInTx = false;
        const pendingWrites = [];
        const tx = {
          async get(refOrQuery) {
            if (wroteInTx) {
              throw new Error(
                'Firestore transactions require all reads to be executed before all writes.',
              );
            }
            return refOrQuery.get();
          },
          set(docRef, data, options = {}) {
            wroteInTx = true;
            pendingWrites.push({ docRef, data: cloneValue(data), options });
            return tx;
          },
        };

        const result = await updateFn(tx);

        if (remainingContentionFailures > 0) {
          remainingContentionFailures -= 1;
          continue;
        }

        for (const w of pendingWrites) {
          await w.docRef.set(w.data, w.options);
        }
        return result;
      }
      throw new Error('Transaction aborted after retries');
    },
  };
}

function createFakeRtdb() {
  const tree = new Map();
  const opLog = [];

  const getPath = (p) => {
    if (!tree.has(p)) return null;
    return structuredClone(tree.get(p));
  };

  const makeRef = (p) => ({
    path: p,
    async get() {
      const val = getPath(p);
      return {
        exists: () => val !== null,
        val: () => structuredClone(val),
      };
    },
    async set(val) {
      opLog.push({ op: 'set', path: p });
      tree.set(p, structuredClone(val));
    },
    async update(patch) {
      opLog.push({ op: 'update', path: p });
      const prev = getPath(p) || {};
      tree.set(p, { ...prev, ...structuredClone(patch) });
    },
    async remove() {
      opLog.push({ op: 'remove', path: p });
      tree.delete(p);
      for (const key of [...tree.keys()]) {
        if (key.startsWith(`${p}/`)) tree.delete(key);
      }
    },
    async transaction(updateFn) {
      opLog.push({ op: 'transaction', path: p });
      const current = getPath(p);
      const next = updateFn(current);
      tree.set(p, structuredClone(next));
      return { committed: true, snapshot: { val: () => structuredClone(next) } };
    },
  });

  return {
    tree,
    opLog,
    ref(p) {
      return makeRef(p);
    },
  };
}

describe('FirebaseAdminBackendStorage — transações reais do Firestore, RTDB adiado e índices', () => {
  it('executa createEmergency + enfileiramento de múltiplos contatos + closeEmergency via firestore.runTransaction obedecendo leituras antes de escritas', async () => {
    const firestore = createStrictFakeFirestore();
    const database = createFakeRtdb();
    const storage = new FirebaseAdminBackendStorage({
      firestore,
      database,
      Timestamp: FakeTimestamp,
    });

    const config = loadBackendConfig({
      NODE_ENV: 'test',
      PORTAL_BASE_URL: 'https://pulseira-sos.web.app',
      TOKEN_SIGNING_SECRET: 'firebase-admin-storage-test-secret-32b!',
      NOTIFICATION_MODE: 'mock',
      EMAIL_PROVIDER: 'mock',
    });

    const alertGateway = new MockAlertGateway();
    const notificationQueue = new NotificationQueueService({
      storage,
      alertGateway,
      config,
    });
    const emergencyService = new EmergencyService({
      storage,
      notificationQueue,
      customTokenSigner: async (uid) => `custom-token:${uid}`,
      config,
    });

    const ownerUid = 'owner-firebase-tx-1';
    const ownerAuth = {
      uid: ownerUid,
      email: 'maria@example.test',
      signInProvider: 'password',
    };
    const nowMs = 1_700_000_000_000;

    await storage.saveUser(ownerUid, {
      uid: ownerUid,
      displayName: 'Maria Silva',
      email: 'maria@example.test',
      createdAtMs: nowMs,
      updatedAtMs: nowMs,
    });
    await storage.saveDevice('WRIST-TX-001', {
      deviceId: 'WRIST-TX-001',
      ownerId: ownerUid,
      displayName: 'Pulseira HC-06',
      connectionState: 'CONNECTED',
      isPrimary: true,
    });
    await storage.saveContact(ownerUid, 'c-1', {
      contactId: 'c-1',
      ownerId: ownerUid,
      name: 'Contato Primário',
      email: 'contato1@example.test',
      phoneE164: '+5511999990001',
      isVerified: true,
      notificationOptIn: true,
      isPrimary: true,
    });
    await storage.saveContact(ownerUid, 'c-2', {
      contactId: 'c-2',
      ownerId: ownerUid,
      name: 'Contato Secundário',
      email: 'contato2@example.test',
      phoneE164: '+5511999990002',
      isVerified: true,
      notificationOptIn: true,
      isPrimary: false,
    });

    const created = await emergencyService.createEmergency(
      ownerAuth,
      {
        eventId: 'evt-tx-001',
        deviceId: 'WRIST-TX-001',
        deviceSequence: 1,
        protocolVersion: 1,
        triggeredAtMs: nowMs,
      },
      nowMs,
    );

    assert.equal(created.emergencyId, 'sos-evt-tx-001');
    assert.ok(firestore.getTransactionCalls() >= 2);

    // Verifica que a consulta composta `sosEvents (deviceId ASC, deviceSequence DESC)` foi executada
    const seqQuery = firestore.queryLog.find(
      (q) =>
        q.colPath === 'sosEvents' &&
        q.filters.some((f) => f.field === 'deviceId') &&
        q.orderBys.some((o) => o.field === 'deviceSequence' && o.direction === 'desc'),
    );
    assert.ok(seqQuery, 'Consulta composta de deviceSequence deve estar alinhada com firestore.indexes.json');

    // Verifica conversão de Timestamp no Firestore
    const rawSessionDoc = firestore.docs.get(`emergencySessions/${created.emergencyId}`);
    assert.ok(rawSessionDoc.startedAt instanceof FakeTimestamp);
    assert.ok(rawSessionDoc.expiresAt instanceof FakeTimestamp);
    assert.equal(rawSessionDoc.startedAt.toMillis(), nowMs);

    // Verifica criação da sessão no RTDB após o commit da transação
    assert.ok(database.tree.has(`trackingSessions/${created.emergencyId}`));

    // Encerra a sessão (lê tokens + sessão e grava encerramento + revogação no Firestore e RTDB)
    const closed = await emergencyService.closeEmergency(ownerAuth, created.emergencyId, nowMs + 60_000);
    assert.equal(closed.sessionState, 'CLOSED');

    const rtdbSession = database.tree.get(`trackingSessions/${created.emergencyId}`);
    assert.equal(rtdbSession.meta.status, 'CLOSED');
    assert.equal(rtdbSession.serviceStatus.status, 'CLOSED');
    assert.equal(rtdbSession.publicStatus.phoneLocationState, 'INACTIVE_OUTSIDE_SOS');
    assert.ok(String(rtdbSession.tokenControl.activeTokenId).startsWith('REVOKED_'));
    assert.ok(
      database.opLog.some((entry) => entry.op === 'transaction'),
      'patchTrackingSessionRtdb deve usar ref.transaction() atômico quando disponível',
    );
  });

  it('adia operações RTDB em caso de retry por contenção no Firestore e executa RTDB exatamente uma vez após commit', async () => {
    const firestore = createStrictFakeFirestore({ failFirstAttempts: 1 });
    const database = createFakeRtdb();
    const storage = new FirebaseAdminBackendStorage({
      firestore,
      database,
      Timestamp: FakeTimestamp,
    });

    let attempts = 0;
    await storage.runTransaction(async (tx) => {
      attempts += 1;
      await tx.saveDevice('WRIST-RETRY-1', {
        deviceId: 'WRIST-RETRY-1',
        ownerId: 'owner-retry',
        displayName: 'Pulseira Retry',
        connectionState: 'CONNECTED',
        isPrimary: true,
      });
      await tx.saveTrackingSessionRtdb('em-retry-1', {
        meta: { status: 'ACTIVE', ownerId: 'owner-retry' },
      });
      // Enquanto a transação Firestore não comitou, o RTDB físico ainda não pode ter sido alterado
      assert.equal(database.opLog.length, 0);
      // Mas leituras dentro da própria transação enxergam o overlay consistente
      const inTxRtdb = await tx.getTrackingSessionRtdb('em-retry-1');
      assert.equal(inTxRtdb.meta.status, 'ACTIVE');
    });

    assert.equal(attempts, 2, 'Firestore deve ter reexecutado o callback após contenção otimista');
    assert.equal(database.opLog.length, 1, 'Operação RTDB adiada deve rodar exatamente 1 vez após commit');
    assert.equal(database.tree.get('trackingSessions/em-retry-1').meta.status, 'ACTIVE');
  });

  it('rejeita configuração inválida em createFirebaseAdminRuntime sem credenciais ou com databaseURL insegura', async () => {
    await assert.rejects(
      () =>
        createFirebaseAdminRuntime({
          firebaseProjectId: 'pulseira-sos',
          firebaseDatabaseUrl: 'ftp://invalid.example.test',
          firebaseServiceAccountPath: '',
        }),
      /FIREBASE_DATABASE_URL deve utilizar HTTPS/,
    );

    const prevGac = process.env.GOOGLE_APPLICATION_CREDENTIALS;
    delete process.env.GOOGLE_APPLICATION_CREDENTIALS;
    try {
      await assert.rejects(
        () =>
          createFirebaseAdminRuntime({
            firebaseProjectId: 'pulseira-sos',
            firebaseDatabaseUrl: 'https://pulseira-sos-default-rtdb.firebaseio.com',
            firebaseServiceAccountPath: '',
          }),
        /Credencial externa obrigatória/,
      );
    } finally {
      if (prevGac !== undefined) process.env.GOOGLE_APPLICATION_CREDENTIALS = prevGac;
    }
  });
});
