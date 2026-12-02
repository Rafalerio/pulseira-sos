package br.edu.pulseirasos.android.presentation.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import br.edu.pulseirasos.android.R
import br.edu.pulseirasos.android.platform.EmergencyChannelState
import br.edu.pulseirasos.android.platform.PermissionSnapshot
import br.edu.pulseirasos.android.presentation.theme.SosBrandDark
import br.edu.pulseirasos.android.presentation.theme.SosBrandSoft
import br.edu.pulseirasos.android.presentation.theme.SosDemo
import br.edu.pulseirasos.android.presentation.theme.SosDemoBorder
import br.edu.pulseirasos.android.presentation.theme.SosDemoLight
import br.edu.pulseirasos.android.presentation.theme.SosRed
import br.edu.pulseirasos.android.presentation.theme.SosTextPrimary
import br.edu.pulseirasos.android.presentation.theme.SosTextSecondary
import br.edu.pulseirasos.android.presentation.ui.BadgeTone
import br.edu.pulseirasos.android.presentation.ui.ExpandableTechnicalSection
import br.edu.pulseirasos.android.presentation.ui.FeedbackBanner
import br.edu.pulseirasos.android.presentation.ui.InfoRow
import br.edu.pulseirasos.android.presentation.ui.PrimaryActionButton
import br.edu.pulseirasos.android.presentation.ui.SecondaryActionButton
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
    isDemoMode: Boolean = false,
) {
    var requestNote by remember { mutableStateOf<String?>(null) }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        onPermissionsUpdated()
        requestNote =
            "Permissões atualizadas. A localização do celular continua desligada fora de emergências."
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Brand Hero
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Image(
                    painter = painterResource(id = R.drawable.ic_pulseira_brand),
                    contentDescription = "Ícone Pulseira SOS",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(16.dp)),
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Pulseira SOS",
                        style = MaterialTheme.typography.headlineMedium,
                        color = SosTextPrimary,
                    )
                    if (isDemoMode) {
                        StatusBadge(
                            label = "Versão Demonstração",
                            tone = BadgeTone.DEMO,
                        )
                    } else {
                        StatusBadge(
                            label = "Proteção pessoal",
                            tone = BadgeTone.INFO,
                            icon = Icons.Rounded.Shield,
                        )
                    }
                }
            }
            Text(
                text = "Assistência rápida quando você mais precisa, conectada ao seu celular.",
                style = MaterialTheme.typography.bodyLarge,
                color = SosTextSecondary,
            )
        }

        if (isDemoMode) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = SosDemoLight,
                border = BorderStroke(1.dp, SosDemoBorder),
            ) {
                Text(
                    text = "Esta versão inclui o Modo Demonstração para testar todo o aplicativo sem a pulseira física e sem enviar alertas reais.",
                    style = MaterialTheme.typography.bodySmall,
                    color = SosDemo,
                    modifier = Modifier.padding(14.dp),
                )
            }
        }

        SectionCard(
            title = "Como o Pulseira SOS protege você",
            icon = Icons.Rounded.Shield,
        ) {
            OnboardingStepItem(
                icon = Icons.Rounded.Bluetooth,
                title = "1. Acionamento pela pulseira",
                description = "Ao pressionar o botão da pulseira pareada via Bluetooth, o pedido de ajuda chega ao celular.",
            )
            OnboardingStepItem(
                icon = Icons.Rounded.LocationOn,
                title = "2. Localização exclusiva do celular",
                description = "A pulseira não possui GPS. Somente quando uma emergência está ativa o aplicativo lê a posição deste smartphone.",
            )
            OnboardingStepItem(
                icon = Icons.Rounded.CheckCircle,
                title = "3. Privacidade fora de emergências",
                description = "Antes de um SOS e logo após encerrar a sessão, nenhuma localização é coletada ou compartilhada.",
            )
        }

        SectionCard(
            title = "Conexão e alertas na tela",
            subtitle = "Necessário para falar com a pulseira e mostrar avisos urgentes",
            icon = Icons.Rounded.Notifications,
            badge = {
                StatusBadge(
                    label = if (permissions.allBleAndNotificationPermissionsGranted) "Liberado" else "Pendente",
                    tone = if (permissions.allBleAndNotificationPermissionsGranted) BadgeTone.OK else BadgeTone.WARNING,
                )
            },
        ) {
            InfoRow(
                label = "Bluetooth para pulseira",
                value = if (permissions.bluetoothConnectGranted) "Liberado" else "Pendente",
            )
            InfoRow(
                label = "Avisos e notificações",
                value = if (permissions.canPostEmergencyNotifications) "Liberados" else "Pendente",
            )
            InfoRow(
                label = "Canal de emergência",
                value = when (permissions.emergencyChannelState) {
                    EmergencyChannelState.ENABLED_HIGH -> "Ativo (Prioridade alta)"
                    EmergencyChannelState.ENABLED_DOWNGRADED -> "Ativo (Silencioso/reduzido)"
                    EmergencyChannelState.DISABLED_BY_USER -> "Desativado nos ajustes"
                    EmergencyChannelState.NOT_CREATED -> "Será criado ao ativar"
                },
            )
            permissions.notificationWarningMessage?.let { warning ->
                FeedbackBanner(message = warning, tone = BadgeTone.WARNING)
            }
            if (missingBleAndNotificationPermissions.isNotEmpty()) {
                SecondaryActionButton(
                    text = "Liberar Bluetooth e notificações",
                    icon = Icons.Rounded.Bluetooth,
                    onClick = { launcher.launch(missingBleAndNotificationPermissions.toTypedArray()) },
                )
            }
        }

        SectionCard(
            title = "Localização para emergências",
            subtitle = "Usada somente durante um pedido de ajuda ativo",
            icon = Icons.Rounded.LocationOn,
            badge = {
                StatusBadge(
                    label = if (permissions.anyLocationPermissionGranted) "Autorizada" else "Pendente",
                    tone = if (permissions.anyLocationPermissionGranted) BadgeTone.OK else BadgeTone.WARNING,
                )
            },
        ) {
            Text(
                text = "Se você acionar o SOS, seu contato principal precisa saber onde o seu celular está. Fora de uma emergência, esta permissão não é utilizada.",
                style = MaterialTheme.typography.bodySmall,
                color = SosTextSecondary,
            )
            InfoRow(
                label = "Localização do celular",
                value = when {
                    permissions.fineLocationGranted -> "Precisa (recomendada)"
                    permissions.coarseLocationGranted -> "Aproximada"
                    else -> "Ainda não autorizada"
                },
            )
            if (missingLocationPermissions.isNotEmpty()) {
                SecondaryActionButton(
                    text = "Autorizar localização para SOS",
                    icon = Icons.Rounded.LocationOn,
                    onClick = { launcher.launch(missingLocationPermissions.toTypedArray()) },
                )
            }
            FeedbackBanner(message = requestNote, tone = BadgeTone.OK)
        }

        ExpandableTechnicalSection(
            title = "Informações de funcionamento em segundo plano",
            subtitle = "Limitações naturais do sistema Android",
        ) {
            Text(
                text = "• A comunicação física utiliza Bluetooth Classic SPP com módulo HC-06 previamente pareado nas configurações do Android.\n" +
                    "• Se você desligar o Bluetooth, revogar permissões ou encerrar o aplicativo à força nas configurações do sistema, o monitoramento será interrompido até reabri-lo.",
                style = MaterialTheme.typography.bodySmall,
                color = SosTextSecondary,
            )
        }

        Spacer(modifier = Modifier.height(4.dp))

        PrimaryActionButton(
            text = "Entrar no Pulseira SOS",
            onClick = onContinueToDashboard,
        )
    }
}

@Composable
private fun OnboardingStepItem(
    icon: ImageVector,
    title: String,
    description: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(SosBrandSoft),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = SosBrandDark,
                modifier = Modifier.size(18.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = SosTextPrimary,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = SosTextSecondary,
            )
        }
    }
}
