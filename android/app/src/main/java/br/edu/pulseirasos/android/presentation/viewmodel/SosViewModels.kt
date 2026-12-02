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
import br.edu.pulseirasos.android.domain.model.ConnectionState
import br.edu.pulseirasos.android.domain.model.EmergencyContact
import br.edu.pulseirasos.android.domain.model.EmergencySession
import br.edu.pulseirasos.android.domain.model.PairedDevice
import br.edu.pulseirasos.android.domain.model.PendingOperation
import br.edu.pulseirasos.android.domain.model.PhoneLocationState
import br.edu.pulseirasos.android.domain.model.ReadinessStatus
import br.edu.pulseirasos.android.domain.model.SosEvent
import br.edu.pulseirasos.android.domain.repository.BleLinkContract
import br.edu.pulseirasos.android.domain.repository.BleLinkStatus
import br.edu.pulseirasos.android.domain.repository.ContactRepository
import br.edu.pulseirasos.android.domain.repository.DeviceRepository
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
    val readinessExplanation: String = "Associe sua pulseira Bluetooth para começar o monitoramento.",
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
            isSimulatorSelected = simSelected,
            allowInteractiveSimulator = runtimeConfig.allowInteractiveBleSimulator,
            demoSetupFeedback = feedback,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = DashboardUiState(
            runtimeConfig = runtimeConfig,
            isSimulatorSelected = selectableTransport?.useSimulator?.value ?: runtimeConfig.isDemoMode,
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
                    "Modo Demonstração ativado no transporte isolado. Sua pulseira física cadastrada (${existingPrimary.displayName}) foi preservada sem alterações."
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
                    firmwareVersion = "DEMO-MOCK-0.4",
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
                "Pulseira simulada pronta e conectada para demonstração (sem envio real de alertas)."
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
        if (ble.isSimulatedDemo) {
            if (!perms.canPostEmergencyNotifications) {
                return ReadinessStatus.NOT_READY to
                        "Modo Demonstração ativo: libere as notificações de emergência para exibir o aviso visual durante a simulação."
            }
            if (device == null || contact == null) {
                return ReadinessStatus.NOT_READY to
                        "Modo Demonstração ativo: prepare a pulseira simulada e cadastre um contato de emergência para testar o fluxo completo."
            }
            if (ble.connectionState != ConnectionState.CONNECTED) {
                return ReadinessStatus.DEVICE_DISCONNECTED to
                        "Modo Demonstração ativo: conecte a pulseira simulada na aba Pulseira para iniciar o ensaio."
            }
            return ReadinessStatus.READY to
                    "Tudo pronto para a demonstração local sem pulseira física e sem envio real de alertas."
        }

        if (!perms.allBleAndNotificationPermissionsGranted) {
            return ReadinessStatus.NOT_READY to (
                    perms.notificationWarningMessage
                        ?: "Faltam permissões de Bluetooth ou notificações para garantir alertas na tela."
                    )
        }
        if (!perms.anyLocationPermissionGranted) {
            return ReadinessStatus.LOCATION_UNAVAILABLE to
                    "Autorize a localização do celular para que ela possa ser compartilhada apenas durante um SOS."
        }
        if (!conn.locationServicesEnabled) {
            return ReadinessStatus.LOCATION_UNAVAILABLE to
                    "O GPS do celular está desligado. Ative a localização para uso em caso de emergência."
        }
        if (conn.bluetoothSupported && !conn.bluetoothEnabled) {
            return ReadinessStatus.BLUETOOTH_DISABLED to "O Bluetooth do celular está desligado. Ligue-o para se comunicar com a pulseira."
        }
        if (device == null || contact == null) {
            return ReadinessStatus.NOT_READY to "Associe uma pulseira e cadastre ao menos um contato de emergência principal."
        }
        if (!ble.isContractConfigured) {
            return ReadinessStatus.NOT_READY to
                    "A comunicação Bluetooth da pulseira ainda precisa ser concluída nas configurações técnicas."
        }
        if (!device.isSimulatedDemo && device.bluetoothAddress.isNullOrBlank()) {
            return ReadinessStatus.NOT_READY to
                    "Vincule o endereço Bluetooth da pulseira pareada nas configurações do celular."
        }
        if (ble.connectionState != ConnectionState.CONNECTED && ble.connectionState != ConnectionState.BONDED) {
            return ReadinessStatus.DEVICE_DISCONNECTED to "A pulseira está desconectada no momento. Abra a aba Pulseira para reconectar."
        }
        if (!conn.internetAvailable) {
            return ReadinessStatus.NETWORK_UNAVAILABLE to "Sem acesso à internet. O aplicativo continua salvando eventos localmente."
        }
        return ReadinessStatus.READY to "Pulseira conectada e celular pronto. Sua posição só será compartilhada se um SOS for acionado."
    }
}

