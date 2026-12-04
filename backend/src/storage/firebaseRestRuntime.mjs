import { Buffer } from 'node:buffer';

const FIREBASE_TOKEN_ISSUER = 'https://securetoken.google.com/';
const FIREBASE_CUSTOM_TOKEN_AUDIENCE = 'https://identitytoolkit.googleapis.com/google.identity.identitytoolkit.v1.IdentityToolkit';
const GOOGLE_TOKEN_ENDPOINT = 'https://oauth2.googleapis.com/token';
const SECURETOKEN_JWKS_URL = 'https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com';

let cachedGoogleAccessToken = null;
let cachedSecureTokenKeys = null;

function base64UrlEncode(value) {
  return Buffer.from(value).toString('base64url');
}

function base64UrlDecode(value) {
  return Buffer.from(String(value || ''), 'base64url');
}

function pemToDer(pem) {
  const clean = String(pem || '').replace(/-----BEGIN PRIVATE KEY-----|-----END PRIVATE KEY-----|\s/g, '');
  if (!clean) throw new Error('Chave privada da conta de serviço ausente');
  return Buffer.from(clean, 'base64');
}

function decodeJwtPart(part) {
  return JSON.parse(base64UrlDecode(part).toString('utf8'));
}

function encodeJwtPart(value) {
  return base64UrlEncode(JSON.stringify(value));
}

class RestTimestamp {
  constructor(milliseconds) {
    this.milliseconds = Number(milliseconds);
  }

  static fromMillis(milliseconds) {
    return new RestTimestamp(milliseconds);
  }

  toMillis() {
    return this.milliseconds;
  }
}

function encodeFirestoreValue(value) {
  if (value === null || value === undefined) return { nullValue: 'NULL_VALUE' };
  if (value instanceof RestTimestamp || value instanceof Date) {
    const ms = value instanceof Date ? value.getTime() : value.toMillis();
    return { timestampValue: new Date(ms).toISOString() };
  }
  if (typeof value === 'string') return { stringValue: value };
  if (typeof value === 'boolean') return { booleanValue: value };
  if (typeof value === 'number') {
    if (!Number.isFinite(value)) throw new Error('Valor numérico inválido para Firestore');
    return Number.isInteger(value)
      ? { integerValue: String(value) }
      : { doubleValue: value };
  }
  if (Array.isArray(value)) {
    return { arrayValue: { values: value.map(encodeFirestoreValue) } };
  }
  if (typeof value === 'object') {
    const fields = {};
    for (const [key, item] of Object.entries(value)) {
      if (item !== undefined) fields[key] = encodeFirestoreValue(item);
    }
    return { mapValue: { fields } };
  }
  throw new Error('Tipo de dado não suportado pelo adaptador Firestore REST');
}

function decodeFirestoreValue(value) {
  if (!value || typeof value !== 'object') return null;
  if ('nullValue' in value) return null;
  if ('stringValue' in value) return value.stringValue;
  if ('booleanValue' in value) return value.booleanValue;
  if ('integerValue' in value) return Number(value.integerValue);
  if ('doubleValue' in value) return Number(value.doubleValue);
  if ('timestampValue' in value) return new RestTimestamp(Date.parse(value.timestampValue));
  if ('arrayValue' in value) return (value.arrayValue?.values || []).map(decodeFirestoreValue);
  if ('mapValue' in value) return decodeFirestoreFields(value.mapValue?.fields || {});
  if ('bytesValue' in value) return value.bytesValue;
  if ('referenceValue' in value) return value.referenceValue;
  if ('geoPointValue' in value) return value.geoPointValue;
  return null;
}

function decodeFirestoreFields(fields = {}) {
  const result = {};
  for (const [key, value] of Object.entries(fields || {})) {
    result[key] = decodeFirestoreValue(value);
  }
  return result;
}

function makeDocumentName(projectId, path) {
  return 'projects/' + projectId + '/databases/(default)/documents/' + path;
}

