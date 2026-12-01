package br.edu.pulseirasos.android.core.ble

import br.edu.pulseirasos.android.domain.model.ConnectionState
import br.edu.pulseirasos.android.domain.repository.BleLinkStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import java.time.Instant

enum class BleTransportMode {
    PHYSICAL_GATT,
    PHYSICAL_SPP,
    DEMO_MOCK,
}

enum class BleConnectionPhase {
    UNCONFIGURED,
    DISCONNECTED,
    CONNECTING,
    DISCOVERING_SERVICES,
    ENABLING_NOTIFICATIONS,
    READY,
    ERROR,
}

/**
 * Alvo de conexão BLE que separa explicitamente:
 * - `deviceId`: identificador lógico da pulseira cadastrada no domínio/backend;
 * - `bluetoothAddress`: endereço físico Bluetooth (MAC) quando disponível e permitido pela plataforma.
 */
data class BleConnectionTarget(
    val deviceId: String,
    val bluetoothAddress: String? = null,
)

data class BleTransportSnapshot(
    val mode: BleTransportMode,
    val isSimulatedDemo: Boolean,
    val isContractConfigured: Boolean,
    val phase: BleConnectionPhase,
    val connectedDeviceId: String? = null,
    val connectedBluetoothAddress: String? = null,
    val discoveredCharacteristics: Set<BleCharacteristicRole> = emptySet(),
    val notificationsEnabled: Set<BleCharacteristicRole> = emptySet(),
    val statusMessage: String,
    val lastError: String? = null,
    val acksSentCount: Int = 0,
    val lastAckedEventId: String? = null,
) {
    fun isActivePhysicalMonitoring(): Boolean {
        if (isSimulatedDemo || !isContractConfigured) return false
        return when (mode) {
            BleTransportMode.PHYSICAL_SPP ->
                phase == BleConnectionPhase.CONNECTING || phase == BleConnectionPhase.READY
            BleTransportMode.PHYSICAL_GATT -> phase in setOf(
                BleConnectionPhase.CONNECTING,
                BleConnectionPhase.DISCOVERING_SERVICES,
                BleConnectionPhase.ENABLING_NOTIFICATIONS,
                BleConnectionPhase.READY,
            )
            BleTransportMode.DEMO_MOCK -> false
        }
    }

    fun toConnectionState(): ConnectionState = when (phase) {
        BleConnectionPhase.READY -> ConnectionState.CONNECTED
        BleConnectionPhase.CONNECTING,
        BleConnectionPhase.DISCOVERING_SERVICES,
        BleConnectionPhase.ENABLING_NOTIFICATIONS,
            -> ConnectionState.CONNECTING

        BleConnectionPhase.UNCONFIGURED,
        BleConnectionPhase.DISCONNECTED,
        BleConnectionPhase.ERROR,
            -> ConnectionState.DISCONNECTED
    }

    fun toBleLinkStatus(): BleLinkStatus = BleLinkStatus(
        isContractConfigured = isContractConfigured,
        isSimulatedDemo = isSimulatedDemo,
        transportModeLabel = when (mode) {
            BleTransportMode.DEMO_MOCK -> "DEMO / MOCK (Simulador Local)"
            BleTransportMode.PHYSICAL_GATT -> if (isContractConfigured) {
                "BLE GATT Físico"
            } else {
                "BLE GATT Físico (UNCONFIGURED)"
            }

            BleTransportMode.PHYSICAL_SPP -> if (isContractConfigured) {
                "Bluetooth Classic SPP (HC-06)"
            } else {
                "Bluetooth Classic SPP (UNCONFIGURED)"
            }
        },
        phaseName = phase.name,
        connectionState = toConnectionState(),
        connectedDeviceId = connectedDeviceId,
        connectedBluetoothAddress = connectedBluetoothAddress,
        statusNote = statusMessage,
        acksSentCount = acksSentCount,
        lastAckedEventId = lastAckedEventId,
    )
}

