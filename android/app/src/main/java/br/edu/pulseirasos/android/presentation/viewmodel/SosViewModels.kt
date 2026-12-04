package br.edu.pulseirasos.android.presentation.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import br.edu.pulseirasos.android.core.ble.BleConnectionTarget
import br.edu.pulseirasos.android.core.ble.BleDiagnosticEntry
import br.edu.pulseirasos.android.core.ble.BleSosCoordinator
import br.edu.pulseirasos.android.core.ble.DemoMockBleSimulator
import br.edu.pulseirasos.android.core.ble.SelectableBleTransport
import br.edu.pulseirasos.android.core.location.FakePhoneLocationProvider
import br.edu.pulseirasos.android.core.location.SosLocationCaptureSnapshot
import br.edu.pulseirasos.android.core.location.SosLocationCoordinator
import br.edu.pulseirasos.android.core.notification.SosNotificationController
import br.edu.pulseirasos.android.core.notification.SosNotificationSnapshot
import br.edu.pulseirasos.android.data.remote.OwnerAuthRepository
import br.edu.pulseirasos.android.data.remote.OwnerAuthState
import br.edu.pulseirasos.android.domain.model.ConnectionState
import br.edu.pulseirasos.android.domain.model.EmergencyContact
import br.edu.pulseirasos.android.domain.model.EmergencySession
import br.edu.pulseirasos.android.domain.model.PairedDevice
import br.edu.pulseirasos.android.domain.model.PendingOperation
import br.edu.pulseirasos.android.domain.model.PhoneLocationAvailability
import br.edu.pulseirasos.android.domain.model.PhoneLocationProvider
import br.edu.pulseirasos.android.domain.model.PhoneLocationState
import br.edu.pulseirasos.android.domain.model.ReadinessStatus
import br.edu.pulseirasos.android.domain.model.SosEvent
import br.edu.pulseirasos.android.domain.repository.BleLinkContract
import br.edu.pulseirasos.android.domain.repository.BleLinkStatus
import br.edu.pulseirasos.android.domain.repository.ContactRepository
import br.edu.pulseirasos.android.domain.repository.ContactVerificationContract
import br.edu.pulseirasos.android.domain.repository.DeviceRepository
import br.edu.pulseirasos.android.domain.repository.EmergencyBackendContract
import br.edu.pulseirasos.android.domain.repository.SosHistoryRepository
import br.edu.pulseirasos.android.domain.statemachine.SosAction
import br.edu.pulseirasos.android.domain.statemachine.SosStateMachine
import br.edu.pulseirasos.android.domain.statemachine.SosStateSnapshot
import br.edu.pulseirasos.android.platform.AppRuntimeConfig
import br.edu.pulseirasos.android.platform.BondedBluetoothDevice
import br.edu.pulseirasos.android.platform.BondedDevicesLoadResult
import br.edu.pulseirasos.android.platform.BondedDevicesProvider
import br.edu.pulseirasos.android.platform.ConnectivitySnapshot
import br.edu.pulseirasos.android.platform.ConnectivityStatusProvider
import br.edu.pulseirasos.android.platform.EmergencyChannelState
import br.edu.pulseirasos.android.platform.PermissionSnapshot
import br.edu.pulseirasos.android.platform.PermissionStatusProvider
import br.edu.pulseirasos.android.platform.bluetooth.ClassicSppConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.UUID

fun <T : ViewModel> viewModelFactory(creator: () -> T): ViewModelProvider.Factory =
    object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <VM : ViewModel> create(modelClass: Class<VM>): VM = creator() as VM
    }

data class DashboardUiState(
    val readiness: ReadinessStatus = ReadinessStatus.NOT_READY,
    val readinessExplanation: String = "Configure sua pulseira e seu contato principal para começar.",
    val primaryDevice: PairedDevice? = null,
    val primaryContact: EmergencyContact? = null,
    val sosSnapshot: SosStateSnapshot = SosStateSnapshot(),
    val bleStatus: BleLinkStatus = BleLinkStatus(),
    val permissions: PermissionSnapshot = PermissionSnapshot(
        bluetoothConnectRequired = false,
        bluetoothConnectGranted = true,
        postNotificationsRequired = false,
        postNotificationsGranted = true,
    ),
    val connectivity: ConnectivitySnapshot = ConnectivitySnapshot(
        bluetoothSupported = false,
        bluetoothEnabled = false,
        internetAvailable = false,
        locationServicesEnabled = false,
    ),
    val runtimeConfig: AppRuntimeConfig? = null,
    val isSimulatorSelected: Boolean = false,
    val allowInteractiveSimulator: Boolean = false,
    val demoSetupFeedback: String? = null,
)