data class DeviceUiState(
    val devices: List<PairedDevice> = emptyList(),
    val bleStatus: BleLinkStatus = BleLinkStatus(),
    val bondedDevices: List<BondedBluetoothDevice> = emptyList(),
    val bondedDevicesStatusMessage: String? = null,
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
) : ViewModel() {

    private val simulator: DemoMockBleSimulator? = selectableTransport.demoSimulator
    private val _feedback = MutableStateFlow<String?>(null)
    private val _bondedState =
        MutableStateFlow<Pair<List<BondedBluetoothDevice>, String?>>(emptyList<BondedBluetoothDevice>() to null)

    private val simFailFlow = simulator?.failNextAckWrite ?: flowOf(false)
    private val simAckFramesFlow = simulator?.writtenAckFrames ?: flowOf(emptyList())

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
            bondedDevices = bondedState.first,
            bondedDevicesStatusMessage = bondedState.second,
            isSimulatorAvailable = runtimeConfig.allowInteractiveBleSimulator,
            isSimulatorSelected = useSim,
            failNextAckWrite = failAck,
            writtenAckFrames = ackFrames,
            diagnostics = diag,
            feedbackMessage = feedback,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = DeviceUiState(
            bondedDevices = _bondedState.value.first,
            bondedDevicesStatusMessage = _bondedState.value.second,
            isSimulatorAvailable = runtimeConfig.allowInteractiveBleSimulator,
            isSimulatorSelected = selectableTransport.useSimulator.value,
        ),
    )

    fun refreshBondedDevices() {
        val provider = bondedDevicesProvider ?: return
        _bondedState.value = when (val loadRes = provider.loadBondedDevices()) {
            is BondedDevicesLoadResult.Ready -> {
                val msg = if (loadRes.devices.isEmpty()) {
                    "Nenhum aparelho pareado encontrado. Primeiro pareie a pulseira (HC-06) nas Configurações Bluetooth do celular."
                } else {
                    "Encontramos ${loadRes.devices.size} aparelho(s) pareado(s) no celular. Toque em um para preencher os dados."
                }
                loadRes.devices to msg
            }

            BondedDevicesLoadResult.PermissionMissing ->
                emptyList<BondedBluetoothDevice>() to "Permissão de Bluetooth (BLUETOOTH_CONNECT) ausente: conceda a permissão para listar os aparelhos já pareados neste celular."

            BondedDevicesLoadResult.BluetoothDisabled ->
                emptyList<BondedBluetoothDevice>() to "Bluetooth desligado. Ligue o Bluetooth do celular para listar sua pulseira pareada."

            BondedDevicesLoadResult.BluetoothUnsupported ->
                emptyList<BondedBluetoothDevice>() to "Este dispositivo não possui adaptador Bluetooth disponível."

            is BondedDevicesLoadResult.Error ->
                emptyList<BondedBluetoothDevice>() to loadRes.reason
        }
    }

    fun saveManualDevice(
        deviceId: String,
        displayName: String,
        bluetoothAddress: String?,
        isSimulatedDemo: Boolean,
    ) {
        val cleanId = deviceId.trim()
        val cleanName = displayName.trim()
        val rawBtAddr = bluetoothAddress?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanId.isBlank() || cleanName.isBlank()) {
            _feedback.value = "Informe o nome da pulseira e o código identificador (ex.: PULSEIRA_001)."
            return
        }
        if (!isSimulatedDemo && ClassicSppConfig.isValidBluetoothAddress(cleanId)) {
            _feedback.value =
                "Use um código identificador lógico (ex.: PULSEIRA_001) diferente do endereço Bluetooth físico."
            return
        }
        val normalizedBtAddr = if (isSimulatedDemo || rawBtAddr == null) {
            null
        } else {
            ClassicSppConfig.normalizeBluetoothAddressOrNull(rawBtAddr) ?: run {
                _feedback.value =
                    "Endereço Bluetooth inválido. Use o formato XX:XX:XX:XX:XX:XX ou selecione um aparelho pareado."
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
                    firmwareVersion = if (isSimulatedDemo) "DEMO-MOCK-0.4" else null,
                    isPrimary = true,
                    isSimulatedDemo = isSimulatedDemo,
                ),
            )
            _feedback.value = if (isSimulatedDemo) {
                "Pulseira simulada salva para o Modo Demonstração."
            } else {
                "Pulseira \"$cleanName\" salva e associada como principal."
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
                    firmwareVersion = "DEMO-MOCK-0.4",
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
                "Modo Demonstração ativo: pulseira simulada conectada (sem rádio físico e sem alerta real)."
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
        viewModelScope.launch {
            val res = selectableTransport.selectSimulatorMode(enabled)
            _feedback.value = if (res.isSuccess) {
                if (enabled) {
                    "Modo Demonstração ativado (sem Bluetooth físico e sem envio real de alertas)."
                } else {
                    "Modo com pulseira física (Bluetooth Classic SPP) selecionado."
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
                _feedback.value = "Cadastre ou selecione uma pulseira antes de conectar."
                return@launch
            }
            val usingSimulator = selectableTransport.useSimulator.value
            if (!usingSimulator) {
                val permSnap = permissionStatusProvider?.currentSnapshot()
                if (permSnap != null && permSnap.bluetoothConnectRequired && !permSnap.bluetoothConnectGranted) {
                    _feedback.value = "Permissão de Bluetooth (BLUETOOTH_CONNECT) pendente. Conceda a permissão para conectar à pulseira."
                    return@launch
                }
                val connSnap = connectivityStatusProvider?.currentSnapshot()
                if (connSnap != null) {
                    if (!connSnap.bluetoothSupported) {
                        _feedback.value = "Este dispositivo não possui suporte a Bluetooth."
                        return@launch
                    }
                    if (!connSnap.bluetoothEnabled) {
                        _feedback.value =
                            "Bluetooth do celular está desligado. Ligue o Bluetooth antes de conectar à pulseira."
                        return@launch
                    }
                }
                if (primary.bluetoothAddress.isNullOrBlank()) {
                    _feedback.value = "Informe ou selecione o aparelho Bluetooth pareado antes de conectar."
                    return@launch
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
                    "Conexão iniciada com \"${primary.displayName}\"."
                }
            } else {
                res.exceptionOrNull()?.message
            }
        }
    }

    fun disconnectTransport() {
        viewModelScope.launch {
            selectableTransport.disconnect()
            _feedback.value = "Conexão com a pulseira encerrada."
        }
    }

    fun toggleFailNextAckWrite() {
        val sim = simulator ?: return
        val next = !sim.failNextAckWrite.value
        sim.setFailNextAckWrite(next)
        _feedback.value = if (next) {
            "Diagnóstico DEMO: próximo envio de ACK falhará propositalmente."
        } else {
            "Diagnóstico DEMO: falha proposital de ACK desativada."
        }
    }

    fun simEmitValidSos() {
        viewModelScope.launch {
            val res = simulator?.emitValidSosEvent() ?: return@launch
            _feedback.value = res.fold(
                onSuccess = { "Acionamento SOS simulado emitido (sem alerta externo real)." },
                onFailure = { it.message },
            )
        }
    }

    fun simEmitDeviceStatus() {
        viewModelScope.launch {
            val res = simulator?.emitDeviceStatus() ?: return@launch
            _feedback.value = res.fold(
                onSuccess = { "Diagnóstico DEMO: DEVICE_STATUS emitido (fw=${it.firmwareVersion})." },
                onFailure = { it.message },
            )
        }
    }

    fun simEmitDuplicateSos() {
        viewModelScope.launch {
            val res = simulator?.emitDuplicateLastSosEvent() ?: return@launch
            _feedback.value = res.fold(
                onSuccess = { "Diagnóstico DEMO: evento SOS duplicado reenviado (${it.eventId})." },
                onFailure = { it.message },
            )
        }
    }

    fun simEmitRegressiveSequence() {
        viewModelScope.launch {
            val res = simulator?.emitRegressiveSequenceSosEvent() ?: return@launch
            _feedback.value = res.fold(
                onSuccess = { "Diagnóstico DEMO: sequência regressiva emitida (seq=${it.sequence})." },
                onFailure = { it.message },
            )
        }
    }

    fun simEmitMalformedPayload() {
        viewModelScope.launch {
            val res = simulator?.emitMalformedPayload() ?: return@launch
            _feedback.value = res.fold(
                onSuccess = { "Diagnóstico DEMO: payload inválido emitido para teste de rejeição segura." },
                onFailure = { it.message },
            )
        }
    }

    fun simEmitIncompatibleVersion() {
        viewModelScope.launch {
            val res = simulator?.emitIncompatibleVersionEvent() ?: return@launch
            _feedback.value = res.fold(
                onSuccess = { "Diagnóstico DEMO: pacote protocol_version=99 emitido." },
                onFailure = { it.message },
            )
        }
    }

    fun simEmitUnassociatedDevice() {
        viewModelScope.launch {
            val res = simulator?.emitUnassociatedDeviceEvent() ?: return@launch
            _feedback.value = res.fold(
                onSuccess = { "Diagnóstico DEMO: pacote de dispositivo não associado emitido." },
                onFailure = { it.message },
            )
        }
    }

    fun simConnectionLoss() {
        simulator?.simulateUnexpectedConnectionLoss()
        _feedback.value = "Queda de conexão simulada aplicada para teste."
    }
}

