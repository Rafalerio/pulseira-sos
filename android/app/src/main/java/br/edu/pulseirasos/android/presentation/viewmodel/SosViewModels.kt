package br.edu.pulseirasos.android.presentation.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import br.edu.pulseirasos.android.core.ble.BleDiagnosticEntry
import br.edu.pulseirasos.android.core.ble.BleSosCoordinator
import br.edu.pulseirasos.android.core.ble.DemoMockBleSimulator
import br.edu.pulseirasos.android.core.ble.SelectableBleTransport
import br.edu.pulseirasos.android.domain.model.ConnectionState
import br.edu.pulseirasos.android.domain.model.EmergencyContact
import br.edu.pulseirasos.android.domain.model.EmergencySession
import br.edu.pulseirasos.android.domain.model.LocationOrigin
import br.edu.pulseirasos.android.domain.model.PairedDevice
import br.edu.pulseirasos.android.domain.model.PendingOperation
import br.edu.pulseirasos.android.domain.model.PhoneLocationSample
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
import br.edu.pulseirasos.android.domain.statemachine.SosTransitionResult
import br.edu.pulseirasos.android.platform.AppRuntimeConfig
import br.edu.pulseirasos.android.platform.ConnectivitySnapshot
import br.edu.pulseirasos.android.platform.ConnectivityStatusProvider
import br.edu.pulseirasos.android.platform.PermissionSnapshot
import br.edu.pulseirasos.android.platform.PermissionStatusProvider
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
    val readinessExplanation: String = "Módulo BLE externo do Arduino Uno R3, UUIDs e backend ainda pendentes.",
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
            if (device == null || contact == null) {
                return ReadinessStatus.NOT_READY to
                    "DEMO / MOCK ativo: cadastre pulseira simulada e contato principal para testar o fluxo."
            }
            if (ble.connectionState != ConnectionState.CONNECTED) {
                return ReadinessStatus.DEVICE_DISCONNECTED to
                    "DEMO / MOCK ativo: conecte o simulador BLE na aba Pulseira (sem rádio físico)."
            }
            return ReadinessStatus.NOT_READY to
                "DEMO / MOCK conectado (não equivale a prontidão física real; alertas reais desativados)."
        }

        if (!perms.allEssentialPermissionsGranted) {
            return ReadinessStatus.NOT_READY to "Permissões de Bluetooth/Notificações pendentes."
        }
        if (conn.bluetoothSupported && !conn.bluetoothEnabled) {
            return ReadinessStatus.BLUETOOTH_DISABLED to "Bluetooth do smartphone está desligado."
        }
        if (device == null || contact == null) {
            return ReadinessStatus.NOT_READY to "Cadastre uma pulseira e um contato principal."
        }
        if (!ble.isContractConfigured) {
            return ReadinessStatus.NOT_READY to
                "Módulo BLE externo do Arduino Uno R3 e UUIDs GATT ainda não configurados (Etapa 03)."
        }
        if (ble.connectionState != ConnectionState.CONNECTED && ble.connectionState != ConnectionState.BONDED) {
            return ReadinessStatus.DEVICE_DISCONNECTED to "Pulseira desconectada."
        }
        if (!conn.internetAvailable) {
            return ReadinessStatus.NETWORK_UNAVAILABLE to "Sem conectividade com a internet."
        }
        return ReadinessStatus.READY to "Monitoramento BLE físico pronto (localização do telefone sob demanda em SOS)."
    }
}

