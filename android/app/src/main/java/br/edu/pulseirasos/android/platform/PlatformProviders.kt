package br.edu.pulseirasos.android.platform

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import br.edu.pulseirasos.android.BuildConfig
import br.edu.pulseirasos.android.core.location.AppForegroundStateProvider
import br.edu.pulseirasos.android.platform.bluetooth.ClassicSppConfig
import com.google.firebase.FirebaseApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AppRuntimeConfig(
    val buildModeLabel: String,
    val isDemoMode: Boolean,
    val allowInteractiveBleSimulator: Boolean,
    val versionName: String,
    val applicationId: String,
    val protocolVersion: Int,
    val coordinateRetentionHours: Int,
    val classicSppConfig: ClassicSppConfig = ClassicSppConfig(),
    val bleContractConfigured: Boolean = classicSppConfig.isConfigured,
    val backendConfigured: Boolean,
    val trustedBackendBaseUrl: String = "UNCONFIGURED",
    val webPortalBaseUrl: String = "https://pulseira-sos.web.app",
    val firebaseDatabaseUrl: String = "",
    val firebaseProjectId: String = "",
    val firebaseAppId: String = "",
    val firebaseApiKey: String = "",
    val firebaseEmulatorHost: String = "",
) {
    companion object {
        fun fromBuildConfig(context: Context? = null): AppRuntimeConfig {
            val sppConfig = ClassicSppConfig()
            val hasGoogleServicesApp = if (context != null && !BuildConfig.IS_DEMO_MODE) {
                runCatching { FirebaseApp.getApps(context.applicationContext).isNotEmpty() }.getOrDefault(false)
            } else {
                false
            }
            val hasExplicitFirebaseProps = !BuildConfig.IS_DEMO_MODE && (
                (BuildConfig.FIREBASE_PROJECT_ID.isNotBlank() &&
                    BuildConfig.FIREBASE_APP_ID.isNotBlank() &&
                    BuildConfig.FIREBASE_API_KEY.isNotBlank()) ||
                    BuildConfig.FIREBASE_EMULATOR_HOST.isNotBlank()
                )
            val backendUrl = BuildConfig.BACKEND_BASE_URL.trim()
            val hasTrustedBackendUrl = !BuildConfig.IS_DEMO_MODE &&
                backendUrl.isNotEmpty() &&
                backendUrl != "UNCONFIGURED" &&
                backendUrl != "DEMO_MOCK_LOCAL" &&
                (
                    backendUrl.startsWith("https://", ignoreCase = true) ||
                        (BuildConfig.DEBUG && backendUrl.startsWith("http://", ignoreCase = true))
                    )

            return AppRuntimeConfig(
                buildModeLabel = BuildConfig.BUILD_MODE_LABEL,
                isDemoMode = BuildConfig.IS_DEMO_MODE,
                allowInteractiveBleSimulator = BuildConfig.IS_DEMO_MODE,
                versionName = BuildConfig.VERSION_NAME,
                applicationId = BuildConfig.APPLICATION_ID,
                protocolVersion = BuildConfig.PROTOCOL_VERSION,
                coordinateRetentionHours = BuildConfig.COORDINATE_RETENTION_HOURS,
                classicSppConfig = sppConfig,
                bleContractConfigured = sppConfig.isConfigured,
                backendConfigured = (hasGoogleServicesApp || hasExplicitFirebaseProps) && hasTrustedBackendUrl,
                trustedBackendBaseUrl = backendUrl.ifBlank { "UNCONFIGURED" },
                webPortalBaseUrl = BuildConfig.WEB_PORTAL_BASE_URL,
                firebaseDatabaseUrl = BuildConfig.FIREBASE_DATABASE_URL,
                firebaseProjectId = BuildConfig.FIREBASE_PROJECT_ID,
                firebaseAppId = BuildConfig.FIREBASE_APP_ID,
                firebaseApiKey = BuildConfig.FIREBASE_API_KEY,
                firebaseEmulatorHost = BuildConfig.FIREBASE_EMULATOR_HOST,
            )
        }
    }
}

enum class BondedDeviceCategory {
    LIKELY_PULSEIRA,
    AWAITING_VALIDATION,
    OTHER_ACCESSORY,
}

data class BondedBluetoothDevice(
    val displayName: String,
    val address: String,
    val category: BondedDeviceCategory = BondedDeviceCategory.AWAITING_VALIDATION,
)

