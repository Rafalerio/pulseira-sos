package br.edu.pulseirasos.android.core.ble

import br.edu.pulseirasos.android.domain.model.ConnectionState
import br.edu.pulseirasos.android.domain.model.EmergencySession
import br.edu.pulseirasos.android.domain.model.PendingOperation
import br.edu.pulseirasos.android.domain.model.PendingOperationStatus
import br.edu.pulseirasos.android.domain.model.PendingOperationType
import br.edu.pulseirasos.android.domain.model.PhoneLocationState
import br.edu.pulseirasos.android.domain.model.SosEvent
import br.edu.pulseirasos.android.domain.model.SosEventProcessingState
import br.edu.pulseirasos.android.domain.repository.BackendCreateSessionRequest
import br.edu.pulseirasos.android.domain.repository.BleLinkContract
import br.edu.pulseirasos.android.domain.repository.BleLinkStatus
import br.edu.pulseirasos.android.domain.repository.ContactRepository
import br.edu.pulseirasos.android.domain.repository.DeviceRepository
import br.edu.pulseirasos.android.domain.repository.EmergencyBackendContract
import br.edu.pulseirasos.android.domain.repository.SosHistoryRepository
import br.edu.pulseirasos.android.domain.statemachine.SosAction
import br.edu.pulseirasos.android.domain.statemachine.SosStateMachine
import br.edu.pulseirasos.android.domain.statemachine.SosTransitionResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class BleDiagnosticCategory {
    TRANSPORT,
    CODEC_REJECTED,
    VALIDATION_REJECTED,
    EVENT_PERSISTED,
    ACK_CONFIRMED,
    DUPLICATE_ACK_SENT,
    ACK_WRITE_FAILED,
    DEVICE_STATUS_UPDATED,
    SESSION_WORKFLOW,
}

/**
 * Registro diagnóstico sanitizado para auditoria BLE local (`v1.2 §12.1 SEG08/SEG10`).
 * Nunca contém coordenadas geográficas, tokens ou números de telefone.
 */
data class BleDiagnosticEntry(
    val timestamp: Instant,
    val category: BleDiagnosticCategory,
    val message: String,
    val isSimulatedDemo: Boolean,
)

/**
 * Coordenador de domínio/dados que conecta `BleTransport`, `BlePacketCodec`, `BlePacketValidator`,
 * persistência Room e `SosStateMachine` (`Docs/Pulseira_SOS_Android_v1.2.md` §3.6, §7.2, §7.4, §13).
 *
 * GARANTIAS CRÍTICAS:
 * 1. Persistência local no Room (`LOCAL_EVENT_SAVED`) ocorre ESTRITAMENTE ANTES do envio do ACK BLE.
 * 2. Repetição do mesmo `eventId` NÃO cria segunda sessão SOS e reenvia ACK idempotente (`DUPLICATE_PERSISTED`).
 * 3. Falha ao gravar o ACK preserva o evento local já persistido e registra operação pendente na outbox.
 */
