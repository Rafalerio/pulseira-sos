package br.edu.pulseirasos.android.core.location

import br.edu.pulseirasos.android.core.ble.BleConnectionPhase
import br.edu.pulseirasos.android.core.ble.BleGattConfig
import br.edu.pulseirasos.android.core.ble.BleInboundNotification
import br.edu.pulseirasos.android.core.ble.BlePacketValidator
import br.edu.pulseirasos.android.core.ble.BleSosCoordinator
import br.edu.pulseirasos.android.core.ble.BleTransport
import br.edu.pulseirasos.android.core.ble.BleTransportMode
import br.edu.pulseirasos.android.core.ble.BleTransportSnapshot
import br.edu.pulseirasos.android.core.ble.DemoMockBleSimulator
import br.edu.pulseirasos.android.core.ble.ReferenceJsonBlePacketCodec
import br.edu.pulseirasos.android.core.ble.SelectableBleTransport
import br.edu.pulseirasos.android.core.notification.RecordingSosNotificationController
import br.edu.pulseirasos.android.core.notification.SosNotificationMode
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
import br.edu.pulseirasos.android.domain.model.SosEventProcessingState
import br.edu.pulseirasos.android.domain.model.SosState
import br.edu.pulseirasos.android.domain.repository.ContactRepository
import br.edu.pulseirasos.android.domain.repository.DeviceRepository
import br.edu.pulseirasos.android.domain.repository.SosHistoryRepository
import br.edu.pulseirasos.android.domain.statemachine.SosAction
import br.edu.pulseirasos.android.domain.statemachine.SosStateMachine
import br.edu.pulseirasos.android.domain.statemachine.SosTransitionResult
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class SosSessionRecoveryAndLifecycleTest {

    private class RecoveryEnv(
        initialForeground: Boolean = true,
        initialAvailability: PhoneLocationAvailability = PhoneLocationAvailability.AVAILABLE,
    ) {
        var now: Instant = Instant.parse("2026-11-30T04:00:00Z")
        val stateMachine = SosStateMachine(clock = { now })
        val realProvider = FakePhoneLocationProvider(initialAvailability = initialAvailability, clock = { now })
        val demoProvider = FakePhoneLocationProvider(initialAvailability = PhoneLocationAvailability.AVAILABLE, clock = { now })
        val foregroundProvider = MutableForegroundStateProvider(initialForeground)
        val backend = Stage4EmergencyBackendContract(isDemoMode = false)

        var bleServiceStarts = 0
        var bleServiceStops = 0
        var locServiceStarts = 0
        var locServiceStops = 0
        var restrictNextLocationService = false
        val notificationController = RecordingSosNotificationController()

        val degradedNotifications: Int
            get() = notificationController.history.count {
                it.mode == SosNotificationMode.REAL_DEGRADED_NO_LOCATION ||
                    it.mode == SosNotificationMode.DEMO_SIMULATED_DEGRADED
            }

        val clearedSosNotifications: Int
            get() = notificationController.clearCallsCount

        val serviceController = object : SosServiceController {
            override fun startOrUpdateBleMonitoringService(deviceId: String, isConnected: Boolean): ServiceStartOutcome {
                bleServiceStarts += 1
                return ServiceStartOutcome.Started
            }

            override fun stopBleMonitoringService() {
                bleServiceStops += 1
            }

            override fun startOrUpdateSosLocationService(emergencyId: String, statusText: String): ServiceStartOutcome {
                if (restrictNextLocationService) {
                    return ServiceStartOutcome.RestrictedByPlatform(
                        "Android restringiu início de localização em segundo plano; abra o app para retomar.",
                    )
                }
                locServiceStarts += 1
                return ServiceStartOutcome.Started
            }

            override fun stopSosLocationService() {
                locServiceStops += 1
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
        val contactsFlow = MutableStateFlow(
            listOf(
                EmergencyContact(
                    contactId = "c-1",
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
        val samples = mutableListOf<PersistedLocationSample>()
        val outbox = mutableListOf<PendingOperation>()
        var purgedCalls = 0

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
                samples += sample
            }

            override suspend fun getReadableLocationSamples(emergencyId: String, now: Instant): List<PersistedLocationSample> =
                samples.filter { it.emergencyId == emergencyId }

            override suspend fun finalizeSessionAndApplyRetention(
                emergencyId: String,
                closedOrExpiredAt: Instant,
                expiredByTimeout: Boolean,
            ): EmergencySession? {
                val existing = sessionsMap[emergencyId] ?: return null
                val endedAt = if (expiredByTimeout) existing.expiresAt ?: closedOrExpiredAt else closedOrExpiredAt
                val updated = existing.copy(
                    endedAt = endedAt,
                    sessionState = if (expiredByTimeout) SosState.EXPIRED else SosState.CLOSED,
                    phoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
                    trackingUrl = null,
                    coordinateRetentionUntil = CoordinateRetentionPolicy.computeRetentionUntil(endedAt),
                )
                sessionsMap[emergencyId] = updated
                return updated
            }

            override suspend fun purgeExpiredCoordinates(now: Instant): Int {
                purgedCalls += 1
                val before = samples.size
                samples.removeAll { it.retainUntil != null && !now.isBefore(it.retainUntil) }
                return before - samples.size
            }

            override suspend fun enqueuePendingOperation(operation: PendingOperation) {
                outbox += operation
            }
        }

        fun createRecoveryManager(): SosSessionRecoveryManager = SosSessionRecoveryManager(
            historyRepository = historyRepo,
            deviceRepository = deviceRepo,
            stateMachine = stateMachine,
            realLocationProvider = realProvider,
            foregroundStateProvider = foregroundProvider,
            clock = { now },
        )

        fun createLocationCoordinator(): SosLocationCoordinator = SosLocationCoordinator(
            stateMachine = stateMachine,
            realLocationProvider = realProvider,
            demoLocationProvider = demoProvider,
            deviceRepository = deviceRepo,
            historyRepository = historyRepo,
            backendContract = backend,
            serviceController = serviceController,
            notificationController = notificationController,
            foregroundStateProvider = foregroundProvider,
            recoveryManager = createRecoveryManager(),
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
            clock = { now },
        )
    }

    @Test
    fun `test 1 - restores active non-expired session in foreground and starts capture without reusing old coordinates`() = runTest(UnconfinedTestDispatcher()) {
        val env = RecoveryEnv(initialForeground = true, initialAvailability = PhoneLocationAvailability.AVAILABLE)
        env.eventsMap["evt-rec-1"] = SosEvent(
            eventId = "evt-rec-1",
            deviceId = "WRIST-01",
            deviceSequence = 1L,
            protocolVersion = 1,
            receivedAt = env.now.minusSeconds(120),
            locationAvailable = true,
            lastLocationSequence = 4L,
            triggeredAt = null,
            processingState = SosEventProcessingState.SESSION_CREATED,
            emergencyId = "em-rec-1",
            lastError = null,
            isSimulatedDemo = false,
        )
        env.sessionsMap["em-rec-1"] = EmergencySession(
            emergencyId = "em-rec-1",
            eventId = "evt-rec-1",
            startedAt = env.now.minusSeconds(120),
            endedAt = null,
            sessionState = SosState.TRACKING,
            phoneLocationState = PhoneLocationState.VALID,
            alertState = AlertDeliveryState.ALERT_SENT,
            trackingUrl = "https://pulseira-sos.web.app/s/tok",
            lastLocationSequence = 4L,
            lastPhoneLocationState = PhoneLocationState.VALID,
            expiresAt = env.now.plusSeconds(3000),
            coordinateRetentionUntil = null,
            isSimulatedDemo = false,
        )

        val coordinator = env.createLocationCoordinator()
        coordinator.start()

        val snap = env.stateMachine.snapshot.value
        assertEquals(SosState.WAITING_LOCATION, snap.state)
        assertEquals("em-rec-1", snap.activeEmergencyId)
        assertNull("Nunca deve exibir coordenada antiga pré-reinício antes de nova amostra", snap.lastPhoneLocationSample)
        assertEquals(1, env.realProvider.observeCallCount)
        assertEquals(1, env.locServiceStarts)

        // Somente após amostra válida pós-reinício a sessão retorna para TRACKING
        env.realProvider.emitSample(
            PhoneLocationSample(
                latitude = -23.55052,
                longitude = -46.633308,
                accuracyMeters = 5.0f,
                capturedAt = env.now,
                receivedAt = env.now,
                provider = "fused",
                isMock = false,
            ),
        )
        assertEquals(SosState.TRACKING, env.stateMachine.snapshot.value.state)
        assertEquals(5L, env.stateMachine.snapshot.value.lastLocationSequence)
    }

    @Test
    fun `test 2 - restores active session in background as DEGRADED without FGS and resumes automatically when app enters foreground`() = runTest(UnconfinedTestDispatcher()) {
        val env = RecoveryEnv(initialForeground = false, initialAvailability = PhoneLocationAvailability.AVAILABLE)
        env.eventsMap["evt-bg"] = SosEvent(
            eventId = "evt-bg",
            deviceId = "WRIST-01",
            deviceSequence = 1L,
            protocolVersion = 1,
            receivedAt = env.now.minusSeconds(30),
            locationAvailable = false,
            lastLocationSequence = null,
            triggeredAt = null,
            processingState = SosEventProcessingState.LOCAL_EVENT_SAVED,
            emergencyId = "em-bg",
            lastError = null,
            isSimulatedDemo = false,
        )
        env.sessionsMap["em-bg"] = EmergencySession(
            emergencyId = "em-bg",
            eventId = "evt-bg",
            startedAt = env.now.minusSeconds(30),
            endedAt = null,
            sessionState = SosState.WAITING_LOCATION,
            phoneLocationState = PhoneLocationState.WAITING_PROVIDER,
            alertState = AlertDeliveryState.ALERT_PENDING,
            trackingUrl = null,
            lastLocationSequence = null,
            lastPhoneLocationState = null,
            expiresAt = env.now.plusSeconds(3500),
            coordinateRetentionUntil = null,
            isSimulatedDemo = false,
        )

        val coordinator = SosLocationCoordinator(
            stateMachine = env.stateMachine,
            realLocationProvider = env.realProvider,
            demoLocationProvider = env.demoProvider,
            deviceRepository = env.deviceRepo,
            historyRepository = env.historyRepo,
            backendContract = env.backend,
            serviceController = env.serviceController,
            notificationController = env.notificationController,
            foregroundStateProvider = env.foregroundProvider,
            recoveryManager = env.createRecoveryManager(),
            scope = backgroundScope,
            clock = { env.now },
        )
        coordinator.start()

        // Em segundo plano após restart: sessão recuperada em DEGRADED, sem chamar provedor nem FGS
        assertEquals(SosState.DEGRADED, env.stateMachine.snapshot.value.state)
        assertEquals(0, env.realProvider.observeCallCount)
        assertEquals(0, env.locServiceStarts)

        // Quando o usuário abre o app (foreground = true), a captura inicia automaticamente
        env.foregroundProvider.setForeground(true)
        assertEquals(1, env.realProvider.observeCallCount)
        assertEquals(1, env.locServiceStarts)
        assertEquals(LocationCaptureState.CAPTURING, coordinator.captureSnapshot.value.captureState)
    }

    @Test
    fun `test 3 - expired session in Room is finalized as EXPIRED on recovery with endedAt equal expiresAt and 24h retention`() = runTest(UnconfinedTestDispatcher()) {
        val env = RecoveryEnv(initialForeground = true)
        val started = env.now.minusSeconds(7200)
        val expiresAt = env.now.minusSeconds(60) // já expirou

        env.sessionsMap["em-expired"] = EmergencySession(
            emergencyId = "em-expired",
            eventId = "evt-expired",
            startedAt = started,
            endedAt = null,
            sessionState = SosState.TRACKING,
            phoneLocationState = PhoneLocationState.VALID,
            alertState = AlertDeliveryState.ALERT_SENT,
            trackingUrl = "https://pulseira-sos.web.app/s/expired",
            lastLocationSequence = 2L,
            lastPhoneLocationState = PhoneLocationState.VALID,
            expiresAt = expiresAt,
            coordinateRetentionUntil = null,
            isSimulatedDemo = false,
        )

        val result = env.createRecoveryManager().recoverAndReconcile()
        assertNull(result.restoredEmergencyId)
        assertEquals(listOf("em-expired"), result.finalizedExpiredIds)
        assertEquals(SosState.IDLE, env.stateMachine.snapshot.value.state)
        assertEquals(0, env.realProvider.observeCallCount)

        val finalized = env.sessionsMap["em-expired"]!!
        assertEquals(SosState.EXPIRED, finalized.sessionState)
        assertEquals(expiresAt, finalized.endedAt)
        assertEquals(CoordinateRetentionPolicy.computeRetentionUntil(expiresAt), finalized.coordinateRetentionUntil)
        assertNull(finalized.trackingUrl)
    }

    @Test
    fun `test 4 - closed, expired and closing sessions are never reactivated and duplicate eventIds stay blocked`() = runTest(UnconfinedTestDispatcher()) {
        val env = RecoveryEnv(initialForeground = true)
        val oldEnd = env.now.minusSeconds(1000)

        env.sessionsMap["em-closed"] = EmergencySession(
            emergencyId = "em-closed",
            eventId = "evt-closed",
            startedAt = oldEnd.minusSeconds(600),
            endedAt = oldEnd,
            sessionState = SosState.CLOSED,
            phoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
            alertState = AlertDeliveryState.ALERT_DELIVERED,
            trackingUrl = null,
            lastLocationSequence = 1L,
            lastPhoneLocationState = PhoneLocationState.VALID,
            expiresAt = oldEnd.plusSeconds(3000),
            coordinateRetentionUntil = CoordinateRetentionPolicy.computeRetentionUntil(oldEnd),
            isSimulatedDemo = false,
        )
        env.sessionsMap["em-closing"] = EmergencySession(
            emergencyId = "em-closing",
            eventId = "evt-closing",
            startedAt = env.now.minusSeconds(500),
            endedAt = null,
            sessionState = SosState.CLOSING,
            phoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
            alertState = AlertDeliveryState.ALERT_SENT,
            trackingUrl = "https://pulseira-sos.web.app/s/stale-closing",
            lastLocationSequence = 1L,
            lastPhoneLocationState = PhoneLocationState.VALID,
            expiresAt = env.now.plusSeconds(3100),
            coordinateRetentionUntil = null,
            isSimulatedDemo = false,
        )

        val res = env.createRecoveryManager().recoverAndReconcile()
        assertNull(res.restoredEmergencyId)
        assertEquals(listOf("em-closing"), res.finalizedClosingIds)
        assertEquals(SosState.IDLE, env.stateMachine.snapshot.value.state)
        assertNull(env.sessionsMap["em-closing"]!!.trackingUrl)
        assertEquals(SosState.CLOSED, env.sessionsMap["em-closing"]!!.sessionState)

        // Evento antigo não pode disparar nova emergência após reinício
        val replay = env.stateMachine.dispatch(
            SosAction.ReceiveSosTrigger(
                SosEvent(
                    eventId = "evt-closed",
                    deviceId = "WRIST-01",
                    deviceSequence = 99L,
                    protocolVersion = 1,
                    receivedAt = env.now,
                    locationAvailable = null,
                    lastLocationSequence = null,
                    triggeredAt = null,
                    processingState = SosEventProcessingState.TRIGGER_RECEIVED,
                    emergencyId = null,
                    lastError = null,
                ),
            ),
        )
        assertTrue(replay is SosTransitionResult.IdempotentIgnored)
    }

    @Test
    fun `test 5 & 6 - background FGS restriction skips location capture without service and system kill cancels provider`() = runTest(UnconfinedTestDispatcher()) {
        val env = RecoveryEnv(initialForeground = false, initialAvailability = PhoneLocationAvailability.AVAILABLE)
        env.restrictNextLocationService = true

        val coordinator = SosLocationCoordinator(
            stateMachine = env.stateMachine,
            realLocationProvider = env.realProvider,
            demoLocationProvider = env.demoProvider,
            deviceRepository = env.deviceRepo,
            historyRepository = env.historyRepo,
            backendContract = env.backend,
            serviceController = env.serviceController,
            notificationController = env.notificationController,
            foregroundStateProvider = env.foregroundProvider,
            recoveryManager = env.createRecoveryManager(),
            scope = backgroundScope,
            clock = { env.now },
        )
        coordinator.start()

        // Dispara SOS vindo do BLE em segundo plano quando o Android bloqueia FGS location
        val evt = SosEvent(
            eventId = "evt-bg-fgs",
            deviceId = "WRIST-01",
            deviceSequence = 1L,
            protocolVersion = 1,
            receivedAt = env.now,
            locationAvailable = null,
            lastLocationSequence = null,
            triggeredAt = null,
            processingState = SosEventProcessingState.LOCAL_EVENT_SAVED,
            emergencyId = "em-bg-fgs",
            lastError = null,
            isSimulatedDemo = false,
        )
        env.sessionsMap["em-bg-fgs"] = EmergencySession(
            emergencyId = "em-bg-fgs",
            eventId = "evt-bg-fgs",
            startedAt = env.now,
            endedAt = null,
            sessionState = SosState.WAITING_LOCATION,
            phoneLocationState = PhoneLocationState.WAITING_PROVIDER,
            alertState = AlertDeliveryState.ALERT_PENDING,
            trackingUrl = null,
            lastLocationSequence = null,
            lastPhoneLocationState = null,
            expiresAt = env.now.plusSeconds(3600),
            coordinateRetentionUntil = null,
            isSimulatedDemo = false,
        )
        env.stateMachine.dispatch(SosAction.ArmMonitoring("WRIST-01"))
        env.stateMachine.dispatch(SosAction.ReceiveSosTrigger(evt))
        env.stateMachine.dispatch(SosAction.ConfirmLocalEventSaved("evt-bg-fgs"))
        env.stateMachine.dispatch(SosAction.RequestRemoteSession("evt-bg-fgs"))
        env.stateMachine.dispatch(SosAction.ConfirmSessionCreated("em-bg-fgs", hasPhoneLocation = false))

        assertEquals(0, env.realProvider.observeCallCount)
        assertEquals(1, env.degradedNotifications)
        assertEquals(LocationCaptureState.DEGRADED_SERVICE_RESTRICTED, coordinator.captureSnapshot.value.captureState)
        assertEquals(SosState.DEGRADED, env.stateMachine.snapshot.value.state)

        // Ao abrir o app (foreground) com FGS liberado, retoma captura automaticamente
        env.restrictNextLocationService = false
        env.foregroundProvider.setForeground(true)
        assertEquals(1, env.realProvider.observeCallCount)
        assertEquals(1, env.realProvider.activeSubscriberCount)
        assertEquals(1, env.locServiceStarts)

        // Simulando destruição do Service pelo sistema Android -> cancela provedor imediatamente
        coordinator.onServiceDestroyedBySystem()
        assertEquals(0, env.realProvider.activeSubscriberCount)
        assertEquals(LocationCaptureState.STOPPED, coordinator.captureSnapshot.value.captureState)
    }

    @Test
    fun `test 7 - BleSosCoordinator never starts BleMonitorForegroundService for DEMO_MOCK or UNCONFIGURED transport`() = runTest(UnconfinedTestDispatcher()) {
        val env = RecoveryEnv()
        val codec = ReferenceJsonBlePacketCodec()

        val fakeUnconfiguredPhysical = object : BleTransport {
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
            override suspend fun connect(target: br.edu.pulseirasos.android.core.ble.BleConnectionTarget) =
                Result.failure<Unit>(IllegalStateException("UNCONFIGURED"))
            override suspend fun disconnect() = Unit
            override suspend fun readDeviceStatus() = Result.failure<ByteArray>(IllegalStateException("UNCONFIGURED"))
            override suspend fun writeAppCommand(payload: ByteArray, correlatedEventId: String?) =
                Result.failure<Unit>(IllegalStateException("UNCONFIGURED"))
            override fun close() = Unit
        }

        val sim = DemoMockBleSimulator(codec = codec, clock = { env.now })
        val selectable = SelectableBleTransport(
            physicalTransport = fakeUnconfiguredPhysical,
            demoSimulator = sim,
            startInSimulatorMode = true,
        )

        val bleCoordinator = BleSosCoordinator(
            transport = selectable,
            codec = codec,
            validator = BlePacketValidator(),
            deviceRepository = env.deviceRepo,
            contactRepository = env.contactRepo,
            historyRepository = env.historyRepo,
            backendContract = env.backend,
            stateMachine = env.stateMachine,
            serviceController = env.serviceController,
            scope = backgroundScope,
            clock = { env.now },
        )
        bleCoordinator.start()

        // Mesmo conectado no simulador DEMO/MOCK, serviço connectedDevice físico nunca é iniciado
        sim.connect("WRIST-01")
        assertEquals(0, env.bleServiceStarts)
        assertTrue(env.bleServiceStops >= 1)

        // Em modo físico UNCONFIGURED, também não inicia
        selectable.selectSimulatorMode(false)
        assertEquals(0, env.bleServiceStarts)
        assertNotNull(BleGattConfig())
    }
}
