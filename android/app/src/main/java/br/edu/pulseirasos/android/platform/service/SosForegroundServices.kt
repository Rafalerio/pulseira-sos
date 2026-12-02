package br.edu.pulseirasos.android.platform.service

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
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
import br.edu.pulseirasos.android.app.SosApplication
import br.edu.pulseirasos.android.core.ble.BleConnectionPhase
import br.edu.pulseirasos.android.core.location.ServiceStartOutcome
import br.edu.pulseirasos.android.core.location.SosServiceController
import br.edu.pulseirasos.android.platform.NotificationChannelsConfig
import br.edu.pulseirasos.android.platform.notification.AndroidSosNotificationController

/**
 * Controlador Android exclusivo para os dois Foreground Services separados (`v1.2 §5.1–5.3 e §8.5`):
 * 1. `BleMonitorForegroundService` (`connectedDevice`): dedicado exclusivamente ao enlace Bluetooth
 *    físico com a pulseira (`PHYSICAL_SPP`, ou legado `PHYSICAL_GATT`).
 * 2. `SosLocationForegroundService` (`location`): dedicado exclusivamente à captura de localização
 *    do smartphone durante sessão SOS real ativa.
 *
 * A lógica e o estado de notificações locais (`DEMO / MOCK` e modo degradado) residem em
 * `AndroidSosNotificationController`.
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
        return startForegroundSafely(intent, "monitoramento Bluetooth SPP (connectedDevice)")
    }

    override fun stopBleMonitoringService() {
        runCatching {
            appContext.stopService(Intent(appContext, BleMonitorForegroundService::class.java))
        }
        AndroidSosNotificationController.cancelNotification(
            appContext,
            AndroidSosNotificationController.NOTIFICATION_ID_BLE_MONITOR,
        )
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

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.FOREGROUND_SERVICE_LOCATION,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return ServiceStartOutcome.RestrictedByPlatform(
                "Permissão FOREGROUND_SERVICE_LOCATION ausente no sistema para iniciar captura SOS.",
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
        AndroidSosNotificationController.cancelNotification(
            appContext,
            AndroidSosNotificationController.NOTIFICATION_ID_SOS_LOCATION,
        )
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
}

/**
 * Foreground Service do tipo `connectedDevice` (`v1.2 §5.1`).
 * Usa `START_NOT_STICKY` e valida no início se há enlace BLE físico configurado/ativo para
 * nunca exibir notificação falsa de monitoramento após morte de processo ou em DEMO/MOCK.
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
        val activePhysicalLink = bleSnap?.isActivePhysicalMonitoring() == true

        if (!activePhysicalLink) {
            stopSelfSafely()
            return START_NOT_STICKY
        }

        val deviceLabel = intent?.getStringExtra(EXTRA_DEVICE_ID) ?: bleSnap?.connectedDeviceId ?: "pulseira"
        val isConnected = intent?.getBooleanExtra(EXTRA_IS_CONNECTED, false) == true ||
                bleSnap?.phase == BleConnectionPhase.READY

        val bodyText = if (isConnected) {
            "Conectado à pulseira ($deviceLabel) — monitoramento Bluetooth SPP ativo."
        } else {
            "Conectando à pulseira ($deviceLabel) via Bluetooth SPP..."
        }

        val notification = AndroidSosNotificationController.buildSanitizedNotification(
            context = this,
            channelId = NotificationChannelsConfig.CHANNEL_MONITORING,
            title = "Pulseira SOS — Monitoramento Bluetooth",
            body = bodyText,
            publicTitle = "Pulseira SOS — Monitoramento ativo",
            publicBody = "Monitoramento da pulseira conectada.",
            ongoing = true,
            autoCancel = false,
            priority = NotificationCompat.PRIORITY_LOW,
        )

        return try {
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            } else {
                0
            }
            ServiceCompat.startForeground(
                this,
                AndroidSosNotificationController.NOTIFICATION_ID_BLE_MONITOR,
                notification,
                fgsType,
            )
            START_NOT_STICKY
        } catch (_: SecurityException) {
            stopSelfSafely()
            START_NOT_STICKY
        } catch (_: RuntimeException) {
            stopSelfSafely()
            START_NOT_STICKY
        }
    }

    override fun onDestroy() {
        stopForegroundCompat()
        AndroidSosNotificationController.cancelNotification(
            this,
            AndroidSosNotificationController.NOTIFICATION_ID_BLE_MONITOR,
        )
        super.onDestroy()
    }

    private fun stopSelfSafely() {
        stopForegroundCompat()
        AndroidSosNotificationController.cancelNotification(
            this,
            AndroidSosNotificationController.NOTIFICATION_ID_BLE_MONITOR,
        )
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
 * Executado exclusivamente durante uma sessão SOS real ativa e com permissão/provedor válidos;
 * nunca executa em sessões `DEMO / MOCK` ou fora de emergência ativa.
 */
class SosLocationForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelfSafely()
            return START_NOT_STICKY
        }

        val container = (application as? SosApplication)?.container
        val sosSnapshot = container?.sosStateMachine?.snapshot?.value
        val isEmergencyActive = sosSnapshot?.isEmergencyActive == true
        val isSimulatedDemo = sosSnapshot?.isSimulatedSession == true

        if (!isEmergencyActive || isSimulatedDemo) {
            stopSelfSafely()
            return START_NOT_STICKY
        }

        val hasLocationPerm =
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(
                        this,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    ) == PackageManager.PERMISSION_GRANTED

        val hasFgsLocationPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.FOREGROUND_SERVICE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        val lm = getSystemService(LocationManager::class.java)
        val locationEnabled = lm != null && LocationManagerCompat.isLocationEnabled(lm)

        if (!hasLocationPerm || !hasFgsLocationPerm || !locationEnabled) {
            container?.sosLocationCoordinator?.onLocationServiceStartFailed(
                when {
                    !hasLocationPerm -> "Permissão de localização ausente ao iniciar serviço SOS (location)."
                    !hasFgsLocationPerm -> "Permissão FOREGROUND_SERVICE_LOCATION ausente ao iniciar serviço SOS."
                    else -> "Provedor de localização desativado ao iniciar serviço SOS (location)."
                },
            )
            stopSelfSafely()
            return START_NOT_STICKY
        }

        val statusBody = intent?.getStringExtra(EXTRA_STATUS_TEXT)?.takeIf { it.isNotBlank() }
            ?: "Capturando localização do smartphone associado durante a sessão SOS."

        val notification = AndroidSosNotificationController.buildSanitizedNotification(
            context = this,
            channelId = NotificationChannelsConfig.CHANNEL_EMERGENCY,
            title = "Emergência SOS Ativa",
            body = statusBody,
            publicTitle = "Emergência SOS Ativa",
            publicBody = "Sessão SOS em andamento.",
            ongoing = true,
            autoCancel = false,
            priority = NotificationCompat.PRIORITY_HIGH,
        )

        return try {
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            } else {
                0
            }
            ServiceCompat.startForeground(
                this,
                AndroidSosNotificationController.NOTIFICATION_ID_SOS_LOCATION,
                notification,
                fgsType,
            )
            START_REDELIVER_INTENT
        } catch (e: Exception) {
            container?.sosLocationCoordinator?.onLocationServiceStartFailed(
                "Não foi possível promover serviço de localização (${e.javaClass.simpleName}).",
            )
            stopSelfSafely()
            START_NOT_STICKY
        }
    }

    override fun onDestroy() {
        stopForegroundCompat()
        AndroidSosNotificationController.cancelNotification(
            this,
            AndroidSosNotificationController.NOTIFICATION_ID_SOS_LOCATION,
        )
        (application as? SosApplication)?.container?.sosLocationCoordinator?.onServiceDestroyedBySystem()
        super.onDestroy()
    }

    private fun stopSelfSafely() {
        stopForegroundCompat()
        AndroidSosNotificationController.cancelNotification(
            this,
            AndroidSosNotificationController.NOTIFICATION_ID_SOS_LOCATION,
        )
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
