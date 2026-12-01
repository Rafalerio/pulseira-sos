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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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
    onSaveDevice: (deviceId: String, displayName: String, bluetoothAddress: String?, isSimulatedDemo: Boolean) -> Unit,
    onRemoveDevice: (deviceId: String) -> Unit,
    onRefreshBondedDevices: () -> Unit,
    onSelectSimulatorMode: (Boolean) -> Unit,
    onConnectTransport: () -> Unit,
    onDisconnectTransport: () -> Unit,
    onToggleFailNextAck: () -> Unit,
    onSimEmitValidSos: () -> Unit,
    onSimEmitDeviceStatus: () -> Unit,
    onSimEmitDuplicateSos: () -> Unit,
    onSimEmitRegressiveSeq: () -> Unit,
    onSimEmitMalformed: () -> Unit,
    onSimEmitIncompatibleVersion: () -> Unit,
    onSimEmitUnassociatedDevice: () -> Unit,
    onSimConnectionLoss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var deviceIdInput by remember { mutableStateOf("") }
    var displayNameInput by remember { mutableStateOf("") }
    var bluetoothAddressInput by remember { mutableStateOf("") }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Dispositivo e Conexão Bluetooth SPP", style = MaterialTheme.typography.titleLarge)

        SectionCard(
            title = "Estado do Transporte (Classic SPP / RFCOMM)",
            badge = {
                val label = when {
                    uiState.bleStatus.isSimulatedDemo -> "DEMO / MOCK"
                    uiState.bleStatus.phaseName == "ERROR" -> "ERROR"
                    uiState.bleStatus.isContractConfigured -> uiState.bleStatus.phaseName
                    else -> "UNCONFIGURED"
                }
                val tone = when {
                    uiState.bleStatus.isSimulatedDemo -> BadgeTone.WARNING
                    uiState.bleStatus.phaseName == "ERROR" -> BadgeTone.DANGER
                    uiState.bleStatus.phaseName == "READY" -> BadgeTone.OK
                    uiState.bleStatus.isContractConfigured -> BadgeTone.INFO
                    else -> BadgeTone.WARNING
                }
                StatusBadge(label, tone)
            },
        ) {
            InfoRow("Modo ativo", uiState.bleStatus.transportModeLabel)
            InfoRow("Fase da conexão", uiState.bleStatus.phaseName)
            InfoRow("Estado", uiState.bleStatus.connectionState.name)
            InfoRow("deviceId conectado", uiState.bleStatus.connectedDeviceId ?: "-")
            InfoRow("MAC Bluetooth (HC-06)", uiState.bleStatus.connectedBluetoothAddress ?: "Não conectado")
            InfoRow("ACKs enviados", uiState.bleStatus.acksSentCount.toString())
            InfoRow("Último ACK (event_id)", uiState.bleStatus.lastAckedEventId ?: "-")
            Text(uiState.bleStatus.statusNote, style = MaterialTheme.typography.bodyMedium)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onConnectTransport,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Conectar SPP")
                }
                OutlinedButton(
                    onClick = onDisconnectTransport,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Desconectar")
                }
            }
        }

        SectionCard(title = "Associar Pulseira HC-06 (Bluetooth Classic SPP)") {
            Text(
                text = "1. Pareie previamente o módulo HC-06 nas Configurações Bluetooth do Android (PIN padrão geralmente 1234).\n" +
                        "2. Selecione abaixo um dispositivo já pareado ou informe o endereço MAC.\n" +
                        "3. Associe esse MAC ao identificador lógico (deviceId) da pulseira e salve.\n" +
                        "4. Toque em Conectar SPP.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            OutlinedButton(
                onClick = onRefreshBondedDevices,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Atualizar dispositivos pareados")
            }

            if (uiState.bondedDevicesStatusMessage != null) {
                Text(
                    text = uiState.bondedDevicesStatusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            uiState.bondedDevices.forEach { bonded ->
                OutlinedButton(
                    onClick = {
                        bluetoothAddressInput = bonded.address
                        if (displayNameInput.isBlank()) {
                            displayNameInput = bonded.displayName
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("${bonded.displayName} (${bonded.address})")
                }
            }

            OutlinedTextField(
                value = deviceIdInput,
                onValueChange = { deviceIdInput = it },
                label = { Text("Identificador lógico (deviceId, ex.: PULSEIRA_001)") },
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
            OutlinedTextField(
                value = bluetoothAddressInput,
                onValueChange = { bluetoothAddressInput = it },
                label = { Text("Endereço MAC Bluetooth pareado (XX:XX:XX:XX:XX:XX)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = "O deviceId lógico identifica a pulseira no protocolo e no Room; ele é distinto do endereço MAC físico do HC-06.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = {
                        onSaveDevice(deviceIdInput, displayNameInput, bluetoothAddressInput, false)
                        deviceIdInput = ""
                        displayNameInput = ""
                        bluetoothAddressInput = ""
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Salvar local")
                }
                if (uiState.isSimulatorAvailable) {
                    OutlinedButton(
                        onClick = { onSaveDevice("DEMO-WRIST-001", "Pulseira Demo (MOCK)", null, true) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Criar Demo (MOCK)")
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

        if (uiState.isSimulatorAvailable) {
            SectionCard(
                title = "Simulador Local (DEMO / MOCK)",
                badge = { StatusBadge("Simulação Explícita", BadgeTone.WARNING) },
            ) {
                Text(
                    text = "AVISO: Simulador local sem rádio Bluetooth físico e sem envio de alertas reais.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Usar transporte Simulador DEMO/MOCK", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = uiState.isSimulatorSelected,
                        onCheckedChange = onSelectSimulatorMode,
                    )
                }
                if (uiState.isSimulatorSelected) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Falhar próximo envio de ACK", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = uiState.failNextAckWrite,
                            onCheckedChange = { onToggleFailNextAck() },
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(onClick = onSimEmitValidSos, modifier = Modifier.weight(1f)) {
                            Text("Emitir SOS válido")
                        }
                        OutlinedButton(onClick = onSimEmitDeviceStatus, modifier = Modifier.weight(1f)) {
                            Text("DEVICE_STATUS")
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(onClick = onSimEmitDuplicateSos, modifier = Modifier.weight(1f)) {
                            Text("Repetir duplicado")
                        }
                        OutlinedButton(onClick = onSimEmitRegressiveSeq, modifier = Modifier.weight(1f)) {
                            Text("Seq. regressiva")
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(onClick = onSimEmitMalformed, modifier = Modifier.weight(1f)) {
                            Text("Payload inválido")
                        }
                        OutlinedButton(onClick = onSimEmitIncompatibleVersion, modifier = Modifier.weight(1f)) {
                            Text("Versão v99")
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(onClick = onSimEmitUnassociatedDevice, modifier = Modifier.weight(1f)) {
                            Text("Disp. intruso")
                        }
                        OutlinedButton(onClick = onSimConnectionLoss, modifier = Modifier.weight(1f)) {
                            Text("Queda de link")
                        }
                    }
                    if (uiState.writtenAckFrames.isNotEmpty()) {
                        Text(
                            text = "Último ACK simulado enviado: ${uiState.writtenAckFrames.last()}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        SectionCard(title = "Diagnóstico Sanitizado do Enlace (${uiState.diagnostics.size})") {
            if (uiState.diagnostics.isEmpty()) {
                Text("Nenhum evento diagnóstico registrado.", style = MaterialTheme.typography.bodyMedium)
            } else {
                uiState.diagnostics.take(8).forEach { entry ->
                    Text(
                        text = "[${entry.category}] ${entry.message}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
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
                                label = if (device.isSimulatedDemo) "DEMO / MOCK" else device.connectionState.name,
                                tone = if (device.isSimulatedDemo) BadgeTone.WARNING else BadgeTone.INFO,
                            )
                        },
                    ) {
                        InfoRow("deviceId lógico", device.deviceId)
                        InfoRow("bluetoothAddress", device.bluetoothAddress ?: "UNCONFIGURED")
                        InfoRow("Principal", if (device.isPrimary) "Sim" else "Não")
                        InfoRow("Firmware", device.firmwareVersion ?: "Não informado")
                        InfoRow("Bateria", device.lastKnownBattery?.let { "$it%" } ?: "Não reportada")
                        InfoRow("Estado Localização Tel.", device.lastPhoneLocationState.name)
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
