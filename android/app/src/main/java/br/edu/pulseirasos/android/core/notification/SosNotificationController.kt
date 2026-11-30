package br.edu.pulseirasos.android.core.notification

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class SosNotificationMode {
    NONE,
    DEMO_SIMULATED_ACTIVE,
    DEMO_SIMULATED_DEGRADED,
    REAL_FOREGROUND_LOCATION_ACTIVE,
    REAL_DEGRADED_NO_LOCATION,
    SUPPRESSED_BY_USER_SETTINGS,
}

sealed interface NotificationPostOutcome {
    data object Posted : NotificationPostOutcome
    data class Suppressed(val sanitizedReason: String) : NotificationPostOutcome
}

data class SosNotificationSnapshot(
    val mode: SosNotificationMode = SosNotificationMode.NONE,
    val activeEmergencyId: String? = null,
    val isSimulatedDemo: Boolean = false,
    val title: String? = null,
    val body: String? = null,
    val lastSuppressedReason: String? = null,
)

/**
 * Abstração própria para o ciclo de vida das notificações de emergência SOS,
 * desacoplada do provedor de localização e do `SosLocationForegroundService`.
 *
 * Regras:
 * - Sessões DEMO/MOCK publicam notificação local identificada como `DEMO / MOCK`
 *   sem iniciar `SosLocationForegroundService` e sem consultar o GPS real.
 * - Sessões reais refletem exclusivamente o estado efetivo do serviço/captura ou
 *   o modo degradado quando há restrição/ausência de localização.
 * - Qualquer encerramento ou expiração remove todas as notificações SOS imediatamente.
 */
interface SosNotificationController {
    val snapshot: StateFlow<SosNotificationSnapshot>

    fun showDemoSosNotification(emergencyId: String, hasSimulatedSample: Boolean): NotificationPostOutcome

    fun onRealLocationForegroundActive(emergencyId: String, hasValidSample: Boolean): NotificationPostOutcome

    fun showDegradedSosNotification(
        emergencyId: String,
        sanitizedReason: String,
        isSimulatedDemo: Boolean,
    ): NotificationPostOutcome

    fun clearAllSosNotifications()
}

object NoOpSosNotificationController : SosNotificationController {
    private val _snapshot = MutableStateFlow(SosNotificationSnapshot())
    override val snapshot: StateFlow<SosNotificationSnapshot> = _snapshot.asStateFlow()

    override fun showDemoSosNotification(
        emergencyId: String,
        hasSimulatedSample: Boolean,
    ): NotificationPostOutcome = NotificationPostOutcome.Posted

    override fun onRealLocationForegroundActive(
        emergencyId: String,
        hasValidSample: Boolean,
    ): NotificationPostOutcome = NotificationPostOutcome.Posted

    override fun showDegradedSosNotification(
        emergencyId: String,
        sanitizedReason: String,
        isSimulatedDemo: Boolean,
    ): NotificationPostOutcome = NotificationPostOutcome.Posted

    override fun clearAllSosNotifications() = Unit
}

class RecordingSosNotificationController(
    private val canPost: () -> Boolean = { true },
    private val suppressedReasonProvider: () -> String = { "Notificações bloqueadas pelo usuário" },
) : SosNotificationController {

    private val _snapshot = MutableStateFlow(SosNotificationSnapshot())
    override val snapshot: StateFlow<SosNotificationSnapshot> = _snapshot.asStateFlow()

    val history: MutableList<SosNotificationSnapshot> = mutableListOf()
    var clearCallsCount: Int = 0
        private set

    override fun showDemoSosNotification(
        emergencyId: String,
        hasSimulatedSample: Boolean,
    ): NotificationPostOutcome {
        if (!canPost()) {
            return recordSuppressed(emergencyId, isDemo = true)
        }
        val body = if (hasSimulatedSample) {
            "DEMO / MOCK: posição simulada processada localmente (sem compartilhamento real)."
        } else {
            "DEMO / MOCK: sessão simulada ativa (sem alerta real e sem serviço real de localização)."
        }
        return recordPosted(
            SosNotificationSnapshot(
                mode = SosNotificationMode.DEMO_SIMULATED_ACTIVE,
                activeEmergencyId = emergencyId,
                isSimulatedDemo = true,
                title = "DEMO / MOCK — Emergência SOS Simulada",
                body = body,
            ),
        )
    }

    override fun onRealLocationForegroundActive(
        emergencyId: String,
        hasValidSample: Boolean,
    ): NotificationPostOutcome {
        if (!canPost()) {
            return recordSuppressed(emergencyId, isDemo = false)
        }
        val body = if (hasValidSample) {
            "Capturando localização do smartphone associado durante a sessão SOS."
        } else {
            "Serviço de localização ativo — aguardando posição atual do smartphone."
        }
        return recordPosted(
            SosNotificationSnapshot(
                mode = SosNotificationMode.REAL_FOREGROUND_LOCATION_ACTIVE,
                activeEmergencyId = emergencyId,
                isSimulatedDemo = false,
                title = "Emergência SOS Ativa",
                body = body,
            ),
        )
    }

    override fun showDegradedSosNotification(
        emergencyId: String,
        sanitizedReason: String,
        isSimulatedDemo: Boolean,
    ): NotificationPostOutcome {
        if (!canPost()) {
            return recordSuppressed(emergencyId, isDemo = isSimulatedDemo)
        }
        val title = if (isSimulatedDemo) {
            "DEMO / MOCK — SOS Simulado (Localização Indisponível)"
        } else {
            "Emergência SOS Ativa — Localização Indisponível"
        }
        val body = if (isSimulatedDemo) {
            "DEMO / MOCK: sessão simulada mantida sem localização ($sanitizedReason)."
        } else {
            "Localização indisponível no momento; abra o aplicativo para verificar permissões/GPS."
        }
        return recordPosted(
            SosNotificationSnapshot(
                mode = if (isSimulatedDemo) {
                    SosNotificationMode.DEMO_SIMULATED_DEGRADED
                } else {
                    SosNotificationMode.REAL_DEGRADED_NO_LOCATION
                },
                activeEmergencyId = emergencyId,
                isSimulatedDemo = isSimulatedDemo,
                title = title,
                body = body,
            ),
        )
    }

    override fun clearAllSosNotifications() {
        clearCallsCount += 1
        val cleared = SosNotificationSnapshot(mode = SosNotificationMode.NONE)
        _snapshot.value = cleared
        history += cleared
    }

    private fun recordPosted(next: SosNotificationSnapshot): NotificationPostOutcome {
        _snapshot.value = next
        history += next
        return NotificationPostOutcome.Posted
    }

    private fun recordSuppressed(emergencyId: String, isDemo: Boolean): NotificationPostOutcome {
        val reason = suppressedReasonProvider()
        val suppressed = SosNotificationSnapshot(
            mode = SosNotificationMode.SUPPRESSED_BY_USER_SETTINGS,
            activeEmergencyId = emergencyId,
            isSimulatedDemo = isDemo,
            lastSuppressedReason = reason,
        )
        _snapshot.value = suppressed
        history += suppressed
        return NotificationPostOutcome.Suppressed(reason)
    }
}
