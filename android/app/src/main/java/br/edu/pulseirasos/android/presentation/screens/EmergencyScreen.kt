package br.edu.pulseirasos.android.presentation.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import br.edu.pulseirasos.android.core.notification.SosNotificationMode
import br.edu.pulseirasos.android.domain.model.SosState
import br.edu.pulseirasos.android.presentation.ui.BadgeTone
import br.edu.pulseirasos.android.presentation.ui.InfoRow
import br.edu.pulseirasos.android.presentation.ui.SectionCard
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
) {
    var showCloseDialog by remember { mutableStateOf(false) }
    val snap = uiState.snapshot
    val locCap = uiState.locationCapture
    val sample = snap.lastPhoneLocationSample
    val isDegraded = snap.state == SosState.DEGRADED ||
            (snap.isEmergencyActive && !snap.hasValidPhoneLocation)

    if (showCloseDialog) {
        AlertDialog(
            onDismissRequest = { showCloseDialog = false },
            title = { Text("Confirmar encerramento da sessão SOS") },
            text = {
                Text(
                    "Ao confirmar, a captura de localização do smartphone será interrompida imediatamente, o link público será revogado e a retenção fixa de 96 horas após endedAt será aplicada.",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showCloseDialog = false
                        onConfirmClose()
                    },
                ) {
                    Text("Encerrar sessão")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCloseDialog = false }) {
                    Text("Cancelar")
                }
            },
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Emergência SOS (v1.2)", style = MaterialTheme.typography.titleLarge)

        SectionCard(
            title = "Estado da Sessão SOS",
            badge = {
                val tone = when {
                    snap.state == SosState.DEGRADED -> BadgeTone.WARNING
                    snap.isEmergencyActive -> BadgeTone.DANGER
                    snap.isTerminal -> BadgeTone.WARNING
                    else -> BadgeTone.INFO
                }
                StatusBadge(snap.state.name, tone)
            },
        ) {
            InfoRow("Evento SOS (event_id)", snap.activeEventId ?: "Nenhum")
            InfoRow("Sessão", snap.activeEmergencyId ?: "Não criada")
            InfoRow("Início da sessão", snap.sessionStartedAt?.toString() ?: "-")
            InfoRow("Nível de confirmação", snap.confirmationLevel?.name ?: "N/A")
            InfoRow("Estado do alerta", snap.alertDeliveryState.name)
            InfoRow("Transporte", uiState.bleStatus.transportModeLabel)
            InfoRow(
                "Natureza da sessão",
                if (snap.isSimulatedSession) "DEMO / MOCK (Simulação Local — Sem Alerta Real)" else "Operacional",
            )
            InfoRow(
                "Notificação SOS",
                when (uiState.notificationSnapshot.mode) {
                    SosNotificationMode.NONE -> "Inativa (fora de sessão SOS)"
                    SosNotificationMode.DEMO_SIMULATED_ACTIVE -> "DEMO / MOCK (notificação local visível na barra)"
                    SosNotificationMode.DEMO_SIMULATED_DEGRADED -> "DEMO / MOCK — Degradado (localização indisponível)"
                    SosNotificationMode.REAL_FOREGROUND_LOCATION_ACTIVE -> "Serviço de localização ativo (FGS location)"
                    SosNotificationMode.REAL_DEGRADED_NO_LOCATION -> "Degradado — localização indisponível"
                    SosNotificationMode.SUPPRESSED_BY_USER_SETTINGS -> "Suprimida por permissão/canal bloqueado"
                },
            )
            uiState.permissions.notificationWarningMessage?.let { warning ->
                Text(
                    text = "Notificações: $warning",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (isDegraded && snap.isEmergencyActive) {
                StatusBadge("MODO DEGRADADO — Sem localização válida atual", BadgeTone.WARNING)
            }
            if (snap.lastErrorReason != null) {
                Text(
                    text = "Detalhe diagnóstico: ${snap.lastErrorReason}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }

        SectionCard(
            title = "Localização do Smartphone Associado",
            badge = {
                val label = when {
                    sample?.isMock == true -> "DEMO / MOCK (SIMULADA)"
                    snap.hasValidPhoneLocation -> "POSIÇÃO REAL VÁLIDA"
                    else -> snap.phoneLocationState.name
                }
                val tone = when {
                    sample?.isMock == true -> BadgeTone.WARNING
                    snap.hasValidPhoneLocation -> BadgeTone.OK
                    else -> BadgeTone.WARNING
                }
                StatusBadge(label, tone)
            },
        ) {
            InfoRow(
                "Origem explícita",
                "SMARTPHONE ANDROID (PHONE — pode divergir da pulseira)",
            )
            InfoRow(
                "Permissão de localização",
                when {
                    uiState.permissions.fineLocationGranted -> "Precisa concedida (FINE)"
                    uiState.permissions.coarseLocationGranted -> "Aproximada concedida (COARSE)"
                    else -> "Negada / Pendente"
                },
            )
            InfoRow(
                "Provedor do sistema",
                if (uiState.connectivity.locationServicesEnabled) {
                    "Ativo (${locCap.providerAvailability.name})"
                } else {
                    "Desativado (${locCap.providerAvailability.name})"
                },
            )
            InfoRow("Estado da captura", locCap.captureState.name)
            InfoRow(
                "Disponibilidade da última posição",
                when {
                    sample == null -> "Indisponível"
                    sample.isMock -> "Simulada (DEMO / MOCK — NÃO é posição real)"
                    else -> "Disponível (seq=${snap.lastLocationSequence ?: "-"})"
                },
            )
            InfoRow(
                "Precisão",
                sample?.accuracyMeters?.let { "± %.1f m".format(it) } ?: "Indisponível",
            )
            InfoRow("Horário de captura (provedor)", sample?.capturedAt?.toString() ?: "-")
            InfoRow("Horário de recebimento (app)", sample?.receivedAt?.toString() ?: "-")
            InfoRow(
                "Amostras aceitas / fila offline",
                "${locCap.acceptedSamplesCount} / ${locCap.queuedOfflineSamplesCount}"
            )
            Text(
                text = locCap.statusNote,
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = "AVISO OBRIGATÓRIO: A posição compartilhada pertence ao smartphone Android associado (coletada exclusivamente durante uma sessão SOS ativa) e pode não coincidir com a posição física da pulseira.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = onRefreshDiagnostics,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Atualizar estado de permissões e provedor")
            }
        }

        if (snap.isEmergencyActive) {
            Button(
                onClick = { showCloseDialog = true },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Encerrar sessão SOS e parar localização")
            }
        }

        if (uiState.allowSimulation) {
            SectionCard(
                title = "Ensaio Controlado (DEMO / MOCK)",
                badge = { StatusBadge("Sem Alerta Externo Real", BadgeTone.WARNING) },
            ) {
                Text(
                    text = "Permite testar o ciclo SOS simulado e emitir amostras explicitamente marcadas como DEMO/MOCK (nunca aceitas como localização real em produção).",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedButton(
                    onClick = onTriggerSimulatedBleSos,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Acionar SOS via Simulador (DEMO / MOCK)")
                }
                OutlinedButton(
                    onClick = onSimulatePhoneLocationSample,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Emitir posição simulada do Smartphone (DEMO / MOCK)")
                }
                if (uiState.lastActionFeedback != null) {
                    Text(
                        text = uiState.lastActionFeedback,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}
