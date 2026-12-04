package br.edu.pulseirasos.android.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Entidades Room alinhadas a `Docs/Pulseira_SOS_Android_v1.2.md` §10.1 e §12.2.
 * - `PairedDeviceEntity` separa `deviceId` lógico de `bluetoothAddress` opcional e não armazena coordenadas.
 * - `SessionLocationSampleEntity` mantém amostras geográficas temporárias capturadas pelo smartphone
 *   exclusivamente durante sessão SOS ativa, sujeitas à retenção fixa `endedAt + 96 horas`.
 */
@Entity(tableName = "paired_devices")
data class PairedDeviceEntity(
    @PrimaryKey
    val deviceId: String,
    val displayName: String,
    val bluetoothAddress: String?,
    val associationId: String?,
    val lastKnownBattery: Int?,
    val lastPhoneLocationState: String,
    val lastPhoneLocationReceivedAtEpochMs: Long?,
    val lastSeenAtEpochMs: Long?,
    val connectionState: String,
    val firmwareVersion: String?,
    val isPrimary: Boolean,
    val isSimulatedDemo: Boolean,
)

@Entity(tableName = "emergency_contacts")
data class EmergencyContactEntity(
    @PrimaryKey
    val contactId: String,
    val name: String,
    val phoneE164: String = "",
    val isVerified: Boolean,
    val notificationOptIn: Boolean,
    val isPrimary: Boolean,
    @androidx.room.ColumnInfo(defaultValue = "")
    val email: String = "",
)

@Entity(tableName = "sos_events")
data class SosEventEntity(
    @PrimaryKey
    val eventId: String,
    val deviceId: String,
    val deviceSequence: Long,
    val protocolVersion: Int,
    val receivedAtEpochMs: Long,
    val locationAvailable: Boolean?,
    val lastLocationSequence: Long?,
    val triggeredAtEpochMs: Long?,
    val processingState: String,
    val emergencyId: String?,
    val lastError: String?,
    val isSimulatedDemo: Boolean,
)

@Entity(tableName = "emergency_sessions")
data class EmergencySessionEntity(
    @PrimaryKey
    val emergencyId: String,
    val eventId: String,
    val startedAtEpochMs: Long,
    val endedAtEpochMs: Long?,
    val sessionState: String,
    val phoneLocationState: String,
    val alertState: String,
    val trackingUrl: String?,
    val lastLocationSequence: Long?,
    val lastPhoneLocationState: String?,
    val expiresAtEpochMs: Long?,
    val coordinateRetentionUntilEpochMs: Long?,
    val isSimulatedDemo: Boolean,
)

@Entity(
    tableName = "session_location_samples",
    indices = [
        Index(value = ["emergencyId", "sequence"], unique = true),
        Index(value = ["retainUntilEpochMs"]),
    ],
)
data class SessionLocationSampleEntity(
    @PrimaryKey
    val sampleId: String,
    val emergencyId: String,
    val eventId: String,
    val sequence: Long,
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float?,
    val capturedAtEpochMs: Long,
    val receivedAtEpochMs: Long,
    val provider: String?,
    val isMock: Boolean,
    val origin: String,
    val syncStatus: String,
    val retainUntilEpochMs: Long?,
)

@Entity(tableName = "pending_operations")
data class PendingOperationEntity(
    @PrimaryKey
    val operationId: String,
    val operationType: String,
    val idempotencyKey: String,
    val payloadReference: String,
    val createdAtEpochMs: Long,
    val attemptCount: Int,
    val nextAttemptAtEpochMs: Long?,
    val status: String,
)
