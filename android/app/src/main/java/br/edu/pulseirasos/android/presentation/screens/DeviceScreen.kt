package br.edu.pulseirasos.android.presentation.screens

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothConnected
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import br.edu.pulseirasos.android.domain.model.ConnectionState
import br.edu.pulseirasos.android.domain.model.PairedDevice
import br.edu.pulseirasos.android.presentation.theme.SosAmber
import br.edu.pulseirasos.android.presentation.theme.SosAmberBorder
import br.edu.pulseirasos.android.presentation.theme.SosAmberLight
import br.edu.pulseirasos.android.presentation.theme.SosBorder
import br.edu.pulseirasos.android.presentation.theme.SosBrand
import br.edu.pulseirasos.android.presentation.theme.SosBrandBorder
import br.edu.pulseirasos.android.presentation.theme.SosBrandSoft
import br.edu.pulseirasos.android.presentation.theme.SosDemo
import br.edu.pulseirasos.android.presentation.theme.SosDemoBorder
import br.edu.pulseirasos.android.presentation.theme.SosDemoLight
import br.edu.pulseirasos.android.presentation.theme.SosGreen
import br.edu.pulseirasos.android.presentation.theme.SosGreenBorder
import br.edu.pulseirasos.android.presentation.theme.SosGreenLight
import br.edu.pulseirasos.android.presentation.theme.SosNeutral
import br.edu.pulseirasos.android.presentation.theme.SosNeutralBorder
import br.edu.pulseirasos.android.presentation.theme.SosNeutralLight
import br.edu.pulseirasos.android.presentation.theme.SosRed
import br.edu.pulseirasos.android.presentation.theme.SosTextPrimary
import br.edu.pulseirasos.android.presentation.theme.SosTextSecondary
import br.edu.pulseirasos.android.presentation.ui.BadgeTone
import br.edu.pulseirasos.android.presentation.ui.ConfirmActionDialog
import br.edu.pulseirasos.android.presentation.ui.EmptyStateCard
import br.edu.pulseirasos.android.presentation.ui.ExpandableTechnicalSection
import br.edu.pulseirasos.android.presentation.ui.FeedbackBanner
import br.edu.pulseirasos.android.presentation.ui.HeroStatusBanner
import br.edu.pulseirasos.android.presentation.ui.InfoRow
import br.edu.pulseirasos.android.presentation.ui.PrimaryActionButton
import br.edu.pulseirasos.android.presentation.ui.SecondaryActionButton
import br.edu.pulseirasos.android.presentation.ui.SectionCard
import br.edu.pulseirasos.android.presentation.ui.SosFormatters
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
    onSetupAndConnectDemo: () -> Unit = {},
) {
    val context = LocalContext.current
    var deviceIdInput by remember { mutableStateOf("") }
    var displayNameInput by remember { mutableStateOf("") }
    var bluetoothAddressInput by remember { mutableStateOf("") }
    var devicePendingRemoval by remember { mutableStateOf<PairedDevice?>(null) }

    val primaryDevice = uiState.devices.firstOrNull { it.isPrimary } ?: uiState.devices.firstOrNull()
    val isConnected = uiState.bleStatus.connectionState == ConnectionState.CONNECTED
    val isConnecting = uiState.bleStatus.connectionState == ConnectionState.CONNECTING
    val isDemoActive = uiState.bleStatus.isSimulatedDemo || uiState.isSimulatorSelected

    ConfirmActionDialog(
        visible = devicePendingRemoval != null,
        title = "Remover pulseira associada?",
        message = "Ao remover \"${devicePendingRemoval?.displayName.orEmpty()}\", a conexão atual será encerrada e o aplicativo deixará de monitorar este aparelho até que você associe outra pulseira.",
        confirmLabel = "Remover pulseira",
        onConfirm = {
            devicePendingRemoval?.let { onRemoveDevice(it.deviceId) }
            devicePendingRemoval = null
        },
        onDismiss = { devicePendingRemoval = null },
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Sua pulseira", style = MaterialTheme.typography.titleLarge, color = SosTextPrimary)

        val (heroTitle, heroDesc, heroTone, heroIcon, heroBg, heroBorder, heroAccent) = when {
            isDemoActive && isConnected -> DeviceHeroMeta(
                "Pulseira simulada conectada",
                "Ambiente de demonstração ativo. Você pode simular um acionamento SOS sem usar hardware físico.",
                BadgeTone.DEMO,
                Icons.Rounded.Science,
                SosDemoLight,
                SosDemoBorder,
                SosDemo,
            )
            isDemoActive -> DeviceHeroMeta(
                "Modo Demonstração selecionado",
                "Conecte a pulseira simulada abaixo para testar eventos sem rádio Bluetooth.",
                BadgeTone.DEMO,
                Icons.Rounded.Science,
                SosDemoLight,
                SosDemoBorder,
                SosDemo,
            )
            primaryDevice == null -> DeviceHeroMeta(
                "Nenhuma pulseira associada",
                "Pareie a pulseira nas configurações Bluetooth do celular e selecione o aparelho abaixo.",
                BadgeTone.WARNING,
                Icons.Rounded.Watch,
                SosAmberLight,
                SosAmberBorder,
                SosAmber,
            )
            isConnected -> DeviceHeroMeta(
                "${primaryDevice.displayName} conectada",
                "Comunicação ativa por Bluetooth Classic. O celular está pronto para receber acionamentos SOS.",
                BadgeTone.OK,
                Icons.Rounded.BluetoothConnected,
                SosGreenLight,
                SosGreenBorder,
                SosGreen,
            )
            isConnecting -> DeviceHeroMeta(
                "Conectando à pulseira...",
                "Aguarde alguns instantes enquanto o celular estabelece contato com ${primaryDevice.displayName}.",
                BadgeTone.INFO,
                Icons.Rounded.Bluetooth,
                SosBrandSoft,
                SosBrandBorder,
                SosBrand,
            )
            else -> DeviceHeroMeta(
                "Pulseira desconectada",
                "Verifique se a pulseira está ligada e próxima ao celular, depois tente conectar novamente.",
                BadgeTone.NEUTRAL,
                Icons.Rounded.Bluetooth,
                SosNeutralLight,
                SosNeutralBorder,
                SosNeutral,
            )
        }

        HeroStatusBanner(
            title = heroTitle,
            description = heroDesc,
            badgeLabel = when {
                isDemoActive -> "Modo Demo"
                isConnected -> "Conectada"
                isConnecting -> "Conectando"
                primaryDevice != null -> "Desconectada"
                else -> "Não associada"
            },
            badgeTone = heroTone,
            icon = heroIcon,
            containerColor = heroBg,
            borderColor = heroBorder,
            accentColor = heroAccent,
        ) {
            if (primaryDevice != null) {
                InfoRow("Pulseira principal", primaryDevice.displayName)
                if (!primaryDevice.isSimulatedDemo) {
                    InfoRow("Endereço Bluetooth", primaryDevice.bluetoothAddress ?: "Não informado")
                }
                InfoRow(
                    "Bateria",
                    primaryDevice.lastKnownBattery?.let { "$it%" } ?: "Não informada pela pulseira",
                )
            }
            if (isConnected) {
                SecondaryActionButton(
                    text = "Desconectar pulseira",
                    onClick = onDisconnectTransport,
                )
            } else if (primaryDevice != null) {
                PrimaryActionButton(
                    text = if (isDemoActive) "Conectar pulseira simulada" else "Conectar à pulseira",
                    icon = Icons.Rounded.Bluetooth,
                    onClick = onConnectTransport,
                )
            }
        }

        FeedbackBanner(message = uiState.feedbackMessage, tone = BadgeTone.INFO)

        // Modo DEMO (Sem Hardware Físico)
        if (uiState.isSimulatorAvailable) {
            SectionCard(
                title = "Demonstração sem pulseira física",
                subtitle = "Use uma pulseira virtual para testar o aplicativo sem hardware",
                icon = Icons.Rounded.Science,
                iconTint = SosDemo,
                iconContainerColor = SosDemoLight,
                badge = {
                    StatusBadge(
                        label = if (uiState.isSimulatorSelected) "Ativo" else "Opcional",
                        tone = BadgeTone.DEMO,
                    )
                },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Usar pulseira simulada (Modo Demo)",
                            style = MaterialTheme.typography.labelLarge,
                            color = SosTextPrimary,
                        )
                        Text(
                            text = "Não usa rádio Bluetooth nem envia alertas reais aos contatos.",
                            style = MaterialTheme.typography.bodySmall,
                            color = SosTextSecondary,
                        )
                    }
                    Switch(
                        checked = uiState.isSimulatorSelected,
                        onCheckedChange = onSelectSimulatorMode,
                    )
                }

                if (!uiState.isSimulatorSelected || !isConnected || primaryDevice?.isSimulatedDemo != true) {
                    PrimaryActionButton(
                        text = "Preparar e conectar pulseira simulada",
                        icon = Icons.Rounded.PlayArrow,
                        containerColor = SosDemo,
                        onClick = onSetupAndConnectDemo,
                    )
                } else {
                    PrimaryActionButton(
                        text = "Simular aperto do botão SOS",
                        icon = Icons.Rounded.Warning,
                        onClick = onSimEmitValidSos,
                    )
                }
            }
        }

        // Associação Física Bluetooth Classic SPP
        SectionCard(
            title = "Associar pulseira física (Bluetooth Classic)",
            subtitle = "Para módulo HC-06 já pareado nas configurações do Android",
            icon = Icons.Rounded.Bluetooth,
        ) {
            Text(
                text = "1. Abra as Configurações Bluetooth do celular e pareie o módulo da pulseira (em módulos HC-06 a senha costuma ser 1234).\n" +
                    "2. Volte aqui, atualize os aparelhos pareados e toque no dispositivo da pulseira.\n" +
                    "3. Dê um nome fácil e um código identificador para finalizar.",
                style = MaterialTheme.typography.bodySmall,
                color = SosTextSecondary,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SecondaryActionButton(
                    text = "Abrir Bluetooth",
                    icon = Icons.AutoMirrored.Rounded.OpenInNew,
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
                SecondaryActionButton(
                    text = "Atualizar lista",
                    icon = Icons.Rounded.Refresh,
                    onClick = onRefreshBondedDevices,
                    modifier = Modifier.weight(1f),
                )
            }

            uiState.bondedDevicesStatusMessage?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = SosTextSecondary,
                )
            }

            if (uiState.bondedDevices.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    uiState.bondedDevices.forEach { bonded ->
                        val isSelected = bluetoothAddressInput.equals(bonded.address, ignoreCase = true)
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    bluetoothAddressInput = bonded.address
                                    if (displayNameInput.isBlank()) {
                                        displayNameInput = bonded.displayName
                                    }
                                    if (deviceIdInput.isBlank()) {
                                        deviceIdInput = "PULSEIRA_001"
                                    }
                                },
                            shape = RoundedCornerShape(14.dp),
                            color = if (isSelected) SosBrandSoft else MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, if (isSelected) SosBrandBorder else SosBorder),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Bluetooth,
                                        contentDescription = null,
                                        tint = if (isSelected) SosBrand else SosTextSecondary,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Column {
                                        Text(
                                            text = bonded.displayName,
                                            style = MaterialTheme.typography.labelLarge,
                                            color = SosTextPrimary,
                                        )
                                        Text(
                                            text = bonded.address,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = SosTextSecondary,
                                        )
                                    }
                                }
                                StatusBadge(
                                    label = if (isSelected) "Selecionado" else "Escolher",
                                    tone = if (isSelected) BadgeTone.OK else BadgeTone.NEUTRAL,
                                )
                            }
                        }
                    }
                }
            }

            OutlinedTextField(
                value = displayNameInput,
                onValueChange = { displayNameInput = it },
                label = { Text("Nome da pulseira * (ex.: Pulseira da Maria)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = deviceIdInput,
                onValueChange = { deviceIdInput = it },
                label = { Text("Código identificador * (ex.: PULSEIRA_001)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = bluetoothAddressInput,
                onValueChange = { bluetoothAddressInput = it },
                label = { Text("Endereço Bluetooth pareado (XX:XX:XX:XX:XX:XX)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = "O código identificador reconhece a pulseira nas mensagens recebidas, enquanto o endereço Bluetooth (MAC) identifica o aparelho físico pareado.",
                style = MaterialTheme.typography.bodySmall,
                color = SosTextSecondary,
            )

            PrimaryActionButton(
                text = "Salvar pulseira associada",
                icon = Icons.Rounded.Watch,
                onClick = {
                    onSaveDevice(deviceIdInput, displayNameInput, bluetoothAddressInput, false)
                    if (deviceIdInput.isNotBlank() && displayNameInput.isNotBlank()) {
                        deviceIdInput = ""
                        displayNameInput = ""
                        bluetoothAddressInput = ""
                    }
                },
            )
        }

        // Lista de pulseiras salvas
        SectionCard(
            title = "Pulseiras salvas (${uiState.devices.size})",
            icon = Icons.Rounded.Watch,
        ) {
            if (uiState.devices.isEmpty()) {
                EmptyStateCard(
                    icon = Icons.Rounded.Watch,
                    title = "Nenhuma pulseira salva",
                    description = "Associe um aparelho Bluetooth pareado acima ou ative a pulseira simulada para testar.",
                )
            } else {
                uiState.devices.forEach { device ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        border = BorderStroke(1.dp, SosBorder),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = device.displayName,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = SosTextPrimary,
                                )
                                StatusBadge(
                                    label = if (device.isSimulatedDemo) {
                                        "Simulada (Demo)"
                                    } else {
                                        SosFormatters.connectionStateLabel(device.connectionState, false)
                                    },
                                    tone = if (device.isSimulatedDemo) BadgeTone.DEMO else BadgeTone.INFO,
                                )
                            }
                            InfoRow("Código identificador", device.deviceId)
                            InfoRow(
                                "Endereço Bluetooth",
                                if (device.isSimulatedDemo) "Simulação local (sem rádio)" else (device.bluetoothAddress ?: "Não informado"),
                            )
                            InfoRow("Principal", if (device.isPrimary) "Sim" else "Não")
                            device.firmwareVersion?.let { fw ->
                                InfoRow("Versão da pulseira", fw)
                            }
                            InfoRow("Último contato", SosFormatters.formatTimestampPtBr(device.lastSeenAt))
                            OutlinedButton(
                                onClick = { devicePendingRemoval = device },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(999.dp),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = SosRed),
                                border = BorderStroke(1.dp, SosBorder),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Delete,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text("  Remover pulseira", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }
        }

        // Área técnica e testes avançados de protocolo isolados
        ExpandableTechnicalSection(
            title = "Diagnóstico técnico e testes de protocolo",
            subtitle = "Para validação de engenharia, simulação de falhas SPP e logs internos",
        ) {
            InfoRow("Modo ativo", uiState.bleStatus.transportModeLabel)
            InfoRow("Fase do enlace", uiState.bleStatus.phaseName)
            InfoRow("Estado da conexão", uiState.bleStatus.connectionState.name)
            InfoRow("deviceId conectado", uiState.bleStatus.connectedDeviceId ?: "-")
            InfoRow("MAC conectado", uiState.bleStatus.connectedBluetoothAddress ?: "-")
            InfoRow("ACKs enviados", uiState.bleStatus.acksSentCount.toString())
            InfoRow("Último ACK (event_id)", uiState.bleStatus.lastAckedEventId ?: "-")
            Text(
                text = uiState.bleStatus.statusNote,
                style = MaterialTheme.typography.bodySmall,
                color = SosTextSecondary,
            )

            if (uiState.isSimulatorAvailable && uiState.isSimulatorSelected) {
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
                    OutlinedButton(onClick = onSimEmitDeviceStatus, modifier = Modifier.weight(1f)) {
                        Text("DEVICE_STATUS")
                    }
                    OutlinedButton(onClick = onSimEmitDuplicateSos, modifier = Modifier.weight(1f)) {
                        Text("Duplicado")
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(onClick = onSimEmitRegressiveSeq, modifier = Modifier.weight(1f)) {
                        Text("Seq. regressiva")
                    }
                    OutlinedButton(onClick = onSimEmitMalformed, modifier = Modifier.weight(1f)) {
                        Text("Payload inválido")
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(onClick = onSimEmitIncompatibleVersion, modifier = Modifier.weight(1f)) {
                        Text("Versão v99")
                    }
                    OutlinedButton(onClick = onSimEmitUnassociatedDevice, modifier = Modifier.weight(1f)) {
                        Text("Disp. intruso")
                    }
                }
                OutlinedButton(onClick = onSimConnectionLoss, modifier = Modifier.fillMaxWidth()) {
                    Text("Simular queda inesperada de conexão")
                }
                if (uiState.writtenAckFrames.isNotEmpty()) {
                    Text(
                        text = "Último ACK serial enviado: ${uiState.writtenAckFrames.last()}",
                        style = MaterialTheme.typography.bodySmall,
                        color = SosTextSecondary,
                    )
                }
            } else if (uiState.isSimulatorAvailable) {
                Text(
                    text = "Ative o Modo Demonstração acima para habilitar os testes de falha de protocolo no simulador.",
                    style = MaterialTheme.typography.bodySmall,
                    color = SosTextSecondary,
                )
            }

            Text(
                text = "Log sanitizado do enlace (${uiState.diagnostics.size})",
                style = MaterialTheme.typography.labelLarge,
                color = SosTextPrimary,
            )
            if (uiState.diagnostics.isEmpty()) {
                Text(
                    text = "Nenhum evento técnico registrado.",
                    style = MaterialTheme.typography.bodySmall,
                    color = SosTextSecondary,
                )
            } else {
                uiState.diagnostics.take(8).forEach { entry ->
                    Text(
                        text = "[${entry.category}] ${entry.message}",
                        style = MaterialTheme.typography.bodySmall,
                        color = SosTextSecondary,
                    )
                }
            }
        }
    }
}

private data class DeviceHeroMeta(
    val title: String,
    val description: String,
    val tone: BadgeTone,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val bg: androidx.compose.ui.graphics.Color,
    val border: androidx.compose.ui.graphics.Color,
    val accent: androidx.compose.ui.graphics.Color,
)
