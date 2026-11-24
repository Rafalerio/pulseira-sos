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
            text = "Protótipo acadêmico de alerta de emergência com Arduino Uno R3 e smartphone Android.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        SectionCard(
            title = "Arquitetura Vigente",
            badge = { StatusBadge("Versão 1.2", BadgeTone.INFO) },
        ) {
            Text(
                text = "1. A pulseira utiliza Arduino Uno R3 (botão, LED e motor de vibração) e NÃO possui GPS/GNSS próprio.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = "2. O acionamento SOS será transmitido por módulo BLE externo (GATT Peripheral com Notify/Write, em definição).",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = "3. A localização compartilhada será a do smartphone Android associado (origem PHONE), capturada exclusivamente durante uma sessão SOS ativa (Etapa 04), podendo divergir da posição física da pulseira.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = "4. Execução em segundo plano respeita os limites oficiais do Android; não há garantia após Forçar Parada ou Bluetooth desligado.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }

        SectionCard(
            title = "Permissões desta Etapa (BLE e Notificações)",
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
                text = "As permissões de localização do smartphone serão solicitadas apenas na implementação do provedor Android (Etapa 04) e nunca coletam coordenadas fora de uma emergência.",
                style = MaterialTheme.typography.bodySmall,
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
