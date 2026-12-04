package br.edu.pulseirasos.android.domain.statemachine

import br.edu.pulseirasos.android.domain.model.AlertDeliveryState
import br.edu.pulseirasos.android.domain.model.ConfirmationLevel
import br.edu.pulseirasos.android.domain.model.CoordinateRetentionPolicy
import br.edu.pulseirasos.android.domain.model.LocationValidationResult
import br.edu.pulseirasos.android.domain.model.PhoneLocationSample
import br.edu.pulseirasos.android.domain.model.PhoneLocationState
import br.edu.pulseirasos.android.domain.model.SosEvent
import br.edu.pulseirasos.android.domain.model.SosState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant

data class SosStateSnapshot(
    val state: SosState = SosState.IDLE,
    val armedDeviceId: String? = null,
    val activeEventId: String? = null,
    val activeEmergencyId: String? = null,
    val activeTrackingUrl: String? = null,
    val alertDeliveryState: AlertDeliveryState = AlertDeliveryState.NOT_REQUESTED,
    val confirmationLevel: ConfirmationLevel? = null,
    val phoneLocationState: PhoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
    val lastPhoneLocationSample: PhoneLocationSample? = null,
    val lastLocationSequence: Long? = null,
    val hasValidPhoneLocation: Boolean = false,
    val sessionStartedAt: Instant? = null,
    val lastTransitionAt: Instant? = null,
    val lastErrorReason: String? = null,
    val processedEventIds: Set<String> = emptySet(),
    val isSimulatedSession: Boolean = false,
) {
    val isEmergencyActive: Boolean
        get() = state in ACTIVE_EMERGENCY_STATES

    val isTerminal: Boolean
        get() = state in TERMINAL_STATES

    companion object {
        val ACTIVE_EMERGENCY_STATES: Set<SosState> = setOf(
            SosState.TRIGGER_RECEIVED,
            SosState.LOCAL_EVENT_SAVED,
            SosState.SESSION_CREATING,
            SosState.SESSION_CREATED,
            SosState.WAITING_LOCATION,
            SosState.ALERT_PENDING,
            SosState.ALERT_ACCEPTED,
            SosState.ALERT_SENT,
            SosState.ALERT_DELIVERED,
            SosState.TRACKING,
            SosState.DEGRADED,
            SosState.RETRY_PENDING,
        )

        val LOCATION_ACCEPTING_STATES: Set<SosState> = setOf(
            SosState.SESSION_CREATED,
            SosState.WAITING_LOCATION,
            SosState.ALERT_PENDING,
            SosState.ALERT_ACCEPTED,
            SosState.ALERT_SENT,
            SosState.ALERT_DELIVERED,
            SosState.TRACKING,
            SosState.DEGRADED,
            SosState.RETRY_PENDING,
        )

        val TERMINAL_STATES: Set<SosState> = setOf(
            SosState.CLOSED,
            SosState.EXPIRED,
            SosState.FAILED,
        )
    }
}

sealed interface SosAction {
    data class HydrateProcessedEventIds(val eventIds: Set<String>) : SosAction
    data class RestoreActiveSession(
        val emergencyId: String,
        val eventId: String,
        val deviceId: String?,
        val startedAt: Instant,
        val restoredState: SosState,
        val phoneLocationState: PhoneLocationState,
        val alertState: AlertDeliveryState,
        val confirmationLevel: ConfirmationLevel,
        val lastLocationSequence: Long?,
        val reasonNote: String?,
        val isSimulatedSession: Boolean,
        val trackingUrl: String? = null,
    ) : SosAction

    data class ArmMonitoring(val deviceId: String) : SosAction
    data object DisarmMonitoring : SosAction
    data class ReceiveSosTrigger(val event: SosEvent) : SosAction
    data class ConfirmLocalEventSaved(val eventId: String) : SosAction
    data class RequestRemoteSession(val eventId: String) : SosAction
    data class ConfirmSessionCreated(
        val emergencyId: String,
        val hasPhoneLocation: Boolean = false,
        val trackingUrl: String? = null,
    ) : SosAction

    data class UpdateAlertState(val alertState: AlertDeliveryState) : SosAction
    data class ReceivePhoneLocationSample(
        val sample: PhoneLocationSample,
        val allowMockInDemo: Boolean = false,
        val maxSampleAgeMs: Long = CoordinateRetentionPolicy.MAX_FRESH_SAMPLE_AGE_MS,
    ) : SosAction

