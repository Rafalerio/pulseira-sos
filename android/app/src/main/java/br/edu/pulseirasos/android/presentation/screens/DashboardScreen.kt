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
import androidx.compose.ui.unit.dp
import br.edu.pulseirasos.android.domain.model.ConnectionState
import br.edu.pulseirasos.android.domain.model.ReadinessStatus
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
import br.edu.pulseirasos.android.presentation.ui.ExpandableTechnicalSection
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
    val isSimActive = uiState.bleStatus.isSimulatedDemo || uiState.isSimulatorSelected
    val isReady = uiState.readiness == ReadinessStatus.READY
    val hasPendingPermissions = !uiState.permissions.allEssentialPermissionsGranted

    val heroConfig = when {
        isEmergencyActive -> HeroStyle(
            title = SosFormatters.readinessTitle(uiState.readiness, isSimActive, true),
            description = if (uiState.sosSnapshot.isSimulatedSession) {
                "Sessão de demonstração em andamento. Nenhum contato real está sendo notificado."
            } else {
                "Acompanhamento SOS em curso. Toque abaixo para abrir a tela de atendimento."
            },
            badgeLabel = if (uiState.sosSnapshot.isSimulatedSession) "SOS Simulado" else "Emergência Ativa",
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
            badgeLabel = "Simulação Demo",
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
            badgeLabel = "Atenção necessária",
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
                    text = "Acompanhar emergência SOS",
                    icon = Icons.Rounded.Warning,
                    onClick = onOpenEmergency,
                )
                hasPendingPermissions && !isSimActive -> PrimaryActionButton(
                    text = "Conceder permissões pendentes",
                    icon = Icons.Rounded.Shield,
                    onClick = onOpenOnboarding,
                )
                uiState.primaryDevice == null -> PrimaryActionButton(
                    text = if (uiState.allowInteractiveSimulator) "Associar pulseira ou testar Demo" else "Associar minha pulseira",
                    icon = Icons.Rounded.Watch,
                    onClick = onOpenDevice,
                )
                uiState.primaryContact == null -> PrimaryActionButton(
                    text = "Cadastrar contato de emergência",
                    icon = Icons.Rounded.Contacts,
                    onClick = onOpenContacts,
                )
                else -> PrimaryActionButton(
                    text = "Abrir central SOS",
                    icon = Icons.Rounded.Shield,
                    onClick = onOpenEmergency,
                )
            }
        }

        // Card Pulseira Associada
        val device = uiState.primaryDevice
        SectionCard(
            title = "Sua pulseira",
            subtitle = if (device != null) {
                if (device.isSimulatedDemo) "Dispositivo virtual para demonstração" else "Conexão Bluetooth do celular"
            } else {
                "Nenhuma pulseira vinculada ainda"
            },
            icon = if (uiState.bleStatus.connectionState == ConnectionState.CONNECTED) {
                Icons.Rounded.BluetoothConnected
            } else {
                Icons.Rounded.Watch
            },
            badge = {
                val label = when {
                    device == null -> "Não associada"
                    device.isSimulatedDemo && uiState.bleStatus.connectionState == ConnectionState.CONNECTED -> "Simulada conectada"
                    device.isSimulatedDemo -> "Simulada"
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
                InfoRow("Nome", device.displayName)
                if (!device.isSimulatedDemo) {
                    InfoRow(
                        "Endereço pareado",
                        device.bluetoothAddress ?: "Aguardando vinculação",
                    )
                }
                InfoRow(
                    "Bateria da pulseira",
                    device.lastKnownBattery?.let { "$it%" } ?: "Aguardando leitura",
                )
            } else {
                Text(
                    text = "Associe sua pulseira já pareada nas configurações Bluetooth do Android ou use uma pulseira simulada no Modo Demonstração.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = SosTextSecondary,
                )
            }
            SecondaryActionButton(
                text = if (device == null) "Associar pulseira" else "Gerenciar pulseira",
                icon = Icons.Rounded.Watch,
                onClick = onOpenDevice,
            )
        }

        // Card Contato Principal
        val contact = uiState.primaryContact
        SectionCard(
            title = "Contato de emergência",
            subtitle = "Quem recebe o pedido de ajuda quando o SOS é acionado",
            icon = Icons.Rounded.Contacts,
            badge = {
                StatusBadge(
                    label = if (contact != null) "Configurado" else "Pendente",
                    tone = if (contact != null) BadgeTone.OK else BadgeTone.WARNING,
                )
            },
        ) {
            if (contact != null) {
                InfoRow("Contato principal", contact.name)
                InfoRow("Telefone", contact.phoneE164)
                InfoRow(
                    "Autorização de alertas",
                    if (contact.notificationOptIn) "Autorizado" else "Pendente",
                )
            } else {
                Text(
                    text = "Cadastre pelo menos uma pessoa de confiança para saber quem deve ser acionado em uma emergência.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = SosTextSecondary,
                )
            }
            SecondaryActionButton(
                text = if (contact == null) "Adicionar contato principal" else "Gerenciar contatos",
                icon = Icons.Rounded.Contacts,
                onClick = onOpenContacts,
            )
        }

        // Card Saúde e Permissões do Celular
        SectionCard(
            title = "Estado do celular",
            subtitle = "Itens necessários para receber e enviar emergências",
            icon = Icons.Rounded.Shield,
            badge = {
                StatusBadge(
                    label = if (!hasPendingPermissions && uiState.connectivity.bluetoothEnabled && uiState.connectivity.locationServicesEnabled) {
                        "Sem pendências"
                    } else {
                        "Verificar itens"
                    },
                    tone = if (!hasPendingPermissions && uiState.connectivity.bluetoothEnabled && uiState.connectivity.locationServicesEnabled) {
                        BadgeTone.OK
                    } else {
                        BadgeTone.WARNING
                    },
                )
            },
        ) {
            ReadinessCheckRow(
                icon = Icons.Rounded.Bluetooth,
                label = "Bluetooth",
                status = when {
                    !uiState.connectivity.bluetoothSupported -> "Não disponível neste aparelho"
                    !uiState.permissions.bluetoothConnectGranted -> "Permissão pendente"
                    uiState.connectivity.bluetoothEnabled -> "Ligado e autorizado"
                    else -> "Desligado no celular"
                },
                ok = uiState.connectivity.bluetoothEnabled && uiState.permissions.bluetoothConnectGranted,
            )
            ReadinessCheckRow(
                icon = Icons.Rounded.LocationOn,
                label = "Localização para SOS",
                status = when {
                    !uiState.permissions.anyLocationPermissionGranted -> "Autorização pendente"
                    !uiState.connectivity.locationServicesEnabled -> "GPS do celular desligado"
                    uiState.sosSnapshot.isEmergencyActive -> "Em uso durante SOS ativo"
                    else -> "Pronta (inativa fora de SOS)"
                },
                ok = uiState.permissions.anyLocationPermissionGranted && uiState.connectivity.locationServicesEnabled,
            )
            ReadinessCheckRow(
                icon = Icons.Rounded.Notifications,
                label = "Notificações SOS",
                status = when {
                    uiState.permissions.canPostEmergencyNotifications -> "Ativas"
                    uiState.permissions.emergencyChannelState == EmergencyChannelState.DISABLED_BY_USER ->
                        "Canal de emergência bloqueado"
                    else -> "Permissão pendente"
                },
                ok = uiState.permissions.canPostEmergencyNotifications,
            )
            ReadinessCheckRow(
                icon = Icons.Rounded.Wifi,
                label = "Conexão com a internet",
                status = if (uiState.connectivity.internetAvailable) "Conectado" else "Sem internet (salva localmente)",
                ok = uiState.connectivity.internetAvailable,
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
                    text = "Permissões",
                    icon = Icons.Rounded.Shield,
                    onClick = onOpenOnboarding,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // Card Experiência DEMO Guiada (sem hardware físico)
        if (uiState.allowInteractiveSimulator) {
            val demoDeviceReady = isSimActive && uiState.bleStatus.connectionState == ConnectionState.CONNECTED
            val contactReady = uiState.primaryContact != null
            val sosTested = uiState.sosSnapshot.isEmergencyActive || uiState.sosSnapshot.isTerminal

            SectionCard(
                title = "Demonstração sem pulseira física",
                subtitle = "Teste o fluxo completo de emergência de forma segura e isolada",
                icon = Icons.Rounded.Science,
                iconTint = SosDemo,
                iconContainerColor = SosDemoLight,
                badge = { StatusBadge("Modo Demo", BadgeTone.DEMO) },
            ) {
                DemoStepRow(
                    done = demoDeviceReady,
                    text = "1. Conectar pulseira simulada no aplicativo",
                )
                DemoStepRow(
                    done = contactReady,
                    text = "2. Cadastrar ao menos um contato de emergência",
                )
                DemoStepRow(
                    done = sosTested,
                    text = "3. Acionar emergência simulada e localização do celular",
                )
                DemoStepRow(
                    done = uiState.sosSnapshot.isTerminal,
                    text = "4. Encerrar a sessão e conferir o histórico",
                )
                FeedbackBanner(message = uiState.demoSetupFeedback, tone = BadgeTone.DEMO)
                if (!demoDeviceReady) {
                    PrimaryActionButton(
                        text = "Preparar e conectar pulseira simulada",
                        icon = Icons.Rounded.PlayArrow,
                        containerColor = SosDemo,
                        onClick = onActivateGuidedDemo,
                    )
                } else {
                    PrimaryActionButton(
                        text = "Ir para simulação SOS",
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
                            text = "Cadastrar contato",
                            icon = Icons.Rounded.Contacts,
                            onClick = onOpenContacts,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    SecondaryActionButton(
                        text = "Ver histórico",
                        icon = Icons.Rounded.History,
                        onClick = onOpenHistory,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        ExpandableTechnicalSection(
            title = "Detalhes técnicos do sistema",
            subtitle = "Informações de transporte e backend para diagnóstico",
        ) {
            InfoRow("Estado interno SOS", uiState.sosSnapshot.state.name)
            InfoRow("Modo de transporte", uiState.bleStatus.transportModeLabel)
            InfoRow("Fase do enlace", uiState.bleStatus.phaseName)
            InfoRow(
                "Backend remoto",
                if (uiState.runtimeConfig?.backendConfigured == true) "Configurado" else "Pendente de integração",
            )
            InfoRow("Versão do protocolo", "v${uiState.runtimeConfig?.protocolVersion ?: 1}")
        }
    }
}

private data class HeroStyle(
    val title: String,
    val description: String,
    val badgeLabel: String,
    val badgeTone: BadgeTone,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val container: Color,
    val border: Color,
    val accent: Color,
    val pulse: Boolean,
)

@Composable
private fun ReadinessCheckRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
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
