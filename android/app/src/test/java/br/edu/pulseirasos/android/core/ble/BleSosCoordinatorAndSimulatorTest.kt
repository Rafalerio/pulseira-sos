package br.edu.pulseirasos.android.core.ble

import br.edu.pulseirasos.android.data.repository.Stage3EmergencyBackendContract
import br.edu.pulseirasos.android.domain.model.ConnectionState
import br.edu.pulseirasos.android.domain.model.EmergencyContact
import br.edu.pulseirasos.android.domain.model.EmergencySession
import br.edu.pulseirasos.android.domain.model.PairedDevice
import br.edu.pulseirasos.android.domain.model.PendingOperation
import br.edu.pulseirasos.android.domain.model.PendingOperationType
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class BleSosCoordinatorAndSimulatorTest {

    private class RecordingEnv(isDemoBackend: Boolean = true) {
        val executionTimeline = mutableListOf<String>()
        val now: Instant = Instant.parse("2026-11-24T06:00:00Z")
        val codec = ReferenceJsonBlePacketCodec()
        val validator = BlePacketValidator()
        val stateMachine = SosStateMachine(clock = { now })
        val backend = Stage3EmergencyBackendContract(isDemoMode = isDemoBackend)

        val devicesFlow = MutableStateFlow(
            listOf(
                PairedDevice(
                    deviceId = "DEMO-WRIST-001",
                    displayName = "Pulseira Demo Uno R3",
                    associationId = "assoc-demo",
                    lastKnownBattery = null,
                    lastPhoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
                    lastPhoneLocationReceivedAt = null,
                    lastSeenAt = now,
                    connectionState = ConnectionState.DISCONNECTED,
                    firmwareVersion = "0.1.0",
                    isPrimary = true,
                    isSimulatedDemo = true,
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
            override suspend fun getLastDeviceSequence(deviceId: String): Long? =
                eventsMap.values.filter { it.deviceId == deviceId }.maxOfOrNull { it.deviceSequence }

            override suspend fun saveEvent(event: SosEvent) {
                executionTimeline += "ROOM_SAVE_EVENT:${event.eventId}:${event.processingState.name}"
                eventsMap[event.eventId] = event
                eventsFlow.value = eventsMap.values.toList()
            }

            override suspend fun saveSession(session: EmergencySession) {
                executionTimeline += "ROOM_SAVE_SESSION:${session.emergencyId}"
                sessionsFlow.value = sessionsFlow.value.filterNot { it.emergencyId == session.emergencyId } + session
            }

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
            clock = { env.now },
        )
        coordinator.start()

        assertTrue(env.rawSimulator.connect("DEMO-WRIST-001").isSuccess)
        assertEquals(BleConnectionPhase.READY, env.rawSimulator.snapshot.value.phase)

        val emitted = env.rawSimulator.emitValidSosEvent().getOrThrow()
        testScheduler.advanceUntilIdle()

        // Verifica ordem determinística: gravação LOCAL_EVENT_SAVED no Room ANTES do ACK BLE!
        val saveIdx = env.executionTimeline.indexOf("ROOM_SAVE_EVENT:${emitted.eventId}:LOCAL_EVENT_SAVED")
        val ackIdx = env.executionTimeline.indexOf("BLE_WRITE_ACK:${emitted.eventId}:LOCAL_PERSISTED")
        assertTrue("Evento deve ser salvo no Room", saveIdx >= 0)
        assertTrue("ACK deve ser escrito após persistência", ackIdx > saveIdx)
        assertEquals(1, env.sessionsFlow.value.size)
        assertEquals(SosState.WAITING_LOCATION, env.stateMachine.snapshot.value.state)

        // Repetição do mesmo eventId (simulação de retransmissão BLE por perda de ACK no ar)
        env.rawSimulator.emitDuplicateLastSosEvent().getOrThrow()
        testScheduler.advanceUntilIdle()

        // Nenhuma segunda sessão é criada, mas um ACK idempotente DUPLICATE_PERSISTED é enviado!
        assertEquals(1, env.sessionsFlow.value.size)
        assertEquals(1, env.eventsMap.size)
        assertTrue(env.executionTimeline.contains("BLE_WRITE_ACK:${emitted.eventId}:DUPLICATE_PERSISTED"))
        assertEquals(2, env.rawSimulator.snapshot.value.acksSentCount)
    }

    @Test
    fun `ACK write failure preserves local persisted SOS_EVENT and enqueues SEND_BLE_ACK in outbox`() = runTest(UnconfinedTestDispatcher()) {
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

        val saved = env.eventsMap[emitted.eventId]
        assertNotNull("Evento local jamais pode ser perdido se o ACK falhar", saved)
        assertTrue(
            env.outboxFlow.value.any {
                it.operationType == PendingOperationType.SEND_BLE_ACK && it.idempotencyKey == "ack:${emitted.eventId}"
            },
        )
        assertEquals(0, env.rawSimulator.snapshot.value.acksSentCount)
    }

    @Test
    fun `simulator safely rejects regressive sequence, malformed frame, wrong version, intruder device and updates DEVICE_STATUS`() = runTest(UnconfinedTestDispatcher()) {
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

        // 1. Emite evento válido inicial (seq=1) e encerra sessão para voltar a MONITORING
        env.rawSimulator.emitValidSosEvent().getOrThrow()
        env.stateMachine.dispatch(SosAction.RequestCloseSession)
        env.stateMachine.dispatch(SosAction.ConfirmSessionClosed)
        env.stateMachine.dispatch(SosAction.ResetAfterTerminalState(rearmMonitoring = true))
        assertEquals(1, env.eventsMap.size)
        val acksAfterFirst = env.rawSimulator.snapshot.value.acksSentCount

        // 2. Sequência regressiva (seq=0 <= 1) -> rejeitada sem nova sessão nem ACK
        env.rawSimulator.emitRegressiveSequenceSosEvent().getOrThrow()
        // 3. Payload truncado/malformado -> rejeitado
        env.rawSimulator.emitMalformedPayload().getOrThrow()
        // 4. Versão incompatível (v99) -> rejeitada
        env.rawSimulator.emitIncompatibleVersionEvent().getOrThrow()
        // 5. Dispositivo não associado -> rejeitado
        env.rawSimulator.emitUnassociatedDeviceEvent("INTRUDER-999").getOrThrow()

        assertEquals(1, env.eventsMap.size)
        assertEquals(1, env.sessionsFlow.value.size)
        assertEquals(acksAfterFirst, env.rawSimulator.snapshot.value.acksSentCount)

        // 6. DEVICE_STATUS válido atualiza firmware e bateria do dispositivo associado
        env.rawSimulator.emitDeviceStatus(
            operationalState = "READY_BENCH",
            firmwareVersion = "0.3.1-uno",
            batteryPercentage = 76,
        ).getOrThrow()

        val updatedDevice = env.devicesFlow.value.first { it.deviceId == "DEMO-WRIST-001" }
        assertEquals("0.3.1-uno", updatedDevice.firmwareVersion)
        assertEquals(76, updatedDevice.lastKnownBattery)

        // 7. Queda inesperada de conexão BLE transita simulador para ERROR e desconecta dispositivo
        env.rawSimulator.simulateUnexpectedConnectionLoss()
        assertEquals(BleConnectionPhase.ERROR, env.rawSimulator.snapshot.value.phase)
    }
}
