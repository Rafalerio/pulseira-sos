package br.edu.pulseirasos.android.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.execSQL
import br.edu.pulseirasos.android.data.local.dao.EmergencyContactDao
import br.edu.pulseirasos.android.data.local.dao.EmergencySessionDao
import br.edu.pulseirasos.android.data.local.dao.PairedDeviceDao
import br.edu.pulseirasos.android.data.local.dao.PendingOperationDao
import br.edu.pulseirasos.android.data.local.dao.SessionLocationSampleDao
import br.edu.pulseirasos.android.data.local.dao.SosEventDao
import br.edu.pulseirasos.android.data.local.entity.EmergencyContactEntity
import br.edu.pulseirasos.android.data.local.entity.EmergencySessionEntity
import br.edu.pulseirasos.android.data.local.entity.PairedDeviceEntity
import br.edu.pulseirasos.android.data.local.entity.PendingOperationEntity
import br.edu.pulseirasos.android.data.local.entity.SessionLocationSampleEntity
import br.edu.pulseirasos.android.data.local.entity.SosEventEntity

@Database(
    entities = [
        PairedDeviceEntity::class,
        EmergencyContactEntity::class,
        SosEventEntity::class,
        EmergencySessionEntity::class,
        SessionLocationSampleEntity::class,
        PendingOperationEntity::class,
    ],
    version = 4,
    exportSchema = true,
)
abstract class SosDatabase : RoomDatabase() {
    abstract fun pairedDeviceDao(): PairedDeviceDao
    abstract fun emergencyContactDao(): EmergencyContactDao
    abstract fun sosEventDao(): SosEventDao
    abstract fun emergencySessionDao(): EmergencySessionDao
    abstract fun sessionLocationSampleDao(): SessionLocationSampleDao
    abstract fun pendingOperationDao(): PendingOperationDao

