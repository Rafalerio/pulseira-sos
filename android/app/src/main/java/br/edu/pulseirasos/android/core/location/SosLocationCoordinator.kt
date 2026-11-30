package br.edu.pulseirasos.android.core.location

import br.edu.pulseirasos.android.domain.model.LocationCaptureState
import br.edu.pulseirasos.android.domain.model.LocationOrigin
import br.edu.pulseirasos.android.domain.model.LocationRequestConfig
import br.edu.pulseirasos.android.domain.model.LocationSyncStatus
import br.edu.pulseirasos.android.domain.model.LocationValidationResult
import br.edu.pulseirasos.android.domain.model.PendingOperation
import br.edu.pulseirasos.android.domain.model.PendingOperationStatus
import br.edu.pulseirasos.android.domain.model.PendingOperationType
import br.edu.pulseirasos.android.domain.model.PersistedLocationSample
import br.edu.pulseirasos.android.domain.model.PhoneLocationAvailability
import br.edu.pulseirasos.android.domain.model.PhoneLocationProvider
import br.edu.pulseirasos.android.domain.model.PhoneLocationSample
import br.edu.pulseirasos.android.domain.model.PhoneLocationState
import br.edu.pulseirasos.android.domain.repository.DeviceRepository
import br.edu.pulseirasos.android.domain.repository.EmergencyBackendContract
import br.edu.pulseirasos.android.domain.repository.SosHistoryRepository
import br.edu.pulseirasos.android.domain.statemachine.SosAction
import br.edu.pulseirasos.android.domain.statemachine.SosStateMachine
import br.edu.pulseirasos.android.domain.statemachine.SosStateSnapshot
import br.edu.pulseirasos.android.domain.statemachine.SosTransitionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

sealed interface ServiceStartOutcome {
    data object Started : ServiceStartOutcome
    data class RestrictedByPlatform(val sanitizedReason: String) : ServiceStartOutcome
}

/**
 * Controlador desacoplado para o ciclo de vida dos Foreground Services Android (`v1.2 §5.1–5.3`).
 */
interface SosServiceController {
    fun startOrUpdateBleMonitoringService(deviceId: String, isConnected: Boolean): ServiceStartOutcome
    fun stopBleMonitoringService()
    fun startOrUpdateSosLocationService(emergencyId: String, statusText: String): ServiceStartOutcome
    fun stopSosLocationService()
    fun notifyDegradedSosWithoutLocation(reason: String)
    fun clearSosNotifications()
}

object NoOpSosServiceController : SosServiceController {
    override fun startOrUpdateBleMonitoringService(deviceId: String, isConnected: Boolean): ServiceStartOutcome =
        ServiceStartOutcome.Started

    override fun stopBleMonitoringService() = Unit
    override fun startOrUpdateSosLocationService(emergencyId: String, statusText: String): ServiceStartOutcome =
        ServiceStartOutcome.Started

    override fun stopSosLocationService() = Unit
    override fun notifyDegradedSosWithoutLocation(reason: String) = Unit
    override fun clearSosNotifications() = Unit
}

data class SosLocationCaptureSnapshot(
    val captureState: LocationCaptureState = LocationCaptureState.INACTIVE,
    val providerAvailability: PhoneLocationAvailability = PhoneLocationAvailability.UNAVAILABLE,
    val isUsingDemoMockProvider: Boolean = false,
    val activeEmergencyId: String? = null,
    val acceptedSamplesCount: Int = 0,
    val queuedOfflineSamplesCount: Int = 0,
    val statusNote: String = "Captura inativa (nenhuma coordenada é coletada fora de sessão SOS ativa).",
)

