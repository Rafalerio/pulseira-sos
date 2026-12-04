package br.edu.pulseirasos.android.presentation.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LocationOff
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import br.edu.pulseirasos.android.core.notification.SosNotificationMode
import br.edu.pulseirasos.android.domain.model.PhoneLocationState
import br.edu.pulseirasos.android.presentation.theme.SosAmber
import br.edu.pulseirasos.android.presentation.theme.SosAmberBorder
import br.edu.pulseirasos.android.presentation.theme.SosAmberLight
import br.edu.pulseirasos.android.presentation.theme.SosBlue
import br.edu.pulseirasos.android.presentation.theme.SosBlueBorder
import br.edu.pulseirasos.android.presentation.theme.SosBlueLight
import br.edu.pulseirasos.android.presentation.theme.SosBrand
import br.edu.pulseirasos.android.presentation.theme.SosBrandBorder
import br.edu.pulseirasos.android.presentation.theme.SosBrandSoft
import br.edu.pulseirasos.android.presentation.theme.SosDemo
import br.edu.pulseirasos.android.presentation.theme.SosDemoLight
import br.edu.pulseirasos.android.presentation.theme.SosGreen
import br.edu.pulseirasos.android.presentation.theme.SosGreenBorder
import br.edu.pulseirasos.android.presentation.theme.SosGreenLight
import br.edu.pulseirasos.android.presentation.theme.SosNeutral
import br.edu.pulseirasos.android.presentation.theme.SosNeutralBorder
import br.edu.pulseirasos.android.presentation.theme.SosNeutralLight
import br.edu.pulseirasos.android.presentation.theme.SosRed
import br.edu.pulseirasos.android.presentation.theme.SosRedBorder
import br.edu.pulseirasos.android.presentation.theme.SosRedLight
import br.edu.pulseirasos.android.presentation.theme.SosTextPrimary
import br.edu.pulseirasos.android.presentation.theme.SosTextSecondary
import br.edu.pulseirasos.android.presentation.ui.BadgeTone
import br.edu.pulseirasos.android.presentation.ui.ConfirmActionDialog
import br.edu.pulseirasos.android.presentation.ui.ExpandableTechnicalSection
import br.edu.pulseirasos.android.presentation.ui.FeedbackBanner
import br.edu.pulseirasos.android.presentation.ui.HeroStatusBanner
import br.edu.pulseirasos.android.presentation.ui.InfoRow
import br.edu.pulseirasos.android.presentation.ui.PrimaryActionButton
import br.edu.pulseirasos.android.presentation.ui.SecondaryActionButton
import br.edu.pulseirasos.android.presentation.ui.SectionCard
import br.edu.pulseirasos.android.presentation.ui.SosFormatters
import br.edu.pulseirasos.android.presentation.ui.SosVisualMode
import br.edu.pulseirasos.android.presentation.ui.StatusBadge
import br.edu.pulseirasos.android.presentation.viewmodel.EmergencyUiState
import br.edu.pulseirasos.android.presentation.viewmodel.LocationCheckUiState

