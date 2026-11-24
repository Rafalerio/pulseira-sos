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

data class BleTransportSnapshot(
    val mode: BleTransportMode,
    val isSimulatedDemo: Boolean,
    val isContractConfigured: Boolean,
    val phase: BleConnectionPhase,
    val connectedDeviceId: String? = null,
    val discoveredCharacteristics: Set<BleCharacteristicRole> = emptySet(),
    val notificationsEnabled: Set<BleCharacteristicRole> = emptySet(),
    val statusMessage: String,
    val lastError: String? = null,
    val acksSentCount: Int = 0,
    val lastAckedEventId: String? = null,
) {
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
            BleTransportMode.DEMO_MOCK -> "DEMO / MOCK (Simulador BLE Local)"
            BleTransportMode.PHYSICAL_GATT -> if (isContractConfigured) {
                "BLE GATT Físico"
            } else {
                "BLE GATT Físico (UUIDs Pendentes)"
            }
        },
        phaseName = phase.name,
        connectionState = toConnectionState(),
        connectedDeviceId = connectedDeviceId,
        statusNote = statusMessage,
        acksSentCount = acksSentCount,
        lastAckedEventId = lastAckedEventId,
    )
}

data class BleInboundNotification(
    val role: BleCharacteristicRole,
    val sourceDeviceId: String?,
    val rawPayload: ByteArray,
    val receivedAt: Instant,
    val isSimulatedDemo: Boolean,
)

/**
 * Abstração de transporte BLE independente de modelo de módulo externo (`v1.2 §3.3, §4.4`).
 * Suporta tanto o cliente GATT Android real quanto o simulador explícito `DEMO / MOCK`.
 */
interface BleTransport {
    val snapshot: StateFlow<BleTransportSnapshot>
    val inboundNotifications: Flow<BleInboundNotification>

    suspend fun connect(deviceId: String): Result<Unit>
    suspend fun disconnect()
    suspend fun readDeviceStatus(): Result<ByteArray>
    suspend fun writeAppCommand(payload: ByteArray, correlatedEventId: String? = null): Result<Unit>
    fun close()
}

/**
 * Roteador explícito entre o adaptador GATT físico e o simulador `DEMO / MOCK`.
 * Nunca ativa simulação silenciosamente em `release` e preserva o rótulo `DEMO / MOCK` em todos os estados.
 */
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

    override suspend fun connect(deviceId: String): Result<Unit> =
        currentDelegate().connect(deviceId).also { _snapshot.value = currentDelegate().snapshot.value }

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
