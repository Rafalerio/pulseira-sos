const ACTIVE_SESSION_STATES = [
  'CREATED',
  'ACTIVE',
  'SESSION_CREATED',
  'WAITING_LOCATION',
  'TRACKING',
  'DEGRADED',
  'CLOSING',
];

function toFirestoreTimestamps(doc, TimestampClass) {
  if (!doc || typeof doc !== 'object') return doc;
  const copy = { ...doc };
  const timestampKeys = [
    'createdAt',
    'updatedAt',
    'consentAcceptedAt',
    'lastSeenAt',
    'triggeredAt',
    'receivedAt',
    'startedAt',
    'expiresAt',
    'closeRequestedAt',
    'endedAt',
    'coordinateRetentionUntil',
    'revokedAt',
  ];
  for (const key of timestampKeys) {
    const msKey = `${key}Ms`;
    if (typeof copy[msKey] === 'number' && Number.isFinite(copy[msKey])) {
      copy[key] = TimestampClass ? TimestampClass.fromMillis(copy[msKey]) : copy[msKey];
    }
  }
  return copy;
}

function fromFirestoreTimestamps(data) {
  if (!data || typeof data !== 'object') return data;
  const copy = { ...data };
  for (const [k, v] of Object.entries(copy)) {
    if (v && typeof v === 'object' && typeof v.toMillis === 'function') {
      copy[`${k}Ms`] = v.toMillis();
      copy[k] = v.toMillis();
    }
  }
  return copy;
}

function validateDatabaseUrl(rawUrl) {
  const clean = String(rawUrl || '').trim();
  if (!clean) {
    throw new Error('FIREBASE_DATABASE_URL é obrigatório para inicializar o Realtime Database');
  }
  const isHttps = clean.startsWith('https://');
  const isLocalHttp = clean.startsWith('http://localhost') || clean.startsWith('http://127.0.0.1');
  if (!isHttps && !isLocalHttp) {
    throw new Error('FIREBASE_DATABASE_URL deve utilizar HTTPS (ou localhost em ambiente local)');
  }
  return clean;
}

export async function createFirebaseAdminRuntime(config) {
  const projectId = String(config.firebaseProjectId || 'pulseira-sos').trim();
  if (!projectId) {
    throw new Error('FIREBASE_PROJECT_ID é obrigatório para inicializar o Firebase Admin SDK');
  }
  const databaseURL = validateDatabaseUrl(config.firebaseDatabaseUrl);
  if (!config.firebaseServiceAccountPath && !process.env.GOOGLE_APPLICATION_CREDENTIALS) {
    throw new Error(
      'Credencial externa obrigatória: defina FIREBASE_SERVICE_ACCOUNT_PATH ou GOOGLE_APPLICATION_CREDENTIALS',
    );
  }

  const adminModule = await import('firebase-admin/app');
  const authModule = await import('firebase-admin/auth');
  const firestoreModule = await import('firebase-admin/firestore');
  const databaseModule = await import('firebase-admin/database');

  const existingApps = adminModule.getApps();
  let app;
  if (existingApps.length > 0) {
    app = existingApps[0];
  } else {
    const options = {
      projectId,
      databaseURL,
    };
    if (config.firebaseServiceAccountPath) {
      const fsModuleName = 'node:fs';
      const fs = await import(fsModuleName);
      const rawJson = fs.readFileSync(config.firebaseServiceAccountPath, 'utf8');
      options.credential = adminModule.cert(JSON.parse(rawJson));
    } else {
      options.credential = adminModule.applicationDefault();
    }
    app = adminModule.initializeApp(options);
  }

  return {
    app,
    auth: authModule.getAuth(app),
    firestore: firestoreModule.getFirestore(app),
    database: databaseModule.getDatabase(app),
    Timestamp: firestoreModule.Timestamp,
  };
}

/**
 * Adaptador de produção usando Firebase Admin SDK (Cloud Firestore + Realtime Database),
 * mantendo o mesmo contrato assíncrono do `SqliteBackendStorage`.
 *
 * Atomicidade real no Cloud Firestore:
 * - `runTransaction(fn)` executa `firestore.runTransaction(async (fsTx) => ...)`,
 *   garantindo controle de concorrência otimista real entre múltiplas instâncias.
 * - Todas as leituras acontecem via `fsTx.get(...)` antes da gravação das mutações (`stagedWrites`),
 *   satisfazendo integralmente a regra do Firestore de "all reads before all writes".
 * - Operações de escrita no Realtime Database solicitadas durante a transação são enfileiradas
 *   e executadas somente após o commit bem-sucedido no Firestore, evitando efeitos colaterais
 *   em caso de retry ou abort da transação.
 */
