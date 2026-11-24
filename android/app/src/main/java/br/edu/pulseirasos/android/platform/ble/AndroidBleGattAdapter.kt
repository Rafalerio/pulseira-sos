package br.edu.pulseirasos.android.platform.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import br.edu.pulseirasos.android.core.ble.BleCharacteristicRole
import br.edu.pulseirasos.android.core.ble.BleConnectionPhase
import br.edu.pulseirasos.android.core.ble.BleConnectionTarget
import br.edu.pulseirasos.android.core.ble.BleGattConfig
import br.edu.pulseirasos.android.core.ble.BleInboundNotification
import br.edu.pulseirasos.android.core.ble.BleProtocol
import br.edu.pulseirasos.android.core.ble.BleTransport
import br.edu.pulseirasos.android.core.ble.BleTransportMode
import br.edu.pulseirasos.android.core.ble.BleTransportSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.ArrayDeque
import java.util.UUID

/**
 * Adaptador Android BLE Central / GATT Client configurável (`Docs/Pulseira_SOS_Android_v1.2.md` §3.3–3.8).
 *
 * - Separa explicitamente `target.deviceId` (identificador lógico da pulseira) de
 *   `target.bluetoothAddress` (endereço Bluetooth físico quando disponível).
 * - Permanece em `BleConnectionPhase.UNCONFIGURED` enquanto os UUIDs GATT ou o `bluetoothAddress`
 *   físico não estiverem configurados, sem inventar UUIDs ou endereços MAC.
 */
