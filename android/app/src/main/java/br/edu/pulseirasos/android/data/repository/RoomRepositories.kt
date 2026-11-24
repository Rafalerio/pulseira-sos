package br.edu.pulseirasos.android.data.repository

import br.edu.pulseirasos.android.data.local.dao.EmergencyContactDao
import br.edu.pulseirasos.android.data.local.dao.EmergencySessionDao
import br.edu.pulseirasos.android.data.local.dao.PairedDeviceDao
import br.edu.pulseirasos.android.data.local.dao.PendingOperationDao
import br.edu.pulseirasos.android.data.local.dao.SosEventDao
import br.edu.pulseirasos.android.data.mapper.toDomain
import br.edu.pulseirasos.android.data.mapper.toEntity
import br.edu.pulseirasos.android.domain.model.AlertDeliveryState
import br.edu.pulseirasos.android.domain.model.EmergencyContact
import br.edu.pulseirasos.android.domain.model.EmergencySession
import br.edu.pulseirasos.android.domain.model.PairedDevice
import br.edu.pulseirasos.android.domain.model.PendingOperation
import br.edu.pulseirasos.android.domain.model.PhoneLocationSample
import br.edu.pulseirasos.android.domain.model.SosEvent
import br.edu.pulseirasos.android.domain.repository.AlertGatewayMode
import br.edu.pulseirasos.android.domain.repository.BackendCreateSessionRequest
import br.edu.pulseirasos.android.domain.repository.BackendCreateSessionResponse
import br.edu.pulseirasos.android.domain.repository.ContactRepository
import br.edu.pulseirasos.android.domain.repository.DeviceRepository
import br.edu.pulseirasos.android.domain.repository.EmergencyBackendContract
import br.edu.pulseirasos.android.domain.repository.SosHistoryRepository
import kotlinx.coroutines.flow.Flow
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

    override suspend fun getEventById(eventId: String): SosEvent? =
        eventDao.getById(eventId)?.toDomain()

    override suspend fun getLastDeviceSequence(deviceId: String): Long? =
        eventDao.maxSequenceForDevice(deviceId)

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
 * Contrato de backend para a Etapa 03 (`v1.2 §9.6–9.7`):
 * - Em `demo`: utiliza `MockAlertGateway` local explícito, sem chamadas de rede nem envio real de WhatsApp.
 * - Em `debug`/`release`: sinaliza que o backend remoto confiável ainda não está integrado nesta etapa.
 */
class Stage3EmergencyBackendContract(
    private val isDemoMode: Boolean,
) : EmergencyBackendContract {
    override val isRealBackendConfigured: Boolean = false
    override val gatewayMode: AlertGatewayMode =
        if (isDemoMode) AlertGatewayMode.DEMO_MOCK else AlertGatewayMode.UNCONFIGURED

    override suspend fun createEmergency(request: BackendCreateSessionRequest): Result<BackendCreateSessionResponse> {
        if (!isDemoMode) {
            return Result.failure(
                IllegalStateException("Backend remoto confiável não integrado nesta etapa (Etapa 03)"),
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

    override suspend fun publishLocation(emergencyId: String, sample: PhoneLocationSample): Result<Unit> {
        if (!isDemoMode) {
            return Result.failure(
                IllegalStateException("Backend remoto confiável não integrado nesta etapa (Etapa 03)"),
            )
        }
        return Result.success(Unit)
    }

    override suspend fun requestCloseEmergency(emergencyId: String): Result<Unit> {
        if (!isDemoMode) {
            return Result.failure(
                IllegalStateException("Backend remoto confiável não integrado nesta etapa (Etapa 03)"),
            )
        }
        return Result.success(Unit)
    }
}