    data class ReportLocationUnavailable(
        val locationState: PhoneLocationState,
        val reason: String,
    ) : SosAction

    data class MarkDegraded(val reason: String) : SosAction
    data class MarkRetryPending(
        val reason: String,
        val emergencyId: String? = null,
        val trackingUrl: String? = null,
    ) : SosAction

    data class PromoteOfflineSessionToRemote(
        val eventId: String,
        val emergencyId: String,
        val trackingUrl: String?,
        val alertState: AlertDeliveryState = AlertDeliveryState.ALERT_PENDING,
    ) : SosAction

    data class MarkFailed(val reason: String) : SosAction
    data object RequestCloseSession : SosAction
    data object ConfirmSessionClosed : SosAction
    data object MarkSessionExpired : SosAction
    data class ResetAfterTerminalState(val rearmMonitoring: Boolean) : SosAction
}

sealed interface SosTransitionResult {
    data class Applied(val snapshot: SosStateSnapshot) : SosTransitionResult
    data class IdempotentIgnored(val reason: String, val snapshot: SosStateSnapshot) : SosTransitionResult
    data class Rejected(val reason: String, val snapshot: SosStateSnapshot) : SosTransitionResult
}

/**
 * Máquina de estados SOS conforme `Docs/Pulseira_SOS_Android_v1.2.md` §7,
 * 100% livre de dependências do Android Framework (testável em JVM).
 */
