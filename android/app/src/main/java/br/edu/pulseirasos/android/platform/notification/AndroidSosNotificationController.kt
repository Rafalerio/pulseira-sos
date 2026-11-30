package br.edu.pulseirasos.android.platform.notification

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import br.edu.pulseirasos.android.app.MainActivity
import br.edu.pulseirasos.android.core.notification.NotificationPostOutcome
import br.edu.pulseirasos.android.core.notification.SosNotificationController
import br.edu.pulseirasos.android.core.notification.SosNotificationMode
import br.edu.pulseirasos.android.core.notification.SosNotificationSnapshot
import br.edu.pulseirasos.android.platform.NotificationChannelsConfig
import br.edu.pulseirasos.android.platform.PermissionStatusProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Implementação Android para o ciclo de vida das notificações SOS.
 *
 * - Mantém IDs mutuamente exclusivos por função (`4102` FGS real, `4103` degradado, `4104` DEMO/MOCK)
 *   sem interferir no ID `4101` (`CHANNEL_MONITORING`, exclusivo do `BleMonitorForegroundService`).
 * - Respeita estritamente `POST_NOTIFICATIONS`, bloqueio geral do app e bloqueio individual do canal
 *   `NotificationChannelsConfig.CHANNEL_EMERGENCY`, sem recriar canais com novos IDs.
 * - Garante `VISIBILITY_PRIVATE` + `publicVersion` sanitizada na tela bloqueada (nunca exibe
 *   coordenadas, tokens ou telefones).
 */
