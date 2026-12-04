import { FirebaseAdminBackendStorage, FirebaseWorkerTimestamp } from "./firebaseRestStorage.mjs";
const FIRESTORE_SCOPE = "https://www.googleapis.com/auth/datastore";
const RTDB_SCOPE = "https://www.googleapis.com/auth/firebase.database";
const CLOUD_SCOPE = "https://www.googleapis.com/auth/cloud-platform";
const OAUTH_TOKEN_URL = "https://oauth2.googleapis.com/token";
const FIREBASE_CERTS_URL = "https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com";

function b64url(input) {
  const bytes = typeof input === "string" ? new TextEncoder().encode(input) : input;
  let binary = "";
  for (let i = 0; i < bytes.length; i += 1) binary += String.fromCharCode(bytes[i]);
  return btoa(binary).replace(/=/g, "").replace(/\+/g, "-").replace(/\//g, "_");
}
function fromB64url(value) {
  const normalized = String(value).replace(/-/g, "+").replace(/_/g, "/");
  const binary = atob(normalized + "=".repeat((4 - normalized.length % 4) % 4));
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i += 1) bytes[i] = binary.charCodeAt(i);
  return bytes;
}
function decodeJwtPart(value) {
  return JSON.parse(new TextDecoder().decode(fromB64url(value)));
}
function encodeValue(value) {
  if (value === null || value === undefined) return { nullValue: null };
  if (typeof value === "boolean") return { booleanValue: value };
  if (typeof value === "string") return { stringValue: value };
  if (typeof value === "number") {
    if (!Number.isFinite(value)) throw new Error("Valor numérico inválido para o Firestore");
    return Number.isInteger(value) ? { integerValue: String(value) } : { doubleValue: value };
  }
  if (value instanceof Date) return { timestampValue: value.toISOString() };
  if (typeof value.toMillis === "function") return { timestampValue: new Date(value.toMillis()).toISOString() };
  if (Array.isArray(value)) return { arrayValue: { values: value.map(encodeValue) } };
  if (typeof value === "object") return { mapValue: { fields: encodeFields(value) } };
  throw new Error("Tipo não suportado pelo adaptador Firestore REST");
}
function encodeFields(value) {
  const fields = {};
  for (const [key, item] of Object.entries(value || {})) {
    if (item !== undefined) fields[key] = encodeValue(item);
  }
  return fields;
}
class RestTimestamp {
  constructor(value) { this.ms = new Date(value).getTime(); }
  toMillis() { return this.ms; }
}
function decodeValue(value) {
  if (!value || typeof value !== "object") return null;
  if ("nullValue" in value) return null;
  if ("booleanValue" in value) return value.booleanValue;
  if ("stringValue" in value) return value.stringValue;
  if ("integerValue" in value) return Number(value.integerValue);
  if ("doubleValue" in value) return Number(value.doubleValue);
  if ("timestampValue" in value) return new RestTimestamp(value.timestampValue);
  if ("arrayValue" in value) return (value.arrayValue.values || []).map(decodeValue);
  if ("mapValue" in value) return decodeFields(value.mapValue.fields || {});
  if ("geoPointValue" in value) return value.geoPointValue;
  if ("referenceValue" in value) return value.referenceValue;
  return null;
}
function decodeFields(fields) {
  const value = {};
  for (const [key, item] of Object.entries(fields || {})) value[key] = decodeValue(item);
  return value;
}
function safePath(path) {
  const parts = String(path).split("/").filter(Boolean);
  if (!parts.length || parts.some((part) => part === "." || part === "..")) throw new Error("Caminho Firestore inválido");
  return parts;
}
function encodedPath(path) {
  return safePath(path).map(encodeURIComponent).join("/");
}
function documentName(projectId, path) {
  return "projects/" + projectId + "/databases/(default)/documents/" + encodedPath(path);
}
function fieldPath(path) {
  return String(path).split(".").map((part) => {
    if (/^[A-Za-z_][A-Za-z0-9_]*$/.test(part)) return part;
    const tick = String.fromCharCode(96);
    return tick + part.replace(/\\/g, "\\\\").split(tick).join("\\" + tick) + tick;
  }).join(".");
}
function flattenFieldPaths(value, prefix) {
  const result = [];
  for (const [key, item] of Object.entries(value || {})) {
    const path = prefix ? prefix + "." + key : key;
    if (item && typeof item === "object" && !Array.isArray(item) &&
        !(item instanceof Date) && typeof item.toMillis !== "function" && Object.keys(item).length) {
      result.push(...flattenFieldPaths(item, path));
    } else result.push(fieldPath(path));
  }
  return result;
}
class DocSnapshot {
  constructor(ref, document) {
    this.ref = ref;
    this.exists = Boolean(document);
    this.value = document ? decodeFields(document.fields || {}) : null;
  }
  data() { return this.value; }
}
class QuerySnapshot {
  constructor(docs) { this.docs = docs; this.empty = docs.length === 0; this.size = docs.length; }
}
class DocumentRef {
  constructor(db, path) { this.db = db; this.path = path; }
  collection(name) { return new CollectionRef(this.db, this.path + "/" + name); }
  get() { return this.db.getDocument(this); }
  set(data, options) { return this.db.writeDocument(this, data, options || {}); }
}
class QueryRef {
  constructor(db, path, filters, orders, count) {
    this.db = db; this.collectionPath = path; this.filters = filters || []; this.orders = orders || []; this.count = count || null;
  }
  where(field, op, value) {
    if (op !== "==" && op !== "in") throw new Error("Operador Firestore não suportado: " + op);
    return new QueryRef(this.db, this.collectionPath, this.filters.concat([{ field, op, value }]), this.orders, this.count);
  }
  orderBy(field, direction) {
    return new QueryRef(this.db, this.collectionPath, this.filters, this.orders.concat([{ field, direction: direction || "asc" }]), this.count);
  }
  limit(count) { return new QueryRef(this.db, this.collectionPath, this.filters, this.orders, Math.max(1, Math.floor(Number(count)))); }
  get() { return this.db.getQuery(this); }
}
class CollectionRef extends QueryRef {
  constructor(db, path) { super(db, path); this.path = path; }
  doc(id) {
    const clean = String(id);
    if (!clean || clean.includes("/")) throw new Error("ID Firestore inválido");
    return new DocumentRef(this.db, this.path + "/" + clean);
  }
}
class FirestoreRestCompat {
  constructor(projectId, accessToken) {
    this.projectId = projectId; this.accessToken = accessToken;
    this.base = "https://firestore.googleapis.com/v1/projects/" + projectId + "/databases/(default)/documents";
  }
  collection(path) { return new CollectionRef(this, path); }
  async request(url, init) {
    const response = await fetch(url, {
      ...(init || {}),
      headers: { Authorization: "Bearer " + await this.accessToken(), ...((init && init.headers) || {}) },
    });
    const raw = await response.text();
    let body = null;
    if (raw) { try { body = JSON.parse(raw); } catch { body = null; } }
    if (!response.ok) {
      const error = new Error((body && body.error && body.error.message) || ("Firestore REST HTTP " + response.status));
      error.status = response.status;
      error.firebaseStatus = body && body.error && body.error.status;
      throw error;
    }
    return body;
  }
  async getDocument(ref, transaction) {
    const url = new URL(this.base + "/" + encodedPath(ref.path));
    if (transaction) url.searchParams.set("transaction", transaction);
    try { return new DocSnapshot(ref, await this.request(url.toString())); }
    catch (error) {
      if (/HTTP 404/.test(error.message)) return new DocSnapshot(ref, null);
      throw error;
    }
  }
  structuredQuery(query) {
    const parts = safePath(query.collectionPath);
    const structured = { from: [{ collectionId: parts[parts.length - 1] }] };
    const filters = query.filters.map((filter) => ({
      fieldFilter: {
        field: { fieldPath: filter.field },
        op: filter.op === "==" ? "EQUAL" : "IN",
        value: encodeValue(filter.value),
      },
    }));
    if (filters.length === 1) structured.where = filters[0];
    if (filters.length > 1) structured.where = { compositeFilter: { op: "AND", filters } };
    if (query.orders.length) structured.orderBy = query.orders.map((entry) => ({
      field: { fieldPath: entry.field },
      direction: String(entry.direction).toLowerCase() === "desc" ? "DESCENDING" : "ASCENDING",
    }));
    if (query.count) structured.limit = query.count;
    return { parent: parts.slice(0, -1), structuredQuery: structured };
  }
  async getQuery(query, transaction) {
    const built = this.structuredQuery(query);
    const parent = built.parent.length ? this.base + "/" + encodedPath(built.parent.join("/")) : this.base;
    const body = { structuredQuery: built.structuredQuery };
    if (transaction) body.transaction = transaction;
    const rows = await this.request(parent + ":runQuery", {
      method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body),
    });
    const docs = (rows || []).filter((row) => row.document).map((row) => {
      const relative = row.document.name.split("/documents/")[1];
      const segments = relative.split("/").map(decodeURIComponent);
      const id = segments[segments.length - 1];
      const ref = new DocumentRef(this, segments.slice(0, -1).join("/") + "/" + id);
      return new DocSnapshot(ref, row.document);
    });
    return new QuerySnapshot(docs);
  }
  makeWrite(ref, data, options) {
    const write = { update: { name: documentName(this.projectId, ref.path), fields: encodeFields(data) } };
    if (!options || options.merge !== false) {
      const mask = flattenFieldPaths(data, "");
      if (mask.length) write.updateMask = { fieldPaths: mask };
    }
    return write;
  }
  async commit(writes, transaction) {
    const body = { writes };
    if (transaction) body.transaction = transaction;
    return this.request(this.base + ":commit", {
      method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body),
    });
  }
  async writeDocument(ref, data, options) {
    await this.commit([this.makeWrite(ref, data, options)]);
    return data;
  }
  async runTransaction(callback) {
    const maxAttempts = 5;
    for (let attempt = 0; attempt < maxAttempts; attempt += 1) {
      const start = await this.request(this.base + ":beginTransaction", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ options: { readWrite: {} } }),
      });
      const transaction = start.transaction;
      const writes = [];
      const tx = {
        get: (ref) => ref instanceof DocumentRef ? this.getDocument(ref, transaction) :
          ref instanceof QueryRef ? this.getQuery(ref, transaction) : Promise.reject(new Error("Referência Firestore inválida")),
        set: (ref, data, options) => writes.push(this.makeWrite(ref, data, options || {})),
      };
      try {
        const result = await callback(tx);
        await this.commit(writes, transaction);
        return result;
      } catch (error) {
        try {
          await this.request(this.base + ":rollback", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ transaction }),
          });
        } catch {
          // A transação pode já ter sido encerrada pelo Firestore.
        }

        const retryable = error?.firebaseStatus === "ABORTED" || error?.status === 409;
        if (!retryable || attempt === maxAttempts - 1) throw error;
        await new Promise((resolve) => setTimeout(resolve, Math.min(40 * (2 ** attempt), 400)));
      }
    }
    throw new Error("Não foi possível concluir a transação Firestore após novas tentativas");
  }
}
class RtdbSnapshot {
  constructor(value) { this.value = value; }
  exists() { return this.value !== null && this.value !== undefined; }
  val() { return this.value; }
}
class RtdbRef {
  constructor(database, path) { this.database = database; this.path = path; }
  async get() { return new RtdbSnapshot(await this.database.read(this.path)); }
  set(value) { return this.database.write(this.path, value); }
  update(value) { return this.database.patch(this.path, value); }
  remove() { return this.database.remove(this.path); }
  transaction(fn) { return this.database.transaction(this.path, fn); }
}
class RtdbRestCompat {
  constructor(databaseUrl, accessToken) { this.url = databaseUrl.replace(/\/+$/, ""); this.accessToken = accessToken; }
  ref(path) {
    const clean = String(path).split("/").filter(Boolean).map((part) => {
      if (part === "." || part === "..") throw new Error("Caminho RTDB inválido");
      return encodeURIComponent(part);
    }).join("/");
    return new RtdbRef(this, clean);
  }
  async request(path, method, body, headers) {
    const response = await fetch(this.url + "/" + path + ".json", {
      method: method || "GET",
      headers: { Authorization: "Bearer " + await this.accessToken(), ...(body === undefined ? {} : { "Content-Type": "application/json" }), ...(headers || {}) },
      ...(body === undefined ? {} : { body: JSON.stringify(body) }),
    });
    const raw = await response.text();
    let result = null;
    if (raw) { try { result = JSON.parse(raw); } catch { result = raw; } }
    if (!response.ok) throw new Error("Realtime Database REST HTTP " + response.status);
    return { result, response };
  }
  async read(path, withEtag) {
    const out = await this.request(path, "GET", undefined, withEtag ? { "X-Firebase-ETag": "true" } : {});
    return withEtag ? { value: out.result, etag: out.response.headers.get("ETag") } : out.result;
  }
  async write(path, value, headers) { return (await this.request(path, "PUT", value, headers)).result; }
  async patch(path, value) { return (await this.request(path, "PATCH", value)).result; }
  async remove(path) { return (await this.request(path, "DELETE")).result; }
  async transaction(path, updateFn) {
    for (let attempt = 0; attempt < 8; attempt += 1) {
      const current = await this.read(path, true);
      const next = updateFn(current.value);
      if (next === undefined) return { committed: false, snapshot: new RtdbSnapshot(current.value) };
      try {
        await this.write(path, next, current.etag ? { "if-match": current.etag } : {});
        return { committed: true, snapshot: new RtdbSnapshot(next) };
      } catch (error) {
        if (!/HTTP 412/.test(error.message) || attempt === 7) throw error;
      }
    }
    throw new Error("Conflito persistente na transação RTDB");
  }
}
class GoogleServiceAccount {
  constructor(json) {
    this.email = String(json.client_email || "").trim();
    this.projectId = String(json.project_id || "").trim();
    const pem = String(json.private_key || "").replace(/-----BEGIN PRIVATE KEY-----|-----END PRIVATE KEY-----|\s/g, "");
    if (!this.email || !this.projectId || !pem) throw new Error("Conta de serviço Firebase incompleta");
    const binary = atob(pem);
    const bytes = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i += 1) bytes[i] = binary.charCodeAt(i);
    this.keyPromise = crypto.subtle.importKey("pkcs8", bytes, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"]);
    this.token = null; this.tokenExpiresAt = 0;
  }
  async signJwt(claims) {
    const key = await this.keyPromise;
    const unsigned = b64url(JSON.stringify({ alg: "RS256", typ: "JWT" })) + "." + b64url(JSON.stringify(claims));
    const signature = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, new TextEncoder().encode(unsigned));
    return unsigned + "." + b64url(new Uint8Array(signature));
  }
  async accessToken() {
    const now = Math.floor(Date.now() / 1000);
    if (this.token && this.tokenExpiresAt - now > 60) return this.token;
    const assertion = await this.signJwt({
      iss: this.email, scope: [FIRESTORE_SCOPE, RTDB_SCOPE, CLOUD_SCOPE, "https://www.googleapis.com/auth/userinfo.email"].join(" "),
      aud: OAUTH_TOKEN_URL, iat: now, exp: now + 3600,
    });
    const response = await fetch(OAUTH_TOKEN_URL, {
      method: "POST", headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({ grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer", assertion }),
    });
    const result = await response.json();
    if (!response.ok || !result.access_token) throw new Error("Falha ao obter credencial OAuth do Google");
    this.token = result.access_token; this.tokenExpiresAt = now + Number(result.expires_in || 3600);
    return this.token;
  }
  async createCustomToken(uid, claims) {
    const now = Math.floor(Date.now() / 1000);
    return this.signJwt({
      iss: this.email, sub: this.email,
      aud: "https://identitytoolkit.googleapis.com/google.identity.identitytoolkit.v1.IdentityToolkit",
      iat: now, exp: now + 3600, uid, claims: claims || {},
    });
  }
}
let firebaseKeys = null;
let firebaseKeysUntil = 0;
async function getFirebaseKeys() {
  if (firebaseKeys && Date.now() < firebaseKeysUntil) return firebaseKeys;
  const response = await fetch(FIREBASE_CERTS_URL);
  if (!response.ok) throw new Error("Falha ao obter certificados do Firebase Auth");
  const keySet = await response.json();
  if (!Array.isArray(keySet.keys)) {
    throw new Error("Resposta JWKS do Firebase Auth está em formato inválido");
  }
  firebaseKeys = Object.fromEntries(
    keySet.keys.filter((key) => key && typeof key.kid === "string").map((key) => [key.kid, key]),
  );
  const cache = response.headers.get("Cache-Control") || "";
  const match = cache.match(/max-age=(\d+)/i);
  firebaseKeysUntil = Date.now() + Math.max(60, match ? Number(match[1]) : 300) * 1000;
  return firebaseKeys;
}
async function verifyIdToken(token, projectId, webApiKey) {
  const parts = String(token || "").split(".");
  if (parts.length !== 3) throw new Error("Token Firebase malformado");
  const header = decodeJwtPart(parts[0]);
  const claims = decodeJwtPart(parts[1]);
  const now = Math.floor(Date.now() / 1000);
  if (header.alg !== "RS256" || !header.kid ||
      claims.aud !== projectId || claims.iss !== "https://securetoken.google.com/" + projectId ||
      typeof claims.sub !== "string" || !claims.sub || claims.sub.length > 128 ||
      !Number.isFinite(claims.exp) || claims.exp <= now ||
      !Number.isFinite(claims.iat) || claims.iat > now + 300 ||
      !Number.isFinite(claims.auth_time) || claims.auth_time > now + 300) {
    throw new Error("Claims do token Firebase inválidas");
  }
  const keys = await getFirebaseKeys();
  if (!keys[header.kid]) throw new Error("Chave de assinatura Firebase desconhecida");
  const key = await crypto.subtle.importKey("jwk", keys[header.kid], { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["verify"]);
  const valid = await crypto.subtle.verify(
    "RSASSA-PKCS1-v1_5", key, fromB64url(parts[2]), new TextEncoder().encode(parts[0] + "." + parts[1]),
  );
  if (!valid) throw new Error("Assinatura do token Firebase inválida");
  if (!webApiKey) throw new Error("FIREBASE_WEB_API_KEY é obrigatório para validar revogação e bloqueio de usuários");
  const lookupResponse = await fetch("https://identitytoolkit.googleapis.com/v1/accounts:lookup?key=" + encodeURIComponent(webApiKey), {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ idToken: token }),
  });
  const lookup = await lookupResponse.json();
  const user = lookup && lookup.users && lookup.users[0];
  if (!lookupResponse.ok || !user || user.localId !== (claims.user_id || claims.sub) || user.disabled === true) {
    throw new Error("Usuário Firebase inválido, inexistente ou desativado");
  }
  if (user.validSince && Number(claims.auth_time || 0) < Number(user.validSince)) {
    throw new Error("Token Firebase revogado");
  }
  return {
    ...claims, uid: claims.user_id || claims.sub, role: claims.role || null,
    email: claims.email || null, firebase: claims.firebase || {},
  };
}

