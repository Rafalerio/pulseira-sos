package br.edu.pulseirasos.android.domain.model

import kotlinx.coroutines.flow.Flow
import java.time.Instant

object CoordinateRetentionPolicy {
    const val FIXED_RETENTION_HOURS: Long = 24L
    const val FIXED_RETENTION_MS: Long = FIXED_RETENTION_HOURS * 60L * 60L * 1000L // 86_400_000L
    const val MAX_FRESH_SAMPLE_AGE_MS: Long = 120_000L
    const val MAX_FUTURE_CLOCK_SKEW_MS: Long = 60_000L

    fun computeRetentionUntil(endedAt: Instant): Instant =
        endedAt.plusMillis(FIXED_RETENTION_MS)

    fun isReadableAt(retainUntil: Instant?, isSessionClosedOrExpired: Boolean, now: Instant): Boolean {
        if (!isSessionClosedOrExpired) return true
        // Fail-closed: ausência de retainUntil em sessão encerrada/expirada bloqueia leitura
        if (retainUntil == null) return false
        return now.isBefore(retainUntil)
    }

    fun isEligibleForPurge(retainUntil: Instant?, isSessionClosedOrExpired: Boolean, now: Instant): Boolean {
        if (!isSessionClosedOrExpired || retainUntil == null) return false
        return !now.isBefore(retainUntil)
    }
}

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

enum class PhoneLocationState {
    UNKNOWN,
    INACTIVE_OUTSIDE_SOS,
    WAITING_PROVIDER,
    VALID,
    STALE,
    UNAVAILABLE,
    PERMISSION_DENIED,
    PROVIDER_DISABLED,
    ;

    fun isUsableFix(): Boolean = this == VALID
}

enum class PhoneLocationAvailability {
    AVAILABLE,
    PERMISSION_DENIED,
    PROVIDER_DISABLED,
    UNAVAILABLE,
}

enum class LocationCaptureState {
    INACTIVE,
    STARTING,
    CAPTURING,
    DEGRADED_NO_PERMISSION,
    DEGRADED_PROVIDER_DISABLED,
    DEGRADED_UNAVAILABLE,
    DEGRADED_SERVICE_RESTRICTED,
    STOPPED,
}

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
    ALERT_FAILED,
    FAILED,
}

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
    CANCELLED,
    FAILED,
}

enum class LocationSyncStatus {
    PENDING_BACKEND,
    PUBLISHED_DEMO_MOCK,
    PUBLISHED_REMOTE,
    FAILED,
}

sealed interface LocationValidationResult {
    data object Valid : LocationValidationResult
    data class Invalid(val reason: String) : LocationValidationResult
}

/**
 * Exceção tipada de domínio para distinguir desligamento explícito do GPS/localização do aparelho
 * durante uma sessão SOS ativa de outras falhas transitórias do provedor.
 */
class LocationProviderDisabledException(
    message: String = "Serviço de localização do smartphone desativado",
) : IllegalStateException(message)

data class LocationRequestConfig(
    val intervalMs: Long = 5_000L,
    val minUpdateIntervalMs: Long = 2_000L,
    val maxInitialAgeMs: Long = CoordinateRetentionPolicy.MAX_FRESH_SAMPLE_AGE_MS,
)

