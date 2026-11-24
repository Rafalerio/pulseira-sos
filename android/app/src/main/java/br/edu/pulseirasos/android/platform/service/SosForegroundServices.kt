package br.edu.pulseirasos.android.platform.service

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import br.edu.pulseirasos.android.app.MainActivity
import br.edu.pulseirasos.android.core.location.ServiceStartOutcome
import br.edu.pulseirasos.android.core.location.SosServiceController
import br.edu.pulseirasos.android.platform.NotificationChannelsConfig

/**
 * Controlador Android para os dois Foreground Services separados (`v1.2 §5.1–5.3 e §8.5`):
 * 1. `BleMonitorForegroundService` (`connectedDevice`): dedicado apenas à conexão BLE.
 * 2. `SosLocationForegroundService` (`location`): dedicado apenas à localização durante SOS ativo.
 *
 * Trata `ForegroundServiceStartNotAllowedException` (Android 12+) e `SecurityException` (Android 14+)
 * sem derrubar o processo e sem usar mecanismos não oficiais.
 */
class AndroidSosServiceController(
    context: Context,
) : SosServiceController {

    private val appContext: Context = context.applicationContext

    override fun startBleMonitoringService(deviceId: String): ServiceStartOutcome {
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
        }
        return startForegroundSafely(intent, "monitoramento BLE (connectedDevice)")
    }

    override fun stopBleMonitoringService() {
        runCatching {
            appContext.stopService(Intent(appContext, BleMonitorForegroundService::class.java))
        }
    }

    override fun startSosLocationService(emergencyId: String): ServiceStartOutcome {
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

        val intent = Intent(appContext, SosLocationForegroundService::class.java).apply {
            action = SosLocationForegroundService.ACTION_START
            putExtra(SosLocationForegroundService.EXTRA_EMERGENCY_ID, emergencyId)
        }
        return startForegroundSafely(intent, "captura de localização SOS (location)")
    }

    override fun stopSosLocationService() {
        runCatching {
            appContext.stopService(Intent(appContext, SosLocationForegroundService::class.java))
        }
    }

    private fun startForegroundSafely(intent: Intent, description: String): ServiceStartOutcome {
        return try {
            ContextCompat.startForegroundService(appContext, intent)
            ServiceStartOutcome.Started
        } catch (e: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException) {
                ServiceStartOutcome.RestrictedByPlatform(
                    "Android restringiu início em segundo plano de $description; sessão SOS mantida em modo degradado.",
                )
            } else if (e is SecurityException) {
                ServiceStartOutcome.RestrictedByPlatform(
                    "Restrição de permissão Android ao iniciar $description; sessão SOS mantida.",
                )
            } else {
                ServiceStartOutcome.RestrictedByPlatform(
                    "Não foi possível iniciar o serviço de $description (${e.javaClass.simpleName}).",
                )
            }
        }
    }
}

/**
 * Foreground Service do tipo `connectedDevice` (`v1.2 §5.1`).
 * Mantém notificação persistente de monitoramento BLE e NUNCA acessa localização.
 */
class BleMonitorForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = buildPrivateNotification(
            context = this,
            channelId = NotificationChannelsConfig.CHANNEL_MONITORING,
            title = "Pulseira SOS — Monitoramento BLE",
            body = "Monitorando conexão Bluetooth com a pulseira associada.",
            ongoing = true,
        )

        return try {
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID_BLE_MONITOR, notification, fgsType)
            START_STICKY
        } catch (_: SecurityException) {
            stopSelf()
            START_NOT_STICKY
        }
    }

    override fun onDestroy() {
        stopForegroundCompat()
        super.onDestroy()
    }

    private fun stopForegroundCompat() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    companion object {
        const val ACTION_START: String = "br.edu.pulseirasos.android.action.START_BLE_MONITOR"
        const val ACTION_STOP: String = "br.edu.pulseirasos.android.action.STOP_BLE_MONITOR"
        const val EXTRA_DEVICE_ID: String = "extra_device_id"
        private const val NOTIFICATION_ID_BLE_MONITOR: Int = 4101
    }
}

/**
 * Foreground Service do tipo `location` (`v1.2 §5.2, §8.5 e §11.2`).
 * Executado exclusivamente durante uma sessão SOS ativa, com notificação privada persistente
 * sem expor coordenadas ou telefone na tela bloqueada.
 */
class SosLocationForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }

        val hasLocationPerm =
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

        if (!hasLocationPerm) {
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = buildPrivateNotification(
            context = this,
            channelId = NotificationChannelsConfig.CHANNEL_EMERGENCY,
            title = "Emergência SOS Ativa",
            body = "Compartilhando localização do smartphone associado durante a sessão SOS.",
            ongoing = true,
        )

        return try {
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID_SOS_LOCATION, notification, fgsType)
            START_NOT_STICKY
        } catch (_: Exception) {
            stopSelf()
            START_NOT_STICKY
        }
    }

    override fun onDestroy() {
        stopForegroundCompat()
        super.onDestroy()
    }

    private fun stopForegroundCompat() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    companion object {
        const val ACTION_START: String = "br.edu.pulseirasos.android.action.START_SOS_LOCATION"
        const val ACTION_STOP: String = "br.edu.pulseirasos.android.action.STOP_SOS_LOCATION"
        const val EXTRA_EMERGENCY_ID: String = "extra_emergency_id"
        private const val NOTIFICATION_ID_SOS_LOCATION: Int = 4102
    }
}

private fun buildPrivateNotification(
    context: Context,
    channelId: String,
    title: String,
    body: String,
    ongoing: Boolean,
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
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setContentIntent(pendingIntent)
        .build()
}
