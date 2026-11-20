package br.edu.pulseirasos.android.presentation.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
import br.edu.pulseirasos.android.presentation.viewmodel.DeviceUiState

@Composable
fun DeviceScreen(
    uiState: DeviceUiState,
    onSaveDevice: (deviceId: String, displayName: String, isSimulatedDemo: Boolean) -> Unit,
    onRemoveDevice: (deviceId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var deviceIdInput by remember { mutableStateOf("") }
    var displayNameInput by remember { mutableStateOf("") }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Dispositivo (Pulseira SOS)", style = MaterialTheme.typography.titleLarge)

        SectionCard(
            title = "Estado da Integração BLE",
            badge = { StatusBadge("Contrato Pendente", BadgeTone.WARNING) },
        ) {
            Text(uiState.bleStatus.statusNote, style = MaterialTheme.typography.bodyMedium)
            InfoRow("Conexão GATT", uiState.bleStatus.connectionState.name)
            Text(
                text = "UUIDs de serviço/características BLE e formato binário ainda aguardam contrato do firmware Arduino.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SectionCard(title = "Cadastrar Registro Local (Room)") {
            OutlinedTextField(
                value = deviceIdInput,
                onValueChange = { deviceIdInput = it },
                label = { Text("ID lógico (ex.: WRIST-001)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = displayNameInput,
                onValueChange = { displayNameInput = it },
                label = { Text("Nome de exibição") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = {
                        onSaveDevice(deviceIdInput, displayNameInput, false)
                        deviceIdInput = ""
                        displayNameInput = ""
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Salvar local")
                }
                if (uiState.isDemoMode) {
                    OutlinedButton(
                        onClick = { onSaveDevice("DEMO-WRIST-001", "Pulseira Demo Arduino", true) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Simular (DEMO)")
                    }
                }
            }
            if (uiState.feedbackMessage != null) {
                Text(
                    text = uiState.feedbackMessage,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        SectionCard(title = "Pulseiras Persistidas (${uiState.devices.size})") {
            if (uiState.devices.isEmpty()) {
                Text("Nenhuma pulseira salva no Room.", style = MaterialTheme.typography.bodyMedium)
            } else {
                uiState.devices.forEach { device ->
                    SectionCard(
                        title = device.displayName,
                        badge = {
                            StatusBadge(
                                label = if (device.isSimulatedDemo) "DEMO" else device.connectionState.name,
                                tone = if (device.isSimulatedDemo) BadgeTone.WARNING else BadgeTone.INFO,
                            )
                        },
                    ) {
                        InfoRow("ID", device.deviceId)
                        InfoRow("Principal", if (device.isPrimary) "Sim" else "Não")
                        InfoRow("Firmware", device.firmwareVersion ?: "Não informado")
                        InfoRow("Fix GNSS", device.lastGnssFixState.name)
                        OutlinedButton(
                            onClick = { onRemoveDevice(device.deviceId) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Remover associação local")
                        }
                    }
                }
            }
        }
    }
}
