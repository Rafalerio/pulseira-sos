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
import androidx.compose.ui.unit.dp
import br.edu.pulseirasos.android.R
import br.edu.pulseirasos.android.platform.EmergencyChannelState
import br.edu.pulseirasos.android.platform.PermissionSnapshot
import br.edu.pulseirasos.android.presentation.theme.SosBrandDark
import br.edu.pulseirasos.android.presentation.theme.SosBrandSoft
import br.edu.pulseirasos.android.presentation.theme.SosDemo
import br.edu.pulseirasos.android.presentation.theme.SosDemoBorder
import br.edu.pulseirasos.android.presentation.theme.SosDemoLight
import br.edu.pulseirasos.android.presentation.theme.SosTextPrimary
import br.edu.pulseirasos.android.presentation.theme.SosTextSecondary
import br.edu.pulseirasos.android.presentation.ui.BadgeTone
import br.edu.pulseirasos.android.presentation.ui.FeedbackBanner
import br.edu.pulseirasos.android.presentation.ui.InfoRow
import br.edu.pulseirasos.android.presentation.ui.PrimaryActionButton
import br.edu.pulseirasos.android.presentation.ui.SecondaryActionButton
import br.edu.pulseirasos.android.presentation.ui.SectionCard
import br.edu.pulseirasos.android.presentation.ui.SosFormatters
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
        requestNote = "Permissões atualizadas."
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
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Image(
                    painter = painterResource(id = R.drawable.ic_pulseira_brand),
                    contentDescription = "Pulseira SOS",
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
                        StatusBadge(label = "Versão Demonstração", tone = BadgeTone.DEMO)
                    } else {
                        StatusBadge(
                            label = "Segurança pessoal",
                            tone = BadgeTone.INFO,
                            icon = Icons.Rounded.Shield,
                        )
                    }
                }
            }
            Text(
                text = "Assistência conectada ao seu celular quando você precisar.",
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
                    text = "Ambiente de demonstração sem pulseira física e sem envio real de alertas.",
                    style = MaterialTheme.typography.bodySmall,
                    color = SosDemo,
                    modifier = Modifier.padding(14.dp),
                )
            }
        }

        SectionCard(
            title = "Como funciona",
            icon = Icons.Rounded.Shield,
        ) {
            OnboardingStepItem(
                icon = Icons.Rounded.Bluetooth,
                title = "1. Acionamento pela pulseira",
                description = "Ao apertar o botão da pulseira, o pedido chega ao aplicativo via Bluetooth.",
            )
            OnboardingStepItem(
                icon = Icons.Rounded.LocationOn,
                title = "2. Localização exclusiva do celular",
                description = "Sua localização é lida pelo celular apenas enquanto uma emergência estiver ativa.",
            )
            OnboardingStepItem(
                icon = Icons.Rounded.CheckCircle,
                title = "3. Privacidade garantida",
                description = "Fora de emergências, nenhuma localização é coletada ou enviada.",
            )
        }

        SectionCard(
            title = "Bluetooth e notificações",
            icon = Icons.Rounded.Notifications,
            badge = {
                StatusBadge(
                    label = if (permissions.allBleAndNotificationPermissionsGranted) "Liberado" else "Pendente",
                    tone = if (permissions.allBleAndNotificationPermissionsGranted) BadgeTone.OK else BadgeTone.WARNING,
                )
            },
        ) {
            InfoRow(
                label = "Acesso ao Bluetooth",
                value = if (permissions.bluetoothConnectGranted) "Liberado" else "Pendente",
            )
            InfoRow(
                label = "Alertas na tela",
                value = if (permissions.canPostEmergencyNotifications) "Liberados" else "Pendentes",
            )
            InfoRow(
                label = "Canal de emergência",
                value = when (permissions.emergencyChannelState) {
                    EmergencyChannelState.ENABLED_HIGH -> "Ativo"
                    EmergencyChannelState.ENABLED_DOWNGRADED -> "Prioridade reduzida"
                    EmergencyChannelState.DISABLED_BY_USER -> "Desativado nos ajustes"
                    EmergencyChannelState.NOT_CREATED -> "Será ativado automaticamente"
                },
            )
            SosFormatters.notificationWarningUserFriendly(permissions)?.let { warning ->
                FeedbackBanner(message = warning, tone = BadgeTone.WARNING)
            }
            if (missingBleAndNotificationPermissions.isNotEmpty()) {
                SecondaryActionButton(
                    text = "Permitir Bluetooth e notificações",
                    icon = Icons.Rounded.Bluetooth,
                    onClick = { launcher.launch(missingBleAndNotificationPermissions.toTypedArray()) },
                )
            }
        }

        SectionCard(
            title = "Localização em emergências",
            icon = Icons.Rounded.LocationOn,
            badge = {
                StatusBadge(
                    label = when {
                        permissions.fineLocationGranted -> "Precisa"
                        permissions.coarseLocationGranted -> "Aproximada"
                        else -> "Pendente"
                    },
                    tone = when {
                        permissions.fineLocationGranted -> BadgeTone.OK
                        permissions.coarseLocationGranted -> BadgeTone.INFO
                        else -> BadgeTone.WARNING
                    },
                )
            },
        ) {
            Text(
                text = "Necessária somente quando um SOS estiver ativo para informar onde este celular está.",
                style = MaterialTheme.typography.bodySmall,
                color = SosTextSecondary,
            )
            InfoRow(
                label = "Permissão atual",
                value = when {
                    permissions.fineLocationGranted -> "Localização precisa"
                    permissions.coarseLocationGranted -> "Localização aproximada"
                    else -> "Não autorizada"
                },
            )
            if (missingLocationPermissions.isNotEmpty()) {
                SecondaryActionButton(
                    text = if (permissions.coarseLocationGranted) {
                        "Permitir localização precisa"
                    } else {
                        "Permitir acesso à localização"
                    },
                    icon = Icons.Rounded.LocationOn,
                    onClick = { launcher.launch(missingLocationPermissions.toTypedArray()) },
                )
            }
            FeedbackBanner(message = requestNote, tone = BadgeTone.OK)
        }

        SectionCard(
            title = "Checklist inicial de preparação",
            icon = Icons.Rounded.CheckCircle,
        ) {
            InfoRow("1. Bluetooth e notificações", if (permissions.allBleAndNotificationPermissionsGranted) "Liberados" else "Pendente")
            InfoRow("2. Localização em SOS", if (permissions.anyLocationPermissionGranted) "Liberada" else "Pendente")
            InfoRow("3. Pulseira pareada", "Configurar na aba Pulseira (Bluetooth do Android)")
            InfoRow("4. Contato de emergência", "Cadastrar e verificar e-mail na aba Contatos")
        }

        Spacer(modifier = Modifier.height(4.dp))

        PrimaryActionButton(
            text = "Continuar",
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
