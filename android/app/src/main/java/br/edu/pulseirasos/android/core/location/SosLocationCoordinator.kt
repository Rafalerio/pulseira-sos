package br.edu.pulseirasos.android.core.location

import br.edu.pulseirasos.android.core.notification.NoOpSosNotificationController
import br.edu.pulseirasos.android.core.notification.SosNotificationController
import br.edu.pulseirasos.android.core.notification.SosNotificationMode
import br.edu.pulseirasos.android.domain.model.AlertDeliveryState
import br.edu.pulseirasos.android.domain.model.LocationCaptureState
import br.edu.pulseirasos.android.domain.model.LocationOrigin
import br.edu.pulseirasos.android.domain.model.LocationProviderDisabledException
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
import br.edu.pulseirasos.android.domain.model.SosState
import br.edu.pulseirasos.android.domain.repository.BackendCreateSessionRequest
import br.edu.pulseirasos.android.domain.repository.ContactRepository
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
 * Controlador desacoplado exclusivo para o ciclo de vida dos Foreground Services Android (`v1.2 §5.1–5.3`).
 */
interface SosServiceController {
    fun startOrUpdateBleMonitoringService(deviceId: String, isConnected: Boolean): ServiceStartOutcome
    fun stopBleMonitoringService()
    fun startOrUpdateSosLocationService(emergencyId: String, statusText: String): ServiceStartOutcome
    fun stopSosLocationService()
}

object NoOpSosServiceController : SosServiceController {
    override fun startOrUpdateBleMonitoringService(deviceId: String, isConnected: Boolean): ServiceStartOutcome =
        ServiceStartOutcome.Started

    override fun stopBleMonitoringService() = Unit
    override fun startOrUpdateSosLocationService(emergencyId: String, statusText: String): ServiceStartOutcome =
        ServiceStartOutcome.Started

