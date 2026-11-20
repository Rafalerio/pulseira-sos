package br.edu.pulseirasos.android.presentation.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import br.edu.pulseirasos.android.presentation.ui.BadgeTone
import br.edu.pulseirasos.android.presentation.ui.InfoRow
import br.edu.pulseirasos.android.presentation.ui.SectionCard
import br.edu.pulseirasos.android.presentation.ui.StatusBadge
import br.edu.pulseirasos.android.presentation.viewmodel.EmergencyUiState

@Composable
fun EmergencyScreen(
    uiState: EmergencyUiState,
    onSimulateTrigger: (withGnssFix: Boolean) -> Unit,
    onSimulateGnssSample: () -> Unit,
    onConfirmClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showCloseDialog by remember { mutableStateOf(false) }
    val snap = uiState.snapshot

    if (showCloseDialog) {
        AlertDialog(
            onDismissRequest = { showCloseDialog = false },
            title = { Text("Confirmar encerramento da sessão SOS") },
            text = {
                Text(
                    "Ao confirmar, a publicação de coordenadas será interrompida e o encerramento será solicitado ao backend.",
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
        Text("Emergência SOS", style = MaterialTheme.typography.titleLarge)

        SectionCard(
            title = "Estado da Sessão",
            badge = {
                val tone = when {
                    snap.isEmergencyActive -> BadgeTone.DANGER
                    snap.isTerminal -> BadgeTone.WARNING
                    else -> BadgeTone.INFO
                }
                StatusBadge(snap.state.name, tone)
            },
        ) {
            InfoRow("Evento BLE (idempotência)", snap.activeEventId ?: "Nenhum")
            InfoRow("Sessão remota", snap.activeEmergencyId ?: "Não criada")
            InfoRow("Nível de confirmação", snap.confirmationLevel?.name ?: "N/A")
            InfoRow("Estado do alerta", snap.alertDeliveryState.name)
            InfoRow(
                "Origem da sessão",
                if (snap.isSimulatedSession) "SIMULADA (DEMO)" else "Aguardando hardware BLE real",
            )
            if (snap.lastErrorReason != null) {
                Text(
                    text = "Último aviso: ${snap.lastErrorReason}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }

        SectionCard(
            title = "Telemetria GNSS da Pulseira",
            badge = {
                StatusBadge(
                    label = if (snap.hasValidGnssFix) "FIX VÁLIDO" else "SEM FIX / PENDENTE",
                    tone = if (snap.hasValidGnssFix) BadgeTone.OK else BadgeTone.WARNING,
                )
            },
        ) {
            val sample = snap.lastGnssSample
            InfoRow("Última sequência", snap.lastGnssSequence?.toString() ?: "-")
            InfoRow("Tipo de Fix", sample?.fixType?.name ?: "N/A")
            InfoRow("Precisão", sample?.accuracyMeters?.let { "± %.1f m".format(it) } ?: "-")
            InfoRow("Satélites", sample?.satellitesUsed?.toString() ?: "-")
            InfoRow("Capturado (UTC firmware)", sample?.capturedAtUtc?.toString() ?: "Não confirmado")
            InfoRow("Recebido (Android)", sample?.receivedAt?.toString() ?: "-")
            Text(
                text = "Observação: coordenadas não são exibidas no logcat e vêm somente do receptor GNSS embarcado.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (snap.isEmergencyActive) {
            Button(
                onClick = { showCloseDialog = true },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Solicitar encerramento da emergência")
            }
        }

        SectionCard(
            title = "Simulação Local (DEMO / Sem Hardware)",
            badge = { StatusBadge("Somente Teste Local", BadgeTone.WARNING) },
        ) {
            Text(
                text = "Estes controles simulam eventos da máquina de estados localmente no Room para validação da Etapa 02, sem envio real BLE ou WhatsApp.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = { onSimulateTrigger(true) },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Simular SOS (com fix)")
                }
                OutlinedButton(
                    onClick = { onSimulateTrigger(false) },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Simular SOS (sem fix)")
                }
            }
            OutlinedButton(
                onClick = onSimulateGnssSample,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Simular amostra GNSS da pulseira")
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