@Composable
fun EmergencyScreen(
    uiState: EmergencyUiState,
    onRefreshDiagnostics: () -> Unit,
    onTriggerSimulatedBleSos: () -> Unit,
    onSimulatePhoneLocationSample: () -> Unit,
    onConfirmClose: () -> Unit,
    modifier: Modifier = Modifier,
    missingLocationPermissions: List<String> = emptyList(),
    onVerifyRealLocation: () -> Unit = {},
    onTrackingLinkCopied: () -> Unit = {},
    shareMessageProvider: () -> String? = { uiState.activeTrackingUrl },
    onOpenPermissions: () -> Unit = {},
) {
    val context = LocalContext.current
    var showCloseDialog by remember { mutableStateOf(false) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        onRefreshDiagnostics()
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        onRefreshDiagnostics()
        if (!uiState.snapshot.isEmergencyActive) {
            onVerifyRealLocation()
        }
    }

    val snap = uiState.snapshot
    val locCap = uiState.locationCapture
    val sample = snap.lastPhoneLocationSample
    val visualMode = SosFormatters.resolveSosVisualMode(snap)
    val locationIssuePresent =
        !uiState.permissions.anyLocationPermissionGranted || !uiState.connectivity.locationServicesEnabled

    ConfirmActionDialog(
        visible = showCloseDialog,
        title = "Encerrar emergência SOS?",
        message = "Ao confirmar, a captura de GPS para imediatamente e o link privado de acompanhamento é revogado.",
        confirmLabel = "Encerrar SOS",
        onConfirm = {
            showCloseDialog = false
            onConfirmClose()
        },
        onDismiss = { showCloseDialog = false },
    )

    val heroMeta = when (visualMode) {
        SosVisualMode.NORMAL -> EmergencyHeroMeta(
            title = "Nenhuma emergência ativa",
            description = "Ao pressionar o botão da pulseira conectada, o atendimento inicia automaticamente.",
            badgeLabel = "Normal",
            tone = BadgeTone.OK,
            icon = Icons.Rounded.Shield,
            container = SosGreenLight,
            border = SosGreenBorder,
            accent = SosGreen,
            pulse = false,
        )

        SosVisualMode.PREPARING -> EmergencyHeroMeta(
            title = "Preparando atendimento SOS",
            description = "Pedido recebido da pulseira. Iniciando registro e localização do celular.",
            badgeLabel = if (snap.isSimulatedSession) "Preparando (Demo)" else "Em preparação",
            tone = if (snap.isSimulatedSession) BadgeTone.DEMO else BadgeTone.INFO,
            icon = Icons.Rounded.Schedule,
            container = SosBlueLight,
            border = SosBlueBorder,
            accent = SosBlue,
            pulse = true,
        )

        SosVisualMode.ACTIVE -> EmergencyHeroMeta(
            title = if (snap.isSimulatedSession) "Emergência simulada ativa" else "Emergência SOS ativa",
            description = if (snap.isSimulatedSession) {
                "Sessão de demonstração ativa sem envio real de alertas."
            } else {
                "Sessão em andamento. A posição deste celular está sendo acompanhada enquanto o SOS estiver aberto."
            },
            badgeLabel = if (snap.isSimulatedSession) "SOS Demo" else "Emergência ativa",
            tone = if (snap.isSimulatedSession) BadgeTone.DEMO else BadgeTone.DANGER,
            icon = Icons.Rounded.Warning,
            container = SosBrandSoft,
            border = SosBrandBorder,
            accent = SosBrand,
            pulse = true,
        )

        SosVisualMode.LOCATION_UNAVAILABLE -> EmergencyHeroMeta(
            title = "Emergência ativa sem localização",
            description = "O pedido de ajuda está ativo, mas o celular ainda não obteve uma posição válida.",
            badgeLabel = "Sem localização",
            tone = BadgeTone.WARNING,
            icon = Icons.Rounded.LocationOff,
            container = SosAmberLight,
            border = SosAmberBorder,
            accent = SosAmber,
            pulse = true,
        )

        SosVisualMode.COMM_FAILURE -> EmergencyHeroMeta(
            title = "Sem comunicação com o servidor",
            description = "Seu pedido foi salvo com segurança no celular e será enviado assim que possível.",
            badgeLabel = "Falha de comunicação",
            tone = BadgeTone.DANGER,
            icon = Icons.Rounded.Error,
            container = SosRedLight,
            border = SosRedBorder,
            accent = SosRed,
            pulse = false,
        )

        SosVisualMode.ENDED -> EmergencyHeroMeta(
            title = "Sessão SOS encerrada",
            description = "O atendimento foi finalizado e a coleta de localização foi interrompida.",
            badgeLabel = "Encerrada",
            tone = BadgeTone.NEUTRAL,
            icon = Icons.Rounded.CheckCircle,
            container = SosNeutralLight,
            border = SosNeutralBorder,
            accent = SosNeutral,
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
        Text("Emergência SOS", style = MaterialTheme.typography.titleLarge, color = SosTextPrimary)

        HeroStatusBanner(
            title = heroMeta.title,
            description = heroMeta.description,
            badgeLabel = heroMeta.badgeLabel,
            badgeTone = heroMeta.tone,
            icon = heroMeta.icon,
            containerColor = heroMeta.container,
            borderColor = heroMeta.border,
            accentColor = heroMeta.accent,
            showConcentricPulse = heroMeta.pulse,
        ) {
            if (snap.isEmergencyActive) {
                InfoRow("Início", SosFormatters.formatTimestampPtBr(snap.sessionStartedAt))
                InfoRow("Situação", SosFormatters.sosStateLabel(snap.state))
                uiState.pairedBraceletId?.let { braceletId ->
                    InfoRow("Pulseira vinculada", uiState.pairedBraceletName ?: braceletId)
                }
                PrimaryActionButton(
                    text = "Encerrar emergência SOS",
                    icon = Icons.Rounded.Close,
                    containerColor = SosRed,
                    onClick = { showCloseDialog = true },
                )
            } else if (!uiState.allowSimulation) {
                Text(
                    text = "O atendimento real inicia somente quando o botão da pulseira física associada for acionado.",
                    style = MaterialTheme.typography.bodySmall,
                    color = SosTextSecondary,
                )
            }
        }

        // Link privado vinculado à pulseira/sessão (visível enquanto SOS estiver ativo)
        val trackingUrl = uiState.activeTrackingUrl
        if (snap.isEmergencyActive && !trackingUrl.isNullOrBlank()) {
            SectionCard(
                title = "Link privado de acompanhamento",
                subtitle = "Acesso exclusivo a esta sessão da pulseira",
                icon = Icons.Rounded.Link,
                badge = {
                    val badgeLabel = when {
                        snap.isSimulatedSession -> "Link Demo"
                        uiState.isRealBackendConfigured && uiState.connectivity.internetAvailable -> "Ativo e restrito"
                        else -> "Aguardando rede"
                    }
                    val badgeTone = when {
                        snap.isSimulatedSession -> BadgeTone.DEMO
                        uiState.isRealBackendConfigured && uiState.connectivity.internetAvailable -> BadgeTone.OK
                        else -> BadgeTone.WARNING
                    }
                    StatusBadge(label = badgeLabel, tone = badgeTone)
                },
            ) {
                (uiState.pairedBraceletId ?: snap.armedDeviceId)?.let { braceletId ->
                    InfoRow("Pulseira / ID", braceletId)
                }
                uiState.primaryContactName?.let { contactName ->
                    InfoRow("Contato principal", contactName)
                }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = SosNeutralLight,
                    border = BorderStroke(1.dp, SosNeutralBorder),
                ) {
                    SelectionContainer {
                        Text(
                            text = trackingUrl,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = SosTextPrimary,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }
                Text(
                    text = "Somente quem receber este link consegue abrir o mapa em tempo real desta sessão. Ao encerrar o SOS, o link é revogado imediatamente.",
                    style = MaterialTheme.typography.bodySmall,
                    color = SosTextSecondary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SecondaryActionButton(
                        text = "Copiar link",
                        icon = Icons.Rounded.ContentCopy,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            clipboard?.setPrimaryClip(
                                ClipData.newPlainText("Link privado Pulseira SOS", trackingUrl),
                            )
                            onTrackingLinkCopied()
                        },
                    )
                    PrimaryActionButton(
                        text = "Compartilhar",
                        icon = Icons.Rounded.Share,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            val message = shareMessageProvider() ?: trackingUrl
                            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, "Emergência Pulseira SOS — Link de acompanhamento")
                                putExtra(Intent.EXTRA_TEXT, message)
                            }
                            runCatching {
                                context.startActivity(
                                    Intent.createChooser(sendIntent, "Compartilhar link de emergência")
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }
                        },
                    )
                }
            }
        }

        // Situação do atendimento e notificações
        SectionCard(
            title = "Situação do atendimento",
            icon = Icons.Rounded.Notifications,
            badge = {
                val badgeTone = when {
                    snap.isSimulatedSession -> BadgeTone.DEMO
                    snap.isEmergencyActive -> BadgeTone.WARNING
                    else -> BadgeTone.NEUTRAL
                }
                StatusBadge(
                    label = if (snap.isSimulatedSession) "Demo" else SosFormatters.sosStateLabel(snap.state),
                    tone = badgeTone,
                )
            },
        ) {
            InfoRow(
                "Servidor de alertas",
                when {
                    uiState.allowSimulation -> "Simulação local (Demo)"
                    !uiState.isRealBackendConfigured -> "Pendente de configuração"
                    uiState.connectivity.internetAvailable -> "Conectado"
                    else -> "Sem internet no celular"
                },
            )
            InfoRow(
                "Notificação aos contatos",
                SosFormatters.alertStateHonestSummary(
                    alertState = snap.alertDeliveryState,
                    confirmationLevel = snap.confirmationLevel,
                    isSimulatedSession = snap.isSimulatedSession,
                    isRealBackendConfigured = uiState.isRealBackendConfigured,
                ),
            )
            InfoRow(
                "Aviso na barra do celular",
                when (uiState.notificationSnapshot.mode) {
                    SosNotificationMode.NONE -> "Desativado fora de SOS"
                    SosNotificationMode.DEMO_SIMULATED_ACTIVE -> "Visível (Demo)"
                    SosNotificationMode.DEMO_SIMULATED_DEGRADED -> "Visível sem localização (Demo)"
                    SosNotificationMode.REAL_FOREGROUND_LOCATION_ACTIVE -> "Ativo durante o SOS"
                    SosNotificationMode.REAL_DEGRADED_NO_LOCATION -> "Ativo sem localização"
                    SosNotificationMode.SUPPRESSED_BY_USER_SETTINGS -> "Bloqueado nos ajustes do celular"
                },
            )
            SosFormatters.notificationWarningUserFriendly(uiState.permissions)?.let { warning ->
                FeedbackBanner(message = warning, tone = BadgeTone.WARNING)
            }
        }

        // Localização real do smartphone + verificação pontual sem sessão SOS
        val sampleIsStale = sample != null && !sample.isMock &&
            (sample.isStale(referenceTime = java.time.Instant.now()) ||
                snap.phoneLocationState == PhoneLocationState.STALE)
        SectionCard(
            title = "Localização do celular",
            subtitle = "Coletada apenas durante emergência ativa",
            icon = Icons.Rounded.Smartphone,
            badge = {
                val label = when {
                    sample?.isMock == true -> "Simulada (Demo)"
                    sampleIsStale -> "Desatualizada"
                    snap.hasValidPhoneLocation -> "Ativa"
                    !snap.isEmergencyActive -> "Inativa fora do SOS"
                    else -> "Aguardando sinal"
                }
                val tone = when {
                    sample?.isMock == true -> BadgeTone.DEMO
                    sampleIsStale -> BadgeTone.WARNING
                    snap.hasValidPhoneLocation -> BadgeTone.OK
                    !snap.isEmergencyActive -> BadgeTone.NEUTRAL
                    else -> BadgeTone.WARNING
                }
                StatusBadge(label = label, tone = tone)
            },
        ) {
            if (snap.isEmergencyActive) {
                InfoRow(
                    "Estado",
                    SosFormatters.phoneLocationStateLabel(
                        state = if (sampleIsStale) PhoneLocationState.STALE else snap.phoneLocationState,
                        isMock = sample?.isMock == true,
                    ),
                )
                InfoRow("Captura", SosFormatters.locationCaptureStateLabel(locCap.captureState))
                InfoRow("Última leitura", SosFormatters.formatTimestampPtBr(sample?.receivedAt))
                sample?.accuracyMeters?.let { acc ->
                    InfoRow("Precisão", "± %.0f metros".format(acc))
                }
                if (sample != null) {
                    InfoRow("Latitude", "%.6f".format(sample.latitude))
                    InfoRow("Longitude", "%.6f".format(sample.longitude))
                    SecondaryActionButton(
                        text = "Abrir mapa",
                        icon = Icons.Rounded.LocationOn,
                        onClick = {
                            runCatching {
                                val uri = Uri.parse(
                                    "https://www.google.com/maps/search/?api=1&query=${sample.latitude},${sample.longitude}",
                                )
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, uri)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }
                        },
                    )
                }
            } else {
                InfoRow(
                    "Permissão",
                    when {
                        uiState.permissions.fineLocationGranted -> "Precisa"
                        uiState.permissions.coarseLocationGranted -> "Aproximada"
                        else -> "Permita o acesso à localização"
                    },
                )
                InfoRow(
                    "Localização do celular",
                    if (uiState.connectivity.locationServicesEnabled) "Ativada" else "Desativada",
                )

                when (val checkState = uiState.locationCheckState) {
                    LocationCheckUiState.Idle -> {
                        Text(
                            text = "Você pode testar a localização real deste celular agora sem iniciar uma emergência.",
                            style = MaterialTheme.typography.bodySmall,
                            color = SosTextSecondary,
                        )
                    }

                    LocationCheckUiState.Checking -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = SosBrand,
                            )
                            Text(
                                text = "Obtendo localização real do aparelho...",
                                style = MaterialTheme.typography.bodySmall,
                                color = SosTextPrimary,
                            )
                        }
                    }

                    is LocationCheckUiState.Verified -> {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            color = SosGreenLight,
                            border = BorderStroke(1.dp, SosGreenBorder),
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                StatusBadge(
                                    label = "Localização real obtida",
                                    tone = BadgeTone.OK,
                                )
                                InfoRow("Latitude", "%.6f".format(checkState.latitude))
                                InfoRow("Longitude", "%.6f".format(checkState.longitude))
                                checkState.accuracyMeters?.let { acc ->
                                    InfoRow("Precisão", "± %.0f metros".format(acc))
                                }
                                InfoRow(
                                    "Modo",
                                    if (checkState.isPrecisePermission) "Precisa" else "Aproximada",
                                )
                                InfoRow("Horário", SosFormatters.formatTimestampPtBr(checkState.capturedAt))
                                Text(
                                    text = "Verificação pontual concluída. Nenhuma sessão de emergência foi iniciada ou salva.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = SosTextSecondary,
                                )
                                SecondaryActionButton(
                                    text = "Abrir mapa",
                                    icon = Icons.Rounded.LocationOn,
                                    onClick = {
                                        runCatching {
                                            val uri = Uri.parse(
                                                "https://www.google.com/maps/search/?api=1&query=${checkState.latitude},${checkState.longitude}",
                                            )
                                            context.startActivity(
                                                Intent(Intent.ACTION_VIEW, uri)
                                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                            )
                                        }
                                    },
                                )
                            }
                        }
                    }

                    is LocationCheckUiState.Failed -> {
                        FeedbackBanner(message = checkState.userMessage, tone = BadgeTone.WARNING)
                        if (checkState.needsPermission && missingLocationPermissions.isNotEmpty()) {
                            SecondaryActionButton(
                                text = "Permitir localização",
                                icon = Icons.Rounded.LocationOn,
                                onClick = {
                                    locationPermissionLauncher.launch(missingLocationPermissions.toTypedArray())
                                },
                            )
                        }
                        if (checkState.needsLocationSettings) {
                            SecondaryActionButton(
                                text = "Ativar localização do celular",
                                icon = Icons.Rounded.LocationOn,
                                onClick = {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                        )
                                    }
                                },
                            )
                        }
                    }
                }

                if (locationIssuePresent && missingLocationPermissions.isNotEmpty() &&
                    uiState.locationCheckState !is LocationCheckUiState.Failed
                ) {
                    SecondaryActionButton(
                        text = "Permitir localização",
                        icon = Icons.Rounded.LocationOn,
                        onClick = {
                            locationPermissionLauncher.launch(missingLocationPermissions.toTypedArray())
                        },
                    )
                }

                PrimaryActionButton(
                    text = "Verificar localização",
                    icon = Icons.Rounded.LocationOn,
                    enabled = uiState.locationCheckState != LocationCheckUiState.Checking,
                    onClick = {
                        if (!uiState.permissions.anyLocationPermissionGranted && missingLocationPermissions.isNotEmpty()) {
                            locationPermissionLauncher.launch(missingLocationPermissions.toTypedArray())
                        } else {
                            onVerifyRealLocation()
                        }
                    },
                )
            }

            if (locationIssuePresent && snap.isEmergencyActive) {
                if (!uiState.permissions.anyLocationPermissionGranted && missingLocationPermissions.isNotEmpty()) {
                    PrimaryActionButton(
                        text = "Permitir localização agora",
                        icon = Icons.Rounded.LocationOn,
                        onClick = {
                            locationPermissionLauncher.launch(missingLocationPermissions.toTypedArray())
                        },
                    )
                }
                if (!uiState.connectivity.locationServicesEnabled) {
                    SecondaryActionButton(
                        text = "Ativar GPS do celular",
                        icon = Icons.Rounded.LocationOn,
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }
                        },
                    )
                }
                SecondaryActionButton(
                    text = "Revisar permissões",
                    icon = Icons.Rounded.LocationOn,
                    onClick = onOpenPermissions,
                )
            }
        }

        // Bloco de simulação exclusivamente na variante Demo
        if (uiState.allowSimulation) {
            SectionCard(
                title = "Simulação de emergência (Modo Demo)",
                subtitle = "Testes locais sem hardware e sem alertas reais",
                icon = Icons.Rounded.Science,
                iconTint = SosDemo,
                iconContainerColor = SosDemoLight,
                badge = { StatusBadge("Sem alerta real", BadgeTone.DEMO) },
            ) {
                PrimaryActionButton(
                    text = if (snap.isEmergencyActive && snap.isSimulatedSession) {
                        "1. Emergência simulada em andamento"
                    } else {
                        "1. Simular acionamento SOS"
                    },
                    icon = Icons.Rounded.PlayArrow,
                    enabled = !(snap.isEmergencyActive && snap.isSimulatedSession),
                    containerColor = SosDemo,
                    onClick = onTriggerSimulatedBleSos,
                )
                SecondaryActionButton(
                    text = "2. Simular nova localização",
                    icon = Icons.Rounded.LocationOn,
                    enabled = snap.isEmergencyActive && snap.isSimulatedSession,
                    onClick = onSimulatePhoneLocationSample,
                )
                FeedbackBanner(message = uiState.lastActionFeedback, tone = BadgeTone.DEMO)
            }

            ExpandableTechnicalSection(
                title = "Detalhes técnicos (Modo Demo)",
                subtitle = "Diagnóstico da simulação",
            ) {
                InfoRow("event_id", snap.activeEventId ?: "-")
                InfoRow("emergency_id", snap.activeEmergencyId ?: "-")
                InfoRow("Estado máquina SOS", snap.state.name)
                InfoRow(
                    "Amostras aceitas / fila",
                    "${locCap.acceptedSamplesCount} / ${locCap.queuedOfflineSamplesCount}"
                )
                Text(text = locCap.statusNote, style = MaterialTheme.typography.bodySmall, color = SosTextSecondary)
            }
        } else {
            FeedbackBanner(message = uiState.lastActionFeedback, tone = BadgeTone.INFO)
        }
    }
}

private data class EmergencyHeroMeta(
    val title: String,
    val description: String,
    val badgeLabel: String,
    val tone: BadgeTone,
    val icon: ImageVector,
    val container: Color,
    val border: Color,
    val accent: Color,
    val pulse: Boolean,
)
