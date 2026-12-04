import fs from 'node:fs';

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

export async function createFirebaseAdminRuntime(config) {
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
      projectId: config.firebaseProjectId,
      databaseURL: config.firebaseDatabaseUrl,
    };
    if (config.firebaseServiceAccountPath) {
      const rawJson = fs.readFileSync(config.firebaseServiceAccountPath, 'utf8');
      options.credential = adminModule.cert(JSON.parse(rawJson));
    } else if (process.env.GOOGLE_APPLICATION_CREDENTIALS) {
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
 */
export class FirebaseAdminBackendStorage {
  constructor({ firestore, database, Timestamp = null }) {
    this.firestore = firestore;
    this.database = database;
    this.Timestamp = Timestamp;
    this._txChain = Promise.resolve();
  }

  async runTransaction(fn) {
    const runExclusive = async () => {
      const txProxy = Object.create(this);
      txProxy.runTransaction = async (innerFn) => innerFn(txProxy);
      return fn(txProxy);
    };
    const next = this._txChain.then(runExclusive, runExclusive);
    this._txChain = next.catch(() => {});
    return next;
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
    const current = (await this.getTrackingSessionRtdb(emergencyId)) || {};
    const next = patchFn(current);
    await this.database.ref(`trackingSessions/${emergencyId}`).update(next);
    return next;
  }

  async purgeTrackingCoordinatesRtdb(emergencyId) {
    await this.database.ref(`trackingSessions/${emergencyId}/current`).remove();
    await this.database.ref(`trackingSessions/${emergencyId}/samples`).remove();
    return true;
  }
}