/**
 * Amostra de posição capturada pelo provedor do smartphone Android exclusivamente
 * durante uma sessão SOS ativa (`Docs/Pulseira_SOS_Android_v1.2.md` §8.3 e §8.6).
 *
 * Representa a posição do telefone associado, podendo divergir da posição física da pulseira.
 * `isMock == true` é rejeitado fora do fluxo explícito `DEMO / MOCK`.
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
    fun ageMillis(referenceTime: Instant = receivedAt): Long =
        (referenceTime.toEpochMilli() - capturedAt.toEpochMilli()).coerceAtLeast(0L)

    fun isStale(
        maxAgeMs: Long = CoordinateRetentionPolicy.MAX_FRESH_SAMPLE_AGE_MS,
        referenceTime: Instant = receivedAt,
    ): Boolean = ageMillis(referenceTime) > maxAgeMs

    fun validate(
        allowMockInDemo: Boolean = false,
        maxFutureSkewMs: Long = CoordinateRetentionPolicy.MAX_FUTURE_CLOCK_SKEW_MS,
    ): LocationValidationResult {
        if (sequence < 0L) {
            return LocationValidationResult.Invalid("Sequência de localização negativa")
        }
        if (isMock && !allowMockInDemo) {
            return LocationValidationResult.Invalid("Amostra simulada (isMock=true) rejeitada fora do modo DEMO/MOCK")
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
        if (capturedAt.toEpochMilli() <= 0L || receivedAt.toEpochMilli() <= 0L) {
            return LocationValidationResult.Invalid("Timestamp de localização inválido (<= 0)")
        }
        if (capturedAt.toEpochMilli() > receivedAt.toEpochMilli() + maxFutureSkewMs) {
            return LocationValidationResult.Invalid("Timestamp inconsistente: capturedAt no futuro em relação a receivedAt")
        }
        return LocationValidationResult.Valid
    }
}

/**
 * Abstração de domínio para o provedor de localização do smartphone (`v1.2 §8.4`).
 * Livre de dependências diretas do Google Play services.
 */
interface PhoneLocationProvider {
    fun currentAvailability(): PhoneLocationAvailability
    fun observeLocation(config: LocationRequestConfig = LocationRequestConfig()): Flow<PhoneLocationSample>
    suspend fun lastKnownLocation(maxAgeMs: Long = CoordinateRetentionPolicy.MAX_FRESH_SAMPLE_AGE_MS): PhoneLocationSample?

    /**
     * Verificação pontual da localização atual do smartphone sem iniciar captura contínua.
     */
    suspend fun requestCurrentLocation(timeoutMs: Long = 12_000L): Result<PhoneLocationSample> {
        val availability = currentAvailability()
        if (availability == PhoneLocationAvailability.PERMISSION_DENIED) {
            return Result.failure(SecurityException("Permita o acesso à localização"))
        }
        if (availability != PhoneLocationAvailability.AVAILABLE) {
            return Result.failure(IllegalStateException("Ative a localização do celular"))
        }
        val cached = lastKnownLocation()
        return if (cached != null) {
            Result.success(cached)
        } else {
            Result.failure(IllegalStateException("Localização ainda indisponível no momento"))
        }
    }
}

/**
 * Pulseira cadastrada localmente (`v1.2 §10.1`), separando explicitamente:
 * - `deviceId`: identificador lógico da pulseira;
 * - `bluetoothAddress`: endereço físico Bluetooth (MAC) quando disponível na plataforma.
 */
data class PairedDevice(
    val deviceId: String,
    val displayName: String,
    val bluetoothAddress: String? = null,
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
    val phoneE164: String = "",
    val isVerified: Boolean,
    val notificationOptIn: Boolean,
    val isPrimary: Boolean,
    val email: String = "",
) {
    val primaryChannelAddress: String
        get() = email.trim().ifBlank { phoneE164.trim() }

    companion object {
        private val E164_REGEX = Regex("^\\+[1-9]\\d{7,14}$")
        private val EMAIL_REGEX = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]{2,}$")

        fun isValidE164(phone: String): Boolean = E164_REGEX.matches(phone.trim())

        fun isValidEmail(email: String): Boolean {
            val clean = email.trim()
            return clean.length in 5..254 && EMAIL_REGEX.matches(clean)
        }
    }
}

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
    val coordinateRetentionUntil: Instant? = null,
    val isSimulatedDemo: Boolean = false,
)

data class PersistedLocationSample(
    val sampleId: String,
    val emergencyId: String,
    val eventId: String,
    val sequence: Long,
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float?,
    val capturedAt: Instant,
    val receivedAt: Instant,
    val provider: String?,
    val isMock: Boolean,
    val origin: LocationOrigin = LocationOrigin.PHONE,
    val syncStatus: LocationSyncStatus,
    val retainUntil: Instant? = null,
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
