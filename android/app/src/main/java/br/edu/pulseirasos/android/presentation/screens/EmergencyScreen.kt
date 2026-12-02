package br.edu.pulseirasos.android.presentation.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.LocationOff
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import br.edu.pulseirasos.android.core.notification.SosNotificationMode
import br.edu.pulseirasos.android.presentation.theme.SosAmber
import br.edu.pulseirasos.android.presentation.theme.SosAmberBorder
import br.edu.pulseirasos.android.presentation.theme.SosAmberLight
import br.edu.pulseirasos.android.presentation.theme.SosBlue
import br.edu.pulseirasos.android.presentation.theme.SosBlueBorder
import br.edu.pulseirasos.android.presentation.theme.SosBlueLight
import br.edu.pulseirasos.android.presentation.theme.SosBrand
import br.edu.pulseirasos.android.presentation.theme.SosBrandBorder
import br.edu.pulseirasos.android.presentation.theme.SosBrandSoft
import br.edu.pulseirasos.android.presentation.theme.SosDemo
import br.edu.pulseirasos.android.presentation.theme.SosGreen
import br.edu.pulseirasos.android.presentation.theme.SosGreenBorder
import br.edu.pulseirasos.android.presentation.theme.SosGreenLight
import br.edu.pulseirasos.android.presentation.theme.SosNeutral
import br.edu.pulseirasos.android.presentation.theme.SosNeutralBorder
import br.edu.pulseirasos.android.presentation.theme.SosNeutralLight
import br.edu.pulseirasos.android.presentation.theme.SosRed
import br.edu.pulseirasos.android.presentation.theme.SosRedBorder
import br.edu.pulseirasos.android.presentation.theme.SosRedLight
import br.edu.pulseirasos.android.presentation.theme.SosTextPrimary
import br.edu.pulseirasos.android.presentation.theme.SosTextSecondary
import br.edu.pulseirasos.android.presentation.ui.BadgeTone
import br.edu.pulseirasos.android.presentation.ui.ConfirmActionDialog
import br.edu.pulseirasos.android.presentation.ui.ExpandableTechnicalSection
import br.edu.pulseirasos.android.presentation.ui.FeedbackBanner
import br.edu.pulseirasos.android.presentation.ui.HeroStatusBanner
import br.edu.pulseirasos.android.presentation.ui.InfoRow
import br.edu.pulseirasos.android.presentation.ui.PrimaryActionButton
import br.edu.pulseirasos.android.presentation.ui.SecondaryActionButton
import br.edu.pulseirasos.android.presentation.ui.SectionCard
import br.edu.pulseirasos.android.presentation.ui.SosFormatters
import br.edu.pulseirasos.android.presentation.ui.SosVisualMode
import br.edu.pulseirasos.android.presentation.ui.StatusBadge
import br.edu.pulseirasos.android.presentation.viewmodel.EmergencyUiState

