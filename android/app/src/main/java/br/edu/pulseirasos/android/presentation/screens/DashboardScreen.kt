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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import br.edu.pulseirasos.android.domain.model.ReadinessStatus
import br.edu.pulseirasos.android.platform.EmergencyChannelState
import br.edu.pulseirasos.android.presentation.ui.BadgeTone
import br.edu.pulseirasos.android.presentation.ui.InfoRow
import br.edu.pulseirasos.android.presentation.ui.SectionCard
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
) {
    val readinessTone = when (uiState.readiness) {
        ReadinessStatus.READY -> BadgeTone.OK
        ReadinessStatus.NOT_READY,
        ReadinessStatus.BLUETOOTH_DISABLED,
        ReadinessStatus.DEVICE_DISCONNECTED,
        ReadinessStatus.LOCATION_UNAVAILABLE,
        ReadinessStatus.LOCATION_STALE,
        ReadinessStatus.NETWORK_UNAVAILABLE,
        ReadinessStatus.MONITORING_INTERRUPTED,
            -> BadgeTone.WARNING
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "Painel Principal",
            style = MaterialTheme.typography.titleLarge,
        )

        SectionCard(
            title = "Prontidão do Sistema",
            badge = { StatusBadge(uiState.readiness.name, readinessTone) },
        ) {
            Text(
                text = uiState.readinessExplanation,
                style = MaterialTheme.typography.bodyMedium,
            )
            InfoRow("Máquina SOS", uiState.sosSnapshot.state.name)
            InfoRow("Transporte BLE", uiState.bleStatus.transportModeLabel)
            InfoRow("Fase BLE", uiState.bleStatus.phaseName)
            InfoRow(
                "Backend Firebase",
                if (uiState.runtimeConfig?.backendConfigured == true) "Conectado" else "Pendente de integração",
            )
            OutlinedButton(
                onClick = onRefreshStatus,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Atualizar diagnóstico de prontidão")
            }
        }

        SectionCard(
            title = "Pulseira Associada",
            badge = {
                StatusBadge(
                    label = if (uiState.primaryDevice != null) "Cadastrada (Room)" else "Ausente",
                    tone = if (uiState.primaryDevice != null) BadgeTone.INFO else BadgeTone.WARNING,
                )
            },
        ) {
            val device = uiState.primaryDevice
            if (device != null) {
                InfoRow("deviceId lógico", "${device.displayName} (${device.deviceId})")
                InfoRow("bluetoothAddress", device.bluetoothAddress ?: "UNCONFIGURED")
                InfoRow("Conexão BLE", device.connectionState.name)
                InfoRow("Bateria", device.lastKnownBattery?.let { "$it%" } ?: "Não reportada")
                if (device.isSimulatedDemo) {
                    StatusBadge("DEMO / MOCK Simulado", BadgeTone.WARNING)
                }
            } else {
                Text("Nenhuma pulseira registrada localmente.", style = MaterialTheme.typography.bodyMedium)
            }
            OutlinedButton(onClick = onOpenDevice, modifier = Modifier.fillMaxWidth()) {
                Text("Gerenciar Dispositivo / Simulador BLE")
            }
        }

        SectionCard(
            title = "Contato Principal",
            badge = {
                StatusBadge(
                    label = if (uiState.primaryContact != null) "Definido" else "Ausente",
                    tone = if (uiState.primaryContact != null) BadgeTone.INFO else BadgeTone.WARNING,
                )
            },
        ) {
            val contact = uiState.primaryContact
            if (contact != null) {
                InfoRow("Nome", contact.name)
                InfoRow("Verificação Backend", if (contact.isVerified) "Verificado" else "Pendente")
                InfoRow("Opt-in de Alerta", if (contact.notificationOptIn) "Ativo" else "Inativo")
            } else {
                Text("Nenhum contato principal cadastrado.", style = MaterialTheme.typography.bodyMedium)
            }
            OutlinedButton(onClick = onOpenContacts, modifier = Modifier.fillMaxWidth()) {
                Text("Gerenciar Contatos")
            }
        }

        SectionCard(title = "Ambiente do Smartphone") {
            InfoRow(
                "Bluetooth",
                when {
                    !uiState.connectivity.bluetoothSupported -> "Sem suporte no dispositivo"
                    uiState.connectivity.bluetoothEnabled -> "Ligado"
                    else -> "Desligado"
                },
            )
            InfoRow(
                "Permissão Localização",
                when {
                    uiState.permissions.fineLocationGranted -> "Precisa (FINE)"
                    uiState.permissions.coarseLocationGranted -> "Aproximada (COARSE)"
                    else -> "Pendente / Negada"
                },
            )
            InfoRow(
                "Provedor Localização",
                if (uiState.connectivity.locationServicesEnabled) "Ativo" else "Desativado",
            )
            InfoRow(
                "Internet",
                if (uiState.connectivity.internetAvailable) "Disponível" else "Indisponível",
            )
            InfoRow(
                "Notificações / Canal SOS",
                when {
                    uiState.permissions.canPostEmergencyNotifications -> "Liberadas (${uiState.permissions.emergencyChannelState.name})"
                    !uiState.permissions.appNotificationsEnabled -> "Bloqueadas no app"
                    uiState.permissions.emergencyChannelState == EmergencyChannelState.DISABLED_BY_USER -> "Canal Emergência desabilitado"
                    else -> "Permissão pendente"
                },
            )
            InfoRow(
                "Coleta de posição",
                if (uiState.sosSnapshot.isEmergencyActive) "Ativa durante SOS" else "Inativa fora de SOS",
            )
            uiState.permissions.notificationWarningMessage?.let { warning ->
                Text(
                    text = warning,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onOpenEmergency,
                modifier = Modifier.weight(1f),
            ) {
                Text("Tela de Emergência")
            }
            OutlinedButton(
                onClick = onOpenOnboarding,
                modifier = Modifier.weight(1f),
            ) {
                Text("Permissões")
            }
        }
    }
}
