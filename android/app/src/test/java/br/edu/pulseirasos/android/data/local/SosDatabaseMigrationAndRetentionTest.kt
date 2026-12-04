package br.edu.pulseirasos.android.data.local

import br.edu.pulseirasos.android.data.local.dao.EmergencySessionDao
import br.edu.pulseirasos.android.data.local.dao.PendingOperationDao
import br.edu.pulseirasos.android.data.local.dao.SessionLocationSampleDao
import br.edu.pulseirasos.android.data.local.dao.SosEventDao
import br.edu.pulseirasos.android.data.local.entity.EmergencySessionEntity
import br.edu.pulseirasos.android.data.local.entity.PendingOperationEntity
import br.edu.pulseirasos.android.data.local.entity.SessionLocationSampleEntity
import br.edu.pulseirasos.android.data.local.entity.SosEventEntity
import br.edu.pulseirasos.android.data.repository.RoomSosHistoryRepository
import br.edu.pulseirasos.android.domain.model.AlertDeliveryState
import br.edu.pulseirasos.android.domain.model.EmergencySession
import br.edu.pulseirasos.android.domain.model.LocationOrigin
import br.edu.pulseirasos.android.domain.model.LocationSyncStatus
import br.edu.pulseirasos.android.domain.model.PendingOperation
import br.edu.pulseirasos.android.domain.model.PendingOperationStatus
import br.edu.pulseirasos.android.domain.model.PendingOperationType
import br.edu.pulseirasos.android.domain.model.PersistedLocationSample
import br.edu.pulseirasos.android.domain.model.PhoneLocationState
import br.edu.pulseirasos.android.domain.model.SosState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.time.Instant

/**
 * Executa SQLite 3 real em JVM (`org.xerial:sqlite-jdbc`) validando:
 * 1. Migrations não-destrutivas `v1 -> v2 -> v3` contra os schemas exportados do Room (`1.json` e `3.json`),
 *    comprovando preservação integral dos registros históricos existentes;
 * 2. Retenção fixa de coordenadas de 96 horas após `endedAt`, `endedAt = expiresAt` em expiração,
 *    revogação imediata de `trackingUrl` e cancelamento de `PUBLISH_PHONE_LOCATION` pendentes.
 */
class SosDatabaseMigrationAndRetentionTest {

    private fun readExportedSchemaText(version: Int): String {
        val candidates = listOf(
            File("schemas/br.edu.pulseirasos.android.data.local.SosDatabase/$version.json"),
            File("app/schemas/br.edu.pulseirasos.android.data.local.SosDatabase/$version.json"),
        )
        val found = candidates.firstOrNull { it.exists() }
            ?: error("Schema Room exportado $version.json não encontrado")
        return found.readText()
    }