data class BleInboundNotification(
    val role: BleCharacteristicRole? = null,
    val sourceDeviceId: String?,
    val sourceBluetoothAddress: String? = null,
    val rawPayload: ByteArray,
    val receivedAt: Instant,
    val isSimulatedDemo: Boolean,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BleInboundNotification) return false
        return role == other.role &&
                sourceDeviceId == other.sourceDeviceId &&
                sourceBluetoothAddress == other.sourceBluetoothAddress &&
                rawPayload.contentEquals(other.rawPayload) &&
                receivedAt == other.receivedAt &&
                isSimulatedDemo == other.isSimulatedDemo
    }

    override fun hashCode(): Int {
        var result = role?.hashCode() ?: 0
        result = 31 * result + (sourceDeviceId?.hashCode() ?: 0)
        result = 31 * result + (sourceBluetoothAddress?.hashCode() ?: 0)
        result = 31 * result + rawPayload.contentHashCode()
        result = 31 * result + receivedAt.hashCode()
        result = 31 * result + isSimulatedDemo.hashCode()
        return result
    }
}

/**
 * Abstração de transporte BLE independente do módulo externo (`v1.2 §3.3, §4.4`).
 * Separa o `deviceId` lógico da pulseira do `bluetoothAddress` físico da plataforma Android.
 */
interface BleTransport {
    val snapshot: StateFlow<BleTransportSnapshot>
    val inboundNotifications: Flow<BleInboundNotification>

    suspend fun connect(target: BleConnectionTarget): Result<Unit>
    suspend fun disconnect()
    suspend fun readDeviceStatus(): Result<ByteArray>
    suspend fun writeAppCommand(payload: ByteArray, correlatedEventId: String? = null): Result<Unit>
    fun close()
}

@OptIn(ExperimentalCoroutinesApi::class)
class SelectableBleTransport(
    private val physicalTransport: BleTransport,
    val demoSimulator: DemoMockBleSimulator?,
    startInSimulatorMode: Boolean,
) : BleTransport {

    private val _useSimulator = MutableStateFlow(startInSimulatorMode && demoSimulator != null)
    val useSimulator: StateFlow<Boolean> = _useSimulator.asStateFlow()

    private val _snapshot = MutableStateFlow(currentDelegate().snapshot.value)
    override val snapshot: StateFlow<BleTransportSnapshot> = _snapshot.asStateFlow()

    val combinedSnapshotFlow: Flow<BleTransportSnapshot> = _useSimulator.flatMapLatest { simSelected ->
        val active = if (simSelected && demoSimulator != null) demoSimulator else physicalTransport
        active.snapshot.map { snap ->
            _snapshot.value = snap
            snap
        }
    }

    override val inboundNotifications: Flow<BleInboundNotification> = _useSimulator.flatMapLatest { simSelected ->
        val active = if (simSelected && demoSimulator != null) demoSimulator else physicalTransport
        active.inboundNotifications
    }

    suspend fun selectSimulatorMode(enabled: Boolean): Result<Unit> {
        if (enabled && demoSimulator == null) {
            return Result.failure(IllegalStateException("Simulador DEMO/MOCK desabilitado nesta build"))
        }
        if (_useSimulator.value == enabled) return Result.success(Unit)
        currentDelegate().disconnect()
        _useSimulator.value = enabled
        _snapshot.value = currentDelegate().snapshot.value
        return Result.success(Unit)
    }

    override suspend fun connect(target: BleConnectionTarget): Result<Unit> =
        currentDelegate().connect(target).also { _snapshot.value = currentDelegate().snapshot.value }

    override suspend fun disconnect() {
        currentDelegate().disconnect()
        _snapshot.value = currentDelegate().snapshot.value
    }

    override suspend fun readDeviceStatus(): Result<ByteArray> = currentDelegate().readDeviceStatus()

    override suspend fun writeAppCommand(payload: ByteArray, correlatedEventId: String?): Result<Unit> =
        currentDelegate().writeAppCommand(payload, correlatedEventId).also {
            _snapshot.value = currentDelegate().snapshot.value
        }

    override fun close() {
        physicalTransport.close()
        demoSimulator?.close()
    }

    private fun currentDelegate(): BleTransport =
        if (_useSimulator.value && demoSimulator != null) demoSimulator else physicalTransport
}
