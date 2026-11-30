package br.edu.pulseirasos.android.core.notification

import android.Manifest
import android.app.NotificationManager
import br.edu.pulseirasos.android.core.ble.BleConnectionTarget
import br.edu.pulseirasos.android.core.ble.BleInboundNotification
import br.edu.pulseirasos.android.core.ble.BlePacketValidator
import br.edu.pulseirasos.android.core.ble.BleSosCoordinator
import br.edu.pulseirasos.android.core.ble.BleTransport
import br.edu.pulseirasos.android.core.ble.BleTransportMode
import br.edu.pulseirasos.android.core.ble.BleTransportSnapshot
import br.edu.pulseirasos.android.core.ble.DemoMockBleSimulator
import br.edu.pulseirasos.android.core.ble.ReferenceJsonBlePacketCodec
import br.edu.pulseirasos.android.core.ble.SelectableBleTransport
import br.edu.pulseirasos.android.core.ble.BleConnectionPhase
import br.edu.pulseirasos.android.core.location.FakePhoneLocationProvider
import br.edu.pulseirasos.android.core.location.MutableForegroundStateProvider
import br.edu.pulseirasos.android.core.location.ServiceStartOutcome
import br.edu.pulseirasos.android.core.location.SosLocationCoordinator
import br.edu.pulseirasos.android.core.location.SosServiceController
import br.edu.pulseirasos.android.core.location.SosSessionRecoveryManager
import br.edu.pulseirasos.android.data.repository.Stage4EmergencyBackendContract
import br.edu.pulseirasos.android.domain.model.AlertDeliveryState
import br.edu.pulseirasos.android.domain.model.ConnectionState
import br.edu.pulseirasos.android.domain.model.CoordinateRetentionPolicy
import br.edu.pulseirasos.android.domain.model.EmergencyContact
import br.edu.pulseirasos.android.domain.model.EmergencySession
import br.edu.pulseirasos.android.domain.model.LocationCaptureState
import br.edu.pulseirasos.android.domain.model.PairedDevice
import br.edu.pulseirasos.android.domain.model.PendingOperation
import br.edu.pulseirasos.android.domain.model.PersistedLocationSample
import br.edu.pulseirasos.android.domain.model.PhoneLocationAvailability
import br.edu.pulseirasos.android.domain.model.PhoneLocationSample
import br.edu.pulseirasos.android.domain.model.PhoneLocationState
import br.edu.pulseirasos.android.domain.model.SosEvent
import br.edu.pulseirasos.android.domain.model.SosState
import br.edu.pulseirasos.android.domain.repository.ContactRepository
import br.edu.pulseirasos.android.domain.repository.DeviceRepository
import br.edu.pulseirasos.android.domain.repository.EmergencyBackendContract
import br.edu.pulseirasos.android.domain.repository.BackendCreateSessionRequest
import br.edu.pulseirasos.android.domain.repository.BackendCreateSessionResponse
import br.edu.pulseirasos.android.domain.repository.SosHistoryRepository
import br.edu.pulseirasos.android.domain.statemachine.SosAction
import br.edu.pulseirasos.android.domain.statemachine.SosStateMachine
import br.edu.pulseirasos.android.platform.EmergencyChannelProbeResult
import br.edu.pulseirasos.android.platform.EmergencyChannelState
import br.edu.pulseirasos.android.platform.NotificationChannelsConfig
import br.edu.pulseirasos.android.platform.PermissionStatusProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class SosNotificationAndLifecycleTest {

    private class TestEnv(
        isDemo: Boolean,
        realAvailability: PhoneLocationAvailability = PhoneLocationAvailability.AVAILABLE,
        demoAvailability: PhoneLocationAvailability = PhoneLocationAvailability.AVAILABLE,
        initialForeground: Boolean = true,
        canPostNotifications: Boolean = true,
        suppressedReason: String = "Permissão POST_NOTIFICATIONS negada",
        var restrictLocationServiceStart: Boolean = false,
    ) {
        var now: Instant = Instant.parse("2026-11-30T06:00:00Z")
        val stateMachine = SosStateMachine(clock = { now })
        val codec = ReferenceJsonBlePacketCodec()
        val validator = BlePacketValidator()
        val simulator = DemoMockBleSimulator(codec = codec, clock = { now })

        val unconfiguredPhysical = object : BleTransport {
            override val snapshot: StateFlow<BleTransportSnapshot> = MutableStateFlow(
                BleTransportSnapshot(
                    mode = BleTransportMode.PHYSICAL_GATT,
                    isSimulatedDemo = false,
                    isContractConfigured = false,
                    phase = BleConnectionPhase.UNCONFIGURED,
                    statusMessage = "UNCONFIGURED",
                ),
            )
            override val inboundNotifications: Flow<BleInboundNotification> = MutableSharedFlow()
            override suspend fun connect(target: BleConnectionTarget) =
                Result.failure<Unit>(IllegalStateException("UNCONFIGURED"))
            override suspend fun disconnect() = Unit
            override suspend fun readDeviceStatus() = Result.failure<ByteArray>(IllegalStateException("UNCONFIGURED"))
            override suspend fun writeAppCommand(payload: ByteArray, correlatedEventId: String?) =
                Result.failure<Unit>(IllegalStateException("UNCONFIGURED"))
            override fun close() = Unit
        }

        val selectableTransport = SelectableBleTransport(
            physicalTransport = unconfiguredPhysical,
            demoSimulator = simulator,
            startInSimulatorMode = isDemo,
        )

        val realProvider = FakePhoneLocationProvider(initialAvailability = realAvailability, clock = { now })
        val demoProvider = FakePhoneLocationProvider(initialAvailability = demoAvailability, clock = { now })
        val foregroundProvider = MutableForegroundStateProvider(initialForeground)
        val notificationController = RecordingSosNotificationController(
            canPost = { canPostNotifications },
            suppressedReasonProvider = { suppressedReason },
        )

        var bleServiceStarts = 0
        var locationServiceStarts = 0
        var locationServiceStops = 0
        var backendPublishLocationCount = 0

        val baseBackend = Stage4EmergencyBackendContract(isDemoMode = isDemo)
        val simulateOperationalBackend = !isDemo
        val backend = object : EmergencyBackendContract by baseBackend {
            override val isRealBackendConfigured: Boolean = simulateOperationalBackend

            override suspend fun createEmergency(request: BackendCreateSessionRequest): Result<BackendCreateSessionResponse> =
                if (simulateOperationalBackend) {
                    Result.success(
                        BackendCreateSessionResponse(
                            emergencyId = "em-real-${request.eventId}",
                            alertState = AlertDeliveryState.ALERT_PENDING,
                            trackingUrl = "https://pulseira-sos.web.app/s/${request.eventId}",
                            isSimulatedDemo = false,
                        ),
                    )
                } else {
                    baseBackend.createEmergency(request)
                }

            override suspend fun publishLocation(emergencyId: String, sample: PhoneLocationSample): Result<Unit> {
                backendPublishLocationCount += 1
                return if (simulateOperationalBackend) {
                    Result.success(Unit)
                } else {
                    baseBackend.publishLocation(emergencyId, sample)
                }
            }

            override suspend fun requestCloseEmergency(emergencyId: String): Result<Unit> =
                if (simulateOperationalBackend) Result.success(Unit) else baseBackend.requestCloseEmergency(emergencyId)
        }

        val serviceController = object : SosServiceController {
            override fun startOrUpdateBleMonitoringService(deviceId: String, isConnected: Boolean): ServiceStartOutcome {
                bleServiceStarts += 1
                return ServiceStartOutcome.Started
            }

            override fun stopBleMonitoringService() = Unit

            override fun startOrUpdateSosLocationService(emergencyId: String, statusText: String): ServiceStartOutcome {
                locationServiceStarts += 1
                return if (restrictLocationServiceStart) {
                    ServiceStartOutcome.RestrictedByPlatform(
                        "Android restringiu FGS location em segundo plano.",
                    )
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
                    deviceId = if (isDemo) "DEMO-WRIST-001" else "WRIST-REAL-01",
                    displayName = "Pulseira Teste",
                    bluetoothAddress = null,
                    associationId = null,
                    lastKnownBattery = null,
                    lastPhoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
                    lastPhoneLocationReceivedAt = null,
                    lastSeenAt = now,
                    connectionState = ConnectionState.DISCONNECTED,
                    firmwareVersion = null,
                    isPrimary = true,
                    isSimulatedDemo = isDemo,
                ),
            ),
        )
        val contactsFlow = MutableStateFlow(
            listOf(
                EmergencyContact(
                    contactId = "contact-1",
                    name = "Contato Teste",
                    phoneE164 = "+5511999990001",
                    isVerified = false,
                    notificationOptIn = true,
                    isPrimary = true,
                ),
            ),
        )

        val eventsMap = LinkedHashMap<String, SosEvent>()
        val sessionsMap = LinkedHashMap<String, EmergencySession>()
        val savedSamples = mutableListOf<PersistedLocationSample>()
        val outbox = mutableListOf<PendingOperation>()

        val deviceRepo = object : DeviceRepository {
            override fun observeDevices(): Flow<List<PairedDevice>> = devicesFlow
            override fun observePrimaryDevice(): Flow<PairedDevice?> = devicesFlow.map { it.firstOrNull { d -> d.isPrimary } }
            override suspend fun saveDevice(device: PairedDevice) {
                devicesFlow.value = devicesFlow.value.filterNot { it.deviceId == device.deviceId } + device
            }
            override suspend fun removeDevice(deviceId: String) = Unit
        }

        val contactRepo = object : ContactRepository {
            override fun observeContacts(): Flow<List<EmergencyContact>> = contactsFlow
            override fun observePrimaryContact(): Flow<EmergencyContact?> = contactsFlow.map { it.firstOrNull { c -> c.isPrimary } }
            override suspend fun saveContact(contact: EmergencyContact) = Unit
            override suspend fun setPrimaryContact(contactId: String) = Unit
            override suspend fun removeContact(contactId: String) = Unit
        }

        val historyRepo = object : SosHistoryRepository {
            override fun observeEvents(): Flow<List<SosEvent>> = MutableStateFlow(eventsMap.values.toList())
            override fun observeSessions(): Flow<List<EmergencySession>> = MutableStateFlow(sessionsMap.values.toList())
            override fun observePendingOperations(): Flow<List<PendingOperation>> = MutableStateFlow(outbox.toList())
            override suspend fun getEventById(eventId: String): SosEvent? = eventsMap[eventId]
            override suspend fun getSessionById(emergencyId: String): EmergencySession? = sessionsMap[emergencyId]
            override suspend fun getLastDeviceSequence(deviceId: String): Long? =
                eventsMap.values.filter { it.deviceId == deviceId }.maxOfOrNull { it.deviceSequence }

            override suspend fun saveEvent(event: SosEvent) {
                eventsMap[event.eventId] = event
            }

            override suspend fun saveSession(session: EmergencySession) {
                sessionsMap[session.emergencyId] = session
            }

            override suspend fun saveLocationSample(sample: PersistedLocationSample) {
                savedSamples += sample
            }

            override suspend fun getReadableLocationSamples(emergencyId: String, now: Instant): List<PersistedLocationSample> =
                savedSamples.filter { it.emergencyId == emergencyId }

            override suspend fun finalizeSessionAndApplyRetention(
                emergencyId: String,
                closedOrExpiredAt: Instant,
                expiredByTimeout: Boolean,
            ): EmergencySession? {
                val existing = sessionsMap[emergencyId] ?: return null
                val ended = if (expiredByTimeout) existing.expiresAt ?: closedOrExpiredAt else closedOrExpiredAt
                val updated = existing.copy(
                    endedAt = ended,
                    sessionState = if (expiredByTimeout) SosState.EXPIRED else SosState.CLOSED,
                    phoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
                    trackingUrl = null,
                    coordinateRetentionUntil = CoordinateRetentionPolicy.computeRetentionUntil(ended),
                )
                sessionsMap[emergencyId] = updated
                return updated
            }

            override suspend fun purgeExpiredCoordinates(now: Instant): Int = 0
            override suspend fun enqueuePendingOperation(operation: PendingOperation) {
                outbox += operation
            }
        }

        fun buildBleCoordinator(scope: CoroutineScope): BleSosCoordinator = BleSosCoordinator(
            transport = selectableTransport,
            codec = codec,
            validator = validator,
            deviceRepository = deviceRepo,
            contactRepository = contactRepo,
            historyRepository = historyRepo,
            backendContract = backend,
            stateMachine = stateMachine,
            serviceController = serviceController,
            scope = scope,
            clock = { now },
        ).also { it.start() }

        fun buildLocationCoordinator(
            scope: CoroutineScope,
            withRecoveryManager: Boolean = false,
        ): SosLocationCoordinator = SosLocationCoordinator(
            stateMachine = stateMachine,
            realLocationProvider = realProvider,
            demoLocationProvider = demoProvider,
            deviceRepository = deviceRepo,
            historyRepository = historyRepo,
            backendContract = backend,
            serviceController = serviceController,
            notificationController = notificationController,
            foregroundStateProvider = foregroundProvider,
            recoveryManager = if (withRecoveryManager) {
                SosSessionRecoveryManager(
                    historyRepository = historyRepo,
                    deviceRepository = deviceRepo,
                    stateMachine = stateMachine,
                    realLocationProvider = realProvider,
                    foregroundStateProvider = foregroundProvider,
                    demoLocationProvider = demoProvider,
                    clock = { now },
                )
            } else {
                null
            },
            scope = scope,
            clock = { now },
        ).also { it.start() }
    }

    @Test
    fun `test 1 - no SOS notification is published before a valid SOS event`() = runTest(UnconfinedTestDispatcher()) {
        val env = TestEnv(isDemo = true)
        val ble = env.buildBleCoordinator(backgroundScope)
        val loc = env.buildLocationCoordinator(backgroundScope)

        assertEquals(SosNotificationMode.NONE, env.notificationController.snapshot.value.mode)
        assertTrue(env.notificationController.history.isEmpty())

        env.simulator.connect("DEMO-WRIST-001")
        env.simulator.emitMalformedPayload()
        env.simulator.emitUnassociatedDeviceEvent()
        loc.refreshAvailability()

        assertEquals(SosNotificationMode.NONE, env.notificationController.snapshot.value.mode)
        assertTrue(env.notificationController.history.isEmpty())
        assertEquals(0, env.locationServiceStarts)
        assertEquals(0, ble.diagnosticLog.value.count { it.category.name == "EVENT_PERSISTED" })
    }

    @Test
    fun `test 2 - DEVICE_STATUS event never creates emergency notification or queries location`() = runTest(UnconfinedTestDispatcher()) {
        val env = TestEnv(isDemo = true)
        env.buildBleCoordinator(backgroundScope)
        env.buildLocationCoordinator(backgroundScope)

        env.simulator.connect("DEMO-WRIST-001")
        env.simulator.emitDeviceStatus().getOrThrow()

        assertEquals(SosNotificationMode.NONE, env.notificationController.snapshot.value.mode)
        assertTrue(env.notificationController.history.isEmpty())
        assertEquals(0, env.realProvider.currentAvailabilityCallCount)
        assertEquals(0, env.realProvider.observeCallCount)
        assertEquals(0, env.realProvider.lastKnownCallCount)
        assertEquals(0, env.locationServiceStarts)
    }

    @Test
    fun `test 3 - valid DEMO SOS creates DEMO_MOCK notification without FGS or real location access`() = runTest(UnconfinedTestDispatcher()) {
        val env = TestEnv(isDemo = true)
        env.buildBleCoordinator(backgroundScope)
        val loc = env.buildLocationCoordinator(backgroundScope)

        env.simulator.connect("DEMO-WRIST-001")
        env.simulator.emitValidSosEvent().getOrThrow()

        val notifSnap = env.notificationController.snapshot.value
        assertEquals(SosNotificationMode.DEMO_SIMULATED_ACTIVE, notifSnap.mode)
        assertTrue(notifSnap.isSimulatedDemo)
        assertTrue(notifSnap.title!!.contains("DEMO / MOCK"))
        assertEquals(0, env.locationServiceStarts)
        assertEquals(0, env.realProvider.currentAvailabilityCallCount)
        assertEquals(0, env.realProvider.observeCallCount)
        assertEquals(0, env.realProvider.lastKnownCallCount)
        assertEquals(1, env.demoProvider.observeCallCount)

        env.demoProvider.emitDemoMockStep()
        assertEquals(1, loc.captureSnapshot.value.acceptedSamplesCount)
        assertTrue(env.notificationController.snapshot.value.body!!.contains("DEMO / MOCK"))
    }

    @Test
    fun `test 4 - closing DEMO session removes notification immediately and stops capture`() = runTest(UnconfinedTestDispatcher()) {
        val env = TestEnv(isDemo = true)
        env.buildBleCoordinator(backgroundScope)
        val loc = env.buildLocationCoordinator(backgroundScope)

        env.simulator.connect("DEMO-WRIST-001")
        env.simulator.emitValidSosEvent().getOrThrow()
        assertEquals(SosNotificationMode.DEMO_SIMULATED_ACTIVE, env.notificationController.snapshot.value.mode)

        assertTrue(loc.requestCloseActiveSession().isSuccess)
        assertEquals(SosState.CLOSED, env.stateMachine.snapshot.value.state)
        assertEquals(SosNotificationMode.NONE, env.notificationController.snapshot.value.mode)
        assertTrue(env.notificationController.clearCallsCount >= 1)
        assertEquals(0, env.demoProvider.activeSubscriberCount)
    }

    @Test
    fun `test 5 - expiring session removes notification immediately and stops capture`() = runTest(UnconfinedTestDispatcher()) {
        val env = TestEnv(isDemo = true)
        env.buildBleCoordinator(backgroundScope)
        val loc = env.buildLocationCoordinator(backgroundScope)

        env.simulator.connect("DEMO-WRIST-001")
        env.simulator.emitValidSosEvent().getOrThrow()
        assertEquals(SosNotificationMode.DEMO_SIMULATED_ACTIVE, env.notificationController.snapshot.value.mode)

        assertTrue(loc.markActiveSessionExpired().isSuccess)
        assertEquals(SosState.EXPIRED, env.stateMachine.snapshot.value.state)
        assertEquals(SosNotificationMode.NONE, env.notificationController.snapshot.value.mode)
        assertTrue(env.notificationController.clearCallsCount >= 1)
        assertEquals(0, env.demoProvider.activeSubscriberCount)
    }

    @Test
    fun `test 6 - real SOS with started FGS publishes persistent real location notification`() = runTest(UnconfinedTestDispatcher()) {
        val env = TestEnv(isDemo = false)
        val ble = env.buildBleCoordinator(backgroundScope)
        env.buildLocationCoordinator(backgroundScope)

        val payload = br.edu.pulseirasos.android.core.ble.BleSosEventPayload(
            protocolVersion = 1,
            deviceId = "WRIST-REAL-01",
            eventId = "evt-real-1",
            sequence = 1L,
        )
        ble.processInboundNotification(
            BleInboundNotification(
                role = br.edu.pulseirasos.android.core.ble.BleCharacteristicRole.SOS_EVENT,
                sourceDeviceId = "WRIST-REAL-01",
                rawPayload = env.codec.encodeSosEventFrame(payload),
                receivedAt = env.now,
                isSimulatedDemo = false,
            ),
        )

        assertEquals(1, env.locationServiceStarts)
        assertEquals(SosNotificationMode.REAL_FOREGROUND_LOCATION_ACTIVE, env.notificationController.snapshot.value.mode)
        assertFalse(env.notificationController.snapshot.value.isSimulatedDemo)

        env.realProvider.emitSample(
            PhoneLocationSample(
                latitude = -23.55052,
                longitude = -46.633308,
                accuracyMeters = 6.0f,
                capturedAt = env.now,
                receivedAt = env.now,
                provider = "fused",
                isMock = false,
            ),
        )
        assertEquals(SosState.TRACKING, env.stateMachine.snapshot.value.state)
        assertTrue(env.notificationController.snapshot.value.body!!.contains("Capturando localização"))
    }

    @Test
    fun `test 7 - FGS start restriction or failure produces DEGRADED state and degraded notification`() = runTest(UnconfinedTestDispatcher()) {
        val env = TestEnv(isDemo = false, restrictLocationServiceStart = true)
        val ble = env.buildBleCoordinator(backgroundScope)
        val loc = env.buildLocationCoordinator(backgroundScope)

        val payload = br.edu.pulseirasos.android.core.ble.BleSosEventPayload(
            protocolVersion = 1,
            deviceId = "WRIST-REAL-01",
            eventId = "evt-fgs-fail",
            sequence = 1L,
        )
        ble.processInboundNotification(
            BleInboundNotification(
                role = br.edu.pulseirasos.android.core.ble.BleCharacteristicRole.SOS_EVENT,
                sourceDeviceId = "WRIST-REAL-01",
                rawPayload = env.codec.encodeSosEventFrame(payload),
                receivedAt = env.now,
                isSimulatedDemo = false,
            ),
        )

        assertEquals(SosState.DEGRADED, env.stateMachine.snapshot.value.state)
        assertEquals(LocationCaptureState.DEGRADED_SERVICE_RESTRICTED, loc.captureSnapshot.value.captureState)
        assertEquals(SosNotificationMode.REAL_DEGRADED_NO_LOCATION, env.notificationController.snapshot.value.mode)
        assertTrue(env.notificationController.snapshot.value.title!!.contains("Localização Indisponível"))
        assertEquals(0, env.realProvider.observeCallCount)

        // Simula caso em que startForegroundService agenda e onStartCommand falha depois
        val envRuntimeFail = TestEnv(isDemo = false, restrictLocationServiceStart = false)
        val ble2 = envRuntimeFail.buildBleCoordinator(backgroundScope)
        val loc2 = envRuntimeFail.buildLocationCoordinator(backgroundScope)
        ble2.processInboundNotification(
            BleInboundNotification(
                role = br.edu.pulseirasos.android.core.ble.BleCharacteristicRole.SOS_EVENT,
                sourceDeviceId = "WRIST-REAL-01",
                rawPayload = envRuntimeFail.codec.encodeSosEventFrame(payload.copy(eventId = "evt-fgs-fail-2")),
                receivedAt = envRuntimeFail.now,
                isSimulatedDemo = false,
            ),
        )
        loc2.onLocationServiceStartFailed("Falha simulada dentro de onStartCommand")
        assertEquals(SosState.DEGRADED, envRuntimeFail.stateMachine.snapshot.value.state)
        assertEquals(0, envRuntimeFail.realProvider.activeSubscriberCount)
        assertEquals(SosNotificationMode.REAL_DEGRADED_NO_LOCATION, envRuntimeFail.notificationController.snapshot.value.mode)
    }

    @Test
    fun `test 8 - denied notification permission does not crash app and preserves SOS session`() = runTest(UnconfinedTestDispatcher()) {
        val permProvider = PermissionStatusProvider(
            isPermissionGranted = { permission -> permission != Manifest.permission.POST_NOTIFICATIONS },
            sdkIntProvider = { 35 },
            areAppNotificationsEnabled = { false },
            probeEmergencyChannel = {
                EmergencyChannelProbeResult(
                    exists = true,
                    importance = NotificationManager.IMPORTANCE_HIGH,
                    groupBlocked = false,
                )
            },
        )
        val permSnap = permProvider.currentSnapshot()
        assertFalse(permSnap.canPostEmergencyNotifications)
        assertNotNull(permSnap.notificationWarningMessage)

        val env = TestEnv(
            isDemo = true,
            canPostNotifications = false,
            suppressedReason = permSnap.notificationWarningMessage!!,
        )
        env.buildBleCoordinator(backgroundScope)
        env.buildLocationCoordinator(backgroundScope)

        env.simulator.connect("DEMO-WRIST-001")
        env.simulator.emitValidSosEvent().getOrThrow()

        assertTrue(env.stateMachine.snapshot.value.isEmergencyActive)
        assertEquals(SosNotificationMode.SUPPRESSED_BY_USER_SETTINGS, env.notificationController.snapshot.value.mode)
        assertNotNull(env.notificationController.snapshot.value.lastSuppressedReason)
    }

    @Test
    fun `test 9 - disabled emergency channel after creation is detected without changing channel ID`() {
        val disabledChannelProvider = PermissionStatusProvider(
            isPermissionGranted = { true },
            sdkIntProvider = { 35 },
            areAppNotificationsEnabled = { true },
            probeEmergencyChannel = {
                EmergencyChannelProbeResult(
                    exists = true,
                    importance = NotificationManager.IMPORTANCE_NONE,
                    groupBlocked = false,
                )
            },
        )
        val disabledSnap = disabledChannelProvider.currentSnapshot()
        assertEquals(EmergencyChannelState.DISABLED_BY_USER, disabledSnap.emergencyChannelState)
        assertFalse(disabledSnap.canPostEmergencyNotifications)
        assertFalse(disabledSnap.allBleAndNotificationPermissionsGranted)
        assertTrue(disabledSnap.notificationWarningMessage!!.contains("Canal"))

        val downgradedChannelProvider = PermissionStatusProvider(
            isPermissionGranted = { true },
            sdkIntProvider = { 35 },
            areAppNotificationsEnabled = { true },
            probeEmergencyChannel = {
                EmergencyChannelProbeResult(
                    exists = true,
                    importance = NotificationManager.IMPORTANCE_LOW,
                    groupBlocked = false,
                )
            },
        )
        val downgradedSnap = downgradedChannelProvider.currentSnapshot()
        assertEquals(EmergencyChannelState.ENABLED_DOWNGRADED, downgradedSnap.emergencyChannelState)
        assertTrue(downgradedSnap.canPostEmergencyNotifications)
        assertTrue(downgradedSnap.notificationWarningMessage!!.contains("reduzida"))
        assertEquals("pulseira_sos_emergency", NotificationChannelsConfig.CHANNEL_EMERGENCY)
    }

    @Test
    fun `test 10 - closed session cannot recreate notification or restart location capture`() = runTest(UnconfinedTestDispatcher()) {
        val env = TestEnv(isDemo = true)
        env.buildBleCoordinator(backgroundScope)
        val loc = env.buildLocationCoordinator(backgroundScope)

        env.simulator.connect("DEMO-WRIST-001")
        env.simulator.emitValidSosEvent().getOrThrow()
        assertTrue(loc.requestCloseActiveSession().isSuccess)

        val clearsAfterClose = env.notificationController.clearCallsCount
        val modeAfterClose = env.notificationController.snapshot.value.mode
        assertEquals(SosNotificationMode.NONE, modeAfterClose)

        // Tentativas posteriores ao encerramento não recriam notificação nem captura
        env.demoProvider.emitDemoMockStep()
        env.simulator.emitDuplicateLastSosEvent()
        env.foregroundProvider.setForeground(false)
        env.foregroundProvider.setForeground(true)
        loc.refreshAvailability()

        assertEquals(SosNotificationMode.NONE, env.notificationController.snapshot.value.mode)
        assertEquals(clearsAfterClose, env.notificationController.clearCallsCount)
        assertEquals(0, env.demoProvider.activeSubscriberCount)
        assertEquals(0, env.savedSamples.size)
        assertEquals(SosState.CLOSED, env.stateMachine.snapshot.value.state)
    }

    @Test
    fun `test 11 - location provider is never queried before a valid SOS session starts`() = runTest(UnconfinedTestDispatcher()) {
        val env = TestEnv(isDemo = false)
        env.buildBleCoordinator(backgroundScope)
        val loc = env.buildLocationCoordinator(backgroundScope, withRecoveryManager = true)

        assertEquals(0, env.realProvider.currentAvailabilityCallCount)
        assertEquals(0, env.realProvider.observeCallCount)
        assertEquals(0, env.realProvider.lastKnownCallCount)

        // Armamento, DEVICE_STATUS e atualização diagnóstica fora de SOS não consultam GPS
        env.stateMachine.dispatch(SosAction.ArmMonitoring("WRIST-REAL-01"))
        loc.refreshAvailability()
        assertEquals(0, env.realProvider.currentAvailabilityCallCount)
        assertEquals(0, env.realProvider.observeCallCount)
        assertEquals(0, env.realProvider.lastKnownCallCount)

        // Eventos anteriores ao término da criação da sessão (TRIGGER_RECEIVED / LOCAL_EVENT_SAVED / SESSION_CREATING)
        // também NÃO iniciam captura de localização!
        val evt = SosEvent(
            eventId = "evt-pre-session",
            deviceId = "WRIST-REAL-01",
            deviceSequence = 1L,
            protocolVersion = 1,
            receivedAt = env.now,
            locationAvailable = null,
            lastLocationSequence = null,
            triggeredAt = null,
            processingState = br.edu.pulseirasos.android.domain.model.SosEventProcessingState.TRIGGER_RECEIVED,
            emergencyId = null,
            lastError = null,
            isSimulatedDemo = false,
        )
        env.stateMachine.dispatch(SosAction.ReceiveSosTrigger(evt))
        env.stateMachine.dispatch(SosAction.ConfirmLocalEventSaved("evt-pre-session"))
        env.stateMachine.dispatch(SosAction.RequestRemoteSession("evt-pre-session"))

        assertEquals(0, env.realProvider.currentAvailabilityCallCount)
        assertEquals(0, env.realProvider.observeCallCount)
        assertEquals(0, env.realProvider.lastKnownCallCount)
        assertEquals(0, env.locationServiceStarts)
    }

    @Test
    fun `test 12 - no location is persisted or transmitted outside an active SOS session`() = runTest(UnconfinedTestDispatcher()) {
        val env = TestEnv(isDemo = false)
        val ble = env.buildBleCoordinator(backgroundScope)
        val loc = env.buildLocationCoordinator(backgroundScope)

        val straySample = PhoneLocationSample(
            latitude = -23.55052,
            longitude = -46.633308,
            accuracyMeters = 5.0f,
            capturedAt = env.now,
            receivedAt = env.now,
            provider = "fused",
            isMock = false,
        )

        // Em IDLE / MONITORING, emissão direta no provedor não grava nem publica nada
        env.realProvider.emitSample(straySample)
        assertEquals(0, env.savedSamples.size)
        assertEquals(0, env.backendPublishLocationCount)

        // Inicia sessão real ativa -> aceita amostra válida
        val payload = br.edu.pulseirasos.android.core.ble.BleSosEventPayload(
            protocolVersion = 1,
            deviceId = "WRIST-REAL-01",
            eventId = "evt-active-only",
            sequence = 1L,
        )
        ble.processInboundNotification(
            BleInboundNotification(
                role = br.edu.pulseirasos.android.core.ble.BleCharacteristicRole.SOS_EVENT,
                sourceDeviceId = "WRIST-REAL-01",
                rawPayload = env.codec.encodeSosEventFrame(payload),
                receivedAt = env.now,
                isSimulatedDemo = false,
            ),
        )
        env.realProvider.emitSample(straySample)
        assertEquals(1, env.savedSamples.size)
        assertEquals(1, env.backendPublishLocationCount)

        // Encerra sessão -> amostras posteriores nunca são gravadas nem transmitidas
        assertTrue(loc.requestCloseActiveSession().isSuccess)
        env.realProvider.emitSample(straySample.copy(receivedAt = env.now.plusSeconds(5)))
        assertEquals(1, env.savedSamples.size)
        assertEquals(1, env.backendPublishLocationCount)
    }
}
