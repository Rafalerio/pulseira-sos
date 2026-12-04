import fs from 'node:fs';
import path from 'node:path';
import { DatabaseSync } from 'node:sqlite';

function deepClone(value) {
  if (value === null || value === undefined) return value;
  return JSON.parse(JSON.stringify(value));
}

/**
 * Persistência durável em disco usando `node:sqlite` (nativo no Node.js >= 22.5/24)
 * compatível com o modelo Firestore + RTDB da v1.2, garantindo recuperação real após
 * reinicialização do processo sem depender de memória volátil ou emuladores externos.
 */
export class SqliteBackendStorage {
  constructor(dbFilePath = ':memory:') {
    if (dbFilePath !== ':memory:') {
      fs.mkdirSync(path.dirname(path.resolve(dbFilePath)), { recursive: true });
    }
    this.dbFilePath = dbFilePath;
    this.db = new DatabaseSync(dbFilePath);
    this.db.exec(`
      PRAGMA journal_mode = WAL;
      CREATE TABLE IF NOT EXISTS documents (
        collection_key TEXT NOT NULL,
        doc_id TEXT NOT NULL,
        parent_key TEXT,
        data_json TEXT NOT NULL,
        updated_at INTEGER NOT NULL,
        PRIMARY KEY (collection_key, doc_id)
      );
      CREATE INDEX IF NOT EXISTS idx_documents_parent
        ON documents (collection_key, parent_key);
      CREATE TABLE IF NOT EXISTS rtdb_sessions (
        emergency_id TEXT PRIMARY KEY,
        data_json TEXT NOT NULL,
        updated_at INTEGER NOT NULL
      );
    `);
    this._txChain = Promise.resolve();
  }

  close() {
    this.db.close();
  }

  async runTransaction(fn) {
    const runExclusive = async () => {
      const txProxy = Object.create(this);
      txProxy.runTransaction = async (innerFn) => innerFn(txProxy);
      this.db.exec('BEGIN IMMEDIATE');
      try {
        const result = await fn(txProxy);
        this.db.exec('COMMIT');
        return result;
      } catch (err) {
        try {
          this.db.exec('ROLLBACK');
        } catch (_) {
          // ignora erro de rollback se já revertida
        }
        throw err;
      }
    };

    const next = this._txChain.then(runExclusive, runExclusive);
    this._txChain = next.catch(() => {});
    return next;
  }

  _getDoc(collectionKey, docId) {
    const row = this.db
      .prepare('SELECT data_json FROM documents WHERE collection_key = ? AND doc_id = ?')
      .get(collectionKey, docId);
    return row ? JSON.parse(row.data_json) : null;
  }

  _putDoc(collectionKey, docId, data, parentKey = null) {
    const cloned = deepClone(data);
    this.db
      .prepare(`
        INSERT INTO documents (collection_key, doc_id, parent_key, data_json, updated_at)
        VALUES (?, ?, ?, ?, ?)
        ON CONFLICT(collection_key, doc_id) DO UPDATE SET
          parent_key = excluded.parent_key,
          data_json = excluded.data_json,
          updated_at = excluded.updated_at
      `)
      .run(collectionKey, docId, parentKey, JSON.stringify(cloned), Date.now());
    return deepClone(cloned);
  }

  _listDocs(collectionKey, parentKey = null) {
    const rows =
      parentKey !== null
        ? this.db
            .prepare('SELECT data_json FROM documents WHERE collection_key = ? AND parent_key = ?')
            .all(collectionKey, parentKey)
        : this.db.prepare('SELECT data_json FROM documents WHERE collection_key = ?').all(collectionKey);
    return rows.map((r) => JSON.parse(r.data_json));
  }

  // ---- Users & Contacts ----
  async getUser(uid) {
    return this._getDoc('users', uid);
  }

  async saveUser(uid, data) {
    return this._putDoc('users', uid, data, uid);
  }

  async getContact(uid, contactId) {
    return this._getDoc(`contacts:${uid}`, contactId);
  }

  async saveContact(uid, contactId, data) {
    return this._putDoc(`contacts:${uid}`, contactId, data, uid);
  }

  async listContacts(uid) {
    return this._listDocs(`contacts:${uid}`, uid);
  }

  // ---- Devices ----
  async getDevice(deviceId) {
    return this._getDoc('devices', deviceId);
  }

  async saveDevice(deviceId, data) {
    return this._putDoc('devices', deviceId, data, data.ownerId || null);
  }

  // ---- SOS Events ----
  async getSosEvent(eventId) {
    return this._getDoc('sosEvents', eventId);
  }

  async saveSosEvent(eventId, data) {
    return this._putDoc('sosEvents', eventId, data, data.deviceId || null);
  }

  async getLastDeviceSequence(deviceId) {
    const events = this._listDocs('sosEvents', deviceId);
    let maxSeq = null;
    for (const evt of events) {
      if (typeof evt.deviceSequence === 'number' && (maxSeq === null || evt.deviceSequence > maxSeq)) {
        maxSeq = evt.deviceSequence;
      }
    }
    return maxSeq;
  }

