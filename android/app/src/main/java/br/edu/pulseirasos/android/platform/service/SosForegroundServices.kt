package br.edu.pulseirasos.android.platform.service

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import br.edu.pulseirasos.android.app.MainActivity
import br.edu.pulseirasos.android.app.SosApplication
import br.edu.pulseirasos.android.core.ble.BleConnectionPhase
import br.edu.pulseirasos.android.core.location.ServiceStartOutcome
import br.edu.pulseirasos.android.core.location.SosServiceController
import br.edu.pulseirasos.android.platform.NotificationChannelsConfig

/**
 * Controlador Android para os dois Foreground Services separados (`v1.2 §5.1–5.3 e §8.5`):
 * 1. `BleMonitorForegroundService` (`connectedDevice`): dedicado exclusivamente ao enlace BLE real.
 * 2. `SosLocationForegroundService` (`location`): dedicado exclusivamente à captura de localização
 *    do smartphone durante sessão SOS ativa.
 *
 * Trata `ForegroundServiceStartNotAllowedException` (API 31+) e `SecurityException` (API 34+)
 * mantendo notificações coerentes com o estado real dos serviços e sem usar mecanismos não oficiais.
 */
class AndroidSosServiceController(
    context: Context,
) : SosServiceController {

    private val appContext: Context = context.applicationContext

    override fun startOrUpdateBleMonitoringService(
        deviceId: String,
        isConnected: Boolean,
    ): ServiceStartOutcome {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH_CONNECT) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return ServiceStartOutcome.RestrictedByPlatform(
                "Permissão BLUETOOTH_CONNECT ausente para iniciar o serviço connectedDevice.",
            )
        }

        val intent = Intent(appContext, BleMonitorForegroundService::class.java).apply {
            action = BleMonitorForegroundService.ACTION_START
            putExtra(BleMonitorForegroundService.EXTRA_DEVICE_ID, deviceId)
            putExtra(BleMonitorForegroundService.EXTRA_IS_CONNECTED, isConnected)
        }
        return startForegroundSafely(intent, "monitoramento BLE (connectedDevice)")
    }

    override fun stopBleMonitoringService() {
        runCatching {
            appContext.stopService(Intent(appContext, BleMonitorForegroundService::class.java))
        }
        cancelNotification(appContext, NOTIFICATION_ID_BLE_MONITOR)
    }

    override fun startOrUpdateSosLocationService(
        emergencyId: String,
        statusText: String,
    ): ServiceStartOutcome {
        val hasFine = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasFine && !hasCoarse) {
            return ServiceStartOutcome.RestrictedByPlatform(
                "Sem permissão de localização para iniciar o Foreground Service location.",
            )
        }

        val lm = appContext.getSystemService(LocationManager::class.java)
        if (lm == null || !LocationManagerCompat.isLocationEnabled(lm)) {
            return ServiceStartOutcome.RestrictedByPlatform(
                "Serviço de localização do sistema desativado; sessão SOS mantida em modo degradado.",
            )
        }

        val intent = Intent(appContext, SosLocationForegroundService::class.java).apply {
            action = SosLocationForegroundService.ACTION_START
            putExtra(SosLocationForegroundService.EXTRA_EMERGENCY_ID, emergencyId)
            putExtra(SosLocationForegroundService.EXTRA_STATUS_TEXT, statusText)
        }
        return startForegroundSafely(intent, "captura de localização SOS (location)")
    }

    override fun stopSosLocationService() {
        runCatching {
            appContext.stopService(Intent(appContext, SosLocationForegroundService::class.java))
        }
        cancelNotification(appContext, NOTIFICATION_ID_SOS_LOCATION)
    }

    override fun notifyDegradedSosWithoutLocation(reason: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        val notification = buildPrivateNotification(
            context = appContext,
            channelId = NotificationChannelsConfig.CHANNEL_EMERGENCY,
            title = "Emergência SOS ativa — localização indisponível",
            body = "Abra o aplicativo para iniciar ou retomar a localização do smartphone durante o SOS.",
            ongoing = false,
            autoCancel = true,
        )
        manager.notify(NOTIFICATION_ID_SOS_DEGRADED, notification)
    }

    override fun clearSosNotifications() {
        cancelNotification(appContext, NOTIFICATION_ID_SOS_LOCATION)
        cancelNotification(appContext, NOTIFICATION_ID_SOS_DEGRADED)
    }

    private fun startForegroundSafely(intent: Intent, description: String): ServiceStartOutcome {
        return try {
            ContextCompat.startForegroundService(appContext, intent)
            ServiceStartOutcome.Started
        } catch (e: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException) {
                ServiceStartOutcome.RestrictedByPlatform(
                    "Android restringiu início de $description em segundo plano; abra o aplicativo para ativar a localização do smartphone.",
                )
            } else if (e is SecurityException) {
                ServiceStartOutcome.RestrictedByPlatform(
                    "Restrição de permissão Android ao iniciar $description; sessão SOS mantida em modo degradado.",
                )
            } else {
                ServiceStartOutcome.RestrictedByPlatform(
                    "Não foi possível iniciar o serviço de $description (${e.javaClass.simpleName}).",
                )
            }
        }
    }

    companion object {
        internal const val NOTIFICATION_ID_BLE_MONITOR: Int = 4101
        internal const val NOTIFICATION_ID_SOS_LOCATION: Int = 4102
        internal const val NOTIFICATION_ID_SOS_DEGRADED: Int = 4103
    }
}