class BleSosCoordinator(
    private val transport: BleTransport,
    private val codec: BlePacketCodec,
    private val validator: BlePacketValidator,
    private val deviceRepository: DeviceRepository,
    private val contactRepository: ContactRepository,
    private val historyRepository: SosHistoryRepository,
    private val backendContract: EmergencyBackendContract,
    private val stateMachine: SosStateMachine,
    private val scope: CoroutineScope,
    private val clock: () -> Instant = { Instant.now() },
) : BleLinkContract {

    private val lastAcceptedSequenceByDevice = ConcurrentHashMap<String, Long>()

    private val _linkStatus = MutableStateFlow(transport.snapshot.value.toBleLinkStatus())
    override val linkStatus: StateFlow<BleLinkStatus> = _linkStatus.asStateFlow()

    private val _diagnosticLog = MutableStateFlow<List<BleDiagnosticEntry>>(emptyList())
    val diagnosticLog: StateFlow<List<BleDiagnosticEntry>> = _diagnosticLog.asStateFlow()

    private var collectionJob: Job? = null

    fun start() {
        if (collectionJob != null) return
        collectionJob = scope.launch {
            // Hidrata eventIds já processados no Room para preservar deduplicação entre reinícios
            val existingEvents = runCatching { historyRepository.observeEvents().first() }.getOrDefault(emptyList())
            if (existingEvents.isNotEmpty()) {
                stateMachine.dispatch(
                    SosAction.HydrateProcessedEventIds(existingEvents.map { it.eventId }.toSet()),
                )
            }

            launch {
                val snapFlow = (transport as? SelectableBleTransport)?.combinedSnapshotFlow ?: transport.snapshot
                snapFlow.collect { snap ->
                    _linkStatus.value = snap.toBleLinkStatus()
                    syncPrimaryDeviceConnectionState(snap)
                }
            }

            launch {
                transport.inboundNotifications.collect { inbound ->
                    processInboundNotification(inbound)
                }
            }
        }
    }

    /**
     * Exposto para processamento determinístico direto em testes ou reprocessamento controlado.
     */
    suspend fun processInboundNotification(inbound: BleInboundNotification) {
        when (val decoded = codec.decodeNotification(inbound.role, inbound.rawPayload)) {
            is BleDecodeResult.Rejected -> {
                appendDiagnostic(
                    category = BleDiagnosticCategory.CODEC_REJECTED,
                    message = "${decoded.error}: ${decoded.sanitizedReason}",
                    isDemo = inbound.isSimulatedDemo,
                )
            }
            is BleDecodeResult.SosEventDecoded -> {
                handleDecodedSosEvent(decoded.payload, inbound.receivedAt, inbound.isSimulatedDemo)
            }
            is BleDecodeResult.DeviceStatusDecoded -> {
                handleDecodedDeviceStatus(decoded.payload, inbound.receivedAt, inbound.isSimulatedDemo)
            }
        }
    }

    override suspend fun sendAck(eventId: String): Result<Unit> {
        val existing = historyRepository.getEventById(eventId)
            ?: return Result.failure(IllegalStateException("Proibido enviar ACK BLE para evento não persistido no Room ($eventId)"))
        val ackBytes = codec.encodeAck(
            BleAckCommand(
                protocolVersion = existing.protocolVersion,
                eventId = eventId,
                status = BleAckStatus.LOCAL_PERSISTED,
            ),
        ).getOrElse { return Result.failure(it) }
        return transport.writeAppCommand(ackBytes, correlatedEventId = eventId)
    }

    private suspend fun handleDecodedSosEvent(
        payload: BleSosEventPayload,
        receivedAt: Instant,
        isSimulatedDemo: Boolean,
    ) {
        val primaryDevice = deviceRepository.observePrimaryDevice().first()
        val persistedExisting = historyRepository.getEventById(payload.eventId)
        val alreadyPersisted = persistedExisting != null ||
            payload.eventId in stateMachine.snapshot.value.processedEventIds

        val persistedMaxSeq = historyRepository.getLastDeviceSequence(payload.deviceId)
        val inMemorySeq = lastAcceptedSequenceByDevice[payload.deviceId]
        val baselineSequence = when {
            persistedMaxSeq != null && inMemorySeq != null -> maxOf(persistedMaxSeq, inMemorySeq)
            else -> persistedMaxSeq ?: inMemorySeq
        }

        when (
            val outcome = validator.validateSosEvent(
                payload = payload,
                associatedDeviceId = primaryDevice?.deviceId,
                isAlreadyPersistedEvent = alreadyPersisted,
                lastAcceptedSequenceForDevice = baselineSequence,
            )
        ) {
            is SosPacketValidationOutcome.Rejected -> {
                appendDiagnostic(
                    category = BleDiagnosticCategory.VALIDATION_REJECTED,
                    message = "${outcome.error}: ${outcome.sanitizedReason}",
                    isDemo = isSimulatedDemo,
                )
            }

            is SosPacketValidationOutcome.DuplicateEvent -> {
                // Idempotência: NÃO cria nova sessão, apenas reenvia ACK correlacionado ao mesmo event_id
                val ackResult = writeAckInternal(
                    eventId = payload.eventId,
                    protocolVersion = payload.protocolVersion,
                    status = BleAckStatus.DUPLICATE_PERSISTED,
                )
                if (ackResult.isSuccess) {
                    appendDiagnostic(
                        category = BleDiagnosticCategory.DUPLICATE_ACK_SENT,
                        message = "Evento duplicado (${payload.eventId}) ignorado com ACK idempotente",
                        isDemo = isSimulatedDemo,
                    )
                } else {
                    appendDiagnostic(
                        category = BleDiagnosticCategory.ACK_WRITE_FAILED,
                        message = "Falha ao reenviar ACK idempotente para ${payload.eventId}",
                        isDemo = isSimulatedDemo,
                    )
                }
            }

            is SosPacketValidationOutcome.ValidNewEvent -> {
                val initialEvent = SosEvent(
                    eventId = payload.eventId,
                    deviceId = payload.deviceId,
                    deviceSequence = payload.sequence,
                    protocolVersion = payload.protocolVersion,
                    receivedAt = receivedAt,
                    locationAvailable = null, // Pulseira não tem GPS; localização virá do smartphone na Etapa 04
                    lastLocationSequence = null,
                    triggeredAt = null, // Uno R3 não possui relógio UTC confiável
                    processingState = SosEventProcessingState.TRIGGER_RECEIVED,
                    emergencyId = null,
                    lastError = null,
                    isSimulatedDemo = isSimulatedDemo,
                )

                when (val smRes = stateMachine.dispatch(SosAction.ReceiveSosTrigger(initialEvent))) {
                    is SosTransitionResult.Rejected -> {
                        appendDiagnostic(
                            category = BleDiagnosticCategory.VALIDATION_REJECTED,
                            message = "Máquina SOS recusou acionamento: ${smRes.reason}",
                            isDemo = isSimulatedDemo,
                        )
                    }

                    is SosTransitionResult.IdempotentIgnored -> {
                        writeAckInternal(payload.eventId, payload.protocolVersion, BleAckStatus.DUPLICATE_PERSISTED)
                        appendDiagnostic(
                            category = BleDiagnosticCategory.DUPLICATE_ACK_SENT,
                            message = smRes.reason,
                            isDemo = isSimulatedDemo,
                        )
                    }

                    is SosTransitionResult.Applied -> {
                        // PASSO 1 OBRIGATÓRIO: Persistir no Room ANTES de enviar ACK à pulseira (v1.2 §3.6, §7.2)
                        val savedEvent = initialEvent.copy(processingState = SosEventProcessingState.LOCAL_EVENT_SAVED)
                        historyRepository.saveEvent(savedEvent)
                        lastAcceptedSequenceByDevice[payload.deviceId] = payload.sequence

                        // PASSO 2: Confirmar persistência local na máquina de estados (LOCAL_PERSISTED)
                        stateMachine.dispatch(SosAction.ConfirmLocalEventSaved(payload.eventId))
                        appendDiagnostic(
                            category = BleDiagnosticCategory.EVENT_PERSISTED,
                            message = "Evento ${payload.eventId} (seq=${payload.sequence}) salvo no Room (LOCAL_PERSISTED)",
                            isDemo = isSimulatedDemo,
                        )

                        // PASSO 3: Enviar ACK correlacionado SOMENTE após a persistência local concluir
                        val ackRes = writeAckInternal(
                            eventId = payload.eventId,
                            protocolVersion = payload.protocolVersion,
                            status = BleAckStatus.LOCAL_PERSISTED,
                        )
                        if (ackRes.isSuccess) {
                            appendDiagnostic(
                                category = BleDiagnosticCategory.ACK_CONFIRMED,
                                message = "ACK(LOCAL_PERSISTED) enviado para ${payload.eventId}",
                                isDemo = isSimulatedDemo,
                            )
                        } else {
                            val ackErr = "Falha ao transmitir ACK BLE; evento local preservado"
                            historyRepository.saveEvent(savedEvent.copy(lastError = ackErr))
                            historyRepository.enqueuePendingOperation(
                                PendingOperation(
                                    operationId = "ack-${payload.eventId}",
                                    operationType = PendingOperationType.SEND_BLE_ACK,
                                    idempotencyKey = "ack:${payload.eventId}",
                                    payloadReference = "sosEvents/${payload.eventId}",
                                    createdAt = receivedAt,
                                    attemptCount = 1,
                                    nextAttemptAt = receivedAt.plusSeconds(5),
                                    status = PendingOperationStatus.PENDING,
                                ),
                            )
                            appendDiagnostic(
                                category = BleDiagnosticCategory.ACK_WRITE_FAILED,
                                message = "$ackErr (${payload.eventId})",
                                isDemo = isSimulatedDemo,
                            )
                        }

                        // PASSO 4: Iniciar fluxo de sessão sem bloquear por localização (v1.2 §7.2–7.3)
                        initiateEmergencySessionFlow(savedEvent, receivedAt)
                    }
                }
            }
        }
    }

    private suspend fun initiateEmergencySessionFlow(savedEvent: SosEvent, now: Instant) {
        val contactId = contactRepository.observePrimaryContact().first()?.contactId ?: "unconfigured-contact"
        stateMachine.dispatch(SosAction.RequestRemoteSession(savedEvent.eventId))

        if (savedEvent.isSimulatedDemo && !backendContract.isRealBackendConfigured) {
            // Em simulação DEMO/MOCK explícita, cria sessão local simulada sem chamada externa real
            val demoEmergencyId = "demo-session-${savedEvent.eventId}"
            stateMachine.dispatch(
                SosAction.ConfirmSessionCreated(
                    emergencyId = demoEmergencyId,
                    hasPhoneLocation = false,
                ),
            )
            historyRepository.saveEvent(
                savedEvent.copy(
                    processingState = SosEventProcessingState.SESSION_CREATED,
                    emergencyId = demoEmergencyId,
                ),
            )
            historyRepository.saveSession(
                EmergencySession(
                    emergencyId = demoEmergencyId,
                    eventId = savedEvent.eventId,
                    startedAt = now,
                    endedAt = null,
                    sessionState = stateMachine.snapshot.value.state,
                    phoneLocationState = PhoneLocationState.WAITING_PROVIDER,
                    alertState = stateMachine.snapshot.value.alertDeliveryState,
                    trackingUrl = null,
                    lastLocationSequence = null,
                    lastPhoneLocationState = PhoneLocationState.WAITING_PROVIDER,
                    expiresAt = now.plusSeconds(3600),
                    isSimulatedDemo = true,
                ),
            )
            appendDiagnostic(
                category = BleDiagnosticCategory.SESSION_WORKFLOW,
                message = "DEMO / MOCK: sessão local simulada ($demoEmergencyId) em WAITING_LOCATION (sem envio real)",
                isDemo = true,
            )
            return
        }

        val backendRes = backendContract.createEmergency(
            BackendCreateSessionRequest(
                deviceId = savedEvent.deviceId,
                eventId = savedEvent.eventId,
                protocolVersion = savedEvent.protocolVersion,
                deviceSequence = savedEvent.deviceSequence,
                contactId = contactId,
            ),
        )
        if (backendRes.isSuccess) {
            val resp = backendRes.getOrThrow()
            stateMachine.dispatch(
                SosAction.ConfirmSessionCreated(
                    emergencyId = resp.emergencyId,
                    hasPhoneLocation = false,
                ),
            )
            historyRepository.saveEvent(
                savedEvent.copy(
                    processingState = SosEventProcessingState.SESSION_CREATED,
                    emergencyId = resp.emergencyId,
                ),
            )
            historyRepository.saveSession(
                EmergencySession(
                    emergencyId = resp.emergencyId,
                    eventId = savedEvent.eventId,
                    startedAt = now,
                    endedAt = null,
                    sessionState = stateMachine.snapshot.value.state,
                    phoneLocationState = PhoneLocationState.WAITING_PROVIDER,
                    alertState = resp.alertState,
                    trackingUrl = resp.trackingUrl,
                    lastLocationSequence = null,
                    lastPhoneLocationState = PhoneLocationState.WAITING_PROVIDER,
                    expiresAt = now.plusSeconds(3600),
                    isSimulatedDemo = resp.isSimulatedDemo,
                ),
            )
            appendDiagnostic(
                category = BleDiagnosticCategory.SESSION_WORKFLOW,
                message = "Sessão ${resp.emergencyId} registrada em WAITING_LOCATION",
                isDemo = resp.isSimulatedDemo,
            )
        } else {
            stateMachine.dispatch(
                SosAction.MarkRetryPending("Backend remoto ainda não integrado nesta etapa; evento retido na outbox"),
            )
            historyRepository.enqueuePendingOperation(
                PendingOperation(
                    operationId = "op-${UUID.randomUUID().toString().take(8)}",
                    operationType = PendingOperationType.CREATE_SESSION,
                    idempotencyKey = savedEvent.eventId,
                    payloadReference = "sosEvents/${savedEvent.eventId}",
                    createdAt = now,
                    attemptCount = 1,
                    nextAttemptAt = now.plusSeconds(30),
                    status = PendingOperationStatus.PENDING,
                ),
            )
            appendDiagnostic(
                category = BleDiagnosticCategory.SESSION_WORKFLOW,
                message = "Backend não configurado; operação CREATE_SESSION enfileirada na outbox (${savedEvent.eventId})",
                isDemo = savedEvent.isSimulatedDemo,
            )
        }
    }

    private suspend fun handleDecodedDeviceStatus(
        payload: BleDeviceStatusPayload,
        receivedAt: Instant,
        isSimulatedDemo: Boolean,
    ) {
        val primaryDevice = deviceRepository.observePrimaryDevice().first()
        when (val outcome = validator.validateDeviceStatus(payload, primaryDevice?.deviceId)) {
            is DeviceStatusValidationOutcome.Rejected -> {
                appendDiagnostic(
                    category = BleDiagnosticCategory.VALIDATION_REJECTED,
                    message = "${outcome.error}: ${outcome.sanitizedReason}",
                    isDemo = isSimulatedDemo,
                )
            }
            is DeviceStatusValidationOutcome.ValidStatus -> {
                if (primaryDevice != null) {
                    deviceRepository.saveDevice(
                        primaryDevice.copy(
                            lastKnownBattery = payload.batteryPercentage ?: primaryDevice.lastKnownBattery,
                            firmwareVersion = payload.firmwareVersion ?: primaryDevice.firmwareVersion,
                            lastSeenAt = receivedAt,
                            connectionState = ConnectionState.CONNECTED,
                        ),
                    )
                }
                val batInfo = payload.batteryPercentage?.let { "$it%" } ?: "N/D"
                appendDiagnostic(
                    category = BleDiagnosticCategory.DEVICE_STATUS_UPDATED,
                    message = "DEVICE_STATUS aceito (${payload.operationalState}, fw=${payload.firmwareVersion ?: "N/D"}, bat=$batInfo)",
                    isDemo = isSimulatedDemo,
                )
            }
        }
    }

    private suspend fun syncPrimaryDeviceConnectionState(snap: BleTransportSnapshot) {
        val primary = deviceRepository.observePrimaryDevice().first() ?: return
        val desiredConn = if (snap.connectedDeviceId == primary.deviceId) {
            snap.toConnectionState()
        } else if (snap.phase == BleConnectionPhase.DISCONNECTED || snap.phase == BleConnectionPhase.ERROR) {
            ConnectionState.DISCONNECTED
        } else {
            primary.connectionState
        }
        if (primary.connectionState != desiredConn) {
            deviceRepository.saveDevice(primary.copy(connectionState = desiredConn))
        }
        if (desiredConn == ConnectionState.CONNECTED && !stateMachine.snapshot.value.isEmergencyActive && !stateMachine.snapshot.value.isTerminal) {
            stateMachine.dispatch(SosAction.ArmMonitoring(primary.deviceId))
        }
    }

    private suspend fun writeAckInternal(
        eventId: String,
        protocolVersion: Int,
        status: BleAckStatus,
    ): Result<Unit> {
        val encoded = codec.encodeAck(
            BleAckCommand(
                protocolVersion = protocolVersion,
                eventId = eventId,
                status = status,
            ),
        ).getOrElse { return Result.failure(it) }
        return transport.writeAppCommand(encoded, correlatedEventId = eventId)
    }

    private fun appendDiagnostic(category: BleDiagnosticCategory, message: String, isDemo: Boolean) {
        val entry = BleDiagnosticEntry(
            timestamp = clock(),
            category = category,
            message = message,
            isSimulatedDemo = isDemo,
        )
        _diagnosticLog.value = (listOf(entry) + _diagnosticLog.value).take(30)
    }
}
