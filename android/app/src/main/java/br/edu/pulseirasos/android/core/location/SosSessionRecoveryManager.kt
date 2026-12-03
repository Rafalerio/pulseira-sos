package br.edu.pulseirasos.android.core.location

import br.edu.pulseirasos.android.domain.model.ConfirmationLevel
import br.edu.pulseirasos.android.domain.model.EmergencySession
import br.edu.pulseirasos.android.domain.model.PhoneLocationAvailability
import br.edu.pulseirasos.android.domain.model.PhoneLocationProvider
import br.edu.pulseirasos.android.domain.model.PhoneLocationState
import br.edu.pulseirasos.android.domain.model.SosState
import br.edu.pulseirasos.android.domain.repository.DeviceRepository
import br.edu.pulseirasos.android.domain.repository.SosHistoryRepository
import br.edu.pulseirasos.android.domain.statemachine.SosAction
import br.edu.pulseirasos.android.domain.statemachine.SosStateMachine
import br.edu.pulseirasos.android.domain.statemachine.SosStateSnapshot
import kotlinx.coroutines.flow.first
import java.time.Instant

data class SessionRecoveryResult(
    val restoredEmergencyId: String?,
    val finalizedExpiredIds: List<String>,
    val finalizedClosingIds: List<String>,
    val purgedSamplesCount: Int,
)

/**
 * Reconcilia e recupera o estado SOS persistido na base local Room após recriação
 * de processo ou reinício de componente Android (`v1.2 §7.4`, `§8.2`, `§12.2`).
 *
 * REGRAS DE SEGURANÇA NA RECUPERAÇÃO:
 * 1. Sessões `CLOSED`, `EXPIRED` ou `FAILED` NUNCA são reativadas; seus `eventId` são
 *    hidratados na máquina de estados para preservar idempotência definitiva.
 * 2. Sessões em `CLOSING` ou com `expiresAt <= now` são finalizadas imediatamente
 *    (`endedAt = expiresAt` na expiração), com revogação imediata de `trackingUrl` e
 *    cálculo fixo `endedAt + 96 horas`.
 * 3. Sessões ativas e válidas são restauradas sem reutilizar coordenadas antigas como
 *    atuais; a captura de localização só retoma após validar permissões, estado do
 *    provedor e visibilidade/restrições do Android.
 */
