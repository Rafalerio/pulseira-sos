package br.edu.pulseirasos.android.data.repository

import br.edu.pulseirasos.android.data.local.dao.EmergencyContactDao
import br.edu.pulseirasos.android.data.local.dao.EmergencySessionDao
import br.edu.pulseirasos.android.data.local.dao.PairedDeviceDao
import br.edu.pulseirasos.android.data.local.dao.PendingOperationDao
import br.edu.pulseirasos.android.data.local.dao.SosEventDao
import br.edu.pulseirasos.android.data.mapper.toDomain
import br.edu.pulseirasos.android.data.mapper.toEntity
import br.edu.pulseirasos.android.domain.model.AlertDeliveryState
import br.edu.pulseirasos.android.domain.model.ConnectionState
import br.edu.pulseirasos.android.domain.model.EmergencyContact
import br.edu.pulseirasos.android.domain.model.EmergencySession
import br.edu.pulseirasos.android.domain.model.GnssSample
import br.edu.pulseirasos.android.domain.model.PairedDevice
import br.edu.pulseirasos.android.domain.model.PendingOperation
import br.edu.pulseirasos.android.domain.model.SosEvent
import br.edu.pulseirasos.android.domain.repository.AlertGatewayMode
import br.edu.pulseirasos.android.domain.repository.BackendCreateSessionRequest
import br.edu.pulseirasos.android.domain.repository.BackendCreateSessionResponse
import br.edu.pulseirasos.android.domain.repository.BleLinkContract
import br.edu.pulseirasos.android.domain.repository.BleLinkStatus
import br.edu.pulseirasos.android.domain.repository.ContactRepository
import br.edu.pulseirasos.android.domain.repository.DeviceRepository
import br.edu.pulseirasos.android.domain.repository.EmergencyBackendContract
import br.edu.pulseirasos.android.domain.repository.SosHistoryRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map

class RoomDeviceRepository(
    private val dao: PairedDeviceDao,
) : DeviceRepository {
    override fun observeDevices(): Flow<List<PairedDevice>> =
        dao.observeAll().map { list -> list.map { it.toDomain() } }

    override fun observePrimaryDevice(): Flow<PairedDevice?> =
        dao.observePrimary().map { it?.toDomain() }

    override suspend fun saveDevice(device: PairedDevice) {
        dao.upsert(device.toEntity())
        if (device.isPrimary) {
            dao.clearOtherPrimaries(device.deviceId)
        }
    }

    override suspend fun removeDevice(deviceId: String) {
        dao.deleteById(deviceId)
    }
}

class RoomContactRepository(
    private val dao: EmergencyContactDao,
) : ContactRepository {
    override fun observeContacts(): Flow<List<EmergencyContact>> =
        dao.observeAll().map { list -> list.map { it.toDomain() } }

    override fun observePrimaryContact(): Flow<EmergencyContact?> =
        dao.observePrimary().map { it?.toDomain() }

    override suspend fun saveContact(contact: EmergencyContact) {
        dao.upsertAndEnsurePrimary(contact.toEntity())
    }

    override suspend fun setPrimaryContact(contactId: String) {
        dao.markPrimary(contactId)
    }

    override suspend fun removeContact(contactId: String) {
        dao.deleteById(contactId)
    }
}

class RoomSosHistoryRepository(
    private val eventDao: SosEventDao,
    private val sessionDao: EmergencySessionDao,
    private val pendingDao: PendingOperationDao,
) : SosHistoryRepository {
    override fun observeEvents(): Flow<List<SosEvent>> =
        eventDao.observeAll().map { list -> list.map { it.toDomain() } }

    override fun observeSessions(): Flow<List<EmergencySession>> =
        sessionDao.observeAll().map { list -> list.map { it.toDomain() } }

    override fun observePendingOperations(): Flow<List<PendingOperation>> =
        pendingDao.observeAll().map { list -> list.map { it.toDomain() } }

    override suspend fun saveEvent(event: SosEvent) {
        eventDao.upsert(event.toEntity())
    }

    override suspend fun saveSession(session: EmergencySession) {
        sessionDao.upsert(session.toEntity())
    }

    override suspend fun enqueuePendingOperation(operation: PendingOperation) {
        pendingDao.upsert(operation.toEntity())
    }
}

/**
 * Placeholder BLE explícito para a Etapa 02 enquanto UUIDs GATT e protocolo binário
 * do firmware Arduino ainda não estão definidos (`Docs/Pulseira_SOS_Android_v1.1.md` §16).
 */
class UnconfiguredBleLinkContract(
    private val isDemoMode: Boolean,
) : BleLinkContract {
    private val _linkStatus = MutableStateFlow(
        BleLinkStatus(
            isContractConfigured = false,
            connectionState = ConnectionState.DISCONNECTED,
            statusNote = if (isDemoMode) {
                "DEMO: integração física BLE não configurada (somente simulação local disponível)"
            } else {
                "Contrato BLE/UUIDs pendente de definição com firmware Arduino"
            },
        ),
    )
    override val linkStatus: StateFlow<BleLinkStatus> = _linkStatus.asStateFlow()

    override suspend fun sendAck(eventId: String): Result<Unit> =
        Result.failure(IllegalStateException("Contrato BLE físico ainda não implementado na Etapa 02"))
}

/**
 * Contrato de backend para a Etapa 02:
 * - Em `demo`: utiliza simulação local explícita (`MockAlertGateway`), sem chamadas de rede reais.
 * - Em `debug`/`release`: sinaliza que o backend confiável real ainda está pendente.
 */
class Stage2EmergencyBackendContract(
    private val isDemoMode: Boolean,
) : EmergencyBackendContract {
    override val isRealBackendConfigured: Boolean = false
    override val gatewayMode: AlertGatewayMode =
        if (isDemoMode) AlertGatewayMode.DEMO_MOCK else AlertGatewayMode.UNCONFIGURED

    override suspend fun createEmergency(request: BackendCreateSessionRequest): Result<BackendCreateSessionResponse> {
        if (!isDemoMode) {
            return Result.failure(
                IllegalStateException("Backend confiável não configurado nesta etapa (Etapa 02)"),
            )
        }
        return Result.success(
            BackendCreateSessionResponse(
                emergencyId = "demo-session-${request.eventId}",
                trackingUrl = null,
                alertState = AlertDeliveryState.ALERT_PENDING,
                isSimulatedDemo = true,
            ),
        )
    }

    override suspend fun publishLocation(emergencyId: String, sample: GnssSample): Result<Unit> {
        if (!isDemoMode) {
            return Result.failure(
                IllegalStateException("Backend confiável não configurado nesta etapa (Etapa 02)"),
            )
        }
        return Result.success(Unit)
    }

    override suspend fun requestCloseEmergency(emergencyId: String): Result<Unit> {
        if (!isDemoMode) {
            return Result.failure(
                IllegalStateException("Backend confiável não configurado nesta etapa (Etapa 02)"),
            )
        }
        return Result.success(Unit)
    }
}
