import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { createFirebaseRestRuntime } from '../../backend/src/storage/firebaseRestRuntime.mjs';
import { FirebaseAdminBackendStorage } from '../../backend/src/storage/firebaseAdminStorage.mjs';

function encodePart(value) {
  return Buffer.from(JSON.stringify(value)).toString('base64url');
}

function makeResponse(payload, status = 200, headers = {}) {
  return new Response(payload === null ? null : JSON.stringify(payload), {
    status,
    headers: { 'Content-Type': 'application/json', ...headers },
  });
}

test('Firebase REST runtime validates ID tokens and signs Firebase Custom Tokens', async () => {
  const { privateKey, publicKey } = crypto.generateKeyPairSync('rsa', {
    modulusLength: 2048,
    publicKeyEncoding: { type: 'spki', format: 'pem' },
    privateKeyEncoding: { type: 'pkcs8', format: 'pem' },
  });
  const publicJwk = crypto.createPublicKey(publicKey).export({ format: 'jwk' });
  publicJwk.kid = 'test-key';
  publicJwk.alg = 'RS256';
  publicJwk.use = 'sig';

  const account = {
    project_id: 'pulseira-sos-test',
    client_email: 'worker-test@pulseira-sos-test.iam.gserviceaccount.com',
    private_key: privateKey,
  };

  const nowSec = Math.floor(Date.now() / 1000);
  const idHeader = { alg: 'RS256', typ: 'JWT', kid: 'test-key' };
  const idClaims = {
    aud: account.project_id,
    iss: 'https://securetoken.google.com/' + account.project_id,
    sub: 'user-test-123',
    iat: nowSec,
    exp: nowSec + 3600,
    auth_time: nowSec - 30,
    firebase: { sign_in_provider: 'password' },
    email: 'test@example.com',
  };
  const unsignedIdToken = encodePart(idHeader) + '.' + encodePart(idClaims);
  const idSignature = crypto.sign('RSA-SHA256', Buffer.from(unsignedIdToken), privateKey).toString('base64url');
  const idToken = unsignedIdToken + '.' + idSignature;

  const calls = [];
  const fetchImpl = async (url, init = {}) => {
    const target = String(url);
    calls.push({ url: target, init });

    if (target === 'https://oauth2.googleapis.com/token') {
      return makeResponse({ access_token: 'test-google-access-token', expires_in: 3600 });
    }
    if (target === 'https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com') {
      return makeResponse({ keys: [publicJwk] }, 200, { 'Cache-Control': 'public, max-age=3600' });
    }
    if (target === 'https://identitytoolkit.googleapis.com/v1/projects/pulseira-sos-test/accounts:lookup') {
      assert.deepEqual(JSON.parse(init.body), { localId: ['user-test-123'] });
      assert.equal(new Headers(init.headers).get('Authorization'), 'Bearer test-google-access-token');
      return makeResponse({
        users: [{
          localId: 'user-test-123',
          disabled: false,
          validSince: String(nowSec - 60),
        }],
      });
    }
    if (target.includes('/documents:beginTransaction')) {
      return makeResponse({ transaction: 'transaction-test' });
    }
    if (target.includes('/documents/users/user-test-123:runQuery')) {
      assert.match(target, /^https:\/\/firestore\.googleapis\.com\/v1\//);
      const query = JSON.parse(init.body);
      assert.equal(query.structuredQuery.from[0].collectionId, 'contacts');
      return makeResponse([]);
    }
    if (target.includes('/documents:rollback')) {
      return makeResponse({});
    }
    if (target.includes('/documents:commit')) {
      return makeResponse({ writeResults: [] });
    }
    if (target.endsWith('/documents/users/user-test-123')) {
      return makeResponse({
        name: 'projects/pulseira-sos-test/databases/(default)/documents/users/user-test-123',
        fields: {
          uid: { stringValue: 'user-test-123' },
          displayName: { stringValue: 'Usuário de teste' },
        },
      });
    }
    if (target.includes('pulseira-sos-test-default-rtdb.firebaseio.com')) {
      if (init.method === 'PUT') return makeResponse('ok');
      return makeResponse({ current: { latitude: -23.5, longitude: -46.6 } });
    }
    return makeResponse({ error: { message: 'Unexpected test request: ' + target } }, 500);
  };

  const runtime = await createFirebaseRestRuntime({
    serviceAccountJson: JSON.stringify(account),
    projectId: account.project_id,
    databaseUrl: 'https://pulseira-sos-test-default-rtdb.firebaseio.com',
    fetchImpl,
  });

  const verified = await runtime.auth.verifyIdToken(idToken, true);
  assert.equal(verified.uid, 'user-test-123');
  assert.equal(verified.firebase.sign_in_provider, 'password');

  const customToken = await runtime.auth.createCustomToken('contact-test-456', {
    role: 'tracking_contact',
    emergencyId: 'emergency-test',
  });
  const [customHeaderPart, customClaimsPart, customSignaturePart] = customToken.split('.');
  const customHeader = JSON.parse(Buffer.from(customHeaderPart, 'base64url').toString('utf8'));
  const customClaims = JSON.parse(Buffer.from(customClaimsPart, 'base64url').toString('utf8'));
  assert.equal(customHeader.alg, 'RS256');
  assert.equal(customClaims.uid, 'contact-test-456');
  assert.equal(customClaims.claims.role, 'tracking_contact');
  assert.equal(
    crypto.verify(
      'RSA-SHA256',
      Buffer.from(customHeaderPart + '.' + customClaimsPart),
      publicKey,
      Buffer.from(customSignaturePart, 'base64url'),
    ),
    true,
  );

  const storage = new FirebaseAdminBackendStorage(runtime);
  await storage.runTransaction(async (tx) => {
    await tx.saveUser('user-test-123', {
      uid: 'user-test-123',
      displayName: 'Usuário de teste',
    });
  });
  const user = await storage.getUser('user-test-123');
  assert.equal(user.uid, 'user-test-123');
  assert.equal(user.displayName, 'Usuário de teste');
  const contacts = await storage.runTransaction(async (tx) => tx.listContacts('user-test-123'));
  assert.deepEqual(contacts, []);

  await storage.saveTrackingSessionRtdb('emergency-test', {
    current: { latitude: -23.5, longitude: -46.6 },
  });
  const tracking = await storage.getTrackingSessionRtdb('emergency-test');
  assert.equal(tracking.current.latitude, -23.5);

  assert.ok(calls.some((call) => call.url.includes('/documents:beginTransaction')));
  assert.ok(calls.some((call) => call.url.includes('/documents:commit')));
});
