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
import br.edu.pulseirasos.android.presentation.ui.BadgeTone
import br.edu.pulseirasos.android.presentation.ui.InfoRow
import br.edu.pulseirasos.android.presentation.ui.SectionCard
import br.edu.pulseirasos.android.presentation.ui.StatusBadge
import br.edu.pulseirasos.android.presentation.viewmodel.EmergencyUiState

@Composable
fun EmergencyScreen(
    uiState: EmergencyUiState,
    onTriggerSimulatedBleSos: () -> Unit,
    onSimulatePhoneLocationSample: () -> Unit,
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
                    "Ao confirmar, o compartilhamento de localização do smartphone associado será interrompido e o encerramento será registrado.",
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
            InfoRow("Evento BLE (event_id)", snap.activeEventId ?: "Nenhum")
            InfoRow("Sessão", snap.activeEmergencyId ?: "Não criada")
            InfoRow("Nível de confirmação", snap.confirmationLevel?.name ?: "N/A")
            InfoRow("Estado do alerta", snap.alertDeliveryState.name)
            InfoRow("Transporte BLE", uiState.bleStatus.transportModeLabel)
            InfoRow(
                "Origem da sessão",
                if (snap.isSimulatedSession) "DEMO / MOCK (Simulação Local — Sem Alerta Real)" else "Hardware BLE",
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
            title = "Localização do Smartphone Associado",
            badge = {
                StatusBadge(
                    label = snap.phoneLocationState.name,
                    tone = if (snap.hasValidPhoneLocation) BadgeTone.OK else BadgeTone.WARNING,
                )
            },
        ) {
            val sample = snap.lastPhoneLocationSample
            InfoRow("Origem da posição", sample?.origin?.name ?: "PHONE (Smartphone Android)")
            InfoRow("Provedor Android", sample?.provider ?: "Pendente (Etapa 04)")
            InfoRow("Última sequência", snap.lastLocationSequence?.toString() ?: "-")
            InfoRow("Precisão", sample?.accuracyMeters?.let { "± %.1f m".format(it) } ?: "-")
            InfoRow("Capturado (provedor)", sample?.capturedAt?.toString() ?: "-")
            InfoRow("Recebido (app)", sample?.receivedAt?.toString() ?: "-")
            Text(
                text = "AVISO v1.2: A pulseira (Arduino Uno R3) NÃO possui GPS. A posição é a do smartphone Android associado (exclusivamente durante SOS ativo) e pode não coincidir com a posição física da pulseira.",
                style = MaterialTheme.typography.bodySmall,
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

        if (uiState.allowSimulation) {
            SectionCard(
                title = "Ensaio Controlado (DEMO / MOCK)",
                badge = { StatusBadge("Sem Alerta Externo Real", BadgeTone.WARNING) },
            ) {
                Text(
                    text = "Dispara um SOS_EVENT pelo Simulador BLE (persistindo no Room antes do ACK) ou injeta uma amostra simulada de posição do telefone para validar transições de estado.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedButton(
                    onClick = onTriggerSimulatedBleSos,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Acionar SOS via Simulador BLE (DEMO / MOCK)")
                }
                OutlinedButton(
                    onClick = onSimulatePhoneLocationSample,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Simular amostra de posição do Smartphone (DEMO)")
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