sealed interface BondedDevicesLoadResult {
    data class Ready(val devices: List<BondedBluetoothDevice>) : BondedDevicesLoadResult
    data object PermissionMissing : BondedDevicesLoadResult
    data object BluetoothUnsupported : BondedDevicesLoadResult
    data object BluetoothDisabled : BondedDevicesLoadResult
    data class Error(val reason: String) : BondedDevicesLoadResult
}

/**
 * Consulta exclusivamente dispositivos já pareados nas configurações do Android (`bondedDevices`)
 * usando somente `BLUETOOTH_CONNECT`, sem iniciar descoberta ativa (`BLUETOOTH_SCAN`).
 */
class BondedDevicesProvider internal constructor(
    private val probePermissionGranted: () -> Boolean,
    private val probeBluetoothSupported: () -> Boolean,
    private val probeBluetoothEnabled: () -> Boolean,
    private val readBondedDevices: () -> List<BondedBluetoothDevice>,
) {
    @SuppressLint("MissingPermission")
    constructor(
        context: Context,
        permissionStatusProvider: PermissionStatusProvider = PermissionStatusProvider(context),
    ) : this(
        probePermissionGranted = { permissionStatusProvider.currentSnapshot().bluetoothConnectGranted },
        probeBluetoothSupported = {
            context.getSystemService(BluetoothManager::class.java)?.adapter != null
        },
        probeBluetoothEnabled = {
            context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
        },
        readBondedDevices = {
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            val rawBonded = adapter?.bondedDevices.orEmpty()
            rawBonded.mapNotNull { device ->
                val normalizedAddress = ClassicSppConfig.normalizeBluetoothAddressOrNull(device.address)
                    ?: return@mapNotNull null
                val name = try {
                    device.name?.trim()
                } catch (_: SecurityException) {
                    null
                }?.takeIf { it.isNotEmpty() }
                    ?: "Dispositivo pareado"
                val majorClass = try {
                    device.bluetoothClass?.majorDeviceClass
                } catch (_: SecurityException) {
                    null
                }
                val cachedUuids = try {
                    device.uuids?.mapNotNull { it?.uuid?.toString() }.orEmpty()
                } catch (_: SecurityException) {
                    emptyList()
                }
                val category = classifyBondedDevice(
                    displayName = name,
                    majorDeviceClass = majorClass,
                    cachedUuidStrings = cachedUuids,
                )
                BondedBluetoothDevice(
                    displayName = name,
                    address = normalizedAddress,
                    category = category,
                )
            }.sortedWith(
                compareBy(
                    { it.category.ordinal },
                    { it.displayName.lowercase() },
                    { it.address },
                ),
            )
        },
    )

    fun loadBondedDevices(): BondedDevicesLoadResult {
        if (!probeBluetoothSupported()) return BondedDevicesLoadResult.BluetoothUnsupported
        if (!probePermissionGranted()) return BondedDevicesLoadResult.PermissionMissing
        if (!probeBluetoothEnabled()) return BondedDevicesLoadResult.BluetoothDisabled

        return try {
            BondedDevicesLoadResult.Ready(readBondedDevices())
        } catch (_: SecurityException) {
            BondedDevicesLoadResult.PermissionMissing
        } catch (e: RuntimeException) {
            BondedDevicesLoadResult.Error(e.message ?: "Não foi possível carregar os dispositivos pareados")
        }
    }

    companion object {
        private val KNOWN_PULSEIRA_HINTS = listOf("pulseira", "sos", "hc-06", "hc-05", "hc06", "hc05")
        private val OTHER_ACCESSORY_MAJOR_CLASSES = setOf(
            BluetoothClass.Device.Major.AUDIO_VIDEO,
            BluetoothClass.Device.Major.COMPUTER,
            BluetoothClass.Device.Major.PHONE,
            BluetoothClass.Device.Major.NETWORKING,
            BluetoothClass.Device.Major.PERIPHERAL,
            BluetoothClass.Device.Major.IMAGING,
            BluetoothClass.Device.Major.TOY,
        )

        fun classifyBondedDevice(
            displayName: String,
            majorDeviceClass: Int?,
            cachedUuidStrings: List<String> = emptyList(),
        ): BondedDeviceCategory {
            val lowerName = displayName.lowercase()
            if (KNOWN_PULSEIRA_HINTS.any { hint -> lowerName.contains(hint) }) {
                return BondedDeviceCategory.LIKELY_PULSEIRA
            }
            if (majorDeviceClass != null && majorDeviceClass in OTHER_ACCESSORY_MAJOR_CLASSES) {
                return BondedDeviceCategory.OTHER_ACCESSORY
            }
            val hasSppUuid = cachedUuidStrings.any {
                it.equals(ClassicSppConfig.STANDARD_SPP_UUID_STRING, ignoreCase = true)
            }
            if (hasSppUuid && majorDeviceClass != BluetoothClass.Device.Major.WEARABLE) {
                return BondedDeviceCategory.LIKELY_PULSEIRA
            }
            if (majorDeviceClass == BluetoothClass.Device.Major.WEARABLE && !hasSppUuid) {
                return BondedDeviceCategory.OTHER_ACCESSORY
            }
            return BondedDeviceCategory.AWAITING_VALIDATION
        }
    }
}

