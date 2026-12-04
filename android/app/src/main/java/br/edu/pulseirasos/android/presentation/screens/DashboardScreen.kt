package br.edu.pulseirasos.android.presentation.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothConnected
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import br.edu.pulseirasos.android.domain.model.ConnectionState
import br.edu.pulseirasos.android.domain.model.ReadinessStatus
import br.edu.pulseirasos.android.domain.model.SosState
import br.edu.pulseirasos.android.platform.EmergencyChannelState
import br.edu.pulseirasos.android.presentation.theme.SosAmber
import br.edu.pulseirasos.android.presentation.theme.SosAmberBorder
import br.edu.pulseirasos.android.presentation.theme.SosAmberLight
import br.edu.pulseirasos.android.presentation.theme.SosBrand
import br.edu.pulseirasos.android.presentation.theme.SosBrandBorder
import br.edu.pulseirasos.android.presentation.theme.SosBrandSoft
import br.edu.pulseirasos.android.presentation.theme.SosDemo
import br.edu.pulseirasos.android.presentation.theme.SosDemoBorder
import br.edu.pulseirasos.android.presentation.theme.SosDemoLight
import br.edu.pulseirasos.android.presentation.theme.SosGreen
import br.edu.pulseirasos.android.presentation.theme.SosGreenBorder
import br.edu.pulseirasos.android.presentation.theme.SosGreenLight
import br.edu.pulseirasos.android.presentation.theme.SosTextPrimary
import br.edu.pulseirasos.android.presentation.theme.SosTextSecondary
import br.edu.pulseirasos.android.presentation.ui.BadgeTone
import br.edu.pulseirasos.android.presentation.ui.FeedbackBanner
import br.edu.pulseirasos.android.presentation.ui.HeroStatusBanner
import br.edu.pulseirasos.android.presentation.ui.InfoRow
import br.edu.pulseirasos.android.presentation.ui.PrimaryActionButton
import br.edu.pulseirasos.android.presentation.ui.SecondaryActionButton
import br.edu.pulseirasos.android.presentation.ui.SectionCard
import br.edu.pulseirasos.android.presentation.ui.SosFormatters
import br.edu.pulseirasos.android.presentation.ui.StatusBadge
import br.edu.pulseirasos.android.presentation.viewmodel.DashboardUiState

