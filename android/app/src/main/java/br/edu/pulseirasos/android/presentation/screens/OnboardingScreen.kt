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
import br.edu.pulseirasos.android.platform.PermissionSnapshot
import br.edu.pulseirasos.android.presentation.ui.BadgeTone
import br.edu.pulseirasos.android.presentation.ui.InfoRow
import br.edu.pulseirasos.android.presentation.ui.SectionCard
import br.edu.pulseirasos.android.presentation.ui.StatusBadge

@Composable
fun OnboardingScreen(
    permissions: PermissionSnapshot,
    missingPermissions: List<String>,
    onPermissionsUpdated: () -> Unit,
    onContinueToDashboard: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var requestNote by remember { mutableStateOf<String?>(null) }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        onPermissionsUpdated()
        requestNote = "Estado de permissões atualizado."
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
            text = "Sistema acadêmico de alerta de emergência integrado à pulseira Arduino.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        SectionCard(
            title = "Como funciona",
            badge = { StatusBadge("Arquitetura v1.1", BadgeTone.INFO) },
        ) {
            Text(
                text = "1. A pulseira Arduino possui botão físico e receptor GPS/GNSS próprio.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = "2. O smartphone atua apenas como ponte Bluetooth Low Energy (BLE) e internet.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = "3. Este aplicativo NÃO coleta a localização/GPS do telefone.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = "4. Execução em segundo plano está sujeita às restrições oficiais do Android e do fabricante.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }

        SectionCard(
            title = "Permissões necessárias (sem localização)",
            badge = {
                StatusBadge(
                    label = if (permissions.allEssentialPermissionsGranted) "Concedidas" else "Pendentes",
                    tone = if (permissions.allEssentialPermissionsGranted) BadgeTone.OK else BadgeTone.WARNING,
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
            Text(
                text = "Permissões de GPS/localização do smartphone não são solicitadas.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (missingPermissions.isNotEmpty()) {
                OutlinedButton(
                    onClick = { launcher.launch(missingPermissions.toTypedArray()) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Solicitar permissões BLE e Notificações")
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