  // ---- Emergency Sessions ----
  async getEmergencySession(emergencyId) {
    return this._getDoc('emergencySessions', emergencyId);
  }

  async saveEmergencySession(emergencyId, data) {
    return this._putDoc('emergencySessions', emergencyId, data, data.ownerId || null);
  }

  async listExpiredActiveSessions(nowMs) {
    const all = this._listDocs('emergencySessions');
    return all.filter(
      (s) =>
        s &&
        !s.endedAtMs &&
        ['CREATED', 'ACTIVE', 'SESSION_CREATED', 'WAITING_LOCATION', 'TRACKING', 'DEGRADED', 'CLOSING'].includes(
          s.sessionState,
        ) &&
        typeof s.expiresAtMs === 'number' &&
        s.expiresAtMs <= nowMs,
    );
  }

  async listSessionsDueForPurge(nowMs) {
    const all = this._listDocs('emergencySessions');
    return all.filter(
      (s) =>
        s &&
        (s.sessionState === 'CLOSED' || s.sessionState === 'EXPIRED') &&
        typeof s.coordinateRetentionUntilMs === 'number' &&
        s.coordinateRetentionUntilMs <= nowMs &&
        !s.coordinatesPurgedAtMs,
    );
  }

  // ---- Tracking Tokens ----
  async getTrackingToken(tokenHash) {
    return this._getDoc('trackingTokens', tokenHash);
  }

  async saveTrackingToken(tokenHash, data) {
    return this._putDoc('trackingTokens', tokenHash, data, data.emergencyId || null);
  }

  async listTrackingTokensByEmergency(emergencyId) {
    return this._listDocs('trackingTokens', emergencyId);
  }

  // ---- Contact Phone Verifications ----
  async getContactVerification(verificationId) {
    return this._getDoc('contactVerifications', verificationId);
  }

  async saveContactVerification(verificationId, data) {
    return this._putDoc('contactVerifications', verificationId, data, data.ownerId || null);
  }

  async listContactVerificationsForOwner(ownerId) {
    return this._listDocs('contactVerifications', ownerId);
  }

  // ---- Persistent Notification Queue Tasks ----
  async getNotificationTask(taskId) {
    return this._getDoc('notificationTasks', taskId);
  }

  async saveNotificationTask(taskId, data) {
    return this._putDoc('notificationTasks', taskId, data, data.emergencyId || null);
  }

  async listNotificationTasksByEmergency(emergencyId) {
    return this._listDocs('notificationTasks', emergencyId);
  }

  async listAllNotificationTasks() {
    return this._listDocs('notificationTasks');
  }

  async findNotificationTaskByProviderMessageId(providerMessageId) {
    if (!providerMessageId) return null;
    const all = this._listDocs('notificationTasks');
    return all.find((task) => task.providerMessageId === providerMessageId) || null;
  }

  // ---- Webhook Events (idempotência e anti-replay) ----
  async getWebhookEvent(dedupId) {
    return this._getDoc('webhookEvents', dedupId);
  }

  async saveWebhookEvent(dedupId, data) {
    return this._putDoc('webhookEvents', dedupId, data, data.providerMessageId || null);
  }

  // ---- Audit Events (sem coordenadas ou segredos) ----
  async saveAuditEvent(auditId, data) {
    return this._putDoc('auditEvents', auditId, data, data.emergencyId || data.ownerId || null);
  }

  async listAuditEventsByEmergency(emergencyId) {
    return this._listDocs('auditEvents', emergencyId);
  }

  // ---- Realtime Database (/trackingSessions/{emergencyId}) ----
  async getTrackingSessionRtdb(emergencyId) {
    const row = this.db
      .prepare('SELECT data_json FROM rtdb_sessions WHERE emergency_id = ?')
      .get(emergencyId);
    return row ? JSON.parse(row.data_json) : null;
  }

  async saveTrackingSessionRtdb(emergencyId, data) {
    const cloned = deepClone(data);
    this.db
      .prepare(`
        INSERT INTO rtdb_sessions (emergency_id, data_json, updated_at)
        VALUES (?, ?, ?)
        ON CONFLICT(emergency_id) DO UPDATE SET
          data_json = excluded.data_json,
          updated_at = excluded.updated_at
      `)
      .run(emergencyId, JSON.stringify(cloned), Date.now());
    return deepClone(cloned);
  }

  async patchTrackingSessionRtdb(emergencyId, patchFn) {
    const current = (await this.getTrackingSessionRtdb(emergencyId)) || {};
    const updated = patchFn(deepClone(current));
    return this.saveTrackingSessionRtdb(emergencyId, updated);
  }

  async purgeTrackingCoordinatesRtdb(emergencyId) {
    const current = await this.getTrackingSessionRtdb(emergencyId);
    if (!current) return false;
    delete current.current;
    delete current.samples;
    await this.saveTrackingSessionRtdb(emergencyId, current);
    return true;
  }
}
