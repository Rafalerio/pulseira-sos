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
import br.edu.pulseirasos.android.platform.EmergencyChannelState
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
        Text("Ajustes e Diagnóstico Técnico (v1.2)", style = MaterialTheme.typography.titleLarge)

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
            InfoRow("Versão do Protocolo Serial", "v${cfg.protocolVersion}")
            InfoRow("Retenção de Coordenadas", "${cfg.coordinateRetentionHours}h após endedAt (fixa)")
            InfoRow(
                "Transporte Bluetooth",
                "Classic SPP / RFCOMM (${if (cfg.bleContractConfigured) "Configurado" else "UNCONFIGURED"})"
            )
            InfoRow("UUID RFCOMM SPP", cfg.classicSppConfig.rfcommUuid?.toString() ?: "UNCONFIGURED")
        }

        SectionCard(title = "Diagnóstico de Permissões, Localização e Rádios") {
            InfoRow("BLUETOOTH_CONNECT", if (uiState.permissions.bluetoothConnectGranted) "Concedida" else "Pendente")
            InfoRow("POST_NOTIFICATIONS", if (uiState.permissions.postNotificationsGranted) "Concedida" else "Pendente")
            InfoRow(
                "Notificações do app",
                if (uiState.permissions.appNotificationsEnabled) "Habilitadas" else "Bloqueadas pelo usuário"
            )
            InfoRow(
                "Canal Emergência SOS",
                when (uiState.permissions.emergencyChannelState) {
                    EmergencyChannelState.ENABLED_HIGH -> "Ativo (Importância Alta — lvl ${uiState.permissions.emergencyChannelImportance})"
                    EmergencyChannelState.ENABLED_DOWNGRADED -> "Importância Reduzida (lvl ${uiState.permissions.emergencyChannelImportance})"
                    EmergencyChannelState.DISABLED_BY_USER -> "Desabilitado pelo usuário"
                    EmergencyChannelState.NOT_CREATED -> "Não registrado"
                },
            )
            uiState.permissions.notificationWarningMessage?.let { warning ->
                Text(
                    text = "Alerta de notificação: $warning",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            InfoRow("ACCESS_FINE_LOCATION", if (uiState.permissions.fineLocationGranted) "Concedida" else "Pendente")
            InfoRow(
                "ACCESS_COARSE_LOCATION",
                if (uiState.permissions.coarseLocationGranted) "Concedida" else "Pendente"
            )
            InfoRow(
                "Serviço de Localização",
                if (uiState.connectivity.locationServicesEnabled) "Ativo" else "Desativado"
            )
            InfoRow("Origem da Posição (v1.2)", "Smartphone Android (PHONE — somente durante SOS)")
            InfoRow("Bluetooth ativo", if (uiState.connectivity.bluetoothEnabled) "Sim" else "Não")
            InfoRow("Internet ativa", if (uiState.connectivity.internetAvailable) "Sim" else "Não")
            OutlinedButton(onClick = onRefreshDiagnostics, modifier = Modifier.fillMaxWidth()) {
                Text("Atualizar diagnóstico")
            }
        }

        SectionCard(
            title = "Dependências Externas de Integração",
            badge = { StatusBadge("Escopo de Software", BadgeTone.WARNING) },
        ) {
            Text(
                "• Validação em bancada com hardware físico Arduino Uno R3 + HC-06 (Bluetooth Classic SPP/RFCOMM e limite serial provisório de 256 bytes)",
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                "• Integração remota Firebase Auth / Firestore / RTDB e endpoint confiável de sessão",
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                "• Gateway de alerta WhatsApp Cloud API operado exclusivamente no servidor",
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}
