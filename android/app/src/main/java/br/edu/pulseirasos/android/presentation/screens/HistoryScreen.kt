package br.edu.pulseirasos.android.presentation.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import br.edu.pulseirasos.android.domain.model.SosState
import br.edu.pulseirasos.android.presentation.theme.SosBorder
import br.edu.pulseirasos.android.presentation.theme.SosBrand
import br.edu.pulseirasos.android.presentation.theme.SosBrandDark
import br.edu.pulseirasos.android.presentation.theme.SosBrandSoft
import br.edu.pulseirasos.android.presentation.theme.SosTextPrimary
import br.edu.pulseirasos.android.presentation.theme.SosTextSecondary
import br.edu.pulseirasos.android.presentation.ui.BadgeTone
import br.edu.pulseirasos.android.presentation.ui.EmptyStateCard
import br.edu.pulseirasos.android.presentation.ui.ExpandableTechnicalSection
import br.edu.pulseirasos.android.presentation.ui.InfoRow
import br.edu.pulseirasos.android.presentation.ui.SectionCard
import br.edu.pulseirasos.android.presentation.ui.SosFormatters
import br.edu.pulseirasos.android.presentation.ui.StatusBadge
import br.edu.pulseirasos.android.presentation.viewmodel.HistoryUiState

private enum class HistoryTab {
    SESSIONS,
    EVENTS,
}

