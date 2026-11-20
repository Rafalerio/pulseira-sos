package br.edu.pulseirasos.android.presentation.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import br.edu.pulseirasos.android.domain.model.AlertDeliveryState
import br.edu.pulseirasos.android.domain.model.ConnectionState
import br.edu.pulseirasos.android.domain.model.EmergencyContact
import br.edu.pulseirasos.android.domain.model.EmergencySession
import br.edu.pulseirasos.android.domain.model.GnssFixType
import br.edu.pulseirasos.android.domain.model.GnssSample
import br.edu.pulseirasos.android.domain.model.PairedDevice
import br.edu.pulseirasos.android.domain.model.PendingOperation
import br.edu.pulseirasos.android.domain.model.PendingOperationStatus
import br.edu.pulseirasos.android.domain.model.PendingOperationType
import br.edu.pulseirasos.android.domain.model.ReadinessStatus
import br.edu.pulseirasos.android.domain.model.SosEvent
import br.edu.pulseirasos.android.domain.model.SosEventProcessingState
import br.edu.pulseirasos.android.domain.model.SosState
import br.edu.pulseirasos.android.domain.repository.BackendCreateSessionRequest
import br.edu.pulseirasos.android.domain.repository.BleLinkContract
import br.edu.pulseirasos.android.domain.repository.BleLinkStatus
import br.edu.pulseirasos.android.domain.repository.ContactRepository
import br.edu.pulseirasos.android.domain.repository.DeviceRepository
import br.edu.pulseirasos.android.domain.repository.EmergencyBackendContract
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
    val readinessExplanation: String = "Pulseira física, contrato BLE e backend ainda pendentes.",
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
                "Integração BLE física e backend ainda não implementados (Etapa 02)."
        }
        if (ble.connectionState != ConnectionState.CONNECTED && ble.connectionState != ConnectionState.BONDED) {
            return ReadinessStatus.DEVICE_DISCONNECTED to "Pulseira desconectada."
        }
        if (!conn.internetAvailable) {
            return ReadinessStatus.NETWORK_UNAVAILABLE to "Sem conectividade com a internet."
        }
        return if (device.lastGnssFixState.isValidFix()) {
            ReadinessStatus.READY to "Monitoramento pronto."
        } else {
            ReadinessStatus.READY_GNSS_PENDING to "Monitoramento ativo, aguardando fix GNSS da pulseira."
        }
    }
}

data class DeviceUiState(
    val devices: List<PairedDevice> = emptyList(),
    val bleStatus: BleLinkStatus = BleLinkStatus(),
    val isDemoMode: Boolean = false,
    val feedbackMessage: String? = null,
)

class DeviceViewModel(
    private val deviceRepository: DeviceRepository,
    private val bleLinkContract: BleLinkContract,
    private val runtimeConfig: AppRuntimeConfig,
) : ViewModel() {

    private val _feedback = MutableStateFlow<String?>(null)

    val uiState: StateFlow<DeviceUiState> = combine(
        deviceRepository.observeDevices(),
        bleLinkContract.linkStatus,
        _feedback,
    ) { devices, ble, feedback ->
        DeviceUiState(
            devices = devices,
            bleStatus = ble,
            isDemoMode = runtimeConfig.isDemoMode,
            feedbackMessage = feedback,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = DeviceUiState(isDemoMode = runtimeConfig.isDemoMode),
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
                    lastKnownBattery = if (isSimulatedDemo) 88 else null,
                    lastGnssFixState = if (isSimulatedDemo) GnssFixType.FIX_3D else GnssFixType.UNKNOWN,
                    lastGnssSampleReceivedAt = null,
                    lastSeenAt = now,
                    connectionState = ConnectionState.DISCONNECTED,
                    firmwareVersion = if (isSimulatedDemo) "DEMO-0.1" else null,
                    isPrimary = true,
                    isSimulatedDemo = isSimulatedDemo,
                ),
            )
            _feedback.value = if (isSimulatedDemo) {
                "Pulseira simulada (DEMO) registrada no Room."
            } else {
                "Registro local salvo. Pareamento BLE físico pendente de contrato."
            }
        }
    }

    fun removeDevice(deviceId: String) {
        viewModelScope.launch {
            deviceRepository.removeDevice(deviceId)
            _feedback.value = "Associação local removida."
        }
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
    val isDemoMode: Boolean = false,
    val lastActionFeedback: String? = null,
)