class SosStateMachine(
    initialSnapshot: SosStateSnapshot = SosStateSnapshot(),
    private val clock: () -> Instant = { Instant.now() },
) {
    private val _snapshot = MutableStateFlow(initialSnapshot)
    val snapshot: StateFlow<SosStateSnapshot> = _snapshot.asStateFlow()

    @Synchronized
    fun dispatch(action: SosAction): SosTransitionResult {
        val current = _snapshot.value
        val now = clock()

        val result = when (action) {
            is SosAction.HydrateProcessedEventIds -> SosTransitionResult.Applied(
                current.copy(processedEventIds = current.processedEventIds + action.eventIds),
            )

            is SosAction.RestoreActiveSession -> handleRestoreActiveSession(current, action, now)
            is SosAction.ArmMonitoring -> handleArmMonitoring(current, action, now)
            SosAction.DisarmMonitoring -> handleDisarmMonitoring(current, now)
            is SosAction.ReceiveSosTrigger -> handleReceiveSosTrigger(current, action, now)
            is SosAction.ConfirmLocalEventSaved -> handleConfirmLocalEventSaved(current, action, now)
            is SosAction.RequestRemoteSession -> handleRequestRemoteSession(current, action, now)
            is SosAction.ConfirmSessionCreated -> handleConfirmSessionCreated(current, action, now)
            is SosAction.UpdateAlertState -> handleUpdateAlertState(current, action, now)
            is SosAction.ReceivePhoneLocationSample -> handleReceivePhoneLocationSample(current, action, now)
            is SosAction.ReportLocationUnavailable -> handleReportLocationUnavailable(current, action, now)
            is SosAction.MarkDegraded -> handleMarkDegraded(current, action, now)
            is SosAction.MarkRetryPending -> handleMarkRetryPending(current, action, now)
            is SosAction.PromoteOfflineSessionToRemote -> handlePromoteOfflineSession(current, action, now)
            is SosAction.MarkFailed -> handleMarkFailed(current, action, now)
            SosAction.RequestCloseSession -> handleRequestCloseSession(current, now)
            SosAction.ConfirmSessionClosed -> handleConfirmSessionClosed(current, now)
            SosAction.MarkSessionExpired -> handleMarkSessionExpired(current, now)
            is SosAction.ResetAfterTerminalState -> handleReset(current, action, now)
        }

        if (result is SosTransitionResult.Applied) {
            _snapshot.value = result.snapshot
        }
        return result
    }

    private fun handleArmMonitoring(
        current: SosStateSnapshot,
        action: SosAction.ArmMonitoring,
        now: Instant,
    ): SosTransitionResult {
        if (action.deviceId.isBlank()) {
            return SosTransitionResult.Rejected("deviceId obrigatório para armar monitoramento", current)
        }
        if (current.state != SosState.IDLE && current.state != SosState.MONITORING) {
            return SosTransitionResult.Rejected(
                "Não é possível armar monitoramento no estado ${current.state}",
                current
            )
        }
        return SosTransitionResult.Applied(
            current.copy(
                state = SosState.MONITORING,
                armedDeviceId = action.deviceId,
                phoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
                lastTransitionAt = now,
                lastErrorReason = null,
            ),
        )
    }

    private fun handleDisarmMonitoring(current: SosStateSnapshot, now: Instant): SosTransitionResult {
        if (current.state != SosState.MONITORING && current.state != SosState.IDLE) {
            return SosTransitionResult.Rejected("Não é possível desarmar durante estado ${current.state}", current)
        }
        return SosTransitionResult.Applied(
            current.copy(
                state = SosState.IDLE,
                armedDeviceId = null,
                phoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
                lastTransitionAt = now,
                lastErrorReason = null,
            ),
        )
    }

    private fun handleReceiveSosTrigger(
        current: SosStateSnapshot,
        action: SosAction.ReceiveSosTrigger,
        now: Instant,
    ): SosTransitionResult {
        val event = action.event
        if (event.eventId.isBlank() ||
            event.eventId.startsWith("sos-app-") ||
            event.deviceId.isBlank() ||
            event.deviceId.equals("PULSEIRA-SMARTPHONE", ignoreCase = true) ||
            event.protocolVersion < 1 ||
            event.deviceSequence < 0
        ) {
            return SosTransitionResult.Rejected(
                "Evento SOS inválido (somente pulseira física associada pode iniciar SOS)",
                current
            )
        }
        if (event.eventId in current.processedEventIds) {
            return SosTransitionResult.IdempotentIgnored(
                "Evento ${event.eventId} já processado (idempotência)",
                current
            )
        }
        if (current.state != SosState.IDLE && current.state != SosState.MONITORING) {
            return SosTransitionResult.Rejected("Já existe uma emergência em andamento (${current.state})", current)
        }
        if (current.armedDeviceId != null && current.armedDeviceId != event.deviceId) {
            return SosTransitionResult.Rejected(
                "Evento rejeitado: dispositivo ${event.deviceId} não corresponde à pulseira associada",
                current
            )
        }

        return SosTransitionResult.Applied(
            current.copy(
                state = SosState.TRIGGER_RECEIVED,
                armedDeviceId = current.armedDeviceId ?: event.deviceId,
                activeEventId = event.eventId,
                activeEmergencyId = null,
                activeTrackingUrl = null,
                alertDeliveryState = AlertDeliveryState.NOT_REQUESTED,
                confirmationLevel = ConfirmationLevel.BLE_RECEIVED,
                phoneLocationState = PhoneLocationState.WAITING_PROVIDER,
                lastPhoneLocationSample = null,
                lastLocationSequence = null,
                hasValidPhoneLocation = event.locationAvailable == true,
                sessionStartedAt = now,
                lastTransitionAt = now,
                lastErrorReason = null,
                processedEventIds = current.processedEventIds + event.eventId,
                isSimulatedSession = event.isSimulatedDemo,
            ),
        )
    }

    private fun handleConfirmLocalEventSaved(
        current: SosStateSnapshot,
        action: SosAction.ConfirmLocalEventSaved,
        now: Instant,
    ): SosTransitionResult {
        if (current.state != SosState.TRIGGER_RECEIVED || current.activeEventId != action.eventId) {
            return SosTransitionResult.Rejected(
                "Transição para LOCAL_EVENT_SAVED inválida em ${current.state}",
                current
            )
        }
        return SosTransitionResult.Applied(
            current.copy(
                state = SosState.LOCAL_EVENT_SAVED,
                confirmationLevel = ConfirmationLevel.LOCAL_PERSISTED,
                lastTransitionAt = now,
            ),
        )
    }

    private fun handleRequestRemoteSession(
        current: SosStateSnapshot,
        action: SosAction.RequestRemoteSession,
        now: Instant,
    ): SosTransitionResult {
        if ((current.state != SosState.LOCAL_EVENT_SAVED && current.state != SosState.RETRY_PENDING) ||
            current.activeEventId != action.eventId
        ) {
            return SosTransitionResult.Rejected("Solicitação remota de sessão inválida em ${current.state}", current)
        }
        return SosTransitionResult.Applied(
            current.copy(
                state = SosState.SESSION_CREATING,
                lastTransitionAt = now,
                lastErrorReason = null,
            ),
        )
    }

    private fun handleConfirmSessionCreated(
        current: SosStateSnapshot,
        action: SosAction.ConfirmSessionCreated,
        now: Instant,
    ): SosTransitionResult {
        if (current.state != SosState.SESSION_CREATING || action.emergencyId.isBlank()) {
            return SosTransitionResult.Rejected("Confirmação de sessão inválida em ${current.state}", current)
        }
        val effectiveHasLoc = action.hasPhoneLocation || current.hasValidPhoneLocation
        val nextState = if (effectiveHasLoc) SosState.SESSION_CREATED else SosState.WAITING_LOCATION
        val locState = if (effectiveHasLoc) PhoneLocationState.VALID else current.phoneLocationState
        return SosTransitionResult.Applied(
            current.copy(
                state = nextState,
                activeEmergencyId = action.emergencyId,
                activeTrackingUrl = action.trackingUrl ?: current.activeTrackingUrl,
                alertDeliveryState = AlertDeliveryState.ALERT_PENDING,
                confirmationLevel = ConfirmationLevel.BACKEND_REGISTERED,
                phoneLocationState = locState,
                hasValidPhoneLocation = effectiveHasLoc,
                lastTransitionAt = now,
                lastErrorReason = null,
            ),
        )
    }

    private fun handleUpdateAlertState(
        current: SosStateSnapshot,
        action: SosAction.UpdateAlertState,
        now: Instant,
    ): SosTransitionResult {
        if (!current.isEmergencyActive && current.state != SosState.CLOSING) {
            return SosTransitionResult.Rejected("Sem sessão ativa para atualizar estado de alerta", current)
        }
        val newConfirmation = when (action.alertState) {
            AlertDeliveryState.ALERT_ACCEPTED -> maxOfConfirmation(
                current.confirmationLevel,
                ConfirmationLevel.PROVIDER_ACCEPTED
            )

            AlertDeliveryState.ALERT_SENT -> maxOfConfirmation(
                current.confirmationLevel,
                ConfirmationLevel.MESSAGE_SENT
            )

            AlertDeliveryState.ALERT_DELIVERED -> maxOfConfirmation(
                current.confirmationLevel,
                ConfirmationLevel.MESSAGE_DELIVERED
            )

            else -> current.confirmationLevel
        }
        return SosTransitionResult.Applied(
            current.copy(
                alertDeliveryState = action.alertState,
                confirmationLevel = newConfirmation,
                lastTransitionAt = now,
            ),
        )
    }

    private fun handleReceivePhoneLocationSample(
        current: SosStateSnapshot,
        action: SosAction.ReceivePhoneLocationSample,
        now: Instant,
    ): SosTransitionResult {
        if (current.state !in SosStateSnapshot.LOCATION_ACCEPTING_STATES) {
            return SosTransitionResult.Rejected(
                "Localização do telefone rejeitada fora de sessão SOS ativa (${current.state})",
                current
            )
        }
        val sample = action.sample
        val validation = sample.validate(allowMockInDemo = action.allowMockInDemo)
        if (validation is LocationValidationResult.Invalid) {
            return SosTransitionResult.Rejected(validation.reason, current)
        }
        if (sample.isStale(maxAgeMs = action.maxSampleAgeMs, referenceTime = sample.receivedAt)) {
            return SosTransitionResult.Rejected(
                "Amostra de localização antiga (stale) rejeitada como posição atual",
                current
            )
        }
        if (sample.sessionEventId != null && current.activeEventId != null && sample.sessionEventId != current.activeEventId) {
            return SosTransitionResult.Rejected("Amostra de localização pertence a outro event_id", current)
        }
        if (current.lastLocationSequence != null && sample.sequence <= current.lastLocationSequence) {
            return SosTransitionResult.IdempotentIgnored(
                "Amostra de localização duplicada ou regressiva (seq=${sample.sequence} <= ${current.lastLocationSequence})",
                current,
            )
        }

        val nextState = if (current.state == SosState.RETRY_PENDING) SosState.RETRY_PENDING else SosState.TRACKING
        return SosTransitionResult.Applied(
            current.copy(
                state = nextState,
                phoneLocationState = PhoneLocationState.VALID,
                lastPhoneLocationSample = sample,
                lastLocationSequence = sample.sequence,
                hasValidPhoneLocation = true,
                lastTransitionAt = now,
                lastErrorReason = if (nextState == SosState.RETRY_PENDING) current.lastErrorReason else null,
            ),
        )
    }

    private fun handleReportLocationUnavailable(
        current: SosStateSnapshot,
        action: SosAction.ReportLocationUnavailable,
        now: Instant,
    ): SosTransitionResult {
        if (!current.isEmergencyActive) {
            return SosTransitionResult.Rejected("Falha de localização só se aplica a emergência ativa", current)
        }
        // Preserva RETRY_PENDING caso o backend esteja offline; caso contrário transita para DEGRADED
        val nextState = if (current.state == SosState.RETRY_PENDING) SosState.RETRY_PENDING else SosState.DEGRADED
        return SosTransitionResult.Applied(
            current.copy(
                state = nextState,
                phoneLocationState = action.locationState,
                hasValidPhoneLocation = false,
                lastTransitionAt = now,
                lastErrorReason = action.reason,
            ),
        )
    }

    private fun handleMarkDegraded(
        current: SosStateSnapshot,
        action: SosAction.MarkDegraded,
        now: Instant,
    ): SosTransitionResult {
        if (!current.isEmergencyActive) {
            return SosTransitionResult.Rejected("Degradação só se aplica a emergência ativa", current)
        }
        return SosTransitionResult.Applied(
            current.copy(
                state = SosState.DEGRADED,
                lastTransitionAt = now,
                lastErrorReason = action.reason,
            ),
        )
    }

    private fun handleMarkRetryPending(
        current: SosStateSnapshot,
        action: SosAction.MarkRetryPending,
        now: Instant,
    ): SosTransitionResult {
        if (current.state != SosState.LOCAL_EVENT_SAVED && current.state != SosState.SESSION_CREATING && current.state != SosState.DEGRADED) {
            return SosTransitionResult.Rejected("RETRY_PENDING inválido a partir de ${current.state}", current)
        }
        return SosTransitionResult.Applied(
            current.copy(
                state = SosState.RETRY_PENDING,
                activeEmergencyId = action.emergencyId ?: current.activeEmergencyId,
                activeTrackingUrl = action.trackingUrl ?: current.activeTrackingUrl,
                lastTransitionAt = now,
                lastErrorReason = action.reason,
            ),
        )
    }

    private fun handlePromoteOfflineSession(
        current: SosStateSnapshot,
        action: SosAction.PromoteOfflineSessionToRemote,
        now: Instant,
    ): SosTransitionResult {
        if (!current.isEmergencyActive || current.activeEventId != action.eventId || action.emergencyId.isBlank()) {
            return SosTransitionResult.Rejected("Promoção offline inválida em ${current.state}", current)
        }
        val nextState = when {
            current.hasValidPhoneLocation -> SosState.TRACKING
            current.phoneLocationState == PhoneLocationState.PERMISSION_DENIED ||
                current.phoneLocationState == PhoneLocationState.PROVIDER_DISABLED ||
                current.phoneLocationState == PhoneLocationState.UNAVAILABLE -> SosState.DEGRADED
            else -> SosState.WAITING_LOCATION
        }
        return SosTransitionResult.Applied(
            current.copy(
                state = nextState,
                activeEmergencyId = action.emergencyId,
                activeTrackingUrl = action.trackingUrl ?: current.activeTrackingUrl,
                alertDeliveryState = action.alertState,
                confirmationLevel = maxOfConfirmation(current.confirmationLevel, ConfirmationLevel.BACKEND_REGISTERED),
                lastTransitionAt = now,
                lastErrorReason = null,
            ),
        )
    }

    private fun handleMarkFailed(
        current: SosStateSnapshot,
        action: SosAction.MarkFailed,
        now: Instant,
    ): SosTransitionResult {
        if (!current.isEmergencyActive && current.state != SosState.CLOSING) {
            return SosTransitionResult.Rejected("FAILED inválido em ${current.state}", current)
        }
        return SosTransitionResult.Applied(
            current.copy(
                state = SosState.FAILED,
                activeTrackingUrl = null,
                phoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
                lastTransitionAt = now,
                lastErrorReason = action.reason,
            ),
        )
    }

    private fun handleRequestCloseSession(current: SosStateSnapshot, now: Instant): SosTransitionResult {
        if (!current.isEmergencyActive) {
            return SosTransitionResult.Rejected(
                "Não há sessão ativa para solicitar encerramento (${current.state})",
                current
            )
        }
        return SosTransitionResult.Applied(
            current.copy(
                state = SosState.CLOSING,
                activeTrackingUrl = null,
                phoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
                lastTransitionAt = now,
            ),
        )
    }

    private fun handleConfirmSessionClosed(current: SosStateSnapshot, now: Instant): SosTransitionResult {
        if (current.state != SosState.CLOSING) {
            return SosTransitionResult.Rejected("Encerramento definitivo exige estado CLOSING", current)
        }
        return SosTransitionResult.Applied(
            current.copy(
                state = SosState.CLOSED,
                activeTrackingUrl = null,
                phoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
                lastTransitionAt = now,
            ),
        )
    }

    private fun handleMarkSessionExpired(current: SosStateSnapshot, now: Instant): SosTransitionResult {
        if (!current.isEmergencyActive && current.state != SosState.CLOSING) {
            return SosTransitionResult.Rejected("Expiração inválida em ${current.state}", current)
        }
        return SosTransitionResult.Applied(
            current.copy(
                state = SosState.EXPIRED,
                activeTrackingUrl = null,
                phoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
                lastTransitionAt = now,
            ),
        )
    }

    private fun handleReset(
        current: SosStateSnapshot,
        action: SosAction.ResetAfterTerminalState,
        now: Instant,
    ): SosTransitionResult {
        if (!current.isTerminal) {
            return SosTransitionResult.Rejected(
                "Reset permitido somente após estado terminal (${current.state})",
                current
            )
        }
        val nextState = if (action.rearmMonitoring && current.armedDeviceId != null) {
            SosState.MONITORING
        } else {
            SosState.IDLE
        }
        val nextDeviceId = if (nextState == SosState.MONITORING) current.armedDeviceId else null

        return SosTransitionResult.Applied(
            SosStateSnapshot(
                state = nextState,
                armedDeviceId = nextDeviceId,
                phoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
                processedEventIds = current.processedEventIds,
                lastTransitionAt = now,
            ),
        )
    }

    private fun handleRestoreActiveSession(
        current: SosStateSnapshot,
        action: SosAction.RestoreActiveSession,
        now: Instant,
    ): SosTransitionResult {
        if (current.isEmergencyActive) {
            return SosTransitionResult.Rejected("Já existe uma sessão SOS ativa em memória", current)
        }
        if (action.restoredState !in SosStateSnapshot.ACTIVE_EMERGENCY_STATES) {
            return SosTransitionResult.Rejected(
                "Não é permitido restaurar estado não ativo (${action.restoredState})",
                current
            )
        }
        if (action.emergencyId.isBlank() || action.eventId.isBlank()) {
            return SosTransitionResult.Rejected("Identificadores de sessão inválidos na restauração", current)
        }
        return SosTransitionResult.Applied(
            current.copy(
                state = action.restoredState,
                armedDeviceId = action.deviceId ?: current.armedDeviceId,
                activeEventId = action.eventId,
                activeEmergencyId = action.emergencyId,
                activeTrackingUrl = action.trackingUrl,
                alertDeliveryState = action.alertState,
                confirmationLevel = action.confirmationLevel,
                phoneLocationState = action.phoneLocationState,
                lastPhoneLocationSample = null, // Nunca exibir coordenadas pré-reinício como atuais
                lastLocationSequence = action.lastLocationSequence,
                hasValidPhoneLocation = false,
                sessionStartedAt = action.startedAt,
                lastTransitionAt = now,
                lastErrorReason = action.reasonNote,
                processedEventIds = current.processedEventIds + action.eventId,
                isSimulatedSession = action.isSimulatedSession,
            ),
        )
    }

    private fun maxOfConfirmation(
        current: ConfirmationLevel?,
        candidate: ConfirmationLevel,
    ): ConfirmationLevel {
        if (current == null) return candidate
        return if (candidate.ordinal > current.ordinal) candidate else current
    }
}
