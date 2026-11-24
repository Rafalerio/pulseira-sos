package br.edu.pulseirasos.android.presentation.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import br.edu.pulseirasos.android.presentation.ui.BadgeTone
import br.edu.pulseirasos.android.presentation.ui.InfoRow
import br.edu.pulseirasos.android.presentation.ui.SectionCard
import br.edu.pulseirasos.android.presentation.ui.StatusBadge
import br.edu.pulseirasos.android.presentation.viewmodel.HistoryUiState

@Composable
fun HistoryScreen(
    uiState: HistoryUiState,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Histórico Local e Outbox (Room v3)", style = MaterialTheme.typography.titleLarge)

        SectionCard(title = "Eventos SOS (${uiState.events.size})") {
            if (uiState.events.isEmpty()) {
                Text("Nenhum evento registrado localmente.", style = MaterialTheme.typography.bodyMedium)
            } else {
                uiState.events.forEach { evt ->
                    SectionCard(
                        title = evt.eventId,
                        badge = {
                            StatusBadge(
                                label = if (evt.isSimulatedDemo) "DEMO / MOCK" else evt.processingState.name,
                                tone = if (evt.isSimulatedDemo) BadgeTone.WARNING else BadgeTone.INFO,
                            )
                        },
                    ) {
                        InfoRow("Dispositivo (deviceId)", evt.deviceId)
                        InfoRow("Sequência BLE", evt.deviceSequence.toString())
                        InfoRow("Estado", evt.processingState.name)
                        InfoRow("Recebido em", evt.receivedAt.toString())
                        if (evt.lastError != null) {
                            InfoRow("Aviso", evt.lastError)
                        }
                    }
                }
            }
        }

        SectionCard(title = "Sessões Registradas (${uiState.sessions.size})") {
            if (uiState.sessions.isEmpty()) {
                Text("Nenhuma sessão registrada localmente.", style = MaterialTheme.typography.bodyMedium)
            } else {
                uiState.sessions.forEach { session ->
                    SectionCard(
                        title = session.emergencyId,
                        badge = {
                            StatusBadge(
                                label = if (session.isSimulatedDemo) "DEMO / MOCK" else session.sessionState.name,
                                tone = if (session.isSimulatedDemo) BadgeTone.WARNING else BadgeTone.INFO,
                            )
                        },
                    ) {
                        InfoRow("Evento", session.eventId)
                        InfoRow("Estado Sessão", session.sessionState.name)
                        InfoRow("Estado Alerta", session.alertState.name)
                        InfoRow("Localização Smartphone", session.phoneLocationState.name)
                        InfoRow("Link público", session.trackingUrl ?: "Revogado / Inativo")
                        InfoRow("Retenção coordenadas até", session.coordinateRetentionUntil?.toString() ?: "Sessão ativa")
                    }
                }
            }
        }

        SectionCard(title = "Fila Outbox (${uiState.pendingOperations.size})") {
            if (uiState.pendingOperations.isEmpty()) {
                Text("Nenhuma operação registrada na outbox.", style = MaterialTheme.typography.bodyMedium)
            } else {
                uiState.pendingOperations.forEach { op ->
                    SectionCard(
                        title = op.operationType.name,
                        badge = { StatusBadge(op.status.name, BadgeTone.WARNING) },
                    ) {
                        InfoRow("Idempotency Key", op.idempotencyKey)
                        InfoRow("Tentativas", op.attemptCount.toString())
                        InfoRow("Referência", op.payloadReference)
                    }
                }
            }
        }
    }
}
