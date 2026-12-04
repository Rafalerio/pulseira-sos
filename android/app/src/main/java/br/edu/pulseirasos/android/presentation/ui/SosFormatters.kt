package br.edu.pulseirasos.android.presentation.ui

import br.edu.pulseirasos.android.domain.model.AlertDeliveryState
import br.edu.pulseirasos.android.domain.model.ConfirmationLevel
import br.edu.pulseirasos.android.domain.model.ConnectionState
import br.edu.pulseirasos.android.domain.model.LocationCaptureState
import br.edu.pulseirasos.android.domain.model.PendingOperationStatus
import br.edu.pulseirasos.android.domain.model.PendingOperationType
import br.edu.pulseirasos.android.domain.model.PhoneLocationState
import br.edu.pulseirasos.android.domain.model.ReadinessStatus
import br.edu.pulseirasos.android.domain.model.SosEventProcessingState
import br.edu.pulseirasos.android.domain.model.SosState
import br.edu.pulseirasos.android.domain.statemachine.SosStateSnapshot
import br.edu.pulseirasos.android.platform.EmergencyChannelState
import br.edu.pulseirasos.android.platform.PermissionSnapshot
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class SosVisualMode {
    NORMAL,
    PREPARING,
    ACTIVE,
    LOCATION_UNAVAILABLE,
    COMM_FAILURE,
    ENDED,
}

object SosFormatters {
    private val ptBrLocale = Locale("pt", "BR")
    private val timestampFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy 'às' HH:mm:ss", ptBrLocale)
    private val shortTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", ptBrLocale)

    fun resolveSosVisualMode(snapshot: SosStateSnapshot): SosVisualMode {
        return when (snapshot.state) {
            SosState.CLOSING,
            SosState.CLOSED,
            SosState.EXPIRED,
                -> SosVisualMode.ENDED

            SosState.RETRY_PENDING,
            SosState.FAILED,
                -> SosVisualMode.COMM_FAILURE

            SosState.TRIGGER_RECEIVED,
            SosState.LOCAL_EVENT_SAVED,
            SosState.SESSION_CREATING,
                -> SosVisualMode.PREPARING

            SosState.DEGRADED -> SosVisualMode.LOCATION_UNAVAILABLE

            SosState.IDLE,
            SosState.MONITORING,
                -> SosVisualMode.NORMAL

            else -> {
                if (snapshot.isEmergencyActive && !snapshot.hasValidPhoneLocation &&
                    snapshot.state != SosState.WAITING_LOCATION
                ) {
                    SosVisualMode.LOCATION_UNAVAILABLE
                } else if (snapshot.isEmergencyActive) {
                    SosVisualMode.ACTIVE
                } else {
                    SosVisualMode.NORMAL
                }
            }
        }
    }

    fun formatTimestampPtBr(
        instant: Instant?,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
        if (instant == null) return "Não registrado"
        return timestampFormatter.format(instant.atZone(zoneId))
    }

    fun formatShortTimePtBr(
        instant: Instant?,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
        if (instant == null) return "--:--"
        return shortTimeFormatter.format(instant.atZone(zoneId))
    }

