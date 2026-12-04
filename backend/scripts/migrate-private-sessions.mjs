import { pathToFileURL } from 'node:url';
import { loadBackendConfig, sha256Hex } from '../src/config.mjs';
import { createFirebaseAdminRuntime } from '../src/storage/firebaseAdminStorage.mjs';

/**
 * Script administrativo (Execução manual com Admin SDK) para migrar metadados legados
 * de `/privateSessions/{accessToken}` para o contrato normalizado `v1.2` sem exclusão
 * silenciosa de histórico.
 *
 * Uso:
 *   node backend/scripts/migrate-private-sessions.mjs --dry-run
 *   node backend/scripts/migrate-private-sessions.mjs --apply
 *   node backend/scripts/migrate-private-sessions.mjs --apply --purge-expired
 */
export async function migratePrivateSessions({
  firestore,
  database,
  nowMs = Date.now(),
  dryRun = true,
  purgeExpired = false,
}) {
  const snap = await database.ref('privateSessions').get();
  if (!snap.exists()) {
    return { scanned: 0, migrated: 0, purged: 0 };
  }

  const rawMap = snap.val() || {};
  let scanned = 0;
  let migrated = 0;
  let purged = 0;

  for (const [legacyToken, node] of Object.entries(rawMap)) {
    scanned += 1;
    const authMeta = node?.authMeta || {};
    const session = node?.session || {};
    const emergencyId = session.emergencyId || authMeta.emergencyId;
    const ownerId = authMeta.ownerId;
    if (!emergencyId || !ownerId) continue;

    const tokenHash = sha256Hex(legacyToken);
    const endedAtMs = session.endedAt || nowMs;
    const retentionUntilMs =
      session.coordinateRetentionUntil || endedAtMs + 96 * 60 * 60 * 1000;

    if (!dryRun) {
      await firestore.collection('trackingTokens').doc(tokenHash).set(
        {
          tokenHash,
          emergencyId,
          ownerId,
          contactId: 'legacy-private-session',
          status: 'REVOKED',
          migratedFromLegacyPrivateSession: true,
          createdAt: authMeta.createdAt || nowMs,
          expiresAt: session.expiresAt || nowMs,
          revokedAt: endedAtMs,
        },
        { merge: true },
      );

      await firestore.collection('emergencySessions').doc(emergencyId).set(
        {
          emergencyId,
          ownerId,
          eventId: session.eventId || authMeta.eventId || emergencyId,
          deviceId: session.deviceId || authMeta.deviceId || 'UNKNOWN-LEGACY',
          contactId: 'legacy-private-session',
          sessionState: session.status === 'EXPIRED' ? 'EXPIRED' : 'CLOSED',
          phoneLocationState: 'INACTIVE_OUTSIDE_SOS',
          alertState: 'FAILED',
          startedAt: session.startedAt || endedAtMs,
          expiresAt: session.expiresAt || endedAtMs,
          endedAt: endedAtMs,
          coordinateRetentionUntil: retentionUntilMs,
          updatedAt: nowMs,
          migratedFromLegacyPrivateSession: true,
        },
        { merge: true },
      );

      if (purgeExpired && retentionUntilMs <= nowMs) {
        await database.ref(`privateSessions/${legacyToken}/current`).remove();
        await database.ref(`privateSessions/${legacyToken}/samples`).remove();
        purged += 1;
      }
    }
    migrated += 1;
  }

  return { scanned, migrated, purged, dryRun };
}

const isMain = process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href;
if (isMain) {
  const args = new Set(process.argv.slice(2));
  const dryRun = !args.has('--apply');
  const purgeExpired = args.has('--purge-expired');
  const config = loadBackendConfig(process.env);
  const { firestore, database } = await createFirebaseAdminRuntime(config);
  const report = await migratePrivateSessions({
    firestore,
    database,
    dryRun,
    purgeExpired,
  });
  console.log(JSON.stringify(report, null, 2));
}