export async function createFirebaseWorkerRuntime(env) {
  let account;
  try { account = JSON.parse(String(env.FIREBASE_SERVICE_ACCOUNT_JSON || "")); }
  catch { throw new Error("FIREBASE_SERVICE_ACCOUNT_JSON não contém JSON válido"); }
  const google = new GoogleServiceAccount(account);
  const projectId = String(env.FIREBASE_PROJECT_ID || account.project_id || "").trim();
  if (!projectId || projectId !== google.projectId) throw new Error("FIREBASE_PROJECT_ID não corresponde à conta de serviço");
  const webApiKey = String(env.FIREBASE_WEB_API_KEY || "").trim();
  if (!webApiKey) throw new Error("FIREBASE_WEB_API_KEY não configurada");
  const databaseUrl = String(env.FIREBASE_DATABASE_URL || ("https://" + projectId + "-default-rtdb.firebaseio.com")).trim();
  if (!databaseUrl.startsWith("https://")) throw new Error("FIREBASE_DATABASE_URL deve utilizar HTTPS");

  const storage = new FirebaseAdminBackendStorage({
    firestore: new FirestoreRestCompat(projectId, () => google.accessToken()),
    database: new RtdbRestCompat(databaseUrl, () => google.accessToken()),
    Timestamp: FirebaseWorkerTimestamp,
  });
  return {
    storage,
    verifyIdToken: (token) => verifyIdToken(token, projectId, webApiKey),
    customTokenSigner: (uid, claims) => google.createCustomToken(uid, claims),
  };
}
