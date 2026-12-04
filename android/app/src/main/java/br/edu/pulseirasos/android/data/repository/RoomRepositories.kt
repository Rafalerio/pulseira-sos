package br.edu.pulseirasos.android.data.repository

import br.edu.pulseirasos.android.data.local.dao.EmergencyContactDao
import br.edu.pulseirasos.android.data.local.dao.EmergencySessionDao
import br.edu.pulseirasos.android.data.local.dao.PairedDeviceDao
import br.edu.pulseirasos.android.data.local.dao.PendingOperationDao
import br.edu.pulseirasos.android.data.local.dao.SessionLocationSampleDao
import br.edu.pulseirasos.android.data.local.dao.SosEventDao
import br.edu.pulseirasos.android.data.mapper.toDomain
import br.edu.pulseirasos.android.data.mapper.toEntity
import br.edu.pulseirasos.android.domain.model.AlertDeliveryState
import br.edu.pulseirasos.android.domain.model.CoordinateRetentionPolicy
import br.edu.pulseirasos.android.domain.model.EmergencyContact
import br.edu.pulseirasos.android.domain.model.EmergencySession
import br.edu.pulseirasos.android.domain.model.PairedDevice
import br.edu.pulseirasos.android.domain.model.PendingOperation
import br.edu.pulseirasos.android.domain.model.PersistedLocationSample
import br.edu.pulseirasos.android.domain.model.PhoneLocationSample
import br.edu.pulseirasos.android.domain.model.PhoneLocationState
import br.edu.pulseirasos.android.domain.model.SosEvent
import br.edu.pulseirasos.android.domain.model.SosState
import br.edu.pulseirasos.android.domain.repository.AlertGatewayMode
import br.edu.pulseirasos.android.domain.repository.BackendCreateSessionRequest
import br.edu.pulseirasos.android.domain.repository.BackendCreateSessionResponse
import br.edu.pulseirasos.android.domain.repository.ContactRepository
import br.edu.pulseirasos.android.domain.repository.DeviceRepository
import br.edu.pulseirasos.android.domain.repository.EmergencyBackendContract
import br.edu.pulseirasos.android.domain.repository.SosHistoryRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.Instant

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
    private val locationSampleDao: SessionLocationSampleDao,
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

    override suspend fun getSessionById(emergencyId: String): EmergencySession? =
        sessionDao.getById(emergencyId)?.toDomain()

    override suspend fun getLastDeviceSequence(deviceId: String): Long? =
        eventDao.maxSequenceForDevice(deviceId)

    override suspend fun saveEvent(event: SosEvent) {
        eventDao.upsert(event.toEntity())
    }

    override suspend fun saveSession(session: EmergencySession) {
        sessionDao.upsert(session.toEntity())
    }

    override suspend fun saveLocationSample(sample: PersistedLocationSample) {
        locationSampleDao.upsert(sample.toEntity())
    }

    override suspend fun getReadableLocationSamples(
        emergencyId: String,
        now: Instant,
    ): List<PersistedLocationSample> {
        val session = sessionDao.getById(emergencyId)?.toDomain() ?: return emptyList()
        val isClosedOrExpired = session.sessionState == SosState.CLOSED || session.sessionState == SosState.EXPIRED
        if (!CoordinateRetentionPolicy.isReadableAt(session.coordinateRetentionUntil, isClosedOrExpired, now)) {
            return emptyList()
        }
        return locationSampleDao.getReadableSamplesForSession(emergencyId, now.toEpochMilli())
            .map { it.toDomain() }
    }

    override suspend fun finalizeSessionAndApplyRetention(
        emergencyId: String,
        closedOrExpiredAt: Instant,
        expiredByTimeout: Boolean,
    ): EmergencySession? {
        val existing = sessionDao.getById(emergencyId)?.toDomain() ?: return null
        // Regra v1.2 §12.2: para expiração, endedAt = expiresAt; retenção fixa = endedAt + 96h;
        // link público revogado imediatamente no encerramento (trackingUrl = null).
        val effectiveEndedAt = if (expiredByTimeout) {
            existing.expiresAt ?: closedOrExpiredAt
        } else {
            closedOrExpiredAt
        }
        val retentionUntil = CoordinateRetentionPolicy.computeRetentionUntil(effectiveEndedAt)
        val finalState = if (expiredByTimeout) SosState.EXPIRED else SosState.CLOSED

        val finalized = existing.copy(
            endedAt = effectiveEndedAt,
            sessionState = finalState,
            phoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
            trackingUrl = null, // Revogação imediata no encerramento
            coordinateRetentionUntil = retentionUntil,
        )
        sessionDao.upsert(finalized.toEntity())
        locationSampleDao.assignRetentionDeadline(emergencyId, retentionUntil.toEpochMilli())
        pendingDao.cancelPendingLocationUploadsForSession("sessionLocationSamples/$emergencyId/%")
        return finalized
    }

    override suspend fun purgeExpiredCoordinates(now: Instant): Int =
        locationSampleDao.deleteExpiredSamples(now.toEpochMilli())

    override suspend fun enqueuePendingOperation(operation: PendingOperation) {
        pendingDao.upsert(operation.toEntity())
    }

    override suspend fun getPendingSamplesForEvent(eventId: String): List<PersistedLocationSample> =
        locationSampleDao.getPendingSamplesForEvent(eventId).map { it.toDomain() }

    override suspend fun updateLocationSampleSyncStatus(
        sampleId: String,
        syncStatus: br.edu.pulseirasos.android.domain.model.LocationSyncStatus,
    ) {
        locationSampleDao.updateSyncStatus(sampleId, syncStatus.name)
    }

    override suspend fun promoteOfflineSessionToRemote(
        eventId: String,
        localEmergencyId: String,
        remoteEmergencyId: String,
        trackingUrl: String?,
        alertState: AlertDeliveryState,
    ) {
        val existingEvent = eventDao.getById(eventId)?.toDomain()
        if (existingEvent != null) {
            eventDao.upsert(
                existingEvent.copy(
                    processingState = br.edu.pulseirasos.android.domain.model.SosEventProcessingState.SESSION_CREATED,
                    emergencyId = remoteEmergencyId,
                    lastError = null,
                ).toEntity(),
            )
        }
        val existingLocal = sessionDao.getById(localEmergencyId)?.toDomain()
        val existingRemote = sessionDao.getById(remoteEmergencyId)?.toDomain()
        val base = existingRemote ?: existingLocal
        if (base != null) {
            sessionDao.upsert(
                base.copy(
                    emergencyId = remoteEmergencyId,
                    trackingUrl = trackingUrl ?: base.trackingUrl,
                    alertState = alertState,
                ).toEntity(),
            )
        }
        if (localEmergencyId != remoteEmergencyId && existingLocal != null) {
            sessionDao.deleteById(localEmergencyId)
        }
        locationSampleDao.reassignEmergencyId(localEmergencyId, remoteEmergencyId)
        pendingDao.completeByIdempotencyKey(eventId)
    }

    override suspend fun completePendingOperationsByIdempotencyKey(idempotencyKey: String) {
        pendingDao.completeByIdempotencyKey(idempotencyKey)
    }
}