function normalizePath(path) {
  return String(path || '').split('/').filter(Boolean).join('/');
}

function collectUpdateFieldPaths(value, prefix = '') {
  if (
    value &&
    typeof value === 'object' &&
    !Array.isArray(value) &&
    !(value instanceof RestTimestamp) &&
    !(value instanceof Date)
  ) {
    const entries = Object.entries(value).filter(([, item]) => item !== undefined);
    if (entries.length === 0 && prefix) return [prefix];
    return entries.flatMap(([key, item]) => collectUpdateFieldPaths(item, prefix ? prefix + '.' + key : key));
  }
  return prefix ? [prefix] : [];
}

function queryParentAndCollection(projectId, path) {
  const segments = normalizePath(path).split('/');
  const collectionId = segments.pop();
  const parentPath = segments.length
    ? makeDocumentName(projectId, segments.join('/'))
    : 'projects/' + projectId + '/databases/(default)/documents';
  return { parentPath, collectionId };
}

function makeQueryValue(value) {
  return encodeFirestoreValue(value);
}

class RestDocumentSnapshot {
  constructor(ref, raw) {
    this.ref = ref;
    this._raw = raw;
    this.exists = Boolean(raw && raw.fields);
  }

  data() {
    return this.exists ? decodeFirestoreFields(this._raw.fields) : undefined;
  }
}

class RestQuerySnapshot {
  constructor(docs) {
    this.docs = docs;
    this.empty = docs.length === 0;
    this.size = docs.length;
  }
}

class RestDocumentReference {
  constructor(firestore, path) {
    this.firestore = firestore;
    this.path = normalizePath(path);
    this.id = this.path.split('/').pop();
  }

  collection(name) {
    return new RestCollectionReference(this.firestore, this.path + '/' + name);
  }

  async get(options = {}) {
    const raw = await this.firestore._getDocument(this.path, options.transaction);
    return new RestDocumentSnapshot(this, raw);
  }

  async set(data, options = {}) {
    return this.firestore._setDocument(this.path, data, options);
  }
}

class RestQuery {
  constructor(firestore, collectionPath, filters = [], ordering = [], maxResults = null) {
    this.firestore = firestore;
    this.collectionPath = normalizePath(collectionPath);
    this.filters = filters;
    this.ordering = ordering;
    this.maxResults = maxResults;
  }

  where(field, operator, value) {
    return new RestQuery(this.firestore, this.collectionPath, [
      ...this.filters,
      { field, operator, value },
    ], this.ordering, this.maxResults);
  }

  orderBy(field, direction = 'asc') {
    return new RestQuery(this.firestore, this.collectionPath, this.filters, [
      ...this.ordering,
      { field, direction },
    ], this.maxResults);
  }

  limit(count) {
    return new RestQuery(this.firestore, this.collectionPath, this.filters, this.ordering, count);
  }

  async get(options = {}) {
    return this.firestore._runQuery(this, options.transaction);
  }
}

class RestCollectionReference extends RestQuery {
  doc(id) {
    return new RestDocumentReference(this.firestore, this.collectionPath + '/' + String(id));
  }
}

class RestFirestoreFacade {
  constructor({ projectId, getAccessToken, fetchImpl = fetch }) {
    this.projectId = projectId;
    this.getAccessToken = getAccessToken;
    this.fetchImpl = fetchImpl;
    this.apiRoot = 'https://firestore.googleapis.com/v1/projects/' + projectId + '/databases/(default)/documents';
  }

  collection(path) {
    return new RestCollectionReference(this, path);
  }