    override fun stopSosLocationService() = Unit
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
 * 1. NUNCA consulta, observa ou inicia serviço de localização antes de uma sessão SOS ativa.
 * 2. Sessões `DEMO / MOCK` nunca iniciam `SosLocationForegroundService` e nunca consultam
 *    o provedor real; notificam apenas via `SosNotificationController` com identificação `DEMO / MOCK`.
 * 3. Recupera/reconcilia sessões do Room ao iniciar sem reativar sessões encerradas ou expiradas.
 * 4. Se o Android restringir ou destruir o Foreground Service `location`, NÃO mantém captura falsa:
 *    entra em `DEGRADED`, notifica localização indisponível e retoma apenas em condições válidas.
 * 5. Cancela imediatamente coleta, Watchdog, serviço e todas as notificações SOS ao encerrar ou expirar.
 */
class SosLocationCoordinator(
    private val stateMachine: SosStateMachine,
    private val realLocationProvider: PhoneLocationProvider,
    private val demoLocationProvider: FakePhoneLocationProvider? = null,
    private val deviceRepository: DeviceRepository,
    private val historyRepository: SosHistoryRepository,
    private val backendContract: EmergencyBackendContract,
    private val serviceController: SosServiceController = NoOpSosServiceController,
    private val notificationController: SosNotificationController = NoOpSosNotificationController,
    private val foregroundStateProvider: AppForegroundStateProvider = MutableForegroundStateProvider(true),
    private val recoveryManager: SosSessionRecoveryManager? = null,
    private val scope: CoroutineScope,
    private val requestConfig: LocationRequestConfig = LocationRequestConfig(),
    private val clock: () -> Instant = { Instant.now() },
    private val contactRepository: ContactRepository? = null,
    private val isInternetAvailable: () -> Boolean = { true },
) {
    private val _captureSnapshot = MutableStateFlow(SosLocationCaptureSnapshot())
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
                    val restoredSession = runCatching {
                        historyRepository.getSessionById(recoveryResult.restoredEmergencyId)
                    }.getOrNull()
                    val primaryDevice = runCatching {
                        deviceRepository.observePrimaryDevice().first()
                    }.getOrNull()
                    val resolvedDeviceId = (restoredSnap.armedDeviceId ?: primaryDevice?.deviceId)
                        ?.takeIf { it.isNotBlank() && !it.equals("PULSEIRA-SMARTPHONE", ignoreCase = true) }
                    if (restoredSession != null && resolvedDeviceId != null) {
                        backendContract.restoreActiveSessionContext(
                            session = restoredSession,
                            deviceId = resolvedDeviceId,
                            deviceName = primaryDevice?.displayName,
                            batteryPercentage = primaryDevice?.lastKnownBattery,
                        )
                    }
                    val isDegradedOrBg = restoredSnap.state == SosState.DEGRADED ||
                            (!restoredSnap.isSimulatedSession && !foregroundStateProvider.isAppInForeground())
                    if (isDegradedOrBg) {
                        lastAttemptedEventId = restoredSnap.activeEventId
                        val restoredEmergencyId = restoredSnap.activeEmergencyId
                            ?: "local-session-${restoredSnap.activeEventId}"
                        val restoredAvailability = if (restoredSnap.isSimulatedSession) {
                            demoLocationProvider?.currentAvailability() ?: PhoneLocationAvailability.UNAVAILABLE
                        } else {
                            realLocationProvider.currentAvailability()
                        }
                        val restoredReason = restoredSnap.lastErrorReason
                            ?: "Sessão recuperada em modo degradado; abra o app para verificar localização."
                        _captureSnapshot.value = SosLocationCaptureSnapshot(
                            captureState = when (restoredSnap.phoneLocationState) {
                                PhoneLocationState.PERMISSION_DENIED -> LocationCaptureState.DEGRADED_NO_PERMISSION
                                PhoneLocationState.PROVIDER_DISABLED -> LocationCaptureState.DEGRADED_PROVIDER_DISABLED
                                PhoneLocationState.UNAVAILABLE -> LocationCaptureState.DEGRADED_UNAVAILABLE
                                else -> LocationCaptureState.DEGRADED_SERVICE_RESTRICTED
                            },
                            providerAvailability = restoredAvailability,
                            isUsingDemoMockProvider = restoredSnap.isSimulatedSession,
                            activeEmergencyId = restoredEmergencyId,
                            statusNote = restoredReason,
                        )
                        notificationController.showDegradedSosNotification(
                            emergencyId = restoredEmergencyId,
                            sanitizedReason = restoredReason,
                            isSimulatedDemo = restoredSnap.isSimulatedSession,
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

    /**
     * Reavalia disponibilidade de localização apenas quando houver sessão SOS ativa;
     * fora de emergência SOS nunca consulta provedores de localização.
     */
    fun refreshAvailability() {
        val snap = stateMachine.snapshot.value
        val activeEventId = snap.activeEventId
        if (!snap.isEmergencyActive || activeEventId == null || activeEventId in closedEventIds) {
            _captureSnapshot.value = _captureSnapshot.value.copy(
                captureState = LocationCaptureState.INACTIVE,
                providerAvailability = PhoneLocationAvailability.UNAVAILABLE,
                statusNote = "Captura inativa (coordenadas só são coletadas durante emergência SOS ativa).",
            )
            return
        }

        val isDemo = snap.isSimulatedSession
        val availability = if (isDemo) {
            demoLocationProvider?.currentAvailability() ?: PhoneLocationAvailability.UNAVAILABLE
        } else {
            realLocationProvider.currentAvailability()
        }

        if (availability != PhoneLocationAvailability.AVAILABLE) {
            val (locState, capState, reason) = mapAvailabilityFailure(availability)
            if (activeCaptureJob != null) {
                handleProviderUnavailable(
                    locationState = locState,
                    captureState = capState,
                    reason = reason,
                    isDemo = isDemo,
                    availability = availability,
                )
            } else {
                val emergencyId = snap.activeEmergencyId ?: "local-session-$activeEventId"
                _captureSnapshot.value = _captureSnapshot.value.copy(
                    captureState = capState,
                    providerAvailability = availability,
                    isUsingDemoMockProvider = isDemo,
                    statusNote = reason,
                )
                notificationController.showDegradedSosNotification(
                    emergencyId = emergencyId,
                    sanitizedReason = reason,
                    isSimulatedDemo = isDemo,
                )
            }
            return
        }

        if (activeCaptureJob == null && (isDemo || foregroundStateProvider.isAppInForeground())) {
            lastAttemptedEventId = null
            onSosStateChanged(snap)
        } else {
            _captureSnapshot.value = _captureSnapshot.value.copy(
                providerAvailability = PhoneLocationAvailability.AVAILABLE,
            )
        }
        scope.launch {
            syncOfflineSessionIfOnline()
        }
    }

    /**
     * Quando a internet retorna durante uma sessão SOS ativa e ainda não expirada:
     * 1) Promove a sessão local (`local-session-*`) criando a sessão oficial no backend confiável;
     * 2) Drena amostras `PENDING_BACKEND` da outbox em ordem estrita de `sequence`;
     * 3) Atualiza o estado autoritativo de notificação (`alertState`) retornado pelo backend.
     */
    suspend fun syncOfflineSessionIfOnline(now: Instant = clock()): Boolean {
        val snap = stateMachine.snapshot.value
        val eventId = snap.activeEventId ?: return false
        if (!snap.isEmergencyActive || snap.isSimulatedSession || eventId in closedEventIds) return false
        if (!backendContract.isRealBackendConfigured || !isInternetAvailable()) return false

        var emergencyId = snap.activeEmergencyId ?: "local-session-$eventId"
        val persistedSession = historyRepository.getSessionById(emergencyId)
        val expiresAt = persistedSession?.expiresAt
        if (expiresAt != null && !now.isBefore(expiresAt)) {
            markActiveSessionExpired()
            return false
        }

        if (emergencyId.startsWith("local-session-") || snap.state == SosState.RETRY_PENDING) {
            val event = historyRepository.getEventById(eventId) ?: return false
            val primaryDevice = deviceRepository.observePrimaryDevice().first()
            val contactId = contactRepository?.observePrimaryContact()?.first()?.contactId ?: "unconfigured-contact"

            val createRes = backendContract.createEmergency(
                BackendCreateSessionRequest(
                    deviceId = event.deviceId,
                    eventId = event.eventId,
                    protocolVersion = event.protocolVersion,
                    deviceSequence = event.deviceSequence,
                    contactId = contactId,
                    deviceName = primaryDevice?.displayName,
                    batteryPercentage = primaryDevice?.lastKnownBattery,
                    existingTrackingUrl = persistedSession?.trackingUrl,
                ),
            )
            if (createRes.isFailure) return false

            val created = createRes.getOrThrow()
            val oldEmergencyId = emergencyId
            emergencyId = created.emergencyId
            stateMachine.dispatch(
                SosAction.PromoteOfflineSessionToRemote(
                    eventId = eventId,
                    emergencyId = emergencyId,
                    trackingUrl = created.trackingUrl,
                    alertState = created.alertState,
                ),
            )
            historyRepository.promoteOfflineSessionToRemote(
                eventId = eventId,
                localEmergencyId = oldEmergencyId,
                remoteEmergencyId = emergencyId,
                trackingUrl = created.trackingUrl,
                alertState = created.alertState,
            )
        }

        val pendingSamples = historyRepository.getPendingSamplesForEvent(eventId)
            .sortedBy { it.sequence }
        for (pending in pendingSamples) {
            val latestSnap = stateMachine.snapshot.value
            if (!latestSnap.isEmergencyActive || eventId in closedEventIds) break
            val latestSession = historyRepository.getSessionById(emergencyId)
            val currentClock = clock()
            if (latestSession?.expiresAt != null && !currentClock.isBefore(latestSession.expiresAt)) {
                markActiveSessionExpired()
                return false
            }

            val sample = PhoneLocationSample(
                latitude = pending.latitude,
                longitude = pending.longitude,
                accuracyMeters = pending.accuracyMeters,
                capturedAt = pending.capturedAt,
                receivedAt = pending.receivedAt,
                provider = pending.provider,
                isMock = pending.isMock,
                origin = pending.origin,
                sequence = pending.sequence,
                sessionEventId = pending.eventId,
            )
            val pubRes = backendContract.publishLocation(emergencyId, sample)
            if (pubRes.isSuccess) {
                historyRepository.updateLocationSampleSyncStatus(
                    sampleId = pending.sampleId,
                    syncStatus = LocationSyncStatus.PUBLISHED_REMOTE,
                )
                historyRepository.completePendingOperationsByIdempotencyKey("loc:${pending.emergencyId}:${pending.sequence}")
                historyRepository.completePendingOperationsByIdempotencyKey("loc:$emergencyId:${pending.sequence}")
            } else {
                break
            }
        }

        val serverAlertState = backendContract.fetchAuthoritativeAlertState(emergencyId)
        if (serverAlertState != null && serverAlertState != stateMachine.snapshot.value.alertDeliveryState) {
            stateMachine.dispatch(SosAction.UpdateAlertState(serverAlertState))
            historyRepository.getSessionById(emergencyId)?.let { currentSession ->
                historyRepository.saveSession(currentSession.copy(alertState = serverAlertState))
            }
        }
        return true
    }

    fun refreshAvailabilityOutsideSos() = refreshAvailability()

    /**
     * Chamado quando `SosLocationForegroundService` falha dentro de `onStartCommand`
     * (permissão/provedor revogado entre o agendamento e a execução, ou falha ao promover FGS).
     */
    fun onLocationServiceStartFailed(reason: String) {
        val snap = stateMachine.snapshot.value
        val activeEventId = snap.activeEventId
        if (!snap.isEmergencyActive || snap.isSimulatedSession || activeEventId == null || activeEventId in closedEventIds) {
            return
        }

        activeCaptureJob?.cancel()
        activeCaptureJob = null
        capturingForEventId = null

        val emergencyId = snap.activeEmergencyId ?: "local-session-$activeEventId"
        stateMachine.dispatch(
            SosAction.ReportLocationUnavailable(
                locationState = PhoneLocationState.WAITING_PROVIDER,
                reason = reason,
            ),
        )
        _captureSnapshot.value = _captureSnapshot.value.copy(
            captureState = LocationCaptureState.DEGRADED_SERVICE_RESTRICTED,
            isUsingDemoMockProvider = false,
            activeEmergencyId = emergencyId,
            statusNote = reason,
        )
        notificationController.showDegradedSosNotification(
            emergencyId = emergencyId,
            sanitizedReason = reason,
            isSimulatedDemo = false,
        )
        persistDegradedSessionState(emergencyId, PhoneLocationState.WAITING_PROVIDER)
    }

    /**
     * Chamado pelo `SosLocationForegroundService.onDestroy()` quando o Android encerra o serviço
     * antes do fechamento explícito da sessão pelo usuário.
     */
    fun onServiceDestroyedBySystem() {
        val snap = stateMachine.snapshot.value
        val activeEventId = snap.activeEventId
        if (activeCaptureJob == null || !snap.isEmergencyActive || snap.isSimulatedSession || activeEventId == null || activeEventId in closedEventIds) {
            activeCaptureJob?.cancel()
            activeCaptureJob = null
            capturingForEventId = null
            return
        }

        activeCaptureJob?.cancel()
        activeCaptureJob = null
        capturingForEventId = null

        val emergencyId = snap.activeEmergencyId ?: "local-session-$activeEventId"
        val reason = "Serviço de localização encerrado pelo sistema; reabra o aplicativo para retomar."
        stateMachine.dispatch(
            SosAction.ReportLocationUnavailable(
                locationState = PhoneLocationState.WAITING_PROVIDER,
                reason = reason,
            ),
        )
        _captureSnapshot.value = _captureSnapshot.value.copy(
            captureState = LocationCaptureState.STOPPED,
            isUsingDemoMockProvider = false,
            activeEmergencyId = emergencyId,
            statusNote = reason,
        )
        notificationController.showDegradedSosNotification(
            emergencyId = emergencyId,
            sanitizedReason = reason,
            isSimulatedDemo = false,
        )
        persistDegradedSessionState(emergencyId, PhoneLocationState.WAITING_PROVIDER)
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
        notificationController.clearAllSosNotifications()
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
            backendContract.notifySessionExpired(emergencyId)
            historyRepository.finalizeSessionAndApplyRetention(
                emergencyId = emergencyId,
                closedOrExpiredAt = now,
                expiredByTimeout = true,
            )
            historyRepository.purgeExpiredCoordinates(now)
        }
        notificationController.clearAllSosNotifications()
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
                snap.state == SosState.IDLE ||
                snap.state == SosState.MONITORING
            ) {
                lastAttemptedEventId = null
            }
            val hasActiveNotification = notificationController.snapshot.value.mode != SosNotificationMode.NONE
            if (activeCaptureJob != null || snap.isTerminal || hasActiveNotification) {
                stopActiveLocationCapture(
                    reason = "Fora de sessão SOS ativa (${snap.state}); captura de localização desligada.",
                    clearNotifications = snap.isTerminal || hasActiveNotification,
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
        val isDemo = snap.isSimulatedSession
        val selectedProvider: PhoneLocationProvider = if (isDemo) {
            val demo = demoLocationProvider
            if (demo == null) {
                handleProviderUnavailable(
                    locationState = PhoneLocationState.UNAVAILABLE,
                    captureState = LocationCaptureState.DEGRADED_UNAVAILABLE,
                    reason = "Provedor simulado DEMO/MOCK não configurado.",
                    isDemo = true,
                    availability = PhoneLocationAvailability.UNAVAILABLE,
                )
                return
            }
            demo
        } else {
            realLocationProvider
        }

        capturingForEventId = eventId
        sequenceGenerator.set(snap.lastLocationSequence ?: 0L)

        val availability = selectedProvider.currentAvailability()
        if (availability != PhoneLocationAvailability.AVAILABLE) {
            val (locState, capState, reason) = mapAvailabilityFailure(availability)
            handleProviderUnavailable(
                locationState = locState,
                captureState = capState,
                reason = reason,
                isDemo = isDemo,
                availability = availability,
            )
            return
        }

        if (isDemo) {
            // Fluxo DEMO/MOCK não inicia SosLocationForegroundService e nunca consulta GPS real;
            // publica apenas notificação local explicitamente rotulada como DEMO / MOCK.
            notificationController.showDemoSosNotification(
                emergencyId = emergencyId,
                hasSimulatedSample = false,
            )
        } else {
            val serviceOutcome = serviceController.startOrUpdateSosLocationService(
                emergencyId = emergencyId,
                statusText = "Obtendo localização inicial do smartphone para a sessão SOS...",
            )
            if (serviceOutcome is ServiceStartOutcome.RestrictedByPlatform) {
                // Não mantém captura nem notificação enganosa de compartilhamento quando o Android
                // bloqueia FGS location: entra em DEGRADED e emite notificação degradada.
                capturingForEventId = null
                serviceController.stopSosLocationService()
                notificationController.showDegradedSosNotification(
                    emergencyId = emergencyId,
                    sanitizedReason = serviceOutcome.sanitizedReason,
                    isSimulatedDemo = false,
                )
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
            notificationController.onRealLocationForegroundActive(
                emergencyId = emergencyId,
                hasValidSample = false,
            )
        }

        _captureSnapshot.value = SosLocationCaptureSnapshot(
            captureState = LocationCaptureState.STARTING,
            providerAvailability = availability,
            isUsingDemoMockProvider = isDemo,
            activeEmergencyId = emergencyId,
            acceptedSamplesCount = 0,
            queuedOfflineSamplesCount = 0,
            statusNote = if (isDemo) {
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
                    processIncomingSample(recent, eventId, isDemo)
                }

                _captureSnapshot.value = _captureSnapshot.value.copy(
                    captureState = LocationCaptureState.CAPTURING,
                )

                selectedProvider.observeLocation(requestConfig)
                    .catch { err ->
                        val currentAvail = selectedProvider.currentAvailability()
                        val isPerm = err is SecurityException ||
                            currentAvail == PhoneLocationAvailability.PERMISSION_DENIED
                        val isDisabled = err is LocationProviderDisabledException ||
                            currentAvail == PhoneLocationAvailability.PROVIDER_DISABLED
                        handleProviderUnavailable(
                            locationState = when {
                                isPerm -> PhoneLocationState.PERMISSION_DENIED
                                isDisabled -> PhoneLocationState.PROVIDER_DISABLED
                                else -> PhoneLocationState.UNAVAILABLE
                            },
                            captureState = when {
                                isPerm -> LocationCaptureState.DEGRADED_NO_PERMISSION
                                isDisabled -> LocationCaptureState.DEGRADED_PROVIDER_DISABLED
                                else -> LocationCaptureState.DEGRADED_UNAVAILABLE
                            },
                            reason = when {
                                isPerm -> "Permissão de localização revogada durante SOS; captura interrompida e sessão preservada."
                                isDisabled -> "GPS/localização do smartphone desligado durante SOS; sessão preservada."
                                else -> "Provedor de localização interrompido durante SOS; sessão preservada."
                            },
                            isDemo = isDemo,
                            availability = currentAvail,
                        )
                    }
                    .collect { rawSample ->
                        processIncomingSample(rawSample, eventId, isDemo)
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

        if (!allowDemoMock && currentSnap.state == SosState.RETRY_PENDING &&
            backendContract.isRealBackendConfigured && isInternetAvailable()
        ) {
            syncOfflineSessionIfOnline(clock())
        }

        val updatedSnap = stateMachine.snapshot.value
        if (updatedSnap.state !in SosStateSnapshot.LOCATION_ACCEPTING_STATES ||
            updatedSnap.activeEventId != expectedEventId
        ) {
            return
        }

        val emergencyId = updatedSnap.activeEmergencyId ?: "local-session-$expectedEventId"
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
            if (!allowDemoMock) {
                backendContract.syncSessionLocationState(emergencyId, PhoneLocationState.STALE)
            }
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

        val publishRes = if (!allowDemoMock && (!isInternetAvailable() || emergencyId.startsWith("local-session-"))) {
            Result.failure(IllegalStateException("Sem conectividade ou sessão remota ainda pendente"))
        } else {
            backendContract.publishLocation(emergencyId, taggedSample)
        }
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

        if (allowDemoMock) {
            notificationController.showDemoSosNotification(
                emergencyId = emergencyId,
                hasSimulatedSample = true,
            )
        } else if (newAccepted == 1) {
            serviceController.startOrUpdateSosLocationService(
                emergencyId = emergencyId,
                statusText = "Capturando localização do smartphone associado durante a sessão SOS.",
            )
            notificationController.onRealLocationForegroundActive(
                emergencyId = emergencyId,
                hasValidSample = true,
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
        if (!isDemo) {
            serviceController.stopSosLocationService()
        }
        val snap = stateMachine.snapshot.value
        val activeEvtId = snap.activeEventId
        val emergencyId = snap.activeEmergencyId ?: activeEvtId?.let { "local-session-$it" } ?: "local-session"
        if (snap.isEmergencyActive && activeEvtId != null && activeEvtId !in closedEventIds) {
            notificationController.showDegradedSosNotification(
                emergencyId = emergencyId,
                sanitizedReason = reason,
                isSimulatedDemo = isDemo,
            )
        }
        _captureSnapshot.value = _captureSnapshot.value.copy(
            captureState = captureState,
            providerAvailability = availability,
            isUsingDemoMockProvider = isDemo,
            activeEmergencyId = emergencyId,
            statusNote = reason,
        )
        if (snap.activeEmergencyId != null) {
            persistDegradedSessionState(snap.activeEmergencyId, locationState)
            if (!isDemo) {
                scope.launch {
                    backendContract.syncSessionLocationState(snap.activeEmergencyId, locationState)
                }
            }
        }
    }

    private fun mapAvailabilityFailure(
        availability: PhoneLocationAvailability,
    ): Triple<PhoneLocationState, LocationCaptureState, String> = when (availability) {
        PhoneLocationAvailability.PERMISSION_DENIED -> Triple(
            PhoneLocationState.PERMISSION_DENIED,
            LocationCaptureState.DEGRADED_NO_PERMISSION,
            "Permissão de localização do smartphone negada; emergência mantida sem posição atual.",
        )

        PhoneLocationAvailability.PROVIDER_DISABLED -> Triple(
            PhoneLocationState.PROVIDER_DISABLED,
            LocationCaptureState.DEGRADED_PROVIDER_DISABLED,
            "GPS/localização do smartphone desativado; emergência mantida sem posição atual.",
        )

        else -> Triple(
            PhoneLocationState.UNAVAILABLE,
            LocationCaptureState.DEGRADED_UNAVAILABLE,
            "Provedor de localização do smartphone indisponível; emergência mantida.",
        )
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
            notificationController.clearAllSosNotifications()
        }
        _captureSnapshot.value = SosLocationCaptureSnapshot(
            captureState = LocationCaptureState.INACTIVE,
            providerAvailability = PhoneLocationAvailability.UNAVAILABLE,
            isUsingDemoMockProvider = false,
            activeEmergencyId = null,
            acceptedSamplesCount = 0,
            queuedOfflineSamplesCount = 0,
            statusNote = reason,
        )
    }
}