/**
 * Contrato de backend para a Etapa 04 (`v1.2 §9.6–9.7`):
 * - `isRealBackendConfigured` permanece `false` até integração real com Firebase/backend confiável.
 * - Em `demo`: identifica-se explicitamente como `DEMO_MOCK` (`isSimulatedDemo = true`), nunca como
 *   confirmação remota real.
 * - Em `debug`/`release`: retorna `Result.failure` explícito para que eventos e coordenadas fiquem
 *   preservados na outbox local sem simular sucesso remoto.
 */
class Stage4EmergencyBackendContract(
    private val isDemoMode: Boolean,
) : EmergencyBackendContract {
    override val isRealBackendConfigured: Boolean = false
    override val gatewayMode: AlertGatewayMode =
        if (isDemoMode) AlertGatewayMode.DEMO_MOCK else AlertGatewayMode.UNCONFIGURED

    override suspend fun createEmergency(request: BackendCreateSessionRequest): Result<BackendCreateSessionResponse> {
        if (!isDemoMode) {
            return Result.failure(
                IllegalStateException("Backend remoto confiável ainda não integrado; evento preservado localmente"),
            )
        }
        return Result.success(
            BackendCreateSessionResponse(
                emergencyId = "demo-session-${request.eventId}",
                trackingUrl = "https://demo.local.invalid/s/demo-${request.eventId}",
                alertState = AlertDeliveryState.ALERT_PENDING,
                isSimulatedDemo = true,
            ),
        )
    }

    override suspend fun publishLocation(emergencyId: String, sample: PhoneLocationSample): Result<Unit> {
        if (!isDemoMode) {
            return Result.failure(
                IllegalStateException("Backend remoto confiável não integrado; coordenada retida na outbox local"),
            )
        }
        return Result.success(Unit)
    }

    override suspend fun requestCloseEmergency(emergencyId: String): Result<Unit> {
        if (!isDemoMode) {
            return Result.failure(
                IllegalStateException("Backend remoto confiável não integrado; encerramento registrado localmente"),
            )
        }
        return Result.success(Unit)
    }
}