  async _request(url, init = {}) {
    const accessToken = await this.getAccessToken();
    const response = await this.fetchImpl(url, {
      ...init,
      headers: {
        Authorization: 'Bearer ' + accessToken,
        'Content-Type': 'application/json',
        ...(init.headers || {}),
      },
    });
    const raw = await response.text();
    let payload = null;
    try { payload = raw ? JSON.parse(raw) : null; } catch (_) { payload = null; }
    if (!response.ok) {
      if (response.status === 404) return { notFound: true, payload };
      const reason = payload?.error?.status || payload?.error?.message || ('HTTP_' + response.status);
      const error = new Error('Firebase Firestore REST falhou: ' + String(reason).slice(0, 160));
      error.httpStatus = response.status;
      error.firebaseStatus = payload?.error?.status || null;
      throw error;
    }
    return payload;
  }

  async _getDocument(path, transaction = null) {
    const url = this.apiRoot + '/' + normalizePath(path) +
      (transaction ? '?transaction=' + encodeURIComponent(transaction) : '');
    const result = await this._request(url);
    return result?.notFound ? null : result;
  }

  async _setDocument(path, data, options = {}) {
    const ref = new RestDocumentReference(this, path);
    const write = { path: ref.path, data };
    if (options.transactionContext) {
      options.transactionContext.writes.push(write);
      return data;
    }
    await this._commitWrites([write], null);
    return data;
  }

  async _runQuery(query, transaction = null) {
    const { parentPath, collectionId } = queryParentAndCollection(this.projectId, query.collectionPath);
    const structuredQuery = {
      from: [{ collectionId }],
    };

    if (query.filters.length === 1) {
      const filter = query.filters[0];
      structuredQuery.where = {
        fieldFilter: {
          field: { fieldPath: filter.field },
          op: filter.operator === 'in' ? 'IN' : 'EQUAL',
          value: makeQueryValue(filter.value),
        },
      };
    } else if (query.filters.length > 1) {
      structuredQuery.where = {
        compositeFilter: {
          op: 'AND',
          filters: query.filters.map((filter) => ({
            fieldFilter: {
              field: { fieldPath: filter.field },
              op: filter.operator === 'in' ? 'IN' : 'EQUAL',
              value: makeQueryValue(filter.value),
            },
          })),
        },
      };
    }

    if (query.ordering.length) {
      structuredQuery.orderBy = query.ordering.map((item) => ({
        field: { fieldPath: item.field },
        direction: String(item.direction).toLowerCase() === 'desc' ? 'DESCENDING' : 'ASCENDING',
      }));
    }
    if (query.maxResults !== null) structuredQuery.limit = query.maxResults;

    const body = { structuredQuery };
    if (transaction) body.transaction = transaction;
    const queryUrl = 'https://firestore.googleapis.com/v1/' + parentPath + ':runQuery';
    const result = await this._request(queryUrl, {
      method: 'POST',
      body: JSON.stringify(body),
    });
    const docs = (Array.isArray(result) ? result : [])
      .filter((item) => item && item.document)
      .map((item) => {
        const path = item.document.name.split('/documents/')[1];
        return new RestDocumentSnapshot(new RestDocumentReference(this, path), item.document);
      });
    return new RestQuerySnapshot(docs);
  }

  async _commitWrites(writes, transaction) {
    const payload = {
      writes: writes.map((write) => {
        const fields = {};
        for (const [key, value] of Object.entries(write.data || {})) {
          if (value !== undefined) fields[key] = encodeFirestoreValue(value);
        }
        return {
          update: {
            name: makeDocumentName(this.projectId, write.path),
            fields,
          },
          updateMask: { fieldPaths: collectUpdateFieldPaths(write.data || {}) },
        };
      }),
    };
    if (transaction) payload.transaction = transaction;
    await this._request(this.apiRoot + ':commit', {
      method: 'POST',
      body: JSON.stringify(payload),
    });
  }