@Composable
fun DashboardScreen(
    uiState: DashboardUiState,
    onRefreshStatus: () -> Unit,
    onOpenDevice: () -> Unit,
    onOpenContacts: () -> Unit,
    onOpenEmergency: () -> Unit,
    onOpenOnboarding: () -> Unit,
    modifier: Modifier = Modifier,
    onActivateGuidedDemo: () -> Unit = {},
    onOpenHistory: () -> Unit = {},
) {
    val isEmergencyActive = uiState.sosSnapshot.isEmergencyActive
    val isDemoBuild = uiState.runtimeConfig?.isDemoMode == true && uiState.allowInteractiveSimulator
    val isSimActive = isDemoBuild && (uiState.bleStatus.isSimulatedDemo || uiState.isSimulatorSelected)
    val isReady = uiState.readiness == ReadinessStatus.READY
    val hasPendingPermissions = !uiState.permissions.allEssentialPermissionsGranted

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        onRefreshStatus()
    }

    val heroConfig = when {
        isEmergencyActive -> HeroStyle(
            title = SosFormatters.readinessTitle(uiState.readiness, isSimActive, true),
            description = if (uiState.sosSnapshot.isSimulatedSession) {
                "Demonstração em andamento sem envio real de alertas."
            } else {
                "Atendimento SOS ativo. Toque para acompanhar."
            },
            badgeLabel = if (uiState.sosSnapshot.isSimulatedSession) "SOS Demo" else "Emergência Ativa",
            badgeTone = if (uiState.sosSnapshot.isSimulatedSession) BadgeTone.DEMO else BadgeTone.DANGER,
            icon = Icons.Rounded.Warning,
            container = SosBrandSoft,
            border = SosBrandBorder,
            accent = SosBrand,
            pulse = true,
        )

        isSimActive -> HeroStyle(
            title = SosFormatters.readinessTitle(uiState.readiness, true, false),
            description = uiState.readinessExplanation,
            badgeLabel = "Modo Demo",
            badgeTone = BadgeTone.DEMO,
            icon = Icons.Rounded.Science,
            container = SosDemoLight,
            border = SosDemoBorder,
            accent = SosDemo,
            pulse = false,
        )

        isReady -> HeroStyle(
            title = SosFormatters.readinessTitle(uiState.readiness, false, false),
            description = uiState.readinessExplanation,
            badgeLabel = "Tudo certo",
            badgeTone = BadgeTone.OK,
            icon = Icons.Rounded.Shield,
            container = SosGreenLight,
            border = SosGreenBorder,
            accent = SosGreen,
            pulse = false,
        )

        else -> HeroStyle(
            title = SosFormatters.readinessTitle(uiState.readiness, false, false),
            description = uiState.readinessExplanation,
            badgeLabel = "Atenção",
            badgeTone = BadgeTone.WARNING,
            icon = Icons.Rounded.Warning,
            container = SosAmberLight,
            border = SosAmberBorder,
            accent = SosAmber,
            pulse = false,
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        HeroStatusBanner(
            title = heroConfig.title,
            description = heroConfig.description,
            badgeLabel = heroConfig.badgeLabel,
            badgeTone = heroConfig.badgeTone,
            icon = heroConfig.icon,
            containerColor = heroConfig.container,
            borderColor = heroConfig.border,
            accentColor = heroConfig.accent,
            showConcentricPulse = heroConfig.pulse,
        ) {
            when {
                isEmergencyActive -> PrimaryActionButton(
                    text = "Acompanhar emergência",
                    icon = Icons.Rounded.Warning,
                    onClick = onOpenEmergency,
                )

                hasPendingPermissions && !isSimActive -> PrimaryActionButton(
                    text = "Liberar permissões",
                    icon = Icons.Rounded.Shield,
                    onClick = onOpenOnboarding,
                )

                uiState.primaryDevice == null -> PrimaryActionButton(
                    text = "Escolher pulseira",
                    icon = Icons.Rounded.Watch,
                    onClick = onOpenDevice,
                )

                uiState.primaryContact == null -> PrimaryActionButton(
                    text = "Adicionar contato",
                    icon = Icons.Rounded.Contacts,
                    onClick = onOpenContacts,
                )

                else -> PrimaryActionButton(
                    text = "Verificar localização",
                    icon = Icons.Rounded.LocationOn,
                    onClick = onOpenEmergency,
                )
            }
        }

        val device = uiState.primaryDevice
        SectionCard(
            title = "Conexão da pulseira",
            icon = if (uiState.bleStatus.connectionState == ConnectionState.CONNECTED) {
                Icons.Rounded.BluetoothConnected
            } else {
                Icons.Rounded.Watch
            },
            badge = {
                val label = when {
                    device == null -> "Pulseira não configurada"
                    device.isSimulatedDemo -> "Simulada (Demo)"
                    else -> SosFormatters.connectionStateLabel(uiState.bleStatus.connectionState, false)
                }
                val tone = when {
                    device == null -> BadgeTone.WARNING
                    device.isSimulatedDemo -> BadgeTone.DEMO
                    uiState.bleStatus.connectionState == ConnectionState.CONNECTED -> BadgeTone.OK
                    else -> BadgeTone.WARNING
                }
                StatusBadge(label = label, tone = tone)
            },
        ) {
            if (device != null) {
                InfoRow("Dispositivo", device.displayName)
                device.lastKnownBattery?.let { bat ->
                    InfoRow("Bateria", "$bat%")
                }
            } else {
                Text(
                    text = "Nenhuma pulseira selecionada ainda.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = SosTextSecondary,
                )
            }
            SecondaryActionButton(
                text = if (device == null) "Escolher dispositivo" else "Gerenciar pulseira",
                icon = Icons.Rounded.Watch,
                onClick = onOpenDevice,
            )
        }

        val contact = uiState.primaryContact
        SectionCard(
            title = "Contato principal",
            icon = Icons.Rounded.Contacts,
            badge = {
                StatusBadge(
                    label = if (contact != null) "Configurado" else "Pendente",
                    tone = if (contact != null) BadgeTone.OK else BadgeTone.WARNING,
                )
            },
        ) {
            if (contact != null) {
                InfoRow("Nome", contact.name)
                if (contact.email.isNotBlank()) {
                    InfoRow("E-mail", contact.email)
                }
                if (contact.phoneE164.isNotBlank()) {
                    InfoRow("Telefone", contact.phoneE164)
                }
                InfoRow(
                    "Status de alerta",
                    when {
                        contact.isVerified && contact.notificationOptIn -> "Autorizado e verificado"
                        !contact.notificationOptIn -> "Aguardando autorização"
                        else -> "Aguardando verificação de código"
                    },
                )
            } else {
                Text(
                    text = "Cadastre quem deve ser avisado em caso de emergência.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = SosTextSecondary,
                )
            }
            SecondaryActionButton(
                text = if (contact == null) "Adicionar contato" else "Gerenciar contatos",
                icon = Icons.Rounded.Contacts,
                onClick = onOpenContacts,
            )
        }

        SectionCard(
            title = "Estado do celular",
            icon = Icons.Rounded.Shield,
            badge = {
                val allOk = !hasPendingPermissions &&
                        uiState.connectivity.bluetoothEnabled &&
                        uiState.connectivity.locationServicesEnabled
                StatusBadge(
                    label = if (allOk) "Pronto" else "Verificar",
                    tone = if (allOk) BadgeTone.OK else BadgeTone.WARNING,
                )
            },
        ) {
            ReadinessCheckRow(
                icon = Icons.Rounded.Bluetooth,
                label = "Bluetooth",
                status = when {
                    !uiState.connectivity.bluetoothSupported -> "Não disponível"
                    !uiState.permissions.bluetoothConnectGranted -> "Permita o acesso ao Bluetooth"
                    uiState.connectivity.bluetoothEnabled -> "Ligado"
                    else -> "Ative o Bluetooth do celular"
                },
                ok = uiState.connectivity.bluetoothEnabled && uiState.permissions.bluetoothConnectGranted,
            )
            ReadinessCheckRow(
                icon = Icons.Rounded.LocationOn,
                label = "Localização",
                status = when {
                    !uiState.permissions.anyLocationPermissionGranted -> "Permita o acesso à localização"
                    !uiState.permissions.canRunForegroundLocationCapture -> "Serviço de localização restrito"
                    !uiState.connectivity.locationServicesEnabled -> "Ative a localização do celular"
                    uiState.sosSnapshot.isEmergencyActive -> "Em uso no SOS ativo"
                    !uiState.permissions.fineLocationGranted -> "Aproximada (recomendado ativar precisa)"
                    else -> "Precisa (ativa apenas em SOS)"
                },
                ok = uiState.permissions.canRunForegroundLocationCapture && uiState.connectivity.locationServicesEnabled,
            )
            ReadinessCheckRow(
                icon = Icons.Rounded.Notifications,
                label = "Notificações",
                status = when {
                    uiState.permissions.canPostEmergencyNotifications -> "Ativas"
                    uiState.permissions.emergencyChannelState == EmergencyChannelState.DISABLED_BY_USER ->
                        "Ative o canal de emergência nos ajustes"

                    else -> "Permita as notificações"
                },
                ok = uiState.permissions.canPostEmergencyNotifications,
            )
            ReadinessCheckRow(
                icon = Icons.Rounded.Wifi,
                label = "Internet",
                status = if (uiState.connectivity.internetAvailable) "Conectada" else "Sem internet",
                ok = uiState.connectivity.internetAvailable,
            )
            ReadinessCheckRow(
                icon = Icons.Rounded.Shield,
                label = "Monitoramento",
                status = SosFormatters.sosStateLabel(uiState.sosSnapshot.state),
                ok = uiState.sosSnapshot.state != SosState.IDLE,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SecondaryActionButton(
                    text = "Atualizar",
                    icon = Icons.Rounded.Refresh,
                    onClick = onRefreshStatus,
                    modifier = Modifier.weight(1f),
                )
                SecondaryActionButton(
                    text = "Histórico",
                    icon = Icons.Rounded.History,
                    onClick = onOpenHistory,
                    modifier = Modifier.weight(1f),
                )
            }
            SecondaryActionButton(
                text = "Verificar GPS do celular",
                icon = Icons.Rounded.LocationOn,
                onClick = onOpenEmergency,
            )
        }

        // Cartão de Demonstração restrito exclusivamente à variante DEMO
        if (isDemoBuild) {
            val demoDeviceReady = isSimActive && uiState.bleStatus.connectionState == ConnectionState.CONNECTED
            val contactReady = uiState.primaryContact != null
            val sosTested = uiState.sosSnapshot.isEmergencyActive || uiState.sosSnapshot.isTerminal

            SectionCard(
                title = "Demonstração sem pulseira física",
                subtitle = "Fluxo isolado exclusivo da versão Demo",
                icon = Icons.Rounded.Science,
                iconTint = SosDemo,
                iconContainerColor = SosDemoLight,
                badge = { StatusBadge("Modo Demo", BadgeTone.DEMO) },
            ) {
                DemoStepRow(done = demoDeviceReady, text = "1. Conectar pulseira simulada")
                DemoStepRow(done = contactReady, text = "2. Cadastrar contato de emergência")
                DemoStepRow(done = sosTested, text = "3. Acionar emergência simulada")
                DemoStepRow(done = uiState.sosSnapshot.isTerminal, text = "4. Encerrar e conferir histórico")
                FeedbackBanner(message = uiState.demoSetupFeedback, tone = BadgeTone.DEMO)
                if (!demoDeviceReady) {
                    PrimaryActionButton(
                        text = "Preparar pulseira simulada",
                        icon = Icons.Rounded.PlayArrow,
                        containerColor = SosDemo,
                        onClick = onActivateGuidedDemo,
                    )
                } else {
                    PrimaryActionButton(
                        text = "Abrir simulação SOS",
                        icon = Icons.Rounded.Warning,
                        onClick = onOpenEmergency,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (!contactReady) {
                        SecondaryActionButton(
                            text = "Adicionar contato",
                            icon = Icons.Rounded.Contacts,
                            onClick = onOpenContacts,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    SecondaryActionButton(
                        text = "Histórico",
                        icon = Icons.Rounded.History,
                        onClick = onOpenHistory,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

private data class HeroStyle(
    val title: String,
    val description: String,
    val badgeLabel: String,
    val badgeTone: BadgeTone,
    val icon: ImageVector,
    val container: Color,
    val border: Color,
    val accent: Color,
    val pulse: Boolean,
)

@Composable
private fun ReadinessCheckRow(
    icon: ImageVector,
    label: String,
    status: String,
    ok: Boolean,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(if (ok) SosGreenLight else SosAmberLight),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (ok) SosGreen else SosAmber,
                modifier = Modifier.size(16.dp),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, style = MaterialTheme.typography.labelLarge, color = SosTextPrimary)
            Text(text = status, style = MaterialTheme.typography.bodySmall, color = SosTextSecondary)
        }
        Icon(
            imageVector = if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
            contentDescription = if (ok) "Ok" else "Atenção",
            tint = if (ok) SosGreen else SosAmber,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun DemoStepRow(
    done: Boolean,
    text: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = if (done) Icons.Rounded.CheckCircle else Icons.Rounded.PlayArrow,
            contentDescription = null,
            tint = if (done) SosGreen else SosDemo,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (done) SosTextPrimary else SosTextSecondary,
        )
    }
}
