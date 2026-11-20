package br.edu.pulseirasos.android.platform

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.core.content.ContextCompat
import br.edu.pulseirasos.android.BuildConfig

data class AppRuntimeConfig(
    val buildModeLabel: String,
    val isDemoMode: Boolean,
    val versionName: String,
    val applicationId: String,
    val protocolVersion: Int,
    val coordinateRetentionHours: Int,
    val bleContractConfigured: Boolean,
    val backendConfigured: Boolean,
) {
    companion object {
        fun fromBuildConfig(): AppRuntimeConfig = AppRuntimeConfig(
            buildModeLabel = BuildConfig.BUILD_MODE_LABEL,
            isDemoMode = BuildConfig.IS_DEMO_MODE,
            versionName = BuildConfig.VERSION_NAME,
            applicationId = BuildConfig.APPLICATION_ID,
            protocolVersion = BuildConfig.PROTOCOL_VERSION,
            coordinateRetentionHours = BuildConfig.COORDINATE_RETENTION_HOURS,
            bleContractConfigured = BuildConfig.BLE_SERVICE_UUID != "UNCONFIGURED" &&
                BuildConfig.BLE_SERVICE_UUID != "DEMO_MOCK_UNCONFIGURED",
            backendConfigured = BuildConfig.BACKEND_BASE_URL != "UNCONFIGURED" &&
                BuildConfig.BACKEND_BASE_URL != "DEMO_MOCK_LOCAL",
        )
    }
}

data class PermissionSnapshot(
    val bluetoothConnectRequired: Boolean,
    val bluetoothConnectGranted: Boolean,
    val postNotificationsRequired: Boolean,
    val postNotificationsGranted: Boolean,
) {
    val allEssentialPermissionsGranted: Boolean
        get() = (!bluetoothConnectRequired || bluetoothConnectGranted) &&
            (!postNotificationsRequired || postNotificationsGranted)
}

/**
 * Verifica apenas permissões de Bluetooth (API 31+) e Notificações (API 33+).
 * Nunca verifica ou solicita permissões de localização do smartphone (v1.1 §0.2.3).
 */
class PermissionStatusProvider(private val context: Context) {
    fun currentSnapshot(): PermissionSnapshot {
        val btRequired = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        val btGranted = if (btRequired) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        val notifRequired = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        val notifGranted = if (notifRequired) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        return PermissionSnapshot(
            bluetoothConnectRequired = btRequired,
            bluetoothConnectGranted = btGranted,
            postNotificationsRequired = notifRequired,
            postNotificationsGranted = notifGranted,
        )
    }

    fun missingRuntimePermissions(): List<String> = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

data class ConnectivitySnapshot(
    val bluetoothSupported: Boolean,
    val bluetoothEnabled: Boolean,
    val internetAvailable: Boolean,
)

class ConnectivityStatusProvider(private val context: Context) {
    fun currentSnapshot(): ConnectivitySnapshot {
        val bluetoothManager = context.getSystemService(BluetoothManager::class.java)
        val adapter = bluetoothManager?.adapter

        val connectivityManager = context.getSystemService(ConnectivityManager::class.java)
        val activeNetwork = connectivityManager?.activeNetwork
        val capabilities = activeNetwork?.let { connectivityManager.getNetworkCapabilities(it) }
        val hasInternet = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

        return ConnectivitySnapshot(
            bluetoothSupported = adapter != null,
            bluetoothEnabled = adapter?.isEnabled == true,
            internetAvailable = hasInternet,
        )
    }
}

object NotificationChannelsConfig {
    const val CHANNEL_MONITORING = "pulseira_sos_monitoring"
    const val CHANNEL_EMERGENCY = "pulseira_sos_emergency"
    const val CHANNEL_CONNECTION_ALERTS = "pulseira_sos_connection_alerts"

    fun registerAll(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return

        val monitoring = NotificationChannel(
            CHANNEL_MONITORING,
            "Monitoramento da Pulseira",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Status do serviço de conexão BLE com a pulseira"
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }

        val emergency = NotificationChannel(
            CHANNEL_EMERGENCY,
            "Emergência SOS Ativa",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Estado da sessão SOS sem expor coordenadas ou telefone na tela bloqueada"
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }

        val connectionAlerts = NotificationChannel(
            CHANNEL_CONNECTION_ALERTS,
            "Avisos de Conexão",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "Alertas de desconexão BLE ou Bluetooth indisponível"
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }

        manager.createNotificationChannels(listOf(monitoring, emergency, connectionAlerts))
    }
}