  async runTransaction(callback) {
    const maxAttempts = 5;
    for (let attempt = 0; attempt < maxAttempts; attempt += 1) {
      let transaction = null;
      try {
        const started = await this._request(this.apiRoot + ':beginTransaction', {
          method: 'POST',
          body: JSON.stringify({ options: { readWrite: {} } }),
        });
        transaction = started.transaction;
        if (!transaction) throw new Error('Firebase não retornou identificador de transação Firestore');

        const context = { transaction, writes: [] };
        const tx = {
          get: async (reference) => {
            if (reference instanceof RestQuery) {
              return this._runQuery(reference, transaction);
            }
            const raw = await this._getDocument(reference.path, transaction);
            return new RestDocumentSnapshot(reference, raw);
          },
          set: (reference, data) => {
            context.writes.push({ path: reference.path, data });
          },
        };

        const result = await callback(tx);
        if (context.writes.length > 0) {
          await this._commitWrites(context.writes, transaction);
        } else {
          await this._request(this.apiRoot + ':rollback', {
            method: 'POST',
            body: JSON.stringify({ transaction }),
          });
        }
        return result;
      } catch (error) {
        if (transaction) {
          try {
            await this._request(this.apiRoot + ':rollback', {
              method: 'POST',
              body: JSON.stringify({ transaction }),
            });
          } catch (_) {
            // O servidor Firestore encerra transações abandonadas após o prazo interno.
          }
        }
        const retryable = error?.httpStatus === 409 || error?.firebaseStatus === 'ABORTED';
        if (retryable && attempt + 1 < maxAttempts) continue;
        throw error;
      }
    }
    throw new Error('Não foi possível concluir a transação Firestore após várias tentativas');
  }
}

class RestRtdbReference {
  constructor(database, path) {
    this.database = database;
    this.path = normalizePath(path);
  }

  async get() {
    const result = await this.database._request(this.path, { method: 'GET' });
    const data = result.payload;
    return {
      exists: () => data !== null && data !== undefined,
      val: () => data,
    };
  }

  async set(data) {
    await this.database._request(this.path, { method: 'PUT', body: JSON.stringify(data) });
    return data;
  }

  async update(patch) {
    await this.database._request(this.path, { method: 'PATCH', body: JSON.stringify(patch) });
    return patch;
  }

  async remove() {
    await this.database._request(this.path, { method: 'DELETE' });
    return null;
  }

  async transaction(updateFn) {
    for (let attempt = 0; attempt < 6; attempt += 1) {
      const current = await this.database._request(this.path, { method: 'GET', withEtag: true });
      const next = updateFn(current.payload);
      if (next === undefined) return { committed: false, snapshot: { val: () => current.payload } };
      const saved = await this.database._request(this.path, {
        method: 'PUT',
        body: JSON.stringify(next),
        ifMatch: current.etag || 'null_etag',
        allowPreconditionFailure: true,
      });
      if (saved.preconditionFailed) continue;
      return { committed: true, snapshot: { val: () => next } };
    }
    throw new Error('Conflito concorrente no Realtime Database; tente novamente');
  }
}

class RestRealtimeDatabaseFacade {
  constructor({ databaseUrl, getAccessToken, fetchImpl = fetch }) {
    this.databaseUrl = String(databaseUrl || '').replace(/\/+$/, '');
    this.getAccessToken = getAccessToken;
    this.fetchImpl = fetchImpl;
  }

  ref(path) {
    return new RestRtdbReference(this, path);
  }

  async _request(path, options = {}) {
    const accessToken = await this.getAccessToken();
    const encodedPath = normalizePath(path).split('/').map(encodeURIComponent).join('/');
    const response = await this.fetchImpl(this.databaseUrl + '/' + encodedPath + '.json', {
      method: options.method || 'GET',
      headers: {
        Authorization: 'Bearer ' + accessToken,
        ...(options.withEtag ? { 'X-Firebase-ETag': 'true' } : {}),
        ...(options.ifMatch ? { 'if-match': options.ifMatch } : {}),
        ...(options.body !== undefined ? { 'Content-Type': 'application/json' } : {}),
      },
      body: options.body,
    });
    const raw = await response.text();
    let payload = null;
    try { payload = raw ? JSON.parse(raw) : null; } catch (_) { payload = raw; }
    if (response.status === 412 && options.allowPreconditionFailure) {
      return { preconditionFailed: true, payload: null, etag: null };
    }
    if (!response.ok) {
      throw new Error('Firebase Realtime Database REST falhou: HTTP_' + response.status);
    }
    return {
      payload,
      etag: response.headers.get('ETag'),
    };
  }
}