class AndroidBleGattAdapter(
    context: Context,
    private val config: BleGattConfig,
    private val scope: CoroutineScope,
    private val clock: () -> Instant = { Instant.now() },
) : BleTransport {

    private val appContext: Context = context.applicationContext

    private var activeGatt: BluetoothGatt? = null
    private var sosEventChar: BluetoothGattCharacteristic? = null
    private var deviceStatusChar: BluetoothGattCharacteristic? = null
    private var appCommandChar: BluetoothGattCharacteristic? = null
    private val pendingDescriptorQueue = ArrayDeque<BluetoothGattCharacteristic>()

    private var activeTarget: BleConnectionTarget? = null
    private var userRequestedDisconnect: Boolean = false
    private var reconnectAttempt: Int = 0
    private var reconnectJob: Job? = null

    private val _snapshot = MutableStateFlow(initialSnapshot(config))
    override val snapshot: StateFlow<BleTransportSnapshot> = _snapshot.asStateFlow()

    private val _inboundNotifications = MutableSharedFlow<BleInboundNotification>(
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val inboundNotifications: Flow<BleInboundNotification> = _inboundNotifications.asSharedFlow()

    @SuppressLint("MissingPermission")
    override suspend fun connect(target: BleConnectionTarget): Result<Unit> {
        val logicalId = target.deviceId.trim()
        if (logicalId.isEmpty()) {
            return Result.failure(IllegalArgumentException("deviceId lógico obrigatório"))
        }

        if (!config.isConfigured) {
            val note = config.missingElementsSummary()
            _snapshot.value = _snapshot.value.copy(
                phase = BleConnectionPhase.UNCONFIGURED,
                isContractConfigured = false,
                connectedDeviceId = null,
                connectedBluetoothAddress = null,
                lastError = note,
                statusMessage = note,
            )
            return Result.failure(IllegalStateException(note))
        }

        val btAddress = target.bluetoothAddress?.trim()?.takeIf { it.isNotEmpty() }
        if (btAddress == null) {
            val note = "Endereço Bluetooth físico (bluetoothAddress) não configurado para a pulseira $logicalId (UNCONFIGURED)"
            _snapshot.value = _snapshot.value.copy(
                phase = BleConnectionPhase.UNCONFIGURED,
                connectedDeviceId = null,
                connectedBluetoothAddress = null,
                lastError = note,
                statusMessage = note,
            )
            return Result.failure(IllegalStateException(note))
        }

        if (!BluetoothAdapter.checkBluetoothAddress(btAddress)) {
            val msg = "bluetoothAddress inválido para conexão GATT física ($btAddress)"
            _snapshot.value = _snapshot.value.copy(
                phase = BleConnectionPhase.ERROR,
                lastError = msg,
                statusMessage = msg,
            )
            return Result.failure(IllegalArgumentException(msg))
        }

        if (!hasBluetoothConnectPermission()) {
            val msg = "Permissão BLUETOOTH_CONNECT ausente para conexão GATT física"
            _snapshot.value = _snapshot.value.copy(
                phase = BleConnectionPhase.ERROR,
                lastError = msg,
                statusMessage = msg,
            )
            return Result.failure(SecurityException(msg))
        }

        val btManager = appContext.getSystemService(BluetoothManager::class.java)
        val adapter = btManager?.adapter
        if (adapter == null || !adapter.isEnabled) {
            val msg = "Bluetooth do smartphone indisponível ou desligado"
            _snapshot.value = _snapshot.value.copy(
                phase = BleConnectionPhase.ERROR,
                lastError = msg,
                statusMessage = msg,
            )
            return Result.failure(IllegalStateException(msg))
        }

        return try {
            closeActiveGatt()
            userRequestedDisconnect = false
            val normalizedTarget = BleConnectionTarget(deviceId = logicalId, bluetoothAddress = btAddress)
            activeTarget = normalizedTarget
            val remoteDevice: BluetoothDevice = adapter.getRemoteDevice(btAddress)
            _snapshot.value = _snapshot.value.copy(
                phase = BleConnectionPhase.CONNECTING,
                connectedDeviceId = logicalId,
                connectedBluetoothAddress = btAddress,
                lastError = null,
                statusMessage = "Conectando GATT à pulseira $logicalId...",
            )
            activeGatt = remoteDevice.connectGatt(
                appContext,
                false,
                gattCallback,
                BluetoothDevice.TRANSPORT_LE,
            )
            Result.success(Unit)
        } catch (se: SecurityException) {
            val msg = "SecurityException ao iniciar GATT: permissão Bluetooth revogada"
            _snapshot.value = _snapshot.value.copy(phase = BleConnectionPhase.ERROR, lastError = msg, statusMessage = msg)
            Result.failure(se)
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun disconnect() {
        userRequestedDisconnect = true
        reconnectJob?.cancel()
        reconnectAttempt = 0
        activeTarget = null
        closeActiveGatt()
        _snapshot.value = initialSnapshot(config)
    }

    @SuppressLint("MissingPermission")
    override suspend fun readDeviceStatus(): Result<ByteArray> {
        val gatt = activeGatt ?: return Result.failure(IllegalStateException("GATT não conectado"))
        val statusChar = deviceStatusChar
            ?: return Result.failure(IllegalStateException("Característica DEVICE_STATUS não disponível"))
        if (!hasBluetoothConnectPermission()) {
            return Result.failure(SecurityException("Permissão BLUETOOTH_CONNECT ausente"))
        }
        val initiated = gatt.readCharacteristic(statusChar)
        return if (initiated) {
            Result.success(ByteArray(0))
        } else {
            Result.failure(IllegalStateException("Falha ao solicitar leitura GATT de DEVICE_STATUS"))
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun writeAppCommand(payload: ByteArray, correlatedEventId: String?): Result<Unit> {
        if (!config.isConfigured) {
            return Result.failure(IllegalStateException(config.missingElementsSummary()))
        }
        val gatt = activeGatt ?: return Result.failure(IllegalStateException("GATT desconectado para envio de ACK"))
        val cmdChar = appCommandChar
            ?: return Result.failure(IllegalStateException("Característica APP_COMMAND não descoberta"))
        if (!hasBluetoothConnectPermission()) {
            return Result.failure(SecurityException("Permissão BLUETOOTH_CONNECT ausente ao gravar ACK"))
        }

        return try {
            val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeCharacteristic(
                    cmdChar,
                    payload,
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT,
                ) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                cmdChar.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                @Suppress("DEPRECATION")
                cmdChar.value = payload
                @Suppress("DEPRECATION")
                gatt.writeCharacteristic(cmdChar)
            }
            if (ok) {
                val cur = _snapshot.value
                _snapshot.value = cur.copy(
                    acksSentCount = cur.acksSentCount + 1,
                    lastAckedEventId = correlatedEventId ?: cur.lastAckedEventId,
                    lastError = null,
                )
                Result.success(Unit)
            } else {
                Result.failure(IllegalStateException("BluetoothGatt recusou escrita em APP_COMMAND"))
            }
        } catch (se: SecurityException) {
            Result.failure(se)
        }
    }

    override fun close() {
        userRequestedDisconnect = true
        reconnectJob?.cancel()
        closeActiveGatt()
    }

    @SuppressLint("MissingPermission")
    private fun closeActiveGatt() {
        pendingDescriptorQueue.clear()
        sosEventChar = null
        deviceStatusChar = null
        appCommandChar = null
        runCatching {
            activeGatt?.disconnect()
            activeGatt?.close()
        }
        activeGatt = null
    }

    private fun hasBluetoothConnectPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.BLUETOOTH_CONNECT,
        ) == PackageManager.PERMISSION_GRANTED
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    reconnectAttempt = 0
                    _snapshot.value = _snapshot.value.copy(
                        phase = BleConnectionPhase.DISCOVERING_SERVICES,
                        statusMessage = "GATT conectado; descobrindo SOS_SERVICE...",
                        lastError = null,
                    )
                    gatt.discoverServices()
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    closeActiveGatt()
                    if (userRequestedDisconnect) {
                        _snapshot.value = initialSnapshot(config)
                    } else {
                        scheduleBoundedReconnect()
                    }
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                _snapshot.value = _snapshot.value.copy(
                    phase = BleConnectionPhase.ERROR,
                    lastError = "Falha na descoberta GATT (status=$status)",
                    statusMessage = "Erro ao descobrir serviços GATT",
                )
                return
            }
            val svcUuid = config.serviceUuid ?: return
            val service = gatt.getService(svcUuid)
            if (service == null) {
                _snapshot.value = _snapshot.value.copy(
                    phase = BleConnectionPhase.ERROR,
                    lastError = "SOS_SERVICE não encontrado no periférico BLE",
                    statusMessage = "Periférico não expõe SOS_SERVICE esperado",
                )
                return
            }

            sosEventChar = config.sosEventCharacteristicUuid?.let(service::getCharacteristic)
            deviceStatusChar = config.deviceStatusCharacteristicUuid?.let(service::getCharacteristic)
            appCommandChar = config.appCommandCharacteristicUuid?.let(service::getCharacteristic)

            val discovered = buildSet {
                if (sosEventChar != null) add(BleCharacteristicRole.SOS_EVENT)
                if (deviceStatusChar != null) add(BleCharacteristicRole.DEVICE_STATUS)
                if (appCommandChar != null) add(BleCharacteristicRole.APP_COMMAND)
            }

            if (sosEventChar == null || appCommandChar == null) {
                _snapshot.value = _snapshot.value.copy(
                    phase = BleConnectionPhase.ERROR,
                    discoveredCharacteristics = discovered,
                    lastError = "Características obrigatórias SOS_EVENT/APP_COMMAND ausentes",
                    statusMessage = "Contrato GATT incompleto no módulo BLE",
                )
                return
            }

            pendingDescriptorQueue.clear()
            sosEventChar?.let(pendingDescriptorQueue::addLast)
            deviceStatusChar?.let { ch ->
                if ((ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) {
                    pendingDescriptorQueue.addLast(ch)
                }
            }

            _snapshot.value = _snapshot.value.copy(
                phase = BleConnectionPhase.ENABLING_NOTIFICATIONS,
                discoveredCharacteristics = discovered,
                statusMessage = "Habilitando notificações BLE GATT...",
            )
            enableNextNotificationInQueue(gatt)
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int,
        ) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                _snapshot.value = _snapshot.value.copy(
                    phase = BleConnectionPhase.ERROR,
                    lastError = "Falha ao habilitar CCCD (status=$status)",
                    statusMessage = "Não foi possível habilitar Notify no módulo BLE",
                )
                return
            }
            val enabledRole = when (descriptor.characteristic.uuid) {
                config.sosEventCharacteristicUuid -> BleCharacteristicRole.SOS_EVENT
                config.deviceStatusCharacteristicUuid -> BleCharacteristicRole.DEVICE_STATUS
                else -> null
            }
            if (enabledRole != null) {
                _snapshot.value = _snapshot.value.copy(
                    notificationsEnabled = _snapshot.value.notificationsEnabled + enabledRole,
                )
            }
            enableNextNotificationInQueue(gatt)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            emitCharacteristicPayload(gatt.device?.address, characteristic.uuid, value)
        }

        @Suppress("DEPRECATION")
        @Deprecated("Fallback para Android API < 33")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                val bytes = characteristic.value ?: return
                emitCharacteristicPayload(gatt.device?.address, characteristic.uuid, bytes.copyOf())
            }
        }

        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int,
        ) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                emitCharacteristicPayload(gatt.device?.address, characteristic.uuid, value)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun enableNextNotificationInQueue(gatt: BluetoothGatt) {
        val nextChar = pendingDescriptorQueue.pollFirst()
        if (nextChar == null) {
            _snapshot.value = _snapshot.value.copy(
                phase = BleConnectionPhase.READY,
                statusMessage = "Monitoramento BLE GATT ativo.",
                lastError = null,
            )
            return
        }
        gatt.setCharacteristicNotification(nextChar, true)
        val cccd = nextChar.getDescriptor(UUID.fromString(BleProtocol.CLIENT_CHARACTERISTIC_CONFIG_UUID))
        if (cccd == null) {
            enableNextNotificationInQueue(gatt)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        } else {
            @Suppress("DEPRECATION")
            cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION")
            gatt.writeDescriptor(cccd)
        }
    }

    private fun emitCharacteristicPayload(sourceAddress: String?, charUuid: UUID, bytes: ByteArray) {
        val role = when (charUuid) {
            config.sosEventCharacteristicUuid -> BleCharacteristicRole.SOS_EVENT
            config.deviceStatusCharacteristicUuid -> BleCharacteristicRole.DEVICE_STATUS
            else -> return
        }
        _inboundNotifications.tryEmit(
            BleInboundNotification(
                role = role,
                sourceDeviceId = activeTarget?.deviceId,
                sourceBluetoothAddress = sourceAddress,
                rawPayload = bytes,
                receivedAt = clock(),
                isSimulatedDemo = false,
            ),
        )
    }

    private fun scheduleBoundedReconnect() {
        val target = activeTarget ?: return
        if (reconnectAttempt >= MAX_RECONNECT_ATTEMPTS) {
            _snapshot.value = _snapshot.value.copy(
                phase = BleConnectionPhase.ERROR,
                lastError = "Reconexão BLE esgotou $MAX_RECONNECT_ATTEMPTS tentativas",
                statusMessage = "Pulseira desconectada; reconexão automática pausada após limite de backoff.",
            )
            return
        }
        reconnectAttempt += 1
        val delayMs = (1_000L shl (reconnectAttempt - 1)).coerceAtMost(16_000L)
        _snapshot.value = _snapshot.value.copy(
            phase = BleConnectionPhase.CONNECTING,
            statusMessage = "Conexão BLE perdida; reconectando em ${delayMs / 1000}s (tentativa $reconnectAttempt/$MAX_RECONNECT_ATTEMPTS)...",
        )
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(delayMs)
            connect(target)
        }
    }

    companion object {
        private const val MAX_RECONNECT_ATTEMPTS: Int = 4

        private fun initialSnapshot(config: BleGattConfig): BleTransportSnapshot =
            if (config.isConfigured) {
                BleTransportSnapshot(
                    mode = BleTransportMode.PHYSICAL_GATT,
                    isSimulatedDemo = false,
                    isContractConfigured = true,
                    phase = BleConnectionPhase.DISCONNECTED,
                    statusMessage = "Adaptador GATT pronto (aguardando bluetoothAddress da pulseira associada).",
                )
            } else {
                BleTransportSnapshot(
                    mode = BleTransportMode.PHYSICAL_GATT,
                    isSimulatedDemo = false,
                    isContractConfigured = false,
                    phase = BleConnectionPhase.UNCONFIGURED,
                    statusMessage = config.missingElementsSummary(),
                )
            }
    }
}