@Composable
fun EmergencyScreen(
    uiState: EmergencyUiState,
    onRefreshDiagnostics: () -> Unit,
    onTriggerSimulatedBleSos: () -> Unit,
    onSimulatePhoneLocationSample: () -> Unit,
    onConfirmClose: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenPermissions: () -> Unit = {},
) {
    var showCloseDialog by remember { mutableStateOf(false) }
    val snap = uiState.snapshot
    val locCap = uiState.locationCapture
    val sample = snap.lastPhoneLocationSample
    val visualMode = SosFormatters.resolveSosVisualMode(snap)
    val locationIssuePresent =
        !uiState.permissions.anyLocationPermissionGranted || !uiState.connectivity.locationServicesEnabled

    ConfirmActionDialog(
        visible = showCloseDialog,
        title = "Encerrar sessão de emergência?",
        message = "Ao confirmar, o compartilhamento e a coleta de localização do celular param imediatamente, qualquer link de acompanhamento é revogado e os registros seguem a retenção fixa de 96 horas.",
        confirmLabel = "Sim, encerrar SOS",
        onConfirm = {
            showCloseDialog = false
            onConfirmClose()
        },
        onDismiss = { showCloseDialog = false },
    )

    val heroMeta = when (visualMode) {
        SosVisualMode.NORMAL -> EmergencyHeroMeta(
            title = "Monitoramento tranquilo",
            description = "Nenhuma emergência em andamento. Quando você acionar o botão da pulseira, o celular iniciará o atendimento e começará a registrar sua posição.",
            badgeLabel = "Estado normal",
            tone = BadgeTone.OK,
            icon = Icons.Rounded.Shield,
            container = SosGreenLight,
            border = SosGreenBorder,
            accent = SosGreen,
            pulse = false,
        )

        SosVisualMode.PREPARING -> EmergencyHeroMeta(
            title = "Preparando atendimento SOS",
            description = "Acionamento recebido da pulseira. Salvando o registro de emergência no celular e iniciando a captura da posição.",
            badgeLabel = if (snap.isSimulatedSession) "Preparando (Demo)" else "Em preparação",
            tone = if (snap.isSimulatedSession) BadgeTone.DEMO else BadgeTone.INFO,
            icon = Icons.Rounded.Schedule,
            container = SosBlueLight,
            border = SosBlueBorder,
            accent = SosBlue,
            pulse = true,
        )

        SosVisualMode.ACTIVE -> EmergencyHeroMeta(
            title = if (snap.isSimulatedSession) "Emergência simulada ativa" else "Emergência SOS ativa",
            description = if (snap.isSimulatedSession) {
                "Demonstração em andamento. A posição simulada está sendo registrada localmente sem envio real aos contatos."
            } else {
                "Sessão de emergência em andamento. A localização deste smartphone está sendo acompanhada enquanto o SOS permanecer aberto."
            },
            badgeLabel = if (snap.isSimulatedSession) "SOS Simulado (Demo)" else "Emergência ativa",
            tone = if (snap.isSimulatedSession) BadgeTone.DEMO else BadgeTone.DANGER,
            icon = Icons.Rounded.Warning,
            container = SosBrandSoft,
            border = SosBrandBorder,
            accent = SosBrand,
            pulse = true,
        )

        SosVisualMode.LOCATION_UNAVAILABLE -> EmergencyHeroMeta(
            title = "Emergência ativa sem localização atual",
            description = "O pedido de ajuda está ativo, mas ainda não foi possível obter uma posição válida deste celular. Verifique se o GPS e as permissões estão liberados.",
            badgeLabel = "Localização indisponível",
            tone = BadgeTone.WARNING,
            icon = Icons.Rounded.LocationOff,
            container = SosAmberLight,
            border = SosAmberBorder,
            accent = SosAmber,
            pulse = true,
        )

        SosVisualMode.COMM_FAILURE -> EmergencyHeroMeta(
            title = "Falha na comunicação externa",
            description = "Não foi possível completar o envio pelo servidor no momento. Seu registro foi preservado neste aparelho para nova tentativa.",
            badgeLabel = "Falha de comunicação",
            tone = BadgeTone.DANGER,
            icon = Icons.Rounded.Error,
            container = SosRedLight,
            border = SosRedBorder,
            accent = SosRed,
            pulse = false,
        )

        SosVisualMode.ENDED -> EmergencyHeroMeta(
            title = "Sessão SOS encerrada",
            description = "O atendimento foi finalizado, a coleta de localização foi interrompida e o link de acompanhamento foi revogado.",
            badgeLabel = "Encerrada",
            tone = BadgeTone.NEUTRAL,
            icon = Icons.Rounded.CheckCircle,
            container = SosNeutralLight,
            border = SosNeutralBorder,
            accent = SosNeutral,
            pulse = false,
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Emergência SOS", style = MaterialTheme.typography.titleLarge, color = SosTextPrimary)

        HeroStatusBanner(
            title = heroMeta.title,
            description = heroMeta.description,
            badgeLabel = heroMeta.badgeLabel,
            badgeTone = heroMeta.tone,
            icon = heroMeta.icon,
            containerColor = heroMeta.container,
            borderColor = heroMeta.border,
            accentColor = heroMeta.accent,
            showConcentricPulse = heroMeta.pulse,
        ) {
            if (snap.isEmergencyActive) {
                InfoRow("Início", SosFormatters.formatTimestampPtBr(snap.sessionStartedAt))
                InfoRow("Situação", SosFormatters.sosStateLabel(snap.state))
                PrimaryActionButton(
                    text = "Encerrar emergência SOS",
                    icon = Icons.Rounded.Close,
                    containerColor = SosRed,
                    onClick = { showCloseDialog = true },
                )
            }
        }

        // Andamento transparente do atendimento e notificações
        SectionCard(
            title = "Situação do atendimento",
            icon = Icons.Rounded.Notifications,
            badge = {
                val badgeTone = when {
                    snap.isSimulatedSession -> BadgeTone.DEMO
                    snap.isEmergencyActive -> BadgeTone.WARNING
                    else -> BadgeTone.NEUTRAL
                }
                StatusBadge(
                    label = if (snap.isSimulatedSession) "Simulação Demo" else SosFormatters.sosStateLabel(snap.state),
                    tone = badgeTone,
                )
            },
        ) {
            InfoRow(
                "Notificação aos contatos",
                SosFormatters.alertStateHonestSummary(
                    alertState = snap.alertDeliveryState,
                    confirmationLevel = snap.confirmationLevel,
                    isSimulatedSession = snap.isSimulatedSession,
                    isRealBackendConfigured = uiState.isRealBackendConfigured,
                ),
            )
            InfoRow(
                "Aviso persistente no celular",
                when (uiState.notificationSnapshot.mode) {
                    SosNotificationMode.NONE -> "Desativado fora de SOS"
                    SosNotificationMode.DEMO_SIMULATED_ACTIVE -> "Visível na barra (Simulação Demo)"
                    SosNotificationMode.DEMO_SIMULATED_DEGRADED -> "Visível com aviso de falta de posição (Demo)"
                    SosNotificationMode.REAL_FOREGROUND_LOCATION_ACTIVE -> "Ativo na barra enquanto o SOS estiver aberto"
                    SosNotificationMode.REAL_DEGRADED_NO_LOCATION -> "Ativo com aviso de localização indisponível"
                    SosNotificationMode.SUPPRESSED_BY_USER_SETTINGS -> "Bloqueado nas configurações do Android"
                },
            )
            uiState.permissions.notificationWarningMessage?.let { warning ->
                FeedbackBanner(message = warning, tone = BadgeTone.WARNING)
            }
        }

        // Localização do Smartphone
        SectionCard(
            title = "Localização do celular",
            subtitle = "Coletada somente durante uma emergência ativa",
            icon = Icons.Rounded.Smartphone,
            badge = {
                val label = when {
                    sample?.isMock == true -> "Posição simulada (Demo)"
                    snap.hasValidPhoneLocation -> "Localização ativa"
                    !snap.isEmergencyActive -> "Inativa fora do SOS"
                    else -> "Aguardando sinal"
                }
                val tone = when {
                    sample?.isMock == true -> BadgeTone.DEMO
                    snap.hasValidPhoneLocation -> BadgeTone.OK
                    !snap.isEmergencyActive -> BadgeTone.NEUTRAL
                    else -> BadgeTone.WARNING
                }
                StatusBadge(label = label, tone = tone)
            },
        ) {
            InfoRow(
                "Estado atual",
                SosFormatters.phoneLocationStateLabel(
                    state = snap.phoneLocationState,
                    isMock = sample?.isMock == true,
                ),
            )
            InfoRow(
                "Captura no aparelho",
                SosFormatters.locationCaptureStateLabel(locCap.captureState),
            )
            InfoRow(
                "Última atualização",
                SosFormatters.formatTimestampPtBr(sample?.receivedAt),
            )
            sample?.accuracyMeters?.let { acc ->
                InfoRow("Precisão estimada", "± %.0f metros".format(acc))
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            ) {
                Text(
                    text = "Importante: a posição compartilhada vem deste smartphone Android e não da pulseira. Se você se afastar da pulseira, a localização enviada será a do telefone.",
                    style = MaterialTheme.typography.bodySmall,
                    color = SosTextSecondary,
                    modifier = Modifier.padding(12.dp),
                )
            }

            if (locationIssuePresent) {
                SecondaryActionButton(
                    text = "Revisar permissão de localização",
                    icon = Icons.Rounded.LocationOn,
                    onClick = onOpenPermissions,
                )
            }
            SecondaryActionButton(
                text = "Atualizar status de localização",
                icon = Icons.Rounded.Refresh,
                onClick = onRefreshDiagnostics,
            )
        }

        // Como funciona fora de emergência
        if (!snap.isEmergencyActive) {
            SectionCard(
                title = "Como funciona o acionamento",
                icon = Icons.Rounded.Shield,
            ) {
                Text(
                    text = "1. Pressione o botão na pulseira física (ou use a simulação abaixo).\n" +
                            "2. O aplicativo salva o pedido com segurança e ativa o acompanhamento da localização do celular.\n" +
                            "3. Quando você confirmar o encerramento aqui na tela, a captura de posição é interrompida imediatamente.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = SosTextSecondary,
                )
            }
        }

        // Bloco isolado de Simulação DEMO
        if (uiState.allowSimulation) {
            SectionCard(
                title = "Simulação de emergência (Modo Demo)",
                subtitle = "Teste todo o ciclo SOS sem hardware e sem enviar alertas reais",
                icon = Icons.Rounded.Science,
                iconTint = SosDemo,
                iconContainerColor = SosDemoLightColor(),
                badge = { StatusBadge("Sem alerta real", BadgeTone.DEMO) },
            ) {
                PrimaryActionButton(
                    text = if (snap.isEmergencyActive && snap.isSimulatedSession) {
                        "1. Emergência simulada em andamento"
                    } else {
                        "1. Simular acionamento SOS da pulseira"
                    },
                    icon = Icons.Rounded.PlayArrow,
                    enabled = !(snap.isEmergencyActive && snap.isSimulatedSession),
                    containerColor = SosDemo,
                    onClick = onTriggerSimulatedBleSos,
                )
                SecondaryActionButton(
                    text = "2. Simular nova localização do celular",
                    icon = Icons.Rounded.LocationOn,
                    enabled = snap.isEmergencyActive && snap.isSimulatedSession,
                    onClick = onSimulatePhoneLocationSample,
                )
                FeedbackBanner(message = uiState.lastActionFeedback, tone = BadgeTone.DEMO)
            }
        } else {
            FeedbackBanner(message = uiState.lastActionFeedback, tone = BadgeTone.INFO)
        }

        ExpandableTechnicalSection(
            title = "Detalhes técnicos da sessão",
            subtitle = "Identificadores internos, estado do provedor e contadores de fila",
        ) {
            InfoRow("event_id", snap.activeEventId ?: "-")
            InfoRow("emergency_id", snap.activeEmergencyId ?: "-")
            InfoRow("Estado máquina SOS", snap.state.name)
            InfoRow("Estado do alerta", snap.alertDeliveryState.name)
            InfoRow("Nível de confirmação", snap.confirmationLevel?.name ?: "N/A")
            InfoRow("Transporte", uiState.bleStatus.transportModeLabel)
            InfoRow("Disponibilidade provedor", locCap.providerAvailability.name)
            InfoRow("Captura", locCap.captureState.name)
            InfoRow("Amostras aceitas / fila", "${locCap.acceptedSamplesCount} / ${locCap.queuedOfflineSamplesCount}")
            Text(
                text = locCap.statusNote,
                style = MaterialTheme.typography.bodySmall,
                color = SosTextSecondary,
            )
            snap.lastErrorReason?.let { err ->
                Text(
                    text = "Motivo técnico: $err",
                    style = MaterialTheme.typography.bodySmall,
                    color = SosRed,
                )
            }
        }
    }
}

@Composable
private fun SosDemoLightColor(): Color = br.edu.pulseirasos.android.presentation.theme.SosDemoLight

private data class EmergencyHeroMeta(
    val title: String,
    val description: String,
    val badgeLabel: String,
    val tone: BadgeTone,
    val icon: ImageVector,
    val container: Color,
    val border: Color,
    val accent: Color,
    val pulse: Boolean,
)
