package br.edu.pulseirasos.android.domain.model

import java.time.Instant

/**
 * Estados principais da máquina SOS conforme `Docs/Pulseira_SOS_Android_v1.1.md` §7.1.
 */
enum class SosState {
    IDLE,
    MONITORING,
    TRIGGER_RECEIVED,
    LOCAL_EVENT_SAVED,
    SESSION_CREATING,
    SESSION_CREATED,
    WAITING_GNSS,
    ALERT_PENDING,
    ALERT_ACCEPTED,
    ALERT_SENT,
    ALERT_DELIVERED,
    TRACKING,
    DEGRADED,
    RETRY_PENDING,
    CLOSING,
    CLOSED,
    EXPIRED,
    FAILED,
}

/**
 * Estado de prontidão do aplicativo conforme `Docs/Pulseira_SOS_Android_v1.1.md` §6.3.
 */
enum class ReadinessStatus {
    READY,
    READY_GNSS_PENDING,
    NOT_READY,
    BLUETOOTH_DISABLED,
    DEVICE_DISCONNECTED,
    GNSS_NO_FIX,
    GNSS_STALE,
    NETWORK_UNAVAILABLE,
    MONITORING_INTERRUPTED,
}

enum class GnssFixType {
    UNKNOWN,
    NO_FIX,
    FIX_2D,
    FIX_3D,
    DGPS,
    RTK,
    ;

    fun isValidFix(): Boolean = this in setOf(FIX_2D, FIX_3D, DGPS, RTK)
}

enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    BONDED,
}

enum class AlertDeliveryState {
    NOT_REQUESTED,
    ALERT_PENDING,
    ALERT_ACCEPTED,
    ALERT_SENT,
    ALERT_DELIVERED,
    FAILED,
}

/**
 * Níveis distintos de confirmação para não confundir ACK BLE com entrega remota (v1.1 §13.1).
 */
enum class ConfirmationLevel {
    BUTTON_TRIGGERED,
    BLE_RECEIVED,
    LOCAL_PERSISTED,
    BACKEND_REGISTERED,
    PROVIDER_ACCEPTED,
    MESSAGE_SENT,
    MESSAGE_DELIVERED,
}

enum class SosEventProcessingState {
    TRIGGER_RECEIVED,
    LOCAL_EVENT_SAVED,
    SESSION_CREATING,
    SESSION_CREATED,
    FAILED,
}

enum class PendingOperationType {
    CREATE_SESSION,
    PUBLISH_GNSS_SAMPLE,
    CLOSE_SESSION,
    PURGE_EXPIRED_COORDINATES,
}

enum class PendingOperationStatus {
    PENDING,
    IN_PROGRESS,
    COMPLETED,
    FAILED,
}

sealed interface GnssValidationResult {
    data object Valid : GnssValidationResult
    data class Invalid(val reason: String) : GnssValidationResult
}

/**
 * Amostra GNSS recebida exclusivamente da pulseira Arduino via BLE (`v1.1 §8.3`).
 * `capturedAtUtc` deve permanecer `null` quando o firmware não fornecer horário confiável.
 */
data class GnssSample(
    val deviceId: String,
    val sessionEventId: String?,
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float?,
    val hdop: Float?,
    val satellitesUsed: Int?,
    val fixType: GnssFixType,
    val capturedAtUtc: Instant?,
    val receivedAt: Instant,
    val sequence: Long,
) {
    fun validate(): GnssValidationResult {
        if (deviceId.isBlank()) {
            return GnssValidationResult.Invalid("deviceId ausente")
        }
        if (sequence < 0L) {
            return GnssValidationResult.Invalid("Sequência GNSS negativa")
        }
        if (!fixType.isValidFix()) {
            return GnssValidationResult.Invalid("Fix GNSS inválido ($fixType)")
        }
        if (!latitude.isFinite() || latitude < -90.0 || latitude > 90.0) {
            return GnssValidationResult.Invalid("Latitude fora da faixa [-90, 90]")
        }
        if (!longitude.isFinite() || longitude < -180.0 || longitude > 180.0) {
            return GnssValidationResult.Invalid("Longitude fora da faixa [-180, 180]")
        }
        if (accuracyMeters != null && (!accuracyMeters.isFinite() || accuracyMeters < 0f)) {
            return GnssValidationResult.Invalid("Precisão inválida")
        }
        if (hdop != null && (!hdop.isFinite() || hdop < 0f)) {
            return GnssValidationResult.Invalid("HDOP inválido")
        }
        if (satellitesUsed != null && satellitesUsed < 0) {
            return GnssValidationResult.Invalid("Contagem de satélites inválida")
        }
        return GnssValidationResult.Valid
    }
}

data class PairedDevice(
    val deviceId: String,
    val displayName: String,
    val associationId: String?,
    val lastKnownBattery: Int?,
    val lastGnssFixState: GnssFixType,
    val lastGnssSampleReceivedAt: Instant?,
    val lastSeenAt: Instant?,
    val connectionState: ConnectionState,
    val firmwareVersion: String?,
    val isPrimary: Boolean,
    val isSimulatedDemo: Boolean = false,
)

data class EmergencyContact(
    val contactId: String,
    val name: String,
    val phoneE164: String,
    val isVerified: Boolean,
    val notificationOptIn: Boolean,
    val isPrimary: Boolean,
) {
    companion object {
        private val E164_REGEX = Regex("^\\+[1-9]\\d{7,14}$")

        fun isValidE164(phone: String): Boolean = E164_REGEX.matches(phone.trim())
    }
}

data class SosEvent(
    val eventId: String,
    val deviceId: String,
    val deviceSequence: Long,
    val protocolVersion: Int,
    val receivedAt: Instant,
    val gnssFixValid: Boolean?,
    val lastLocationSequence: Long?,
    val triggeredAt: Instant?,
    val processingState: SosEventProcessingState,
    val emergencyId: String?,
    val lastError: String?,
    val isSimulatedDemo: Boolean = false,
)

data class EmergencySession(
    val emergencyId: String,
    val eventId: String,
    val startedAt: Instant,
    val endedAt: Instant?,
    val sessionState: SosState,
    val gnssState: GnssFixType,
    val alertState: AlertDeliveryState,
    val trackingUrl: String?,
    val lastGnssSequence: Long?,
    val lastGnssFixState: GnssFixType?,
    val expiresAt: Instant?,
    val isSimulatedDemo: Boolean = false,
)

data class PendingOperation(
    val operationId: String,
    val operationType: PendingOperationType,
    val idempotencyKey: String,
    val payloadReference: String,
    val createdAt: Instant,
    val attemptCount: Int,
    val nextAttemptAt: Instant?,
    val status: PendingOperationStatus,
)
