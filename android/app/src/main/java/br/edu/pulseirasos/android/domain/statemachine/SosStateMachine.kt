package br.edu.pulseirasos.android.domain.statemachine

import br.edu.pulseirasos.android.domain.model.AlertDeliveryState
import br.edu.pulseirasos.android.domain.model.ConfirmationLevel
import br.edu.pulseirasos.android.domain.model.GnssFixType
import br.edu.pulseirasos.android.domain.model.GnssSample
import br.edu.pulseirasos.android.domain.model.GnssValidationResult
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
    val alertDeliveryState: AlertDeliveryState = AlertDeliveryState.NOT_REQUESTED,
    val confirmationLevel: ConfirmationLevel? = null,
    val lastGnssSample: GnssSample? = null,
    val lastGnssSequence: Long? = null,
    val hasValidGnssFix: Boolean = false,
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
            SosState.WAITING_GNSS,
            SosState.ALERT_PENDING,
            SosState.ALERT_ACCEPTED,
            SosState.ALERT_SENT,
            SosState.ALERT_DELIVERED,
            SosState.TRACKING,
            SosState.DEGRADED,
            SosState.RETRY_PENDING,
        )

        val GNSS_ACCEPTING_STATES: Set<SosState> = setOf(
            SosState.SESSION_CREATED,
            SosState.WAITING_GNSS,
            SosState.TRACKING,
            SosState.DEGRADED,
        )

        val TERMINAL_STATES: Set<SosState> = setOf(
            SosState.CLOSED,
            SosState.EXPIRED,
            SosState.FAILED,
        )
    }
}