@Composable
fun HistoryScreen(
    uiState: HistoryUiState,
    modifier: Modifier = Modifier,
) {
    var selectedTab by remember { mutableStateOf(HistoryTab.SESSIONS) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Histórico", style = MaterialTheme.typography.titleLarge, color = SosTextPrimary)
        Text(
            text = "Acompanhe os acionamentos recebidos da pulseira e as sessões de emergência salvas neste celular.",
            style = MaterialTheme.typography.bodyMedium,
            color = SosTextSecondary,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HistoryFilterChip(
                selected = selectedTab == HistoryTab.SESSIONS,
                label = "Emergências (${uiState.sessions.size})",
                onClick = { selectedTab = HistoryTab.SESSIONS },
                modifier = Modifier.weight(1f),
            )
            HistoryFilterChip(
                selected = selectedTab == HistoryTab.EVENTS,
                label = "Acionamentos (${uiState.events.size})",
                onClick = { selectedTab = HistoryTab.EVENTS },
                modifier = Modifier.weight(1f),
            )
        }

        if (selectedTab == HistoryTab.SESSIONS) {
            if (uiState.sessions.isEmpty()) {
                EmptyStateCard(
                    icon = Icons.Rounded.History,
                    title = "Nenhuma emergência registrada",
                    description = "Quando uma sessão SOS real ou de demonstração for iniciada, o resumo com data, horário e status aparecerá aqui.",
                )
            } else {
                uiState.sessions.forEach { session ->
                    val isClosed = session.sessionState == SosState.CLOSED || session.sessionState == SosState.EXPIRED
                    SectionCard(
                        title = SosFormatters.formatTimestampPtBr(session.startedAt),
                        subtitle = SosFormatters.sosStateLabel(session.sessionState),
                        icon = if (isClosed) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
                        badge = {
                            if (session.isSimulatedDemo) {
                                StatusBadge("Simulação Demo", BadgeTone.DEMO, icon = Icons.Rounded.Science)
                            } else if (isClosed) {
                                StatusBadge("Encerrada", BadgeTone.NEUTRAL)
                            } else {
                                StatusBadge("Em andamento", BadgeTone.DANGER)
                            }
                        },
                    ) {
                        InfoRow(
                            "Início",
                            SosFormatters.formatTimestampPtBr(session.startedAt),
                        )
                        session.endedAt?.let { ended ->
                            InfoRow("Encerramento", SosFormatters.formatTimestampPtBr(ended))
                        }
                        InfoRow(
                            "Localização do celular",
                            SosFormatters.phoneLocationStateLabel(
                                state = session.phoneLocationState,
                                isMock = session.isSimulatedDemo,
                            ),
                        )
                        InfoRow(
                            "Envio aos contatos",
                            SosFormatters.alertStateHonestSummary(
                                alertState = session.alertState,
                                confirmationLevel = null,
                                isSimulatedSession = session.isSimulatedDemo,
                                isRealBackendConfigured = false,
                            ),
                        )
                        ExpandableTechnicalSection(
                            title = "Detalhes técnicos do registro",
                        ) {
                            InfoRow("Sessão (emergencyId)", session.emergencyId)
                            InfoRow("Evento (eventId)", session.eventId)
                            InfoRow("Estado interno", session.sessionState.name)
                            InfoRow("Estado do alerta", session.alertState.name)
                            InfoRow("Link público", session.trackingUrl ?: "Revogado / Inativo")
                            InfoRow(
                                "Retenção até",
                                session.coordinateRetentionUntil?.let { SosFormatters.formatTimestampPtBr(it) }
                                    ?: "Sessão em andamento",
                            )
                        }
                    }
                }
            }
        } else {
            if (uiState.events.isEmpty()) {
                EmptyStateCard(
                    icon = Icons.Rounded.Schedule,
                    title = "Nenhum acionamento recebido",
                    description = "Os sinais enviados pela pulseira (reais ou simulados) ficam registrados aqui com horário exato.",
                )
            } else {
                uiState.events.forEach { evt ->
                    SectionCard(
                        title = SosFormatters.formatTimestampPtBr(evt.receivedAt),
                        subtitle = SosFormatters.eventProcessingLabel(evt.processingState),
                        icon = Icons.Rounded.Warning,
                        badge = {
                            if (evt.isSimulatedDemo) {
                                StatusBadge("Simulação Demo", BadgeTone.DEMO, icon = Icons.Rounded.Science)
                            } else {
                                StatusBadge(
                                    label = SosFormatters.eventProcessingLabel(evt.processingState),
                                    tone = BadgeTone.INFO,
                                )
                            }
                        },
                    ) {
                        InfoRow("Pulseira", evt.deviceId)
                        InfoRow("Situação", SosFormatters.eventProcessingLabel(evt.processingState))
                        evt.lastError?.let { err ->
                            InfoRow("Observação", err)
                        }
                        ExpandableTechnicalSection(title = "Detalhes técnicos do acionamento") {
                            InfoRow("eventId", evt.eventId)
                            InfoRow("Sequência serial", evt.deviceSequence.toString())
                            InfoRow("Protocolo", "v${evt.protocolVersion}")
                            InfoRow("Processamento", evt.processingState.name)
                            evt.emergencyId?.let { InfoRow("emergencyId", it) }
                        }
                    }
                }
            }
        }

        ExpandableTechnicalSection(
            title = "Fila de sincronização e diagnóstico (${uiState.pendingOperations.size})",
            subtitle = "Operações locais aguardando confirmação do servidor ou da pulseira",
        ) {
            if (uiState.pendingOperations.isEmpty()) {
                Text(
                    text = "Nenhuma operação pendente na fila.",
                    style = MaterialTheme.typography.bodySmall,
                    color = SosTextSecondary,
                )
            } else {
                uiState.pendingOperations.forEach { op ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        border = BorderStroke(1.dp, SosBorder),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = SosFormatters.pendingOperationLabel(op.operationType),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = SosTextPrimary,
                                    modifier = Modifier.weight(1f),
                                )
                                StatusBadge(
                                    label = SosFormatters.pendingStatusLabel(op.status),
                                    tone = BadgeTone.WARNING,
                                )
                            }
                            InfoRow("Chave idempotente", op.idempotencyKey)
                            InfoRow("Tentativas", op.attemptCount.toString())
                            InfoRow("Referência", op.payloadReference)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryFilterChip(
    selected: Boolean,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, if (selected) SosBrand else SosBorder),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (selected) SosBrandSoft else Color.White,
            contentColor = if (selected) SosBrandDark else SosTextSecondary,
        ),
    ) {
        Text(text = label, style = MaterialTheme.typography.labelLarge)
    }
}