export class FirebaseAdminBackendStorage {
  constructor({ firestore, database, Timestamp = null }) {
    this.firestore = firestore;
    this.database = database;
    this.Timestamp = Timestamp;
  }

  async runTransaction(fn) {
    const committed = await this.firestore.runTransaction(async (fsTx) => {
      const stagedWrites = [];
      const stagedByPath = new Map();
      const deferredRtdbOps = [];
      const rtdbOverlay = new Map();

      const txProxy = this._createTransactionProxy({
        fsTx,
        stagedWrites,
        stagedByPath,
        deferredRtdbOps,
        rtdbOverlay,
      });

      const result = await fn(txProxy);

      // Flush final de todas as escritas Firestore após todas as leituras terem terminado
      for (const write of stagedWrites) {
        fsTx.set(write.ref, write.payload, write.options);
      }

      return { result, deferredRtdbOps };
    });

    // Executa escritas no RTDB somente após commit confirmado no Firestore
    for (const rtdbOp of committed.deferredRtdbOps) {
      await rtdbOp();
    }

    return committed.result;
  }

  _createTransactionProxy({ fsTx, stagedWrites, stagedByPath, deferredRtdbOps, rtdbOverlay }) {
    const self = this;

    const readDoc = async (docRef, { convertTimestamps = true } = {}) => {
      if (docRef.path && stagedByPath.has(docRef.path)) {
        return { ...stagedByPath.get(docRef.path) };
      }
      const snap = await fsTx.get(docRef);
      if (!snap.exists) return null;
      const raw = snap.data();
      return convertTimestamps ? fromFirestoreTimestamps(raw) : raw;
    };

    const stageWrite = (docRef, data, { convertTimestamps = true } = {}) => {
      const payload = convertTimestamps ? toFirestoreTimestamps(data, self.Timestamp) : data;
      stagedWrites.push({
        ref: docRef,
        payload,
        options: { merge: true },
      });
      if (docRef.path) {
        stagedByPath.set(docRef.path, { ...data });
      }
      return data;
    };

    const readQuery = async (queryRef, { convertTimestamps = true } = {}) => {
      const snap = await fsTx.get(queryRef);
      return snap.docs.map((d) => {
        if (d.ref?.path && stagedByPath.has(d.ref.path)) {
          return { ...stagedByPath.get(d.ref.path) };
        }
        const raw = d.data();
        return convertTimestamps ? fromFirestoreTimestamps(raw) : raw;
      });
    };

    const txProxy = {
      firestore: self.firestore,
      database: self.database,
      Timestamp: self.Timestamp,

      async runTransaction(innerFn) {
        return innerFn(txProxy);
      },

      async getUser(uid) {
        return readDoc(self.firestore.collection('users').doc(uid));
      },

      async saveUser(uid, data) {
        return stageWrite(self.firestore.collection('users').doc(uid), data);
      },

      async getContact(uid, contactId) {
        return readDoc(self.firestore.collection('users').doc(uid).collection('contacts').doc(contactId));
      },

      async saveContact(uid, contactId, data) {
        return stageWrite(self.firestore.collection('users').doc(uid).collection('contacts').doc(contactId), data);
      },

      async listContacts(uid) {
        return readQuery(self.firestore.collection('users').doc(uid).collection('contacts'));
      },

      async getDevice(deviceId) {
        return readDoc(self.firestore.collection('devices').doc(deviceId));
      },

      async saveDevice(deviceId, data) {
        return stageWrite(self.firestore.collection('devices').doc(deviceId), data);
      },

      async getSosEvent(eventId) {
        return readDoc(self.firestore.collection('sosEvents').doc(eventId));
      },

      async saveSosEvent(eventId, data) {
        return stageWrite(self.firestore.collection('sosEvents').doc(eventId), data);
      },

      async getLastDeviceSequence(deviceId) {
        const docs = await readQuery(
          self.firestore
            .collection('sosEvents')
            .where('deviceId', '==', deviceId)
            .orderBy('deviceSequence', 'desc')
            .limit(1),
          { convertTimestamps: false },
        );
        if (!docs.length) return null;
        const val = docs[0].deviceSequence;
        return typeof val === 'number' ? val : null;
      },

      async getEmergencySession(emergencyId) {
        return readDoc(self.firestore.collection('emergencySessions').doc(emergencyId));
      },

      async saveEmergencySession(emergencyId, data) {
        return stageWrite(self.firestore.collection('emergencySessions').doc(emergencyId), data);
      },

      async listExpiredActiveSessions(nowMs) {
        const docs = await readQuery(
          self.firestore.collection('emergencySessions').where('sessionState', 'in', ACTIVE_SESSION_STATES),
        );
        return docs.filter((s) => !s.endedAtMs && typeof s.expiresAtMs === 'number' && s.expiresAtMs <= nowMs);
      },

      async listSessionsDueForPurge(nowMs) {
        const docs = await readQuery(
          self.firestore.collection('emergencySessions').where('sessionState', 'in', ['CLOSED', 'EXPIRED']),
        );
        return docs.filter(
          (s) =>
            typeof s.coordinateRetentionUntilMs === 'number' &&
            s.coordinateRetentionUntilMs <= nowMs &&
            !s.coordinatesPurgedAtMs,
        );
      },

      async getTrackingToken(tokenHash) {
        return readDoc(self.firestore.collection('trackingTokens').doc(tokenHash));
      },

      async saveTrackingToken(tokenHash, data) {
        return stageWrite(self.firestore.collection('trackingTokens').doc(tokenHash), data);
      },

      async listTrackingTokensByEmergency(emergencyId) {
        return readQuery(self.firestore.collection('trackingTokens').where('emergencyId', '==', emergencyId));
      },

      async getContactVerification(verificationId) {
        return readDoc(self.firestore.collection('contactVerifications').doc(verificationId), {
          convertTimestamps: false,
        });
      },

      async saveContactVerification(verificationId, data) {
        return stageWrite(self.firestore.collection('contactVerifications').doc(verificationId), data, {
          convertTimestamps: false,
        });
      },

      async listContactVerificationsForOwner(ownerId) {
        return readQuery(
          self.firestore.collection('contactVerifications').where('ownerId', '==', ownerId),
          { convertTimestamps: false },
        );
      },

      async getNotificationTask(taskId) {
        return readDoc(self.firestore.collection('notificationTasks').doc(taskId), {
          convertTimestamps: false,
        });
      },

      async saveNotificationTask(taskId, data) {
        return stageWrite(self.firestore.collection('notificationTasks').doc(taskId), data, {
          convertTimestamps: false,
        });
      },

      async listNotificationTasksByEmergency(emergencyId) {
        return readQuery(
          self.firestore.collection('notificationTasks').where('emergencyId', '==', emergencyId),
          { convertTimestamps: false },
        );
      },

      async listAllNotificationTasks() {
        return readQuery(self.firestore.collection('notificationTasks'), { convertTimestamps: false });
      },

      async findNotificationTaskByProviderMessageId(providerMessageId) {
        if (!providerMessageId) return null;
        const docs = await readQuery(
          self.firestore
            .collection('notificationTasks')
            .where('providerMessageId', '==', providerMessageId)
            .limit(1),
          { convertTimestamps: false },
        );
        return docs.length ? docs[0] : null;
      },

      async getWebhookEvent(dedupId) {
        return readDoc(self.firestore.collection('webhookEvents').doc(dedupId), {
          convertTimestamps: false,
        });
      },

      async saveWebhookEvent(dedupId, data) {
        return stageWrite(self.firestore.collection('webhookEvents').doc(dedupId), data, {
          convertTimestamps: false,
        });
      },

      async saveAuditEvent(auditId, data) {
        return stageWrite(self.firestore.collection('auditEvents').doc(auditId), data, {
          convertTimestamps: false,
        });
      },

      async listAuditEventsByEmergency(emergencyId) {
        return readQuery(
          self.firestore.collection('auditEvents').where('emergencyId', '==', emergencyId),
          { convertTimestamps: false },
        );
      },

      async getTrackingSessionRtdb(emergencyId) {
        if (rtdbOverlay.has(emergencyId)) {
          return rtdbOverlay.get(emergencyId);
        }
        return self.getTrackingSessionRtdb(emergencyId);
      },

      async saveTrackingSessionRtdb(emergencyId, data) {
        rtdbOverlay.set(emergencyId, data);
        deferredRtdbOps.push(() => self.saveTrackingSessionRtdb(emergencyId, data));
        return data;
      },

      async patchTrackingSessionRtdb(emergencyId, patchFn) {
        const current = rtdbOverlay.has(emergencyId)
          ? rtdbOverlay.get(emergencyId) || {}
          : (await self.getTrackingSessionRtdb(emergencyId)) || {};
        const next = patchFn(current);
        rtdbOverlay.set(emergencyId, next);
        deferredRtdbOps.push(() => self.patchTrackingSessionRtdb(emergencyId, patchFn));
        return next;
      },

      async purgeTrackingCoordinatesRtdb(emergencyId) {
        if (rtdbOverlay.has(emergencyId)) {
          const prev = rtdbOverlay.get(emergencyId) || {};
          const { current: _c, samples: _s, ...rest } = prev;
          rtdbOverlay.set(emergencyId, rest);
        }
        deferredRtdbOps.push(() => self.purgeTrackingCoordinatesRtdb(emergencyId));
        return true;
      },
    };

    return txProxy;
  }

