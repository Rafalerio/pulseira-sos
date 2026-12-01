package br.edu.pulseirasos.android.platform.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import br.edu.pulseirasos.android.core.ble.BleConnectionPhase
import br.edu.pulseirasos.android.core.ble.BleConnectionTarget
import br.edu.pulseirasos.android.core.ble.BleInboundNotification
import br.edu.pulseirasos.android.core.ble.BleTransport
import br.edu.pulseirasos.android.core.ble.BleTransportMode
import br.edu.pulseirasos.android.core.ble.BleTransportSnapshot
import br.edu.pulseirasos.android.core.serial.SerialFrameDecoder
import br.edu.pulseirasos.android.core.serial.SerialFrameEncoder
import br.edu.pulseirasos.android.core.serial.SerialFrameResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.coroutineContext

/**
 * Adaptador Android para transporte físico Bluetooth Classic SPP/RFCOMM (`BluetoothSocket`).
 *
 * Responsabilidades:
 * - Conectar-se a um dispositivo previamente pareado pelo endereço MAC usando
 *   `BluetoothDevice.createRfcommSocketToServiceRecord(rfcommUuid)` (sem descoberta ativa);
 * - Ler blocos do `InputStream` em `ioDispatcher` alimentando o [SerialFrameDecoder] e emitindo
 *   quadros sem `BleCharacteristicRole` para roteamento por `message_type` no codec;
 * - Serializar escritas de saída via [SerialFrameEncoder] + `OutputStream.write/flush` com `Mutex`;
 * - Gerenciar ciclo de vida coerente (`UNCONFIGURED`, `DISCONNECTED`, `CONNECTING`, `READY`, `ERROR`),
 *   fechamento seguro de socket/streams e reconexão automática limitada e cancelável.
 */
