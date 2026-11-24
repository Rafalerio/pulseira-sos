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
            InfoRow("Versão do Protocolo BLE", "v${cfg.protocolVersion}")
            InfoRow("Retenção de Coordenadas", "${cfg.coordinateRetentionHours}h após endedAt (fixa)")
            InfoRow("UUIDs BLE Físicos", if (cfg.bleContractConfigured) "Configurados" else "UNCONFIGURED")
        }

        SectionCard(title = "Diagnóstico de Permissões e Rádios") {
            InfoRow("BLUETOOTH_CONNECT", if (uiState.permissions.bluetoothConnectGranted) "Concedida" else "Pendente")
            InfoRow("POST_NOTIFICATIONS", if (uiState.permissions.postNotificationsGranted) "Concedida" else "Pendente")
            InfoRow("Fonte de Localização (v1.2)", "Smartphone Android (somente durante SOS — Etapa 04)")
            InfoRow("GPS na Pulseira?", "Não existe (Arduino Uno R3 sem GNSS)")
            InfoRow("Bluetooth ativo", if (uiState.connectivity.bluetoothEnabled) "Sim" else "Não")
            InfoRow("Internet ativa", if (uiState.connectivity.internetAvailable) "Sim" else "Não")
            OutlinedButton(onClick = onRefreshDiagnostics, modifier = Modifier.fillMaxWidth()) {
                Text("Atualizar diagnóstico")
            }
        }

        SectionCard(
            title = "Pendências Técnicas e de Hardware (Etapa 03)",
            badge = { StatusBadge("Documentadas", BadgeTone.WARNING) },
        ) {
            Text("• Seleção do módulo BLE externo para o Arduino Uno R3 (exige BLE Peripheral/GATT Server + Notify + Write; SPP clássico não atende)", style = MaterialTheme.typography.bodyMedium)
            Text("• Definição oficial dos UUIDs GATT (SOS_SERVICE, SOS_EVENT, DEVICE_STATUS, APP_COMMAND) e formato binário", style = MaterialTheme.typography.bodyMedium)
            Text("• Validação elétrica da bancada: pinagem real do Uno R3, transistor NPN T1, corrente do motor M1, diodo flyback e alimentação/bateria", style = MaterialTheme.typography.bodyMedium)
            Text("• Provedor de localização Android (FusedLocationProviderClient + FGS location) na Etapa 04", style = MaterialTheme.typography.bodyMedium)
            Text("• Integração Firebase Auth / Firestore / RTDB e gateway WhatsApp exclusivo no servidor", style = MaterialTheme.typography.bodyMedium)
        }
    }
}