  async getUser(uid) {
    const snap = await this.firestore.collection('users').doc(uid).get();
    return snap.exists ? fromFirestoreTimestamps(snap.data()) : null;
  }

  async saveUser(uid, data) {
    await this.firestore.collection('users').doc(uid).set(toFirestoreTimestamps(data, this.Timestamp), { merge: true });
    return data;
  }

  async getContact(uid, contactId) {
    const snap = await this.firestore.collection('users').doc(uid).collection('contacts').doc(contactId).get();
    return snap.exists ? fromFirestoreTimestamps(snap.data()) : null;
  }

  async saveContact(uid, contactId, data) {
    await this.firestore
      .collection('users')
      .doc(uid)
      .collection('contacts')
      .doc(contactId)
      .set(toFirestoreTimestamps(data, this.Timestamp), { merge: true });
    return data;
  }

  async listContacts(uid) {
    const snap = await this.firestore.collection('users').doc(uid).collection('contacts').get();
    return snap.docs.map((d) => fromFirestoreTimestamps(d.data()));
  }

  async getDevice(deviceId) {
    const snap = await this.firestore.collection('devices').doc(deviceId).get();
    return snap.exists ? fromFirestoreTimestamps(snap.data()) : null;
  }

  async saveDevice(deviceId, data) {
    await this.firestore.collection('devices').doc(deviceId).set(toFirestoreTimestamps(data, this.Timestamp), { merge: true });
    return data;
  }

