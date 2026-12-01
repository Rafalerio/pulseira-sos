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
    val readinessExplanation: String = "Associe o HC-06 pareado por Bluetooth Classic SPP e conclua o backend quando aplicável.",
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
)

class DashboardViewModel(
    deviceRepository: DeviceRepository,
    contactRepository: ContactRepository,
    private val stateMachine: SosStateMachine,
    private val bleLinkContract: BleLinkContract,
    private val permissionStatusProvider: PermissionStatusProvider,
    private val connectivityStatusProvider: ConnectivityStatusProvider,
    private val runtimeConfig: AppRuntimeConfig,
) : ViewModel() {

    private val _platformRefresh = MutableStateFlow(0)

    val uiState: StateFlow<DashboardUiState> = combine(
        deviceRepository.observePrimaryDevice(),
        contactRepository.observePrimaryContact(),
        stateMachine.snapshot,
        bleLinkContract.linkStatus,
        _platformRefresh,
    ) { device, contact, sos, ble, _ ->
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
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = DashboardUiState(runtimeConfig = runtimeConfig),
    )

    fun refreshPlatformState() {
        _platformRefresh.value += 1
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
                        "DEMO / MOCK ativo: ${perms.notificationWarningMessage ?: "notificações SOS bloqueadas nas configurações."}"
            }
            if (device == null || contact == null) {
                return ReadinessStatus.NOT_READY to
                        "DEMO / MOCK ativo: cadastre pulseira simulada e contato principal para ensaio local."
            }
            if (ble.connectionState != ConnectionState.CONNECTED) {
                return ReadinessStatus.DEVICE_DISCONNECTED to
                        "DEMO / MOCK ativo: conecte o simulador local na aba Pulseira (sem rádio físico)."
            }
            return ReadinessStatus.NOT_READY to
                    "DEMO / MOCK conectado (ensaio local; não equivale a prontidão física real)."
        }

        if (!perms.allBleAndNotificationPermissionsGranted) {
            return ReadinessStatus.NOT_READY to (
                    perms.notificationWarningMessage
                        ?: "Permissões de Bluetooth/Notificações ou canal de emergência pendentes."
                    )
        }
        if (!perms.anyLocationPermissionGranted) {
            return ReadinessStatus.LOCATION_UNAVAILABLE to
                    "Permissão de localização do smartphone pendente para uso durante emergências SOS."
        }
        if (!conn.locationServicesEnabled) {
            return ReadinessStatus.LOCATION_UNAVAILABLE to
                    "Serviço de localização (GPS/Rede) do smartphone está desativado."
        }
        if (conn.bluetoothSupported && !conn.bluetoothEnabled) {
            return ReadinessStatus.BLUETOOTH_DISABLED to "Bluetooth do smartphone está desligado."
        }
        if (device == null || contact == null) {
            return ReadinessStatus.NOT_READY to "Cadastre uma pulseira e um contato principal."
        }
        if (!ble.isContractConfigured) {
            return ReadinessStatus.NOT_READY to
                    "Configuração Bluetooth Classic SPP em estado UNCONFIGURED."
        }
        if (!device.isSimulatedDemo && device.bluetoothAddress.isNullOrBlank()) {
            return ReadinessStatus.NOT_READY to
                    "Associe o endereço MAC Bluetooth (HC-06 pareado) à pulseira cadastrada."
        }
        if (ble.connectionState != ConnectionState.CONNECTED && ble.connectionState != ConnectionState.BONDED) {
            return ReadinessStatus.DEVICE_DISCONNECTED to "Pulseira desconectada (solicite conexão SPP na aba Pulseira)."
        }
        if (!conn.internetAvailable) {
            return ReadinessStatus.NETWORK_UNAVAILABLE to "Sem conectividade com a internet."
        }
        return ReadinessStatus.READY to "Monitoramento Bluetooth SPP pronto (localização do smartphone ativada somente em SOS)."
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
    private val _bondedState = MutableStateFlow<Pair<List<BondedBluetoothDevice>, String?>>(emptyList<BondedBluetoothDevice>() to null)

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
                    "Nenhum dispositivo Bluetooth pareado encontrado. Pareie o HC-06 primeiro nas Configurações do Android."
                } else {
                    "Dispositivos já pareados no Android (${loadRes.devices.size}): toque para preencher o endereço MAC."
                }
                loadRes.devices to msg
            }
            BondedDevicesLoadResult.PermissionMissing ->
                emptyList<BondedBluetoothDevice>() to "Permissão BLUETOOTH_CONNECT ausente: conceda a permissão para listar o HC-06 pareado."
            BondedDevicesLoadResult.BluetoothDisabled ->
                emptyList<BondedBluetoothDevice>() to "Bluetooth do smartphone desligado. Ligue o Bluetooth para listar dispositivos pareados."
            BondedDevicesLoadResult.BluetoothUnsupported ->
                emptyList<BondedBluetoothDevice>() to "Adaptador Bluetooth indisponível neste dispositivo."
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
            _feedback.value = "Informe o deviceId lógico e o nome da pulseira."
            return
        }
        if (!isSimulatedDemo && ClassicSppConfig.isValidBluetoothAddress(cleanId)) {
            _feedback.value = "Use um identificador lógico em deviceId (ex.: PULSEIRA_001), não o endereço MAC físico."
            return
        }
        val normalizedBtAddr = if (isSimulatedDemo || rawBtAddr == null) {
            null
        } else {
            ClassicSppConfig.normalizeBluetoothAddressOrNull(rawBtAddr) ?: run {
                _feedback.value = "Endereço Bluetooth inválido. Use o formato XX:XX:XX:XX:XX:XX ou selecione um HC-06 pareado."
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
                "DEMO / MOCK: pulseira simulada ($cleanId) salva sem bluetoothAddress físico."
            } else {
                "Pulseira salva (deviceId=$cleanId, bluetoothAddress=${normalizedBtAddr ?: "UNCONFIGURED"})."
            }
        }
    }

    fun removeDevice(deviceId: String) {
        viewModelScope.launch {
            selectableTransport.disconnect()
            deviceRepository.removeDevice(deviceId)
            _feedback.value = "Associação local removida."
        }
    }

    fun selectSimulatorMode(enabled: Boolean) {
        viewModelScope.launch {
            val res = selectableTransport.selectSimulatorMode(enabled)
            _feedback.value = if (res.isSuccess) {
                if (enabled) {
                    "Modo DEMO / MOCK ativado explicitamente (nenhum Bluetooth físico ou alerta real)."
                } else {
                    "Modo físico Bluetooth Classic SPP (HC-06) selecionado."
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
                _feedback.value = "Cadastre primeiro uma pulseira principal no Room antes de conectar."
                return@launch
            }
            val usingSimulator = selectableTransport.useSimulator.value
            if (!usingSimulator) {
                val permSnap = permissionStatusProvider?.currentSnapshot()
                if (permSnap != null && permSnap.bluetoothConnectRequired && !permSnap.bluetoothConnectGranted) {
                    _feedback.value = "Permissão BLUETOOTH_CONNECT ausente. Conceda a permissão para conectar via SPP."
                    return@launch
                }
                val connSnap = connectivityStatusProvider?.currentSnapshot()
                if (connSnap != null) {
                    if (!connSnap.bluetoothSupported) {
                        _feedback.value = "Bluetooth indisponível neste dispositivo."
                        return@launch
                    }
                    if (!connSnap.bluetoothEnabled) {
                        _feedback.value = "Bluetooth do smartphone desligado. Ative o Bluetooth antes de conectar ao HC-06."
                        return@launch
                    }
                }
                if (primary.bluetoothAddress.isNullOrBlank()) {
                    _feedback.value = "Associe o endereço MAC de um HC-06 previamente pareado antes de iniciar a conexão SPP."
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
                    "DEMO / MOCK: conectado ao deviceId lógico ${primary.deviceId}."
                } else {
                    "Conexão Bluetooth Classic SPP ativa para ${primary.deviceId} (${primary.bluetoothAddress})."
                }
            } else {
                res.exceptionOrNull()?.message
            }
        }
    }

    fun disconnectTransport() {
        viewModelScope.launch {
            selectableTransport.disconnect()
            _feedback.value = "Transporte Bluetooth desconectado."
        }
    }

    fun toggleFailNextAckWrite() {
        val sim = simulator ?: return
        val next = !sim.failNextAckWrite.value
        sim.setFailNextAckWrite(next)
        _feedback.value = if (next) {
            "DEMO / MOCK: próximo envio de ACK falhará propositalmente."
        } else {
            "DEMO / MOCK: falha proposital de ACK desativada."
        }
    }

    fun simEmitValidSos() {
        viewModelScope.launch {
            val res = simulator?.emitValidSosEvent() ?: return@launch
            _feedback.value = res.fold(
                onSuccess = { "DEMO / MOCK: SOS_EVENT emitido (${it.eventId}, seq=${it.sequence})." },
                onFailure = { it.message },
            )
        }
    }

    fun simEmitDeviceStatus() {
        viewModelScope.launch {
            val res = simulator?.emitDeviceStatus() ?: return@launch
            _feedback.value = res.fold(
                onSuccess = { "DEMO / MOCK: DEVICE_STATUS emitido (fw=${it.firmwareVersion})." },
                onFailure = { it.message },
            )
        }
    }

    fun simEmitDuplicateSos() {
        viewModelScope.launch {
            val res = simulator?.emitDuplicateLastSosEvent() ?: return@launch
            _feedback.value = res.fold(
                onSuccess = { "DEMO / MOCK: SOS_EVENT duplicado reenviado (${it.eventId})." },
                onFailure = { it.message },
            )
        }
    }

    fun simEmitRegressiveSequence() {
        viewModelScope.launch {
            val res = simulator?.emitRegressiveSequenceSosEvent() ?: return@launch
            _feedback.value = res.fold(
                onSuccess = { "DEMO / MOCK: SOS_EVENT com sequência regressiva emitido (seq=${it.sequence})." },
                onFailure = { it.message },
            )
        }
    }

    fun simEmitMalformedPayload() {
        viewModelScope.launch {
            val res = simulator?.emitMalformedPayload() ?: return@launch
            _feedback.value = res.fold(
                onSuccess = { "DEMO / MOCK: payload malformado emitido para teste de rejeição segura." },
                onFailure = { it.message },
            )
        }
    }

    fun simEmitIncompatibleVersion() {
        viewModelScope.launch {
            val res = simulator?.emitIncompatibleVersionEvent() ?: return@launch
            _feedback.value = res.fold(
                onSuccess = { "DEMO / MOCK: pacote com protocol_version=99 emitido." },
                onFailure = { it.message },
            )
        }
    }

    fun simEmitUnassociatedDevice() {
        viewModelScope.launch {
            val res = simulator?.emitUnassociatedDeviceEvent() ?: return@launch
            _feedback.value = res.fold(
                onSuccess = { "DEMO / MOCK: pacote de dispositivo não associado emitido." },
                onFailure = { it.message },
            )
        }
    }

    fun simConnectionLoss() {
        simulator?.simulateUnexpectedConnectionLoss()
        _feedback.value = "DEMO / MOCK: perda inesperada de conexão BLE simulada."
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

    fun saveContact(name: String, phoneE164: String, optIn: Boolean, isPrimary: Boolean) {
        val cleanName = name.trim()
        val cleanPhone = phoneE164.trim()
        if (cleanName.isBlank()) {
            _feedback.value = "Informe o nome do contato."
            return
        }
        if (!EmergencyContact.isValidE164(cleanPhone)) {
            _feedback.value = "Telefone deve seguir formato E.164 (ex.: +5511999990001)."
            return
        }
        viewModelScope.launch {
            contactRepository.saveContact(
                EmergencyContact(
                    contactId = "contact-${UUID.randomUUID().toString().take(8)}",
                    name = cleanName,
                    phoneE164 = cleanPhone,
                    isVerified = false,
                    notificationOptIn = optIn,
                    isPrimary = isPrimary,
                ),
            )
            _feedback.value = "Contato salvo no Room (verificação pendente de backend)."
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
            "DEMO / MOCK: teste simulado de canal sem envio real de WhatsApp (gateway real não configurado)."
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
            lastActionFeedback = feedback,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = EmergencyUiState(allowSimulation = runtimeConfig.allowInteractiveBleSimulator),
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
                _feedback.value = "Simulador indisponível nesta build."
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
                        displayName = "Pulseira Demo (MOCK)",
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
                    "DEMO / MOCK: SOS_EVENT enviado pelo simulador BLE (${it.eventId}, seq=${it.sequence}) sem alerta real."
                },
                onFailure = { it.message },
            )
        }
    }

    fun simulateDemoPhoneLocationSample() {
        viewModelScope.launch {
            val snap = stateMachine.snapshot.value
            if (!snap.isEmergencyActive || !snap.isSimulatedSession) {
                _feedback.value = "Inicie primeiro uma sessão SOS simulada (DEMO / MOCK) para emitir posição simulada."
                return@launch
            }
            val fake = demoLocationProvider
            if (fake == null) {
                _feedback.value = "Provedor DEMO/MOCK indisponível nesta build."
                return@launch
            }
            fake.emitDemoMockStep()
            _feedback.value = "DEMO / MOCK: amostra simulada da posição do SMARTPHONE emitida (isMock=true)."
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
                "Sessão SOS encerrada: captura de localização interrompida, link público revogado e retenção fixa de 96h aplicada."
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
