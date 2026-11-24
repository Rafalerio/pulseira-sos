package br.edu.pulseirasos.android.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Entidades Room alinhadas a `Docs/Pulseira_SOS_Android_v1.2.md` §10.1.
 * Por minimização LGPD, `PairedDeviceEntity` não armazena coordenadas geográficas.
 * A pulseira (Arduino Uno R3) não possui GPS/GNSS; campos de posição referem-se exclusivamente
 * ao estado da localização do smartphone associado durante uma sessão SOS ativa.
 */
@Entity(tableName = "paired_devices")
data class PairedDeviceEntity(
    @PrimaryKey
    val deviceId: String,
    val displayName: String,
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
    val phoneE164: String,
    val isVerified: Boolean,
    val notificationOptIn: Boolean,
    val isPrimary: Boolean,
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
    val isSimulatedDemo: Boolean,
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