  async getSosEvent(eventId) {
    const snap = await this.firestore.collection('sosEvents').doc(eventId).get();
    return snap.exists ? fromFirestoreTimestamps(snap.data()) : null;
  }

  async saveSosEvent(eventId, data) {
    await this.firestore.collection('sosEvents').doc(eventId).set(toFirestoreTimestamps(data, this.Timestamp), { merge: true });
    return data;
  }

  async getLastDeviceSequence(deviceId) {
    const snap = await this.firestore
      .collection('sosEvents')
      .where('deviceId', '==', deviceId)
      .orderBy('deviceSequence', 'desc')
      .limit(1)
      .get();
    if (snap.empty) return null;
    const val = snap.docs[0].data().deviceSequence;
    return typeof val === 'number' ? val : null;
  }

  async getEmergencySession(emergencyId) {
    const snap = await this.firestore.collection('emergencySessions').doc(emergencyId).get();
    return snap.exists ? fromFirestoreTimestamps(snap.data()) : null;
  }

  async saveEmergencySession(emergencyId, data) {
    await this.firestore
      .collection('emergencySessions')
      .doc(emergencyId)
      .set(toFirestoreTimestamps(data, this.Timestamp), { merge: true });
    return data;
  }

  async listExpiredActiveSessions(nowMs) {
    const snap = await this.firestore
      .collection('emergencySessions')
      .where('sessionState', 'in', ACTIVE_SESSION_STATES)
      .get();
    return snap.docs
      .map((d) => fromFirestoreTimestamps(d.data()))
      .filter((s) => !s.endedAtMs && typeof s.expiresAtMs === 'number' && s.expiresAtMs <= nowMs);
  }

  async listSessionsDueForPurge(nowMs) {
    const snap = await this.firestore
      .collection('emergencySessions')
      .where('sessionState', 'in', ['CLOSED', 'EXPIRED'])
      .get();
    return snap.docs
      .map((d) => fromFirestoreTimestamps(d.data()))
      .filter(
        (s) =>
          typeof s.coordinateRetentionUntilMs === 'number' &&
          s.coordinateRetentionUntilMs <= nowMs &&
          !s.coordinatesPurgedAtMs,
      );
  }

