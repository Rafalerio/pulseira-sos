package br.edu.pulseirasos.android.domain.repository

import br.edu.pulseirasos.android.domain.model.AlertDeliveryState
import br.edu.pulseirasos.android.domain.model.ConnectionState
import br.edu.pulseirasos.android.domain.model.EmergencyContact
import br.edu.pulseirasos.android.domain.model.EmergencySession
import br.edu.pulseirasos.android.domain.model.PairedDevice
import br.edu.pulseirasos.android.domain.model.PendingOperation
import br.edu.pulseirasos.android.domain.model.PersistedLocationSample
import br.edu.pulseirasos.android.domain.model.PhoneLocationSample
import br.edu.pulseirasos.android.domain.model.PhoneLocationState
import br.edu.pulseirasos.android.domain.model.SosEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import java.time.Instant

interface DeviceRepository {
    fun observeDevices(): Flow<List<PairedDevice>>
    fun observePrimaryDevice(): Flow<PairedDevice?>
    suspend fun saveDevice(device: PairedDevice)
    suspend fun removeDevice(deviceId: String)
}

interface ContactRepository {
    fun observeContacts(): Flow<List<EmergencyContact>>
    fun observePrimaryContact(): Flow<EmergencyContact?>
    suspend fun saveContact(contact: EmergencyContact)
    suspend fun setPrimaryContact(contactId: String)
    suspend fun removeContact(contactId: String)
}

interface SosHistoryRepository {
    fun observeEvents(): Flow<List<SosEvent>>
    fun observeSessions(): Flow<List<EmergencySession>>
    fun observePendingOperations(): Flow<List<PendingOperation>>
    suspend fun getEventById(eventId: String): SosEvent?
    suspend fun getSessionById(emergencyId: String): EmergencySession?
    suspend fun getLastDeviceSequence(deviceId: String): Long?
    suspend fun saveEvent(event: SosEvent)
    suspend fun saveSession(session: EmergencySession)
    suspend fun saveLocationSample(sample: PersistedLocationSample)
    suspend fun getReadableLocationSamples(emergencyId: String, now: Instant): List<PersistedLocationSample>
    suspend fun finalizeSessionAndApplyRetention(
        emergencyId: String,
        closedOrExpiredAt: Instant,
        expiredByTimeout: Boolean,
    ): EmergencySession?

    suspend fun purgeExpiredCoordinates(now: Instant): Int
    suspend fun enqueuePendingOperation(operation: PendingOperation)

    suspend fun getPendingSamplesForEvent(eventId: String): List<PersistedLocationSample> = emptyList()
    suspend fun updateLocationSampleSyncStatus(sampleId: String, syncStatus: br.edu.pulseirasos.android.domain.model.LocationSyncStatus) = Unit
    suspend fun promoteOfflineSessionToRemote(
        eventId: String,
        localEmergencyId: String,
        remoteEmergencyId: String,
        trackingUrl: String?,
        alertState: AlertDeliveryState,
    ) = Unit

    suspend fun completePendingOperationsByIdempotencyKey(idempotencyKey: String) = Unit
}

data class BleLinkStatus(
    val isContractConfigured: Boolean = false,
    val isSimulatedDemo: Boolean = false,
    val transportModeLabel: String = "Bluetooth Classic SPP (HC-06)",
    val phaseName: String = "DISCONNECTED",
    val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
    val connectedDeviceId: String? = null,
    val connectedBluetoothAddress: String? = null,
    val statusNote: String = "Aguardando associação e conexão Bluetooth Classic SPP com a pulseira",
    val acksSentCount: Int = 0,
    val lastAckedEventId: String? = null,
)

interface BleLinkContract {
    val linkStatus: StateFlow<BleLinkStatus>
    suspend fun sendAck(eventId: String): Result<Unit>
}

enum class AlertGatewayMode {
    UNCONFIGURED,
    DEMO_MOCK,
    FIREBASE_REALTIME,
    TRUSTED_BACKEND,
}

data class ContactVerificationRequestOutcome(
    val verificationId: String,
    val expiresAtMs: Long,
    val maxAttempts: Int,
)

interface ContactVerificationContract {
    suspend fun syncContactToBackend(contact: EmergencyContact): Result<EmergencyContact>
    suspend fun requestVerification(contactId: String): Result<ContactVerificationRequestOutcome>
    suspend fun confirmVerification(
        contactId: String,
        verificationId: String,
        code: String,
    ): Result<Boolean>
}

data class BackendCreateSessionRequest(
    val deviceId: String,
    val eventId: String,
    val protocolVersion: Int,
    val deviceSequence: Long,
    val contactId: String,
    val deviceName: String? = null,
    val batteryPercentage: Int? = null,
    val existingTrackingUrl: String? = null,
)

data class BackendCreateSessionResponse(
    val emergencyId: String,
    val trackingUrl: String?,
    val alertState: AlertDeliveryState,
    val isSimulatedDemo: Boolean,
)

/**
 * Abstração de backend desacoplada de Firebase/HTTP (`Docs/Pulseira_SOS_Android_v1.2.md` §9.7).
 * Nunca simula confirmação remota real quando o backend ainda não está configurado.
 */
interface EmergencyBackendContract {
    val isRealBackendConfigured: Boolean
    val gatewayMode: AlertGatewayMode
    suspend fun createEmergency(request: BackendCreateSessionRequest): Result<BackendCreateSessionResponse>
    suspend fun publishLocation(emergencyId: String, sample: PhoneLocationSample): Result<Unit>
    suspend fun requestCloseEmergency(emergencyId: String): Result<Unit>

    fun prepareLocalSessionTrackingUrl(
        eventId: String,
        deviceId: String,
        deviceName: String? = null,
        batteryPercentage: Int? = null,
    ): String? = null

    fun restoreActiveSessionContext(
        session: EmergencySession,
        deviceId: String,
        deviceName: String? = null,
        batteryPercentage: Int? = null,
    ) = Unit

    suspend fun syncSessionLocationState(
        emergencyId: String,
        locationState: PhoneLocationState,
        batteryPercentage: Int? = null,
    ): Result<Unit> = Result.success(Unit)

    suspend fun notifySessionExpired(emergencyId: String): Result<Unit> =
        requestCloseEmergency(emergencyId)

    suspend fun syncDeviceToBackend(device: PairedDevice): Result<Unit> = Result.success(Unit)
    suspend fun fetchAuthoritativeAlertState(emergencyId: String): AlertDeliveryState? = null
}