sealed interface SosAction {
    data class ArmMonitoring(val deviceId: String) : SosAction
    data object DisarmMonitoring : SosAction
    data class ReceiveSosTrigger(val event: SosEvent) : SosAction
    data class ConfirmLocalEventSaved(val eventId: String) : SosAction
    data class RequestRemoteSession(val eventId: String) : SosAction
    data class ConfirmSessionCreated(
        val emergencyId: String,
        val hasGnssFix: Boolean,
    ) : SosAction
    data class UpdateAlertState(val alertState: AlertDeliveryState) : SosAction
    data class ReceiveGnssSample(val sample: GnssSample) : SosAction
    data class MarkDegraded(val reason: String) : SosAction
    data class MarkRetryPending(val reason: String) : SosAction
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
 * Máquina de estados SOS livre de dependências do Android Framework (testável em JVM).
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
            is SosAction.ArmMonitoring -> handleArmMonitoring(current, action, now)
            SosAction.DisarmMonitoring -> handleDisarmMonitoring(current, now)
            is SosAction.ReceiveSosTrigger -> handleReceiveSosTrigger(current, action, now)
            is SosAction.ConfirmLocalEventSaved -> handleConfirmLocalEventSaved(current, action, now)
            is SosAction.RequestRemoteSession -> handleRequestRemoteSession(current, action, now)
            is SosAction.ConfirmSessionCreated -> handleConfirmSessionCreated(current, action, now)
            is SosAction.UpdateAlertState -> handleUpdateAlertState(current, action, now)
            is SosAction.ReceiveGnssSample -> handleReceiveGnssSample(current, action, now)
            is SosAction.MarkDegraded -> handleMarkDegraded(current, action, now)
            is SosAction.MarkRetryPending -> handleMarkRetryPending(current, action, now)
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
            return SosTransitionResult.Rejected("Não é possível armar monitoramento no estado ${current.state}", current)
        }
        return SosTransitionResult.Applied(
            current.copy(
                state = SosState.MONITORING,
                armedDeviceId = action.deviceId,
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
        if (event.eventId.isBlank() || event.deviceId.isBlank() || event.protocolVersion < 1 || event.deviceSequence < 0) {
            return SosTransitionResult.Rejected("Evento SOS inválido (campos obrigatórios ausentes ou fora de faixa)", current)
        }
        if (event.eventId in current.processedEventIds) {
            return SosTransitionResult.IdempotentIgnored("Evento ${event.eventId} já processado (idempotência)", current)
        }
        if (current.state != SosState.IDLE && current.state != SosState.MONITORING) {
            return SosTransitionResult.Rejected("Já existe uma emergência em andamento (${current.state})", current)
        }
        if (current.armedDeviceId != null && current.armedDeviceId != event.deviceId) {
            return SosTransitionResult.Rejected("Evento rejeitado: dispositivo ${event.deviceId} não corresponde à pulseira associada", current)
        }

        return SosTransitionResult.Applied(
            current.copy(
                state = SosState.TRIGGER_RECEIVED,
                armedDeviceId = current.armedDeviceId ?: event.deviceId,
                activeEventId = event.eventId,
                activeEmergencyId = null,
                alertDeliveryState = AlertDeliveryState.NOT_REQUESTED,
                confirmationLevel = ConfirmationLevel.BLE_RECEIVED,
                lastGnssSample = null,
                lastGnssSequence = null,
                hasValidGnssFix = event.gnssFixValid == true,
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
            return SosTransitionResult.Rejected("Transição para LOCAL_EVENT_SAVED inválida em ${current.state}", current)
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
        val nextState = if (action.hasGnssFix) SosState.SESSION_CREATED else SosState.WAITING_GNSS
        return SosTransitionResult.Applied(
            current.copy(
                state = nextState,
                activeEmergencyId = action.emergencyId,
                alertDeliveryState = AlertDeliveryState.ALERT_PENDING,
                confirmationLevel = ConfirmationLevel.BACKEND_REGISTERED,
                hasValidGnssFix = action.hasGnssFix,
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
            AlertDeliveryState.ALERT_ACCEPTED -> maxOfConfirmation(current.confirmationLevel, ConfirmationLevel.PROVIDER_ACCEPTED)
            AlertDeliveryState.ALERT_SENT -> maxOfConfirmation(current.confirmationLevel, ConfirmationLevel.MESSAGE_SENT)
            AlertDeliveryState.ALERT_DELIVERED -> maxOfConfirmation(current.confirmationLevel, ConfirmationLevel.MESSAGE_DELIVERED)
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

    private fun handleReceiveGnssSample(
        current: SosStateSnapshot,
        action: SosAction.ReceiveGnssSample,
        now: Instant,
    ): SosTransitionResult {
        if (current.state !in SosStateSnapshot.GNSS_ACCEPTING_STATES) {
            return SosTransitionResult.Rejected("Amostra GNSS rejeitada fora de sessão SOS ativa (${current.state})", current)
        }
        val sample = action.sample
        val validation = sample.validate()
        if (validation is GnssValidationResult.Invalid) {
            return SosTransitionResult.Rejected(validation.reason, current)
        }
        if (current.armedDeviceId != null && sample.deviceId != current.armedDeviceId) {
            return SosTransitionResult.Rejected("Amostra GNSS de dispositivo não associado (${sample.deviceId})", current)
        }
        if (sample.sessionEventId != null && current.activeEventId != null && sample.sessionEventId != current.activeEventId) {
            return SosTransitionResult.Rejected("Amostra GNSS pertence a outro event_id", current)
        }
        if (current.lastGnssSequence != null && sample.sequence <= current.lastGnssSequence) {
            return SosTransitionResult.IdempotentIgnored(
                "Amostra GNSS duplicada ou regressiva (seq=${sample.sequence} <= ${current.lastGnssSequence})",
                current,
            )
        }

        return SosTransitionResult.Applied(
            current.copy(
                state = SosState.TRACKING,
                lastGnssSample = sample,
                lastGnssSequence = sample.sequence,
                hasValidGnssFix = sample.fixType != GnssFixType.NO_FIX && sample.fixType != GnssFixType.UNKNOWN,
                lastTransitionAt = now,
                lastErrorReason = null,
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
                lastTransitionAt = now,
                lastErrorReason = action.reason,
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
                lastTransitionAt = now,
                lastErrorReason = action.reason,
            ),
        )
    }

    private fun handleRequestCloseSession(current: SosStateSnapshot, now: Instant): SosTransitionResult {
        if (!current.isEmergencyActive) {
            return SosTransitionResult.Rejected("Não há sessão ativa para solicitar encerramento (${current.state})", current)
        }
        return SosTransitionResult.Applied(
            current.copy(
                state = SosState.CLOSING,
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
            return SosTransitionResult.Rejected("Reset permitido somente após estado terminal (${current.state})", current)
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
                processedEventIds = current.processedEventIds,
                lastTransitionAt = now,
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
