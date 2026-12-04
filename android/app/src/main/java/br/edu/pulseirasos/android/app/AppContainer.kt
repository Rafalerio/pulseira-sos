package br.edu.pulseirasos.android.app

import android.content.Context
import br.edu.pulseirasos.android.core.ble.BlePacketCodec
import br.edu.pulseirasos.android.core.ble.BlePacketValidator
import br.edu.pulseirasos.android.core.ble.BleSosCoordinator
import br.edu.pulseirasos.android.core.ble.DemoMockBleSimulator
import br.edu.pulseirasos.android.core.ble.ReferenceJsonBlePacketCodec
import br.edu.pulseirasos.android.core.ble.SelectableBleTransport
import br.edu.pulseirasos.android.core.location.AppForegroundStateProvider
import br.edu.pulseirasos.android.core.location.FakePhoneLocationProvider
import br.edu.pulseirasos.android.core.location.MutableForegroundStateProvider
import br.edu.pulseirasos.android.core.location.SosLocationCoordinator
import br.edu.pulseirasos.android.core.location.SosServiceController
import br.edu.pulseirasos.android.core.location.SosSessionRecoveryManager
import br.edu.pulseirasos.android.core.notification.SosNotificationController
import br.edu.pulseirasos.android.data.local.SosDatabase
import br.edu.pulseirasos.android.data.remote.AndroidFirebaseRealtimeSessionClient
import br.edu.pulseirasos.android.data.remote.FirebaseEmergencyBackendRepository
import br.edu.pulseirasos.android.data.remote.FirebaseOwnerAuthRepository
import br.edu.pulseirasos.android.data.remote.FirebaseRealtimeSessionClient
import br.edu.pulseirasos.android.data.remote.HttpUrlConnectionTrustedBackendApiClient
import br.edu.pulseirasos.android.data.remote.OwnerAuthRepository
import br.edu.pulseirasos.android.data.remote.TrustedBackendApiClient
import br.edu.pulseirasos.android.domain.repository.ContactVerificationContract
import br.edu.pulseirasos.android.data.repository.RoomContactRepository
import br.edu.pulseirasos.android.data.repository.RoomDeviceRepository
import br.edu.pulseirasos.android.data.repository.RoomSosHistoryRepository
import br.edu.pulseirasos.android.domain.model.PhoneLocationAvailability
import br.edu.pulseirasos.android.domain.model.PhoneLocationProvider
import br.edu.pulseirasos.android.domain.repository.BleLinkContract
import br.edu.pulseirasos.android.domain.repository.ContactRepository
import br.edu.pulseirasos.android.domain.repository.DeviceRepository
import br.edu.pulseirasos.android.domain.repository.EmergencyBackendContract
import br.edu.pulseirasos.android.domain.repository.SosHistoryRepository
import br.edu.pulseirasos.android.domain.statemachine.SosStateMachine
import br.edu.pulseirasos.android.platform.AppRuntimeConfig
import br.edu.pulseirasos.android.platform.BondedDevicesProvider
import br.edu.pulseirasos.android.platform.ConnectivityStatusProvider
import br.edu.pulseirasos.android.platform.PermissionStatusProvider
import br.edu.pulseirasos.android.platform.bluetooth.AndroidClassicSppTransport
import br.edu.pulseirasos.android.platform.location.AndroidPhoneLocationProvider
import br.edu.pulseirasos.android.platform.notification.AndroidSosNotificationController
import br.edu.pulseirasos.android.platform.service.AndroidSosServiceController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class AppContainer(
    context: Context,
    val foregroundStateProvider: AppForegroundStateProvider = MutableForegroundStateProvider(true),
) {
    private val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val baseRuntimeConfig: AppRuntimeConfig = AppRuntimeConfig.fromBuildConfig(context)
    private val androidFirebaseRealtimeClient: AndroidFirebaseRealtimeSessionClient =
        AndroidFirebaseRealtimeSessionClient(context, baseRuntimeConfig)
    private val firebaseRealtimeClient: FirebaseRealtimeSessionClient = androidFirebaseRealtimeClient
    private val trustedBackendApiClient: TrustedBackendApiClient = HttpUrlConnectionTrustedBackendApiClient(
        baseUrlRaw = baseRuntimeConfig.trustedBackendBaseUrl,
        allowHttpLocalDev = br.edu.pulseirasos.android.BuildConfig.DEBUG,
    )

    val runtimeConfig: AppRuntimeConfig = baseRuntimeConfig.copy(
        backendConfigured = !baseRuntimeConfig.isDemoMode &&
            firebaseRealtimeClient.isConfigured &&
            trustedBackendApiClient.isConfigured,
    )

    val ownerAuthRepository: OwnerAuthRepository = FirebaseOwnerAuthRepository(
        isDemoMode = runtimeConfig.isDemoMode,
        authProvider = { androidFirebaseRealtimeClient.resolvedFirebaseAuthOrNull() },
    )

    val permissionStatusProvider: PermissionStatusProvider = PermissionStatusProvider(context)
    val connectivityStatusProvider: ConnectivityStatusProvider = ConnectivityStatusProvider(context)
    val bondedDevicesProvider: BondedDevicesProvider = BondedDevicesProvider(
        context = context,
        permissionStatusProvider = permissionStatusProvider,
    )

    private val database: SosDatabase = SosDatabase.build(context)

    val deviceRepository: DeviceRepository = RoomDeviceRepository(database.pairedDeviceDao())
    val contactRepository: ContactRepository = RoomContactRepository(database.emergencyContactDao())
    val historyRepository: SosHistoryRepository = RoomSosHistoryRepository(
        eventDao = database.sosEventDao(),
        sessionDao = database.emergencySessionDao(),
        locationSampleDao = database.sessionLocationSampleDao(),
        pendingDao = database.pendingOperationDao(),
    )

    val firebaseBackendRepository: FirebaseEmergencyBackendRepository = FirebaseEmergencyBackendRepository(
        isDemoMode = runtimeConfig.isDemoMode,
        remoteClient = firebaseRealtimeClient,
        trustedApiClient = trustedBackendApiClient,
    )
    val backendContract: EmergencyBackendContract = firebaseBackendRepository
    val contactVerificationContract: ContactVerificationContract = firebaseBackendRepository
    val sosStateMachine: SosStateMachine = SosStateMachine()
    val serviceController: SosServiceController = AndroidSosServiceController(context)
    val sosNotificationController: SosNotificationController = AndroidSosNotificationController(
        context = context,
        permissionStatusProvider = permissionStatusProvider,
    )

    val blePacketCodec: BlePacketCodec = ReferenceJsonBlePacketCodec(
        supportedProtocolVersion = runtimeConfig.protocolVersion,
    )
    val blePacketValidator: BlePacketValidator = BlePacketValidator(
        supportedProtocolVersion = runtimeConfig.protocolVersion,
    )

    private val physicalSppTransport: AndroidClassicSppTransport = AndroidClassicSppTransport(
        context = context,
        config = runtimeConfig.classicSppConfig,
        scope = appScope,
    )

    val demoMockBleSimulator: DemoMockBleSimulator? = if (runtimeConfig.allowInteractiveBleSimulator) {
        DemoMockBleSimulator(codec = blePacketCodec)
    } else {
        null
    }

    val bleTransport: SelectableBleTransport = SelectableBleTransport(
        physicalTransport = physicalSppTransport,
        demoSimulator = demoMockBleSimulator,
        startInSimulatorMode = runtimeConfig.isDemoMode,
    )

    val bleCoordinator: BleSosCoordinator = BleSosCoordinator(
        transport = bleTransport,
        codec = blePacketCodec,
        validator = blePacketValidator,
        deviceRepository = deviceRepository,
        contactRepository = contactRepository,
        historyRepository = historyRepository,
        backendContract = backendContract,
        stateMachine = sosStateMachine,
        serviceController = serviceController,
        scope = appScope,
        isInternetAvailable = { connectivityStatusProvider.currentSnapshot().internetAvailable },
        allowSimulatedEvents = runtimeConfig.allowInteractiveBleSimulator,
    ).also { it.start() }

    val bleLinkContract: BleLinkContract = bleCoordinator

    val phoneLocationProvider: PhoneLocationProvider = AndroidPhoneLocationProvider(context)
    val demoFakeLocationProvider: FakePhoneLocationProvider? = if (runtimeConfig.allowInteractiveBleSimulator) {
        FakePhoneLocationProvider(
            availabilityEvaluator = {
                val perms = permissionStatusProvider.currentSnapshot()
                val conn = connectivityStatusProvider.currentSnapshot()
                when {
                    !perms.anyLocationPermissionGranted -> PhoneLocationAvailability.PERMISSION_DENIED
                    !conn.locationServicesEnabled -> PhoneLocationAvailability.PROVIDER_DISABLED
                    else -> PhoneLocationAvailability.AVAILABLE
                }
            },
        )
    } else {
        null
    }

    val sessionRecoveryManager: SosSessionRecoveryManager = SosSessionRecoveryManager(
        historyRepository = historyRepository,
        deviceRepository = deviceRepository,
        stateMachine = sosStateMachine,
        realLocationProvider = phoneLocationProvider,
        foregroundStateProvider = foregroundStateProvider,
        demoLocationProvider = demoFakeLocationProvider,
    )

    val sosLocationCoordinator: SosLocationCoordinator = SosLocationCoordinator(
        stateMachine = sosStateMachine,
        realLocationProvider = phoneLocationProvider,
        demoLocationProvider = demoFakeLocationProvider,
        deviceRepository = deviceRepository,
        historyRepository = historyRepository,
        backendContract = backendContract,
        serviceController = serviceController,
        notificationController = sosNotificationController,
        foregroundStateProvider = foregroundStateProvider,
        recoveryManager = sessionRecoveryManager,
        scope = appScope,
        contactRepository = contactRepository,
        isInternetAvailable = { connectivityStatusProvider.currentSnapshot().internetAvailable },
    ).also { it.start() }

    init {
        appScope.launch {
            purgeLegacySimulatedDevicesIfDisallowed(
                deviceRepository = deviceRepository,
                allowInteractiveSimulator = runtimeConfig.allowInteractiveBleSimulator,
            )
        }
    }

    companion object {
        suspend fun purgeLegacySimulatedDevicesIfDisallowed(
            deviceRepository: DeviceRepository,
            allowInteractiveSimulator: Boolean,
        ) {
            if (allowInteractiveSimulator) return
            val existing = deviceRepository.observeDevices().first()
            val demoDevices = existing.filter { it.isSimulatedDemo }
            if (demoDevices.isEmpty()) return
            demoDevices.forEach { dev ->
                deviceRepository.removeDevice(dev.deviceId)
            }
            val remaining = deviceRepository.observeDevices().first()
            if (remaining.isNotEmpty() && remaining.none { it.isPrimary }) {
                deviceRepository.saveDevice(remaining.first().copy(isPrimary = true))
            }
        }
    }
}
