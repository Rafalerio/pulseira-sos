package br.edu.pulseirasos.android.app

import android.content.Context
import br.edu.pulseirasos.android.data.local.SosDatabase
import br.edu.pulseirasos.android.data.repository.RoomContactRepository
import br.edu.pulseirasos.android.data.repository.RoomDeviceRepository
import br.edu.pulseirasos.android.data.repository.RoomSosHistoryRepository
import br.edu.pulseirasos.android.data.repository.Stage2EmergencyBackendContract
import br.edu.pulseirasos.android.data.repository.UnconfiguredBleLinkContract
import br.edu.pulseirasos.android.domain.repository.BleLinkContract
import br.edu.pulseirasos.android.domain.repository.ContactRepository
import br.edu.pulseirasos.android.domain.repository.DeviceRepository
import br.edu.pulseirasos.android.domain.repository.EmergencyBackendContract
import br.edu.pulseirasos.android.domain.repository.SosHistoryRepository
import br.edu.pulseirasos.android.domain.statemachine.SosStateMachine
import br.edu.pulseirasos.android.platform.AppRuntimeConfig
import br.edu.pulseirasos.android.platform.ConnectivityStatusProvider
import br.edu.pulseirasos.android.platform.PermissionStatusProvider

class AppContainer(context: Context) {
    val runtimeConfig: AppRuntimeConfig = AppRuntimeConfig.fromBuildConfig()

    private val database: SosDatabase = SosDatabase.build(context)

    val deviceRepository: DeviceRepository = RoomDeviceRepository(database.pairedDeviceDao())
    val contactRepository: ContactRepository = RoomContactRepository(database.emergencyContactDao())
    val historyRepository: SosHistoryRepository = RoomSosHistoryRepository(
        eventDao = database.sosEventDao(),
        sessionDao = database.emergencySessionDao(),
        pendingDao = database.pendingOperationDao(),
    )

    val bleLinkContract: BleLinkContract = UnconfiguredBleLinkContract(runtimeConfig.isDemoMode)
    val backendContract: EmergencyBackendContract = Stage2EmergencyBackendContract(runtimeConfig.isDemoMode)

    val sosStateMachine: SosStateMachine = SosStateMachine()

    val permissionStatusProvider: PermissionStatusProvider = PermissionStatusProvider(context)
    val connectivityStatusProvider: ConnectivityStatusProvider = ConnectivityStatusProvider(context)
}
