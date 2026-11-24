package br.edu.pulseirasos.android.domain.repository

import br.edu.pulseirasos.android.domain.model.AlertDeliveryState
import br.edu.pulseirasos.android.domain.model.ConnectionState
import br.edu.pulseirasos.android.domain.model.EmergencyContact
import br.edu.pulseirasos.android.domain.model.EmergencySession
import br.edu.pulseirasos.android.domain.model.PairedDevice
import br.edu.pulseirasos.android.domain.model.PendingOperation
import br.edu.pulseirasos.android.domain.model.PhoneLocationSample
import br.edu.pulseirasos.android.domain.model.SosEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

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
    suspend fun getLastDeviceSequence(deviceId: String): Long?
    suspend fun saveEvent(event: SosEvent)
    suspend fun saveSession(session: EmergencySession)
    suspend fun enqueuePendingOperation(operation: PendingOperation)
}

data class BleLinkStatus(
    val isContractConfigured: Boolean = false,
    val isSimulatedDemo: Boolean = false,
    val transportModeLabel: String = "GATT FÍSICO (NÃO CONFIGURADO)",
    val phaseName: String = "UNCONFIGURED",
    val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
    val connectedDeviceId: String? = null,
    val statusNote: String = "Módulo BLE externo (GATT Server) e UUIDs ainda não definidos para o Arduino Uno R3",
    val acksSentCount: Int = 0,
    val lastAckedEventId: String? = null,
)

/**
 * Abstração de alto nível observada pela camada de apresentação para status BLE e envio de ACK (`v1.2 §3.6`).
 */
interface BleLinkContract {
    val linkStatus: StateFlow<BleLinkStatus>
    suspend fun sendAck(eventId: String): Result<Unit>
}

enum class AlertGatewayMode {
    UNCONFIGURED,
    DEMO_MOCK,
}

data class BackendCreateSessionRequest(
    val deviceId: String,
    val eventId: String,
    val protocolVersion: Int,
    val deviceSequence: Long,
    val contactId: String,
)

data class BackendCreateSessionResponse(
    val emergencyId: String,
    val trackingUrl: String?,
    val alertState: AlertDeliveryState,
    val isSimulatedDemo: Boolean,
)

/**
 * Abstração de backend desacoplada de Firebase/HTTP (`Docs/Pulseira_SOS_Android_v1.2.md` §9.7).
 */
interface EmergencyBackendContract {
    val isRealBackendConfigured: Boolean
    val gatewayMode: AlertGatewayMode
    suspend fun createEmergency(request: BackendCreateSessionRequest): Result<BackendCreateSessionResponse>
    suspend fun publishLocation(emergencyId: String, sample: PhoneLocationSample): Result<Unit>
    suspend fun requestCloseEmergency(emergencyId: String): Result<Unit>
}