  async getTrackingToken(tokenHash) {
    const snap = await this.firestore.collection('trackingTokens').doc(tokenHash).get();
    return snap.exists ? fromFirestoreTimestamps(snap.data()) : null;
  }

  async saveTrackingToken(tokenHash, data) {
    await this.firestore.collection('trackingTokens').doc(tokenHash).set(toFirestoreTimestamps(data, this.Timestamp), { merge: true });
    return data;
  }

  async listTrackingTokensByEmergency(emergencyId) {
    const snap = await this.firestore.collection('trackingTokens').where('emergencyId', '==', emergencyId).get();
    return snap.docs.map((d) => fromFirestoreTimestamps(d.data()));
  }

  async getContactVerification(verificationId) {
    const snap = await this.firestore.collection('contactVerifications').doc(verificationId).get();
    return snap.exists ? snap.data() : null;
  }

  async saveContactVerification(verificationId, data) {
    await this.firestore.collection('contactVerifications').doc(verificationId).set(data, { merge: true });
    return data;
  }

  async listContactVerificationsForOwner(ownerId) {
    const snap = await this.firestore
      .collection('contactVerifications')
      .where('ownerId', '==', ownerId)
      .get();
    return snap.docs.map((d) => d.data());
  }

  async getNotificationTask(taskId) {
    const snap = await this.firestore.collection('notificationTasks').doc(taskId).get();
    return snap.exists ? snap.data() : null;
  }

  async saveNotificationTask(taskId, data) {
    await this.firestore.collection('notificationTasks').doc(taskId).set(data, { merge: true });
    return data;
  }

  async listNotificationTasksByEmergency(emergencyId) {
    const snap = await this.firestore
      .collection('notificationTasks')
      .where('emergencyId', '==', emergencyId)
      .get();
    return snap.docs.map((d) => d.data());
  }

  async listAllNotificationTasks() {
    const snap = await this.firestore.collection('notificationTasks').get();
    return snap.docs.map((d) => d.data());
  }

  async findNotificationTaskByProviderMessageId(providerMessageId) {
    if (!providerMessageId) return null;
    const snap = await this.firestore
      .collection('notificationTasks')
      .where('providerMessageId', '==', providerMessageId)
      .limit(1)
      .get();
    return snap.empty ? null : snap.docs[0].data();
  }

  async getWebhookEvent(dedupId) {
    const snap = await this.firestore.collection('webhookEvents').doc(dedupId).get();
    return snap.exists ? snap.data() : null;
  }

  async saveWebhookEvent(dedupId, data) {
    await this.firestore.collection('webhookEvents').doc(dedupId).set(data, { merge: true });
    return data;
  }

  async saveAuditEvent(auditId, data) {
    await this.firestore.collection('auditEvents').doc(auditId).set(data, { merge: true });
    return data;
  }

  async listAuditEventsByEmergency(emergencyId) {
    const snap = await this.firestore.collection('auditEvents').where('emergencyId', '==', emergencyId).get();
    return snap.docs.map((d) => d.data());
  }

  async getTrackingSessionRtdb(emergencyId) {
    const snap = await this.database.ref(`trackingSessions/${emergencyId}`).get();
    return snap.exists() ? snap.val() : null;
  }

  async saveTrackingSessionRtdb(emergencyId, data) {
    await this.database.ref(`trackingSessions/${emergencyId}`).set(data);
    return data;
  }

  async patchTrackingSessionRtdb(emergencyId, patchFn) {
    const sessionRef = this.database.ref(`trackingSessions/${emergencyId}`);
    if (typeof sessionRef.transaction === 'function') {
      const txResult = await sessionRef.transaction((current) => patchFn(current || {}));
      return txResult?.snapshot?.val?.() ?? null;
    }
    const current = (await this.getTrackingSessionRtdb(emergencyId)) || {};
    const next = patchFn(current);
    await sessionRef.update(next);
    return next;
  }

  async purgeTrackingCoordinatesRtdb(emergencyId) {
    await this.database.ref(`trackingSessions/${emergencyId}/current`).remove();
    await this.database.ref(`trackingSessions/${emergencyId}/samples`).remove();
    return true;
  }
}
