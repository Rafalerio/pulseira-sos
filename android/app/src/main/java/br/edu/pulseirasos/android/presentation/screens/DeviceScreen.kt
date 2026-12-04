package br.edu.pulseirasos.android.presentation.screens

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import br.edu.pulseirasos.android.domain.model.ConnectionState
import br.edu.pulseirasos.android.domain.model.PairedDevice
import br.edu.pulseirasos.android.platform.BondedBluetoothDevice
import br.edu.pulseirasos.android.platform.BondedDeviceCategory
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
    missingBluetoothPermissions: List<String> = emptyList(),
    onChooseBondedDevice: (BondedBluetoothDevice) -> Unit = {},
    onSetupAndConnectDemo: () -> Unit = {},
) {
    val context = LocalContext.current
    var selectedAddress by remember { mutableStateOf<String?>(null) }
    var devicePendingRemoval by remember { mutableStateOf<PairedDevice?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        onRefreshBondedDevices()
    }

    val primaryDevice = uiState.devices.firstOrNull { it.isPrimary } ?: uiState.devices.firstOrNull()
    val isConnected = uiState.bleStatus.connectionState == ConnectionState.CONNECTED
    val isConnecting = uiState.bleStatus.connectionState == ConnectionState.CONNECTING
    val isDemoActive =
        uiState.isSimulatorAvailable && (uiState.bleStatus.isSimulatedDemo || uiState.isSimulatorSelected)
    val selectedBonded = uiState.bondedDevices.firstOrNull { it.address == selectedAddress }

    ConfirmActionDialog(
        visible = devicePendingRemoval != null,
        title = "Remover pulseira associada?",
        message = "Ao remover \"${devicePendingRemoval?.displayName.orEmpty()}\", você poderá escolher outro dispositivo pareado quando quiser.",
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
        Text("Conexão da pulseira", style = MaterialTheme.typography.titleLarge, color = SosTextPrimary)

        val heroMeta = when {
            isDemoActive && isConnected -> DeviceHeroMeta(
                "Pulseira simulada conectada",
                "Modo Demonstração ativo sem hardware físico.",
                BadgeTone.DEMO,
                Icons.Rounded.Science,
                SosDemoLight,
                SosDemoBorder,
                SosDemo,
            )

            isDemoActive -> DeviceHeroMeta(
                "Modo Demonstração ativo",
                "Conecte a pulseira simulada para testar o aplicativo sem hardware.",
                BadgeTone.DEMO,
                Icons.Rounded.Science,
                SosDemoLight,
                SosDemoBorder,
                SosDemo,
            )

            primaryDevice == null -> DeviceHeroMeta(
                "Pulseira não configurada",
                "Escolha abaixo um dispositivo já pareado nas configurações Bluetooth do celular.",
                BadgeTone.WARNING,
                Icons.Rounded.Watch,
                SosAmberLight,
                SosAmberBorder,
                SosAmber,
            )

            isConnected -> DeviceHeroMeta(
                "${primaryDevice.displayName} conectada",
                "Tudo pronto para receber acionamentos de emergência.",
                BadgeTone.OK,
                Icons.Rounded.BluetoothConnected,
                SosGreenLight,
                SosGreenBorder,
                SosGreen,
            )

            isConnecting -> DeviceHeroMeta(
                "Conectando à pulseira...",
                "Aguarde enquanto o celular se conecta a ${primaryDevice.displayName}.",
                BadgeTone.INFO,
                Icons.Rounded.Bluetooth,
                SosBrandSoft,
                SosBrandBorder,
                SosBrand,
            )

            else -> DeviceHeroMeta(
                "Pulseira desconectada",
                "Verifique se a pulseira está ligada e próxima do celular.",
                BadgeTone.NEUTRAL,
                Icons.Rounded.Bluetooth,
                SosNeutralLight,
                SosNeutralBorder,
                SosNeutral,
            )
        }

        HeroStatusBanner(
            title = heroMeta.title,
            description = heroMeta.description,
            badgeLabel = when {
                isDemoActive -> "Modo Demo"
                isConnected -> "Conectada"
                isConnecting -> "Conectando"
                primaryDevice != null -> "Desconectada"
                else -> "Não configurada"
            },
            badgeTone = heroMeta.tone,
            icon = heroMeta.icon,
            containerColor = heroMeta.bg,
            borderColor = heroMeta.border,
            accentColor = heroMeta.accent,
        ) {
            if (primaryDevice != null) {
                InfoRow("Dispositivo", primaryDevice.displayName)
                primaryDevice.lastKnownBattery?.let { bat ->
                    InfoRow("Bateria", "$bat%")
                }
                InfoRow("Último contato", SosFormatters.formatTimestampPtBr(primaryDevice.lastSeenAt))
            }
            if (isConnected) {
                SecondaryActionButton(
                    text = "Desconectar pulseira",
                    onClick = onDisconnectTransport,
                )
            } else if (primaryDevice != null) {
                PrimaryActionButton(
                    text = if (isDemoActive) "Conectar pulseira simulada" else "Conectar pulseira",
                    icon = Icons.Rounded.Bluetooth,
                    onClick = onConnectTransport,
                )
            }
            if (primaryDevice != null) {
                OutlinedButton(
                    onClick = { devicePendingRemoval = primaryDevice },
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

        FeedbackBanner(message = uiState.feedbackMessage, tone = BadgeTone.INFO)

        // Modo Demonstração (exclusivo da variante Demo)
        if (uiState.isSimulatorAvailable) {
            SectionCard(
                title = "Demonstração sem pulseira física",
                subtitle = "Use uma pulseira simulada para testar sem hardware",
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
                    Text(
                        text = "Usar pulseira simulada (Modo Demo)",
                        style = MaterialTheme.typography.labelLarge,
                        color = SosTextPrimary,
                        modifier = Modifier.weight(1f),
                    )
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

        // Seleção simples de dispositivos já pareados no Android
        SectionCard(
            title = "Dispositivos pareados",
            subtitle = if (primaryDevice != null) {
                "Selecione outro dispositivo abaixo para substituir a pulseira atual"
            } else {
                "Pareie sua pulseira nos ajustes do celular e escolha na lista"
            },
            icon = Icons.Rounded.Bluetooth,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SecondaryActionButton(
                    text = "Atualizar",
                    icon = Icons.Rounded.Refresh,
                    onClick = onRefreshBondedDevices,
                    modifier = Modifier.weight(1f),
                )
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
            }

            if (uiState.isBluetoothPermissionMissing && missingBluetoothPermissions.isNotEmpty()) {
                PrimaryActionButton(
                    text = "Permitir acesso ao Bluetooth",
                    icon = Icons.Rounded.Bluetooth,
                    onClick = { permissionLauncher.launch(missingBluetoothPermissions.toTypedArray()) },
                )
            }

            uiState.bondedDevicesStatusMessage?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = SosTextSecondary,
                )
            }
            Text(
                text = "Dica: primeiro faça o pareamento da pulseira (Bluetooth Clássico / HC-06) nas configurações do Android e depois selecione o dispositivo abaixo.",
                style = MaterialTheme.typography.bodySmall,
                color = SosTextSecondary,
            )

            if (uiState.bondedDevices.isEmpty()) {
                if (!uiState.isBluetoothPermissionMissing && !uiState.isBluetoothDisabled) {
                    EmptyStateCard(
                        icon = Icons.Rounded.Bluetooth,
                        title = "Nenhum dispositivo pareado",
                        description = "Toque em \"Abrir Bluetooth\" para parear a pulseira e depois toque em \"Atualizar\".",
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    uiState.bondedDevices.forEach { bonded ->
                        val isSelected = selectedAddress == bonded.address
                        val isCurrentPrimary = primaryDevice?.bluetoothAddress.equals(bonded.address, ignoreCase = true)
                        val categoryBadge = when {
                            isCurrentPrimary -> "Associada" to BadgeTone.OK
                            bonded.category == BondedDeviceCategory.LIKELY_PULSEIRA -> "Compatível" to BadgeTone.INFO
                            bonded.category == BondedDeviceCategory.AWAITING_VALIDATION -> "Aguarda validação" to BadgeTone.NEUTRAL
                            else -> "Outro acessório" to BadgeTone.NEUTRAL
                        }
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selectedAddress = bonded.address },
                            shape = RoundedCornerShape(14.dp),
                            color = if (isSelected) SosBrandSoft else MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, if (isSelected) SosBrand else SosBorder),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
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
                                            text = when (bonded.category) {
                                                BondedDeviceCategory.LIKELY_PULSEIRA -> "Dispositivo compatível"
                                                BondedDeviceCategory.AWAITING_VALIDATION -> "Aguardando validação com a pulseira"
                                                BondedDeviceCategory.OTHER_ACCESSORY -> "Fone, relógio ou outro acessório"
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = SosTextSecondary,
                                        )
                                    }
                                }
                                StatusBadge(
                                    label = if (isSelected) "Selecionado" else categoryBadge.first,
                                    tone = if (isSelected) BadgeTone.OK else categoryBadge.second,
                                )
                            }
                        }
                    }
                }

                PrimaryActionButton(
                    text = "Escolher dispositivo",
                    icon = Icons.Rounded.Watch,
                    enabled = selectedBonded != null,
                    onClick = {
                        selectedBonded?.let { device ->
                            onChooseBondedDevice(device)
                        }
                    },
                )
            }
        }

        // Diagnóstico e testes de falha exclusivamente na variante Demo
        if (uiState.isSimulatorAvailable) {
            ExpandableTechnicalSection(
                title = "Ferramentas de teste (Modo Demo)",
                subtitle = "Simulação de eventos e logs técnicos do simulador",
            ) {
                InfoRow("Estado interno", uiState.bleStatus.phaseName)
                InfoRow("deviceId ativo", uiState.bleStatus.connectedDeviceId ?: "-")
                InfoRow("ACKs enviados", uiState.bleStatus.acksSentCount.toString())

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
                        OutlinedButton(onClick = onSimEmitDeviceStatus, modifier = Modifier.weight(1f)) {
                            Text("Status")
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
                            Text("Inválido")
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
                            Text("Intruso")
                        }
                    }
                    OutlinedButton(onClick = onSimConnectionLoss, modifier = Modifier.fillMaxWidth()) {
                        Text("Simular queda de conexão")
                    }
                    if (uiState.writtenAckFrames.isNotEmpty()) {
                        Text(
                            text = "Último ACK simulado: ${uiState.writtenAckFrames.last()}",
                            style = MaterialTheme.typography.bodySmall,
                            color = SosTextSecondary,
                        )
                    }
                }

                if (uiState.diagnostics.isNotEmpty()) {
                    uiState.diagnostics.take(6).forEach { entry ->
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
}

private data class DeviceHeroMeta(
    val title: String,
    val description: String,
    val tone: BadgeTone,
    val icon: ImageVector,
    val bg: Color,
    val border: Color,
    val accent: Color,
)