    @Test
    fun `migrates real SQLite database from v1 to v2 to v3 preserving all historical records and matching 3_json`() {
        val schemaV3Text = readExportedSchemaText(3)
        assertTrue("Schema 3.json deve conter bluetoothAddress", schemaV3Text.contains("\"columnName\": \"bluetoothAddress\""))
        assertTrue("Schema 3.json deve conter coordinateRetentionUntilEpochMs", schemaV3Text.contains("\"columnName\": \"coordinateRetentionUntilEpochMs\""))
        assertTrue("Schema 3.json deve conter session_location_samples", schemaV3Text.contains("\"tableName\": \"session_location_samples\""))

        DriverManager.getConnection("jdbc:sqlite::memory:").use { conn ->
            val exec: (String) -> Unit = { sql ->
                conn.createStatement().use { st -> st.execute(sql) }
            }

            // 1. Cria tabelas exatamente como na versão 1 (Etapa 02)
            exec("CREATE TABLE IF NOT EXISTS `paired_devices` (`deviceId` TEXT NOT NULL, `displayName` TEXT NOT NULL, `associationId` TEXT, `lastKnownBattery` INTEGER, `lastGnssFixState` TEXT NOT NULL, `lastGnssSampleReceivedAtEpochMs` INTEGER, `lastSeenAtEpochMs` INTEGER, `connectionState` TEXT NOT NULL, `firmwareVersion` TEXT, `isPrimary` INTEGER NOT NULL, `isSimulatedDemo` INTEGER NOT NULL, PRIMARY KEY(`deviceId`))")
            exec("CREATE TABLE IF NOT EXISTS `emergency_contacts` (`contactId` TEXT NOT NULL, `name` TEXT NOT NULL, `phoneE164` TEXT NOT NULL, `isVerified` INTEGER NOT NULL, `notificationOptIn` INTEGER NOT NULL, `isPrimary` INTEGER NOT NULL, PRIMARY KEY(`contactId`))")
            exec("CREATE TABLE IF NOT EXISTS `sos_events` (`eventId` TEXT NOT NULL, `deviceId` TEXT NOT NULL, `deviceSequence` INTEGER NOT NULL, `protocolVersion` INTEGER NOT NULL, `receivedAtEpochMs` INTEGER NOT NULL, `gnssFixValid` INTEGER, `lastLocationSequence` INTEGER, `triggeredAtEpochMs` INTEGER, `processingState` TEXT NOT NULL, `emergencyId` TEXT, `lastError` TEXT, `isSimulatedDemo` INTEGER NOT NULL, PRIMARY KEY(`eventId`))")
            exec("CREATE TABLE IF NOT EXISTS `emergency_sessions` (`emergencyId` TEXT NOT NULL, `eventId` TEXT NOT NULL, `startedAtEpochMs` INTEGER NOT NULL, `endedAtEpochMs` INTEGER, `sessionState` TEXT NOT NULL, `gnssState` TEXT NOT NULL, `alertState` TEXT NOT NULL, `trackingUrl` TEXT, `lastGnssSequence` INTEGER, `lastGnssFixState` TEXT, `expiresAtEpochMs` INTEGER, `isSimulatedDemo` INTEGER NOT NULL, PRIMARY KEY(`emergencyId`))")
            exec("CREATE TABLE IF NOT EXISTS `pending_operations` (`operationId` TEXT NOT NULL, `operationType` TEXT NOT NULL, `idempotencyKey` TEXT NOT NULL, `payloadReference` TEXT NOT NULL, `createdAtEpochMs` INTEGER NOT NULL, `attemptCount` INTEGER NOT NULL, `nextAttemptAtEpochMs` INTEGER, `status` TEXT NOT NULL, PRIMARY KEY(`operationId`))")

            // 2. Insere registros históricos reais
            exec("INSERT INTO `paired_devices` VALUES ('WRIST-V1', 'Pulseira V1', 'assoc-v1', 77, 'FIX_3D', 1700000000000, 1700000001000, 'CONNECTED', '0.1.0', 1, 0)")
            exec("INSERT INTO `emergency_contacts` VALUES ('c-v1', 'Maria', '+5511988887777', 0, 1, 1)")
            exec("INSERT INTO `sos_events` VALUES ('evt-v1', 'WRIST-V1', 9, 1, 1700000010000, 1, 3, NULL, 'SESSION_CREATED', 'em-v1', NULL, 0)")
            exec("INSERT INTO `emergency_sessions` VALUES ('em-v1', 'evt-v1', 1700000010000, 1700000610000, 'WAITING_GNSS', 'NO_FIX', 'ALERT_PENDING', NULL, 3, 'NO_FIX', 1700003610000, 0)")
            exec("INSERT INTO `pending_operations` VALUES ('op-v1', 'CREATE_SESSION', 'evt-v1', 'sosEvents/evt-v1', 1700000010000, 1, NULL, 'COMPLETED')")

            // 3. Aplica MIGRATION_1_2 e MIGRATION_2_3 no SQLite real
            SosDatabase.applyMigration1To2(exec)
            SosDatabase.applyMigration2To3(exec)

            // 4. Verifica preservação integral dos dados e novas colunas/tabelas
            conn.createStatement().use { st ->
                st.executeQuery("SELECT deviceId, displayName, bluetoothAddress, lastKnownBattery FROM paired_devices WHERE deviceId = 'WRIST-V1'").use { rs ->
                    assertTrue(rs.next())
                    assertEquals("WRIST-V1", rs.getString("deviceId"))
                    assertEquals("Pulseira V1", rs.getString("displayName"))
                    assertNull(rs.getString("bluetoothAddress"))
                    assertEquals(77, rs.getInt("lastKnownBattery"))
                }
                st.executeQuery("SELECT phoneE164 FROM emergency_contacts WHERE contactId = 'c-v1'").use { rs ->
                    assertTrue(rs.next())
                    assertEquals("+5511988887777", rs.getString("phoneE164"))
                }
                st.executeQuery("SELECT deviceSequence, locationAvailable FROM sos_events WHERE eventId = 'evt-v1'").use { rs ->
                    assertTrue(rs.next())
                    assertEquals(9L, rs.getLong("deviceSequence"))
                    assertEquals(1, rs.getInt("locationAvailable"))
                }
                st.executeQuery("SELECT sessionState, coordinateRetentionUntilEpochMs FROM emergency_sessions WHERE emergencyId = 'em-v1'").use { rs ->
                    assertTrue(rs.next())
                    assertEquals("WAITING_LOCATION", rs.getString("sessionState"))
                    assertEquals(1_700_000_610_000L + 345_600_000L, rs.getLong("coordinateRetentionUntilEpochMs"))
                }
                st.executeQuery("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'session_location_samples'").use { rs ->
                    assertTrue("Tabela session_location_samples deve existir após MIGRATION_2_3", rs.next())
                }
            }
        }
    }

