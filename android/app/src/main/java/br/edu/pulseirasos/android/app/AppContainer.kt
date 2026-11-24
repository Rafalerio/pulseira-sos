package br.edu.pulseirasos.android.app

import android.content.Context
import br.edu.pulseirasos.android.core.ble.BlePacketCodec
import br.edu.pulseirasos.android.core.ble.BlePacketValidator
import br.edu.pulseirasos.android.core.ble.BleSosCoordinator
import br.edu.pulseirasos.android.core.ble.DemoMockBleSimulator
import br.edu.pulseirasos.android.core.ble.ReferenceJsonBlePacketCodec
import br.edu.pulseirasos.android.core.ble.SelectableBleTransport
import br.edu.pulseirasos.android.core.location.FakePhoneLocationProvider
import br.edu.pulseirasos.android.core.location.SosLocationCoordinator
import br.edu.pulseirasos.android.core.location.SosServiceController
import br.edu.pulseirasos.android.data.local.SosDatabase
import br.edu.pulseirasos.android.data.repository.RoomContactRepository
import br.edu.pulseirasos.android.data.repository.RoomDeviceRepository
import br.edu.pulseirasos.android.data.repository.RoomSosHistoryRepository
import br.edu.pulseirasos.android.data.repository.Stage4EmergencyBackendContract
import br.edu.pulseirasos.android.domain.model.PhoneLocationProvider
import br.edu.pulseirasos.android.domain.repository.BleLinkContract
import br.edu.pulseirasos.android.domain.repository.ContactRepository
import br.edu.pulseirasos.android.domain.repository.DeviceRepository
import br.edu.pulseirasos.android.domain.repository.EmergencyBackendContract
import br.edu.pulseirasos.android.domain.repository.SosHistoryRepository
import br.edu.pulseirasos.android.domain.statemachine.SosStateMachine
import br.edu.pulseirasos.android.platform.AppRuntimeConfig
import br.edu.pulseirasos.android.platform.ConnectivityStatusProvider
import br.edu.pulseirasos.android.platform.PermissionStatusProvider
import br.edu.pulseirasos.android.platform.ble.AndroidBleGattAdapter
import br.edu.pulseirasos.android.platform.location.AndroidPhoneLocationProvider
import br.edu.pulseirasos.android.platform.service.AndroidSosServiceController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class AppContainer(context: Context) {
    private val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val runtimeConfig: AppRuntimeConfig = AppRuntimeConfig.fromBuildConfig()

    val permissionStatusProvider: PermissionStatusProvider = PermissionStatusProvider(context)
    val connectivityStatusProvider: ConnectivityStatusProvider = ConnectivityStatusProvider(context)

    private val database: SosDatabase = SosDatabase.build(context)

    val deviceRepository: DeviceRepository = RoomDeviceRepository(database.pairedDeviceDao())
    val contactRepository: ContactRepository = RoomContactRepository(database.emergencyContactDao())
    val historyRepository: SosHistoryRepository = RoomSosHistoryRepository(
        eventDao = database.sosEventDao(),
        sessionDao = database.emergencySessionDao(),
        locationSampleDao = database.sessionLocationSampleDao(),
        pendingDao = database.pendingOperationDao(),
    )

    val backendContract: EmergencyBackendContract = Stage4EmergencyBackendContract(runtimeConfig.isDemoMode)
    val sosStateMachine: SosStateMachine = SosStateMachine()

    val blePacketCodec: BlePacketCodec = ReferenceJsonBlePacketCodec(
        supportedProtocolVersion = runtimeConfig.protocolVersion,
    )
    val blePacketValidator: BlePacketValidator = BlePacketValidator(
        supportedProtocolVersion = runtimeConfig.protocolVersion,
    )

    private val physicalBleAdapter: AndroidBleGattAdapter = AndroidBleGattAdapter(
        context = context,
        config = runtimeConfig.bleGattConfig,
        scope = appScope,
    )

    val demoMockBleSimulator: DemoMockBleSimulator? = if (runtimeConfig.allowInteractiveBleSimulator) {
        DemoMockBleSimulator(codec = blePacketCodec)
    } else {
        null
    }

    val bleTransport: SelectableBleTransport = SelectableBleTransport(
        physicalTransport = physicalBleAdapter,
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
        scope = appScope,
        isInternetAvailable = { connectivityStatusProvider.currentSnapshot().internetAvailable },
    ).also { it.start() }

    val bleLinkContract: BleLinkContract = bleCoordinator

    val phoneLocationProvider: PhoneLocationProvider = AndroidPhoneLocationProvider(context)
    val demoFakeLocationProvider: FakePhoneLocationProvider? = if (runtimeConfig.allowInteractiveBleSimulator) {
        FakePhoneLocationProvider()
    } else {
        null
    }

    val serviceController: SosServiceController = AndroidSosServiceController(context)

    val sosLocationCoordinator: SosLocationCoordinator = SosLocationCoordinator(
        stateMachine = sosStateMachine,
        realLocationProvider = phoneLocationProvider,
        demoLocationProvider = demoFakeLocationProvider,
        deviceRepository = deviceRepository,
        historyRepository = historyRepository,
        backendContract = backendContract,
        serviceController = serviceController,
        scope = appScope,
    ).also { it.start() }
}
