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

    fun readinessTitle(
        status: ReadinessStatus,
        isSimulation: Boolean,
        isEmergencyActive: Boolean = false,
    ): String {
        if (isEmergencyActive) {
            return if (isSimulation) {
                "Emergência simulada em andamento"
            } else {
                "Emergência SOS em andamento"
            }
        }
        if (isSimulation) {
            return when (status) {
                ReadinessStatus.READY -> "Pronto para demonstração"
                ReadinessStatus.DEVICE_DISCONNECTED -> "Pulseira simulada desconectada"
                else -> "Modo demonstração ativo"
            }
        }
        return when (status) {
            ReadinessStatus.READY -> "Proteção pronta para uso"
            ReadinessStatus.NOT_READY -> "Configuração pendente"
            ReadinessStatus.BLUETOOTH_DISABLED -> "Bluetooth desligado"
            ReadinessStatus.DEVICE_DISCONNECTED -> "Pulseira desconectada"
            ReadinessStatus.LOCATION_UNAVAILABLE -> "Localização indisponível"
            ReadinessStatus.LOCATION_STALE -> "Localização desatualizada"
            ReadinessStatus.NETWORK_UNAVAILABLE -> "Sem conexão com a internet"
            ReadinessStatus.MONITORING_INTERRUPTED -> "Monitoramento interrompido"
        }
    }

    fun connectionStateLabel(state: ConnectionState, isSimulation: Boolean): String {
        if (isSimulation && state == ConnectionState.CONNECTED) {
            return "Conectada (Modo Demo)"
        }
        return when (state) {
            ConnectionState.DISCONNECTED -> "Desconectada"
            ConnectionState.CONNECTING -> "Conectando..."
            ConnectionState.CONNECTED -> "Conectada"
            ConnectionState.BONDED -> "Pareada no celular"
        }
    }

    fun sosStateLabel(state: SosState): String = when (state) {
        SosState.IDLE -> "Aguardando ativação"
        SosState.MONITORING -> "Monitoramento normal"
        SosState.TRIGGER_RECEIVED -> "Acionamento recebido da pulseira"
        SosState.LOCAL_EVENT_SAVED -> "Registro salvo no celular"
        SosState.SESSION_CREATING -> "Preparando atendimento"
        SosState.SESSION_CREATED -> "Atendimento iniciado"
        SosState.WAITING_LOCATION -> "Obtendo posição do celular"
        SosState.ALERT_PENDING -> "Aguardando processamento de envio"
        SosState.ALERT_ACCEPTED -> "Solicitação aceita pelo servidor"
        SosState.ALERT_SENT -> "Notificação enviada ao contato"
        SosState.ALERT_DELIVERED -> "Notificação entregue ao contato"
        SosState.TRACKING -> "Acompanhamento ativo"
        SosState.DEGRADED -> "Ativo sem localização disponível"
        SosState.RETRY_PENDING -> "Falha temporária de comunicação"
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
            return "Simulação local (DEMO): nenhuma mensagem real foi enviada aos contatos"
        }
        if (!isRealBackendConfigured) {
            return "Salvo somente no celular — envio externo aos contatos aguardando integração do servidor"
        }
        return when (alertState) {
            AlertDeliveryState.NOT_REQUESTED -> {
                if (confirmationLevel == ConfirmationLevel.LOCAL_PERSISTED ||
                    confirmationLevel == ConfirmationLevel.BLE_RECEIVED ||
                    confirmationLevel == ConfirmationLevel.BUTTON_TRIGGERED
                ) {
                    "Salvo no celular — ainda não enviado aos contatos"
                } else {
                    "Envio não solicitado"
                }
            }
            AlertDeliveryState.ALERT_PENDING -> "Registrado para envio ao contato pelo servidor"
            AlertDeliveryState.ALERT_ACCEPTED -> "Aceito pelo serviço de mensagens"
            AlertDeliveryState.ALERT_SENT -> "Mensagem encaminhada ao contato"
            AlertDeliveryState.ALERT_DELIVERED -> "Mensagem entregue ao contato"
            AlertDeliveryState.FAILED -> "Não foi possível enviar a notificação externa"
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
            PhoneLocationState.PERMISSION_DENIED -> "Permissão de localização pendente"
            PhoneLocationState.PROVIDER_DISABLED -> "GPS do celular desligado"
        }
    }

    fun locationCaptureStateLabel(state: LocationCaptureState): String = when (state) {
        LocationCaptureState.INACTIVE -> "Inativa fora de emergência"
        LocationCaptureState.STARTING -> "Iniciando captura no celular..."
        LocationCaptureState.CAPTURING -> "Capturando posição do celular"
        LocationCaptureState.DEGRADED_NO_PERMISSION -> "Sem permissão de localização"
        LocationCaptureState.DEGRADED_PROVIDER_DISABLED -> "GPS do celular desativado"
        LocationCaptureState.DEGRADED_UNAVAILABLE -> "Posição indisponível no momento"
        LocationCaptureState.DEGRADED_SERVICE_RESTRICTED -> "Captura limitada em segundo plano"
        LocationCaptureState.STOPPED -> "Captura encerrada"
    }

    fun eventProcessingLabel(state: SosEventProcessingState): String = when (state) {
        SosEventProcessingState.TRIGGER_RECEIVED -> "Acionamento recebido"
        SosEventProcessingState.LOCAL_EVENT_SAVED -> "Salvo neste celular"
        SosEventProcessingState.SESSION_CREATING -> "Iniciando sessão"
        SosEventProcessingState.SESSION_CREATED -> "Sessão registrada"
        SosEventProcessingState.FAILED -> "Requer atenção"
    }

    fun pendingOperationLabel(type: PendingOperationType): String = when (type) {
        PendingOperationType.CREATE_SESSION -> "Registrar sessão de emergência"
        PendingOperationType.PUBLISH_PHONE_LOCATION -> "Enviar posição do celular"
        PendingOperationType.SEND_BLE_ACK -> "Confirmar recebimento à pulseira"
        PendingOperationType.CLOSE_SESSION -> "Registrar encerramento da sessão"
        PendingOperationType.PURGE_EXPIRED_COORDINATES -> "Limpar coordenadas expiradas"
    }

    fun pendingStatusLabel(status: PendingOperationStatus): String = when (status) {
        PendingOperationStatus.PENDING -> "Aguardando envio"
        PendingOperationStatus.IN_PROGRESS -> "Enviando"
        PendingOperationStatus.COMPLETED -> "Concluído"
        PendingOperationStatus.CANCELLED -> "Cancelado"
        PendingOperationStatus.FAILED -> "Falhou"
    }
}