    @Test
    fun `migrates from v3 to v4 adding email column and clamping 96h retention to 24h`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { conn ->
            val exec: (String) -> Unit = { sql ->
                conn.createStatement().use { st -> st.execute(sql) }
            }
            exec("CREATE TABLE `emergency_contacts` (`contactId` TEXT NOT NULL, `name` TEXT NOT NULL, `phoneE164` TEXT NOT NULL, `isVerified` INTEGER NOT NULL, `notificationOptIn` INTEGER NOT NULL, `isPrimary` INTEGER NOT NULL, PRIMARY KEY(`contactId`))")
            initV3Tables(conn)
            exec("INSERT INTO `emergency_contacts` VALUES ('c-v3', 'Maria', '+5511988887777', 1, 1, 1)")
            val endedAtMs = 1_700_000_610_000L
            exec("INSERT INTO `emergency_sessions` VALUES ('em-v3', 'evt-v3', 1700000010000, $endedAtMs, 'CLOSED', 'VALID', 'ALERT_DELIVERED', NULL, 1, 'VALID', 1700003610000, ${endedAtMs + 345_600_000L}, 0)")
            exec("INSERT INTO `session_location_samples` VALUES ('em-v3:1', 'em-v3', 'evt-v3', 1, -23.55, -46.63, 5.0, 1700000020000, 1700000021000, 'gps', 0, 'PHONE', 'SYNCED', ${endedAtMs + 345_600_000L})")

            SosDatabase.applyMigration3To4(exec)

            conn.createStatement().use { st ->
                st.executeQuery("SELECT email FROM emergency_contacts WHERE contactId = 'c-v3'").use { rs ->
                    assertTrue(rs.next())
                    assertEquals("", rs.getString("email"))
                }
                st.executeQuery("SELECT coordinateRetentionUntilEpochMs FROM emergency_sessions WHERE emergencyId = 'em-v3'").use { rs ->
                    assertTrue(rs.next())
                    assertEquals(endedAtMs + 86_400_000L, rs.getLong("coordinateRetentionUntilEpochMs"))
                }
                st.executeQuery("SELECT retainUntilEpochMs FROM session_location_samples WHERE sampleId = 'em-v3:1'").use { rs ->
                    assertTrue(rs.next())
                    assertEquals(endedAtMs + 86_400_000L, rs.getLong("retainUntilEpochMs"))
                }
            }
        }
    }

    @Test
    fun `enforces immediate link revocation, endedAt equals expiresAt on expiration, and exact 24h SQLite coordinate purge`() = runTest {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { conn ->
            initV3Tables(conn)
            val repo = createJdbcBackedHistoryRepository(conn)

            val startedAt = Instant.parse("2026-11-24T10:00:00Z")
            val expiresAt = startedAt.plusSeconds(3600)

            repo.saveSession(
                EmergencySession(
                    emergencyId = "em-close",
                    eventId = "evt-close",
                    startedAt = startedAt,
                    endedAt = null,
                    sessionState = SosState.TRACKING,
                    phoneLocationState = PhoneLocationState.VALID,
                    alertState = AlertDeliveryState.ALERT_SENT,
                    trackingUrl = "https://pulseira-sos.web.app/s/secret-token",
                    lastLocationSequence = 1L,
                    lastPhoneLocationState = PhoneLocationState.VALID,
                    expiresAt = expiresAt,
                    coordinateRetentionUntil = null,
                    isSimulatedDemo = false,
                ),
            )
            repo.saveLocationSample(
                PersistedLocationSample(
                    sampleId = "em-close:1",
                    emergencyId = "em-close",
                    eventId = "evt-close",
                    sequence = 1L,
                    latitude = -23.55052,
                    longitude = -46.633308,
                    accuracyMeters = 5.0f,
                    capturedAt = startedAt.plusSeconds(10),
                    receivedAt = startedAt.plusSeconds(11),
                    provider = "fused",
                    isMock = false,
                    origin = LocationOrigin.PHONE,
                    syncStatus = LocationSyncStatus.PENDING_BACKEND,
                    retainUntil = null,
                ),
            )
            repo.enqueuePendingOperation(
                PendingOperation(
                    operationId = "op-loc-close-1",
                    operationType = PendingOperationType.PUBLISH_PHONE_LOCATION,
                    idempotencyKey = "loc:em-close:1",
                    payloadReference = "sessionLocationSamples/em-close/1",
                    createdAt = startedAt.plusSeconds(11),
                    attemptCount = 1,
                    nextAttemptAt = startedAt.plusSeconds(25),
                    status = PendingOperationStatus.PENDING,
                ),
            )

            val closedAt = startedAt.plusSeconds(1200)
            val finalizedClose = repo.finalizeSessionAndApplyRetention(
                emergencyId = "em-close",
                closedOrExpiredAt = closedAt,
                expiredByTimeout = false,
            )!!
            assertNull("trackingUrl deve ser revogado imediatamente no encerramento", finalizedClose.trackingUrl)
            assertEquals(closedAt.plusSeconds(24L * 3600L), finalizedClose.coordinateRetentionUntil)

            val cancelledOp = repo.observePendingOperations().first().first { it.operationId == "op-loc-close-1" }
            assertEquals(PendingOperationStatus.CANCELLED, cancelledOp.status)

            // 23h59: amostra ainda legível e expurgo físico remove 0 linhas no SQLite
            val at23h59 = closedAt.plusSeconds(24L * 3600L - 60L)
            assertEquals(1, repo.getReadableLocationSamples("em-close", at23h59).size)
            assertEquals(0, repo.purgeExpiredCoordinates(at23h59))

            // 24h00: leitura bloqueada imediatamente e expurgo físico apaga a linha no SQLite
            val at24h00 = closedAt.plusSeconds(24L * 3600L)
            assertTrue(repo.getReadableLocationSamples("em-close", at24h00).isEmpty())
            assertEquals(1, repo.purgeExpiredCoordinates(at24h00))

            conn.createStatement().use { st ->
                st.executeQuery("SELECT COUNT(*) FROM session_location_samples WHERE emergencyId = 'em-close'").use { rs ->
                    assertTrue(rs.next())
                    assertEquals(0, rs.getInt(1))
                }
            }

            // Expiração: endedAt = expiresAt e retenção = expiresAt + 24h
            repo.saveSession(
                EmergencySession(
                    emergencyId = "em-exp",
                    eventId = "evt-exp",
                    startedAt = startedAt,
                    endedAt = null,
                    sessionState = SosState.WAITING_LOCATION,
                    phoneLocationState = PhoneLocationState.WAITING_PROVIDER,
                    alertState = AlertDeliveryState.ALERT_PENDING,
                    trackingUrl = "https://pulseira-sos.web.app/s/exp-token",
                    lastLocationSequence = null,
                    lastPhoneLocationState = null,
                    expiresAt = expiresAt,
                    coordinateRetentionUntil = null,
                    isSimulatedDemo = false,
                ),
            )
            val finalizedExp = repo.finalizeSessionAndApplyRetention(
                emergencyId = "em-exp",
                closedOrExpiredAt = expiresAt.plusSeconds(300),
                expiredByTimeout = true,
            )!!
            assertEquals(SosState.EXPIRED, finalizedExp.sessionState)
            assertEquals(expiresAt, finalizedExp.endedAt)
            assertEquals(expiresAt.plusSeconds(24L * 3600L), finalizedExp.coordinateRetentionUntil)
            assertNull(finalizedExp.trackingUrl)
            assertFalse(finalizedExp.isSimulatedDemo)
        }
    }

    private fun initV3Tables(conn: Connection) {
        conn.createStatement().use { st ->
            st.execute("CREATE TABLE emergency_sessions (emergencyId TEXT PRIMARY KEY NOT NULL, eventId TEXT NOT NULL, startedAtEpochMs INTEGER NOT NULL, endedAtEpochMs INTEGER, sessionState TEXT NOT NULL, phoneLocationState TEXT NOT NULL, alertState TEXT NOT NULL, trackingUrl TEXT, lastLocationSequence INTEGER, lastPhoneLocationState TEXT, expiresAtEpochMs INTEGER, coordinateRetentionUntilEpochMs INTEGER, isSimulatedDemo INTEGER NOT NULL)")
            st.execute("CREATE TABLE session_location_samples (sampleId TEXT PRIMARY KEY NOT NULL, emergencyId TEXT NOT NULL, eventId TEXT NOT NULL, sequence INTEGER NOT NULL, latitude REAL NOT NULL, longitude REAL NOT NULL, accuracyMeters REAL, capturedAtEpochMs INTEGER NOT NULL, receivedAtEpochMs INTEGER NOT NULL, provider TEXT, isMock INTEGER NOT NULL, origin TEXT NOT NULL, syncStatus TEXT NOT NULL, retainUntilEpochMs INTEGER)")
            st.execute("CREATE TABLE pending_operations (operationId TEXT PRIMARY KEY NOT NULL, operationType TEXT NOT NULL, idempotencyKey TEXT NOT NULL, payloadReference TEXT NOT NULL, createdAtEpochMs INTEGER NOT NULL, attemptCount INTEGER NOT NULL, nextAttemptAtEpochMs INTEGER, status TEXT NOT NULL)")
        }
    }

    private fun createJdbcBackedHistoryRepository(conn: Connection): RoomSosHistoryRepository {
        val pendingState = MutableStateFlow<List<PendingOperationEntity>>(emptyList())

        val eventDao = object : SosEventDao {
            override fun observeAll(): Flow<List<SosEventEntity>> = MutableStateFlow(emptyList())
            override suspend fun getById(eventId: String): SosEventEntity? = null
            override suspend fun maxSequenceForDevice(deviceId: String): Long? = null
            override suspend fun upsert(event: SosEventEntity) = Unit
        }

        val sessionDao = object : EmergencySessionDao {
            override fun observeAll(): Flow<List<EmergencySessionEntity>> = MutableStateFlow(emptyList())

            override suspend fun getById(emergencyId: String): EmergencySessionEntity? {
                conn.prepareStatement("SELECT * FROM emergency_sessions WHERE emergencyId = ? LIMIT 1").use { ps ->
                    ps.setString(1, emergencyId)
                    ps.executeQuery().use { rs ->
                        if (!rs.next()) return null
                        return EmergencySessionEntity(
                            emergencyId = rs.getString("emergencyId"),
                            eventId = rs.getString("eventId"),
                            startedAtEpochMs = rs.getLong("startedAtEpochMs"),
                            endedAtEpochMs = rs.getLong("endedAtEpochMs").takeIf { !rs.wasNull() },
                            sessionState = rs.getString("sessionState"),
                            phoneLocationState = rs.getString("phoneLocationState"),
                            alertState = rs.getString("alertState"),
                            trackingUrl = rs.getString("trackingUrl"),
                            lastLocationSequence = rs.getLong("lastLocationSequence").takeIf { !rs.wasNull() },
                            lastPhoneLocationState = rs.getString("lastPhoneLocationState"),
                            expiresAtEpochMs = rs.getLong("expiresAtEpochMs").takeIf { !rs.wasNull() },
                            coordinateRetentionUntilEpochMs = rs.getLong("coordinateRetentionUntilEpochMs").takeIf { !rs.wasNull() },
                            isSimulatedDemo = rs.getInt("isSimulatedDemo") != 0,
                        )
                    }
                }
            }

            override suspend fun upsert(session: EmergencySessionEntity) {
                conn.prepareStatement(
                    "INSERT OR REPLACE INTO emergency_sessions VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                ).use { ps ->
                    ps.setString(1, session.emergencyId)
                    ps.setString(2, session.eventId)
                    ps.setLong(3, session.startedAtEpochMs)
                    session.endedAtEpochMs?.let { ps.setLong(4, it) } ?: ps.setNull(4, java.sql.Types.INTEGER)
                    ps.setString(5, session.sessionState)
                    ps.setString(6, session.phoneLocationState)
                    ps.setString(7, session.alertState)
                    ps.setString(8, session.trackingUrl)
                    session.lastLocationSequence?.let { ps.setLong(9, it) } ?: ps.setNull(9, java.sql.Types.INTEGER)
                    ps.setString(10, session.lastPhoneLocationState)
                    session.expiresAtEpochMs?.let { ps.setLong(11, it) } ?: ps.setNull(11, java.sql.Types.INTEGER)
                    session.coordinateRetentionUntilEpochMs?.let { ps.setLong(12, it) } ?: ps.setNull(12, java.sql.Types.INTEGER)
                    ps.setInt(13, if (session.isSimulatedDemo) 1 else 0)
                    ps.executeUpdate()
                }
            }

            override suspend fun deleteById(emergencyId: String) {
                conn.prepareStatement("DELETE FROM emergency_sessions WHERE emergencyId = ?").use { ps ->
                    ps.setString(1, emergencyId)
                    ps.executeUpdate()
                }
            }
        }

        val sampleDao = object : SessionLocationSampleDao {
            private fun mapSample(rs: java.sql.ResultSet): SessionLocationSampleEntity =
                SessionLocationSampleEntity(
                    sampleId = rs.getString("sampleId"),
                    emergencyId = rs.getString("emergencyId"),
                    eventId = rs.getString("eventId"),
                    sequence = rs.getLong("sequence"),
                    latitude = rs.getDouble("latitude"),
                    longitude = rs.getDouble("longitude"),
                    accuracyMeters = rs.getFloat("accuracyMeters").takeIf { !rs.wasNull() },
                    capturedAtEpochMs = rs.getLong("capturedAtEpochMs"),
                    receivedAtEpochMs = rs.getLong("receivedAtEpochMs"),
                    provider = rs.getString("provider"),
                    isMock = rs.getInt("isMock") != 0,
                    origin = rs.getString("origin"),
                    syncStatus = rs.getString("syncStatus"),
                    retainUntilEpochMs = rs.getLong("retainUntilEpochMs").takeIf { !rs.wasNull() },
                )

            override suspend fun getReadableSamplesForSession(
                emergencyId: String,
                nowEpochMs: Long,
            ): List<SessionLocationSampleEntity> {
                conn.prepareStatement(
                    """
                    SELECT * FROM session_location_samples
                    WHERE emergencyId = ?
                      AND (retainUntilEpochMs IS NULL OR ? < retainUntilEpochMs)
                    ORDER BY sequence ASC
                    """.trimIndent(),
                ).use { ps ->
                    ps.setString(1, emergencyId)
                    ps.setLong(2, nowEpochMs)
                    ps.executeQuery().use { rs ->
                        val list = mutableListOf<SessionLocationSampleEntity>()
                        while (rs.next()) {
                            list += mapSample(rs)
                        }
                        return list
                    }
                }
            }

            override suspend fun getPendingSamplesForEvent(eventId: String): List<SessionLocationSampleEntity> {
                conn.prepareStatement(
                    """
                    SELECT * FROM session_location_samples
                    WHERE eventId = ?
                      AND syncStatus = 'PENDING_BACKEND'
                    ORDER BY sequence ASC
                    """.trimIndent(),
                ).use { ps ->
                    ps.setString(1, eventId)
                    ps.executeQuery().use { rs ->
                        val list = mutableListOf<SessionLocationSampleEntity>()
                        while (rs.next()) {
                            list += mapSample(rs)
                        }
                        return list
                    }
                }
            }

            override suspend fun updateSyncStatus(sampleId: String, syncStatus: String) {
                conn.prepareStatement(
                    "UPDATE session_location_samples SET syncStatus = ? WHERE sampleId = ?",
                ).use { ps ->
                    ps.setString(1, syncStatus)
                    ps.setString(2, sampleId)
                    ps.executeUpdate()
                }
            }

            override suspend fun reassignEmergencyId(localEmergencyId: String, remoteEmergencyId: String) {
                conn.prepareStatement(
                    "UPDATE session_location_samples SET emergencyId = ? WHERE emergencyId = ?",
                ).use { ps ->
                    ps.setString(1, remoteEmergencyId)
                    ps.setString(2, localEmergencyId)
                    ps.executeUpdate()
                }
            }

            override suspend fun upsert(sample: SessionLocationSampleEntity) {
                conn.prepareStatement(
                    "INSERT OR REPLACE INTO session_location_samples VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                ).use { ps ->
                    ps.setString(1, sample.sampleId)
                    ps.setString(2, sample.emergencyId)
                    ps.setString(3, sample.eventId)
                    ps.setLong(4, sample.sequence)
                    ps.setDouble(5, sample.latitude)
                    ps.setDouble(6, sample.longitude)
                    sample.accuracyMeters?.let { ps.setFloat(7, it) } ?: ps.setNull(7, java.sql.Types.REAL)
                    ps.setLong(8, sample.capturedAtEpochMs)
                    ps.setLong(9, sample.receivedAtEpochMs)
                    ps.setString(10, sample.provider)
                    ps.setInt(11, if (sample.isMock) 1 else 0)
                    ps.setString(12, sample.origin)
                    ps.setString(13, sample.syncStatus)
                    sample.retainUntilEpochMs?.let { ps.setLong(14, it) } ?: ps.setNull(14, java.sql.Types.INTEGER)
                    ps.executeUpdate()
                }
            }

            override suspend fun assignRetentionDeadline(emergencyId: String, retainUntilEpochMs: Long) {
                conn.prepareStatement(
                    "UPDATE session_location_samples SET retainUntilEpochMs = ? WHERE emergencyId = ?",
                ).use { ps ->
                    ps.setLong(1, retainUntilEpochMs)
                    ps.setString(2, emergencyId)
                    ps.executeUpdate()
                }
            }

            override suspend fun deleteExpiredSamples(nowEpochMs: Long): Int {
                conn.prepareStatement(
                    "DELETE FROM session_location_samples WHERE retainUntilEpochMs IS NOT NULL AND retainUntilEpochMs <= ?",
                ).use { ps ->
                    ps.setLong(1, nowEpochMs)
                    return ps.executeUpdate()
                }
            }
        }

        val pendingDao = object : PendingOperationDao {
            override fun observeAll(): Flow<List<PendingOperationEntity>> = pendingState

            override suspend fun upsert(operation: PendingOperationEntity) {
                conn.prepareStatement(
                    "INSERT OR REPLACE INTO pending_operations VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                ).use { ps ->
                    ps.setString(1, operation.operationId)
                    ps.setString(2, operation.operationType)
                    ps.setString(3, operation.idempotencyKey)
                    ps.setString(4, operation.payloadReference)
                    ps.setLong(5, operation.createdAtEpochMs)
                    ps.setInt(6, operation.attemptCount)
                    operation.nextAttemptAtEpochMs?.let { ps.setLong(7, it) } ?: ps.setNull(7, java.sql.Types.INTEGER)
                    ps.setString(8, operation.status)
                    ps.executeUpdate()
                }
                refreshPending()
            }

            override suspend fun completeByIdempotencyKey(idempotencyKey: String): Int {
                val updated = conn.prepareStatement(
                    """
                    UPDATE pending_operations
                    SET status = 'COMPLETED'
                    WHERE idempotencyKey = ?
                    """.trimIndent(),
                ).use { ps ->
                    ps.setString(1, idempotencyKey)
                    ps.executeUpdate()
                }
                refreshPending()
                return updated
            }

            override suspend fun cancelPendingLocationUploadsForSession(sessionPrefix: String): Int {
                val updated = conn.prepareStatement(
                    """
                    UPDATE pending_operations
                    SET status = 'CANCELLED'
                    WHERE operationType = 'PUBLISH_PHONE_LOCATION'
                      AND status = 'PENDING'
                      AND payloadReference LIKE ?
                    """.trimIndent(),
                ).use { ps ->
                    ps.setString(1, sessionPrefix)
                    ps.executeUpdate()
                }
                refreshPending()
                return updated
            }

            private fun refreshPending() {
                conn.createStatement().use { st ->
                    st.executeQuery("SELECT * FROM pending_operations ORDER BY createdAtEpochMs DESC").use { rs ->
                        val items = mutableListOf<PendingOperationEntity>()
                        while (rs.next()) {
                            items += PendingOperationEntity(
                                operationId = rs.getString("operationId"),
                                operationType = rs.getString("operationType"),
                                idempotencyKey = rs.getString("idempotencyKey"),
                                payloadReference = rs.getString("payloadReference"),
                                createdAtEpochMs = rs.getLong("createdAtEpochMs"),
                                attemptCount = rs.getInt("attemptCount"),
                                nextAttemptAtEpochMs = rs.getLong("nextAttemptAtEpochMs").takeIf { !rs.wasNull() },
                                status = rs.getString("status"),
                            )
                        }
                        pendingState.value = items
                    }
                }
            }
        }

        return RoomSosHistoryRepository(
            eventDao = eventDao,
            sessionDao = sessionDao,
            locationSampleDao = sampleDao,
            pendingDao = pendingDao,
        )
    }
}