    companion object {
        private val MIGRATION_1_2_SQL = listOf(
            // paired_devices: renomeia colunas v1.1 (GNSS da pulseira) para v1.2 (localização do smartphone) preservando linhas
            """
            CREATE TABLE IF NOT EXISTS `paired_devices_v2` (
                `deviceId` TEXT NOT NULL,
                `displayName` TEXT NOT NULL,
                `associationId` TEXT,
                `lastKnownBattery` INTEGER,
                `lastPhoneLocationState` TEXT NOT NULL,
                `lastPhoneLocationReceivedAtEpochMs` INTEGER,
                `lastSeenAtEpochMs` INTEGER,
                `connectionState` TEXT NOT NULL,
                `firmwareVersion` TEXT,
                `isPrimary` INTEGER NOT NULL,
                `isSimulatedDemo` INTEGER NOT NULL,
                PRIMARY KEY(`deviceId`)
            )
            """.trimIndent(),
            """
            INSERT INTO `paired_devices_v2` (
                `deviceId`, `displayName`, `associationId`, `lastKnownBattery`,
                `lastPhoneLocationState`, `lastPhoneLocationReceivedAtEpochMs`,
                `lastSeenAtEpochMs`, `connectionState`, `firmwareVersion`, `isPrimary`, `isSimulatedDemo`
            )
            SELECT
                `deviceId`, `displayName`, `associationId`, `lastKnownBattery`,
                'UNKNOWN', `lastGnssSampleReceivedAtEpochMs`,
                `lastSeenAtEpochMs`, `connectionState`, `firmwareVersion`, `isPrimary`, `isSimulatedDemo`
            FROM `paired_devices`
            """.trimIndent(),
            "DROP TABLE `paired_devices`",
            "ALTER TABLE `paired_devices_v2` RENAME TO `paired_devices`",
            // sos_events: gnssFixValid -> locationAvailable preservando eventos históricos
            """
            CREATE TABLE IF NOT EXISTS `sos_events_v2` (
                `eventId` TEXT NOT NULL,
                `deviceId` TEXT NOT NULL,
                `deviceSequence` INTEGER NOT NULL,
                `protocolVersion` INTEGER NOT NULL,
                `receivedAtEpochMs` INTEGER NOT NULL,
                `locationAvailable` INTEGER,
                `lastLocationSequence` INTEGER,
                `triggeredAtEpochMs` INTEGER,
                `processingState` TEXT NOT NULL,
                `emergencyId` TEXT,
                `lastError` TEXT,
                `isSimulatedDemo` INTEGER NOT NULL,
                PRIMARY KEY(`eventId`)
            )
            """.trimIndent(),
            """
            INSERT INTO `sos_events_v2` (
                `eventId`, `deviceId`, `deviceSequence`, `protocolVersion`, `receivedAtEpochMs`,
                `locationAvailable`, `lastLocationSequence`, `triggeredAtEpochMs`,
                `processingState`, `emergencyId`, `lastError`, `isSimulatedDemo`
            )
            SELECT
                `eventId`, `deviceId`, `deviceSequence`, `protocolVersion`, `receivedAtEpochMs`,
                `gnssFixValid`, `lastLocationSequence`, `triggeredAtEpochMs`,
                `processingState`, `emergencyId`, `lastError`, `isSimulatedDemo`
            FROM `sos_events`
            """.trimIndent(),
            "DROP TABLE `sos_events`",
            "ALTER TABLE `sos_events_v2` RENAME TO `sos_events`",
            // emergency_sessions: gnssState -> phoneLocationState preservando histórico
            """
            CREATE TABLE IF NOT EXISTS `emergency_sessions_v2` (
                `emergencyId` TEXT NOT NULL,
                `eventId` TEXT NOT NULL,
                `startedAtEpochMs` INTEGER NOT NULL,
                `endedAtEpochMs` INTEGER,
                `sessionState` TEXT NOT NULL,
                `phoneLocationState` TEXT NOT NULL,
                `alertState` TEXT NOT NULL,
                `trackingUrl` TEXT,
                `lastLocationSequence` INTEGER,
                `lastPhoneLocationState` TEXT,
                `expiresAtEpochMs` INTEGER,
                `isSimulatedDemo` INTEGER NOT NULL,
                PRIMARY KEY(`emergencyId`)
            )
            """.trimIndent(),
            """
            INSERT INTO `emergency_sessions_v2` (
                `emergencyId`, `eventId`, `startedAtEpochMs`, `endedAtEpochMs`, `sessionState`,
                `phoneLocationState`, `alertState`, `trackingUrl`, `lastLocationSequence`,
                `lastPhoneLocationState`, `expiresAtEpochMs`, `isSimulatedDemo`
            )
            SELECT
                `emergencyId`, `eventId`, `startedAtEpochMs`, `endedAtEpochMs`,
                CASE WHEN `sessionState` = 'WAITING_GNSS' THEN 'WAITING_LOCATION' ELSE `sessionState` END,
                'UNKNOWN', `alertState`, `trackingUrl`, `lastGnssSequence`,
                NULL, `expiresAtEpochMs`, `isSimulatedDemo`
            FROM `emergency_sessions`
            """.trimIndent(),
            "DROP TABLE `emergency_sessions`",
            "ALTER TABLE `emergency_sessions_v2` RENAME TO `emergency_sessions`",
        )

        private val MIGRATION_2_3_SQL = listOf(
            "ALTER TABLE `paired_devices` ADD COLUMN `bluetoothAddress` TEXT",
            "ALTER TABLE `emergency_sessions` ADD COLUMN `coordinateRetentionUntilEpochMs` INTEGER",
            // Se já houver sessão encerrada da v2 com endedAtEpochMs preenchido, aplica retenção fixa endedAt + 96h
            """
            UPDATE `emergency_sessions`
            SET `coordinateRetentionUntilEpochMs` = `endedAtEpochMs` + 345600000
            WHERE `endedAtEpochMs` IS NOT NULL AND `coordinateRetentionUntilEpochMs` IS NULL
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS `session_location_samples` (
                `sampleId` TEXT NOT NULL,
                `emergencyId` TEXT NOT NULL,
                `eventId` TEXT NOT NULL,
                `sequence` INTEGER NOT NULL,
                `latitude` REAL NOT NULL,
                `longitude` REAL NOT NULL,
                `accuracyMeters` REAL,
                `capturedAtEpochMs` INTEGER NOT NULL,
                `receivedAtEpochMs` INTEGER NOT NULL,
                `provider` TEXT,
                `isMock` INTEGER NOT NULL,
                `origin` TEXT NOT NULL,
                `syncStatus` TEXT NOT NULL,
                `retainUntilEpochMs` INTEGER,
                PRIMARY KEY(`sampleId`)
            )
            """.trimIndent(),
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_session_location_samples_emergencyId_sequence` ON `session_location_samples` (`emergencyId`, `sequence`)",
            "CREATE INDEX IF NOT EXISTS `index_session_location_samples_retainUntilEpochMs` ON `session_location_samples` (`retainUntilEpochMs`)",
        )

        private val MIGRATION_3_4_SQL = listOf(
            "ALTER TABLE `emergency_contacts` ADD COLUMN `email` TEXT NOT NULL DEFAULT ''",
            // Atualiza retenção fixa de coordenadas de sessões encerradas da política anterior (96h) para 24h (86_400_000 ms)
            """
            UPDATE `emergency_sessions`
            SET `coordinateRetentionUntilEpochMs` = `endedAtEpochMs` + 86400000
            WHERE `endedAtEpochMs` IS NOT NULL
              AND (
                  `coordinateRetentionUntilEpochMs` IS NULL
                  OR `coordinateRetentionUntilEpochMs` > (`endedAtEpochMs` + 86400000)
              )
            """.trimIndent(),
            """
            UPDATE `session_location_samples`
            SET `retainUntilEpochMs` = (
                SELECT `endedAtEpochMs` + 86400000
                FROM `emergency_sessions`
                WHERE `emergency_sessions`.`emergencyId` = `session_location_samples`.`emergencyId`
            )
            WHERE EXISTS (
                SELECT 1
                FROM `emergency_sessions`
                WHERE `emergency_sessions`.`emergencyId` = `session_location_samples`.`emergencyId`
                  AND `emergency_sessions`.`endedAtEpochMs` IS NOT NULL
            )
              AND (
                  `retainUntilEpochMs` IS NULL
                  OR `retainUntilEpochMs` > (
                      SELECT `endedAtEpochMs` + 86400000
                      FROM `emergency_sessions`
                      WHERE `emergency_sessions`.`emergencyId` = `session_location_samples`.`emergencyId`
                  )
              )
            """.trimIndent(),
        )

        internal fun applyMigration1To2(exec: (String) -> Unit) {
            MIGRATION_1_2_SQL.forEach(exec)
        }

        internal fun applyMigration2To3(exec: (String) -> Unit) {
            MIGRATION_2_3_SQL.forEach(exec)
        }

        internal fun applyMigration3To4(exec: (String) -> Unit) {
            MIGRATION_3_4_SQL.forEach(exec)
        }

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) = applyMigration1To2(db::execSQL)
            override fun migrate(connection: SQLiteConnection) = applyMigration1To2(connection::execSQL)
        }

        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) = applyMigration2To3(db::execSQL)
            override fun migrate(connection: SQLiteConnection) = applyMigration2To3(connection::execSQL)
        }

        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) = applyMigration3To4(db::execSQL)
            override fun migrate(connection: SQLiteConnection) = applyMigration3To4(connection::execSQL)
        }

        fun build(context: Context): SosDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                SosDatabase::class.java,
                "pulseira_sos_local.db",
            )
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                .build()
    }
}