class AndroidSosNotificationController(
    context: Context,
    private val permissionStatusProvider: PermissionStatusProvider,
) : SosNotificationController {

    private val appContext: Context = context.applicationContext

    private val _snapshot = MutableStateFlow(SosNotificationSnapshot())
    override val snapshot: StateFlow<SosNotificationSnapshot> = _snapshot.asStateFlow()

    override fun showDemoSosNotification(
        emergencyId: String,
        hasSimulatedSample: Boolean,
    ): NotificationPostOutcome {
        cancelById(NOTIFICATION_ID_SOS_LOCATION)
        cancelById(NOTIFICATION_ID_SOS_DEGRADED)

        val denialReason = checkNotificationBlockReason()
        if (denialReason != null) {
            cancelById(NOTIFICATION_ID_SOS_DEMO)
            _snapshot.value = SosNotificationSnapshot(
                mode = SosNotificationMode.SUPPRESSED_BY_USER_SETTINGS,
                activeEmergencyId = emergencyId,
                isSimulatedDemo = true,
                lastSuppressedReason = denialReason,
            )
            return NotificationPostOutcome.Suppressed(denialReason)
        }

        val title = "DEMO / MOCK — Emergência SOS Simulada"
        val body = if (hasSimulatedSample) {
            "DEMO / MOCK: posição simulada processada localmente (sem compartilhamento real)."
        } else {
            "DEMO / MOCK: sessão simulada ativa (sem alerta real e sem serviço real de localização)."
        }
        val publicTitle = "DEMO / MOCK — Simulação SOS em andamento"
        val publicBody = "Ensaio local sem envio real de alertas ou localização."

        val notification = buildSanitizedNotification(
            context = appContext,
            channelId = NotificationChannelsConfig.CHANNEL_EMERGENCY,
            title = title,
            body = body,
            publicTitle = publicTitle,
            publicBody = publicBody,
            ongoing = true,
            autoCancel = false,
            priority = NotificationCompat.PRIORITY_HIGH,
        )

        return postSafely(
            notificationId = NOTIFICATION_ID_SOS_DEMO,
            notification = notification,
            nextSnapshot = SosNotificationSnapshot(
                mode = SosNotificationMode.DEMO_SIMULATED_ACTIVE,
                activeEmergencyId = emergencyId,
                isSimulatedDemo = true,
                title = title,
                body = body,
            ),
        )
    }

    override fun onRealLocationForegroundActive(
        emergencyId: String,
        hasValidSample: Boolean,
    ): NotificationPostOutcome {
        cancelById(NOTIFICATION_ID_SOS_DEGRADED)
        cancelById(NOTIFICATION_ID_SOS_DEMO)

        val denialReason = checkNotificationBlockReason()
        if (denialReason != null) {
            _snapshot.value = SosNotificationSnapshot(
                mode = SosNotificationMode.SUPPRESSED_BY_USER_SETTINGS,
                activeEmergencyId = emergencyId,
                isSimulatedDemo = false,
                lastSuppressedReason = denialReason,
            )
            return NotificationPostOutcome.Suppressed(denialReason)
        }

        val title = "Emergência SOS Ativa"
        val body = if (hasValidSample) {
            "Capturando localização do smartphone associado durante a sessão SOS."
        } else {
            "Serviço de localização ativo — aguardando posição atual do smartphone."
        }
        _snapshot.value = SosNotificationSnapshot(
            mode = SosNotificationMode.REAL_FOREGROUND_LOCATION_ACTIVE,
            activeEmergencyId = emergencyId,
            isSimulatedDemo = false,
            title = title,
            body = body,
        )
        return NotificationPostOutcome.Posted
    }

    override fun showDegradedSosNotification(
        emergencyId: String,
        sanitizedReason: String,
        isSimulatedDemo: Boolean,
    ): NotificationPostOutcome {
        cancelById(NOTIFICATION_ID_SOS_LOCATION)
        cancelById(NOTIFICATION_ID_SOS_DEMO)

        val denialReason = checkNotificationBlockReason()
        if (denialReason != null) {
            cancelById(NOTIFICATION_ID_SOS_DEGRADED)
            _snapshot.value = SosNotificationSnapshot(
                mode = SosNotificationMode.SUPPRESSED_BY_USER_SETTINGS,
                activeEmergencyId = emergencyId,
                isSimulatedDemo = isSimulatedDemo,
                lastSuppressedReason = denialReason,
            )
            return NotificationPostOutcome.Suppressed(denialReason)
        }

        val title = if (isSimulatedDemo) {
            "DEMO / MOCK — SOS Simulado (Localização Indisponível)"
        } else {
            "Emergência SOS Ativa — Localização Indisponível"
        }
        val body = if (isSimulatedDemo) {
            "DEMO / MOCK: sessão simulada mantida sem localização ($sanitizedReason)."
        } else {
            "Localização indisponível no momento; abra o aplicativo para iniciar ou retomar a localização."
        }
        val publicTitle = if (isSimulatedDemo) {
            "DEMO / MOCK — Simulação SOS (sem localização)"
        } else {
            "Emergência SOS ativa — localização indisponível"
        }
        val publicBody = "Abra o aplicativo para verificar o estado da sessão."

        val notification = buildSanitizedNotification(
            context = appContext,
            channelId = NotificationChannelsConfig.CHANNEL_EMERGENCY,
            title = title,
            body = body,
            publicTitle = publicTitle,
            publicBody = publicBody,
            ongoing = true,
            autoCancel = false,
            priority = NotificationCompat.PRIORITY_HIGH,
        )

        return postSafely(
            notificationId = NOTIFICATION_ID_SOS_DEGRADED,
            notification = notification,
            nextSnapshot = SosNotificationSnapshot(
                mode = if (isSimulatedDemo) {
                    SosNotificationMode.DEMO_SIMULATED_DEGRADED
                } else {
                    SosNotificationMode.REAL_DEGRADED_NO_LOCATION
                },
                activeEmergencyId = emergencyId,
                isSimulatedDemo = isSimulatedDemo,
                title = title,
                body = body,
            ),
        )
    }

    override fun clearAllSosNotifications() {
        cancelById(NOTIFICATION_ID_SOS_LOCATION)
        cancelById(NOTIFICATION_ID_SOS_DEGRADED)
        cancelById(NOTIFICATION_ID_SOS_DEMO)
        _snapshot.value = SosNotificationSnapshot(mode = SosNotificationMode.NONE)
    }

    private fun checkNotificationBlockReason(): String? {
        NotificationChannelsConfig.registerAll(appContext)
        val perms = permissionStatusProvider.currentSnapshot()
        return if (perms.canPostEmergencyNotifications) {
            null
        } else {
            perms.notificationWarningMessage
                ?: "Notificações de emergência desabilitadas nas configurações do Android."
        }
    }

    private fun postSafely(
        notificationId: Int,
        notification: Notification,
        nextSnapshot: SosNotificationSnapshot,
    ): NotificationPostOutcome {
        return try {
            val manager = appContext.getSystemService(NotificationManager::class.java)
            if (manager == null) {
                val reason = "NotificationManager indisponível neste dispositivo."
                _snapshot.value = nextSnapshot.copy(
                    mode = SosNotificationMode.SUPPRESSED_BY_USER_SETTINGS,
                    lastSuppressedReason = reason,
                )
                return NotificationPostOutcome.Suppressed(reason)
            }
            manager.notify(notificationId, notification)
            _snapshot.value = nextSnapshot
            NotificationPostOutcome.Posted
        } catch (se: SecurityException) {
            val reason = "Sistema recusou exibição de notificação (${se.javaClass.simpleName})."
            _snapshot.value = nextSnapshot.copy(
                mode = SosNotificationMode.SUPPRESSED_BY_USER_SETTINGS,
                lastSuppressedReason = reason,
            )
            NotificationPostOutcome.Suppressed(reason)
        } catch (re: RuntimeException) {
            val reason = "Falha ao publicar notificação (${re.javaClass.simpleName})."
            _snapshot.value = nextSnapshot.copy(
                mode = SosNotificationMode.SUPPRESSED_BY_USER_SETTINGS,
                lastSuppressedReason = reason,
            )
            NotificationPostOutcome.Suppressed(reason)
        }
    }

    private fun cancelById(notificationId: Int) {
        cancelNotification(appContext, notificationId)
    }

    companion object {
        const val NOTIFICATION_ID_BLE_MONITOR: Int = 4101
        const val NOTIFICATION_ID_SOS_LOCATION: Int = 4102
        const val NOTIFICATION_ID_SOS_DEGRADED: Int = 4103
        const val NOTIFICATION_ID_SOS_DEMO: Int = 4104

        fun cancelNotification(context: Context, notificationId: Int) {
            runCatching {
                context.getSystemService(NotificationManager::class.java)?.cancel(notificationId)
            }
        }

        fun buildSanitizedNotification(
            context: Context,
            channelId: String,
            title: String,
            body: String,
            publicTitle: String = title,
            publicBody: String = "Toque para abrir o Pulseira SOS.",
            ongoing: Boolean,
            autoCancel: Boolean,
            priority: Int = NotificationCompat.PRIORITY_DEFAULT,
        ): Notification {
            NotificationChannelsConfig.registerAll(context)
            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                0,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            val publicVersion = NotificationCompat.Builder(context, channelId)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle(publicTitle)
                .setContentText(publicBody)
                .setOnlyAlertOnce(true)
                .setPriority(priority)
                .build()

            return NotificationCompat.Builder(context, channelId)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setOngoing(ongoing)
                .setAutoCancel(autoCancel)
                .setOnlyAlertOnce(true)
                .setPriority(priority)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicVersion)
                .setContentIntent(pendingIntent)
                .build()
        }
    }
}
