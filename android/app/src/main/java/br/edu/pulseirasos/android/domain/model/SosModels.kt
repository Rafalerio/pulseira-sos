package br.edu.pulseirasos.android.domain.model

import kotlinx.coroutines.flow.Flow
import java.time.Instant

/**
 * Estados principais da máquina SOS conforme `Docs/Pulseira_SOS_Android_v1.2.md` §7.1.
 */
enum class SosState {
    IDLE,
    MONITORING,
    TRIGGER_RECEIVED,
    LOCAL_EVENT_SAVED,
    SESSION_CREATING,
    SESSION_CREATED,
    WAITING_LOCATION,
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
 * Estado de prontidão do aplicativo conforme `Docs/Pulseira_SOS_Android_v1.2.md` §11.1.D.
 */
enum class ReadinessStatus {
    READY,
    NOT_READY,
    BLUETOOTH_DISABLED,
    DEVICE_DISCONNECTED,
    LOCATION_UNAVAILABLE,
    LOCATION_STALE,
    NETWORK_UNAVAILABLE,
    MONITORING_INTERRUPTED,
}

/**
 * Estado do provedor de localização do smartphone Android (`v1.2 §8`).
 * A localização nunca é capturada antes de uma sessão SOS ativa.
 */
enum class PhoneLocationState {
    UNKNOWN,
    INACTIVE_OUTSIDE_SOS,
    WAITING_PROVIDER,
    VALID,
    STALE,
    PERMISSION_DENIED,
    PROVIDER_DISABLED,
    ;

    fun isUsableFix(): Boolean = this == VALID
}

/**
 * Origem explícita da localização conforme `v1.2 §0.2.6` e `§8.6`.
 * A pulseira (Arduino Uno R3) NÃO possui GPS/GNSS; a única fonte é o smartphone associado.
 */
enum class LocationOrigin {
    PHONE,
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
 * Níveis distintos de confirmação para não confundir ACK BLE com entrega remota (`v1.2 §13.1`).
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
    PUBLISH_PHONE_LOCATION,
    SEND_BLE_ACK,
    CLOSE_SESSION,
    PURGE_EXPIRED_COORDINATES,
}

enum class PendingOperationStatus {
    PENDING,
    IN_PROGRESS,
    COMPLETED,
    FAILED,
}

sealed interface LocationValidationResult {
    data object Valid : LocationValidationResult
    data class Invalid(val reason: String) : LocationValidationResult
}

/**
 * Amostra de posição capturada pelo provedor de localização do smartphone Android
 * exclusivamente durante uma sessão SOS ativa (`Docs/Pulseira_SOS_Android_v1.2.md` §8.3 e §8.6).
 *
 * Representa a posição do telefone associado, nunca a posição física da pulseira.
 * `isMock == true` é rejeitado no fluxo de produção (`allowMockInDemo = false`).
 */
data class PhoneLocationSample(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float?,
    val capturedAt: Instant,
    val receivedAt: Instant,
    val provider: String?,
    val isMock: Boolean,
    val origin: LocationOrigin = LocationOrigin.PHONE,
    val sequence: Long = 0L,
    val sessionEventId: String? = null,
) {
    fun validate(allowMockInDemo: Boolean = false): LocationValidationResult {
        if (sequence < 0L) {
            return LocationValidationResult.Invalid("Sequência de localização negativa")
        }
        if (isMock && !allowMockInDemo) {
            return LocationValidationResult.Invalid("Amostra simulada (isMock=true) rejeitada fora do modo DEMO")
        }
        if (!latitude.isFinite() || latitude < -90.0 || latitude > 90.0) {
            return LocationValidationResult.Invalid("Latitude fora da faixa [-90, 90]")
        }
        if (!longitude.isFinite() || longitude < -180.0 || longitude > 180.0) {
            return LocationValidationResult.Invalid("Longitude fora da faixa [-180, 180]")
        }
        if (accuracyMeters != null && (!accuracyMeters.isFinite() || accuracyMeters <= 0f)) {
            return LocationValidationResult.Invalid("Precisão deve ser positiva e finita quando informada")
        }
        if (capturedAt.epochSecond <= 0L || receivedAt.epochSecond <= 0L) {
            return LocationValidationResult.Invalid("Timestamp de localização inválido")
        }
        return LocationValidationResult.Valid
    }
}

/**
 * Abstração de domínio para o provedor de localização do smartphone (`v1.2 §8.4`).
 * A implementação Android real (`FusedLocationProviderClient` + FGS `location`) pertence à Etapa 04.
 */
interface PhoneLocationProvider {
    fun observeLocation(): Flow<PhoneLocationSample>
    suspend fun lastKnownLocation(): PhoneLocationSample?
}

data class PairedDevice(
    val deviceId: String,
    val displayName: String,
    val associationId: String?,
    val lastKnownBattery: Int?,
    val lastPhoneLocationState: PhoneLocationState,
    val lastPhoneLocationReceivedAt: Instant?,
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

/**
 * Evento físico de emergência recebido via BLE (`v1.2 §3.5` e `§10.1`).
 * Não contém coordenadas nem estado de GPS da pulseira.
 */
data class SosEvent(
    val eventId: String,
    val deviceId: String,
    val deviceSequence: Long,
    val protocolVersion: Int,
    val receivedAt: Instant,
    val locationAvailable: Boolean?,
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
    val phoneLocationState: PhoneLocationState,
    val alertState: AlertDeliveryState,
    val trackingUrl: String?,
    val lastLocationSequence: Long?,
    val lastPhoneLocationState: PhoneLocationState?,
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
