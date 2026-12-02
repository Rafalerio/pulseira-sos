package br.edu.pulseirasos.android.platform

import br.edu.pulseirasos.android.core.ble.BleConnectionPhase
import br.edu.pulseirasos.android.core.ble.BleConnectionTarget
import br.edu.pulseirasos.android.core.ble.BleInboundNotification
import br.edu.pulseirasos.android.core.ble.BlePacketValidator
import br.edu.pulseirasos.android.core.ble.BleSosCoordinator
import br.edu.pulseirasos.android.core.ble.BleTransport
import br.edu.pulseirasos.android.core.ble.BleTransportMode
import br.edu.pulseirasos.android.core.ble.BleTransportSnapshot
import br.edu.pulseirasos.android.core.ble.DemoMockBleSimulator
import br.edu.pulseirasos.android.core.ble.ReferenceJsonBlePacketCodec
import br.edu.pulseirasos.android.core.ble.SelectableBleTransport
import br.edu.pulseirasos.android.core.location.ServiceStartOutcome
import br.edu.pulseirasos.android.core.location.SosServiceController
import br.edu.pulseirasos.android.data.repository.Stage4EmergencyBackendContract
import br.edu.pulseirasos.android.domain.model.ConnectionState
import br.edu.pulseirasos.android.domain.model.EmergencyContact
import br.edu.pulseirasos.android.domain.model.EmergencySession
import br.edu.pulseirasos.android.domain.model.PairedDevice
import br.edu.pulseirasos.android.domain.model.PendingOperation
import br.edu.pulseirasos.android.domain.model.PersistedLocationSample
import br.edu.pulseirasos.android.domain.model.PhoneLocationState
import br.edu.pulseirasos.android.domain.model.SosEvent
import br.edu.pulseirasos.android.domain.repository.ContactRepository
import br.edu.pulseirasos.android.domain.repository.DeviceRepository
import br.edu.pulseirasos.android.domain.repository.SosHistoryRepository
import br.edu.pulseirasos.android.domain.statemachine.SosStateMachine
import br.edu.pulseirasos.android.platform.bluetooth.ClassicSppConfig
import br.edu.pulseirasos.android.presentation.viewmodel.DeviceViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class SppAppIntegrationTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `BleTransportSnapshot and BleSosCoordinator recognize all 5 PHYSICAL_SPP phases without GATT phases`() = runTest(testDispatcher) {
        val sppFlow = MutableStateFlow(
            BleTransportSnapshot(
                mode = BleTransportMode.PHYSICAL_SPP,
                isSimulatedDemo = false,
                isContractConfigured = true,
                phase = BleConnectionPhase.DISCONNECTED,
                statusMessage = "DISCONNECTED",
            ),
        )
        assertFalse(sppFlow.value.isActivePhysicalMonitoring())

        val fakePhysicalSpp = object : BleTransport {
            override val snapshot: StateFlow<BleTransportSnapshot> = sppFlow
            override val inboundNotifications: Flow<BleInboundNotification> = MutableSharedFlow()
            override suspend fun connect(target: BleConnectionTarget) = Result.success(Unit)
            override suspend fun disconnect() = Unit
            override suspend fun readDeviceStatus() = Result.failure<ByteArray>(UnsupportedOperationException())
            override suspend fun writeAppCommand(payload: ByteArray, correlatedEventId: String?) = Result.success(Unit)
            override fun close() = Unit
        }

        val now = Instant.parse("2026-12-01T06:00:00Z")
        val primaryDevice = PairedDevice(
            deviceId = "PULSEIRA_001",
            displayName = "HC-06 Principal",
            bluetoothAddress = "98:D3:31:F5:12:AB",
            associationId = null,
            lastKnownBattery = null,
            lastPhoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
            lastPhoneLocationReceivedAt = null,
            lastSeenAt = now,
            connectionState = ConnectionState.DISCONNECTED,
            firmwareVersion = null,
            isPrimary = true,
            isSimulatedDemo = false,
        )
        val devicesFlow = MutableStateFlow(listOf(primaryDevice))
        val deviceRepo = object : DeviceRepository {
            override fun observeDevices(): Flow<List<PairedDevice>> = devicesFlow
            override fun observePrimaryDevice(): Flow<PairedDevice?> = devicesFlow.map { it.firstOrNull { d -> d.isPrimary } }
            override suspend fun saveDevice(device: PairedDevice) {
                devicesFlow.value = devicesFlow.value.filterNot { it.deviceId == device.deviceId } + device
            }
            override suspend fun removeDevice(deviceId: String) {
                devicesFlow.value = emptyList()
            }
        }
        val contactRepo = object : ContactRepository {
            override fun observeContacts(): Flow<List<EmergencyContact>> = MutableStateFlow(emptyList())
            override fun observePrimaryContact(): Flow<EmergencyContact?> = MutableStateFlow(null)
            override suspend fun saveContact(contact: EmergencyContact) = Unit
            override suspend fun setPrimaryContact(contactId: String) = Unit
            override suspend fun removeContact(contactId: String) = Unit
        }
        val historyRepo = object : SosHistoryRepository {
            override fun observeEvents(): Flow<List<SosEvent>> = MutableStateFlow(emptyList())
            override fun observeSessions(): Flow<List<EmergencySession>> = MutableStateFlow(emptyList())
            override fun observePendingOperations(): Flow<List<PendingOperation>> = MutableStateFlow(emptyList())
            override suspend fun getEventById(eventId: String): SosEvent? = null
            override suspend fun getSessionById(emergencyId: String): EmergencySession? = null
            override suspend fun getLastDeviceSequence(deviceId: String): Long? = null
            override suspend fun saveEvent(event: SosEvent) = Unit
            override suspend fun saveSession(session: EmergencySession) = Unit
            override suspend fun saveLocationSample(sample: PersistedLocationSample) = Unit
            override suspend fun getReadableLocationSamples(emergencyId: String, now: Instant) = emptyList<PersistedLocationSample>()
            override suspend fun finalizeSessionAndApplyRetention(emergencyId: String, closedOrExpiredAt: Instant, expiredByTimeout: Boolean) = null
            override suspend fun purgeExpiredCoordinates(now: Instant): Int = 0
            override suspend fun enqueuePendingOperation(operation: PendingOperation) = Unit
        }

        val serviceEvents = mutableListOf<String>()
        val controller = object : SosServiceController {
            override fun startOrUpdateBleMonitoringService(deviceId: String, isConnected: Boolean): ServiceStartOutcome {
                serviceEvents += "START:$deviceId:connected=$isConnected"
                return ServiceStartOutcome.Started
            }
            override fun stopBleMonitoringService() {
                serviceEvents += "STOP"
            }
            override fun startOrUpdateSosLocationService(emergencyId: String, statusText: String) = ServiceStartOutcome.Started
            override fun stopSosLocationService() = Unit
        }

        val selectable = SelectableBleTransport(
            physicalTransport = fakePhysicalSpp,
            demoSimulator = DemoMockBleSimulator(),
            startInSimulatorMode = false,
        )
        val coordinator = BleSosCoordinator(
            transport = selectable,
            codec = ReferenceJsonBlePacketCodec(),
            validator = BlePacketValidator(),
            deviceRepository = deviceRepo,
            contactRepository = contactRepo,
            historyRepository = historyRepo,
            backendContract = Stage4EmergencyBackendContract(isDemoMode = false),
            stateMachine = SosStateMachine(clock = { now }),
            serviceController = controller,
            scope = backgroundScope,
            clock = { now },
        )
        coordinator.start()

        // DISCONNECTED inicial -> STOP
        assertEquals("STOP", serviceEvents.last())

        // CONNECTING em PHYSICAL_SPP -> START(connected=false) sem exigir fases GATT
        sppFlow.value = sppFlow.value.copy(
            phase = BleConnectionPhase.CONNECTING,
            connectedDeviceId = "PULSEIRA_001",
            connectedBluetoothAddress = "98:D3:31:F5:12:AB",
        )
        assertTrue(sppFlow.value.isActivePhysicalMonitoring())
        assertEquals("START:PULSEIRA_001:connected=false", serviceEvents.last())

        // READY em PHYSICAL_SPP -> START(connected=true)
        sppFlow.value = sppFlow.value.copy(phase = BleConnectionPhase.READY)
        assertTrue(sppFlow.value.isActivePhysicalMonitoring())
        assertEquals("START:PULSEIRA_001:connected=true", serviceEvents.last())

        // ERROR -> STOP
        sppFlow.value = sppFlow.value.copy(phase = BleConnectionPhase.ERROR, connectedDeviceId = null)
        assertFalse(sppFlow.value.isActivePhysicalMonitoring())
        assertEquals("STOP", serviceEvents.last())

        // UNCONFIGURED -> STOP
        sppFlow.value = sppFlow.value.copy(phase = BleConnectionPhase.UNCONFIGURED)
        assertFalse(sppFlow.value.isActivePhysicalMonitoring())
        assertEquals("STOP", serviceEvents.last())
    }

    @Test
    fun `DeviceViewModel separates deviceId from MAC, loads bonded HC-06, and reports clear Bluetooth errors`() = runTest(testDispatcher) {
        val now = Instant.parse("2026-12-01T06:00:00Z")
        val devicesFlow = MutableStateFlow<List<PairedDevice>>(emptyList())
        val deviceRepo = object : DeviceRepository {
            override fun observeDevices(): Flow<List<PairedDevice>> = devicesFlow
            override fun observePrimaryDevice(): Flow<PairedDevice?> = devicesFlow.map { it.firstOrNull { d -> d.isPrimary } }
            override suspend fun saveDevice(device: PairedDevice) {
                devicesFlow.value = devicesFlow.value.filterNot { it.deviceId == device.deviceId } + device
            }
            override suspend fun removeDevice(deviceId: String) {
                devicesFlow.value = devicesFlow.value.filterNot { it.deviceId == deviceId }
            }
        }
        val fakePhysicalSpp = object : BleTransport {
            override val snapshot = MutableStateFlow(
                BleTransportSnapshot(
                    mode = BleTransportMode.PHYSICAL_SPP,
                    isSimulatedDemo = false,
                    isContractConfigured = true,
                    phase = BleConnectionPhase.DISCONNECTED,
                    statusMessage = "SPP pronto",
                ),
            )
            override val inboundNotifications: Flow<BleInboundNotification> = MutableSharedFlow()
            override suspend fun connect(target: BleConnectionTarget) =
                Result.failure<Unit>(IllegalStateException("Dispositivo ${target.bluetoothAddress} não está pareado no sistema Android"))
            override suspend fun disconnect() = Unit
            override suspend fun readDeviceStatus() = Result.failure<ByteArray>(UnsupportedOperationException())
            override suspend fun writeAppCommand(payload: ByteArray, correlatedEventId: String?) = Result.success(Unit)
            override fun close() = Unit
        }
        val selectable = SelectableBleTransport(
            physicalTransport = fakePhysicalSpp,
            demoSimulator = DemoMockBleSimulator(),
            startInSimulatorMode = false,
        )
        val coordinator = BleSosCoordinator(
            transport = selectable,
            codec = ReferenceJsonBlePacketCodec(),
            validator = BlePacketValidator(),
            deviceRepository = deviceRepo,
            contactRepository = object : ContactRepository {
                override fun observeContacts(): Flow<List<EmergencyContact>> = MutableStateFlow(emptyList())
                override fun observePrimaryContact(): Flow<EmergencyContact?> = MutableStateFlow(null)
                override suspend fun saveContact(contact: EmergencyContact) = Unit
                override suspend fun setPrimaryContact(contactId: String) = Unit
                override suspend fun removeContact(contactId: String) = Unit
            },
            historyRepository = object : SosHistoryRepository {
                override fun observeEvents(): Flow<List<SosEvent>> = MutableStateFlow(emptyList())
                override fun observeSessions(): Flow<List<EmergencySession>> = MutableStateFlow(emptyList())
                override fun observePendingOperations(): Flow<List<PendingOperation>> = MutableStateFlow(emptyList())
                override suspend fun getEventById(eventId: String): SosEvent? = null
                override suspend fun getSessionById(emergencyId: String): EmergencySession? = null
                override suspend fun getLastDeviceSequence(deviceId: String): Long? = null
                override suspend fun saveEvent(event: SosEvent) = Unit
                override suspend fun saveSession(session: EmergencySession) = Unit
                override suspend fun saveLocationSample(sample: PersistedLocationSample) = Unit
                override suspend fun getReadableLocationSamples(emergencyId: String, now: Instant) = emptyList<PersistedLocationSample>()
                override suspend fun finalizeSessionAndApplyRetention(emergencyId: String, closedOrExpiredAt: Instant, expiredByTimeout: Boolean) = null
                override suspend fun purgeExpiredCoordinates(now: Instant): Int = 0
                override suspend fun enqueuePendingOperation(operation: PendingOperation) = Unit
            },
            backendContract = Stage4EmergencyBackendContract(isDemoMode = false),
            stateMachine = SosStateMachine(clock = { now }),
            scope = backgroundScope,
            clock = { now },
        )
        coordinator.start()

        var btPermGranted = false
        var btEnabled = false
        val permProvider = PermissionStatusProvider(
            isPermissionGranted = { btPermGranted },
            sdkIntProvider = { 34 },
            areAppNotificationsEnabled = { true },
        )
        val connProvider = ConnectivityStatusProvider(
            probeBluetoothAdapterPresent = { true },
            probeBluetoothEnabled = { btEnabled },
            probeInternetAvailable = { true },
            probeLocationServicesEnabled = { true },
        )
        val bondedProvider = BondedDevicesProvider(
            probePermissionGranted = { btPermGranted },
            probeBluetoothSupported = { true },
            probeBluetoothEnabled = { btEnabled },
            readBondedDevices = { listOf(BondedBluetoothDevice("HC-06", "98:D3:31:F5:12:AB")) },
        )

        val runtimeCfg = AppRuntimeConfig(
            buildModeLabel = "DEBUG",
            isDemoMode = false,
            allowInteractiveBleSimulator = true,
            versionName = "0.3.0-etapa04",
            applicationId = "br.edu.pulseirasos.android.dev.debug",
            protocolVersion = 1,
            coordinateRetentionHours = 96,
            classicSppConfig = ClassicSppConfig(),
            bleContractConfigured = true,
            backendConfigured = false,
        )

        val vm = DeviceViewModel(
            deviceRepository = deviceRepo,
            selectableTransport = selectable,
            coordinator = coordinator,
            runtimeConfig = runtimeCfg,
            permissionStatusProvider = permProvider,
            connectivityStatusProvider = connProvider,
            bondedDevicesProvider = bondedProvider,
        )
        backgroundScope.launch(testDispatcher) {
            vm.uiState.collect {}
        }

        // Sem permissão Bluetooth: informa em linguagem acessível sem usar discovery/scan
        assertTrue(vm.uiState.value.bondedDevices.isEmpty())
        assertTrue(vm.uiState.value.isBluetoothPermissionMissing)
        assertTrue(vm.uiState.value.bondedDevicesStatusMessage.orEmpty().contains("Bluetooth", ignoreCase = true))

        // Impede confundir deviceId lógico com endereço MAC físico
        vm.saveManualDevice("98:D3:31:F5:12:AB", "Pulseira", "98:D3:31:F5:12:AB", isSimulatedDemo = false)
        assertTrue(vm.uiState.value.feedbackMessage.orEmpty().contains("identificador lógico"))
        assertTrue(devicesFlow.value.isEmpty())

        // Cadastro válido normaliza MAC e preserva deviceId lógico distinto
        vm.saveManualDevice("PULSEIRA_001", "Pulseira HC-06", "98:d3:31:f5:12:ab", isSimulatedDemo = false)
        assertEquals("PULSEIRA_001", devicesFlow.value.single().deviceId)
        assertEquals("98:D3:31:F5:12:AB", devicesFlow.value.single().bluetoothAddress)

        // Conexão sem permissão -> feedback explícito
        vm.connectTransport()
        assertTrue(vm.uiState.value.feedbackMessage.orEmpty().contains("Bluetooth", ignoreCase = true))

        // Permissão concedida mas Bluetooth desligado -> feedback explícito
        btPermGranted = true
        vm.refreshBondedDevices()
        assertTrue(vm.uiState.value.isBluetoothDisabled)
        assertTrue(vm.uiState.value.bondedDevicesStatusMessage.orEmpty().contains("desligado"))
        vm.connectTransport()
        assertTrue(vm.uiState.value.feedbackMessage.orEmpty().contains("desligado"))

        // Bluetooth ligado -> lista dispositivo pareado HC-06 e associa automaticamente com Escolher dispositivo
        btEnabled = true
        vm.refreshBondedDevices()
        assertEquals(1, vm.uiState.value.bondedDevices.size)
        assertEquals("98:D3:31:F5:12:AB", vm.uiState.value.bondedDevices.single().address)
        vm.chooseBondedDevice(vm.uiState.value.bondedDevices.single())
        assertEquals("PULSEIRA-98D331F512AB", devicesFlow.value.last().deviceId)
        assertFalse(vm.uiState.value.feedbackMessage.isNullOrBlank())
    }
}
