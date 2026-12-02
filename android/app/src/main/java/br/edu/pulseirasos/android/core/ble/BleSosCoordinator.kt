package br.edu.pulseirasos.android.core.ble

import br.edu.pulseirasos.android.core.location.NoOpSosServiceController
import br.edu.pulseirasos.android.core.location.SosServiceController
import br.edu.pulseirasos.android.domain.model.AlertDeliveryState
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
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

data class BleDiagnosticEntry(
    val timestamp: Instant,
    val category: BleDiagnosticCategory,
    val message: String,
    val isSimulatedDemo: Boolean,
)

/**
 * Coordenador entre transporte BLE, codec, validador, Room e `SosStateMachine` (`v1.2 §3.6, §7.2, §7.4`).
 *
 * - Persistência local no Room (`LOCAL_EVENT_SAVED`) ocorre ESTRITAMENTE ANTES do envio do ACK BLE.
 * - Eventos duplicados (`eventId`) recebem ACK idempotente sem criar nova sessão SOS.
 * - Quando não há internet ou o backend real não está integrado, preserva o evento local e a sessão
 *   local pendente (`RETRY_PENDING`) sem simular confirmação remota real.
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
    private val serviceController: SosServiceController = NoOpSosServiceController,
    private val scope: CoroutineScope,
    private val isInternetAvailable: () -> Boolean = { true },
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
        val hydrationComplete = CompletableDeferred<Unit>()
        collectionJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            launch(start = CoroutineStart.UNDISPATCHED) {
                transport.inboundNotifications.collect { inbound ->
                    hydrationComplete.await()
                    processInboundNotification(inbound)
                }
            }

            launch(start = CoroutineStart.UNDISPATCHED) {
                val snapFlow = (transport as? SelectableBleTransport)?.combinedSnapshotFlow ?: transport.snapshot
                snapFlow.collect { snap ->
                    hydrationComplete.await()
                    _linkStatus.value = snap.toBleLinkStatus()
                    syncPrimaryDeviceConnectionState(snap)
                }
            }

            try {
                val existingEvents = runCatching { historyRepository.observeEvents().first() }.getOrDefault(emptyList())
                if (existingEvents.isNotEmpty()) {
                    stateMachine.dispatch(
                        SosAction.HydrateProcessedEventIds(existingEvents.map { it.eventId }.toSet()),
                    )
                }
            } finally {
                hydrationComplete.complete(Unit)
            }

            val currentSnap = transport.snapshot.value
            _linkStatus.value = currentSnap.toBleLinkStatus()
            syncPrimaryDeviceConnectionState(currentSnap)
        }
    }

    suspend fun processInboundNotification(inbound: BleInboundNotification) {
        val decoded = if (inbound.role != null) {
            codec.decodeNotification(inbound.role, inbound.rawPayload)
        } else {
            codec.decodeInboundFrame(inbound.rawPayload)
        }
        when (decoded) {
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

    /**
     * Inicia uma sessão SOS real diretamente pelo aplicativo Android associada à pulseira
     * configurada/identificada do usuário, reutilizando integralmente o pipeline de persistência
     * local, geração de token privado, envio ao Firebase e captura real de GPS.
     */
    suspend fun triggerAppInitiatedSos(deviceIdOverride: String? = null): Result<SosEvent> {
        val now = clock()
        val primaryDevice = deviceRepository.observePrimaryDevice().first()
        val resolvedDeviceId = deviceIdOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: primaryDevice?.deviceId?.takeIf { !primaryDevice.isSimulatedDemo }
            ?: "PULSEIRA-SMARTPHONE"

        val persistedMaxSeq = historyRepository.getLastDeviceSequence(resolvedDeviceId)
        val inMemorySeq = lastAcceptedSequenceByDevice[resolvedDeviceId]
        val nextSequence = (listOfNotNull(persistedMaxSeq, inMemorySeq).maxOrNull() ?: 0L) + 1L
        val eventId = "sos-app-${UUID.randomUUID().toString().replace("-", "").take(12)}"

        val initialEvent = SosEvent(
            eventId = eventId,
            deviceId = resolvedDeviceId,
            deviceSequence = nextSequence,
            protocolVersion = 1,
            receivedAt = now,
            locationAvailable = null,
            lastLocationSequence = null,
            triggeredAt = now,
            processingState = SosEventProcessingState.TRIGGER_RECEIVED,
            emergencyId = null,
            lastError = null,
            isSimulatedDemo = false,
        )

        return when (val smRes = stateMachine.dispatch(SosAction.ReceiveSosTrigger(initialEvent))) {
            is SosTransitionResult.Rejected ->
                Result.failure(IllegalStateException(smRes.reason))

            is SosTransitionResult.IdempotentIgnored ->
                Result.failure(IllegalStateException(smRes.reason))

            is SosTransitionResult.Applied -> {
                val savedEvent = initialEvent.copy(processingState = SosEventProcessingState.LOCAL_EVENT_SAVED)
                historyRepository.saveEvent(savedEvent)
                lastAcceptedSequenceByDevice[resolvedDeviceId] = nextSequence
                stateMachine.dispatch(SosAction.ConfirmLocalEventSaved(eventId))
                appendDiagnostic(
                    category = BleDiagnosticCategory.EVENT_PERSISTED,
                    message = "Evento $eventId (seq=$nextSequence) iniciado no app e salvo no Room",
                    isDemo = false,
                )
                initiateEmergencySessionFlow(savedEvent, now)
                Result.success(savedEvent)
            }
        }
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
                    locationAvailable = null,
                    lastLocationSequence = null,
                    triggeredAt = null,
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
                        // PASSO 1: Persistir no Room ANTES do ACK BLE
                        val savedEvent = initialEvent.copy(processingState = SosEventProcessingState.LOCAL_EVENT_SAVED)
                        historyRepository.saveEvent(savedEvent)
                        lastAcceptedSequenceByDevice[payload.deviceId] = payload.sequence

                        // PASSO 2: Confirmar persistência local na máquina SOS
                        stateMachine.dispatch(SosAction.ConfirmLocalEventSaved(payload.eventId))
                        appendDiagnostic(
                            category = BleDiagnosticCategory.EVENT_PERSISTED,
                            message = "Evento ${payload.eventId} (seq=${payload.sequence}) salvo no Room (LOCAL_PERSISTED)",
                            isDemo = isSimulatedDemo,
                        )

                        // PASSO 3: Enviar ACK correlacionado somente após persistência local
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

                        // PASSO 4: Iniciar criação da sessão SOS sem esperar localização (v1.2 §7.2–7.3)
                        initiateEmergencySessionFlow(savedEvent, receivedAt)
                    }
                }
            }
        }
    }

    private suspend fun initiateEmergencySessionFlow(savedEvent: SosEvent, now: Instant) {
        val contactId = contactRepository.observePrimaryContact().first()?.contactId ?: "unconfigured-contact"
        val primaryDevice = deviceRepository.observePrimaryDevice().first()
        stateMachine.dispatch(SosAction.RequestRemoteSession(savedEvent.eventId))

        if (!isInternetAvailable() && !savedEvent.isSimulatedDemo) {
            enqueueOfflineSession(
                savedEvent = savedEvent,
                primaryDeviceName = primaryDevice?.displayName,
                batteryPercentage = primaryDevice?.lastKnownBattery,
                now = now,
                reason = "Sem conectividade de internet; evento SOS e sessão local retidos na outbox",
            )
            return
        }

        if (savedEvent.isSimulatedDemo && !backendContract.isRealBackendConfigured) {
            val demoEmergencyId = "demo-session-${savedEvent.eventId}"
            val demoTrackingUrl = "https://demo.local.invalid/s/$demoEmergencyId"
            stateMachine.dispatch(
                SosAction.ConfirmSessionCreated(
                    emergencyId = demoEmergencyId,
                    hasPhoneLocation = false,
                    trackingUrl = demoTrackingUrl,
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
                    trackingUrl = demoTrackingUrl,
                    lastLocationSequence = null,
                    lastPhoneLocationState = PhoneLocationState.WAITING_PROVIDER,
                    expiresAt = now.plusSeconds(3600),
                    coordinateRetentionUntil = null,
                    isSimulatedDemo = true,
                ),
            )
            appendDiagnostic(
                category = BleDiagnosticCategory.SESSION_WORKFLOW,
                message = "DEMO / MOCK: sessão local simulada ($demoEmergencyId) iniciada sem esperar localização",
                isDemo = true,
            )
            return
        }

        val backendRes = if (isInternetAvailable()) {
            backendContract.createEmergency(
                BackendCreateSessionRequest(
                    deviceId = savedEvent.deviceId,
                    eventId = savedEvent.eventId,
                    protocolVersion = savedEvent.protocolVersion,
                    deviceSequence = savedEvent.deviceSequence,
                    contactId = contactId,
                    deviceName = primaryDevice?.displayName,
                    batteryPercentage = primaryDevice?.lastKnownBattery,
                ),
            )
        } else {
            Result.failure(IllegalStateException("Internet indisponível"))
        }

        if (backendRes.isSuccess) {
            val resp = backendRes.getOrThrow()
            stateMachine.dispatch(
                SosAction.ConfirmSessionCreated(
                    emergencyId = resp.emergencyId,
                    hasPhoneLocation = false,
                    trackingUrl = resp.trackingUrl,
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
                    coordinateRetentionUntil = null,
                    isSimulatedDemo = resp.isSimulatedDemo,
                ),
            )
            appendDiagnostic(
                category = BleDiagnosticCategory.SESSION_WORKFLOW,
                message = "Sessão ${resp.emergencyId} registrada em WAITING_LOCATION",
                isDemo = resp.isSimulatedDemo,
            )
        } else {
            enqueueOfflineSession(
                savedEvent = savedEvent,
                primaryDeviceName = primaryDevice?.displayName,
                batteryPercentage = primaryDevice?.lastKnownBattery,
                now = now,
                reason = backendRes.exceptionOrNull()?.message
                    ?: "Backend indisponível; evento SOS preservado na outbox local",
            )
        }
    }

    private suspend fun enqueueOfflineSession(
        savedEvent: SosEvent,
        primaryDeviceName: String?,
        batteryPercentage: Int?,
        now: Instant,
        reason: String,
    ) {
        val localEmergencyId = "local-session-${savedEvent.eventId}"
        val preparedTrackingUrl = if (!savedEvent.isSimulatedDemo) {
            backendContract.prepareLocalSessionTrackingUrl(
                eventId = savedEvent.eventId,
                deviceId = savedEvent.deviceId,
                deviceName = primaryDeviceName,
                batteryPercentage = batteryPercentage,
            )
        } else {
            null
        }
        stateMachine.dispatch(
            SosAction.MarkRetryPending(
                reason = reason,
                emergencyId = localEmergencyId,
                trackingUrl = preparedTrackingUrl,
            ),
        )
        historyRepository.saveEvent(
            savedEvent.copy(
                emergencyId = localEmergencyId,
                lastError = reason,
            ),
        )
        historyRepository.saveSession(
            EmergencySession(
                emergencyId = localEmergencyId,
                eventId = savedEvent.eventId,
                startedAt = now,
                endedAt = null,
                sessionState = stateMachine.snapshot.value.state,
                phoneLocationState = PhoneLocationState.WAITING_PROVIDER,
                alertState = AlertDeliveryState.NOT_REQUESTED,
                trackingUrl = preparedTrackingUrl,
                lastLocationSequence = null,
                lastPhoneLocationState = PhoneLocationState.WAITING_PROVIDER,
                expiresAt = now.plusSeconds(3600),
                coordinateRetentionUntil = null,
                isSimulatedDemo = savedEvent.isSimulatedDemo,
            ),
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
            message = "Evento e sessão local ($localEmergencyId) preservados na outbox: $reason",
            isDemo = savedEvent.isSimulatedDemo,
        )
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

        // Nunca mantém notificação de monitoramento físico em modo DEMO/MOCK, UNCONFIGURED, DISCONNECTED ou ERROR
        val shouldRunMonitorService = snap.isActivePhysicalMonitoring()
        if (shouldRunMonitorService) {
            serviceController.startOrUpdateBleMonitoringService(
                deviceId = primary.deviceId,
                isConnected = snap.phase == BleConnectionPhase.READY,
            )
        } else {
            serviceController.stopBleMonitoringService()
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
