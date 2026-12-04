package br.edu.pulseirasos.android.security

import br.edu.pulseirasos.android.core.ble.BleConnectionPhase
import br.edu.pulseirasos.android.core.ble.BleConnectionTarget
import br.edu.pulseirasos.android.core.ble.BleInboundNotification
import br.edu.pulseirasos.android.core.ble.BlePacketValidator
import br.edu.pulseirasos.android.core.ble.BleSosCoordinator
import br.edu.pulseirasos.android.core.ble.BleTransport
import br.edu.pulseirasos.android.core.ble.BleTransportMode
import br.edu.pulseirasos.android.core.ble.BleTransportSnapshot
import br.edu.pulseirasos.android.core.ble.ReferenceJsonBlePacketCodec
import br.edu.pulseirasos.android.core.location.FakePhoneLocationProvider
import br.edu.pulseirasos.android.core.location.NoOpSosServiceController
import br.edu.pulseirasos.android.core.location.SosLocationCoordinator
import br.edu.pulseirasos.android.core.notification.RecordingSosNotificationController
import br.edu.pulseirasos.android.data.remote.HttpUrlConnectionTrustedBackendApiClient
import br.edu.pulseirasos.android.domain.model.AlertDeliveryState
import br.edu.pulseirasos.android.domain.model.ConnectionState
import br.edu.pulseirasos.android.domain.model.CoordinateRetentionPolicy
import br.edu.pulseirasos.android.domain.model.EmergencySession
import br.edu.pulseirasos.android.domain.model.LocationSyncStatus
import br.edu.pulseirasos.android.domain.model.PairedDevice
import br.edu.pulseirasos.android.domain.model.PendingOperation
import br.edu.pulseirasos.android.domain.model.PendingOperationStatus
import br.edu.pulseirasos.android.domain.model.PersistedLocationSample
import br.edu.pulseirasos.android.domain.model.PhoneLocationAvailability
import br.edu.pulseirasos.android.domain.model.PhoneLocationSample
import br.edu.pulseirasos.android.domain.model.PhoneLocationState
import br.edu.pulseirasos.android.domain.model.SosEvent
import br.edu.pulseirasos.android.domain.model.SosState
import br.edu.pulseirasos.android.domain.repository.AlertGatewayMode
import br.edu.pulseirasos.android.domain.repository.BackendCreateSessionRequest
import br.edu.pulseirasos.android.domain.repository.BackendCreateSessionResponse
import br.edu.pulseirasos.android.domain.repository.EmergencyBackendContract
import br.edu.pulseirasos.android.domain.repository.SosHistoryRepository
import br.edu.pulseirasos.android.domain.statemachine.SosAction
import br.edu.pulseirasos.android.domain.statemachine.SosStateMachine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class Tarefa09SecurityAndIntegrationTest {

    @Test
    fun `TrustedBackendApiClient rejects insecure HTTP outside local dev and rejects path traversal segments`() = runTest {
        assertNull(HttpUrlConnectionTrustedBackendApiClient.normalizeBaseUrl("http://api.pulseira.edu.br", allowHttpLocalDev = false))
        assertNull(HttpUrlConnectionTrustedBackendApiClient.normalizeBaseUrl("http://10.0.2.2:8080", allowHttpLocalDev = false))
        assertNull(HttpUrlConnectionTrustedBackendApiClient.normalizeBaseUrl("UNCONFIGURED", allowHttpLocalDev = true))
        assertNull(HttpUrlConnectionTrustedBackendApiClient.normalizeBaseUrl("DEMO_MOCK_LOCAL", allowHttpLocalDev = true))
        assertEquals(
            "https://api.pulseira.edu.br",
            HttpUrlConnectionTrustedBackendApiClient.normalizeBaseUrl("https://api.pulseira.edu.br/", allowHttpLocalDev = false),
        )
        assertEquals(
            "http://10.0.2.2:8080",
            HttpUrlConnectionTrustedBackendApiClient.normalizeBaseUrl("http://10.0.2.2:8080/", allowHttpLocalDev = true),
        )

        assertEquals("contact-1_A", HttpUrlConnectionTrustedBackendApiClient.encodePathSegment("contact-1_A"))
        assertNull(HttpUrlConnectionTrustedBackendApiClient.encodePathSegment("../victim"))
        assertNull(HttpUrlConnectionTrustedBackendApiClient.encodePathSegment("a/b"))
        assertNull(HttpUrlConnectionTrustedBackendApiClient.encodePathSegment(""))

        val client = HttpUrlConnectionTrustedBackendApiClient("https://api.pulseira.edu.br")
        assertTrue(client.requestContactVerification("jwt-owner", "../admin").isFailure)
        assertTrue(client.closeEmergency("jwt-owner", "sos/../../x").isFailure)
    }

    @Test
    fun `offline physical bracelet SOS persists before ACK, recovers outbox on reconnect, and revokes trackingUrl on close`() =
        runTest(UnconfinedTestDispatcher()) {
            var now = Instant.parse("2026-12-04T00:00:00Z")
            var online = false
            val timeline = mutableListOf<String>()
            val publishedLocations = mutableListOf<Pair<String, Double>>()
            val closedRemoteIds = mutableListOf<String>()

            val eventsMap = linkedMapOf<String, SosEvent>()
            val sessionsMap = linkedMapOf<String, EmergencySession>()
            val samples = mutableListOf<PersistedLocationSample>()
            val pendingOps = linkedMapOf<String, PendingOperation>()

            val devicesFlow = MutableStateFlow(
                listOf(
                    PairedDevice(
                        deviceId = "PULSEIRA-98D331F512AB",
                        displayName = "Pulseira HC-06",
                        bluetoothAddress = "98:D3:31:F5:12:AB",
                        associationId = null,
                        lastKnownBattery = 88,
                        lastPhoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
                        lastPhoneLocationReceivedAt = null,
                        lastSeenAt = now,
                        connectionState = ConnectionState.CONNECTED,
                        firmwareVersion = "1.0",
                        isPrimary = true,
                        isSimulatedDemo = false,
                    ),
                ),
            )
            val deviceRepo = object : br.edu.pulseirasos.android.domain.repository.DeviceRepository {
                override fun observeDevices(): Flow<List<PairedDevice>> = devicesFlow
                override fun observePrimaryDevice(): Flow<PairedDevice?> = devicesFlow.map { it.firstOrNull { d -> d.isPrimary } }
                override suspend fun saveDevice(device: PairedDevice) = Unit
                override suspend fun removeDevice(deviceId: String) = Unit
            }
            val contactRepo = object : br.edu.pulseirasos.android.domain.repository.ContactRepository {
                override fun observeContacts() = MutableStateFlow(emptyList<br.edu.pulseirasos.android.domain.model.EmergencyContact>())
                override fun observePrimaryContact() = MutableStateFlow<br.edu.pulseirasos.android.domain.model.EmergencyContact?>(null)
                override suspend fun saveContact(contact: br.edu.pulseirasos.android.domain.model.EmergencyContact) = Unit
                override suspend fun setPrimaryContact(contactId: String) = Unit
                override suspend fun removeContact(contactId: String) = Unit
            }
            val historyRepo = object : SosHistoryRepository {
                override fun observeEvents(): Flow<List<SosEvent>> = MutableStateFlow(eventsMap.values.toList())
                override fun observeSessions(): Flow<List<EmergencySession>> = MutableStateFlow(sessionsMap.values.toList())
                override fun observePendingOperations(): Flow<List<PendingOperation>> = MutableStateFlow(pendingOps.values.toList())
                override suspend fun getEventById(eventId: String): SosEvent? = eventsMap[eventId]
                override suspend fun getSessionById(emergencyId: String): EmergencySession? = sessionsMap[emergencyId]
                override suspend fun getLastDeviceSequence(deviceId: String): Long? =
                    eventsMap.values.filter { it.deviceId == deviceId }.maxOfOrNull { it.deviceSequence }

                override suspend fun saveEvent(event: SosEvent) {
                    timeline += "SAVE_EVENT:${event.eventId}:${event.processingState}"
                    eventsMap[event.eventId] = event
                }

                override suspend fun saveSession(session: EmergencySession) {
                    sessionsMap[session.emergencyId] = session
                }

                override suspend fun saveLocationSample(sample: PersistedLocationSample) {
                    samples += sample
                }

                override suspend fun getPendingSamplesForEvent(eventId: String): List<PersistedLocationSample> =
                    samples.filter { it.eventId == eventId && it.syncStatus == LocationSyncStatus.PENDING_BACKEND }

                override suspend fun updateLocationSampleSyncStatus(
                    sampleId: String,
                    syncStatus: LocationSyncStatus,
                ) {
                    val idx = samples.indexOfFirst { it.sampleId == sampleId }
                    if (idx >= 0) samples[idx] = samples[idx].copy(syncStatus = syncStatus)
                }

                override suspend fun promoteOfflineSessionToRemote(
                    eventId: String,
                    localEmergencyId: String,
                    remoteEmergencyId: String,
                    trackingUrl: String?,
                    alertState: AlertDeliveryState,
                ) {
                    sessionsMap.remove(localEmergencyId)?.let { old ->
                        sessionsMap[remoteEmergencyId] = old.copy(
                            emergencyId = remoteEmergencyId,
                            trackingUrl = trackingUrl,
                            alertState = alertState,
                        )
                    }
                    samples.replaceAll { s ->
                        if (s.emergencyId == localEmergencyId) s.copy(emergencyId = remoteEmergencyId) else s
                    }
                    pendingOps[eventId]?.let { pendingOps[eventId] = it.copy(status = PendingOperationStatus.COMPLETED) }
                }

                override suspend fun getReadableLocationSamples(emergencyId: String, now: Instant): List<PersistedLocationSample> =
                    samples.filter {
                        it.emergencyId == emergencyId &&
                            (it.retainUntil == null || now.isBefore(it.retainUntil))
                    }

                override suspend fun finalizeSessionAndApplyRetention(
                    emergencyId: String,
                    closedOrExpiredAt: Instant,
                    expiredByTimeout: Boolean,
                ): EmergencySession? {
                    val cur = sessionsMap[emergencyId] ?: return null
                    val retentionUntil = CoordinateRetentionPolicy.computeRetentionUntil(closedOrExpiredAt)
                    val finalized = cur.copy(
                        endedAt = closedOrExpiredAt,
                        sessionState = if (expiredByTimeout) SosState.EXPIRED else SosState.CLOSED,
                        phoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
                        trackingUrl = null,
                        coordinateRetentionUntil = retentionUntil,
                    )
                    sessionsMap[emergencyId] = finalized
                    samples.replaceAll { s -> if (s.emergencyId == emergencyId) s.copy(retainUntil = retentionUntil) else s }
                    return finalized
                }

                override suspend fun purgeExpiredCoordinates(now: Instant): Int = 0
                override suspend fun enqueuePendingOperation(operation: PendingOperation) {
                    pendingOps[operation.idempotencyKey] = operation
                }
            }

            val backendContract = object : EmergencyBackendContract {
                override val isRealBackendConfigured: Boolean = true
                override val gatewayMode: AlertGatewayMode = AlertGatewayMode.TRUSTED_BACKEND
                override fun prepareLocalSessionTrackingUrl(
                    eventId: String,
                    deviceId: String,
                    deviceName: String?,
                    batteryPercentage: Int?,
                ): String? = null

                override suspend fun createEmergency(request: BackendCreateSessionRequest): Result<BackendCreateSessionResponse> {
                    if (!online) return Result.failure(IllegalStateException("Sem conectividade"))
                    return Result.success(
                        BackendCreateSessionResponse(
                            emergencyId = "sos-${request.eventId}",
                            trackingUrl = "https://pulseira-sos.web.app/#token=pSos_9fK3vR8xL2mN7qW4zT6yB1cD5gH0jP8sU3vX6a",
                            alertState = AlertDeliveryState.ALERT_ACCEPTED,
                            isSimulatedDemo = false,
                        ),
                    )
                }

                override suspend fun publishLocation(emergencyId: String, sample: PhoneLocationSample): Result<Unit> {
                    if (!online) return Result.failure(IllegalStateException("Sem conectividade"))
                    publishedLocations += emergencyId to sample.latitude
                    return Result.success(Unit)
                }

                override suspend fun requestCloseEmergency(emergencyId: String): Result<Unit> {
                    closedRemoteIds += emergencyId
                    return Result.success(Unit)
                }
            }

            val inbound = MutableSharedFlow<BleInboundNotification>()
            val transport = object : BleTransport {
                override val snapshot: StateFlow<BleTransportSnapshot> = MutableStateFlow(
                    BleTransportSnapshot(
                        mode = BleTransportMode.PHYSICAL_SPP,
                        isSimulatedDemo = false,
                        isContractConfigured = true,
                        phase = BleConnectionPhase.READY,
                        connectedDeviceId = "PULSEIRA-98D331F512AB",
                        statusMessage = "Pronto",
                    ),
                ).asStateFlow()
                override val inboundNotifications: Flow<BleInboundNotification> = inbound
                override suspend fun connect(target: BleConnectionTarget) = Result.success(Unit)
                override suspend fun disconnect() {}
                override suspend fun readDeviceStatus() = Result.success(ByteArray(0))
                override suspend fun writeAppCommand(payload: ByteArray, correlatedEventId: String?): Result<Unit> {
                    timeline += "WRITE_ACK:$correlatedEventId"
                    return Result.success(Unit)
                }
                override fun close() {}
            }

            val stateMachine = SosStateMachine(clock = { now })
            val codec = ReferenceJsonBlePacketCodec()
            val bleCoordinator = BleSosCoordinator(
                transport = transport,
                codec = codec,
                validator = BlePacketValidator(),
                deviceRepository = deviceRepo,
                contactRepository = contactRepo,
                historyRepository = historyRepo,
                backendContract = backendContract,
                stateMachine = stateMachine,
                scope = backgroundScope,
                isInternetAvailable = { online },
                clock = { now },
                allowSimulatedEvents = false,
            ).also { it.start() }

            val locationProvider = FakePhoneLocationProvider(initialAvailability = PhoneLocationAvailability.AVAILABLE, clock = { now })
            val locCoordinator = SosLocationCoordinator(
                stateMachine = stateMachine,
                realLocationProvider = locationProvider,
                deviceRepository = deviceRepo,
                historyRepository = historyRepo,
                backendContract = backendContract,
                serviceController = NoOpSosServiceController,
                notificationController = RecordingSosNotificationController(),
                scope = backgroundScope,
                clock = { now },
                isInternetAvailable = { online },
            ).also { it.start() }

            // 1. Disparo offline da pulseira física: persiste antes do ACK e nunca inventa trackingUrl local
            inbound.emit(
                BleInboundNotification(
                    role = null,
                    sourceDeviceId = "PULSEIRA-98D331F512AB",
                    rawPayload = """{"protocol_version":1,"message_type":"SOS_TRIGGER","device_id":"PULSEIRA-98D331F512AB","event_id":"evt-t09-1","sequence":1}""".toByteArray(),
                    receivedAt = now,
                    isSimulatedDemo = false,
                ),
            )
            assertEquals("SAVE_EVENT:evt-t09-1:LOCAL_EVENT_SAVED", timeline[0])
            assertEquals("WRITE_ACK:evt-t09-1", timeline[1])
            assertEquals(SosState.RETRY_PENDING, stateMachine.snapshot.value.state)
            assertNull(stateMachine.snapshot.value.activeTrackingUrl)

            // 2. GPS captura amostra enquanto offline -> permanece PENDING_BACKEND
            locationProvider.emitSample(
                PhoneLocationSample(
                    latitude = -23.55052,
                    longitude = -46.633308,
                    accuracyMeters = 5.0f,
                    capturedAt = now,
                    receivedAt = now,
                    provider = "fused",
                    isMock = false,
                ),
            )
            assertEquals(1, samples.size)
            assertEquals(LocationSyncStatus.PENDING_BACKEND, samples.single().syncStatus)

            // 3. Internet retorna -> sincroniza sessão + envia amostra pendente
            online = true
            now = now.plusSeconds(15)
            assertTrue(locCoordinator.syncOfflineSessionIfOnline(now))
            assertEquals("sos-evt-t09-1", stateMachine.snapshot.value.activeEmergencyId)
            assertNotNull(stateMachine.snapshot.value.activeTrackingUrl)
            assertEquals(listOf("sos-evt-t09-1" to -23.55052), publishedLocations)

            // 4. Encerramento -> notifica backend, revoga link local e aplica retenção de 96h
            now = now.plusSeconds(30)
            assertTrue(locCoordinator.requestCloseActiveSession().isSuccess)
            assertFalse(stateMachine.snapshot.value.isEmergencyActive)
            assertNull(stateMachine.snapshot.value.activeTrackingUrl)
            assertTrue("sos-evt-t09-1" in closedRemoteIds)
            val savedSession = historyRepo.getSessionById("sos-evt-t09-1")
            assertNotNull(savedSession)
            assertNull(savedSession!!.trackingUrl)
            assertEquals(
                now.plusSeconds(CoordinateRetentionPolicy.FIXED_RETENTION_HOURS * 3600L),
                savedSession.coordinateRetentionUntil,
            )
        }
}
