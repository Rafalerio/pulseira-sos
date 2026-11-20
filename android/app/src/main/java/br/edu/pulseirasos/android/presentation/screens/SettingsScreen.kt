package br.edu.pulseirasos.android.presentation.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import br.edu.pulseirasos.android.presentation.ui.BadgeTone
import br.edu.pulseirasos.android.presentation.ui.InfoRow
import br.edu.pulseirasos.android.presentation.ui.SectionCard
import br.edu.pulseirasos.android.presentation.ui.StatusBadge
import br.edu.pulseirasos.android.presentation.viewmodel.SettingsUiState

@Composable
fun SettingsScreen(
    uiState: SettingsUiState,
    onRefreshDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cfg = uiState.runtimeConfig

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Ajustes e Diagnóstico Técnico", style = MaterialTheme.typography.titleLarge)

        SectionCard(
            title = "Identificação da Build",
            badge = {
                StatusBadge(
                    label = cfg.buildModeLabel,
                    tone = if (cfg.isDemoMode) BadgeTone.WARNING else BadgeTone.INFO,
                )
            },
        ) {
            InfoRow("Versão do App", cfg.versionName)
            InfoRow("Application ID (dev)", cfg.applicationId)
            InfoRow("Versão do Protocolo", "v${cfg.protocolVersion}")
            InfoRow("Retenção de Coordenadas", "${cfg.coordinateRetentionHours}h (fixa)")
        }

        SectionCard(title = "Diagnóstico de Permissões e Rádios") {
            InfoRow("BLUETOOTH_CONNECT", if (uiState.permissions.bluetoothConnectGranted) "Concedida" else "Pendente")
            InfoRow("POST_NOTIFICATIONS", if (uiState.permissions.postNotificationsGranted) "Concedida" else "Pendente")
            InfoRow("GPS do smartphone usado?", "Não (proibido pela v1.1)")
            InfoRow("Bluetooth ativo", if (uiState.connectivity.bluetoothEnabled) "Sim" else "Não")
            InfoRow("Internet ativa", if (uiState.connectivity.internetAvailable) "Sim" else "Não")
            OutlinedButton(onClick = onRefreshDiagnostics, modifier = Modifier.fillMaxWidth()) {
                Text("Atualizar diagnóstico")
            }
        }

        SectionCard(
            title = "Pendências de Integração (Etapa 02)",
            badge = { StatusBadge("Aguardando Contratos", BadgeTone.WARNING) },
        ) {
            Text("• UUIDs de serviço/características BLE e codec binário Arduino", style = MaterialTheme.typography.bodyMedium)
            Text("• Companion Device Manager + FGS connectedDevice (etapas futuras)", style = MaterialTheme.typography.bodyMedium)
            Text("• Definição do applicationId oficial e registro no Firebase Console", style = MaterialTheme.typography.bodyMedium)
            Text("• Integração Firebase Auth (Google) + backend confiável no plano Spark", style = MaterialTheme.typography.bodyMedium)
            Text("• Integração WhatsApp Cloud API exclusivamente no servidor", style = MaterialTheme.typography.bodyMedium)
        }
    }
}