class AndroidClassicSppTransport internal constructor(
    private val environment: ClassicBluetoothEnvironment,
    private val config: ClassicSppConfig = ClassicSppConfig(),
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val reconnectDispatcher: CoroutineDispatcher = ioDispatcher,
    private val clock: () -> Instant = { Instant.now() },
) : BleTransport {

    constructor(
        context: Context,
        config: ClassicSppConfig = ClassicSppConfig(),
        scope: CoroutineScope,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        clock: () -> Instant = { Instant.now() },
    ) : this(
        environment = AndroidClassicBluetoothEnvironment(context.applicationContext),
        config = config,
        scope = scope,
        ioDispatcher = ioDispatcher,
        reconnectDispatcher = ioDispatcher,
        clock = clock,
    )

    private val stateLock = Any()
    private val decoderLock = Any()
    private val writeMutex = Mutex()

    private val frameDecoder = if (config.maxFrameLineBytes > 0) {
        SerialFrameDecoder(config.maxFrameLineBytes)
    } else {
        SerialFrameDecoder()
    }
    private val frameEncoder = if (config.maxFrameLineBytes > 0) {
        SerialFrameEncoder(config.maxFrameLineBytes)
    } else {
        SerialFrameEncoder()
    }

    private var activeSocket: ClassicSppSocket? = null
    private var activeTarget: BleConnectionTarget? = null
    private var activeGeneration: Long = 0L
    private var userRequestedDisconnect: Boolean = false
    private var isClosed: Boolean = false
    private var reconnectAttempt: Int = 0
    private var readJob: Job? = null
    private var reconnectJob: Job? = null

    private val _snapshot = MutableStateFlow(initialSnapshot(config))
    override val snapshot: StateFlow<BleTransportSnapshot> = _snapshot.asStateFlow()

    private val _inboundNotifications = MutableSharedFlow<BleInboundNotification>(
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val inboundNotifications: Flow<BleInboundNotification> = _inboundNotifications.asSharedFlow()

    internal val inboundSubscriberCount: StateFlow<Int>
        get() = _inboundNotifications.subscriptionCount

    override suspend fun connect(target: BleConnectionTarget): Result<Unit> =
        connectInternal(target = target, fromAutoReconnect = false)

    private suspend fun connectInternal(
        target: BleConnectionTarget,
        fromAutoReconnect: Boolean,
    ): Result<Unit> {
        val logicalId = target.deviceId.trim()
        if (logicalId.isEmpty()) {
            return Result.failure(IllegalArgumentException("deviceId lógico obrigatório para conexão SPP"))
        }

        val serviceUuid = config.rfcommUuid
        if (!config.isConfigured || serviceUuid == null) {
            val summary = config.configurationSummary()
            synchronized(stateLock) {
                if (isClosed) return Result.failure(IllegalStateException("Transporte SPP encerrado"))
                _snapshot.value = _snapshot.value.copy(
                    isContractConfigured = false,
                    phase = BleConnectionPhase.UNCONFIGURED,
                    connectedDeviceId = null,
                    connectedBluetoothAddress = null,
                    lastError = summary,
                    statusMessage = summary,
                )
            }
            return Result.failure(IllegalStateException(summary))
        }

        val rawAddress = target.bluetoothAddress?.trim()?.takeIf { it.isNotEmpty() }
        if (rawAddress == null) {
            val note = "Endereço Bluetooth físico (bluetoothAddress) não configurado para a pulseira $logicalId (UNCONFIGURED)"
            synchronized(stateLock) {
                if (isClosed) return Result.failure(IllegalStateException("Transporte SPP encerrado"))
                _snapshot.value = _snapshot.value.copy(
                    isContractConfigured = true,
                    phase = BleConnectionPhase.UNCONFIGURED,
                    connectedDeviceId = null,
                    connectedBluetoothAddress = null,
                    lastError = note,
                    statusMessage = note,
                )
            }
            return Result.failure(IllegalStateException(note))
        }

        val normalizedMac = ClassicSppConfig.normalizeBluetoothAddressOrNull(rawAddress)
        if (normalizedMac == null) {
            val msg = "bluetoothAddress inválido para conexão Bluetooth Classic SPP ($rawAddress)"
            moveToErrorState(msg, keepTarget = false)
            return Result.failure(IllegalArgumentException(msg))
        }

        if (!environment.hasConnectPermission()) {
            val msg = "Permissão BLUETOOTH_CONNECT ausente para conexão Bluetooth Classic SPP"
            moveToErrorState(msg, keepTarget = false)
            return Result.failure(SecurityException(msg))
        }

        if (!environment.isBluetoothSupported() || !environment.isBluetoothEnabled()) {
            val msg = "Bluetooth do smartphone indisponível ou desligado"
            moveToErrorState(msg, keepTarget = false)
            return Result.failure(IllegalStateException(msg))
        }

        val bondState = try {
            environment.getBondState(normalizedMac)
        } catch (se: SecurityException) {
            val msg = "Permissão BLUETOOTH_CONNECT revogada ao verificar dispositivo pareado"
            moveToErrorState(msg, keepTarget = false)
            return Result.failure(se)
        }

        if (bondState != ClassicBluetoothBondState.BONDED) {
            val msg = "Dispositivo $normalizedMac não está pareado no sistema Android; pareie o HC-06 antes de conectar"
            moveToErrorState(msg, keepTarget = false)
            return Result.failure(IllegalStateException(msg))
        }

        val normalizedTarget = BleConnectionTarget(deviceId = logicalId, bluetoothAddress = normalizedMac)
        val generation: Long
        val previousSocket: ClassicSppSocket?
        val previousReadJob: Job?
        val previousReconnectJob: Job?

        synchronized(stateLock) {
            if (isClosed) {
                return Result.failure(IllegalStateException("Transporte SPP já encerrado"))
            }
            if (fromAutoReconnect && userRequestedDisconnect) {
                return Result.failure(CancellationException("Reconexão cancelada após desconexão do usuário"))
            }
            userRequestedDisconnect = false
            if (!fromAutoReconnect) {
                reconnectAttempt = 0
                previousReconnectJob = reconnectJob
                reconnectJob = null
            } else {
                previousReconnectJob = null
            }
            activeGeneration += 1L
            generation = activeGeneration
            activeTarget = normalizedTarget
            previousSocket = activeSocket
            activeSocket = null
            previousReadJob = readJob
            readJob = null
            _snapshot.value = _snapshot.value.copy(
                isContractConfigured = true,
                phase = BleConnectionPhase.CONNECTING,
                connectedDeviceId = logicalId,
                connectedBluetoothAddress = normalizedMac,
                discoveredCharacteristics = emptySet(),
                notificationsEnabled = emptySet(),
                lastError = null,
                statusMessage = if (fromAutoReconnect) {
                    "Reconectando Bluetooth Classic SPP à pulseira $logicalId (tentativa $reconnectAttempt/${config.maxReconnectAttempts})..."
                } else {
                    "Conectando Bluetooth Classic SPP à pulseira $logicalId..."
                },
            )
        }

        previousReconnectJob?.cancel()
        closeQuietly(previousSocket)
        previousReadJob?.cancelAndJoin()

        val socket = try {
            withContext(ioDispatcher) {
                environment.createRfcommSocket(normalizedMac, serviceUuid)
            }
        } catch (se: SecurityException) {
            val msg = "SecurityException ao criar socket RFCOMM SPP: ${se.message ?: "permissão negada"}"
            handleConnectFailure(generation, normalizedTarget, fromAutoReconnect, msg, retryable = false)
            return Result.failure(se)
        } catch (ioe: IOException) {
            val msg = "Falha ao abrir socket RFCOMM SPP: ${ioe.message ?: "erro de I/O"}"
            handleConnectFailure(generation, normalizedTarget, fromAutoReconnect, msg, retryable = true)
            return Result.failure(ioe)
        }

        var connected = false
        val cancellationCleanup = coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause != null && !connected) {
                closeQuietly(socket)
            }
        }

        return try {
            withContext(ioDispatcher) {
                socket.connect()
            }
            connected = true

            val reader = synchronized(stateLock) {
                if (isClosed || userRequestedDisconnect || generation != activeGeneration) {
                    null
                } else {
                    synchronized(decoderLock) {
                        frameDecoder.reset()
                    }
                    activeSocket = socket
                    reconnectAttempt = 0
                    _snapshot.value = _snapshot.value.copy(
                        isContractConfigured = true,
                        phase = BleConnectionPhase.READY,
                        connectedDeviceId = logicalId,
                        connectedBluetoothAddress = normalizedMac,
                        discoveredCharacteristics = emptySet(),
                        notificationsEnabled = emptySet(),
                        lastError = null,
                        statusMessage = "Bluetooth Classic SPP ativo com $logicalId ($normalizedMac).",
                    )
                    launchReaderLoop(generation, socket, normalizedTarget).also { job ->
                        readJob = job
                    }
                }
            }

            if (reader == null) {
                closeQuietly(socket)
                Result.failure(CancellationException("Conexão SPP substituída ou cancelada antes de ficar READY"))
            } else {
                Result.success(Unit)
            }
        } catch (ce: CancellationException) {
            closeQuietly(socket)
            throw ce
        } catch (se: SecurityException) {
            closeQuietly(socket)
            val msg = "SecurityException ao conectar socket RFCOMM SPP: ${se.message ?: "permissão negada"}"
            handleConnectFailure(generation, normalizedTarget, fromAutoReconnect, msg, retryable = false)
            Result.failure(se)
        } catch (ioe: IOException) {
            closeQuietly(socket)
            val msg = "Falha de conexão RFCOMM SPP com $normalizedMac: ${ioe.message ?: "sem resposta"}"
            handleConnectFailure(generation, normalizedTarget, fromAutoReconnect, msg, retryable = true)
            Result.failure(ioe)
        } finally {
            cancellationCleanup?.dispose()
        }
    }

    override suspend fun disconnect() {
        val socketToClose: ClassicSppSocket?
        val readJobToCancel: Job?
        val reconnectJobToCancel: Job?

        synchronized(stateLock) {
            userRequestedDisconnect = true
            activeGeneration += 1L
            reconnectAttempt = 0
            activeTarget = null
            socketToClose = activeSocket
            activeSocket = null
            readJobToCancel = readJob
            readJob = null
            reconnectJobToCancel = reconnectJob
            reconnectJob = null
            _snapshot.value = initialSnapshot(config).copy(
                acksSentCount = _snapshot.value.acksSentCount,
                lastAckedEventId = _snapshot.value.lastAckedEventId,
            )
        }

        reconnectJobToCancel?.cancel()
        closeQuietly(socketToClose)
        readJobToCancel?.cancelAndJoin()
        synchronized(decoderLock) {
            frameDecoder.onStreamClosed()
        }
    }

    /**
     * Consulta ativa de status não é suportada no contrato inicial SPP (o Arduino envia `DEVICE_STATUS`
     * de forma espontânea, sem comando de polling Android → pulseira).
     */
    override suspend fun readDeviceStatus(): Result<ByteArray> =
        Result.failure(
            UnsupportedOperationException(
                "Consulta ativa readDeviceStatus() não suportada no transporte Classic SPP; aguarde DEVICE_STATUS espontâneo.",
            ),
        )

    override suspend fun writeAppCommand(payload: ByteArray, correlatedEventId: String?): Result<Unit> {
        if (!config.isConfigured) {
            return Result.failure(IllegalStateException(config.configurationSummary()))
        }
        if (!environment.hasConnectPermission()) {
            return Result.failure(SecurityException("Permissão BLUETOOTH_CONNECT ausente ao transmitir comando SPP"))
        }

        val framedBytes = frameEncoder.encodeToResult(payload).getOrElse { error ->
            synchronized(stateLock) {
                _snapshot.value = _snapshot.value.copy(
                    lastError = error.message ?: "Payload inválido para enquadramento serial SPP",
                )
            }
            return Result.failure(error)
        }

        val capturedConnection = synchronized(stateLock) {
            val socket = activeSocket
            if (isClosed || socket == null || !socket.isConnected || _snapshot.value.phase != BleConnectionPhase.READY) {
                null
            } else {
                Triple(socket, activeGeneration, activeTarget)
            }
        } ?: return Result.failure(IllegalStateException("Transporte SPP desconectado para envio de comando"))

        val (socket, writeGeneration, target) = capturedConnection

        return writeMutex.withLock {
            val stillValid = synchronized(stateLock) {
                !isClosed &&
                    !userRequestedDisconnect &&
                    activeGeneration == writeGeneration &&
                    activeSocket === socket &&
                    socket.isConnected &&
                    _snapshot.value.phase == BleConnectionPhase.READY
            }
            if (!stillValid) {
                return@withLock Result.failure(IllegalStateException("Socket SPP fechado antes da escrita"))
            }

            try {
                withContext(ioDispatcher) {
                    val out = socket.outputStream
                    out.write(framedBytes)
                    out.flush()
                }
                synchronized(stateLock) {
                    val cur = _snapshot.value
                    _snapshot.value = cur.copy(
                        acksSentCount = cur.acksSentCount + 1,
                        lastAckedEventId = correlatedEventId ?: cur.lastAckedEventId,
                        lastError = null,
                    )
                }
                Result.success(Unit)
            } catch (ce: CancellationException) {
                throw ce
            } catch (se: SecurityException) {
                val msg = "SecurityException ao escrever no socket SPP: ${se.message ?: "permissão revogada"}"
                closeQuietly(socket)
                handleUnexpectedDisconnect(
                    generation = writeGeneration,
                    failedSocket = socket,
                    target = target,
                    reason = msg,
                    allowReconnect = false,
                )
                Result.failure(se)
            } catch (ioe: IOException) {
                val msg = "Falha de escrita RFCOMM SPP: ${ioe.message ?: "erro no stream de saída"}"
                closeQuietly(socket)
                handleUnexpectedDisconnect(
                    generation = writeGeneration,
                    failedSocket = socket,
                    target = target,
                    reason = msg,
                    allowReconnect = true,
                )
                Result.failure(ioe)
            }
        }
    }

    override fun close() {
        val socketToClose: ClassicSppSocket?
        val readJobToCancel: Job?
        val reconnectJobToCancel: Job?

        synchronized(stateLock) {
            isClosed = true
            userRequestedDisconnect = true
            activeGeneration += 1L
            activeTarget = null
            reconnectAttempt = 0
            socketToClose = activeSocket
            activeSocket = null
            readJobToCancel = readJob
            readJob = null
            reconnectJobToCancel = reconnectJob
            reconnectJob = null
            synchronized(decoderLock) {
                frameDecoder.onStreamClosed()
            }
            _snapshot.value = initialSnapshot(config).copy(
                acksSentCount = _snapshot.value.acksSentCount,
                lastAckedEventId = _snapshot.value.lastAckedEventId,
                statusMessage = "Transporte Classic SPP encerrado.",
            )
        }

        reconnectJobToCancel?.cancel()
        readJobToCancel?.cancel()
        closeQuietly(socketToClose)
    }

    private fun launchReaderLoop(
        generation: Long,
        socket: ClassicSppSocket,
        target: BleConnectionTarget,
    ): Job = scope.launch(ioDispatcher) {
        val readBuffer = ByteArray(config.readBufferSizeBytes)
        var failureReason: String? = null
        var shouldAttemptReconnect = false

        try {
            val input = socket.inputStream
            while (isActive) {
                val activeNow = synchronized(stateLock) {
                    !isClosed && !userRequestedDisconnect && generation == activeGeneration && activeSocket === socket
                }
                if (!activeNow) break

                val bytesRead = input.read(readBuffer)
                if (bytesRead < 0) {
                    failureReason = "Conexão Bluetooth Classic SPP encerrada pelo dispositivo (EOF)"
                    shouldAttemptReconnect = true
                    break
                }
                if (bytesRead == 0) continue

                val frameResults = synchronized(decoderLock) {
                    frameDecoder.feed(readBuffer, offset = 0, byteCount = bytesRead)
                }
                for (frameResult in frameResults) {
                    when (frameResult) {
                        is SerialFrameResult.Frame -> {
                            _inboundNotifications.emit(
                                BleInboundNotification(
                                    role = null,
                                    sourceDeviceId = target.deviceId,
                                    sourceBluetoothAddress = target.bluetoothAddress,
                                    rawPayload = frameResult.payload,
                                    receivedAt = clock(),
                                    isSimulatedDemo = false,
                                ),
                            )
                        }
                        is SerialFrameResult.Rejected -> {
                            synchronized(stateLock) {
                                if (generation == activeGeneration && !isClosed) {
                                    _snapshot.value = _snapshot.value.copy(
                                        lastError = "${frameResult.error}: ${frameResult.sanitizedReason}",
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } catch (_: CancellationException) {
            // Cancelamento cooperativo durante disconnect()/close() ou nova conexão.
        } catch (se: SecurityException) {
            failureReason = "Permissão Bluetooth revogada durante leitura SPP"
            shouldAttemptReconnect = false
        } catch (ioe: IOException) {
            val expectedStop = synchronized(stateLock) {
                isClosed || userRequestedDisconnect || generation != activeGeneration
            }
            if (!expectedStop) {
                failureReason = "Perda de enlace RFCOMM SPP: ${ioe.message ?: "erro de leitura"}"
                shouldAttemptReconnect = true
            }
        } finally {
            closeQuietly(socket)
            synchronized(decoderLock) {
                frameDecoder.onStreamClosed()
            }
            val finalizeDrop = synchronized(stateLock) {
                val ownedSocketStillActive = activeSocket === socket
                if (ownedSocketStillActive) {
                    !isClosed && !userRequestedDisconnect && generation == activeGeneration
                } else {
                    false
                }
            }
            if (finalizeDrop && failureReason != null) {
                handleUnexpectedDisconnect(
                    generation = generation,
                    failedSocket = socket,
                    target = target,
                    reason = failureReason!!,
                    allowReconnect = shouldAttemptReconnect,
                )
            }
        }
    }

    private fun handleConnectFailure(
        generation: Long,
        target: BleConnectionTarget,
        fromAutoReconnect: Boolean,
        reason: String,
        retryable: Boolean,
    ) {
        if (!fromAutoReconnect || !retryable) {
            synchronized(stateLock) {
                if (isClosed || userRequestedDisconnect || generation != activeGeneration) return
                _snapshot.value = _snapshot.value.copy(
                    phase = BleConnectionPhase.ERROR,
                    connectedDeviceId = null,
                    connectedBluetoothAddress = null,
                    lastError = reason,
                    statusMessage = reason,
                )
            }
            return
        }
        handleUnexpectedDisconnect(
            generation = generation,
            failedSocket = null,
            target = target,
            reason = reason,
            allowReconnect = true,
        )
    }

    private fun handleUnexpectedDisconnect(
        generation: Long,
        failedSocket: ClassicSppSocket?,
        target: BleConnectionTarget?,
        reason: String,
        allowReconnect: Boolean,
    ) {
        val scheduledAttempt: Pair<Int, Long>? = synchronized(stateLock) {
            if (isClosed || userRequestedDisconnect || generation != activeGeneration) {
                return
            }
            if (failedSocket != null && activeSocket !== failedSocket) {
                return
            }
            activeSocket = null
            if (!allowReconnect || target == null || reconnectAttempt >= config.maxReconnectAttempts) {
                _snapshot.value = _snapshot.value.copy(
                    phase = BleConnectionPhase.ERROR,
                    connectedDeviceId = null,
                    connectedBluetoothAddress = null,
                    discoveredCharacteristics = emptySet(),
                    notificationsEnabled = emptySet(),
                    lastError = reason,
                    statusMessage = if (reconnectAttempt > 0) {
                        "Bluetooth Classic SPP desconectado após $reconnectAttempt tentativa(s) de reconexão: $reason"
                    } else {
                        reason
                    },
                )
                return
            }
            reconnectAttempt += 1
            val attempt = reconnectAttempt
            val delayMs = computeBackoffDelayMillis(attempt)
            _snapshot.value = _snapshot.value.copy(
                phase = BleConnectionPhase.CONNECTING,
                connectedDeviceId = target.deviceId,
                connectedBluetoothAddress = target.bluetoothAddress,
                discoveredCharacteristics = emptySet(),
                notificationsEnabled = emptySet(),
                lastError = reason,
                statusMessage = "Conexão SPP perdida; reconectando em ${delayMs}ms (tentativa $attempt/${config.maxReconnectAttempts})...",
            )
            attempt to delayMs
        }

        if (scheduledAttempt != null && target != null) {
            val (_, delayMs) = scheduledAttempt
            val nextReconnect = scope.launch(reconnectDispatcher) {
                delay(delayMs)
                val shouldRun = synchronized(stateLock) {
                    !isClosed && !userRequestedDisconnect && generation == activeGeneration
                }
                if (shouldRun) {
                    connectInternal(target = target, fromAutoReconnect = true)
                }
            }
            synchronized(stateLock) {
                if (isClosed || userRequestedDisconnect || generation != activeGeneration) {
                    nextReconnect.cancel()
                } else {
                    reconnectJob?.cancel()
                    reconnectJob = nextReconnect
                }
            }
        }
    }

    private fun moveToErrorState(message: String, keepTarget: Boolean) {
        synchronized(stateLock) {
            if (isClosed) return
            _snapshot.value = _snapshot.value.copy(
                phase = BleConnectionPhase.ERROR,
                connectedDeviceId = if (keepTarget) _snapshot.value.connectedDeviceId else null,
                connectedBluetoothAddress = if (keepTarget) _snapshot.value.connectedBluetoothAddress else null,
                discoveredCharacteristics = emptySet(),
                notificationsEnabled = emptySet(),
                lastError = message,
                statusMessage = message,
            )
        }
    }

    private fun computeBackoffDelayMillis(attempt: Int): Long {
        val shift = (attempt - 1).coerceIn(0, 10)
        val raw = config.initialReconnectDelayMillis.shl(shift)
        return raw.coerceAtMost(config.maxReconnectDelayMillis)
    }

    private fun closeQuietly(socket: ClassicSppSocket?) {
        if (socket == null) return
        runCatching { socket.inputStream.close() }
        runCatching { socket.outputStream.close() }
        runCatching { socket.close() }
    }

    companion object {
        private fun initialSnapshot(config: ClassicSppConfig): BleTransportSnapshot =
            if (config.isConfigured) {
                BleTransportSnapshot(
                    mode = BleTransportMode.PHYSICAL_SPP,
                    isSimulatedDemo = false,
                    isContractConfigured = true,
                    phase = BleConnectionPhase.DISCONNECTED,
                    statusMessage = "Adaptador Bluetooth Classic SPP pronto (aguardando dispositivo pareado).",
                )
            } else {
                BleTransportSnapshot(
                    mode = BleTransportMode.PHYSICAL_SPP,
                    isSimulatedDemo = false,
                    isContractConfigured = false,
                    phase = BleConnectionPhase.UNCONFIGURED,
                    statusMessage = config.configurationSummary(),
                )
            }
    }
}

private class AndroidClassicBluetoothEnvironment(
    private val appContext: Context,
) : ClassicBluetoothEnvironment {

    override fun hasConnectPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.BLUETOOTH_CONNECT,
        ) == PackageManager.PERMISSION_GRANTED
    }

    override fun isBluetoothSupported(): Boolean =
        appContext.getSystemService(BluetoothManager::class.java)?.adapter != null

    override fun isBluetoothEnabled(): Boolean =
        appContext.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true

    @SuppressLint("MissingPermission")
    override fun getBondState(normalizedMacAddress: String): ClassicBluetoothBondState {
        val adapter = appContext.getSystemService(BluetoothManager::class.java)?.adapter
            ?: return ClassicBluetoothBondState.UNKNOWN
        val device = adapter.getRemoteDevice(normalizedMacAddress)
        return when (device.bondState) {
            BluetoothDevice.BOND_BONDED -> ClassicBluetoothBondState.BONDED
            BluetoothDevice.BOND_NONE, BluetoothDevice.BOND_BONDING -> ClassicBluetoothBondState.NOT_BONDED
            else -> ClassicBluetoothBondState.UNKNOWN
        }
    }

    @SuppressLint("MissingPermission")
    override fun createRfcommSocket(normalizedMacAddress: String, serviceUuid: UUID): ClassicSppSocket {
        val adapter = appContext.getSystemService(BluetoothManager::class.java)?.adapter
            ?: throw IOException("BluetoothAdapter indisponível")
        val device = adapter.getRemoteDevice(normalizedMacAddress)
        val rawSocket = device.createRfcommSocketToServiceRecord(serviceUuid)
        return AndroidBluetoothSocketWrapper(rawSocket)
    }
}

private class AndroidBluetoothSocketWrapper(
    private val delegate: BluetoothSocket,
) : ClassicSppSocket {
    override val inputStream: InputStream
        get() = delegate.inputStream

    override val outputStream: OutputStream
        get() = delegate.outputStream

    override val isConnected: Boolean
        get() = delegate.isConnected

    @SuppressLint("MissingPermission")
    override fun connect() {
        delegate.connect()
    }

    override fun close() {
        delegate.close()
    }
}