data class DeviceUiState(
    val devices: List<PairedDevice> = emptyList(),
    val bleStatus: BleLinkStatus = BleLinkStatus(),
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
) : ViewModel() {

    private val simulator: DemoMockBleSimulator? = selectableTransport.demoSimulator
    private val _feedback = MutableStateFlow<String?>(null)

    private val simFailFlow = simulator?.failNextAckWrite ?: flowOf(false)
    private val simAckFramesFlow = simulator?.writtenAckFrames ?: flowOf(emptyList())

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
        _feedback,
    ) { (devices, ble, useSim), (failAck, ackFrames, diag), feedback ->
        DeviceUiState(
            devices = devices,
            bleStatus = ble,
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
            isSimulatorAvailable = runtimeConfig.allowInteractiveBleSimulator,
            isSimulatorSelected = selectableTransport.useSimulator.value,
        ),
    )

    fun saveManualDevice(deviceId: String, displayName: String, isSimulatedDemo: Boolean) {
        val cleanId = deviceId.trim()
        val cleanName = displayName.trim()
        if (cleanId.isBlank() || cleanName.isBlank()) {
            _feedback.value = "Informe identificador lógico e nome da pulseira."
            return
        }
        viewModelScope.launch {
            val now = Instant.now()
            deviceRepository.saveDevice(
                PairedDevice(
                    deviceId = cleanId,
                    displayName = cleanName,
                    associationId = if (isSimulatedDemo) "DEMO-ASSOC-$cleanId" else null,
                    lastKnownBattery = null, // Uno R3 de bancada não confirma bateria na lista de componentes
                    lastPhoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
                    lastPhoneLocationReceivedAt = null,
                    lastSeenAt = now,
                    connectionState = ConnectionState.DISCONNECTED,
                    firmwareVersion = if (isSimulatedDemo) "DEMO-UNO-0.3" else null,
                    isPrimary = true,
                    isSimulatedDemo = isSimulatedDemo,
                ),
            )
            _feedback.value = if (isSimulatedDemo) {
                "DEMO / MOCK: pulseira simulada ($cleanId) salva no Room."
            } else {
                "Registro local salvo ($cleanId). Conexão física aguarda módulo BLE externo e UUIDs."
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
                    "Modo BLE GATT físico selecionado (atualmente UNCONFIGURED aguardando UUIDs)."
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
            val res = selectableTransport.connect(primary.deviceId)
            _feedback.value = if (res.isSuccess) {
                if (selectableTransport.useSimulator.value) {
                    "DEMO / MOCK: conectado a ${primary.deviceId}."
                } else {
                    "Solicitação de conexão GATT física iniciada para ${primary.deviceId}."
                }
            } else {
                res.exceptionOrNull()?.message
            }
        }
    }

    fun disconnectTransport() {
        viewModelScope.launch {
            selectableTransport.disconnect()
            _feedback.value = "Transporte BLE desconectado."
        }
    }

    fun toggleFailNextAckWrite() {
        val sim = simulator ?: return
        val next = !sim.failNextAckWrite.value
        sim.setFailNextAckWrite(next)
        _feedback.value = if (next) {
            "DEMO / MOCK: próximo envio de ACK em APP_COMMAND falhará propositalmente."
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
                onSuccess = { "DEMO / MOCK: DEVICE_STATUS emitido (fw=${it.firmwareVersion}, bat=N/D)." },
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
                    isVerified = false, // Verificação exclusiva de backend confiável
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
    val allowSimulation: Boolean = false,
    val lastActionFeedback: String? = null,
)

class EmergencyViewModel(
    private val stateMachine: SosStateMachine,
    private val bleLinkContract: BleLinkContract,
    private val simulator: DemoMockBleSimulator?,
    private val deviceRepository: DeviceRepository,
    private val runtimeConfig: AppRuntimeConfig,
) : ViewModel() {

    private val _feedback = MutableStateFlow<String?>(null)
    private var demoPhoneLocSeq: Long = 1L

    val uiState: StateFlow<EmergencyUiState> = combine(
        stateMachine.snapshot,
        bleLinkContract.linkStatus,
        _feedback,
    ) { snapshot, ble, feedback ->
        EmergencyUiState(
            snapshot = snapshot,
            bleStatus = ble,
            allowSimulation = runtimeConfig.allowInteractiveBleSimulator,
            lastActionFeedback = feedback,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = EmergencyUiState(allowSimulation = runtimeConfig.allowInteractiveBleSimulator),
    )

    fun triggerSimulatedBleSos() {
        viewModelScope.launch {
            val sim = simulator
            if (sim == null) {
                _feedback.value = "Simulador indisponível nesta build."
                return@launch
            }
            val primary = deviceRepository.observePrimaryDevice().first()
            val targetId = primary?.deviceId ?: "DEMO-WRIST-001"
            if (primary == null) {
                deviceRepository.saveDevice(
                    PairedDevice(
                        deviceId = targetId,
                        displayName = "Pulseira Demo Uno R3",
                        associationId = "DEMO-ASSOC-$targetId",
                        lastKnownBattery = null,
                        lastPhoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
                        lastPhoneLocationReceivedAt = null,
                        lastSeenAt = Instant.now(),
                        connectionState = ConnectionState.CONNECTED,
                        firmwareVersion = "DEMO-UNO-0.3",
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
            val now = Instant.now()
            val sample = PhoneLocationSample(
                latitude = -23.550520 + (demoPhoneLocSeq * 0.0001),
                longitude = -46.633308 + (demoPhoneLocSeq * 0.0001),
                accuracyMeters = 8.0f,
                capturedAt = now.minusSeconds(1),
                receivedAt = now,
                provider = "DEMO_MOCK_PHONE_PROVIDER",
                isMock = true,
                origin = LocationOrigin.PHONE,
                sequence = demoPhoneLocSeq++,
                sessionEventId = snap.activeEventId,
            )
            when (
                val res = stateMachine.dispatch(
                    SosAction.ReceivePhoneLocationSample(
                        sample = sample,
                        allowMockInDemo = true,
                    ),
                )
            ) {
                is SosTransitionResult.Applied -> {
                    _feedback.value =
                        "DEMO / MOCK: amostra simulada da posição do SMARTPHONE (seq=${sample.sequence}, origem=PHONE)."
                }
                is SosTransitionResult.IdempotentIgnored -> _feedback.value = res.reason
                is SosTransitionResult.Rejected -> _feedback.value = res.reason
            }
        }
    }

    fun confirmAndCloseSession() {
        viewModelScope.launch {
            val snap = stateMachine.snapshot.value
            val req = stateMachine.dispatch(SosAction.RequestCloseSession)
            if (req is SosTransitionResult.Rejected) {
                _feedback.value = req.reason
                return@launch
            }
            if (snap.isSimulatedSession || runtimeConfig.isDemoMode) {
                stateMachine.dispatch(SosAction.ConfirmSessionClosed)
                stateMachine.dispatch(SosAction.ResetAfterTerminalState(rearmMonitoring = true))
                _feedback.value = "DEMO / MOCK: sessão simulada encerrada e monitoramento rearmado."
            } else {
                _feedback.value = "Encerramento solicitado (CLOSING). Confirmação final depende do backend."
            }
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