/**
 * Foreground Service do tipo `connectedDevice` (`v1.2 §5.1`).
 * Usa `START_NOT_STICKY` e valida no início se há enlace BLE físico configurado/ativo para
 * nunca exibir notificação falsa de monitoramento após morte de processo.
 */
class BleMonitorForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelfSafely()
            return START_NOT_STICKY
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            stopSelfSafely()
            return START_NOT_STICKY
        }

        val container = (application as? SosApplication)?.container
        val bleSnap = container?.bleTransport?.snapshot?.value
        val activePhysicalBle = bleSnap != null &&
            !bleSnap.isSimulatedDemo &&
            bleSnap.isContractConfigured &&
            bleSnap.phase in setOf(
                BleConnectionPhase.CONNECTING,
                BleConnectionPhase.DISCOVERING_SERVICES,
                BleConnectionPhase.ENABLING_NOTIFICATIONS,
                BleConnectionPhase.READY,
            )

        if (!activePhysicalBle) {
            stopSelfSafely()
            return START_NOT_STICKY
        }

        val deviceLabel = intent?.getStringExtra(EXTRA_DEVICE_ID) ?: bleSnap?.connectedDeviceId ?: "pulseira"
        val isConnected = intent?.getBooleanExtra(EXTRA_IS_CONNECTED, false) == true ||
            bleSnap?.phase == BleConnectionPhase.READY

        val bodyText = if (isConnected) {
            "Conectado à pulseira ($deviceLabel) — monitoramento BLE ativo."
        } else {
            "Conectando à pulseira ($deviceLabel)..."
        }

        val notification = buildPrivateNotification(
            context = this,
            channelId = NotificationChannelsConfig.CHANNEL_MONITORING,
            title = "Pulseira SOS — Monitoramento BLE",
            body = bodyText,
            ongoing = true,
            autoCancel = false,
        )

        return try {
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            } else {
                0
            }
            ServiceCompat.startForeground(
                this,
                AndroidSosServiceController.NOTIFICATION_ID_BLE_MONITOR,
                notification,
                fgsType,
            )
            START_NOT_STICKY
        } catch (_: SecurityException) {
            stopSelfSafely()
            START_NOT_STICKY
        }
    }

    override fun onDestroy() {
        stopForegroundCompat()
        cancelNotification(this, AndroidSosServiceController.NOTIFICATION_ID_BLE_MONITOR)
        super.onDestroy()
    }

    private fun stopSelfSafely() {
        stopForegroundCompat()
        cancelNotification(this, AndroidSosServiceController.NOTIFICATION_ID_BLE_MONITOR)
        stopSelf()
    }

    private fun stopForegroundCompat() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    companion object {
        const val ACTION_START: String = "br.edu.pulseirasos.android.action.START_BLE_MONITOR"
        const val ACTION_STOP: String = "br.edu.pulseirasos.android.action.STOP_BLE_MONITOR"
        const val EXTRA_DEVICE_ID: String = "extra_device_id"
        const val EXTRA_IS_CONNECTED: String = "extra_is_connected"
    }
}

