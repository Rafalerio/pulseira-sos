package br.edu.pulseirasos.android.core.location

import br.edu.pulseirasos.android.core.notification.RecordingSosNotificationController
import br.edu.pulseirasos.android.core.notification.SosNotificationMode
import br.edu.pulseirasos.android.data.repository.Stage4EmergencyBackendContract
import br.edu.pulseirasos.android.domain.model.AlertDeliveryState
import br.edu.pulseirasos.android.domain.model.ConnectionState
import br.edu.pulseirasos.android.domain.model.CoordinateRetentionPolicy
import br.edu.pulseirasos.android.domain.model.EmergencySession
import br.edu.pulseirasos.android.domain.model.LocationCaptureState
import br.edu.pulseirasos.android.domain.model.LocationOrigin
import br.edu.pulseirasos.android.domain.model.LocationSyncStatus
import br.edu.pulseirasos.android.domain.model.PairedDevice
import br.edu.pulseirasos.android.domain.model.PendingOperation
import br.edu.pulseirasos.android.domain.model.PendingOperationType
import br.edu.pulseirasos.android.domain.model.PersistedLocationSample
import br.edu.pulseirasos.android.domain.model.PhoneLocationAvailability
import br.edu.pulseirasos.android.domain.model.PhoneLocationSample
import br.edu.pulseirasos.android.domain.model.PhoneLocationState
import br.edu.pulseirasos.android.domain.model.SosEvent
import br.edu.pulseirasos.android.domain.model.SosEventProcessingState
import br.edu.pulseirasos.android.domain.model.SosState
import br.edu.pulseirasos.android.domain.repository.DeviceRepository
import br.edu.pulseirasos.android.domain.repository.SosHistoryRepository
import br.edu.pulseirasos.android.domain.statemachine.SosAction
import br.edu.pulseirasos.android.domain.statemachine.SosStateMachine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class SosLocationCoordinatorTest {

    private class Harness(
        initialAvailability: PhoneLocationAvailability = PhoneLocationAvailability.AVAILABLE,
        var restrictFgsStart: Boolean = false,
        isDemoBackend: Boolean = false,
    ) {
        var now: Instant = Instant.parse("2026-11-24T06:00:00Z")
        val stateMachine = SosStateMachine(clock = { now })
        val realProvider = FakePhoneLocationProvider(initialAvailability = initialAvailability, clock = { now })
        val demoProvider =
            FakePhoneLocationProvider(initialAvailability = PhoneLocationAvailability.AVAILABLE, clock = { now })
        val backend = Stage4EmergencyBackendContract(isDemoMode = isDemoBackend)

        var locationServiceStarts = 0
        var locationServiceStops = 0
        val notificationController = RecordingSosNotificationController()

        val degradedNotificationsCount: Int
            get() = notificationController.history.count {
                it.mode == SosNotificationMode.REAL_DEGRADED_NO_LOCATION ||
                    it.mode == SosNotificationMode.DEMO_SIMULATED_DEGRADED
            }

        val serviceController = object : SosServiceController {
            override fun startOrUpdateBleMonitoringService(
                deviceId: String,
                isConnected: Boolean
            ): ServiceStartOutcome =
                ServiceStartOutcome.Started

            override fun stopBleMonitoringService() = Unit
            override fun startOrUpdateSosLocationService(emergencyId: String, statusText: String): ServiceStartOutcome {
                locationServiceStarts += 1
                return if (restrictFgsStart) {
                    ServiceStartOutcome.RestrictedByPlatform("Android restringiu início de FGS location em segundo plano")
                } else {
                    ServiceStartOutcome.Started
                }
            }

            override fun stopSosLocationService() {
                locationServiceStops += 1
            }
        }

        val devicesFlow = MutableStateFlow(
            listOf(
                PairedDevice(
                    deviceId = "WRIST-01",
                    displayName = "Pulseira Principal",
                    bluetoothAddress = null,
                    associationId = null,
                    lastKnownBattery = null,
                    lastPhoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
                    lastPhoneLocationReceivedAt = null,
                    lastSeenAt = now,
                    connectionState = ConnectionState.CONNECTED,
                    firmwareVersion = null,
                    isPrimary = true,
                    isSimulatedDemo = false,
                ),
            ),
        )

        val savedSamples = mutableListOf<PersistedLocationSample>()
        val sessionsMap = LinkedHashMap<String, EmergencySession>()
        val outbox = mutableListOf<PendingOperation>()

        val deviceRepo = object : DeviceRepository {
            override fun observeDevices(): Flow<List<PairedDevice>> = devicesFlow
            override fun observePrimaryDevice(): Flow<PairedDevice?> = devicesFlow.map { it.firstOrNull() }
            override suspend fun saveDevice(device: PairedDevice) {
                devicesFlow.value = listOf(device)
            }

            override suspend fun removeDevice(deviceId: String) = Unit
        }

        val historyRepo = object : SosHistoryRepository {
            override fun observeEvents(): Flow<List<SosEvent>> = MutableStateFlow(emptyList())
            override fun observeSessions(): Flow<List<EmergencySession>> = MutableStateFlow(sessionsMap.values.toList())
            override fun observePendingOperations(): Flow<List<PendingOperation>> = MutableStateFlow(outbox.toList())
            override suspend fun getEventById(eventId: String): SosEvent? = null
            override suspend fun getSessionById(emergencyId: String): EmergencySession? = sessionsMap[emergencyId]
            override suspend fun getLastDeviceSequence(deviceId: String): Long? = null
            override suspend fun saveEvent(event: SosEvent) = Unit
            override suspend fun saveSession(session: EmergencySession) {
                sessionsMap[session.emergencyId] = session
            }

            override suspend fun saveLocationSample(sample: PersistedLocationSample) {
                savedSamples += sample
            }

            override suspend fun getReadableLocationSamples(
                emergencyId: String,
                now: Instant
            ): List<PersistedLocationSample> =
                savedSamples.filter { it.emergencyId == emergencyId }

            override suspend fun finalizeSessionAndApplyRetention(
                emergencyId: String,
                closedOrExpiredAt: Instant,
                expiredByTimeout: Boolean,
            ): EmergencySession? {
                val existing = sessionsMap[emergencyId] ?: return null
                val endedAt = if (expiredByTimeout) existing.expiresAt ?: closedOrExpiredAt else closedOrExpiredAt
                val retainUntil = CoordinateRetentionPolicy.computeRetentionUntil(endedAt)
                val updated = existing.copy(
                    endedAt = endedAt,
                    sessionState = if (expiredByTimeout) SosState.EXPIRED else SosState.CLOSED,
                    phoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
                    trackingUrl = null,
                    coordinateRetentionUntil = retainUntil,
                )
                sessionsMap[emergencyId] = updated
                return updated
            }

            override suspend fun purgeExpiredCoordinates(now: Instant): Int = 0
            override suspend fun enqueuePendingOperation(operation: PendingOperation) {
                outbox += operation
            }
        }

        suspend fun startActiveSos(
            eventId: String = "evt-100",
            emergencyId: String = "em-100",
            isSimulated: Boolean = false
        ) {
            val evt = SosEvent(
                eventId = eventId,
                deviceId = "WRIST-01",
                deviceSequence = 1L,
                protocolVersion = 1,
                receivedAt = now,
                locationAvailable = null,
                lastLocationSequence = null,
                triggeredAt = null,
                processingState = SosEventProcessingState.TRIGGER_RECEIVED,
                emergencyId = null,
                lastError = null,
                isSimulatedDemo = isSimulated,
            )
            sessionsMap[emergencyId] = EmergencySession(
                emergencyId = emergencyId,
                eventId = eventId,
                startedAt = now,
                endedAt = null,
                sessionState = SosState.WAITING_LOCATION,
                phoneLocationState = PhoneLocationState.WAITING_PROVIDER,
                alertState = AlertDeliveryState.ALERT_PENDING,
                trackingUrl = "https://demo.local.invalid/s/temp-token",
                lastLocationSequence = null,
                lastPhoneLocationState = null,
                expiresAt = now.plusSeconds(3600),
                coordinateRetentionUntil = null,
                isSimulatedDemo = isSimulated,
            )
            stateMachine.dispatch(SosAction.ArmMonitoring("WRIST-01"))
            stateMachine.dispatch(SosAction.ReceiveSosTrigger(evt))
            stateMachine.dispatch(SosAction.ConfirmLocalEventSaved(eventId))
            stateMachine.dispatch(SosAction.RequestRemoteSession(eventId))
            stateMachine.dispatch(SosAction.ConfirmSessionCreated(emergencyId, hasPhoneLocation = false))
        }
    }

    @Test
    fun `never requests location before SOS, starts capture on active SOS, stops immediately on close, and rejects late samples`() =
        runTest(UnconfinedTestDispatcher()) {
            val h = Harness()
            val coordinator = SosLocationCoordinator(
                stateMachine = h.stateMachine,
                realLocationProvider = h.realProvider,
                demoLocationProvider = h.demoProvider,
                deviceRepository = h.deviceRepo,
                historyRepository = h.historyRepo,
                backendContract = h.backend,
                serviceController = h.serviceController,
                notificationController = h.notificationController,
                scope = backgroundScope,
                clock = { h.now },
            )
            coordinator.start()

            // B.9 #9: Nenhuma captura em IDLE ou MONITORING antes de SOS
            assertEquals(0, h.realProvider.observeCallCount)
            assertEquals(0, h.realProvider.lastKnownCallCount)
            assertEquals(0, h.realProvider.activeSubscriberCount)
            h.stateMachine.dispatch(SosAction.ArmMonitoring("WRIST-01"))
            assertEquals(0, h.realProvider.observeCallCount)
            assertEquals(LocationCaptureState.INACTIVE, coordinator.captureSnapshot.value.captureState)

            // B.9 #8 & #12: Sessão SOS criada sem localização inicia captura imediatamente
            h.startActiveSos()
            assertEquals(SosState.WAITING_LOCATION, h.stateMachine.snapshot.value.state)
            assertEquals(1, h.realProvider.observeCallCount)
            assertEquals(1, h.realProvider.activeSubscriberCount)
            assertEquals(1, h.locationServiceStarts)
            assertEquals(LocationCaptureState.CAPTURING, coordinator.captureSnapshot.value.captureState)

            // B.9 #1 & #13: Amostra simulada (isMock=true) é rejeitada em sessão operacional; amostra real é aceita
            h.realProvider.emitSample(
                PhoneLocationSample(
                    latitude = -23.55052,
                    longitude = -46.633308,
                    accuracyMeters = 6.0f,
                    capturedAt = h.now.minusSeconds(1),
                    receivedAt = h.now,
                    provider = "fused",
                    isMock = true,
                ),
            )
            assertEquals(0, h.savedSamples.size)

            h.realProvider.emitSample(
                PhoneLocationSample(
                    latitude = -23.55052,
                    longitude = -46.633308,
                    accuracyMeters = 6.0f,
                    capturedAt = h.now.minusSeconds(1),
                    receivedAt = h.now,
                    provider = "fused",
                    isMock = false,
                ),
            )
            assertEquals(1, h.savedSamples.size)
            assertEquals(LocationOrigin.PHONE, h.savedSamples.first().origin)
            assertEquals(LocationSyncStatus.PENDING_BACKEND, h.savedSamples.first().syncStatus)
            assertTrue(h.outbox.any { it.operationType == PendingOperationType.PUBLISH_PHONE_LOCATION })
            assertEquals(SosState.TRACKING, h.stateMachine.snapshot.value.state)

            // B.9 #10: Encerramento interrompe captura e FGS imediatamente e revoga trackingUrl
            assertTrue(coordinator.requestCloseActiveSession().isSuccess)
            assertEquals(0, h.realProvider.activeSubscriberCount)
            assertTrue(h.locationServiceStops >= 1)
            assertEquals(SosState.CLOSED, h.stateMachine.snapshot.value.state)
            assertNull(h.sessionsMap["em-100"]?.trackingUrl)

            // B.9 #11: Amostra posterior ao encerramento é rejeitada e não gravada
            h.realProvider.emitSample(
                PhoneLocationSample(
                    latitude = -23.55100,
                    longitude = -46.63400,
                    accuracyMeters = 5.0f,
                    capturedAt = h.now,
                    receivedAt = h.now,
                    provider = "fused",
                    isMock = false,
                ),
            )
            assertEquals(1, h.savedSamples.size)
        }

    @Test
    fun `handles permission denied, provider disabled, unavailable location and background FGS restriction without aborting SOS`() =
        runTest(UnconfinedTestDispatcher()) {
            // B.9 #6: Permissão negada
            val hDenied = Harness(initialAvailability = PhoneLocationAvailability.PERMISSION_DENIED)
            val coordDenied = SosLocationCoordinator(
                stateMachine = hDenied.stateMachine,
                realLocationProvider = hDenied.realProvider,
                deviceRepository = hDenied.deviceRepo,
                historyRepository = hDenied.historyRepo,
                backendContract = hDenied.backend,
                serviceController = hDenied.serviceController,
                notificationController = hDenied.notificationController,
                scope = backgroundScope,
                clock = { hDenied.now },
            ).also { it.start() }

            hDenied.startActiveSos(eventId = "evt-perm", emergencyId = "em-perm")
            assertTrue(hDenied.stateMachine.snapshot.value.isEmergencyActive)
            assertEquals(SosState.DEGRADED, hDenied.stateMachine.snapshot.value.state)
            assertEquals(PhoneLocationState.PERMISSION_DENIED, hDenied.stateMachine.snapshot.value.phoneLocationState)
            assertEquals(LocationCaptureState.DEGRADED_NO_PERMISSION, coordDenied.captureSnapshot.value.captureState)
            assertEquals(0, hDenied.locationServiceStarts)

            // B.9 #7: Provedor desativado
            val hDisabled = Harness(initialAvailability = PhoneLocationAvailability.PROVIDER_DISABLED)
            val coordDisabled = SosLocationCoordinator(
                stateMachine = hDisabled.stateMachine,
                realLocationProvider = hDisabled.realProvider,
                deviceRepository = hDisabled.deviceRepo,
                historyRepository = hDisabled.historyRepo,
                backendContract = hDisabled.backend,
                serviceController = hDisabled.serviceController,
                notificationController = hDisabled.notificationController,
                scope = backgroundScope,
                clock = { hDisabled.now },
            ).also { it.start() }

            hDisabled.startActiveSos(eventId = "evt-prov", emergencyId = "em-prov")
            assertTrue(hDisabled.stateMachine.snapshot.value.isEmergencyActive)
            assertEquals(SosState.DEGRADED, hDisabled.stateMachine.snapshot.value.state)
            assertEquals(PhoneLocationState.PROVIDER_DISABLED, hDisabled.stateMachine.snapshot.value.phoneLocationState)
            assertEquals(
                LocationCaptureState.DEGRADED_PROVIDER_DISABLED,
                coordDisabled.captureSnapshot.value.captureState
            )

            // B.9 #5: Localização indisponível
            val hUnavailable = Harness(initialAvailability = PhoneLocationAvailability.UNAVAILABLE)
            SosLocationCoordinator(
                stateMachine = hUnavailable.stateMachine,
                realLocationProvider = hUnavailable.realProvider,
                deviceRepository = hUnavailable.deviceRepo,
                historyRepository = hUnavailable.historyRepo,
                backendContract = hUnavailable.backend,
                serviceController = hUnavailable.serviceController,
                notificationController = hUnavailable.notificationController,
                scope = backgroundScope,
                clock = { hUnavailable.now },
            ).also { it.start() }

            hUnavailable.startActiveSos(eventId = "evt-unavail", emergencyId = "em-unavail")
            assertEquals(SosState.DEGRADED, hUnavailable.stateMachine.snapshot.value.state)
            assertEquals(PhoneLocationState.UNAVAILABLE, hUnavailable.stateMachine.snapshot.value.phoneLocationState)

            // B.5 & B.9 #15: Restrição Android de início de FGS em segundo plano
            val hRestricted =
                Harness(initialAvailability = PhoneLocationAvailability.AVAILABLE, restrictFgsStart = true)
            val coordRestricted = SosLocationCoordinator(
                stateMachine = hRestricted.stateMachine,
                realLocationProvider = hRestricted.realProvider,
                deviceRepository = hRestricted.deviceRepo,
                historyRepository = hRestricted.historyRepo,
                backendContract = hRestricted.backend,
                serviceController = hRestricted.serviceController,
                notificationController = hRestricted.notificationController,
                scope = backgroundScope,
                clock = { hRestricted.now },
            ).also { it.start() }

            hRestricted.startActiveSos(eventId = "evt-fgs", emergencyId = "em-fgs")
            assertEquals(
                LocationCaptureState.DEGRADED_SERVICE_RESTRICTED,
                coordRestricted.captureSnapshot.value.captureState
            )
            assertEquals(0, hRestricted.realProvider.observeCallCount)
            assertEquals(1, hRestricted.degradedNotificationsCount)
            assertFalse(hRestricted.stateMachine.snapshot.value.isTerminal)
        }

    @Test
    fun `discards stale lastKnownLocation and stale live samples so old coordinates are never shown as current`() =
        runTest(UnconfinedTestDispatcher()) {
            val h = Harness()
            val staleSample = PhoneLocationSample(
                latitude = -23.55052,
                longitude = -46.633308,
                accuracyMeters = 8.0f,
                capturedAt = h.now.minusSeconds(600), // 10 min atrás (> 120s)
                receivedAt = h.now,
                provider = "fused",
                isMock = false,
            )
            h.realProvider.seedLastKnownLocation(staleSample)

            SosLocationCoordinator(
                stateMachine = h.stateMachine,
                realLocationProvider = h.realProvider,
                deviceRepository = h.deviceRepo,
                historyRepository = h.historyRepo,
                backendContract = h.backend,
                serviceController = h.serviceController,
                notificationController = h.notificationController,
                scope = backgroundScope,
                clock = { h.now },
            ).also { it.start() }

            h.startActiveSos()
            assertEquals(0, h.savedSamples.size)

            h.realProvider.emitSample(staleSample)
            assertEquals(0, h.savedSamples.size)
            assertEquals(PhoneLocationState.STALE, h.stateMachine.snapshot.value.phoneLocationState)
        }

    @Test
    fun `recovers seamlessly when GPS is disabled mid-SOS and later re-enabled by user`() =
        runTest(UnconfinedTestDispatcher()) {
            val h = Harness(initialAvailability = PhoneLocationAvailability.AVAILABLE)
            val coordinator = SosLocationCoordinator(
                stateMachine = h.stateMachine,
                realLocationProvider = h.realProvider,
                demoLocationProvider = h.demoProvider,
                deviceRepository = h.deviceRepo,
                historyRepository = h.historyRepo,
                backendContract = h.backend,
                serviceController = h.serviceController,
                notificationController = h.notificationController,
                scope = backgroundScope,
                clock = { h.now },
            ).also { it.start() }

            h.startActiveSos(eventId = "evt-mid-gps", emergencyId = "em-mid-gps")
            assertEquals(LocationCaptureState.CAPTURING, coordinator.captureSnapshot.value.captureState)

            // Usuário desliga o GPS durante o SOS ativo
            h.realProvider.setAvailability(PhoneLocationAvailability.PROVIDER_DISABLED)
            coordinator.refreshAvailability()

            assertEquals(SosState.DEGRADED, h.stateMachine.snapshot.value.state)
            assertEquals(PhoneLocationState.PROVIDER_DISABLED, h.stateMachine.snapshot.value.phoneLocationState)
            assertEquals(LocationCaptureState.DEGRADED_PROVIDER_DISABLED, coordinator.captureSnapshot.value.captureState)
            assertEquals(0, h.realProvider.activeSubscriberCount)

            // Usuário religa o GPS -> retomada imediata da captura real
            h.realProvider.setAvailability(PhoneLocationAvailability.AVAILABLE)
            coordinator.refreshAvailability()

            assertEquals(LocationCaptureState.CAPTURING, coordinator.captureSnapshot.value.captureState)
            assertEquals(1, h.realProvider.activeSubscriberCount)

            h.realProvider.emitSample(
                PhoneLocationSample(
                    latitude = -23.55052,
                    longitude = -46.633308,
                    accuracyMeters = 5.0f,
                    capturedAt = h.now,
                    receivedAt = h.now,
                    provider = "gps",
                    isMock = false,
                ),
            )
            assertEquals(SosState.TRACKING, h.stateMachine.snapshot.value.state)
            assertEquals(1, h.savedSamples.size)
        }

    @Test
    fun `syncOfflineSessionIfOnline promotes local session and flushes pending coordinates when internet returns`() =
        runTest(UnconfinedTestDispatcher()) {
            val h = Harness(initialAvailability = PhoneLocationAvailability.AVAILABLE)
            var internetOnline = false
            val eventsMap = LinkedHashMap<String, SosEvent>()
            val publishedByRemote = mutableListOf<Pair<String, PhoneLocationSample>>()

            val switchingBackend = object : br.edu.pulseirasos.android.domain.repository.EmergencyBackendContract {
                override val isRealBackendConfigured: Boolean = true
                override val gatewayMode = br.edu.pulseirasos.android.domain.repository.AlertGatewayMode.TRUSTED_BACKEND
                override suspend fun createEmergency(
                    request: br.edu.pulseirasos.android.domain.repository.BackendCreateSessionRequest,
                ): Result<br.edu.pulseirasos.android.domain.repository.BackendCreateSessionResponse> =
                    if (internetOnline) {
                        Result.success(
                            br.edu.pulseirasos.android.domain.repository.BackendCreateSessionResponse(
                                emergencyId = "sos-${request.eventId}",
                                trackingUrl = "https://pulseira-sos.web.app/#token=pSos_9fK3vR8xL2mN7qW4zT6yB1cD5gH0jP8sU3vX6a",
                                alertState = AlertDeliveryState.ALERT_ACCEPTED,
                                isSimulatedDemo = false,
                            ),
                        )
                    } else {
                        Result.failure(IllegalStateException("Offline"))
                    }

                override suspend fun publishLocation(emergencyId: String, sample: PhoneLocationSample): Result<Unit> {
                    if (!internetOnline || emergencyId.startsWith("local-session-")) {
                        return Result.failure(IllegalStateException("Offline"))
                    }
                    publishedByRemote += emergencyId to sample
                    return Result.success(Unit)
                }

                override suspend fun requestCloseEmergency(emergencyId: String): Result<Unit> = Result.success(Unit)
            }

            val offlineCapableHistory = object : SosHistoryRepository by h.historyRepo {
                override suspend fun getEventById(eventId: String): SosEvent? = eventsMap[eventId]
                override suspend fun saveEvent(event: SosEvent) {
                    eventsMap[event.eventId] = event
                }

                override suspend fun getPendingSamplesForEvent(eventId: String): List<PersistedLocationSample> =
                    h.savedSamples.filter { it.eventId == eventId && it.syncStatus == LocationSyncStatus.PENDING_BACKEND }

                override suspend fun updateLocationSampleSyncStatus(sampleId: String, syncStatus: LocationSyncStatus) {
                    val idx = h.savedSamples.indexOfFirst { it.sampleId == sampleId }
                    if (idx >= 0) h.savedSamples[idx] = h.savedSamples[idx].copy(syncStatus = syncStatus)
                }

                override suspend fun promoteOfflineSessionToRemote(
                    eventId: String,
                    localEmergencyId: String,
                    remoteEmergencyId: String,
                    trackingUrl: String?,
                    alertState: AlertDeliveryState,
                ) {
                    h.sessionsMap.remove(localEmergencyId)?.let { old ->
                        h.sessionsMap[remoteEmergencyId] = old.copy(
                            emergencyId = remoteEmergencyId,
                            trackingUrl = trackingUrl,
                            alertState = alertState,
                        )
                    }
                    h.savedSamples.replaceAll { s ->
                        if (s.emergencyId == localEmergencyId) s.copy(emergencyId = remoteEmergencyId) else s
                    }
                }
            }

            val coordinator = SosLocationCoordinator(
                stateMachine = h.stateMachine,
                realLocationProvider = h.realProvider,
                demoLocationProvider = h.demoProvider,
                deviceRepository = h.deviceRepo,
                historyRepository = offlineCapableHistory,
                backendContract = switchingBackend,
                serviceController = h.serviceController,
                notificationController = h.notificationController,
                scope = backgroundScope,
                clock = { h.now },
                isInternetAvailable = { internetOnline },
            ).also { it.start() }

            val evt = SosEvent(
                eventId = "evt-offline-sync",
                deviceId = "WRIST-01",
                deviceSequence = 1L,
                protocolVersion = 1,
                receivedAt = h.now,
                locationAvailable = null,
                lastLocationSequence = null,
                triggeredAt = null,
                processingState = SosEventProcessingState.LOCAL_EVENT_SAVED,
                emergencyId = "local-session-evt-offline-sync",
                lastError = "Sem internet",
                isSimulatedDemo = false,
            )
            offlineCapableHistory.saveEvent(evt)
            h.stateMachine.dispatch(SosAction.ReceiveSosTrigger(evt))
            h.stateMachine.dispatch(SosAction.ConfirmLocalEventSaved(evt.eventId))
            h.stateMachine.dispatch(
                SosAction.MarkRetryPending(
                    reason = "Sem internet",
                    emergencyId = "local-session-evt-offline-sync",
                ),
            )
            offlineCapableHistory.saveSession(
                EmergencySession(
                    emergencyId = "local-session-evt-offline-sync",
                    eventId = evt.eventId,
                    startedAt = h.now,
                    endedAt = null,
                    sessionState = SosState.RETRY_PENDING,
                    phoneLocationState = PhoneLocationState.WAITING_PROVIDER,
                    alertState = AlertDeliveryState.NOT_REQUESTED,
                    trackingUrl = null,
                    lastLocationSequence = null,
                    lastPhoneLocationState = null,
                    expiresAt = h.now.plusSeconds(3600),
                ),
            )

            // Captura amostra enquanto está sem internet -> fica PENDING_BACKEND
            h.realProvider.emitSample(
                PhoneLocationSample(
                    latitude = -23.55052,
                    longitude = -46.633308,
                    accuracyMeters = 6.0f,
                    capturedAt = h.now,
                    receivedAt = h.now,
                    provider = "fused",
                    isMock = false,
                ),
            )
            assertEquals(LocationSyncStatus.PENDING_BACKEND, h.savedSamples.single().syncStatus)
            assertTrue(publishedByRemote.isEmpty())

            // Internet retorna antes da expiração -> promove sessão e drena outbox na ordem
            internetOnline = true
            h.now = h.now.plusSeconds(20)
            assertTrue(coordinator.syncOfflineSessionIfOnline(h.now))
            assertEquals(SosState.TRACKING, h.stateMachine.snapshot.value.state)
            assertEquals("sos-evt-offline-sync", h.stateMachine.snapshot.value.activeEmergencyId)
            assertEquals(1, publishedByRemote.size)
            assertEquals(LocationSyncStatus.PUBLISHED_REMOTE, h.savedSamples.single().syncStatus)
        }
}