class DashboardViewModel(
    private val deviceRepository: DeviceRepository,
    contactRepository: ContactRepository,
    private val stateMachine: SosStateMachine,
    private val bleLinkContract: BleLinkContract,
    private val permissionStatusProvider: PermissionStatusProvider,
    private val connectivityStatusProvider: ConnectivityStatusProvider,
    private val runtimeConfig: AppRuntimeConfig,
    private val selectableTransport: SelectableBleTransport? = null,
) : ViewModel() {

    private val _platformRefresh = MutableStateFlow(0)
    private val _demoFeedback = MutableStateFlow<String?>(null)
    private val simulatorSelectedFlow = selectableTransport?.useSimulator ?: flowOf(runtimeConfig.isDemoMode)

    val uiState: StateFlow<DashboardUiState> = combine(
        combine(
            deviceRepository.observePrimaryDevice(),
            contactRepository.observePrimaryContact(),
            stateMachine.snapshot,
        ) { device, contact, sos -> Triple(device, contact, sos) },
        combine(
            bleLinkContract.linkStatus,
            _platformRefresh,
            simulatorSelectedFlow,
        ) { ble, refresh, simSelected -> Triple(ble, refresh, simSelected) },
        _demoFeedback,
    ) { (device, contact, sos), (ble, _, simSelected), feedback ->
        val perms = permissionStatusProvider.currentSnapshot()
        val conn = connectivityStatusProvider.currentSnapshot()
        val (readiness, explanation) = evaluateReadiness(device, contact, ble, perms, conn)
        DashboardUiState(
            readiness = readiness,
            readinessExplanation = explanation,
            primaryDevice = device,
            primaryContact = contact,
            sosSnapshot = sos,
            bleStatus = ble,
            permissions = perms,
            connectivity = conn,
            runtimeConfig = runtimeConfig,
            isSimulatorSelected = simSelected && runtimeConfig.allowInteractiveBleSimulator,
            allowInteractiveSimulator = runtimeConfig.allowInteractiveBleSimulator,
            demoSetupFeedback = feedback,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = DashboardUiState(
            runtimeConfig = runtimeConfig,
            isSimulatorSelected = (selectableTransport?.useSimulator?.value == true) && runtimeConfig.allowInteractiveBleSimulator,
            allowInteractiveSimulator = runtimeConfig.allowInteractiveBleSimulator,
        ),
    )

    fun refreshPlatformState() {
        _platformRefresh.value += 1
    }

    fun activateGuidedDemoDevice() {
        val transport = selectableTransport ?: return
        if (!runtimeConfig.allowInteractiveBleSimulator) return
        viewModelScope.launch {
            val switchRes = transport.selectSimulatorMode(true)
            if (switchRes.isFailure) {
                _demoFeedback.value = switchRes.exceptionOrNull()?.message
                return@launch
            }
            val existingPrimary = deviceRepository.observePrimaryDevice().first()
            if (existingPrimary != null && !existingPrimary.isSimulatedDemo) {
                _demoFeedback.value =
                    "Modo Demonstração ativo. Sua pulseira (${existingPrimary.displayName}) foi preservada."
                return@launch
            }
            val targetDevice = if (existingPrimary != null && existingPrimary.isSimulatedDemo) {
                existingPrimary
            } else {
                val created = PairedDevice(
                    deviceId = "DEMO-WRIST-001",
                    displayName = "Pulseira Simulada (Demo)",
                    bluetoothAddress = null,
                    associationId = "DEMO-ASSOC-DEMO-WRIST-001",
                    lastKnownBattery = null,
                    lastPhoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
                    lastPhoneLocationReceivedAt = null,
                    lastSeenAt = Instant.now(),
                    connectionState = ConnectionState.CONNECTED,
                    firmwareVersion = "DEMO-0.4",
                    isPrimary = true,
                    isSimulatedDemo = true,
                )
                deviceRepository.saveDevice(created)
                created
            }
            val connectRes = transport.connect(
                BleConnectionTarget(
                    deviceId = targetDevice.deviceId,
                    bluetoothAddress = null,
                ),
            )
            _demoFeedback.value = if (connectRes.isSuccess) {
                "Pulseira simulada pronta para demonstração (sem alertas reais)."
            } else {
                connectRes.exceptionOrNull()?.message
            }
        }
    }

    private fun evaluateReadiness(
        device: PairedDevice?,
        contact: EmergencyContact?,
        ble: BleLinkStatus,
        perms: PermissionSnapshot,
        conn: ConnectivitySnapshot,
    ): Pair<ReadinessStatus, String> {
        if (ble.isSimulatedDemo && runtimeConfig.allowInteractiveBleSimulator) {
            if (!perms.canPostEmergencyNotifications) {
                return ReadinessStatus.NOT_READY to
                    "Ative as notificações do aplicativo para exibir o aviso da demonstração."
            }
            if (device == null || contact == null) {
                return ReadinessStatus.NOT_READY to
                    "Prepare a pulseira simulada e cadastre um contato para iniciar a demonstração."
            }
            if (ble.connectionState != ConnectionState.CONNECTED) {
                return ReadinessStatus.DEVICE_DISCONNECTED to
                    "Conecte a pulseira simulada na aba Pulseira."
            }
            return ReadinessStatus.READY to
                "Demonstração pronta para testes sem pulseira física e sem envio de alertas reais."
        }

        if (perms.bluetoothConnectRequired && !perms.bluetoothConnectGranted) {
            return ReadinessStatus.NOT_READY to "Permita o acesso ao Bluetooth nas permissões do celular."
        }
        if (!perms.canPostEmergencyNotifications) {
            val warning = when {
                perms.postNotificationsRequired && !perms.postNotificationsGranted ->
                    "Permita que o aplicativo envie notificações de emergência."
                !perms.appNotificationsEnabled ->
                    "As notificações do aplicativo estão bloqueadas nos ajustes do celular."
                perms.emergencyChannelState == EmergencyChannelState.DISABLED_BY_USER ->
                    "Ative o canal de notificações de emergência nos ajustes do celular."
                else -> "Verifique as permissões de notificação do aplicativo."
            }
            return ReadinessStatus.NOT_READY to warning
        }
        if (!perms.anyLocationPermissionGranted) {
            return ReadinessStatus.LOCATION_UNAVAILABLE to
                "Permita o acesso à localização para uso em caso de emergência."
        }
        if (!perms.canRunForegroundLocationCapture) {
            return ReadinessStatus.LOCATION_UNAVAILABLE to
                "Permissão de serviço de localização em primeiro plano indisponível no sistema."
        }
        if (!conn.locationServicesEnabled) {
            return ReadinessStatus.LOCATION_UNAVAILABLE to
                "Ative a localização do celular."
        }
        if (conn.bluetoothSupported && !conn.bluetoothEnabled) {
            return ReadinessStatus.BLUETOOTH_DISABLED to "Ative o Bluetooth do celular para falar com a pulseira."
        }
        if (device == null && contact == null) {
            return ReadinessStatus.NOT_READY to "Configure sua pulseira e adicione um contato de emergência."
        }
        if (device == null) {
            return ReadinessStatus.NOT_READY to "Escolha sua pulseira na aba Pulseira."
        }
        if (contact == null) {
            return ReadinessStatus.NOT_READY to "Cadastre um contato principal de emergência."
        }
        if (!ble.isContractConfigured) {
            return ReadinessStatus.NOT_READY to "Configuração da pulseira pendente."
        }
        if (!device.isSimulatedDemo && device.bluetoothAddress.isNullOrBlank()) {
            return ReadinessStatus.NOT_READY to "Escolha um dispositivo Bluetooth pareado na aba Pulseira."
        }
        if (ble.connectionState != ConnectionState.CONNECTED && ble.connectionState != ConnectionState.BONDED) {
            return ReadinessStatus.DEVICE_DISCONNECTED to "Pulseira desconectada. Abra a aba Pulseira para conectar."
        }
        if (!conn.internetAvailable) {
            return ReadinessStatus.NETWORK_UNAVAILABLE to
                "Sem internet no momento. O celular continua monitorando a pulseira."
        }
        return ReadinessStatus.READY to "Tudo pronto. Sua posição só será compartilhada se um SOS for acionado."
    }
}

data class DeviceUiState(
    val devices: List<PairedDevice> = emptyList(),
    val bleStatus: BleLinkStatus = BleLinkStatus(),
    val bondedDevices: List<BondedBluetoothDevice> = emptyList(),
    val bondedDevicesStatusMessage: String? = null,
    val isBluetoothPermissionMissing: Boolean = false,
    val isBluetoothDisabled: Boolean = false,
    val isSimulatorAvailable: Boolean = false,
    val isSimulatorSelected: Boolean = false,
    val failNextAckWrite: Boolean = false,
    val writtenAckFrames: List<String> = emptyList(),
    val diagnostics: List<BleDiagnosticEntry> = emptyList(),
    val feedbackMessage: String? = null,
)

class DeviceViewModel(
    private val deviceRepository: DeviceRepository,
    private val selectableTransport: SelectableBleTransport,
    private val coordinator: BleSosCoordinator,
    private val runtimeConfig: AppRuntimeConfig,
    private val permissionStatusProvider: PermissionStatusProvider? = null,
    private val connectivityStatusProvider: ConnectivityStatusProvider? = null,
    private val bondedDevicesProvider: BondedDevicesProvider? = null,
    private val backendContract: EmergencyBackendContract? = null,
) : ViewModel() {

    private val simulator: DemoMockBleSimulator? =
        if (runtimeConfig.allowInteractiveBleSimulator) selectableTransport.demoSimulator else null
    private val _feedback = MutableStateFlow<String?>(null)
    private val _bondedState = MutableStateFlow(BondedListHolder())

    private val simFailFlow = simulator?.failNextAckWrite ?: flowOf(false)
    private val simAckFramesFlow = simulator?.writtenAckFrames ?: flowOf(emptyList())

    private data class BondedListHolder(
        val devices: List<BondedBluetoothDevice> = emptyList(),
        val message: String? = null,
        val permissionMissing: Boolean = false,
        val bluetoothDisabled: Boolean = false,
    )

    init {
        refreshBondedDevices()
    }

    val uiState: StateFlow<DeviceUiState> = combine(
        combine(
            deviceRepository.observeDevices(),
            coordinator.linkStatus,
            selectableTransport.useSimulator,
        ) { devices, ble, useSim -> Triple(devices, ble, useSim) },
        combine(
            simFailFlow,
            simAckFramesFlow,
            coordinator.diagnosticLog,
        ) { failAck, ackFrames, diag -> Triple(failAck, ackFrames, diag) },
        _bondedState,
        _feedback,
    ) { (devices, ble, useSim), (failAck, ackFrames, diag), bondedState, feedback ->
        DeviceUiState(
            devices = devices,
            bleStatus = ble,
            bondedDevices = bondedState.devices,
            bondedDevicesStatusMessage = bondedState.message,
            isBluetoothPermissionMissing = bondedState.permissionMissing,
            isBluetoothDisabled = bondedState.bluetoothDisabled,
            isSimulatorAvailable = runtimeConfig.allowInteractiveBleSimulator,
            isSimulatorSelected = useSim && runtimeConfig.allowInteractiveBleSimulator,
            failNextAckWrite = failAck,
            writtenAckFrames = ackFrames,
            diagnostics = diag,
            feedbackMessage = feedback,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = DeviceUiState(
            bondedDevices = _bondedState.value.devices,
            bondedDevicesStatusMessage = _bondedState.value.message,
            isBluetoothPermissionMissing = _bondedState.value.permissionMissing,
            isBluetoothDisabled = _bondedState.value.bluetoothDisabled,
            isSimulatorAvailable = runtimeConfig.allowInteractiveBleSimulator,
            isSimulatorSelected = selectableTransport.useSimulator.value && runtimeConfig.allowInteractiveBleSimulator,
        ),
    )

    fun refreshBondedDevices() {
        val provider = bondedDevicesProvider ?: return
        _bondedState.value = when (val loadRes = provider.loadBondedDevices()) {
            is BondedDevicesLoadResult.Ready -> {
                val msg = if (loadRes.devices.isEmpty()) {
                    "Nenhum dispositivo pareado encontrado. Pareie a pulseira nos ajustes Bluetooth do celular."
                } else {
                    "Selecione abaixo o dispositivo já pareado que representa sua pulseira."
                }
                BondedListHolder(
                    devices = loadRes.devices,
                    message = msg,
                    permissionMissing = false,
                    bluetoothDisabled = false,
                )
            }
            BondedDevicesLoadResult.PermissionMissing ->
                BondedListHolder(
                    message = "Permita o acesso ao Bluetooth para listar os dispositivos pareados.",
                    permissionMissing = true,
                    bluetoothDisabled = false,
                )
            BondedDevicesLoadResult.BluetoothDisabled ->
                BondedListHolder(
                    message = "Bluetooth do celular desligado. Ative o Bluetooth para listar seus dispositivos.",
                    permissionMissing = false,
                    bluetoothDisabled = true,
                )
            BondedDevicesLoadResult.BluetoothUnsupported ->
                BondedListHolder(
                    message = "Este celular não possui adaptador Bluetooth disponível.",
                    permissionMissing = false,
                    bluetoothDisabled = false,
                )
            is BondedDevicesLoadResult.Error ->
                BondedListHolder(
                    message = loadRes.reason,
                    permissionMissing = false,
                    bluetoothDisabled = false,
                )
        }
    }

    /**
     * Fluxo simplificado destinado ao usuário final: associa automaticamente um dispositivo já pareado
     * sem exigir digitação manual de nome, endereço físico ou código interno, e tenta conectar.
     */
    fun chooseBondedDevice(bonded: BondedBluetoothDevice) {
        val normalizedAddress = ClassicSppConfig.normalizeBluetoothAddressOrNull(bonded.address)
        val derivedId = normalizedAddress?.let { ClassicSppConfig.deriveLogicalDeviceId(it) }
        if (normalizedAddress == null || derivedId == null) {
            _feedback.value = "Não foi possível identificar o endereço deste dispositivo Bluetooth."
            return
        }
        val cleanName = bonded.displayName.trim().ifEmpty { "Pulseira SOS" }

        viewModelScope.launch {
            if (selectableTransport.useSimulator.value && !runtimeConfig.allowInteractiveBleSimulator) {
                selectableTransport.selectSimulatorMode(false)
            } else if (selectableTransport.useSimulator.value) {
                selectableTransport.selectSimulatorMode(false)
            }

            val savedDevice = PairedDevice(
                deviceId = derivedId,
                displayName = cleanName,
                bluetoothAddress = normalizedAddress,
                associationId = null,
                lastKnownBattery = null,
                lastPhoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
                lastPhoneLocationReceivedAt = null,
                lastSeenAt = Instant.now(),
                connectionState = ConnectionState.DISCONNECTED,
                firmwareVersion = null,
                isPrimary = true,
                isSimulatedDemo = false,
            )
            deviceRepository.saveDevice(savedDevice)
            backendContract?.syncDeviceToBackend(savedDevice)
            connectDeviceInternal(savedDevice)
        }
    }

    fun saveManualDevice(
        deviceId: String,
        displayName: String,
        bluetoothAddress: String?,
        isSimulatedDemo: Boolean,
    ) {
        if (isSimulatedDemo && !runtimeConfig.allowInteractiveBleSimulator) {
            _feedback.value = "Modo demonstração indisponível nesta versão."
            return
        }
        val cleanId = deviceId.trim()
        val cleanName = displayName.trim()
        val rawBtAddr = bluetoothAddress?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanId.isBlank() || cleanName.isBlank()) {
            _feedback.value = "Informe o nome e o identificador do dispositivo."
            return
        }
        if (!isSimulatedDemo && ClassicSppConfig.isValidBluetoothAddress(cleanId)) {
            _feedback.value = "Use um identificador lógico diferente do endereço Bluetooth."
            return
        }
        val normalizedBtAddr = if (isSimulatedDemo || rawBtAddr == null) {
            null
        } else {
            ClassicSppConfig.normalizeBluetoothAddressOrNull(rawBtAddr) ?: run {
                _feedback.value = "Endereço Bluetooth inválido."
                return
            }
        }
        viewModelScope.launch {
            val now = Instant.now()
            deviceRepository.saveDevice(
                PairedDevice(
                    deviceId = cleanId,
                    displayName = cleanName,
                    bluetoothAddress = normalizedBtAddr,
                    associationId = if (isSimulatedDemo) "DEMO-ASSOC-$cleanId" else null,
                    lastKnownBattery = null,
                    lastPhoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
                    lastPhoneLocationReceivedAt = null,
                    lastSeenAt = now,
                    connectionState = ConnectionState.DISCONNECTED,
                    firmwareVersion = if (isSimulatedDemo) "DEMO-0.4" else null,
                    isPrimary = true,
                    isSimulatedDemo = isSimulatedDemo,
                ),
            )
            _feedback.value = if (isSimulatedDemo) {
                "Pulseira simulada salva para o modo demonstração."
            } else {
                "Pulseira \"$cleanName\" configurada."
            }
        }
    }

    fun setupAndConnectSimulatedDevice() {
        if (!runtimeConfig.allowInteractiveBleSimulator) return
        viewModelScope.launch {
            val switchRes = selectableTransport.selectSimulatorMode(true)
            if (switchRes.isFailure) {
                _feedback.value = switchRes.exceptionOrNull()?.message
                return@launch
            }
            val existingPrimary = deviceRepository.observePrimaryDevice().first()
            val demoDevice = if (existingPrimary == null || existingPrimary.isSimulatedDemo) {
                val created = PairedDevice(
                    deviceId = existingPrimary?.deviceId ?: "DEMO-WRIST-001",
                    displayName = "Pulseira Simulada (Demo)",
                    bluetoothAddress = null,
                    associationId = "DEMO-ASSOC-${existingPrimary?.deviceId ?: "DEMO-WRIST-001"}",
                    lastKnownBattery = null,
                    lastPhoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
                    lastPhoneLocationReceivedAt = null,
                    lastSeenAt = Instant.now(),
                    connectionState = ConnectionState.DISCONNECTED,
                    firmwareVersion = "DEMO-0.4",
                    isPrimary = true,
                    isSimulatedDemo = true,
                )
                deviceRepository.saveDevice(created)
                created
            } else {
                existingPrimary
            }
            val connectRes = selectableTransport.connect(
                BleConnectionTarget(
                    deviceId = demoDevice.deviceId,
                    bluetoothAddress = null,
                ),
            )
            _feedback.value = if (connectRes.isSuccess) {
                "Modo Demonstração ativo: pulseira simulada conectada (sem alertas reais)."
            } else {
                connectRes.exceptionOrNull()?.message
            }
        }
    }

    fun removeDevice(deviceId: String) {
        viewModelScope.launch {
            selectableTransport.disconnect()
            deviceRepository.removeDevice(deviceId)
            _feedback.value = "Pulseira removida deste celular."
        }
    }

    fun selectSimulatorMode(enabled: Boolean) {
        if (enabled && !runtimeConfig.allowInteractiveBleSimulator) {
            _feedback.value = "Simulação indisponível nesta versão."
            return
        }
        viewModelScope.launch {
            val res = selectableTransport.selectSimulatorMode(enabled)
            _feedback.value = if (res.isSuccess) {
                if (enabled) {
                    "Modo Demonstração ativado (sem pulseira física e sem alertas reais)."
                } else {
                    "Modo com pulseira física selecionado."
                }
            } else {
                res.exceptionOrNull()?.message
            }
        }
    }

    fun connectTransport() {
        viewModelScope.launch {
            val primary = deviceRepository.observePrimaryDevice().first()
            if (primary == null) {
                _feedback.value = "Pulseira não configurada. Escolha um dispositivo pareado abaixo."
                return@launch
            }
            connectDeviceInternal(primary)
        }
    }

    private suspend fun connectDeviceInternal(primary: PairedDevice) {
        val usingSimulator = selectableTransport.useSimulator.value && runtimeConfig.allowInteractiveBleSimulator
        if (!usingSimulator) {
            val permSnap = permissionStatusProvider?.currentSnapshot()
            if (permSnap != null && permSnap.bluetoothConnectRequired && !permSnap.bluetoothConnectGranted) {
                _feedback.value = "Permita o acesso ao Bluetooth para conectar à pulseira."
                return
            }
            val connSnap = connectivityStatusProvider?.currentSnapshot()
            if (connSnap != null) {
                if (!connSnap.bluetoothSupported) {
                    _feedback.value = "Bluetooth indisponível neste aparelho."
                    return
                }
                if (!connSnap.bluetoothEnabled) {
                    _feedback.value = "Bluetooth do celular está desligado. Ative o Bluetooth antes de conectar."
                    return
                }
            }
            if (primary.bluetoothAddress.isNullOrBlank()) {
                _feedback.value = "Escolha um dispositivo Bluetooth pareado antes de conectar."
                return
            }
        }

        val target = BleConnectionTarget(
            deviceId = primary.deviceId,
            bluetoothAddress = primary.bluetoothAddress,
        )
        val res = selectableTransport.connect(target)
        _feedback.value = if (res.isSuccess) {
            if (usingSimulator) {
                "Pulseira simulada conectada no Modo Demonstração."
            } else {
                "Pulseira \"${primary.displayName}\" conectada."
            }
        } else {
            "Não foi possível conectar a \"${primary.displayName}\". Verifique se a pulseira está ligada e próxima."
        }
    }

    fun disconnectTransport() {
        viewModelScope.launch {
            selectableTransport.disconnect()
            _feedback.value = "Pulseira desconectada."
        }
    }

    fun toggleFailNextAckWrite() {
        val sim = simulator ?: return
        val next = !sim.failNextAckWrite.value
        sim.setFailNextAckWrite(next)
        _feedback.value = if (next) {
            "Simulação: próxima confirmação falhará."
        } else {
            "Simulação: falha de confirmação desativada."
        }
    }

    fun simEmitValidSos() {
        viewModelScope.launch {
            val res = simulator?.emitValidSosEvent() ?: return@launch
            _feedback.value = res.fold(
                onSuccess = { "Acionamento SOS simulado emitido (sem alerta real)." },
                onFailure = { it.message },
            )
        }
    }

    fun simEmitDeviceStatus() {
        viewModelScope.launch {
            val res = simulator?.emitDeviceStatus() ?: return@launch
            _feedback.value = res.fold(
                onSuccess = { "Status simulado recebido (${it.operationalState})." },
                onFailure = { it.message },
            )
        }
    }

    fun simEmitDuplicateSos() {
        viewModelScope.launch {
            val res = simulator?.emitDuplicateLastSosEvent() ?: return@launch
            _feedback.value = res.fold(
                onSuccess = { "Evento duplicado simulado (${it.eventId})." },
                onFailure = { it.message },
            )
        }
    }

    fun simEmitRegressiveSequence() {
        viewModelScope.launch {
            val res = simulator?.emitRegressiveSequenceSosEvent() ?: return@launch
            _feedback.value = res.fold(
                onSuccess = { "Sequência regressiva simulada (seq=${it.sequence})." },
                onFailure = { it.message },
            )
        }
    }

    fun simEmitMalformedPayload() {
        viewModelScope.launch {
            val res = simulator?.emitMalformedPayload() ?: return@launch
            _feedback.value = res.fold(
                onSuccess = { "Mensagem inválida simulada para teste." },
                onFailure = { it.message },
            )
        }
    }

    fun simEmitIncompatibleVersion() {
        viewModelScope.launch {
            val res = simulator?.emitIncompatibleVersionEvent() ?: return@launch
            _feedback.value = res.fold(
                onSuccess = { "Pacote de versão incompatível simulado." },
                onFailure = { it.message },
            )
        }
    }

    fun simEmitUnassociatedDevice() {
        viewModelScope.launch {
            val res = simulator?.emitUnassociatedDeviceEvent() ?: return@launch
            _feedback.value = res.fold(
                onSuccess = { "Pacote de dispositivo não associado simulado." },
                onFailure = { it.message },
            )
        }
    }

    fun simConnectionLoss() {
        simulator?.simulateUnexpectedConnectionLoss()
        _feedback.value = "Queda de conexão simulada aplicada."
    }
}

data class PendingContactVerification(
    val verificationId: String,
    val expiresAtMs: Long,
    val maxAttempts: Int,
)

data class ContactsUiState(
    val contacts: List<EmergencyContact> = emptyList(),
    val isDemoMode: Boolean = false,
    val isRealBackendConfigured: Boolean = false,
    val pendingVerificationByContactId: Map<String, PendingContactVerification> = emptyMap(),
    val isVerificationBusy: Boolean = false,
    val feedbackMessage: String? = null,
)

class ContactsViewModel(
    private val contactRepository: ContactRepository,
    private val runtimeConfig: AppRuntimeConfig,
    private val contactVerificationContract: ContactVerificationContract? = null,
) : ViewModel() {

    private val _feedback = MutableStateFlow<String?>(null)
    private val _pendingVerifications = MutableStateFlow<Map<String, PendingContactVerification>>(emptyMap())
    private val _verificationBusy = MutableStateFlow(false)

    val uiState: StateFlow<ContactsUiState> = combine(
        contactRepository.observeContacts(),
        _pendingVerifications,
        _verificationBusy,
        _feedback,
    ) { contacts, pendingMap, busy, feedback ->
        ContactsUiState(
            contacts = contacts,
            isDemoMode = runtimeConfig.isDemoMode,
            isRealBackendConfigured = runtimeConfig.backendConfigured && !runtimeConfig.isDemoMode,
            pendingVerificationByContactId = pendingMap,
            isVerificationBusy = busy,
            feedbackMessage = feedback,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ContactsUiState(
            isDemoMode = runtimeConfig.isDemoMode,
            isRealBackendConfigured = runtimeConfig.backendConfigured && !runtimeConfig.isDemoMode,
        ),
    )

    fun saveContact(
        name: String,
        phoneE164: String = "",
        optIn: Boolean,
        isPrimary: Boolean,
        existingContactId: String? = null,
        email: String = "",
    ) {
        val cleanName = name.trim()
        val cleanEmail = email.trim().lowercase()
        val cleanPhone = phoneE164.trim()
        if (cleanName.isBlank()) {
            _feedback.value = "Informe o nome da pessoa de confiança."
            return
        }
        if (cleanEmail.isNotEmpty() && !EmergencyContact.isValidEmail(cleanEmail)) {
            _feedback.value = "Informe um e-mail válido para avisos de emergência (exemplo: nome@dominio.com)."
            return
        }
        if (cleanEmail.isEmpty() && cleanPhone.isEmpty()) {
            _feedback.value = "Informe um e-mail válido para receber os avisos de emergência."
            return
        }
        if (cleanPhone.isNotEmpty() && !EmergencyContact.isValidE164(cleanPhone)) {
            _feedback.value = "Telefone opcional deve seguir o padrão +5511999990001."
            return
        }
        val existing = existingContactId?.let { targetId ->
            uiState.value.contacts.firstOrNull { it.contactId == targetId }
        }
        // Segurança: alterar e-mail ou telefone exige nova verificação no servidor
        val channelChanged = existing != null &&
            (existing.email.lowercase() != cleanEmail || existing.phoneE164 != cleanPhone)
        val preservedVerified = existing != null && existing.isVerified && !channelChanged

        viewModelScope.launch {
            val contact = EmergencyContact(
                contactId = existing?.contactId ?: existingContactId
                    ?: "contact-${UUID.randomUUID().toString().take(8)}",
                name = cleanName,
                phoneE164 = cleanPhone,
                isVerified = preservedVerified,
                notificationOptIn = optIn,
                isPrimary = isPrimary,
                email = cleanEmail,
            )
            contactRepository.saveContact(contact)
            if (channelChanged) {
                _pendingVerifications.value -= contact.contactId
            }
            if (!runtimeConfig.isDemoMode && runtimeConfig.backendConfigured) {
                contactVerificationContract?.syncContactToBackend(contact)
            }
            _feedback.value = if (existingContactId != null) {
                if (channelChanged) {
                    "Contato \"$cleanName\" atualizado. Confirme o novo e-mail com o código de verificação."
                } else {
                    "Contato \"$cleanName\" atualizado."
                }
            } else {
                "Contato \"$cleanName\" salvo. Solicite a verificação por e-mail para habilitar avisos."
            }
        }
    }

    fun setPrimary(contactId: String) {
        viewModelScope.launch {
            contactRepository.setPrimaryContact(contactId)
            _feedback.value = "Contato principal atualizado."
        }
    }

    fun removeContact(contactId: String) {
        viewModelScope.launch {
            contactRepository.removeContact(contactId)
            _pendingVerifications.value -= contactId
            _feedback.value = "Contato removido."
        }
    }

    fun requestEmailVerification(contactId: String) {
        if (runtimeConfig.isDemoMode) {
            _feedback.value = "No Modo Demonstração não são enviados códigos reais por e-mail."
            return
        }
        val contact = uiState.value.contacts.firstOrNull { it.contactId == contactId } ?: return
        if (!contact.notificationOptIn) {
            _feedback.value = "Marque primeiro a autorização do contato para receber avisos."
            return
        }
        val verifier = contactVerificationContract
        if (verifier == null || !runtimeConfig.backendConfigured) {
            _feedback.value =
                "Serviço de e-mail ainda não configurado. A verificação será habilitada quando o backend confiável e o envio de e-mail estiverem ativos."
            return
        }

        val targetDestination = contact.primaryChannelAddress.ifBlank { contact.name }
        viewModelScope.launch {
            _verificationBusy.value = true
            try {
                verifier.syncContactToBackend(contact).onFailure { err ->
                    _feedback.value = err.message ?: "Não foi possível sincronizar o contato com o servidor."
                    return@launch
                }
                verifier.requestVerification(contactId).fold(
                    onSuccess = { outcome ->
                        _pendingVerifications.value = _pendingVerifications.value + (
                            contactId to PendingContactVerification(
                                verificationId = outcome.verificationId,
                                expiresAtMs = outcome.expiresAtMs,
                                maxAttempts = outcome.maxAttempts,
                            )
                            )
                        _feedback.value = "Código de 6 dígitos enviado para $targetDestination."
                    },
                    onFailure = { err ->
                        _feedback.value = err.message ?: "Não foi possível enviar o código de verificação."
                    },
                )
            } finally {
                _verificationBusy.value = false
            }
        }
    }

    fun requestPhoneVerification(contactId: String) = requestEmailVerification(contactId)

    fun confirmEmailVerification(contactId: String, rawCode: String) {
        if (runtimeConfig.isDemoMode) return
        val cleanCode = rawCode.trim()
        if (!Regex("^\\d{6}$").matches(cleanCode)) {
            _feedback.value = "Informe os 6 dígitos do código enviado por e-mail."
            return
        }
        val pending = _pendingVerifications.value[contactId]
        if (pending == null) {
            _feedback.value = "Solicite primeiro um código de verificação para este contato."
            return
        }
        val contact = uiState.value.contacts.firstOrNull { it.contactId == contactId } ?: return
        val verifier = contactVerificationContract
        if (verifier == null || !runtimeConfig.backendConfigured) {
            _feedback.value = "Serviço de verificação não configurado."
            return
        }

        viewModelScope.launch {
            _verificationBusy.value = true
            try {
                verifier.confirmVerification(
                    contactId = contactId,
                    verificationId = pending.verificationId,
                    code = cleanCode,
                ).fold(
                    onSuccess = { verified ->
                        if (verified) {
                            contactRepository.saveContact(contact.copy(isVerified = true))
                            _pendingVerifications.value -= contactId
                            _feedback.value = "E-mail de \"${contact.name}\" verificado com sucesso."
                        } else {
                            _feedback.value = "Código incorreto. Confira e tente novamente."
                        }
                    },
                    onFailure = { err ->
                        _feedback.value = err.message ?: "Não foi possível validar o código."
                    },
                )
            } finally {
                _verificationBusy.value = false
            }
        }
    }

    fun confirmPhoneVerification(contactId: String, rawCode: String) = confirmEmailVerification(contactId, rawCode)

    fun testMockGateway() {
        if (!runtimeConfig.allowInteractiveBleSimulator) return
        _feedback.value =
            "Modo Demonstração: canal simulado verificado (nenhuma mensagem real foi enviada)."
    }
}

sealed interface LocationCheckUiState {
    data object Idle : LocationCheckUiState
    data object Checking : LocationCheckUiState
    data class Verified(
        val latitude: Double,
        val longitude: Double,
        val accuracyMeters: Float?,
        val isPrecisePermission: Boolean,
        val capturedAt: Instant,
    ) : LocationCheckUiState

    data class Failed(
        val userMessage: String,
        val needsPermission: Boolean = false,
        val needsLocationSettings: Boolean = false,
    ) : LocationCheckUiState
}

data class EmergencyUiState(
    val snapshot: SosStateSnapshot = SosStateSnapshot(),
    val bleStatus: BleLinkStatus = BleLinkStatus(),
    val locationCapture: SosLocationCaptureSnapshot = SosLocationCaptureSnapshot(),
    val notificationSnapshot: SosNotificationSnapshot = SosNotificationSnapshot(),
    val permissions: PermissionSnapshot = PermissionSnapshot(
        bluetoothConnectRequired = false,
        bluetoothConnectGranted = true,
        postNotificationsRequired = false,
        postNotificationsGranted = true,
    ),
    val connectivity: ConnectivitySnapshot = ConnectivitySnapshot(
        bluetoothSupported = false,
        bluetoothEnabled = false,
        internetAvailable = false,
        locationServicesEnabled = false,
    ),
    val activeTrackingUrl: String? = null,
    val pairedBraceletId: String? = null,
    val pairedBraceletName: String? = null,
    val primaryContactName: String? = null,
    val allowSimulation: Boolean = false,
    val isRealBackendConfigured: Boolean = false,
    val locationCheckState: LocationCheckUiState = LocationCheckUiState.Idle,
    val lastActionFeedback: String? = null,
)

class EmergencyViewModel(
    private val stateMachine: SosStateMachine,
    private val bleLinkContract: BleLinkContract,
    private val locationCoordinator: SosLocationCoordinator,
    private val notificationController: SosNotificationController,
    private val selectableTransport: SelectableBleTransport,
    private val simulator: DemoMockBleSimulator?,
    private val demoLocationProvider: FakePhoneLocationProvider?,
    private val deviceRepository: DeviceRepository,
    private val permissionStatusProvider: PermissionStatusProvider,
    private val connectivityStatusProvider: ConnectivityStatusProvider,
    private val runtimeConfig: AppRuntimeConfig,
    private val realLocationProvider: PhoneLocationProvider? = null,
    contactRepository: ContactRepository? = null,
) : ViewModel() {

    private val _feedback = MutableStateFlow<String?>(null)
    private val _platformRefresh = MutableStateFlow(0)
    private val _locationCheckState = MutableStateFlow<LocationCheckUiState>(LocationCheckUiState.Idle)
    private val primaryContactFlow = contactRepository?.observePrimaryContact() ?: flowOf(null)

    val uiState: StateFlow<EmergencyUiState> = combine(
        combine(
            stateMachine.snapshot,
            bleLinkContract.linkStatus,
            locationCoordinator.captureSnapshot,
            notificationController.snapshot,
        ) { snap, ble, locCap, notif -> EmergencyStreamTuple(snap, ble, locCap, notif) },
        combine(
            deviceRepository.observePrimaryDevice(),
            primaryContactFlow,
        ) { primaryDevice, primaryContact -> primaryDevice to primaryContact },
        _feedback,
        _platformRefresh,
        _locationCheckState,
    ) { (snapshot, ble, locCap, notifSnap), (primaryDevice, primaryContact), feedback, _, locCheck ->
        val activeUrl = if (snapshot.isEmergencyActive) snapshot.activeTrackingUrl else null
        EmergencyUiState(
            snapshot = snapshot,
            bleStatus = ble,
            locationCapture = locCap,
            notificationSnapshot = notifSnap,
            permissions = permissionStatusProvider.currentSnapshot(),
            connectivity = connectivityStatusProvider.currentSnapshot(),
            activeTrackingUrl = activeUrl,
            pairedBraceletId = snapshot.armedDeviceId ?: primaryDevice?.deviceId,
            pairedBraceletName = primaryDevice?.displayName,
            primaryContactName = primaryContact?.name,
            allowSimulation = runtimeConfig.allowInteractiveBleSimulator,
            isRealBackendConfigured = runtimeConfig.backendConfigured,
            locationCheckState = locCheck,
            lastActionFeedback = feedback,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = EmergencyUiState(
            allowSimulation = runtimeConfig.allowInteractiveBleSimulator,
            isRealBackendConfigured = runtimeConfig.backendConfigured,
        ),
    )

    private data class EmergencyStreamTuple(
        val snapshot: SosStateSnapshot,
        val bleStatus: BleLinkStatus,
        val locationCapture: SosLocationCaptureSnapshot,
        val notificationSnapshot: SosNotificationSnapshot,
    )

    fun refreshDiagnostics() {
        locationCoordinator.refreshAvailability()
        _platformRefresh.value += 1
    }

    /**
     * Verificação pontual e controlada da localização verdadeira do smartphone fora de sessões SOS.
     * Não grava no banco de emergências, não inicia coleta contínua e não dispara alertas.
     */
    fun verifyRealPhoneLocation() {
        val snap = stateMachine.snapshot.value
        if (snap.isEmergencyActive) {
            locationCoordinator.refreshAvailability()
            return
        }
        val perms = permissionStatusProvider.currentSnapshot()
        val conn = connectivityStatusProvider.currentSnapshot()
        if (!perms.anyLocationPermissionGranted) {
            _locationCheckState.value = LocationCheckUiState.Failed(
                userMessage = "Permita o acesso à localização do celular para verificar sua posição.",
                needsPermission = true,
            )
            _platformRefresh.value += 1
            return
        }
        if (!conn.locationServicesEnabled) {
            _locationCheckState.value = LocationCheckUiState.Failed(
                userMessage = "Ative a localização do celular nas configurações do aparelho.",
                needsLocationSettings = true,
            )
            _platformRefresh.value += 1
            return
        }
        val provider = realLocationProvider
        if (provider == null) {
            _locationCheckState.value = LocationCheckUiState.Failed(
                userMessage = "Serviço de localização indisponível.",
            )
            return
        }

        _locationCheckState.value = LocationCheckUiState.Checking
        viewModelScope.launch {
            val availability = provider.currentAvailability()
            when (availability) {
                PhoneLocationAvailability.PERMISSION_DENIED -> {
                    _locationCheckState.value = LocationCheckUiState.Failed(
                        userMessage = "Permita o acesso à localização do celular.",
                        needsPermission = true,
                    )
                    _platformRefresh.value += 1
                    return@launch
                }
                PhoneLocationAvailability.PROVIDER_DISABLED -> {
                    _locationCheckState.value = LocationCheckUiState.Failed(
                        userMessage = "Ative a localização do celular.",
                        needsLocationSettings = true,
                    )
                    _platformRefresh.value += 1
                    return@launch
                }
                PhoneLocationAvailability.UNAVAILABLE -> {
                    _locationCheckState.value = LocationCheckUiState.Failed(
                        userMessage = "Serviço de localização indisponível no celular.",
                    )
                    _platformRefresh.value += 1
                    return@launch
                }
                PhoneLocationAvailability.AVAILABLE -> Unit
            }

            val res = provider.requestCurrentLocation()
            _locationCheckState.value = res.fold(
                onSuccess = { sample ->
                    if (sample.isMock && !runtimeConfig.isDemoMode) {
                        LocationCheckUiState.Failed(
                            userMessage = "Localização simulada detectada no sistema. Use a localização real do aparelho.",
                        )
                    } else {
                        LocationCheckUiState.Verified(
                            latitude = sample.latitude,
                            longitude = sample.longitude,
                            accuracyMeters = sample.accuracyMeters,
                            isPrecisePermission = perms.fineLocationGranted,
                            capturedAt = sample.receivedAt,
                        )
                    }
                },
                onFailure = { err ->
                    LocationCheckUiState.Failed(
                        userMessage = err.message ?: "Ainda não foi possível obter sua localização.",
                    )
                },
            )
            _platformRefresh.value += 1
        }
    }

    fun clearLocationCheck() {
        _locationCheckState.value = LocationCheckUiState.Idle
    }

    fun onTrackingLinkCopied() {
        _feedback.value = "Link privado copiado para a área de transferência."
    }

    fun buildEmergencyShareMessage(): String? {
        val currentUi = uiState.value
        val url = currentUi.activeTrackingUrl?.takeIf { it.isNotBlank() } ?: return null
        val braceletLabel = currentUi.pairedBraceletName
            ?: currentUi.pairedBraceletId
            ?: "Pulseira associada"
        return buildString {
            appendLine("EMERGÊNCIA PULSEIRA SOS ATIVA")
            appendLine("Dispositivo: $braceletLabel")
            appendLine("Acompanhe em tempo real a localização do celular associado neste link privado:")
            appendLine(url)
            append("Atenção: o acesso é exclusivo por este link e será revogado assim que o SOS for encerrado.")
        }
    }

    fun triggerSimulatedBleSos() {
        if (!runtimeConfig.allowInteractiveBleSimulator) return
        viewModelScope.launch {
            val sim = simulator
            if (sim == null) {
                _feedback.value = "Simulador indisponível nesta versão do aplicativo."
                return@launch
            }
            val switchRes = selectableTransport.selectSimulatorMode(true)
            if (switchRes.isFailure) {
                _feedback.value = switchRes.exceptionOrNull()?.message
                return@launch
            }
            val primary = deviceRepository.observePrimaryDevice().first()
            val targetId = primary?.deviceId ?: "DEMO-WRIST-001"
            if (primary == null) {
                deviceRepository.saveDevice(
                    PairedDevice(
                        deviceId = targetId,
                        displayName = "Pulseira Simulada (Demo)",
                        bluetoothAddress = null,
                        associationId = "DEMO-ASSOC-$targetId",
                        lastKnownBattery = null,
                        lastPhoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
                        lastPhoneLocationReceivedAt = null,
                        lastSeenAt = Instant.now(),
                        connectionState = ConnectionState.CONNECTED,
                        firmwareVersion = "DEMO-0.4",
                        isPrimary = true,
                        isSimulatedDemo = true,
                    ),
                )
            }
            if (sim.snapshot.value.connectedDeviceId != targetId) {
                sim.connect(targetId)
            }
            val res = sim.emitValidSosEvent(targetId)
            _feedback.value = res.fold(
                onSuccess = {
                    "Emergência simulada iniciada (Modo Demo — sem notificação real aos contatos)."
                },
                onFailure = { it.message },
            )
        }
    }

    fun simulateDemoPhoneLocationSample() {
        if (!runtimeConfig.allowInteractiveBleSimulator) return
        viewModelScope.launch {
            val snap = stateMachine.snapshot.value
            if (!snap.isEmergencyActive || !snap.isSimulatedSession) {
                _feedback.value = "Inicie primeiro uma emergência simulada para gerar uma atualização de posição."
                return@launch
            }
            val fake = demoLocationProvider
            if (fake == null) {
                _feedback.value = "Provedor de simulação indisponível nesta versão."
                return@launch
            }
            fake.emitDemoMockStep()
            _feedback.value = "Nova posição simulada do smartphone registrada para demonstração."
        }
    }

    fun confirmAndCloseSession() {
        viewModelScope.launch {
            val closeRes = locationCoordinator.requestCloseActiveSession()
            if (closeRes.isFailure) {
                _feedback.value = closeRes.exceptionOrNull()?.message
                return@launch
            }
            stateMachine.dispatch(SosAction.ResetAfterTerminalState(rearmMonitoring = true))
            _feedback.value =
                "Sessão encerrada. A localização parou de ser compartilhada."
        }
    }
}

data class HistoryUiState(
    val events: List<SosEvent> = emptyList(),
    val sessions: List<EmergencySession> = emptyList(),
    val pendingOperations: List<PendingOperation> = emptyList(),
    val isRealBackendConfigured: Boolean = false,
)

class HistoryViewModel(
    historyRepository: SosHistoryRepository,
    isRealBackendConfigured: Boolean = false,
) : ViewModel() {
    val uiState: StateFlow<HistoryUiState> = combine(
        historyRepository.observeEvents(),
        historyRepository.observeSessions(),
        historyRepository.observePendingOperations(),
    ) { events, sessions, pending ->
        HistoryUiState(
            events = events,
            sessions = sessions,
            pendingOperations = pending,
            isRealBackendConfigured = isRealBackendConfigured,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = HistoryUiState(isRealBackendConfigured = isRealBackendConfigured),
    )
}

data class SettingsUiState(
    val runtimeConfig: AppRuntimeConfig,
    val permissions: PermissionSnapshot,
    val connectivity: ConnectivitySnapshot,
    val authState: OwnerAuthState = OwnerAuthState(),
    val authBusy: Boolean = false,
    val authFeedback: String? = null,
    val authFeedbackIsError: Boolean = false,
)

class SettingsViewModel(
    private val runtimeConfig: AppRuntimeConfig,
    private val permissionStatusProvider: PermissionStatusProvider,
    private val connectivityStatusProvider: ConnectivityStatusProvider,
    private val ownerAuthRepository: OwnerAuthRepository? = null,
) : ViewModel() {
    private val _uiState = MutableStateFlow(
        SettingsUiState(
            runtimeConfig = runtimeConfig,
            permissions = permissionStatusProvider.currentSnapshot(),
            connectivity = connectivityStatusProvider.currentSnapshot(),
            authState = ownerAuthRepository?.observeAuthState()?.value
                ?: OwnerAuthState(isDemoMode = runtimeConfig.isDemoMode),
        ),
    )
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
        ownerAuthRepository?.let { repo ->
            viewModelScope.launch {
                repo.observeAuthState().collect { auth ->
                    _uiState.value = _uiState.value.copy(authState = auth)
                }
            }
        }
    }

    fun refresh() {
        ownerAuthRepository?.refreshState()
        _uiState.value = _uiState.value.copy(
            runtimeConfig = runtimeConfig,
            permissions = permissionStatusProvider.currentSnapshot(),
            connectivity = connectivityStatusProvider.currentSnapshot(),
            authState = ownerAuthRepository?.observeAuthState()?.value ?: _uiState.value.authState,
        )
    }

    fun signInWithEmail(email: String, password: String) {
        val repo = ownerAuthRepository ?: return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(authBusy = true, authFeedback = null, authFeedbackIsError = false)
            val result = repo.signInWithEmailAndPassword(email, password)
            _uiState.value = result.fold(
                onSuccess = { state ->
                    _uiState.value.copy(
                        authState = state,
                        authBusy = false,
                        authFeedback = "Conta conectada com sucesso.",
                        authFeedbackIsError = false,
                    )
                },
                onFailure = { err ->
                    _uiState.value.copy(
                        authBusy = false,
                        authFeedback = err.message ?: "Não foi possível entrar na conta.",
                        authFeedbackIsError = true,
                    )
                },
            )
        }
    }

    fun createAccountWithEmail(email: String, password: String) {
        val repo = ownerAuthRepository ?: return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(authBusy = true, authFeedback = null, authFeedbackIsError = false)
            val result = repo.createAccountWithEmailAndPassword(email, password)
            _uiState.value = result.fold(
                onSuccess = { state ->
                    _uiState.value.copy(
                        authState = state,
                        authBusy = false,
                        authFeedback = "Conta criada e conectada com sucesso.",
                        authFeedbackIsError = false,
                    )
                },
                onFailure = { err ->
                    _uiState.value.copy(
                        authBusy = false,
                        authFeedback = err.message ?: "Não foi possível criar a conta.",
                        authFeedbackIsError = true,
                    )
                },
            )
        }
    }

    fun signOutOwner() {
        val repo = ownerAuthRepository ?: return
        val result = repo.signOut()
        _uiState.value = result.fold(
            onSuccess = {
                _uiState.value.copy(
                    authState = repo.observeAuthState().value,
                    authFeedback = "Sessão da conta encerrada.",
                    authFeedbackIsError = false,
                )
            },
            onFailure = { err ->
                _uiState.value.copy(
                    authFeedback = err.message ?: "Não foi possível encerrar a sessão.",
                    authFeedbackIsError = true,
                )
            },
        )
    }
}