class EmergencyViewModel(
    private val stateMachine: SosStateMachine,
    private val deviceRepository: DeviceRepository,
    private val contactRepository: ContactRepository,
    private val historyRepository: SosHistoryRepository,
    private val backendContract: EmergencyBackendContract,
    private val runtimeConfig: AppRuntimeConfig,
) : ViewModel() {

    private val _feedback = MutableStateFlow<String?>(null)
    private var demoEventSeq: Long = 1L
    private var demoGnssSeq: Long = 1L

    val uiState: StateFlow<EmergencyUiState> = combine(
        stateMachine.snapshot,
        _feedback,
    ) { snapshot, feedback ->
        EmergencyUiState(
            snapshot = snapshot,
            isDemoMode = runtimeConfig.isDemoMode,
            lastActionFeedback = feedback,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = EmergencyUiState(isDemoMode = runtimeConfig.isDemoMode),
    )

    fun simulateDemoSosTrigger(withGnssFix: Boolean) {
        viewModelScope.launch {
            val deviceId = deviceRepository.observePrimaryDevice().first()?.deviceId ?: "DEMO-WRIST-001"
            val contactId = contactRepository.observePrimaryContact().first()?.contactId ?: "demo-contact-1"
            val eventId = "demo-evt-${UUID.randomUUID().toString().take(8)}"
            val now = Instant.now()

            val event = SosEvent(
                eventId = eventId,
                deviceId = deviceId,
                deviceSequence = demoEventSeq++,
                protocolVersion = runtimeConfig.protocolVersion,
                receivedAt = now,
                gnssFixValid = withGnssFix,
                lastLocationSequence = if (withGnssFix) demoGnssSeq else null,
                triggeredAt = now.minusSeconds(1),
                processingState = SosEventProcessingState.TRIGGER_RECEIVED,
                emergencyId = null,
                lastError = null,
                isSimulatedDemo = true,
            )

            when (val triggerResult = stateMachine.dispatch(SosAction.ReceiveSosTrigger(event))) {
                is SosTransitionResult.Applied -> {
                    historyRepository.saveEvent(event.copy(processingState = SosEventProcessingState.LOCAL_EVENT_SAVED))
                    stateMachine.dispatch(SosAction.ConfirmLocalEventSaved(eventId))
                    stateMachine.dispatch(SosAction.RequestRemoteSession(eventId))

                    val backendRes = backendContract.createEmergency(
                        BackendCreateSessionRequest(
                            deviceId = deviceId,
                            eventId = eventId,
                            protocolVersion = runtimeConfig.protocolVersion,
                            deviceSequence = event.deviceSequence,
                            contactId = contactId,
                        ),
                    )
                    if (backendRes.isSuccess) {
                        val resp = backendRes.getOrThrow()
                        stateMachine.dispatch(SosAction.ConfirmSessionCreated(resp.emergencyId, withGnssFix))
                        historyRepository.saveSession(
                            EmergencySession(
                                emergencyId = resp.emergencyId,
                                eventId = eventId,
                                startedAt = now,
                                endedAt = null,
                                sessionState = stateMachine.snapshot.value.state,
                                gnssState = if (withGnssFix) GnssFixType.FIX_3D else GnssFixType.NO_FIX,
                                alertState = resp.alertState,
                                trackingUrl = resp.trackingUrl,
                                lastGnssSequence = null,
                                lastGnssFixState = null,
                                expiresAt = now.plusSeconds(3600),
                                isSimulatedDemo = true,
                            ),
                        )
                        _feedback.value = "DEMO: sessão simulada criada (${resp.emergencyId}) sem envio real."
                    } else {
                        stateMachine.dispatch(SosAction.MarkRetryPending("Backend real não configurado (DEMO/DEBUG)"))
                        historyRepository.enqueuePendingOperation(
                            PendingOperation(
                                operationId = "op-${UUID.randomUUID().toString().take(8)}",
                                operationType = PendingOperationType.CREATE_SESSION,
                                idempotencyKey = eventId,
                                payloadReference = "sosEvents/$eventId",
                                createdAt = now,
                                attemptCount = 1,
                                nextAttemptAt = now.plusSeconds(30),
                                status = PendingOperationStatus.PENDING,
                            ),
                        )
                        _feedback.value = "Evento salvo na outbox local; criação remota pendente de backend."
                    }
                }
                is SosTransitionResult.IdempotentIgnored -> _feedback.value = triggerResult.reason
                is SosTransitionResult.Rejected -> _feedback.value = triggerResult.reason
            }
        }
    }

    fun simulateDemoGnssSample() {
        viewModelScope.launch {
            val snap = stateMachine.snapshot.value
            val deviceId = snap.armedDeviceId ?: "DEMO-WRIST-001"
            val sample = GnssSample(
                deviceId = deviceId,
                sessionEventId = snap.activeEventId,
                latitude = -23.550520 + (demoGnssSeq * 0.0001),
                longitude = -46.633308 + (demoGnssSeq * 0.0001),
                accuracyMeters = 4.5f,
                hdop = 1.1f,
                satellitesUsed = 8,
                fixType = GnssFixType.FIX_3D,
                capturedAtUtc = Instant.now().minusSeconds(1),
                receivedAt = Instant.now(),
                sequence = demoGnssSeq++,
            )
            when (val res = stateMachine.dispatch(SosAction.ReceiveGnssSample(sample))) {
                is SosTransitionResult.Applied -> {
                    _feedback.value = "DEMO: amostra GNSS simulada da pulseira (seq=${sample.sequence})."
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
                stateMachine.dispatch(SosAction.ResetAfterTerminalState(rearmMonitoring = false))
                _feedback.value = "DEMO: sessão simulada encerrada."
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