enum class EmergencyChannelState {
    ENABLED_HIGH,
    ENABLED_DOWNGRADED,
    DISABLED_BY_USER,
    NOT_CREATED,
}

data class EmergencyChannelProbeResult(
    val exists: Boolean,
    val importance: Int,
    val groupBlocked: Boolean = false,
)

data class PermissionSnapshot(
    val bluetoothConnectRequired: Boolean,
    val bluetoothConnectGranted: Boolean,
    val postNotificationsRequired: Boolean,
    val postNotificationsGranted: Boolean,
    val appNotificationsEnabled: Boolean = postNotificationsGranted,
    val emergencyChannelState: EmergencyChannelState = EmergencyChannelState.ENABLED_HIGH,
    val emergencyChannelImportance: Int = NotificationManager.IMPORTANCE_HIGH,
    val fineLocationGranted: Boolean = false,
    val coarseLocationGranted: Boolean = false,
    val foregroundServiceLocationRequired: Boolean = false,
    val foregroundServiceLocationGranted: Boolean = true,
) {
    val anyLocationPermissionGranted: Boolean
        get() = fineLocationGranted || coarseLocationGranted

    val canRunForegroundLocationCapture: Boolean
        get() = anyLocationPermissionGranted &&
                (!foregroundServiceLocationRequired || foregroundServiceLocationGranted)

    val isEmergencyChannelEnabled: Boolean
        get() = emergencyChannelState == EmergencyChannelState.ENABLED_HIGH ||
                emergencyChannelState == EmergencyChannelState.ENABLED_DOWNGRADED

    val canPostEmergencyNotifications: Boolean
        get() = (!postNotificationsRequired || postNotificationsGranted) &&
                appNotificationsEnabled &&
                isEmergencyChannelEnabled

    val notificationWarningMessage: String?
        get() = when {
            postNotificationsRequired && !postNotificationsGranted ->
                "Permissão POST_NOTIFICATIONS negada/pendente: notificações SOS não poderão ser exibidas."

            !appNotificationsEnabled ->
                "Notificações do aplicativo bloqueadas pelo usuário nas configurações do Android."

            emergencyChannelState == EmergencyChannelState.DISABLED_BY_USER ->
                "Canal 'Emergência SOS Ativa' desabilitado pelo usuário nas configurações do Android: notificações na barra e tela bloqueada não serão exibidas."

            emergencyChannelState == EmergencyChannelState.NOT_CREATED ->
                "Canal 'Emergência SOS Ativa' ainda não registrado no sistema."

            emergencyChannelState == EmergencyChannelState.ENABLED_DOWNGRADED ->
                "Importância do canal 'Emergência SOS Ativa' reduzida pelo usuário; a notificação pode ficar silenciosa ou minimizada."

            else -> null
        }

    val allBleAndNotificationPermissionsGranted: Boolean
        get() = (!bluetoothConnectRequired || bluetoothConnectGranted) &&
                canPostEmergencyNotifications

    val allEssentialPermissionsGranted: Boolean
        get() = allBleAndNotificationPermissionsGranted && anyLocationPermissionGranted
}

/**
 * Avalia permissões de Bluetooth (`BLUETOOTH_CONNECT`), Notificações (`POST_NOTIFICATIONS`),
 * estado geral/canal de notificações de emergência e Localização do smartphone.
 *
 * Em conformidade com `v1.2 §6`: nenhuma coordenada é consultada aqui; esta classe apenas lê
 * o estado das permissões e preferências de canal concedidas pelo sistema Android, sem
 * recriar canais com novos IDs para contornar bloqueios do usuário.
 */
