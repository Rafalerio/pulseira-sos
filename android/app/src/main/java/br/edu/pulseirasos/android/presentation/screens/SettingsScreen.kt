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
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import br.edu.pulseirasos.android.BuildConfig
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
    onOpenLocationVerification: () -> Unit = {},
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

        SectionCard(
            title = "Pulseira",
            icon = Icons.Rounded.Watch,
            badge = {
                StatusBadge(
                    label = when {
                        isSimulatorSelected && cfg.isDemoMode -> "Modo Demo"
                        primaryDevice != null -> "Configurada"
                        else -> "Não configurada"
                    },
                    tone = when {
                        isSimulatorSelected && cfg.isDemoMode -> BadgeTone.DEMO
                        primaryDevice != null -> BadgeTone.OK
                        else -> BadgeTone.WARNING
                    },
                )
            },
        ) {
            if (primaryDevice != null) {
                InfoRow("Dispositivo", primaryDevice.displayName)
                InfoRow(
                    "Conexão",
                    SosFormatters.connectionStateLabel(
                        state = primaryDevice.connectionState,
                        isSimulation = cfg.isDemoMode && (isSimulatorSelected || primaryDevice.isSimulatedDemo),
                    ),
                )
            } else {
                Text(
                    text = "Nenhuma pulseira selecionada ainda.",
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

        SectionCard(
            title = "Permissões",
            icon = Icons.Rounded.Shield,
            badge = {
                StatusBadge(
                    label = if (uiState.permissions.allEssentialPermissionsGranted) "Liberadas" else "Pendentes",
                    tone = if (uiState.permissions.allEssentialPermissionsGranted) BadgeTone.OK else BadgeTone.WARNING,
                )
            },
        ) {
            InfoRow(
                "Bluetooth",
                if (uiState.permissions.bluetoothConnectGranted) "Permitido" else "Permita o acesso",
            )
            InfoRow(
                "Localização em SOS",
                when {
                    uiState.permissions.fineLocationGranted -> "Precisa"
                    uiState.permissions.coarseLocationGranted -> "Aproximada"
                    else -> "Permita o acesso"
                },
            )
            InfoRow(
                "Notificações",
                if (uiState.permissions.postNotificationsGranted) "Permitidas" else "Permita o acesso",
            )
            SecondaryActionButton(
                text = "Revisar permissões",
                icon = Icons.Rounded.Shield,
                onClick = onOpenPermissions,
            )
        }

        SectionCard(
            title = "Notificações",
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
                if (uiState.permissions.appNotificationsEnabled) "Ativadas" else "Bloqueadas nos ajustes",
            )
            InfoRow(
                "Canal de emergência",
                when (uiState.permissions.emergencyChannelState) {
                    EmergencyChannelState.ENABLED_HIGH -> "Ativo"
                    EmergencyChannelState.ENABLED_DOWNGRADED -> "Prioridade reduzida"
                    EmergencyChannelState.DISABLED_BY_USER -> "Desativado"
                    EmergencyChannelState.NOT_CREATED -> "Aguardando ativação"
                },
            )
            SosFormatters.notificationWarningUserFriendly(uiState.permissions)?.let { warning ->
                FeedbackBanner(message = warning, tone = BadgeTone.WARNING)
            }
        }

        SectionCard(
            title = "Localização e conexões",
            icon = Icons.Rounded.Bluetooth,
        ) {
            InfoRow(
                "Bluetooth do celular",
                when {
                    !uiState.connectivity.bluetoothSupported -> "Não disponível"
                    uiState.connectivity.bluetoothEnabled -> "Ligado"
                    else -> "Desligado"
                },
            )
            InfoRow(
                "Localização do celular",
                if (uiState.connectivity.locationServicesEnabled) "Ativada" else "Desativada",
            )
            InfoRow(
                "Internet",
                if (uiState.connectivity.internetAvailable) "Conectada" else "Sem internet",
            )
            SecondaryActionButton(
                text = "Verificar localização do celular",
                icon = Icons.Rounded.LocationOn,
                onClick = onOpenLocationVerification,
            )
            SecondaryActionButton(
                text = "Atualizar status",
                icon = Icons.Rounded.Refresh,
                onClick = onRefreshDiagnostics,
            )
        }

        SectionCard(
            title = "Sobre o aplicativo",
            icon = Icons.Rounded.Info,
            badge = {
                if (cfg.isDemoMode) {
                    StatusBadge(label = "Demo", tone = BadgeTone.DEMO)
                }
            },
        ) {
            InfoRow("Aplicativo", "Pulseira SOS")
            InfoRow("Versão", cfg.versionName)
            InfoRow("Privacidade", "Localização lida somente durante emergência ativa")
            InfoRow("Retenção de histórico", "${cfg.coordinateRetentionHours} horas após o encerramento")
        }

        if (BuildConfig.DEBUG || cfg.isDemoMode) {
            ExpandableTechnicalSection(
                title = "Diagnóstico técnico (Debug/Demo)",
                subtitle = "Informações internas ocultas na versão de produção",
            ) {
                InfoRow("Variante", cfg.buildModeLabel)
                InfoRow("Protocolo serial", "v${cfg.protocolVersion}")
                InfoRow("Backend confiável", if (cfg.backendConfigured) "Configurado" else "Pendente")
                InfoRow("Firebase RTDB", if (cfg.firebaseDatabaseUrl.isNotBlank()) "Configurado" else "Pendente")
            }
        }
    }
}