/**
 * Foreground Service do tipo `location` (`v1.2 §5.2, §8.5 e §11.2`).
 * Executado exclusivamente durante uma sessão SOS ativa e com permissão/provedor válidos,
 * exibindo notificação privada que reflete exatamente o estado real da captura.
 */
class SosLocationForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelfSafely()
            return START_NOT_STICKY
        }

        val hasLocationPerm =
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

        val lm = getSystemService(LocationManager::class.java)
        val locationEnabled = lm != null && LocationManagerCompat.isLocationEnabled(lm)

        val container = (application as? SosApplication)?.container
        val isEmergencyActive = container?.sosStateMachine?.snapshot?.value?.isEmergencyActive == true

        if (!hasLocationPerm || !locationEnabled || !isEmergencyActive) {
            stopSelfSafely()
            return START_NOT_STICKY
        }

        val statusBody = intent?.getStringExtra(EXTRA_STATUS_TEXT)?.takeIf { it.isNotBlank() }
            ?: "Capturando localização do smartphone associado durante a sessão SOS."

        val notification = buildPrivateNotification(
            context = this,
            channelId = NotificationChannelsConfig.CHANNEL_EMERGENCY,
            title = "Emergência SOS Ativa",
            body = statusBody,
            ongoing = true,
            autoCancel = false,
        )

        return try {
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            } else {
                0
            }
            ServiceCompat.startForeground(
                this,
                AndroidSosServiceController.NOTIFICATION_ID_SOS_LOCATION,
                notification,
                fgsType,
            )
            START_REDELIVER_INTENT
        } catch (_: Exception) {
            stopSelfSafely()
            START_NOT_STICKY
        }
    }

    override fun onDestroy() {
        stopForegroundCompat()
        cancelNotification(this, AndroidSosServiceController.NOTIFICATION_ID_SOS_LOCATION)
        (application as? SosApplication)?.container?.sosLocationCoordinator?.onServiceDestroyedBySystem()
        super.onDestroy()
    }

    private fun stopSelfSafely() {
        stopForegroundCompat()
        cancelNotification(this, AndroidSosServiceController.NOTIFICATION_ID_SOS_LOCATION)
        stopSelf()
    }

    private fun stopForegroundCompat() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    companion object {
        const val ACTION_START: String = "br.edu.pulseirasos.android.action.START_SOS_LOCATION"
        const val ACTION_STOP: String = "br.edu.pulseirasos.android.action.STOP_SOS_LOCATION"
        const val EXTRA_EMERGENCY_ID: String = "extra_emergency_id"
        const val EXTRA_STATUS_TEXT: String = "extra_status_text"
    }
}

private fun cancelNotification(context: Context, notificationId: Int) {
    runCatching {
        context.getSystemService(NotificationManager::class.java)?.cancel(notificationId)
    }
}

private fun buildPrivateNotification(
    context: Context,
    channelId: String,
    title: String,
    body: String,
    ongoing: Boolean,
    autoCancel: Boolean,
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

    return NotificationCompat.Builder(context, channelId)
        .setSmallIcon(android.R.drawable.ic_dialog_alert)
        .setContentTitle(title)
        .setContentText(body)
        .setOngoing(ongoing)
        .setAutoCancel(autoCancel)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setContentIntent(pendingIntent)
        .build()
}
