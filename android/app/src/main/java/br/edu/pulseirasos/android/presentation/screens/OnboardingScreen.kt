package br.edu.pulseirasos.android.presentation.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import br.edu.pulseirasos.android.platform.EmergencyChannelState
import br.edu.pulseirasos.android.platform.PermissionSnapshot
import br.edu.pulseirasos.android.presentation.ui.BadgeTone
import br.edu.pulseirasos.android.presentation.ui.InfoRow
import br.edu.pulseirasos.android.presentation.ui.SectionCard
import br.edu.pulseirasos.android.presentation.ui.StatusBadge

@Composable
fun OnboardingScreen(
    permissions: PermissionSnapshot,
    missingBleAndNotificationPermissions: List<String>,
    missingLocationPermissions: List<String>,
    onPermissionsUpdated: () -> Unit,
    onContinueToDashboard: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var requestNote by remember { mutableStateOf<String?>(null) }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        onPermissionsUpdated()
        requestNote = "Permissões atualizadas. Nenhuma coordenada é coletada fora de uma sessão SOS ativa."
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "Bem-vindo ao Pulseira SOS",
            style = MaterialTheme.typography.titleLarge,
        )
        Text(
            text = "Aplicativo Android de alerta e compartilhamento controlado de localização durante emergências.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        SectionCard(
            title = "Como funciona e limitações reais",
            badge = { StatusBadge("Arquitetura v1.2", BadgeTone.INFO) },
        ) {
            Text(
                text = "1. O aplicativo recebe o acionamento SOS por Bluetooth Classic SPP (HC-06 previamente pareado) a partir da pulseira associada.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = "2. A pulseira não possui GPS. A posição compartilhada é exclusivamente a do smartphone Android associado e pode não coincidir com a posição física da pulseira.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = "3. A localização do telefone NUNCA é solicitada, persistida ou transmitida antes de uma sessão SOS ativa, sendo interrompida imediatamente no encerramento.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = "4. Execução em segundo plano respeita os limites do Android; não há garantia após Forçar Parada, Bluetooth desligado ou revogação de permissões.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }

        SectionCard(
            title = "Etapa 1 — Permissões de Bluetooth e Notificações",
            badge = {
                StatusBadge(
                    label = if (permissions.allBleAndNotificationPermissionsGranted) "Concedidas" else "Pendentes",
                    tone = if (permissions.allBleAndNotificationPermissionsGranted) BadgeTone.OK else BadgeTone.WARNING,
                )
            },
        ) {
            InfoRow(
                label = "Bluetooth (BLUETOOTH_CONNECT)",
                value = if (permissions.bluetoothConnectGranted) "Concedida" else "Pendente",
            )
            InfoRow(
                label = "Notificações (POST_NOTIFICATIONS)",
                value = if (permissions.postNotificationsGranted) "Concedida" else "Pendente",
            )
            InfoRow(
                label = "Notificações do app",
                value = if (permissions.appNotificationsEnabled) "Habilitadas" else "Bloqueadas pelo usuário",
            )
            InfoRow(
                label = "Canal 'Emergência SOS Ativa'",
                value = when (permissions.emergencyChannelState) {
                    EmergencyChannelState.ENABLED_HIGH -> "Ativo (Importância Alta)"
                    EmergencyChannelState.ENABLED_DOWNGRADED -> "Ativo (Importância Reduzida)"
                    EmergencyChannelState.DISABLED_BY_USER -> "Desabilitado pelo usuário"
                    EmergencyChannelState.NOT_CREATED -> "Não registrado"
                },
            )
            permissions.notificationWarningMessage?.let { warning ->
                Text(
                    text = warning,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (missingBleAndNotificationPermissions.isNotEmpty()) {
                OutlinedButton(
                    onClick = { launcher.launch(missingBleAndNotificationPermissions.toTypedArray()) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Conceder Bluetooth e Notificações")
                }
            }
        }

        SectionCard(
            title = "Etapa 2 — Permissão de Localização para Emergências SOS",
            badge = {
                StatusBadge(
                    label = if (permissions.anyLocationPermissionGranted) "Autorizada" else "Pendente",
                    tone = if (permissions.anyLocationPermissionGranted) BadgeTone.OK else BadgeTone.WARNING,
                )
            },
        ) {
            Text(
                text = "Por que é necessária: quando um evento SOS válido for recebido, o aplicativo precisará capturar a posição deste smartphone para compartilhar com o seu contato principal. Nenhuma consulta de localização ocorre antes de uma emergência.",
                style = MaterialTheme.typography.bodySmall,
            )
            InfoRow(
                label = "Localização precisa (FINE)",
                value = if (permissions.fineLocationGranted) "Concedida" else "Não concedida",
            )
            InfoRow(
                label = "Localização aproximada (COARSE)",
                value = if (permissions.coarseLocationGranted) "Concedida" else "Não concedida",
            )
            if (missingLocationPermissions.isNotEmpty()) {
                OutlinedButton(
                    onClick = { launcher.launch(missingLocationPermissions.toTypedArray()) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Autorizar permissão para uso futuro em SOS")
                }
            }
            if (requestNote != null) {
                Text(
                    text = requestNote!!,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        Button(
            onClick = onContinueToDashboard,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Ir para o Painel Principal")
        }
    }
}
