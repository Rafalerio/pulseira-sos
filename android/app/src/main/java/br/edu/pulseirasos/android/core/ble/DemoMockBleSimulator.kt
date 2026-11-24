package br.edu.pulseirasos.android.core.ble

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.charset.StandardCharsets
import java.time.Instant

/**
 * Simulador BLE explícito (`DEMO / MOCK`) para validação sem hardware físico (`v1.2 §0.1.4`).
 * Opera sobre o `deviceId` lógico sem inventar endereço Bluetooth físico (`bluetoothAddress = null`).
 */
class DemoMockBleSimulator(
    private val codec: BlePacketCodec = ReferenceJsonBlePacketCodec(),
    private val clock: () -> Instant = { Instant.now() },
) : BleTransport {

    private var sequenceCounter: Long = 0L
    private var eventNumberCounter: Long = 0L
    private var lastEmittedSosPayload: BleSosEventPayload? = null

    private val _failNextAckWrite = MutableStateFlow(false)
    val failNextAckWrite: StateFlow<Boolean> = _failNextAckWrite.asStateFlow()

    private val _writtenAckFrames = MutableStateFlow<List<String>>(emptyList())
    val writtenAckFrames: StateFlow<List<String>> = _writtenAckFrames.asStateFlow()

    private val _snapshot = MutableStateFlow(
        BleTransportSnapshot(
            mode = BleTransportMode.DEMO_MOCK,
            isSimulatedDemo = true,
            isContractConfigured = true,
            phase = BleConnectionPhase.DISCONNECTED,
            statusMessage = "DEMO / MOCK: simulador BLE desconectado (nenhum rádio físico ativo).",
        ),
    )
    override val snapshot: StateFlow<BleTransportSnapshot> = _snapshot.asStateFlow()

    private val _inboundNotifications = MutableSharedFlow<BleInboundNotification>(
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val inboundNotifications: Flow<BleInboundNotification> = _inboundNotifications.asSharedFlow()

    override suspend fun connect(target: BleConnectionTarget): Result<Unit> {
        val cleanId = target.deviceId.trim()
        if (cleanId.isEmpty()) {
            return Result.failure(IllegalArgumentException("Informe o deviceId lógico para conectar o simulador DEMO/MOCK"))
        }
        _snapshot.value = _snapshot.value.copy(
            phase = BleConnectionPhase.CONNECTING,
            connectedDeviceId = cleanId,
            connectedBluetoothAddress = null,
            lastError = null,
            statusMessage = "DEMO / MOCK: iniciando conexão simulada com $cleanId...",
        )
        _snapshot.value = _snapshot.value.copy(
            phase = BleConnectionPhase.DISCOVERING_SERVICES,
            discoveredCharacteristics = setOf(
                BleCharacteristicRole.SOS_EVENT,
                BleCharacteristicRole.DEVICE_STATUS,
                BleCharacteristicRole.APP_COMMAND,
            ),
            statusMessage = "DEMO / MOCK: serviços lógicos descobertos (SOS_EVENT, DEVICE_STATUS, APP_COMMAND).",
        )
        _snapshot.value = _snapshot.value.copy(
            phase = BleConnectionPhase.ENABLING_NOTIFICATIONS,
            notificationsEnabled = setOf(
                BleCharacteristicRole.SOS_EVENT,
                BleCharacteristicRole.DEVICE_STATUS,
            ),
            statusMessage = "DEMO / MOCK: habilitando Notify em SOS_EVENT e DEVICE_STATUS...",
        )
        _snapshot.value = _snapshot.value.copy(
            phase = BleConnectionPhase.READY,
            statusMessage = "DEMO / MOCK: canal GATT simulado pronto para $cleanId (sem alerta real).",
        )
        return Result.success(Unit)
    }

    suspend fun connect(deviceId: String): Result<Unit> =
        connect(BleConnectionTarget(deviceId = deviceId, bluetoothAddress = null))

    override suspend fun disconnect() {
        _snapshot.value = _snapshot.value.copy(
            phase = BleConnectionPhase.DISCONNECTED,
            connectedDeviceId = null,
            connectedBluetoothAddress = null,
            discoveredCharacteristics = emptySet(),
            notificationsEnabled = emptySet(),
            lastError = null,
            statusMessage = "DEMO / MOCK: simulador desconectado.",
        )
    }

    override suspend fun readDeviceStatus(): Result<ByteArray> {
        val current = _snapshot.value
        if (current.phase != BleConnectionPhase.READY || current.connectedDeviceId == null) {
            return Result.failure(IllegalStateException("DEMO / MOCK: simulador não está em estado READY"))
        }
        val frame = codec.encodeDeviceStatusFrame(
            BleDeviceStatusPayload(
                protocolVersion = BleProtocol.SUPPORTED_PROTOCOL_VERSION,
                deviceId = current.connectedDeviceId,
                operationalState = "READY_DEMO_MOCK",
                firmwareVersion = "DEMO-MOCK-0.4",
                batteryPercentage = null,
            ),
        )
        return Result.success(frame)
    }

    override suspend fun writeAppCommand(payload: ByteArray, correlatedEventId: String?): Result<Unit> {
        val current = _snapshot.value
        if (current.phase != BleConnectionPhase.READY) {
            val err = "DEMO / MOCK: falha ao enviar ACK — transporte em estado ${current.phase}"
            _snapshot.value = current.copy(lastError = err)
            return Result.failure(IllegalStateException(err))
        }
        if (_failNextAckWrite.value) {
            _failNextAckWrite.value = false
            val err = "DEMO / MOCK: falha simulada de escrita GATT em APP_COMMAND (ACK não entregue)"
            _snapshot.value = current.copy(lastError = err)
            return Result.failure(IllegalStateException(err))
        }

        val frameText = String(payload, StandardCharsets.UTF_8)
        _writtenAckFrames.value = (_writtenAckFrames.value + frameText).takeLast(20)
        _snapshot.value = current.copy(
            acksSentCount = current.acksSentCount + 1,
            lastAckedEventId = correlatedEventId ?: current.lastAckedEventId,
            lastError = null,
            statusMessage = "DEMO / MOCK: ACK correlacionado gravado em APP_COMMAND (${correlatedEventId ?: "ok"}).",
        )
        return Result.success(Unit)
    }

    fun setFailNextAckWrite(enabled: Boolean) {
        _failNextAckWrite.value = enabled
    }

    suspend fun emitValidSosEvent(overrideDeviceId: String? = null): Result<BleSosEventPayload> {
        val devId = resolveActiveDeviceId(overrideDeviceId)
            ?: return Result.failure(IllegalStateException("DEMO / MOCK: conecte o simulador antes de emitir SOS_EVENT"))
        sequenceCounter += 1L
        eventNumberCounter += 1L
        val payload = BleSosEventPayload(
            protocolVersion = BleProtocol.SUPPORTED_PROTOCOL_VERSION,
            deviceId = devId,
            eventId = "demo-ble-evt-${eventNumberCounter.toString().padStart(4, '0')}",
            sequence = sequenceCounter,
        )
        lastEmittedSosPayload = payload
        emitRaw(BleCharacteristicRole.SOS_EVENT, devId, codec.encodeSosEventFrame(payload))
        return Result.success(payload)
    }

    suspend fun emitDuplicateLastSosEvent(): Result<BleSosEventPayload> {
        val previous = lastEmittedSosPayload
            ?: return Result.failure(IllegalStateException("DEMO / MOCK: emita primeiro um SOS_EVENT válido antes de repetir"))
        if (_snapshot.value.phase != BleConnectionPhase.READY) {
            return Result.failure(IllegalStateException("DEMO / MOCK: simulador desconectado"))
        }
        emitRaw(BleCharacteristicRole.SOS_EVENT, previous.deviceId, codec.encodeSosEventFrame(previous))
        return Result.success(previous)
    }

    suspend fun emitRegressiveSequenceSosEvent(overrideDeviceId: String? = null): Result<BleSosEventPayload> {
        val devId = resolveActiveDeviceId(overrideDeviceId)
            ?: return Result.failure(IllegalStateException("DEMO / MOCK: conecte o simulador antes de emitir sequência regressiva"))
        val regressiveSeq = if (sequenceCounter > 0L) sequenceCounter - 1L else 0L
        if (sequenceCounter == 0L) {
            sequenceCounter = 2L
        }
        eventNumberCounter += 1L
        val payload = BleSosEventPayload(
            protocolVersion = BleProtocol.SUPPORTED_PROTOCOL_VERSION,
            deviceId = devId,
            eventId = "demo-ble-regressive-$eventNumberCounter",
            sequence = regressiveSeq,
        )
        emitRaw(BleCharacteristicRole.SOS_EVENT, devId, codec.encodeSosEventFrame(payload))
        return Result.success(payload)
    }

    suspend fun emitDeviceStatus(
        operationalState: String = "READY_DEMO_MOCK",
        firmwareVersion: String? = "DEMO-MOCK-0.4",
        batteryPercentage: Int? = null,
    ): Result<BleDeviceStatusPayload> {
        val devId = resolveActiveDeviceId(null)
            ?: return Result.failure(IllegalStateException("DEMO / MOCK: conecte o simulador antes de emitir DEVICE_STATUS"))
        val payload = BleDeviceStatusPayload(
            protocolVersion = BleProtocol.SUPPORTED_PROTOCOL_VERSION,
            deviceId = devId,
            operationalState = operationalState,
            firmwareVersion = firmwareVersion,
            batteryPercentage = batteryPercentage,
        )
        emitRaw(BleCharacteristicRole.DEVICE_STATUS, devId, codec.encodeDeviceStatusFrame(payload))
        return Result.success(payload)
    }

    suspend fun emitMalformedPayload(): Result<Unit> {
        val devId = resolveActiveDeviceId(null)
            ?: return Result.failure(IllegalStateException("DEMO / MOCK: conecte o simulador antes de emitir pacote corrompido"))
        val corrupted = "{\"protocol_version\":1,\"message_type\":\"SOS_TRIGGER\",\"truncated".toByteArray(StandardCharsets.UTF_8)
        emitRaw(BleCharacteristicRole.SOS_EVENT, devId, corrupted)
        return Result.success(Unit)
    }

    suspend fun emitIncompatibleVersionEvent(): Result<Unit> {
        val devId = resolveActiveDeviceId(null)
            ?: return Result.failure(IllegalStateException("DEMO / MOCK: conecte o simulador antes de emitir versão incompatível"))
        val badVersion = BleSosEventPayload(
            protocolVersion = 99,
            deviceId = devId,
            eventId = "demo-ble-v99-${++eventNumberCounter}",
            sequence = sequenceCounter + 1L,
        )
        emitRaw(BleCharacteristicRole.SOS_EVENT, devId, codec.encodeSosEventFrame(badVersion))
        return Result.success(Unit)
    }

    suspend fun emitUnassociatedDeviceEvent(intruderDeviceId: String = "INTRUDER-WRIST-999"): Result<Unit> {
        if (_snapshot.value.phase != BleConnectionPhase.READY) {
            return Result.failure(IllegalStateException("DEMO / MOCK: conecte o simulador antes do teste de intruso"))
        }
        val intruder = BleSosEventPayload(
            protocolVersion = BleProtocol.SUPPORTED_PROTOCOL_VERSION,
            deviceId = intruderDeviceId,
            eventId = "demo-ble-intruder-${++eventNumberCounter}",
            sequence = 1L,
        )
        emitRaw(BleCharacteristicRole.SOS_EVENT, intruderDeviceId, codec.encodeSosEventFrame(intruder))
        return Result.success(Unit)
    }

    fun simulateUnexpectedConnectionLoss() {
        val prevDevice = _snapshot.value.connectedDeviceId
        _snapshot.value = _snapshot.value.copy(
            phase = BleConnectionPhase.ERROR,
            connectedDeviceId = null,
            connectedBluetoothAddress = null,
            discoveredCharacteristics = emptySet(),
            notificationsEnabled = emptySet(),
            lastError = "DEMO / MOCK: perda inesperada de enlace BLE com ${prevDevice ?: "pulseira"}",
            statusMessage = "DEMO / MOCK: enlace interrompido inesperadamente (reconexão necessária).",
        )
    }

    override fun close() {
        _snapshot.value = _snapshot.value.copy(
            phase = BleConnectionPhase.DISCONNECTED,
            connectedDeviceId = null,
            connectedBluetoothAddress = null,
        )
    }

    private fun resolveActiveDeviceId(overrideDeviceId: String?): String? {
        val snap = _snapshot.value
        if (snap.phase != BleConnectionPhase.READY) return null
        return overrideDeviceId?.trim()?.takeIf { it.isNotEmpty() } ?: snap.connectedDeviceId
    }

    private suspend fun emitRaw(role: BleCharacteristicRole, sourceDeviceId: String?, bytes: ByteArray) {
        _inboundNotifications.emit(
            BleInboundNotification(
                role = role,
                sourceDeviceId = sourceDeviceId,
                sourceBluetoothAddress = null,
                rawPayload = bytes,
                receivedAt = clock(),
                isSimulatedDemo = true,
            ),
        )
    }
}