class PermissionStatusProvider internal constructor(
    private val isPermissionGranted: (String) -> Boolean,
    private val sdkIntProvider: () -> Int = { Build.VERSION.SDK_INT },
    private val areAppNotificationsEnabled: () -> Boolean = { true },
    private val probeEmergencyChannel: () -> EmergencyChannelProbeResult = {
        EmergencyChannelProbeResult(
            exists = true,
            importance = NotificationManager.IMPORTANCE_HIGH,
            groupBlocked = false,
        )
    },
    private val isForegroundServiceLocationGranted: () -> Boolean = { true },
) {
    constructor(context: Context) : this(
        isPermissionGranted = { permission ->
            ContextCompat.checkSelfPermission(context, permission) ==
                    PackageManager.PERMISSION_GRANTED
        },
        sdkIntProvider = { Build.VERSION.SDK_INT },
        areAppNotificationsEnabled = {
            try {
                NotificationManagerCompat.from(context).areNotificationsEnabled()
            } catch (_: SecurityException) {
                false
            } catch (_: RuntimeException) {
                false
            }
        },
        probeEmergencyChannel = {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                EmergencyChannelProbeResult(
                    exists = true,
                    importance = NotificationManager.IMPORTANCE_HIGH,
                    groupBlocked = false,
                )
            } else {
                try {
                    val manager = context.getSystemService(NotificationManager::class.java)
                    val channel = manager?.getNotificationChannel(NotificationChannelsConfig.CHANNEL_EMERGENCY)
                    if (channel == null) {
                        EmergencyChannelProbeResult(
                            exists = false,
                            importance = NotificationManager.IMPORTANCE_NONE,
                            groupBlocked = false,
                        )
                    } else {
                        val groupBlocked = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            channel.group?.let { groupId ->
                                manager.getNotificationChannelGroup(groupId)?.isBlocked == true
                            } == true
                        } else {
                            false
                        }
                        EmergencyChannelProbeResult(
                            exists = true,
                            importance = channel.importance,
                            groupBlocked = groupBlocked,
                        )
                    }
                } catch (_: RuntimeException) {
                    EmergencyChannelProbeResult(
                        exists = false,
                        importance = NotificationManager.IMPORTANCE_NONE,
                        groupBlocked = false,
                    )
                }
            }
        },
        isForegroundServiceLocationGranted = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.FOREGROUND_SERVICE_LOCATION,
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        },
    )

    fun currentSnapshot(): PermissionSnapshot {
        val sdkInt = sdkIntProvider()
        val btRequired = sdkInt >= Build.VERSION_CODES.S
        val btGranted = if (btRequired) {
            isPermissionGranted(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            true
        }

        val notifRequired = sdkInt >= Build.VERSION_CODES.TIRAMISU
        val notifGranted = if (notifRequired) {
            isPermissionGranted(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            true
        }

        val appNotifsEnabled = try {
            areAppNotificationsEnabled()
        } catch (_: RuntimeException) {
            false
        }

        val channelProbe = try {
            probeEmergencyChannel()
        } catch (_: RuntimeException) {
            EmergencyChannelProbeResult(
                exists = false,
                importance = NotificationManager.IMPORTANCE_NONE,
                groupBlocked = false,
            )
        }

        val channelState = when {
            sdkInt < Build.VERSION_CODES.O -> EmergencyChannelState.ENABLED_HIGH
            !channelProbe.exists -> EmergencyChannelState.NOT_CREATED
            channelProbe.groupBlocked || channelProbe.importance == NotificationManager.IMPORTANCE_NONE ->
                EmergencyChannelState.DISABLED_BY_USER

            channelProbe.importance < NotificationManager.IMPORTANCE_HIGH ->
                EmergencyChannelState.ENABLED_DOWNGRADED

            else -> EmergencyChannelState.ENABLED_HIGH
        }

        val fineGranted = isPermissionGranted(Manifest.permission.ACCESS_FINE_LOCATION)
        val coarseGranted = isPermissionGranted(Manifest.permission.ACCESS_COARSE_LOCATION)
        val fgsLocationRequired = sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        val fgsLocationGranted = if (fgsLocationRequired) {
            runCatching { isForegroundServiceLocationGranted() }.getOrDefault(true)
        } else {
            true
        }

        return PermissionSnapshot(
            bluetoothConnectRequired = btRequired,
            bluetoothConnectGranted = btGranted,
            postNotificationsRequired = notifRequired,
            postNotificationsGranted = notifGranted,
            appNotificationsEnabled = appNotifsEnabled,
            emergencyChannelState = channelState,
            emergencyChannelImportance = channelProbe.importance,
            fineLocationGranted = fineGranted,
            coarseLocationGranted = coarseGranted,
            foregroundServiceLocationRequired = fgsLocationRequired,
            foregroundServiceLocationGranted = fgsLocationGranted,
        )
    }

    fun missingBleAndNotificationPermissions(): List<String> = buildList {
        val sdkInt = sdkIntProvider()
        if (sdkInt >= Build.VERSION_CODES.S &&
            !isPermissionGranted(Manifest.permission.BLUETOOTH_CONNECT)
        ) {
            add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (sdkInt >= Build.VERSION_CODES.TIRAMISU &&
            !isPermissionGranted(Manifest.permission.POST_NOTIFICATIONS)
        ) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun missingLocationPermissions(): List<String> {
        val fineGranted = isPermissionGranted(Manifest.permission.ACCESS_FINE_LOCATION)
        return if (fineGranted) {
            emptyList()
        } else {
            listOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            )
        }
    }
}

data class ConnectivitySnapshot(
    val bluetoothSupported: Boolean,
    val bluetoothEnabled: Boolean,
    val internetAvailable: Boolean,
    val locationServicesEnabled: Boolean = false,
)

class ConnectivityStatusProvider internal constructor(
    private val probeBluetoothAdapterPresent: () -> Boolean,
    private val probeBluetoothEnabled: () -> Boolean,
    private val probeInternetAvailable: () -> Boolean,
    private val probeLocationServicesEnabled: () -> Boolean,
) {
    constructor(context: Context) : this(
        probeBluetoothAdapterPresent = {
            context.getSystemService(BluetoothManager::class.java)?.adapter != null
        },
        probeBluetoothEnabled = {
            context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
        },
        probeInternetAvailable = {
            val connectivityManager = context.getSystemService(ConnectivityManager::class.java)
            val activeNetwork = connectivityManager?.activeNetwork
            val capabilities = activeNetwork?.let { connectivityManager.getNetworkCapabilities(it) }
            capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        },
        probeLocationServicesEnabled = {
            val locationManager = context.getSystemService(LocationManager::class.java)
            locationManager?.let(LocationManagerCompat::isLocationEnabled) == true
        },
    )

    fun currentSnapshot(): ConnectivitySnapshot {
        val btSupported = safeBooleanProbe(probeBluetoothAdapterPresent)
        val btEnabled = if (btSupported) safeBooleanProbe(probeBluetoothEnabled) else false
        val hasInternet = safeBooleanProbe(probeInternetAvailable)
        val locEnabled = safeBooleanProbe(probeLocationServicesEnabled)

        return ConnectivitySnapshot(
            bluetoothSupported = btSupported,
            bluetoothEnabled = btEnabled,
            internetAvailable = hasInternet,
            locationServicesEnabled = locEnabled,
        )
    }

    private fun safeBooleanProbe(probe: () -> Boolean): Boolean =
        try {
            probe()
        } catch (_: SecurityException) {
            false
        } catch (_: RuntimeException) {
            false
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
            description = "Status do serviço de conexão Bluetooth Classic SPP com a pulseira"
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
            description = "Alertas de desconexão da pulseira ou Bluetooth indisponível"
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }

        manager.createNotificationChannels(listOf(monitoring, emergency, connectionAlerts))
    }
}

/**
 * Rastreia em tempo real se há ao menos uma Activity iniciada em primeiro plano
 * sem mudança de configuração em andamento (`v1.2 §5.2` e restrições de FGS).
 */
class ActivityForegroundTracker : Application.ActivityLifecycleCallbacks, AppForegroundStateProvider {
    private var startedActivityCount: Int = 0
    private var isChangingConfigurations: Boolean = false

    private val _isForeground = MutableStateFlow(false)
    override val isForegroundFlow: StateFlow<Boolean> = _isForeground.asStateFlow()

    override fun isAppInForeground(): Boolean = _isForeground.value

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

    override fun onActivityStarted(activity: Activity) {
        if (!isChangingConfigurations) {
            startedActivityCount += 1
        }
        isChangingConfigurations = false
        _isForeground.value = startedActivityCount > 0
    }

    override fun onActivityResumed(activity: Activity) = Unit

    override fun onActivityPaused(activity: Activity) = Unit

    override fun onActivityStopped(activity: Activity) {
        isChangingConfigurations = activity.isChangingConfigurations
        if (!isChangingConfigurations && startedActivityCount > 0) {
            startedActivityCount -= 1
        }
        _isForeground.value = startedActivityCount > 0
    }

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    override fun onActivityDestroyed(activity: Activity) = Unit
}