    fun formatDurationPtBr(
        startedAt: Instant,
        endedAt: Instant?,
        now: Instant = Instant.now(),
    ): String {
        val end = endedAt ?: now
        val totalSeconds = ((end.toEpochMilli() - startedAt.toEpochMilli()) / 1000L).coerceAtLeast(0L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return when {
            hours > 0L -> "${hours} h ${minutes.toString().padStart(2, '0')} min"
            minutes > 0L -> "${minutes} min ${seconds.toString().padStart(2, '0')} s"
            else -> "${seconds} s"
        }
    }

    fun readinessTitle(
        status: ReadinessStatus,
        isSimulation: Boolean,
        isEmergencyActive: Boolean = false,
    ): String {
        if (isEmergencyActive) {
            return if (isSimulation) {
                "Emergência simulada ativa"
            } else {
                "Emergência SOS ativa"
            }
        }
        if (isSimulation) {
            return when (status) {
                ReadinessStatus.READY -> "Demonstração pronta"
                ReadinessStatus.DEVICE_DISCONNECTED -> "Pulseira simulada desconectada"
                else -> "Modo Demonstração"
            }
        }
        return when (status) {
            ReadinessStatus.READY -> "Tudo pronto"
            ReadinessStatus.NOT_READY -> "Configuração pendente"
            ReadinessStatus.BLUETOOTH_DISABLED -> "Bluetooth desligado"
            ReadinessStatus.DEVICE_DISCONNECTED -> "Pulseira desconectada"
            ReadinessStatus.LOCATION_UNAVAILABLE -> "Localização indisponível"
            ReadinessStatus.LOCATION_STALE -> "Localização desatualizada"
            ReadinessStatus.NETWORK_UNAVAILABLE -> "Sem internet"
            ReadinessStatus.MONITORING_INTERRUPTED -> "Monitoramento interrompido"
        }
    }

    fun connectionStateLabel(state: ConnectionState, isSimulation: Boolean): String {
        if (isSimulation && state == ConnectionState.CONNECTED) {
            return "Conectada (Demo)"
        }
        return when (state) {
            ConnectionState.DISCONNECTED -> "Pulseira desconectada"
            ConnectionState.CONNECTING -> "Conectando..."
            ConnectionState.CONNECTED -> "Conectada"
            ConnectionState.BONDED -> "Pareada no celular"
        }
    }

    fun notificationWarningUserFriendly(perms: PermissionSnapshot): String? = when {
        perms.postNotificationsRequired && !perms.postNotificationsGranted ->
            "Permita as notificações do aplicativo para ver avisos urgentes."

        !perms.appNotificationsEnabled ->
            "As notificações deste aplicativo estão bloqueadas nos ajustes do celular."

        perms.emergencyChannelState == EmergencyChannelState.DISABLED_BY_USER ->
            "O alerta sonoro de emergência foi desativado nos ajustes do celular."

        perms.emergencyChannelState == EmergencyChannelState.ENABLED_DOWNGRADED ->
            "Os avisos de emergência estão com prioridade reduzida nos ajustes do celular."

        else -> null
    }

    fun sosStateLabel(state: SosState): String = when (state) {
        SosState.IDLE -> "Monitoramento desligado"
        SosState.MONITORING -> "Monitoramento normal"
        SosState.TRIGGER_RECEIVED -> "Pedido de ajuda recebido"
        SosState.LOCAL_EVENT_SAVED -> "Pedido salvo no celular"
        SosState.SESSION_CREATING -> "Preparando atendimento"
        SosState.SESSION_CREATED -> "Atendimento iniciado"
        SosState.WAITING_LOCATION -> "Obtendo posição do celular"
        SosState.ALERT_PENDING -> "Aguardando envio"
        SosState.ALERT_ACCEPTED -> "Aceito para envio"
        SosState.ALERT_SENT -> "Notificação enviada ao contato"
        SosState.ALERT_DELIVERED -> "Notificação entregue ao contato"
        SosState.TRACKING -> "Acompanhamento ativo"
        SosState.DEGRADED -> "Ativo sem localização"
        SosState.RETRY_PENDING -> "Aguardando conexão"
        SosState.CLOSING -> "Encerrando atendimento"
        SosState.CLOSED -> "Sessão encerrada"
        SosState.EXPIRED -> "Sessão expirada"
        SosState.FAILED -> "Falha ao concluir registro"
    }

    /**
     * Garante transparência: nunca afirma envio aos contatos quando houve apenas persistência local
     * ou quando a sessão é simulada (DEMO).
     */
    fun alertStateHonestSummary(
        alertState: AlertDeliveryState,
        confirmationLevel: ConfirmationLevel?,
        isSimulatedSession: Boolean,
        isRealBackendConfigured: Boolean = false,
    ): String {
        if (isSimulatedSession) {
            return "Simulação local: nenhum e-mail real foi enviado aos contatos"
        }
        if (!isRealBackendConfigured) {
            return "Salvo somente no celular — envio de e-mail aos contatos aguardando integração do servidor"
        }
        return when (alertState) {
            AlertDeliveryState.NOT_REQUESTED -> {
                if (confirmationLevel == ConfirmationLevel.LOCAL_PERSISTED ||
                    confirmationLevel == ConfirmationLevel.BLE_RECEIVED ||
                    confirmationLevel == ConfirmationLevel.BUTTON_TRIGGERED
                ) {
                    "Salvo no celular — ainda não enviado por e-mail aos contatos"
                } else {
                    "Envio de e-mail não solicitado"
                }
            }

            AlertDeliveryState.ALERT_PENDING -> "Registrado no servidor — aguardando envio de e-mail ao contato"
            AlertDeliveryState.ALERT_ACCEPTED -> "Aceito pelo serviço de e-mail"
            AlertDeliveryState.ALERT_SENT -> "E-mail encaminhado ao provedor do contato"
            AlertDeliveryState.ALERT_DELIVERED -> "E-mail entregue ao contato de emergência"
            AlertDeliveryState.ALERT_FAILED,
            AlertDeliveryState.FAILED,
                -> "Falha ao enviar o e-mail de alerta ao contato"
        }
    }

    fun phoneLocationStateLabel(state: PhoneLocationState, isMock: Boolean = false): String {
        if (isMock) return "Posição simulada do celular (Demo)"
        return when (state) {
            PhoneLocationState.UNKNOWN -> "Não verificada"
            PhoneLocationState.INACTIVE_OUTSIDE_SOS -> "Inativa fora de emergência"
            PhoneLocationState.WAITING_PROVIDER -> "Buscando localização do celular"
            PhoneLocationState.VALID -> "Localização do celular disponível"
            PhoneLocationState.STALE -> "Última posição antiga"
            PhoneLocationState.UNAVAILABLE -> "Indisponível no momento"
            PhoneLocationState.PERMISSION_DENIED -> "Permita o acesso à localização"
            PhoneLocationState.PROVIDER_DISABLED -> "Ative a localização do celular"
        }
    }

    fun locationCaptureStateLabel(state: LocationCaptureState): String = when (state) {
        LocationCaptureState.INACTIVE -> "Inativa fora de emergência"
        LocationCaptureState.STARTING -> "Iniciando captura..."
        LocationCaptureState.CAPTURING -> "Capturando posição do celular"
        LocationCaptureState.DEGRADED_NO_PERMISSION -> "Permita o acesso à localização"
        LocationCaptureState.DEGRADED_PROVIDER_DISABLED -> "Ative a localização do celular"
        LocationCaptureState.DEGRADED_UNAVAILABLE -> "Posição indisponível no momento"
        LocationCaptureState.DEGRADED_SERVICE_RESTRICTED -> "Captura limitada em segundo plano"
        LocationCaptureState.STOPPED -> "Captura encerrada"
    }

    fun eventProcessingLabel(state: SosEventProcessingState): String = when (state) {
        SosEventProcessingState.TRIGGER_RECEIVED -> "Pedido recebido"
        SosEventProcessingState.LOCAL_EVENT_SAVED -> "Salvo no celular"
        SosEventProcessingState.SESSION_CREATING -> "Iniciando sessão"
        SosEventProcessingState.SESSION_CREATED -> "Atendimento registrado"
        SosEventProcessingState.FAILED -> "Requer atenção"
    }

    fun pendingOperationLabel(type: PendingOperationType): String = when (type) {
        PendingOperationType.CREATE_SESSION -> "Registrar sessão de emergência"
        PendingOperationType.PUBLISH_PHONE_LOCATION -> "Enviar posição do celular"
        PendingOperationType.SEND_BLE_ACK -> "Confirmar recebimento à pulseira"
        PendingOperationType.CLOSE_SESSION -> "Registrar encerramento da sessão"
        PendingOperationType.PURGE_EXPIRED_COORDINATES -> "Limpar dados expirados"
    }

    fun pendingStatusLabel(status: PendingOperationStatus): String = when (status) {
        PendingOperationStatus.PENDING -> "Aguardando envio"
        PendingOperationStatus.IN_PROGRESS -> "Enviando"
        PendingOperationStatus.COMPLETED -> "Concluído"
        PendingOperationStatus.CANCELLED -> "Cancelado"
        PendingOperationStatus.FAILED -> "Falhou"
    }
}