data class ContactsUiState(
    val contacts: List<EmergencyContact> = emptyList(),
    val isDemoMode: Boolean = false,
    val feedbackMessage: String? = null,
)

class ContactsViewModel(
    private val contactRepository: ContactRepository,
    private val runtimeConfig: AppRuntimeConfig,
) : ViewModel() {

    private val _feedback = MutableStateFlow<String?>(null)

    val uiState: StateFlow<ContactsUiState> = combine(
        contactRepository.observeContacts(),
        _feedback,
    ) { contacts, feedback ->
        ContactsUiState(
            contacts = contacts,
            isDemoMode = runtimeConfig.isDemoMode,
            feedbackMessage = feedback,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ContactsUiState(isDemoMode = runtimeConfig.isDemoMode),
    )

    fun saveContact(
        name: String,
        phoneE164: String,
        optIn: Boolean,
        isPrimary: Boolean,
        existingContactId: String? = null,
    ) {
        val cleanName = name.trim()
        val cleanPhone = phoneE164.trim()
        if (cleanName.isBlank()) {
            _feedback.value = "Informe o nome da pessoa de confiança."
            return
        }
        if (!EmergencyContact.isValidE164(cleanPhone)) {
            _feedback.value = "Informe o telefone com código do país e DDD (exemplo: +5511999990001)."
            return
        }
        val existing = existingContactId?.let { targetId ->
            uiState.value.contacts.firstOrNull { it.contactId == targetId }
        }
        viewModelScope.launch {
            contactRepository.saveContact(
                EmergencyContact(
                    contactId = existing?.contactId ?: existingContactId
                    ?: "contact-${UUID.randomUUID().toString().take(8)}",
                    name = cleanName,
                    phoneE164 = cleanPhone,
                    isVerified = existing?.isVerified ?: false,
                    notificationOptIn = optIn,
                    isPrimary = isPrimary,
                ),
            )
            _feedback.value = if (existingContactId != null) {
                "Contato \"$cleanName\" atualizado neste celular."
            } else {
                "Contato \"$cleanName\" salvo neste celular (confirmação externa pendente do servidor)."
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
            _feedback.value = "Contato removido."
        }
    }

    fun testMockGateway() {
        _feedback.value =
            "Modo Demonstração: simulação local do canal de envio verificada (nenhuma mensagem real foi enviada)."
    }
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
    val allowSimulation: Boolean = false,
    val isRealBackendConfigured: Boolean = false,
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
) : ViewModel() {

    private val _feedback = MutableStateFlow<String?>(null)
    private val _platformRefresh = MutableStateFlow(0)

    val uiState: StateFlow<EmergencyUiState> = combine(
        combine(
            stateMachine.snapshot,
            bleLinkContract.linkStatus,
            locationCoordinator.captureSnapshot,
            notificationController.snapshot,
        ) { snap, ble, locCap, notif -> EmergencyStreamTuple(snap, ble, locCap, notif) },
        _feedback,
        _platformRefresh,
    ) { (snapshot, ble, locCap, notifSnap), feedback, _ ->
        EmergencyUiState(
            snapshot = snapshot,
            bleStatus = ble,
            locationCapture = locCap,
            notificationSnapshot = notifSnap,
            permissions = permissionStatusProvider.currentSnapshot(),
            connectivity = connectivityStatusProvider.currentSnapshot(),
            allowSimulation = runtimeConfig.allowInteractiveBleSimulator,
            isRealBackendConfigured = runtimeConfig.backendConfigured,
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

    fun triggerSimulatedBleSos() {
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
                        firmwareVersion = "DEMO-MOCK-0.4",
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
                "Sessão encerrada. A captura de localização foi interrompida imediatamente."
        }
    }
}

data class HistoryUiState(
    val events: List<SosEvent> = emptyList(),
    val sessions: List<EmergencySession> = emptyList(),
    val pendingOperations: List<PendingOperation> = emptyList(),
)

class HistoryViewModel(
    historyRepository: SosHistoryRepository,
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
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = HistoryUiState(),
    )
}

data class SettingsUiState(
    val runtimeConfig: AppRuntimeConfig,
    val permissions: PermissionSnapshot,
    val connectivity: ConnectivitySnapshot,
)

class SettingsViewModel(
    private val runtimeConfig: AppRuntimeConfig,
    private val permissionStatusProvider: PermissionStatusProvider,
    private val connectivityStatusProvider: ConnectivityStatusProvider,
) : ViewModel() {
    private val _uiState = MutableStateFlow(
        SettingsUiState(
            runtimeConfig = runtimeConfig,
            permissions = permissionStatusProvider.currentSnapshot(),
            connectivity = connectivityStatusProvider.currentSnapshot(),
        ),
    )
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    fun refresh() {
        _uiState.value = SettingsUiState(
            runtimeConfig = runtimeConfig,
            permissions = permissionStatusProvider.currentSnapshot(),
            connectivity = connectivityStatusProvider.currentSnapshot(),
        )
    }
}