/**
 * Orquestrador da captura de localização do smartphone durante sessão SOS ativa
 * (`Docs/Pulseira_SOS_Android_v1.2.md` §7.2, §8, §12.2 e §13).
 *
 * GARANTIAS OBRIGATÓRIAS:
 * 1. NUNCA observa ou consulta `PhoneLocationProvider` antes de uma sessão SOS ativa.
 * 2. Recupera/reconcilia sessões do Room ao iniciar sem reativar sessões encerradas ou expiradas.
 * 3. Se o Android restringir início de Foreground Service `location` em segundo plano, NÃO coleta
 *    coordenadas sem serviço válido: preserva a sessão em `DEGRADED`, emite notificação de SOS
 *    sem localização e retoma a captura automaticamente assim que o app voltar ao primeiro plano.
 * 4. Cancela imediatamente a coleta, o Watchdog e o FGS `location` ao encerrar/expirar, aplicando
 *    retenção fixa `endedAt + 96h` (`endedAt = expiresAt` em expiração) e revogando `trackingUrl`.
 */
class SosLocationCoordinator(
    private val stateMachine: SosStateMachine,
    private val realLocationProvider: PhoneLocationProvider,
    private val demoLocationProvider: FakePhoneLocationProvider? = null,
    private val deviceRepository: DeviceRepository,
    private val historyRepository: SosHistoryRepository,
    private val backendContract: EmergencyBackendContract,
    private val serviceController: SosServiceController = NoOpSosServiceController,
    private val foregroundStateProvider: AppForegroundStateProvider = MutableForegroundStateProvider(true),
    private val recoveryManager: SosSessionRecoveryManager? = null,
    private val scope: CoroutineScope,
    private val requestConfig: LocationRequestConfig = LocationRequestConfig(),
    private val clock: () -> Instant = { Instant.now() },
) {
    private val _captureSnapshot = MutableStateFlow(
        SosLocationCaptureSnapshot(
            providerAvailability = realLocationProvider.currentAvailability(),
        ),
    )
    val captureSnapshot: StateFlow<SosLocationCaptureSnapshot> = _captureSnapshot.asStateFlow()

    private val closedEventIds = ConcurrentHashMap.newKeySet<String>()
    private var lastAttemptedEventId: String? = null
    private var stateWatcherJob: Job? = null
    private var foregroundWatcherJob: Job? = null
    private var expirationJob: Job? = null
    private var activeCaptureJob: Job? = null
    private var capturingForEventId: String? = null
    private val sequenceGenerator = AtomicLong(0L)

    fun start() {
        if (stateWatcherJob != null) return
        stateWatcherJob = scope.launch {
            if (recoveryManager != null) {
                val recoveryResult = recoveryManager.recoverAndReconcile()
                val restoredSnap = stateMachine.snapshot.value
                if (recoveryResult.restoredEmergencyId != null && restoredSnap.activeEventId != null) {
                    val isDegradedOrBg = restoredSnap.state == br.edu.pulseirasos.android.domain.model.SosState.DEGRADED ||
                        (!restoredSnap.isSimulatedSession && !foregroundStateProvider.isAppInForeground())
                    if (isDegradedOrBg) {
                        lastAttemptedEventId = restoredSnap.activeEventId
                        _captureSnapshot.value = SosLocationCaptureSnapshot(
                            captureState = when (restoredSnap.phoneLocationState) {
                                PhoneLocationState.PERMISSION_DENIED -> LocationCaptureState.DEGRADED_NO_PERMISSION
                                PhoneLocationState.PROVIDER_DISABLED -> LocationCaptureState.DEGRADED_PROVIDER_DISABLED
                                PhoneLocationState.UNAVAILABLE -> LocationCaptureState.DEGRADED_UNAVAILABLE
                                else -> LocationCaptureState.DEGRADED_SERVICE_RESTRICTED
                            },
                            providerAvailability = realLocationProvider.currentAvailability(),
                            isUsingDemoMockProvider = restoredSnap.isSimulatedSession,
                            activeEmergencyId = restoredSnap.activeEmergencyId,
                            statusNote = restoredSnap.lastErrorReason
                                ?: "Sessão recuperada em modo degradado; abra o app para retomar a localização.",
                        )
                    }
                }
            } else {
                historyRepository.purgeExpiredCoordinates(clock())
            }

            foregroundWatcherJob = launch {
                foregroundStateProvider.isForegroundFlow.collect { inForeground ->
                    if (inForeground) {
                        val current = stateMachine.snapshot.value
                        if (current.state in SosStateSnapshot.LOCATION_ACCEPTING_STATES &&
                            current.activeEventId != null &&
                            activeCaptureJob == null &&
                            current.activeEventId !in closedEventIds
                        ) {
                            lastAttemptedEventId = null
                            onSosStateChanged(current)
                        }
                    }
                }
            }

            stateMachine.snapshot.collect { snap ->
                onSosStateChanged(snap)
            }
        }
    }

    fun refreshAvailabilityOutsideSos() {
        if (stateMachine.snapshot.value.isEmergencyActive) return
        _captureSnapshot.value = _captureSnapshot.value.copy(
            captureState = LocationCaptureState.INACTIVE,
            providerAvailability = realLocationProvider.currentAvailability(),
            statusNote = "Captura inativa (coordenadas só são coletadas durante emergência SOS ativa).",
        )
    }

    /**
     * Chamado pelo `SosLocationForegroundService.onDestroy()` quando o Android encerra o serviço
     * antes do fechamento explícito da sessão pelo usuário.
     */
    fun onServiceDestroyedBySystem() {
        if (activeCaptureJob == null) return
        activeCaptureJob?.cancel()
        activeCaptureJob = null
        capturingForEventId = null

        if (stateMachine.snapshot.value.isEmergencyActive) {
            _captureSnapshot.value = _captureSnapshot.value.copy(
                captureState = LocationCaptureState.STOPPED,
                statusNote = "Serviço de localização encerrado pelo sistema; reabra o aplicativo para retomar.",
            )
        }
    }

    suspend fun requestCloseActiveSession(): Result<Unit> {
        val snap = stateMachine.snapshot.value
        val emergencyId = snap.activeEmergencyId ?: snap.activeEventId?.let { "local-session-$it" }
        snap.activeEventId?.let(closedEventIds::add)

        val closeReq = stateMachine.dispatch(SosAction.RequestCloseSession)
        if (closeReq is SosTransitionResult.Rejected) {
            return Result.failure(IllegalStateException(closeReq.reason))
        }

        expirationJob?.cancel()
        expirationJob = null
        stopActiveLocationCapture(
            reason = "Sessão SOS encerrada; captura de localização interrompida.",
            clearNotifications = true,
        )

        val now = clock()
        if (emergencyId != null) {
            backendContract.requestCloseEmergency(emergencyId)
            historyRepository.finalizeSessionAndApplyRetention(
                emergencyId = emergencyId,
                closedOrExpiredAt = now,
                expiredByTimeout = false,
            )
            historyRepository.purgeExpiredCoordinates(now)
        }

        stateMachine.dispatch(SosAction.ConfirmSessionClosed)
        return Result.success(Unit)
    }

    suspend fun markActiveSessionExpired(): Result<Unit> {
        val snap = stateMachine.snapshot.value
        val emergencyId = snap.activeEmergencyId ?: snap.activeEventId?.let { "local-session-$it" }
        snap.activeEventId?.let(closedEventIds::add)

        val expRes = stateMachine.dispatch(SosAction.MarkSessionExpired)
        if (expRes is SosTransitionResult.Rejected) {
            return Result.failure(IllegalStateException(expRes.reason))
        }

        expirationJob?.cancel()
        expirationJob = null
        stopActiveLocationCapture(
            reason = "Sessão SOS expirada; captura de localização interrompida.",
            clearNotifications = true,
        )

        val now = clock()
        if (emergencyId != null) {
            historyRepository.finalizeSessionAndApplyRetention(
                emergencyId = emergencyId,
                closedOrExpiredAt = now,
                expiredByTimeout = true,
            )
            historyRepository.purgeExpiredCoordinates(now)
        }
        return Result.success(Unit)
    }

    private fun onSosStateChanged(snap: SosStateSnapshot) {
        if (snap.isEmergencyActive && snap.activeEventId != null && snap.activeEventId !in closedEventIds) {
            scheduleExpirationWatchdog(snap)
        } else {
            expirationJob?.cancel()
            expirationJob = null
        }

        val shouldCapture = snap.state in SosStateSnapshot.LOCATION_ACCEPTING_STATES &&
                snap.activeEventId != null &&
                snap.activeEventId !in closedEventIds

        if (!shouldCapture) {
            if (snap.isTerminal ||
                snap.state == br.edu.pulseirasos.android.domain.model.SosState.IDLE ||
                snap.state == br.edu.pulseirasos.android.domain.model.SosState.MONITORING
            ) {
                lastAttemptedEventId = null
            }
            if (activeCaptureJob != null || snap.isTerminal) {
                stopActiveLocationCapture(
                    reason = "Fora de sessão SOS ativa (${snap.state}); captura de localização desligada.",
                    clearNotifications = snap.isTerminal,
                )
            }
            return
        }

        if (activeCaptureJob != null && capturingForEventId == snap.activeEventId) {
            return
        }
        if (lastAttemptedEventId == snap.activeEventId) {
            return
        }

        stopActiveLocationCapture(
            reason = "Preparando captura de localização para sessão SOS ativa.",
            clearNotifications = false,
        )
        startCaptureForSession(snap)
    }

    private fun scheduleExpirationWatchdog(snap: SosStateSnapshot) {
        val eventId = snap.activeEventId ?: return
        val emergencyId = snap.activeEmergencyId ?: return
        if (expirationJob?.isActive == true) return
        expirationJob = scope.launch {
            val session = runCatching { historyRepository.getSessionById(emergencyId) }.getOrNull() ?: return@launch
            val expiresAt = session.expiresAt ?: return@launch
            val remainingMs = expiresAt.toEpochMilli() - clock().toEpochMilli()
            if (remainingMs > 0L) {
                delay(remainingMs)
            }
            val current = stateMachine.snapshot.value
            if (current.isEmergencyActive && current.activeEventId == eventId) {
                markActiveSessionExpired()
            }
        }
    }

    private fun startCaptureForSession(snap: SosStateSnapshot) {
        val eventId = snap.activeEventId ?: return
        if (eventId in closedEventIds) return

        val emergencyId = snap.activeEmergencyId ?: "local-session-$eventId"
        lastAttemptedEventId = eventId
        val useDemoProvider = snap.isSimulatedSession && demoLocationProvider != null
        val selectedProvider: PhoneLocationProvider = if (useDemoProvider) {
            demoLocationProvider!!
        } else {
            realLocationProvider
        }

        capturingForEventId = eventId
        sequenceGenerator.set(snap.lastLocationSequence ?: 0L)

        val availability = selectedProvider.currentAvailability()
        when (availability) {
            PhoneLocationAvailability.PERMISSION_DENIED -> {
                handleProviderUnavailable(
                    locationState = PhoneLocationState.PERMISSION_DENIED,
                    captureState = LocationCaptureState.DEGRADED_NO_PERMISSION,
                    reason = "Permissão de localização do smartphone negada; emergência mantida sem posição atual.",
                    isDemo = useDemoProvider,
                    availability = availability,
                )
                return
            }

            PhoneLocationAvailability.PROVIDER_DISABLED -> {
                handleProviderUnavailable(
                    locationState = PhoneLocationState.PROVIDER_DISABLED,
                    captureState = LocationCaptureState.DEGRADED_PROVIDER_DISABLED,
                    reason = "GPS/localização do smartphone desativado; emergência mantida sem posição atual.",
                    isDemo = useDemoProvider,
                    availability = availability,
                )
                return
            }

            PhoneLocationAvailability.UNAVAILABLE -> {
                handleProviderUnavailable(
                    locationState = PhoneLocationState.UNAVAILABLE,
                    captureState = LocationCaptureState.DEGRADED_UNAVAILABLE,
                    reason = "Provedor de localização do smartphone indisponível; emergência mantida.",
                    isDemo = useDemoProvider,
                    availability = availability,
                )
                return
            }

            PhoneLocationAvailability.AVAILABLE -> Unit
        }

        if (!useDemoProvider) {
            val serviceOutcome = serviceController.startOrUpdateSosLocationService(
                emergencyId = emergencyId,
                statusText = "Obtendo localização inicial do smartphone para a sessão SOS...",
            )
            if (serviceOutcome is ServiceStartOutcome.RestrictedByPlatform) {
                // Não mantém captura nem notificação enganosa de compartilhamento quando o Android
                // bloqueia FGS location em segundo plano: entra em DEGRADED e notifica para abrir o app.
                capturingForEventId = null
                serviceController.stopSosLocationService()
                serviceController.notifyDegradedSosWithoutLocation(serviceOutcome.sanitizedReason)
                stateMachine.dispatch(
                    SosAction.ReportLocationUnavailable(
                        locationState = PhoneLocationState.WAITING_PROVIDER,
                        reason = serviceOutcome.sanitizedReason,
                    ),
                )
                _captureSnapshot.value = SosLocationCaptureSnapshot(
                    captureState = LocationCaptureState.DEGRADED_SERVICE_RESTRICTED,
                    providerAvailability = availability,
                    isUsingDemoMockProvider = false,
                    activeEmergencyId = emergencyId,
                    acceptedSamplesCount = 0,
                    queuedOfflineSamplesCount = 0,
                    statusNote = serviceOutcome.sanitizedReason,
                )
                persistDegradedSessionState(emergencyId, PhoneLocationState.WAITING_PROVIDER)
                return
            }
        }

        _captureSnapshot.value = SosLocationCaptureSnapshot(
            captureState = LocationCaptureState.STARTING,
            providerAvailability = availability,
            isUsingDemoMockProvider = useDemoProvider,
            activeEmergencyId = emergencyId,
            acceptedSamplesCount = 0,
            queuedOfflineSamplesCount = 0,
            statusNote = if (useDemoProvider) {
                "DEMO / MOCK: aguardando amostras simuladas da posição do smartphone."
            } else {
                "Obtendo localização inicial do smartphone associado durante SOS ativo."
            },
        )

        activeCaptureJob = scope.launch {
            try {
                val recent = runCatching {
                    selectedProvider.lastKnownLocation(requestConfig.maxInitialAgeMs)
                }.getOrNull()
                if (recent != null) {
                    processIncomingSample(recent, eventId, useDemoProvider)
                }

                _captureSnapshot.value = _captureSnapshot.value.copy(
                    captureState = LocationCaptureState.CAPTURING,
                )

                selectedProvider.observeLocation(requestConfig)
                    .catch { err ->
                        val isPerm = err is SecurityException
                        handleProviderUnavailable(
                            locationState = if (isPerm) PhoneLocationState.PERMISSION_DENIED else PhoneLocationState.PROVIDER_DISABLED,
                            captureState = if (isPerm) LocationCaptureState.DEGRADED_NO_PERMISSION else LocationCaptureState.DEGRADED_PROVIDER_DISABLED,
                            reason = if (isPerm) {
                                "Permissão de localização revogada durante SOS; captura interrompida e sessão preservada."
                            } else {
                                "Provedor de localização interrompido durante SOS; sessão preservada."
                            },
                            isDemo = useDemoProvider,
                            availability = selectedProvider.currentAvailability(),
                        )
                    }
                    .collect { rawSample ->
                        processIncomingSample(rawSample, eventId, useDemoProvider)
                    }
            } catch (ce: CancellationException) {
                throw ce
            }
        }
    }

    private suspend fun processIncomingSample(
        rawSample: PhoneLocationSample,
        expectedEventId: String,
        allowDemoMock: Boolean,
    ) {
        if (expectedEventId in closedEventIds) return

        val currentSnap = stateMachine.snapshot.value
        if (currentSnap.state !in SosStateSnapshot.LOCATION_ACCEPTING_STATES ||
            currentSnap.activeEventId != expectedEventId
        ) {
            return
        }

        val emergencyId = currentSnap.activeEmergencyId ?: "local-session-$expectedEventId"
        val nextSeq = sequenceGenerator.incrementAndGet()
        val taggedSample = rawSample.copy(
            origin = LocationOrigin.PHONE,
            sequence = nextSeq,
            sessionEventId = expectedEventId,
        )

        val validation = taggedSample.validate(allowMockInDemo = allowDemoMock)
        if (validation is LocationValidationResult.Invalid) {
            _captureSnapshot.value = _captureSnapshot.value.copy(
                statusNote = "Amostra descartada: ${validation.reason}",
            )
            return
        }
        if (taggedSample.isStale(maxAgeMs = requestConfig.maxInitialAgeMs, referenceTime = taggedSample.receivedAt)) {
            stateMachine.dispatch(
                SosAction.ReportLocationUnavailable(
                    locationState = PhoneLocationState.STALE,
                    reason = "Amostra de localização descartada por idade excessiva (stale)",
                ),
            )
            _captureSnapshot.value = _captureSnapshot.value.copy(
                statusNote = "Posição antiga descartada (não exibida como atual).",
            )
            return
        }

        val smRes = stateMachine.dispatch(
            SosAction.ReceivePhoneLocationSample(
                sample = taggedSample,
                allowMockInDemo = allowDemoMock,
                maxSampleAgeMs = requestConfig.maxInitialAgeMs,
            ),
        )
        if (smRes !is SosTransitionResult.Applied) {
            return
        }

        val publishRes = backendContract.publishLocation(emergencyId, taggedSample)
        val syncStatus = when {
            backendContract.isRealBackendConfigured && publishRes.isSuccess -> LocationSyncStatus.PUBLISHED_REMOTE
            allowDemoMock && publishRes.isSuccess -> LocationSyncStatus.PUBLISHED_DEMO_MOCK
            else -> LocationSyncStatus.PENDING_BACKEND
        }

        historyRepository.saveLocationSample(
            PersistedLocationSample(
                sampleId = "$emergencyId:${taggedSample.sequence}",
                emergencyId = emergencyId,
                eventId = expectedEventId,
                sequence = taggedSample.sequence,
                latitude = taggedSample.latitude,
                longitude = taggedSample.longitude,
                accuracyMeters = taggedSample.accuracyMeters,
                capturedAt = taggedSample.capturedAt,
                receivedAt = taggedSample.receivedAt,
                provider = taggedSample.provider,
                isMock = taggedSample.isMock,
                origin = LocationOrigin.PHONE,
                syncStatus = syncStatus,
                retainUntil = null,
            ),
        )

        if (syncStatus == LocationSyncStatus.PENDING_BACKEND) {
            historyRepository.enqueuePendingOperation(
                PendingOperation(
                    operationId = "loc-$emergencyId-${taggedSample.sequence}",
                    operationType = PendingOperationType.PUBLISH_PHONE_LOCATION,
                    idempotencyKey = "loc:$emergencyId:${taggedSample.sequence}",
                    payloadReference = "sessionLocationSamples/$emergencyId/${taggedSample.sequence}",
                    createdAt = taggedSample.receivedAt,
                    attemptCount = 1,
                    nextAttemptAt = taggedSample.receivedAt.plusSeconds(15),
                    status = PendingOperationStatus.PENDING,
                ),
            )
        }

        val existingSession = historyRepository.getSessionById(emergencyId)
        if (existingSession != null) {
            historyRepository.saveSession(
                existingSession.copy(
                    sessionState = stateMachine.snapshot.value.state,
                    phoneLocationState = PhoneLocationState.VALID,
                    lastLocationSequence = taggedSample.sequence,
                    lastPhoneLocationState = PhoneLocationState.VALID,
                ),
            )
        }
        val primaryDevice = deviceRepository.observePrimaryDevice().first()
        if (primaryDevice != null) {
            deviceRepository.saveDevice(
                primaryDevice.copy(
                    lastPhoneLocationState = PhoneLocationState.VALID,
                    lastPhoneLocationReceivedAt = taggedSample.receivedAt,
                ),
            )
        }

        val prev = _captureSnapshot.value
        val newAccepted = prev.acceptedSamplesCount + 1
        val newQueued = if (syncStatus == LocationSyncStatus.PENDING_BACKEND) {
            prev.queuedOfflineSamplesCount + 1
        } else {
            prev.queuedOfflineSamplesCount
        }

        if (newAccepted == 1 && !allowDemoMock) {
            serviceController.startOrUpdateSosLocationService(
                emergencyId = emergencyId,
                statusText = "Capturando localização do smartphone associado durante a sessão SOS.",
            )
        }

        _captureSnapshot.value = prev.copy(
            acceptedSamplesCount = newAccepted,
            queuedOfflineSamplesCount = newQueued,
            statusNote = when (syncStatus) {
                LocationSyncStatus.PUBLISHED_REMOTE -> "Posição do smartphone enviada ao backend (seq=${taggedSample.sequence})."
                LocationSyncStatus.PUBLISHED_DEMO_MOCK -> "DEMO / MOCK: posição simulada do smartphone processada localmente (seq=${taggedSample.sequence})."
                LocationSyncStatus.PENDING_BACKEND -> "Posição do smartphone salva localmente na outbox (aguardando internet/backend, seq=${taggedSample.sequence})."
                LocationSyncStatus.FAILED -> "Falha ao sincronizar posição do smartphone."
            },
        )
    }

    private fun handleProviderUnavailable(
        locationState: PhoneLocationState,
        captureState: LocationCaptureState,
        reason: String,
        isDemo: Boolean,
        availability: PhoneLocationAvailability,
    ) {
        capturingForEventId = null
        activeCaptureJob?.cancel()
        activeCaptureJob = null
        stateMachine.dispatch(
            SosAction.ReportLocationUnavailable(
                locationState = locationState,
                reason = reason,
            ),
        )
        serviceController.stopSosLocationService()
        if (!isDemo && stateMachine.snapshot.value.isEmergencyActive) {
            serviceController.notifyDegradedSosWithoutLocation(reason)
        }
        _captureSnapshot.value = _captureSnapshot.value.copy(
            captureState = captureState,
            providerAvailability = availability,
            isUsingDemoMockProvider = isDemo,
            statusNote = reason,
        )
        val emId = stateMachine.snapshot.value.activeEmergencyId
        if (emId != null) {
            persistDegradedSessionState(emId, locationState)
        }
    }

    private fun persistDegradedSessionState(emergencyId: String, locationState: PhoneLocationState) {
        scope.launch {
            val primaryDevice = deviceRepository.observePrimaryDevice().first()
            if (primaryDevice != null) {
                deviceRepository.saveDevice(primaryDevice.copy(lastPhoneLocationState = locationState))
            }
            val existing = historyRepository.getSessionById(emergencyId)
            if (existing != null) {
                historyRepository.saveSession(
                    existing.copy(
                        sessionState = stateMachine.snapshot.value.state,
                        phoneLocationState = locationState,
                        lastPhoneLocationState = locationState,
                    ),
                )
            }
        }
    }

    private fun stopActiveLocationCapture(reason: String, clearNotifications: Boolean) {
        activeCaptureJob?.cancel()
        activeCaptureJob = null
        capturingForEventId = null
        serviceController.stopSosLocationService()
        if (clearNotifications) {
            serviceController.clearSosNotifications()
        }
        _captureSnapshot.value = SosLocationCaptureSnapshot(
            captureState = LocationCaptureState.INACTIVE,
            providerAvailability = realLocationProvider.currentAvailability(),
            isUsingDemoMockProvider = false,
            activeEmergencyId = null,
            acceptedSamplesCount = 0,
            queuedOfflineSamplesCount = 0,
            statusNote = reason,
        )
    }
}