export async function createFirebaseRestRuntime({
  serviceAccountJson,
  projectId,
  databaseUrl,
  fetchImpl = fetch,
}) {
  if (!serviceAccountJson) {
    throw new Error('FIREBASE_SERVICE_ACCOUNT_JSON é obrigatório no Cloudflare Worker');
  }
  const account = typeof serviceAccountJson === 'string'
    ? JSON.parse(serviceAccountJson)
    : serviceAccountJson;

  const resolvedProjectId = String(projectId || account.project_id || '').trim();
  if (!resolvedProjectId || !account.client_email || !account.private_key) {
    throw new Error('Conta de serviço Firebase incompleta (project_id, client_email e private_key)');
  }
  if (account.project_id && account.project_id !== resolvedProjectId) {
    throw new Error('FIREBASE_PROJECT_ID não corresponde ao project_id da conta de serviço');
  }
  const resolvedDatabaseUrl = String(databaseUrl || '').trim().replace(/\/+$/, '');
  if (!resolvedDatabaseUrl.startsWith('https://')) {
    throw new Error('FIREBASE_DATABASE_URL HTTPS é obrigatório');
  }

  const signingKey = await crypto.subtle.importKey(
    'pkcs8',
    pemToDer(account.private_key),
    { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' },
    false,
    ['sign'],
  );

  async function signJwt(payload, header = { alg: 'RS256', typ: 'JWT' }) {
    const unsigned = encodeJwtPart(header) + '.' + encodeJwtPart(payload);
    const signature = await crypto.subtle.sign(
      'RSASSA-PKCS1-v1_5',
      signingKey,
      new TextEncoder().encode(unsigned),
    );
    return unsigned + '.' + base64UrlEncode(new Uint8Array(signature));
  }

  async function getAccessToken() {
    const nowSec = Math.floor(Date.now() / 1000);
    if (cachedGoogleAccessToken && cachedGoogleAccessToken.expiresAt > nowSec + 60) {
      return cachedGoogleAccessToken.value;
    }
    const assertion = await signJwt({
      iss: account.client_email,
      scope: [
        'https://www.googleapis.com/auth/datastore',
        'https://www.googleapis.com/auth/firebase.database',
        'https://www.googleapis.com/auth/identitytoolkit',
        'https://www.googleapis.com/auth/userinfo.email',
      ].join(' '),
      aud: GOOGLE_TOKEN_ENDPOINT,
      iat: nowSec,
      exp: nowSec + 3600,
    });
    const response = await fetchImpl(GOOGLE_TOKEN_ENDPOINT, {
      method: 'POST',
      headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
      body: new URLSearchParams({
        grant_type: 'urn:ietf:params:oauth:grant-type:jwt-bearer',
        assertion,
      }),
    });
    const tokenPayload = await response.json().catch(() => ({}));
    if (!response.ok || !tokenPayload.access_token) {
      throw new Error('Não foi possível obter credencial OAuth do Firebase');
    }
    cachedGoogleAccessToken = {
      value: tokenPayload.access_token,
      expiresAt: nowSec + Number(tokenPayload.expires_in || 3600),
    };
    return cachedGoogleAccessToken.value;
  }

  async function getSecureTokenJwks() {
    if (cachedSecureTokenKeys && cachedSecureTokenKeys.expiresAt > Date.now()) {
      return cachedSecureTokenKeys.keys;
    }
    const response = await fetchImpl(SECURETOKEN_JWKS_URL);
    const keys = await response.json();
    if (!response.ok || !Array.isArray(keys.keys)) {
      throw new Error('Não foi possível obter as chaves públicas do Firebase Auth');
    }
    const cacheControl = response.headers.get('Cache-Control') || '';
    const maxAge = Number((cacheControl.match(/max-age=(\d+)/) || [])[1] || 3600);
    cachedSecureTokenKeys = { keys: keys.keys, expiresAt: Date.now() + maxAge * 1000 };
    return keys.keys;
  }

  async function verifyIdToken(idToken, checkRevoked = true) {
    const parts = String(idToken || '').split('.');
    if (parts.length !== 3) throw new Error('Token Firebase malformado');
    const header = decodeJwtPart(parts[0]);
    const claims = decodeJwtPart(parts[1]);
    const nowSec = Math.floor(Date.now() / 1000);
    if (
      header.alg !== 'RS256' ||
      !header.kid ||
      claims.aud !== resolvedProjectId ||
      claims.iss !== FIREBASE_TOKEN_ISSUER + resolvedProjectId ||
      typeof claims.sub !== 'string' ||
      !claims.sub ||
      claims.sub.length > 128 ||
      !Number.isFinite(claims.exp) ||
      claims.exp <= nowSec ||
      !Number.isFinite(claims.iat) ||
      claims.iat > nowSec + 300 ||
      !Number.isFinite(claims.auth_time) ||
      claims.auth_time > nowSec + 300
    ) {
      throw new Error('Claims do token Firebase inválidas');
    }

    const jwks = await getSecureTokenJwks();
    const jwk = jwks.find((item) => item.kid === header.kid && item.kty === 'RSA');
    if (!jwk) throw new Error('Chave de assinatura do token não encontrada');
    const publicKey = await crypto.subtle.importKey(
      'jwk',
      jwk,
      { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' },
      false,
      ['verify'],
    );
    const verified = await crypto.subtle.verify(
      'RSASSA-PKCS1-v1_5',
      publicKey,
      base64UrlDecode(parts[2]),
      new TextEncoder().encode(parts[0] + '.' + parts[1]),
    );
    if (!verified) throw new Error('Assinatura do token Firebase inválida');

    if (checkRevoked) {
      const accessToken = await getAccessToken();
      const response = await fetchImpl(
        'https://identitytoolkit.googleapis.com/v1/projects/' + resolvedProjectId + '/accounts:lookup',
        {
          method: 'POST',
          headers: {
            Authorization: 'Bearer ' + accessToken,
            'Content-Type': 'application/json',
          },
          body: JSON.stringify({ localId: [claims.sub] }),
        },
      );
      const accountInfo = await response.json().catch(() => ({}));
      const user = accountInfo.users?.[0];
      if (!response.ok || !user || user.localId !== claims.sub || user.disabled === true) {
        throw new Error('Conta Firebase inexistente, desativada ou token inválido');
      }
      const validSince = Number(user.validSince || 0);
      if (validSince > 0 && claims.auth_time < validSince) {
        throw new Error('Token Firebase revogado');
      }
    }
    return {
      ...claims,
      uid: claims.sub,
      firebase: claims.firebase || {},
    };
  }

  async function createCustomToken(uid, additionalClaims = {}) {
    const cleanUid = String(uid || '').trim();
    if (!cleanUid || cleanUid.length > 128) throw new Error('UID inválido para Custom Token Firebase');
    const nowSec = Math.floor(Date.now() / 1000);
    return signJwt({
      iss: account.client_email,
      sub: account.client_email,
      aud: FIREBASE_CUSTOM_TOKEN_AUDIENCE,
      iat: nowSec,
      exp: nowSec + 3600,
      uid: cleanUid,
      claims: additionalClaims || {},
    });
  }

  return {
    auth: { verifyIdToken, createCustomToken },
    firestore: new RestFirestoreFacade({
      projectId: resolvedProjectId,
      getAccessToken,
      fetchImpl,
    }),
    database: new RestRealtimeDatabaseFacade({
      databaseUrl: resolvedDatabaseUrl,
      getAccessToken,
      fetchImpl,
    }),
    Timestamp: RestTimestamp,
    getAccessToken,
  };
}
