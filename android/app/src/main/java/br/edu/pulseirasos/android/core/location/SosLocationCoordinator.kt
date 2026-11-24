package br.edu.pulseirasos.android.core.location

import br.edu.pulseirasos.android.domain.model.CoordinateRetentionPolicy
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
import br.edu.pulseirasos.android.domain.model.SosState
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.concurrent.atomic.AtomicLong

sealed interface ServiceStartOutcome {
    data object Started : ServiceStartOutcome
    data class RestrictedByPlatform(val sanitizedReason: String) : ServiceStartOutcome
}

/**
 * Controlador desacoplado para o ciclo de vida dos Foreground Services Android (`v1.2 §5.1–5.3`).
 */
interface SosServiceController {
    fun startBleMonitoringService(deviceId: String): ServiceStartOutcome
    fun stopBleMonitoringService()
    fun startSosLocationService(emergencyId: String): ServiceStartOutcome
    fun stopSosLocationService()
}

object NoOpSosServiceController : SosServiceController {
    override fun startBleMonitoringService(deviceId: String): ServiceStartOutcome = ServiceStartOutcome.Started
    override fun stopBleMonitoringService() = Unit
    override fun startSosLocationService(emergencyId: String): ServiceStartOutcome = ServiceStartOutcome.Started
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
 * 1. NUNCA observa ou consulta `PhoneLocationProvider` antes de uma sessão SOS ativa.
 * 2. Falta de permissão, provedor desligado ou ausência de fix NÃO impedem o registro da sessão SOS.
 * 3. Cancela imediatamente a coleta e o Foreground Service `location` ao encerrar/expirar a sessão,
 *    aplicando retenção fixa `endedAt + 96h` (`endedAt = expiresAt` em expiração) e revogando
 *    `trackingUrl` no mesmo instante.
 * 4. Rejeita amostras simuladas (`isMock = true`) fora do fluxo explícito `DEMO / MOCK`, amostras
 *    antigas (*stale*) e amostras recebidas após o encerramento.
 * 5. NUNCA registra latitude ou longitude em logs ou mensagens de diagnóstico.
 */
class SosLocationCoordinator(
    private val stateMachine: SosStateMachine,
    private val realLocationProvider: PhoneLocationProvider,
    private val demoLocationProvider: FakePhoneLocationProvider? = null,
    private val deviceRepository: DeviceRepository,
    private val historyRepository: SosHistoryRepository,
    private val backendContract: EmergencyBackendContract,
    private val serviceController: SosServiceController = NoOpSosServiceController,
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

    private var stateWatcherJob: Job? = null
    private var activeCaptureJob: Job? = null
    private var capturingForEventId: String? = null
    private val sequenceGenerator = AtomicLong(0L)

    fun start() {
        if (stateWatcherJob != null) return
        stateWatcherJob = scope.launch {
            historyRepository.purgeExpiredCoordinates(clock())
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

    suspend fun requestCloseActiveSession(): Result<Unit> {
        val snap = stateMachine.snapshot.value
        val emergencyId = snap.activeEmergencyId ?: snap.activeEventId?.let { "local-session-$it" }
        val closeReq = stateMachine.dispatch(SosAction.RequestCloseSession)
        if (closeReq is SosTransitionResult.Rejected) {
            return Result.failure(IllegalStateException(closeReq.reason))
        }

        // Interrompe IMEDIATAMENTE captura e FGS de localização ao iniciar encerramento
        stopActiveLocationCapture(reason = "Sessão SOS encerrada; captura de localização interrompida.")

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
        val expRes = stateMachine.dispatch(SosAction.MarkSessionExpired)
        if (expRes is SosTransitionResult.Rejected) {
            return Result.failure(IllegalStateException(expRes.reason))
        }

        stopActiveLocationCapture(reason = "Sessão SOS expirada; captura de localização interrompida.")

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
        val shouldCapture = snap.state in SosStateSnapshot.LOCATION_ACCEPTING_STATES && snap.activeEventId != null
        if (!shouldCapture) {
            if (activeCaptureJob != null) {
                stopActiveLocationCapture(
                    reason = "Fora de sessão SOS ativa (${snap.state}); captura de localização desligada.",
                )
            }
            return
        }

        if (activeCaptureJob != null && capturingForEventId == snap.activeEventId) {
            return
        }

        stopActiveLocationCapture(reason = "Reiniciando captura para novo evento SOS.")
        startCaptureForSession(snap)
    }

    private fun startCaptureForSession(snap: SosStateSnapshot) {
        val eventId = snap.activeEventId ?: return
        val emergencyId = snap.activeEmergencyId ?: "local-session-$eventId"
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

        val serviceOutcome = if (!useDemoProvider) {
            serviceController.startSosLocationService(emergencyId)
        } else {
            ServiceStartOutcome.Started
        }

        val initialCaptureState = when (serviceOutcome) {
            ServiceStartOutcome.Started -> LocationCaptureState.STARTING
            is ServiceStartOutcome.RestrictedByPlatform -> {
                stateMachine.dispatch(SosAction.MarkDegraded(serviceOutcome.sanitizedReason))
                LocationCaptureState.DEGRADED_SERVICE_RESTRICTED
            }
        }

        _captureSnapshot.value = SosLocationCaptureSnapshot(
            captureState = initialCaptureState,
            providerAvailability = availability,
            isUsingDemoMockProvider = useDemoProvider,
            activeEmergencyId = emergencyId,
            acceptedSamplesCount = 0,
            queuedOfflineSamplesCount = 0,
            statusNote = when (serviceOutcome) {
                ServiceStartOutcome.Started -> if (useDemoProvider) {
                    "DEMO / MOCK: aguardando amostras simuladas da posição do smartphone."
                } else {
                    "Capturando localização do smartphone associado durante SOS ativo."
                }
                is ServiceStartOutcome.RestrictedByPlatform -> serviceOutcome.sanitizedReason
            },
        )

        activeCaptureJob = scope.launch {
            try {
                // Tenta última posição recente (nunca aceita coordenada antiga como atual)
                val recent = runCatching {
                    selectedProvider.lastKnownLocation(requestConfig.maxInitialAgeMs)
                }.getOrNull()
                if (recent != null) {
                    processIncomingSample(recent, eventId, useDemoProvider)
                }

                _captureSnapshot.value = _captureSnapshot.value.copy(
                    captureState = if (serviceOutcome is ServiceStartOutcome.RestrictedByPlatform) {
                        LocationCaptureState.DEGRADED_SERVICE_RESTRICTED
                    } else {
                        LocationCaptureState.CAPTURING
                    },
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

        // Publica ao backend quando disponível; caso contrário preserva na fila/outbox local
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
                retainUntil = null, // Calculado estritamente como endedAt + 96h no encerramento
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

        // Atualiza metadados de sessão e dispositivo sem duplicar latitude/longitude em PairedDevice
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
        stateMachine.dispatch(
            SosAction.ReportLocationUnavailable(
                locationState = locationState,
                reason = reason,
            ),
        )
        serviceController.stopSosLocationService()
        _captureSnapshot.value = _captureSnapshot.value.copy(
            captureState = captureState,
            providerAvailability = availability,
            isUsingDemoMockProvider = isDemo,
            statusNote = reason,
        )
        scope.launch {
            val primaryDevice = deviceRepository.observePrimaryDevice().first()
            if (primaryDevice != null) {
                deviceRepository.saveDevice(primaryDevice.copy(lastPhoneLocationState = locationState))
            }
            val emId = stateMachine.snapshot.value.activeEmergencyId
            if (emId != null) {
                val existing = historyRepository.getSessionById(emId)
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
    }

    private fun stopActiveLocationCapture(reason: String) {
        activeCaptureJob?.cancel()
        activeCaptureJob = null
        capturingForEventId = null
        serviceController.stopSosLocationService()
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
