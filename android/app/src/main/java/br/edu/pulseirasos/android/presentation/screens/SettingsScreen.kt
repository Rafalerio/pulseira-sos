package br.edu.pulseirasos.android.presentation.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import br.edu.pulseirasos.android.domain.model.PairedDevice
import br.edu.pulseirasos.android.platform.EmergencyChannelState
import br.edu.pulseirasos.android.presentation.theme.SosTextPrimary
import br.edu.pulseirasos.android.presentation.theme.SosTextSecondary
import br.edu.pulseirasos.android.presentation.ui.BadgeTone
import br.edu.pulseirasos.android.presentation.ui.ExpandableTechnicalSection
import br.edu.pulseirasos.android.presentation.ui.FeedbackBanner
import br.edu.pulseirasos.android.presentation.ui.InfoRow
import br.edu.pulseirasos.android.presentation.ui.SecondaryActionButton
import br.edu.pulseirasos.android.presentation.ui.SectionCard
import br.edu.pulseirasos.android.presentation.ui.SosFormatters
import br.edu.pulseirasos.android.presentation.ui.StatusBadge
import br.edu.pulseirasos.android.presentation.viewmodel.SettingsUiState

@Composable
fun SettingsScreen(
    uiState: SettingsUiState,
    onRefreshDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
    primaryDevice: PairedDevice? = null,
    isSimulatorSelected: Boolean = false,
    onOpenDevice: () -> Unit = {},
    onOpenPermissions: () -> Unit = {},
) {
    val cfg = uiState.runtimeConfig

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Ajustes", style = MaterialTheme.typography.titleLarge, color = SosTextPrimary)
        Text(
            text = "Gerencie permissões, notificações e confira o estado do seu aplicativo.",
            style = MaterialTheme.typography.bodyMedium,
            color = SosTextSecondary,
        )

        // Grupo 1: Dispositivo associado
        SectionCard(
            title = "Pulseira associada",
            icon = Icons.Rounded.Watch,
            badge = {
                StatusBadge(
                    label = when {
                        isSimulatorSelected -> "Modo Demo"
                        primaryDevice != null -> "Configurada"
                        else -> "Nenhuma"
                    },
                    tone = when {
                        isSimulatorSelected -> BadgeTone.DEMO
                        primaryDevice != null -> BadgeTone.OK
                        else -> BadgeTone.WARNING
                    },
                )
            },
        ) {
            if (primaryDevice != null) {
                InfoRow("Dispositivo principal", primaryDevice.displayName)
                InfoRow(
                    "Modo de conexão",
                    if (isSimulatorSelected || primaryDevice.isSimulatedDemo) {
                        "Simulação local (sem hardware)"
                    } else {
                        "Bluetooth Classic (HC-06)"
                    },
                )
                InfoRow(
                    "Situação",
                    SosFormatters.connectionStateLabel(
                        state = primaryDevice.connectionState,
                        isSimulation = isSimulatorSelected || primaryDevice.isSimulatedDemo,
                    ),
                )
            } else {
                Text(
                    text = "Nenhuma pulseira associada neste celular ainda.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = SosTextSecondary,
                )
            }
            SecondaryActionButton(
                text = "Gerenciar pulseira",
                icon = Icons.Rounded.Watch,
                onClick = onOpenDevice,
            )
        }

        // Grupo 2: Permissões
        SectionCard(
            title = "Permissões do aplicativo",
            icon = Icons.Rounded.Shield,
            badge = {
                StatusBadge(
                    label = if (uiState.permissions.allEssentialPermissionsGranted) "Tudo liberado" else "Pendências",
                    tone = if (uiState.permissions.allEssentialPermissionsGranted) BadgeTone.OK else BadgeTone.WARNING,
                )
            },
        ) {
            InfoRow(
                "Bluetooth (falar com a pulseira)",
                if (uiState.permissions.bluetoothConnectGranted) "Autorizada" else "Pendente",
            )
            InfoRow(
                "Localização (somente em SOS)",
                when {
                    uiState.permissions.fineLocationGranted -> "Precisa autorizada"
                    uiState.permissions.coarseLocationGranted -> "Aproximada autorizada"
                    else -> "Pendente"
                },
            )
            InfoRow(
                "Notificações na tela",
                if (uiState.permissions.postNotificationsGranted) "Autorizadas" else "Pendente",
            )
            SecondaryActionButton(
                text = "Revisar permissões",
                icon = Icons.Rounded.Shield,
                onClick = onOpenPermissions,
            )
        }

        // Grupo 3: Notificações
        SectionCard(
            title = "Notificações de emergência",
            icon = Icons.Rounded.Notifications,
            badge = {
                StatusBadge(
                    label = if (uiState.permissions.canPostEmergencyNotifications) "Ativas" else "Atenção",
                    tone = if (uiState.permissions.canPostEmergencyNotifications) BadgeTone.OK else BadgeTone.WARNING,
                )
            },
        ) {
            InfoRow(
                "Notificações do app",
                if (uiState.permissions.appNotificationsEnabled) "Habilitadas" else "Bloqueadas nas configurações",
            )
            InfoRow(
                "Canal 'Emergência SOS Ativa'",
                when (uiState.permissions.emergencyChannelState) {
                    EmergencyChannelState.ENABLED_HIGH -> "Prioridade alta"
                    EmergencyChannelState.ENABLED_DOWNGRADED -> "Prioridade reduzida pelo usuário"
                    EmergencyChannelState.DISABLED_BY_USER -> "Desativado nas configurações do Android"
                    EmergencyChannelState.NOT_CREATED -> "Ainda não criado"
                },
            )
            uiState.permissions.notificationWarningMessage?.let { warning ->
                FeedbackBanner(message = warning, tone = BadgeTone.WARNING)
            }
        }

        // Grupo 4: Rádios e Conectividade do Celular
        SectionCard(
            title = "Conectividade do celular",
            icon = Icons.Rounded.Bluetooth,
        ) {
            InfoRow(
                "Bluetooth do aparelho",
                when {
                    !uiState.connectivity.bluetoothSupported -> "Não disponível"
                    uiState.connectivity.bluetoothEnabled -> "Ligado"
                    else -> "Desligado"
                },
            )
            InfoRow(
                "GPS / Serviço de localização",
                if (uiState.connectivity.locationServicesEnabled) "Ativo" else "Desativado",
            )
            InfoRow(
                "Acesso à internet",
                if (uiState.connectivity.internetAvailable) "Disponível" else "Sem conexão no momento",
            )
            SecondaryActionButton(
                text = "Atualizar verificação",
                icon = Icons.Rounded.Refresh,
                onClick = onRefreshDiagnostics,
            )
        }

        // Grupo 5: Sobre o aplicativo
        SectionCard(
            title = "Sobre o aplicativo e privacidade",
            icon = Icons.Rounded.Info,
            badge = {
                StatusBadge(
                    label = if (cfg.isDemoMode) "Demo" else "Operacional",
                    tone = if (cfg.isDemoMode) BadgeTone.DEMO else BadgeTone.INFO,
                )
            },
        ) {
            InfoRow("Aplicativo", "Pulseira SOS")
            InfoRow("Versão", cfg.versionName)
            InfoRow("Coleta de localização", "Somente durante sessão SOS ativa")
            InfoRow("Retenção de histórico", "${cfg.coordinateRetentionHours} horas após o encerramento")
        }

        // Grupo 6: Diagnóstico Técnico (recolhido)
        ExpandableTechnicalSection(
            title = "Diagnóstico técnico e integrações",
            subtitle = "Parâmetros de build, protocolo serial SPP e pendências externas",
        ) {
            InfoRow("Variante da build", cfg.buildModeLabel)
            InfoRow("Application ID", cfg.applicationId)
            InfoRow("Versão do protocolo", "v${cfg.protocolVersion}")
            InfoRow(
                "Transporte Bluetooth",
                "Classic SPP / RFCOMM (${if (cfg.bleContractConfigured) "Configurado" else "Pendente"})",
            )
            InfoRow("UUID RFCOMM SPP", cfg.classicSppConfig.rfcommUuid?.toString() ?: "Não configurado")
            InfoRow(
                "Backend remoto",
                if (cfg.backendConfigured) "Configurado" else "Pendente de integração",
            )
            Text(
                text = "Pendências externas do projeto:\n" +
                    "• Validação física com pulseira Arduino Uno R3 + módulo HC-06 (Bluetooth Classic SPP/RFCOMM).\n" +
                    "• Integração completa com backend remoto para notificações reais aos contatos.",
                style = MaterialTheme.typography.bodySmall,
                color = SosTextSecondary,
            )
        }
    }
}