class SosSessionRecoveryManager(
    private val historyRepository: SosHistoryRepository,
    private val deviceRepository: DeviceRepository,
    private val stateMachine: SosStateMachine,
    private val realLocationProvider: PhoneLocationProvider,
    private val foregroundStateProvider: AppForegroundStateProvider,
    private val demoLocationProvider: PhoneLocationProvider? = null,
    private val clock: () -> Instant = { Instant.now() },
) {
    suspend fun recoverAndReconcile(): SessionRecoveryResult {
        val now = clock()
        val events = runCatching { historyRepository.observeEvents().first() }.getOrDefault(emptyList())
        val sessions = runCatching { historyRepository.observeSessions().first() }.getOrDefault(emptyList())

        val allEventIds = (events.map { it.eventId } + sessions.map { it.eventId }).toSet()
        if (allEventIds.isNotEmpty()) {
            stateMachine.dispatch(SosAction.HydrateProcessedEventIds(allEventIds))
        }

        val finalizedExpiredIds = mutableListOf<String>()
        val finalizedClosingIds = mutableListOf<String>()
        val activeCandidates = mutableListOf<EmergencySession>()

        for (session in sessions) {
            when (session.sessionState) {
                SosState.CLOSED,
                SosState.EXPIRED,
                -> {
                    if (session.trackingUrl != null || session.coordinateRetentionUntil == null) {
                        historyRepository.finalizeSessionAndApplyRetention(
                            emergencyId = session.emergencyId,
                            closedOrExpiredAt = session.endedAt ?: now,
                            expiredByTimeout = session.sessionState == SosState.EXPIRED,
                        )
                    }
                }
                SosState.FAILED -> Unit
                SosState.CLOSING -> {
                    historyRepository.finalizeSessionAndApplyRetention(
                        emergencyId = session.emergencyId,
                        closedOrExpiredAt = session.endedAt ?: now,
                        expiredByTimeout = false,
                    )
                    finalizedClosingIds += session.emergencyId
                }
                else -> {
                    val isExpiredByClock = session.expiresAt != null && !now.isBefore(session.expiresAt)
                    if (isExpiredByClock) {
                        historyRepository.finalizeSessionAndApplyRetention(
                            emergencyId = session.emergencyId,
                            closedOrExpiredAt = now,
                            expiredByTimeout = true,
                        )
                        finalizedExpiredIds += session.emergencyId
                    } else if (session.sessionState in SosStateSnapshot.ACTIVE_EMERGENCY_STATES) {
                        activeCandidates += session
                    }
                }
            }
        }

        val purged = historyRepository.purgeExpiredCoordinates(now)

        if (activeCandidates.isEmpty()) {
            return SessionRecoveryResult(
                restoredEmergencyId = null,
                finalizedExpiredIds = finalizedExpiredIds,
                finalizedClosingIds = finalizedClosingIds,
                purgedSamplesCount = purged,
            )
        }

        val sortedCandidates = activeCandidates.sortedByDescending { it.startedAt }
        val latest = sortedCandidates.first()

        // Evita múltiplas sessões ativas órfãs simultâneas
        for (orphan in sortedCandidates.drop(1)) {
            historyRepository.finalizeSessionAndApplyRetention(
                emergencyId = orphan.emergencyId,
                closedOrExpiredAt = now,
                expiredByTimeout = false,
            )
            finalizedClosingIds += orphan.emergencyId
        }

        val associatedEvent = historyRepository.getEventById(latest.eventId)
        val deviceId = associatedEvent?.deviceId ?: deviceRepository.observePrimaryDevice().first()?.deviceId

        val availability = if (latest.isSimulatedDemo) {
            demoLocationProvider?.currentAvailability() ?: PhoneLocationAvailability.AVAILABLE
        } else {
            realLocationProvider.currentAvailability()
        }
        val inForeground = foregroundStateProvider.isAppInForeground()
        val canAutoCapture = latest.isSimulatedDemo ||
            (availability == PhoneLocationAvailability.AVAILABLE && inForeground)

        val failureLocState = when (availability) {
            PhoneLocationAvailability.PERMISSION_DENIED -> PhoneLocationState.PERMISSION_DENIED
            PhoneLocationAvailability.PROVIDER_DISABLED -> PhoneLocationState.PROVIDER_DISABLED
            PhoneLocationAvailability.UNAVAILABLE -> PhoneLocationState.UNAVAILABLE
            PhoneLocationAvailability.AVAILABLE -> PhoneLocationState.WAITING_PROVIDER
        }

        val (restoredState, restoredLocState, reason) = when {
            latest.sessionState == SosState.RETRY_PENDING -> Triple(
                SosState.RETRY_PENDING,
                if (canAutoCapture) PhoneLocationState.WAITING_PROVIDER else failureLocState,
                if (canAutoCapture) {
                    "Sessão SOS local recuperada aguardando sincronização remota."
                } else if (!inForeground && availability == PhoneLocationAvailability.AVAILABLE) {
                    "Sessão SOS recuperada em segundo plano; abra o aplicativo para retomar a localização do smartphone."
                } else {
                    "Sessão SOS local recuperada sem permissão ou provedor de localização ativo."
                },
            )
            canAutoCapture -> Triple(
                SosState.WAITING_LOCATION,
                PhoneLocationState.WAITING_PROVIDER,
                null,
            )
            else -> Triple(
                SosState.DEGRADED,
                failureLocState,
                if (!inForeground && availability == PhoneLocationAvailability.AVAILABLE) {
                    "Sessão SOS recuperada em segundo plano; abra o aplicativo para retomar a localização do smartphone."
                } else {
                    "Sessão SOS recuperada em modo degradado: permissão ou provedor de localização indisponível."
                },
            )
        }

        historyRepository.saveSession(
            latest.copy(
                sessionState = restoredState,
                phoneLocationState = restoredLocState,
                lastPhoneLocationState = restoredLocState,
            ),
        )

        val confirmationLevel = if (latest.emergencyId.startsWith("local-session-")) {
            ConfirmationLevel.LOCAL_PERSISTED
        } else {
            ConfirmationLevel.BACKEND_REGISTERED
        }

        stateMachine.dispatch(
            SosAction.RestoreActiveSession(
                emergencyId = latest.emergencyId,
                eventId = latest.eventId,
                deviceId = deviceId,
                startedAt = latest.startedAt,
                restoredState = restoredState,
                phoneLocationState = restoredLocState,
                alertState = latest.alertState,
                confirmationLevel = confirmationLevel,
                lastLocationSequence = latest.lastLocationSequence,
                reasonNote = reason,
                isSimulatedSession = latest.isSimulatedDemo,
                trackingUrl = latest.trackingUrl,
            ),
        )

        return SessionRecoveryResult(
            restoredEmergencyId = latest.emergencyId,
            finalizedExpiredIds = finalizedExpiredIds,
            finalizedClosingIds = finalizedClosingIds,
            purgedSamplesCount = purged,
        )
    }
}
