package br.edu.pulseirasos.android.core.ble

import br.edu.pulseirasos.android.data.repository.Stage4EmergencyBackendContract
import br.edu.pulseirasos.android.domain.model.ConnectionState
import br.edu.pulseirasos.android.domain.model.CoordinateRetentionPolicy
import br.edu.pulseirasos.android.domain.model.EmergencyContact
import br.edu.pulseirasos.android.domain.model.EmergencySession
import br.edu.pulseirasos.android.domain.model.PairedDevice
import br.edu.pulseirasos.android.domain.model.PendingOperation
import br.edu.pulseirasos.android.domain.model.PendingOperationType
import br.edu.pulseirasos.android.domain.model.PersistedLocationSample
import br.edu.pulseirasos.android.domain.model.PhoneLocationState
import br.edu.pulseirasos.android.domain.model.SosEvent
import br.edu.pulseirasos.android.domain.model.SosState
import br.edu.pulseirasos.android.domain.repository.ContactRepository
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class BleSosCoordinatorAndSimulatorTest {

    private class RecordingEnv(
        isDemoBackend: Boolean = true,
        var internetOnline: Boolean = true,
    ) {
        val executionTimeline = mutableListOf<String>()
        val now: Instant = Instant.parse("2026-11-24T06:00:00Z")
        val codec = ReferenceJsonBlePacketCodec()
        val validator = BlePacketValidator()
        val stateMachine = SosStateMachine(clock = { now })
        val backend = Stage4EmergencyBackendContract(isDemoMode = isDemoBackend)

        val devicesFlow = MutableStateFlow(
            listOf(
                PairedDevice(
                    deviceId = "DEMO-WRIST-001",
                    displayName = "Pulseira Demo",
                    bluetoothAddress = null,
                    associationId = "assoc-demo",
                    lastKnownBattery = null,
                    lastPhoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
                    lastPhoneLocationReceivedAt = null,
                    lastSeenAt = now,
                    connectionState = ConnectionState.DISCONNECTED,
                    firmwareVersion = "0.4.0",
                    isPrimary = true,
                    isSimulatedDemo = isDemoBackend,
                ),
            ),
        )

        val contactsFlow = MutableStateFlow(
            listOf(
                EmergencyContact(
                    contactId = "contact-1",
                    name = "Contato Principal",
                    phoneE164 = "+5511999990001",
                    isVerified = false,
                    notificationOptIn = true,
                    isPrimary = true,
                ),
            ),
        )

        val eventsMap = LinkedHashMap<String, SosEvent>()
        val sessionsMap = LinkedHashMap<String, EmergencySession>()
        val samplesMap = LinkedHashMap<String, PersistedLocationSample>()
        val eventsFlow = MutableStateFlow<List<SosEvent>>(emptyList())
        val sessionsFlow = MutableStateFlow<List<EmergencySession>>(emptyList())
        val outboxFlow = MutableStateFlow<List<PendingOperation>>(emptyList())

        val deviceRepo = object : DeviceRepository {
            override fun observeDevices(): Flow<List<PairedDevice>> = devicesFlow
            override fun observePrimaryDevice(): Flow<PairedDevice?> = devicesFlow.map { it.firstOrNull { d -> d.isPrimary } }
            override suspend fun saveDevice(device: PairedDevice) {
                devicesFlow.value = devicesFlow.value.filterNot { it.deviceId == device.deviceId } + device
            }
            override suspend fun removeDevice(deviceId: String) {
                devicesFlow.value = devicesFlow.value.filterNot { it.deviceId == deviceId }
            }
        }

        val contactRepo = object : ContactRepository {
            override fun observeContacts(): Flow<List<EmergencyContact>> = contactsFlow
            override fun observePrimaryContact(): Flow<EmergencyContact?> = contactsFlow.map { it.firstOrNull { c -> c.isPrimary } }
            override suspend fun saveContact(contact: EmergencyContact) {
                contactsFlow.value = contactsFlow.value + contact
            }
            override suspend fun setPrimaryContact(contactId: String) = Unit
            override suspend fun removeContact(contactId: String) = Unit
        }

        val historyRepo = object : SosHistoryRepository {
            override fun observeEvents(): Flow<List<SosEvent>> = eventsFlow
            override fun observeSessions(): Flow<List<EmergencySession>> = sessionsFlow
            override fun observePendingOperations(): Flow<List<PendingOperation>> = outboxFlow
            override suspend fun getEventById(eventId: String): SosEvent? = eventsMap[eventId]
            override suspend fun getSessionById(emergencyId: String): EmergencySession? = sessionsMap[emergencyId]
            override suspend fun getLastDeviceSequence(deviceId: String): Long? =
                eventsMap.values.filter { it.deviceId == deviceId }.maxOfOrNull { it.deviceSequence }

            override suspend fun saveEvent(event: SosEvent) {
                executionTimeline += "ROOM_SAVE_EVENT:${event.eventId}:${event.processingState.name}"
                eventsMap[event.eventId] = event
                eventsFlow.value = eventsMap.values.toList()
            }

            override suspend fun saveSession(session: EmergencySession) {
                executionTimeline += "ROOM_SAVE_SESSION:${session.emergencyId}"
                sessionsMap[session.emergencyId] = session
                sessionsFlow.value = sessionsMap.values.toList()
            }

            override suspend fun saveLocationSample(sample: PersistedLocationSample) {
                samplesMap[sample.sampleId] = sample
            }

            override suspend fun getReadableLocationSamples(emergencyId: String, now: Instant): List<PersistedLocationSample> =
                samplesMap.values.filter { it.emergencyId == emergencyId }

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
                    trackingUrl = null,
                    coordinateRetentionUntil = CoordinateRetentionPolicy.computeRetentionUntil(ended),
                )
                sessionsMap[emergencyId] = updated
                sessionsFlow.value = sessionsMap.values.toList()
                return updated
            }

            override suspend fun purgeExpiredCoordinates(now: Instant): Int = 0

            override suspend fun enqueuePendingOperation(operation: PendingOperation) {
                executionTimeline += "ROOM_ENQUEUE_OUTBOX:${operation.operationType.name}:${operation.idempotencyKey}"
                outboxFlow.value = outboxFlow.value + operation
            }
        }

        val rawSimulator = DemoMockBleSimulator(codec = codec, clock = { now })

        val recordingTransport = object : BleTransport by rawSimulator {
            override suspend fun writeAppCommand(payload: ByteArray, correlatedEventId: String?): Result<Unit> {
                val decodedText = String(payload, StandardCharsets.UTF_8)
                val statusTag = if (decodedText.contains("DUPLICATE_PERSISTED")) "DUPLICATE_PERSISTED" else "LOCAL_PERSISTED"
                executionTimeline += "BLE_WRITE_ACK:${correlatedEventId}:$statusTag"
                return rawSimulator.writeAppCommand(payload, correlatedEventId)
            }
        }
    }

    @Test
    fun `persists SOS_EVENT to Room strictly before writing BLE ACK and handles duplicate idempotently`() = runTest(UnconfinedTestDispatcher()) {
        val env = RecordingEnv(isDemoBackend = true)
        val coordinator = BleSosCoordinator(
            transport = env.recordingTransport,
            codec = env.codec,
            validator = env.validator,
            deviceRepository = env.deviceRepo,
            contactRepository = env.contactRepo,
            historyRepository = env.historyRepo,
            backendContract = env.backend,
            stateMachine = env.stateMachine,
            scope = backgroundScope,
            isInternetAvailable = { env.internetOnline },
            clock = { env.now },
        )
        coordinator.start()

        assertTrue(env.rawSimulator.connect(BleConnectionTarget("DEMO-WRIST-001", bluetoothAddress = null)).isSuccess)
        assertNull(env.rawSimulator.snapshot.value.connectedBluetoothAddress)
        assertEquals("DEMO-WRIST-001", env.rawSimulator.snapshot.value.connectedDeviceId)

        val emitted = env.rawSimulator.emitValidSosEvent().getOrThrow()

        val saveIdx = env.executionTimeline.indexOf("ROOM_SAVE_EVENT:${emitted.eventId}:LOCAL_EVENT_SAVED")
        val ackIdx = env.executionTimeline.indexOf("BLE_WRITE_ACK:${emitted.eventId}:LOCAL_PERSISTED")
        assertTrue("Evento deve ser salvo no Room", saveIdx >= 0)
        assertTrue("ACK deve ser escrito após persistência", ackIdx > saveIdx)
        assertEquals(1, env.sessionsFlow.value.size)
        assertEquals(SosState.WAITING_LOCATION, env.stateMachine.snapshot.value.state)

        env.rawSimulator.emitDuplicateLastSosEvent().getOrThrow()
        assertEquals(1, env.sessionsFlow.value.size)
        assertEquals(1, env.eventsMap.size)
        assertTrue(env.executionTimeline.contains("BLE_WRITE_ACK:${emitted.eventId}:DUPLICATE_PERSISTED"))
    }

    @Test
    fun `preserves local SOS_EVENT and queues CREATE_SESSION when internet is unavailable`() = runTest(UnconfinedTestDispatcher()) {
        val env = RecordingEnv(isDemoBackend = false, internetOnline = false)
        val coordinator = BleSosCoordinator(
            transport = env.recordingTransport,
            codec = env.codec,
            validator = env.validator,
            deviceRepository = env.deviceRepo,
            contactRepository = env.contactRepo,
            historyRepository = env.historyRepo,
            backendContract = env.backend,
            stateMachine = env.stateMachine,
            scope = backgroundScope,
            isInternetAvailable = { env.internetOnline },
            clock = { env.now },
        )
        coordinator.start()
        env.rawSimulator.connect("DEMO-WRIST-001")

        val payload = BleSosEventPayload(
            protocolVersion = 1,
            deviceId = "DEMO-WRIST-001",
            eventId = "offline-evt-01",
            sequence = 1L,
        )
        coordinator.processInboundNotification(
            BleInboundNotification(
                role = BleCharacteristicRole.SOS_EVENT,
                sourceDeviceId = "DEMO-WRIST-001",
                rawPayload = env.codec.encodeSosEventFrame(payload),
                receivedAt = env.now,
                isSimulatedDemo = false,
            ),
        )

        assertNotNull(env.eventsMap["offline-evt-01"])
        assertEquals(SosState.RETRY_PENDING, env.stateMachine.snapshot.value.state)
        assertTrue(
            env.outboxFlow.value.any {
                it.operationType == PendingOperationType.CREATE_SESSION && it.idempotencyKey == "offline-evt-01"
            },
        )
    }

    @Test
    fun `ACK write failure preserves local persisted SOS_EVENT and enqueues SEND_BLE_ACK`() = runTest(UnconfinedTestDispatcher()) {
        val env = RecordingEnv(isDemoBackend = true)
        val coordinator = BleSosCoordinator(
            transport = env.recordingTransport,
            codec = env.codec,
            validator = env.validator,
            deviceRepository = env.deviceRepo,
            contactRepository = env.contactRepo,
            historyRepository = env.historyRepo,
            backendContract = env.backend,
            stateMachine = env.stateMachine,
            scope = backgroundScope,
            clock = { env.now },
        )
        coordinator.start()
        env.rawSimulator.connect("DEMO-WRIST-001")
        env.rawSimulator.setFailNextAckWrite(true)

        val emitted = env.rawSimulator.emitValidSosEvent().getOrThrow()
        assertNotNull(env.eventsMap[emitted.eventId])
        assertTrue(
            env.outboxFlow.value.any {
                it.operationType == PendingOperationType.SEND_BLE_ACK && it.idempotencyKey == "ack:${emitted.eventId}"
            },
        )
    }

    @Test
    fun `simulator rejects regressive sequence, malformed frame, wrong version, intruder device and updates DEVICE_STATUS`() = runTest(UnconfinedTestDispatcher()) {
        val env = RecordingEnv(isDemoBackend = true)
        val coordinator = BleSosCoordinator(
            transport = env.recordingTransport,
            codec = env.codec,
            validator = env.validator,
            deviceRepository = env.deviceRepo,
            contactRepository = env.contactRepo,
            historyRepository = env.historyRepo,
            backendContract = env.backend,
            stateMachine = env.stateMachine,
            scope = backgroundScope,
            clock = { env.now },
        )
        coordinator.start()
        env.rawSimulator.connect("DEMO-WRIST-001")

        env.rawSimulator.emitValidSosEvent().getOrThrow()
        env.stateMachine.dispatch(SosAction.RequestCloseSession)
        env.stateMachine.dispatch(SosAction.ConfirmSessionClosed)
        env.stateMachine.dispatch(SosAction.ResetAfterTerminalState(rearmMonitoring = true))
        val acksAfterFirst = env.rawSimulator.snapshot.value.acksSentCount

        env.rawSimulator.emitRegressiveSequenceSosEvent().getOrThrow()
        env.rawSimulator.emitMalformedPayload().getOrThrow()
        env.rawSimulator.emitIncompatibleVersionEvent().getOrThrow()
        env.rawSimulator.emitUnassociatedDeviceEvent("INTRUDER-999").getOrThrow()

        assertEquals(1, env.eventsMap.size)
        assertEquals(1, env.sessionsFlow.value.size)
        assertEquals(acksAfterFirst, env.rawSimulator.snapshot.value.acksSentCount)

        env.rawSimulator.emitDeviceStatus(
            operationalState = "READY_DEMO",
            firmwareVersion = "0.4.1",
            batteryPercentage = 81,
        ).getOrThrow()
        val updatedDevice = env.devicesFlow.value.first { it.deviceId == "DEMO-WRIST-001" }
        assertEquals("0.4.1", updatedDevice.firmwareVersion)
        assertEquals(81, updatedDevice.lastKnownBattery)
    }

    @Test
    fun `production coordinator rejects simulated events and PULSEIRA-SMARTPHONE`() = runTest(UnconfinedTestDispatcher()) {
        val env = RecordingEnv(isDemoBackend = false)
        val coordinator = BleSosCoordinator(
            transport = env.recordingTransport,
            codec = env.codec,
            validator = env.validator,
            deviceRepository = env.deviceRepo,
            contactRepository = env.contactRepo,
            historyRepository = env.historyRepo,
            backendContract = env.backend,
            stateMachine = env.stateMachine,
            scope = backgroundScope,
            clock = { env.now },
            allowSimulatedEvents = false,
        )
        coordinator.start()

        env.recordingTransport.inboundNotifications // ensure initialized
        coordinator.processInboundNotification(
            BleInboundNotification(
                role = null,
                rawPayload = """{"protocol_version":1,"message_type":"SOS_TRIGGER","device_id":"DEMO-WRIST-001","event_id":"sim-evt-1","sequence":1}""".toByteArray(),
                receivedAt = env.now,
                isSimulatedDemo = true,
                sourceDeviceId = "DEMO-WRIST-001",
            ),
        )
        coordinator.processInboundNotification(
            BleInboundNotification(
                role = null,
                rawPayload = """{"protocol_version":1,"message_type":"SOS_TRIGGER","device_id":"PULSEIRA-SMARTPHONE","event_id":"fake-phone-1","sequence":1}""".toByteArray(),
                receivedAt = env.now,
                isSimulatedDemo = false,
                sourceDeviceId = "PULSEIRA-SMARTPHONE",
            ),
        )

        assertTrue(env.eventsMap.isEmpty())
        assertFalse(env.stateMachine.snapshot.value.isEmergencyActive)
    }
}
