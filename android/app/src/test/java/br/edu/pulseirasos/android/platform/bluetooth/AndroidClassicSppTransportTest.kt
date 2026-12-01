package br.edu.pulseirasos.android.platform.bluetooth

import br.edu.pulseirasos.android.core.ble.BleConnectionPhase
import br.edu.pulseirasos.android.core.ble.BleConnectionTarget
import br.edu.pulseirasos.android.core.ble.BleDiagnosticCategory
import br.edu.pulseirasos.android.core.ble.BleInboundNotification
import br.edu.pulseirasos.android.core.ble.BlePacketValidator
import br.edu.pulseirasos.android.core.ble.BleSosCoordinator
import br.edu.pulseirasos.android.core.ble.BleTransportMode
import br.edu.pulseirasos.android.core.ble.DemoMockBleSimulator
import br.edu.pulseirasos.android.core.ble.ReferenceJsonBlePacketCodec
import br.edu.pulseirasos.android.core.ble.SelectableBleTransport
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
import br.edu.pulseirasos.android.domain.model.SosEventProcessingState
import br.edu.pulseirasos.android.domain.model.SosState
import br.edu.pulseirasos.android.domain.repository.ContactRepository
import br.edu.pulseirasos.android.domain.repository.DeviceRepository
import br.edu.pulseirasos.android.domain.repository.SosHistoryRepository
import br.edu.pulseirasos.android.domain.statemachine.SosStateMachine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class AndroidClassicSppTransportTest {

    private lateinit var ioDispatcher: ExecutorCoroutineDispatcher
    private lateinit var transportScope: CoroutineScope

    @Before
    fun setUp() {
        ioDispatcher = Executors.newCachedThreadPool().asCoroutineDispatcher()
        transportScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    }

    @After
    fun tearDown() {
        transportScope.cancel()
        ioDispatcher.close()
    }

    private sealed interface StreamEvent {
        data class Chunk(val bytes: ByteArray) : StreamEvent
        data object Eof : StreamEvent
        data class Failure(val error: IOException) : StreamEvent
    }

    private class FakeSppSocket(
        private val onConnectBehavior: () -> Unit = {},
        private val perWriteDelayMillis: Long = 0L,
        private val timeline: MutableList<String>? = null,
    ) : ClassicSppSocket {

        private val queue = LinkedBlockingQueue<StreamEvent>()
        private var currentChunk: ByteArray? = null
        private var currentOffset: Int = 0
        private val connectedFlag = AtomicBoolean(false)
        private val closedFlag = AtomicBoolean(false)

        val failNextWrite = AtomicBoolean(false)
        private val outputBuffer = ByteArrayOutputStream()
        private val outputLock = Any()

        override val isConnected: Boolean
            get() = connectedFlag.get() && !closedFlag.get()

        fun enqueueInput(text: String) {
            queue.put(StreamEvent.Chunk(text.toByteArray(StandardCharsets.UTF_8)))
        }

        fun enqueueInput(bytes: ByteArray) {
            queue.put(StreamEvent.Chunk(bytes))
        }

        fun signalEof() {
            queue.put(StreamEvent.Eof)
        }

        fun snapshotOutputText(): String = synchronized(outputLock) {
            String(outputBuffer.toByteArray(), StandardCharsets.UTF_8)
        }

        override fun connect() {
            if (closedFlag.get()) throw IOException("Socket fechado antes de connect()")
            onConnectBehavior()
            if (closedFlag.get()) throw IOException("Socket fechado durante connect()")
            connectedFlag.set(true)
        }

        override val inputStream: InputStream = object : InputStream() {
            override fun read(): Int {
                val single = ByteArray(1)
                val n = read(single, 0, 1)
                return if (n < 0) -1 else (single[0].toInt() and 0xFF)
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                if (closedFlag.get()) throw IOException("Socket SPP fechado")

                while (true) {
                    val active = currentChunk
                    if (active != null && currentOffset < active.size) {
                        val toCopy = minOf(len, active.size - currentOffset)
                        System.arraycopy(active, currentOffset, b, off, toCopy)
                        currentOffset += toCopy
                        if (currentOffset >= active.size) {
                            currentChunk = null
                            currentOffset = 0
                        }
                        return toCopy
                    }

                    val event = try {
                        queue.take()
                    } catch (_: InterruptedException) {
                        throw IOException("Leitura SPP interrompida")
                    }
                    when (event) {
                        is StreamEvent.Chunk -> {
                            if (event.bytes.isNotEmpty()) {
                                currentChunk = event.bytes
                                currentOffset = 0
                            }
                        }
                        is StreamEvent.Eof -> return -1
                        is StreamEvent.Failure -> throw event.error
                    }
                }
            }
        }

        override val outputStream: OutputStream = object : OutputStream() {
            override fun write(b: Int) {
                write(byteArrayOf(b.toByte()), 0, 1)
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                if (closedFlag.get() || !connectedFlag.get()) {
                    throw IOException("OutputStream SPP fechado")
                }
                if (failNextWrite.compareAndSet(true, false)) {
                    throw IOException("Falha simulada ao escrever no HC-06")
                }
                // Escreve em duas metades com pequeno atraso quando perWriteDelayMillis > 0
                // para detectar qualquer intercalação se houver falta de serialização.
                val half = if (len > 2 && perWriteDelayMillis > 0L) len / 2 else len
                synchronized(outputLock) {
                    outputBuffer.write(b, off, half)
                }
                if (half < len) {
                    Thread.sleep(perWriteDelayMillis)
                    synchronized(outputLock) {
                        outputBuffer.write(b, off + half, len - half)
                    }
                }
                timeline?.add("SPP_WRITE:${String(b, off, len, StandardCharsets.UTF_8).trimEnd()}")
            }

            override fun flush() {
                if (closedFlag.get() || !connectedFlag.get()) {
                    throw IOException("Flush falhou com socket SPP fechado")
                }
            }
        }

        override fun close() {
            if (closedFlag.compareAndSet(false, true)) {
                connectedFlag.set(false)
                queue.put(StreamEvent.Failure(IOException("Socket SPP fechado")))
            }
        }
    }

    private class FakeBluetoothEnvironment : ClassicBluetoothEnvironment {
        var connectPermissionGranted: Boolean = true
        var bluetoothSupported: Boolean = true
        var bluetoothEnabled: Boolean = true
        var bondState: ClassicBluetoothBondState = ClassicBluetoothBondState.BONDED
        var securityExceptionOnBondCheck: SecurityException? = null
        var socketFactory: (String, UUID) -> FakeSppSocket = { _, _ -> FakeSppSocket() }

        val createdSockets = CopyOnWriteArrayList<FakeSppSocket>()
        val requestedUuids = CopyOnWriteArrayList<UUID>()
        val requestedMacs = CopyOnWriteArrayList<String>()

        override fun hasConnectPermission(): Boolean = connectPermissionGranted
        override fun isBluetoothSupported(): Boolean = bluetoothSupported
        override fun isBluetoothEnabled(): Boolean = bluetoothEnabled

        override fun getBondState(normalizedMacAddress: String): ClassicBluetoothBondState {
            securityExceptionOnBondCheck?.let { throw it }
            return bondState
        }

        override fun createRfcommSocket(normalizedMacAddress: String, serviceUuid: UUID): ClassicSppSocket {
            requestedMacs.add(normalizedMacAddress)
            requestedUuids.add(serviceUuid)
            val socket = socketFactory(normalizedMacAddress, serviceUuid)
            createdSockets.add(socket)
            return socket
        }
    }

    private class CoordinatorTestEnv(
        associatedDeviceId: String? = "PULSEIRA_001",
    ) {
        val now: Instant = Instant.parse("2026-12-01T06:00:00Z")
        val timeline = CopyOnWriteArrayList<String>()
        val codec = ReferenceJsonBlePacketCodec()
        val validator = BlePacketValidator()
        val stateMachine = SosStateMachine(clock = { now })
        val backend = Stage4EmergencyBackendContract(isDemoMode = false)

        val devicesFlow = MutableStateFlow(
            associatedDeviceId?.let { id ->
                listOf(
                    PairedDevice(
                        deviceId = id,
                        displayName = "Pulseira HC-06",
                        bluetoothAddress = "98:D3:31:F5:12:AB",
                        associationId = "assoc-1",
                        lastKnownBattery = null,
                        lastPhoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
                        lastPhoneLocationReceivedAt = null,
                        lastSeenAt = now,
                        connectionState = ConnectionState.DISCONNECTED,
                        firmwareVersion = null,
                        isPrimary = true,
                        isSimulatedDemo = false,
                    ),
                )
            } ?: emptyList(),
        )
        val contactsFlow = MutableStateFlow(
            listOf(
                EmergencyContact(
                    contactId = "c-1",
                    name = "Contato SOS",
                    phoneE164 = "+5511988887777",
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
                synchronized(eventsMap) {
                    devicesFlow.value = devicesFlow.value.filterNot { it.deviceId == device.deviceId } + device
                }
            }
            override suspend fun removeDevice(deviceId: String) {
                devicesFlow.value = devicesFlow.value.filterNot { it.deviceId == deviceId }
            }
        }

        val contactRepo = object : ContactRepository {
            override fun observeContacts(): Flow<List<EmergencyContact>> = contactsFlow
            override fun observePrimaryContact(): Flow<EmergencyContact?> = contactsFlow.map { it.firstOrNull { c -> c.isPrimary } }
            override suspend fun saveContact(contact: EmergencyContact) = Unit
            override suspend fun setPrimaryContact(contactId: String) = Unit
            override suspend fun removeContact(contactId: String) = Unit
        }

        val historyRepo = object : SosHistoryRepository {
            override fun observeEvents(): Flow<List<SosEvent>> = eventsFlow
            override fun observeSessions(): Flow<List<EmergencySession>> = sessionsFlow
            override fun observePendingOperations(): Flow<List<PendingOperation>> = outboxFlow
            override suspend fun getEventById(eventId: String): SosEvent? = synchronized(eventsMap) { eventsMap[eventId] }
            override suspend fun getSessionById(emergencyId: String): EmergencySession? = synchronized(sessionsMap) { sessionsMap[emergencyId] }
            override suspend fun getLastDeviceSequence(deviceId: String): Long? = synchronized(eventsMap) {
                eventsMap.values.filter { it.deviceId == deviceId }.maxOfOrNull { it.deviceSequence }
            }

            override suspend fun saveEvent(event: SosEvent) {
                timeline.add("ROOM_SAVE_EVENT:${event.eventId}:${event.processingState.name}")
                synchronized(eventsMap) {
                    eventsMap[event.eventId] = event
                    eventsFlow.value = eventsMap.values.toList()
                }
            }

            override suspend fun saveSession(session: EmergencySession) {
                timeline.add("ROOM_SAVE_SESSION:${session.emergencyId}")
                synchronized(sessionsMap) {
                    sessionsMap[session.emergencyId] = session
                    sessionsFlow.value = sessionsMap.values.toList()
                }
            }

            override suspend fun saveLocationSample(sample: PersistedLocationSample) {
                samplesMap[sample.sampleId] = sample
            }

            override suspend fun getReadableLocationSamples(emergencyId: String, now: Instant): List<PersistedLocationSample> = emptyList()

            override suspend fun finalizeSessionAndApplyRetention(
                emergencyId: String,
                closedOrExpiredAt: Instant,
                expiredByTimeout: Boolean,
            ): EmergencySession? = null

            override suspend fun purgeExpiredCoordinates(now: Instant): Int = 0

            override suspend fun enqueuePendingOperation(operation: PendingOperation) {
                timeline.add("ROOM_ENQUEUE_OUTBOX:${operation.operationType.name}:${operation.idempotencyKey}")
                outboxFlow.value = outboxFlow.value + operation
            }
        }
    }

    private suspend fun awaitCondition(timeoutMillis: Long = 3_000L, predicate: () -> Boolean) {
        withTimeout(timeoutMillis) {
            while (!predicate()) {
                delay(15L)
            }
        }
    }

    @Test
    fun `config validates standard SPP UUID, custom UUID, MAC normalization, and preconditions without GATT phases`() = runBlocking {
        // Validação estrita de configuração e MAC sem Android Framework
        val defaultConfig = ClassicSppConfig()
        assertTrue(defaultConfig.isConfigured)
        assertEquals(ClassicSppConfig.STANDARD_SPP_UUID, defaultConfig.rfcommUuid)
        assertEquals("98:D3:31:F5:12:AB", ClassicSppConfig.normalizeBluetoothAddressOrNull(" 98:d3:31:f5:12:ab "))
        assertNull(ClassicSppConfig.normalizeBluetoothAddressOrNull("00:00:00:00:00:00"))
        assertNull(ClassicSppConfig.normalizeBluetoothAddressOrNull("INVALID-MAC"))

        val unconfigured = ClassicSppConfig(rfcommUuidRaw = "UNCONFIGURED")
        assertFalse(unconfigured.isConfigured)
        assertNull(unconfigured.rfcommUuid)

        val env = FakeBluetoothEnvironment()
        val unconfiguredTransport = AndroidClassicSppTransport(
            environment = env,
            config = unconfigured,
            scope = transportScope,
            ioDispatcher = ioDispatcher,
        )
        assertEquals(BleConnectionPhase.UNCONFIGURED, unconfiguredTransport.snapshot.value.phase)
        assertTrue(
            unconfiguredTransport.connect(BleConnectionTarget("PULSEIRA_001", "98:D3:31:F5:12:AB")).isFailure,
        )

        // Endereço MAC nulo -> UNCONFIGURED; MAC inválido -> ERROR
        val customUuid = "12345678-0000-1000-8000-00805f9b34fb"
        val observedPhases = CopyOnWriteArrayList<BleConnectionPhase>()
        val transport = AndroidClassicSppTransport(
            environment = env,
            config = ClassicSppConfig(rfcommUuidRaw = customUuid, maxReconnectAttempts = 0),
            scope = transportScope,
            ioDispatcher = ioDispatcher,
        )
        val phaseCollector = launch {
            transport.snapshot.collect { observedPhases.add(it.phase) }
        }

        assertTrue(transport.connect(BleConnectionTarget("PULSEIRA_001", null)).isFailure)
        assertEquals(BleConnectionPhase.UNCONFIGURED, transport.snapshot.value.phase)

        assertTrue(transport.connect(BleConnectionTarget("PULSEIRA_001", "not-a-mac")).isFailure)
        assertEquals(BleConnectionPhase.ERROR, transport.snapshot.value.phase)

        // Sem BLUETOOTH_CONNECT
        env.connectPermissionGranted = false
        val permRes = transport.connect(BleConnectionTarget("PULSEIRA_001", "98:D3:31:F5:12:AB"))
        assertTrue(permRes.exceptionOrNull() is SecurityException)
        assertEquals(BleConnectionPhase.ERROR, transport.snapshot.value.phase)
        env.connectPermissionGranted = true

        // Bluetooth desligado
        env.bluetoothEnabled = false
        assertTrue(transport.connect(BleConnectionTarget("PULSEIRA_001", "98:D3:31:F5:12:AB")).isFailure)
        assertEquals(BleConnectionPhase.ERROR, transport.snapshot.value.phase)
        env.bluetoothEnabled = true

        // Dispositivo não pareado
        env.bondState = ClassicBluetoothBondState.NOT_BONDED
        assertTrue(transport.connect(BleConnectionTarget("PULSEIRA_001", "98:D3:31:F5:12:AB")).isFailure)
        assertEquals(BleConnectionPhase.ERROR, transport.snapshot.value.phase)
        env.bondState = ClassicBluetoothBondState.BONDED

        // SecurityException no connect() não encerra o app
        env.socketFactory = { _, _ -> FakeSppSocket(onConnectBehavior = { throw SecurityException("Revogada") }) }
        assertTrue(transport.connect(BleConnectionTarget("PULSEIRA_001", "98:D3:31:F5:12:AB")).exceptionOrNull() is SecurityException)
        assertEquals(BleConnectionPhase.ERROR, transport.snapshot.value.phase)

        // Conexão válida usando UUID configurável
        env.socketFactory = { _, _ -> FakeSppSocket() }
        assertTrue(transport.connect(BleConnectionTarget("PULSEIRA_001", "98:d3:31:f5:12:ab")).isSuccess)
        val snap = transport.snapshot.value
        assertEquals(BleTransportMode.PHYSICAL_SPP, snap.mode)
        assertEquals(BleConnectionPhase.READY, snap.phase)
        assertEquals("98:D3:31:F5:12:AB", snap.connectedBluetoothAddress)
        assertEquals(UUID.fromString(customUuid), env.requestedUuids.last())
        assertTrue(snap.discoveredCharacteristics.isEmpty())
        assertTrue(snap.notificationsEnabled.isEmpty())

        // Nunca emite fases exclusivas de BLE GATT
        assertFalse(observedPhases.contains(BleConnectionPhase.DISCOVERING_SERVICES))
        assertFalse(observedPhases.contains(BleConnectionPhase.ENABLING_NOTIFICATIONS))

        transport.disconnect()
        phaseCollector.cancel()
        transport.close()
    }

    @Test
    fun `forwards inbound RFCOMM frames through SerialFrameDecoder and decodeInboundFrame to BleSosCoordinator and writes LF ACK after Room persistence`() = runBlocking {
        val coordEnv = CoordinatorTestEnv(associatedDeviceId = "PULSEIRA_001")
        val socket = FakeSppSocket(timeline = coordEnv.timeline)
        val btEnv = FakeBluetoothEnvironment().apply {
            socketFactory = { _, _ -> socket }
        }
        val transport = AndroidClassicSppTransport(
            environment = btEnv,
            config = ClassicSppConfig(maxReconnectAttempts = 0),
            scope = transportScope,
            ioDispatcher = ioDispatcher,
        )
        val coordinator = BleSosCoordinator(
            transport = transport,
            codec = coordEnv.codec,
            validator = coordEnv.validator,
            deviceRepository = coordEnv.deviceRepo,
            contactRepository = coordEnv.contactRepo,
            historyRepository = coordEnv.historyRepo,
            backendContract = coordEnv.backend,
            stateMachine = coordEnv.stateMachine,
            scope = transportScope,
            clock = { coordEnv.now },
        )
        coordinator.start()
        awaitCondition { transport.inboundSubscriberCount.value >= 1 }

        assertTrue(transport.connect(BleConnectionTarget("PULSEIRA_001", "98:D3:31:F5:12:AB")).isSuccess)
        assertEquals(ClassicSppConfig.STANDARD_SPP_UUID, btEnv.requestedUuids.single())

        // Fragmentado em 3 chunks + CRLF (DEVICE_STATUS espontâneo + SOS_TRIGGER + duplicata concatenada)
        val statusMsg = """{"protocol_version":1,"message_type":"DEVICE_STATUS","device_id":"PULSEIRA_001","state":"READY","firmware_version":"1.0","battery_pct":null}"""
        val sosMsg = """{"protocol_version":1,"message_type":"SOS_TRIGGER","device_id":"PULSEIRA_001","event_id":"evt-000001","sequence":1}"""
        val combinedWire = "$statusMsg\r\n$sosMsg\n$sosMsg\r\n"

        socket.enqueueInput(combinedWire.substring(0, 45))
        socket.enqueueInput(combinedWire.substring(45, 160))
        socket.enqueueInput(combinedWire.substring(160))

        awaitCondition {
            transport.snapshot.value.acksSentCount == 2 &&
                coordEnv.sessionsMap.size == 1 &&
                coordEnv.devicesFlow.value.first().firmwareVersion == "1.0"
        }

        // Ordem estrita: Room LOCAL_EVENT_SAVED antes de qualquer ACK escrito no OutputStream
        val saveIdx = coordEnv.timeline.indexOf("ROOM_SAVE_EVENT:evt-000001:LOCAL_EVENT_SAVED")
        val firstAckIdx = coordEnv.timeline.indexOfFirst { it.startsWith("SPP_WRITE:") }
        assertTrue("ROOM_SAVE_EVENT ausente: ${coordEnv.timeline}", saveIdx >= 0)
        assertTrue("SPP_WRITE ausente: ${coordEnv.timeline}", firstAckIdx > saveIdx)

        val expectedLocalAck =
            """{"protocol_version":1,"message_type":"ACK","event_id":"evt-000001","ack_status":"LOCAL_PERSISTED"}""" + "\n"
        val expectedDupAck =
            """{"protocol_version":1,"message_type":"ACK","event_id":"evt-000001","ack_status":"DUPLICATE_PERSISTED"}""" + "\n"
        assertEquals(expectedLocalAck + expectedDupAck, socket.snapshotOutputText())
        assertEquals("evt-000001", transport.snapshot.value.lastAckedEventId)

        // Apenas 1 sessão SOS criada apesar da duplicata
        assertEquals(1, coordEnv.sessionsMap.size)
        assertEquals(SosEventProcessingState.LOCAL_EVENT_SAVED, coordEnv.eventsMap["evt-000001"]?.processingState)

        transport.disconnect()
        transport.close()
    }

    @Test
    fun `invalid lines and oversized frames do not crash reader loop and allow subsequent valid SOS`() = runBlocking {
        val coordEnv = CoordinatorTestEnv(associatedDeviceId = "PULSEIRA_001")
        val socket = FakeSppSocket()
        val btEnv = FakeBluetoothEnvironment().apply {
            socketFactory = { _, _ -> socket }
        }
        val transport = AndroidClassicSppTransport(
            environment = btEnv,
            config = ClassicSppConfig(maxFrameLineBytes = 256, maxReconnectAttempts = 0),
            scope = transportScope,
            ioDispatcher = ioDispatcher,
        )
        val coordinator = BleSosCoordinator(
            transport = transport,
            codec = coordEnv.codec,
            validator = coordEnv.validator,
            deviceRepository = coordEnv.deviceRepo,
            contactRepository = coordEnv.contactRepo,
            historyRepository = coordEnv.historyRepo,
            backendContract = coordEnv.backend,
            stateMachine = coordEnv.stateMachine,
            scope = transportScope,
            clock = { coordEnv.now },
        )
        coordinator.start()
        awaitCondition { transport.inboundSubscriberCount.value >= 1 }

        assertTrue(transport.connect(BleConnectionTarget("PULSEIRA_001", "98:D3:31:F5:12:AB")).isSuccess)

        // 1) Linha acima de 256 bytes, 2) UTF-8 inválido, 3) JSON malformado, 4) campo geo proibido, 5) SOS válido
        val oversized = ("A".repeat(300) + "\n").toByteArray(StandardCharsets.US_ASCII)
        val badUtf8 = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0xFD.toByte(), 1, 2, 3, 4, 5, 6, 0x0A)
        val malformed = "{\"protocol_version\":1,\"broken\n".toByteArray(StandardCharsets.UTF_8)
        val geoPayload =
            """{"protocol_version":1,"message_type":"SOS_TRIGGER","device_id":"PULSEIRA_001","event_id":"evt-geo","sequence":1,"latitude":-23.5}""" + "\n"
        val validSos =
            """{"protocol_version":1,"message_type":"SOS_TRIGGER","device_id":"PULSEIRA_001","event_id":"evt-valid-after-errors","sequence":2}""" + "\n"

        socket.enqueueInput(oversized)
        socket.enqueueInput(badUtf8)
        socket.enqueueInput(malformed)
        socket.enqueueInput(geoPayload.toByteArray(StandardCharsets.UTF_8))
        socket.enqueueInput(validSos.toByteArray(StandardCharsets.UTF_8))

        awaitCondition {
            transport.snapshot.value.acksSentCount == 1 &&
                coordEnv.eventsMap.containsKey("evt-valid-after-errors")
        }

        assertFalse(coordEnv.eventsMap.containsKey("evt-geo"))
        val codecRejectedCount = coordinator.diagnosticLog.value.count {
            it.category == BleDiagnosticCategory.CODEC_REJECTED
        }
        assertEquals(3, codecRejectedCount)
        assertEquals(BleConnectionPhase.READY, transport.snapshot.value.phase)

        transport.disconnect()
        transport.close()
    }

    @Test
    fun `EOF resets decoder discarding partial buffer so next connection starts clean`() = runBlocking {
        val sockets = CopyOnWriteArrayList<FakeSppSocket>()
        val btEnv = FakeBluetoothEnvironment().apply {
            socketFactory = { _, _ -> FakeSppSocket().also { sockets.add(it) } }
        }
        val transport = AndroidClassicSppTransport(
            environment = btEnv,
            config = ClassicSppConfig(
                maxReconnectAttempts = 1,
                initialReconnectDelayMillis = 20L,
                maxReconnectDelayMillis = 20L,
            ),
            scope = transportScope,
            ioDispatcher = ioDispatcher,
        )

        val received = CopyOnWriteArrayList<BleInboundNotification>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            transport.inboundNotifications.collect { received.add(it) }
        }

        assertTrue(transport.connect(BleConnectionTarget("PULSEIRA_001", "98:D3:31:F5:12:AB")).isSuccess)
        val firstSocket = sockets[0]

        // Envia bytes parciais sem LF e fecha o stream (EOF) -> deve descartar e reconectar
        firstSocket.enqueueInput("""{"protocol_version":1,"stale":"partial"""")
        firstSocket.signalEof()

        awaitCondition { sockets.size >= 2 && transport.snapshot.value.phase == BleConnectionPhase.READY }
        assertTrue("Parcial antes de EOF nunca deve ser emitido", received.isEmpty())

        // Na nova conexão, linha válida não pode conter resíduo da conexão anterior
        val secondSocket = sockets[1]
        val validLine = """{"protocol_version":1,"message_type":"SOS_TRIGGER","device_id":"PULSEIRA_001","event_id":"evt-clean-2","sequence":5}"""
        secondSocket.enqueueInput("$validLine\n")

        awaitCondition { received.size == 1 }
        assertNull(received.single().role)
        assertEquals(validLine, String(received.single().rawPayload, StandardCharsets.UTF_8))

        collector.cancel()
        transport.disconnect()
        transport.close()
    }

    @Test
    fun `concurrent writeAppCommand calls are strictly serialized with LF framing`() = runBlocking {
        val socket = FakeSppSocket(perWriteDelayMillis = 15L)
        val btEnv = FakeBluetoothEnvironment().apply {
            socketFactory = { _, _ -> socket }
        }
        val transport = AndroidClassicSppTransport(
            environment = btEnv,
            config = ClassicSppConfig(maxReconnectAttempts = 0),
            scope = transportScope,
            ioDispatcher = ioDispatcher,
        )
        assertTrue(transport.connect(BleConnectionTarget("PULSEIRA_001", "98:D3:31:F5:12:AB")).isSuccess)

        val codec = ReferenceJsonBlePacketCodec()
        val jobs = (1..8).map { idx ->
            async {
                val ackBytes = codec.encodeAck(
                    br.edu.pulseirasos.android.core.ble.BleAckCommand(
                        eventId = "evt-conc-$idx",
                        status = br.edu.pulseirasos.android.core.ble.BleAckStatus.LOCAL_PERSISTED,
                    ),
                ).getOrThrow()
                transport.writeAppCommand(ackBytes, correlatedEventId = "evt-conc-$idx")
            }
        }
        val results = jobs.awaitAll()
        assertTrue(results.all { it.isSuccess })
        assertEquals(8, transport.snapshot.value.acksSentCount)

        val rawWritten = socket.snapshotOutputText()
        val lines = rawWritten.trimEnd('\n').split('\n')
        assertEquals(8, lines.size)
        for (idx in 1..8) {
            val expectedLine =
                """{"protocol_version":1,"message_type":"ACK","event_id":"evt-conc-$idx","ack_status":"LOCAL_PERSISTED"}"""
            assertTrue("Linha esperada ausente ou intercalada: $expectedLine em $lines", lines.contains(expectedLine))
        }
        assertFalse(rawWritten.contains('\r'))

        transport.disconnect()
        transport.close()
    }

    @Test
    fun `write failure does not increment ACK metrics, preserves Outbox SEND_BLE_ACK, and readDeviceStatus fails explicitly`() = runBlocking {
        val coordEnv = CoordinatorTestEnv(associatedDeviceId = "PULSEIRA_001")
        val socket = FakeSppSocket().apply { failNextWrite.set(true) }
        val btEnv = FakeBluetoothEnvironment().apply {
            socketFactory = { _, _ -> socket }
        }
        val transport = AndroidClassicSppTransport(
            environment = btEnv,
            config = ClassicSppConfig(maxReconnectAttempts = 0),
            scope = transportScope,
            ioDispatcher = ioDispatcher,
        )
        val coordinator = BleSosCoordinator(
            transport = transport,
            codec = coordEnv.codec,
            validator = coordEnv.validator,
            deviceRepository = coordEnv.deviceRepo,
            contactRepository = coordEnv.contactRepo,
            historyRepository = coordEnv.historyRepo,
            backendContract = coordEnv.backend,
            stateMachine = coordEnv.stateMachine,
            scope = transportScope,
            clock = { coordEnv.now },
        )
        coordinator.start()
        awaitCondition { transport.inboundSubscriberCount.value >= 1 }

        assertTrue(transport.connect(BleConnectionTarget("PULSEIRA_001", "98:D3:31:F5:12:AB")).isSuccess)

        // readDeviceStatus() não envia polling e falha explicitamente
        val readStatusRes = transport.readDeviceStatus()
        assertTrue(readStatusRes.exceptionOrNull() is UnsupportedOperationException)
        assertEquals("", socket.snapshotOutputText())

        // Dispara SOS cuja resposta ACK falhará no OutputStream
        val sosMsg = """{"protocol_version":1,"message_type":"SOS_TRIGGER","device_id":"PULSEIRA_001","event_id":"evt-ack-fail","sequence":1}"""
        socket.enqueueInput("$sosMsg\n")

        awaitCondition {
            coordEnv.outboxFlow.value.any {
                it.operationType == PendingOperationType.SEND_BLE_ACK && it.idempotencyKey == "ack:evt-ack-fail"
            }
        }

        assertEquals(0, transport.snapshot.value.acksSentCount)
        assertNull(transport.snapshot.value.lastAckedEventId)
        assertEquals(SosEventProcessingState.LOCAL_EVENT_SAVED, coordEnv.eventsMap["evt-ack-fail"]?.processingState)
        assertEquals(BleConnectionPhase.ERROR, transport.snapshot.value.phase)

        transport.close()
    }

    @Test
    fun `explicit disconnect cancels blocking read and prevents auto-reconnect, while unexpected drop obeys bounded reconnect limit`() = runBlocking {
        // Parte 1: disconnect() desbloqueia leitura e impede reconexão
        val firstEnv = FakeBluetoothEnvironment()
        val transport1 = AndroidClassicSppTransport(
            environment = firstEnv,
            config = ClassicSppConfig(
                maxReconnectAttempts = 3,
                initialReconnectDelayMillis = 15L,
                maxReconnectDelayMillis = 30L,
            ),
            scope = transportScope,
            ioDispatcher = ioDispatcher,
        )
        assertTrue(transport1.connect(BleConnectionTarget("PULSEIRA_001", "98:D3:31:F5:12:AB")).isSuccess)
        assertEquals(1, firstEnv.createdSockets.size)

        transport1.disconnect()
        delay(80L)
        assertEquals(BleConnectionPhase.DISCONNECTED, transport1.snapshot.value.phase)
        assertEquals("Desconexão explícita não pode reconectar", 1, firstEnv.createdSockets.size)
        transport1.close()

        // Parte 2: queda involuntária com falhas consecutivas obedece exatamente maxReconnectAttempts e para em ERROR
        val attempts = AtomicInteger(0)
        val secondEnv = FakeBluetoothEnvironment().apply {
            socketFactory = { _, _ ->
                val idx = attempts.incrementAndGet()
                if (idx == 1) {
                    FakeSppSocket()
                } else {
                    FakeSppSocket(onConnectBehavior = { throw IOException("HC-06 desligado") })
                }
            }
        }
        val transport2 = AndroidClassicSppTransport(
            environment = secondEnv,
            config = ClassicSppConfig(
                maxReconnectAttempts = 2,
                initialReconnectDelayMillis = 15L,
                maxReconnectDelayMillis = 30L,
            ),
            scope = transportScope,
            ioDispatcher = ioDispatcher,
        )

        assertTrue(transport2.connect(BleConnectionTarget("PULSEIRA_001", "98:D3:31:F5:12:AB")).isSuccess)
        secondEnv.createdSockets.first().signalEof()

        awaitCondition { transport2.snapshot.value.phase == BleConnectionPhase.ERROR }
        delay(80L)
        // 1 conexão inicial + 2 tentativas automáticas = 3 sockets no total (sem loop infinito)
        assertEquals(3, attempts.get())
        assertEquals(BleConnectionPhase.ERROR, transport2.snapshot.value.phase)
        transport2.close()
    }

    @Test
    fun `SelectableBleTransport preserves DemoMockBleSimulator alongside AndroidClassicSppTransport`() = runBlocking {
        val btEnv = FakeBluetoothEnvironment()
        val sppTransport = AndroidClassicSppTransport(
            environment = btEnv,
            config = ClassicSppConfig(maxReconnectAttempts = 0),
            scope = transportScope,
            ioDispatcher = ioDispatcher,
        )
        val simulator = DemoMockBleSimulator()
        val selectable = SelectableBleTransport(
            physicalTransport = sppTransport,
            demoSimulator = simulator,
            startInSimulatorMode = true,
        )

        val simReceived = CopyOnWriteArrayList<BleInboundNotification>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            selectable.inboundNotifications.collect { simReceived.add(it) }
        }
        yield()
        delay(25L)

        assertTrue(selectable.useSimulator.value)
        assertTrue(selectable.connect(BleConnectionTarget("DEMO-WRIST-001", null)).isSuccess)
        assertEquals(BleTransportMode.DEMO_MOCK, selectable.snapshot.value.mode)
        assertEquals(BleConnectionPhase.READY, selectable.snapshot.value.phase)

        val emitted = simulator.emitValidSosEvent().getOrThrow()
        awaitCondition { simReceived.size == 1 }
        assertTrue(simReceived.single().isSimulatedDemo)
        assertEquals(0, btEnv.createdSockets.size)
        assertTrue(selectable.writeAppCommand("{}".toByteArray(), correlatedEventId = emitted.eventId).isSuccess)
        assertEquals(1, simulator.snapshot.value.acksSentCount)

        // Troca limpa para transporte físico SPP e recebimento de quadro sem papel GATT
        assertTrue(selectable.selectSimulatorMode(false).isSuccess)
        assertEquals(BleTransportMode.PHYSICAL_SPP, selectable.snapshot.value.mode)
        yield()
        delay(25L)

        assertTrue(selectable.connect(BleConnectionTarget("PULSEIRA_001", "98:D3:31:F5:12:AB")).isSuccess)
        assertEquals(1, btEnv.createdSockets.size)
        val sppLine = """{"protocol_version":1,"message_type":"DEVICE_STATUS","device_id":"PULSEIRA_001","state":"READY"}"""
        btEnv.createdSockets.single().enqueueInput("$sppLine\n")
        awaitCondition { simReceived.size == 2 }
        assertFalse(simReceived[1].isSimulatedDemo)
        assertNull(simReceived[1].role)

        collector.cancel()
        selectable.close()
    }
}
