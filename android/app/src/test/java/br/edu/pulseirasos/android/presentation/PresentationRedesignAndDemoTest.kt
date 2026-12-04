package br.edu.pulseirasos.android.presentation

import android.bluetooth.BluetoothClass
import br.edu.pulseirasos.android.BuildConfig
import br.edu.pulseirasos.android.core.ble.BleConnectionPhase
import br.edu.pulseirasos.android.core.ble.BleConnectionTarget
import br.edu.pulseirasos.android.core.ble.BlePacketValidator
import br.edu.pulseirasos.android.core.ble.BleSosCoordinator
import br.edu.pulseirasos.android.core.ble.BleSosEventPayload
import br.edu.pulseirasos.android.core.ble.BleTransport
import br.edu.pulseirasos.android.core.ble.BleTransportMode
import br.edu.pulseirasos.android.core.ble.BleTransportSnapshot
import br.edu.pulseirasos.android.core.ble.DemoMockBleSimulator
import br.edu.pulseirasos.android.core.ble.ReferenceJsonBlePacketCodec
import br.edu.pulseirasos.android.core.ble.SelectableBleTransport
import br.edu.pulseirasos.android.core.ble.SosPacketValidationOutcome
import br.edu.pulseirasos.android.core.location.SosLocationCoordinator
import br.edu.pulseirasos.android.core.notification.RecordingSosNotificationController
import br.edu.pulseirasos.android.core.security.SosPrivateAccessTokenGenerator
import br.edu.pulseirasos.android.data.remote.FirebaseEmergencyBackendRepository
import br.edu.pulseirasos.android.data.remote.FirebaseRealtimeSessionClient
import br.edu.pulseirasos.android.data.remote.RemoteLocationSamplePayload
import br.edu.pulseirasos.android.data.remote.TrustedBackendApiClient
import br.edu.pulseirasos.android.data.remote.TrustedCreateEmergencyResult
import br.edu.pulseirasos.android.data.remote.TrustedEmergencyStatusResult
import br.edu.pulseirasos.android.data.repository.Stage4EmergencyBackendContract
import br.edu.pulseirasos.android.domain.model.AlertDeliveryState
import br.edu.pulseirasos.android.domain.model.ConfirmationLevel
import br.edu.pulseirasos.android.domain.model.ConnectionState
import br.edu.pulseirasos.android.domain.model.EmergencyContact
import br.edu.pulseirasos.android.domain.model.EmergencySession
import br.edu.pulseirasos.android.domain.model.LocationRequestConfig
import br.edu.pulseirasos.android.domain.model.PairedDevice
import br.edu.pulseirasos.android.domain.model.PendingOperation
import br.edu.pulseirasos.android.domain.model.PersistedLocationSample
import br.edu.pulseirasos.android.domain.model.PhoneLocationAvailability
import br.edu.pulseirasos.android.domain.model.PhoneLocationProvider
import br.edu.pulseirasos.android.domain.model.PhoneLocationSample
import br.edu.pulseirasos.android.domain.model.PhoneLocationState
import br.edu.pulseirasos.android.domain.model.ReadinessStatus
import br.edu.pulseirasos.android.domain.model.SosEvent
import br.edu.pulseirasos.android.domain.model.SosState
import br.edu.pulseirasos.android.domain.repository.BackendCreateSessionRequest
import br.edu.pulseirasos.android.domain.repository.BleLinkContract
import br.edu.pulseirasos.android.domain.repository.BleLinkStatus
import br.edu.pulseirasos.android.domain.repository.ContactRepository
import br.edu.pulseirasos.android.domain.repository.ContactVerificationContract
import br.edu.pulseirasos.android.domain.repository.ContactVerificationRequestOutcome
import br.edu.pulseirasos.android.domain.repository.DeviceRepository
import br.edu.pulseirasos.android.domain.repository.SosHistoryRepository
import br.edu.pulseirasos.android.domain.statemachine.SosAction
import br.edu.pulseirasos.android.domain.statemachine.SosStateMachine
import br.edu.pulseirasos.android.domain.statemachine.SosStateSnapshot
import br.edu.pulseirasos.android.platform.AppRuntimeConfig
import br.edu.pulseirasos.android.platform.BondedBluetoothDevice
import br.edu.pulseirasos.android.platform.BondedDeviceCategory
import br.edu.pulseirasos.android.platform.BondedDevicesProvider
import br.edu.pulseirasos.android.platform.ConnectivityStatusProvider
import br.edu.pulseirasos.android.platform.PermissionStatusProvider
import br.edu.pulseirasos.android.platform.bluetooth.ClassicSppConfig
import br.edu.pulseirasos.android.presentation.ui.SosFormatters
import br.edu.pulseirasos.android.presentation.ui.SosVisualMode
import br.edu.pulseirasos.android.presentation.viewmodel.ContactsViewModel
import br.edu.pulseirasos.android.presentation.viewmodel.DashboardViewModel
import br.edu.pulseirasos.android.presentation.viewmodel.DeviceViewModel
import br.edu.pulseirasos.android.presentation.viewmodel.EmergencyViewModel
import br.edu.pulseirasos.android.presentation.viewmodel.LocationCheckUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
class PresentationRedesignAndDemoTest {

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
    fun `AppRuntimeConfig strictly isolates interactive simulator to Demo variant`() {
        val fromBuild = AppRuntimeConfig.fromBuildConfig()
        assertEquals(BuildConfig.IS_DEMO_MODE, fromBuild.isDemoMode)
        assertEquals(BuildConfig.IS_DEMO_MODE, fromBuild.allowInteractiveBleSimulator)

        val debugConfig = debugRuntimeConfig()
        assertFalse(debugConfig.isDemoMode)
        assertFalse(debugConfig.allowInteractiveBleSimulator)
    }

    @Test
    fun `ClassicSppConfig derives deterministic stable deviceId from MAC without inventing data`() {
        val idA = ClassicSppConfig.deriveLogicalDeviceId("98:d3:31:f5:12:ab")
        val idB = ClassicSppConfig.deriveLogicalDeviceId("98:D3:31:F5:12:AB")
        assertEquals("PULSEIRA-98D331F512AB", idA)
        assertEquals(idA, idB)
        assertFalse(ClassicSppConfig.isValidBluetoothAddress(idA))
        assertNull(ClassicSppConfig.deriveLogicalDeviceId("invalid-mac"))
    }

    @Test
    fun `BondedDevicesProvider classifies paired HC-06, unknown devices, and accessories safely`() {
        assertEquals(
            BondedDeviceCategory.LIKELY_PULSEIRA,
            BondedDevicesProvider.classifyBondedDevice("HC-06", BluetoothClass.Device.Major.UNCATEGORIZED),
        )
        assertEquals(
            BondedDeviceCategory.LIKELY_PULSEIRA,
            BondedDevicesProvider.classifyBondedDevice(
                "Modulo Serial",
                BluetoothClass.Device.Major.MISC,
                listOf(ClassicSppConfig.STANDARD_SPP_UUID_STRING),
            ),
        )
        assertEquals(
            BondedDeviceCategory.OTHER_ACCESSORY,
            BondedDevicesProvider.classifyBondedDevice("Fone JBL", BluetoothClass.Device.Major.AUDIO_VIDEO),
        )
        assertEquals(
            BondedDeviceCategory.OTHER_ACCESSORY,
            BondedDevicesProvider.classifyBondedDevice("Galaxy Watch", BluetoothClass.Device.Major.WEARABLE),
        )
        assertEquals(
            BondedDeviceCategory.AWAITING_VALIDATION,
            BondedDevicesProvider.classifyBondedDevice("Dispositivo Desconhecido", null),
        )
    }

    @Test
    fun `DeviceViewModel chooses bonded device without manual fields and blocks simulator in Debug`() =
        runTest(testDispatcher) {
            val deviceRepo = InMemoryDeviceRepo()
            val contactRepo = InMemoryContactRepo()
            val historyRepo = InMemoryHistoryRepo()
            val physicalFake = StubPhysicalTransport()
            val selectable = SelectableBleTransport(
                physicalTransport = physicalFake,
                demoSimulator = null,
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
                stateMachine = SosStateMachine(),
                scope = backgroundScope,
            )
            val permProvider = PermissionStatusProvider(isPermissionGranted = { true }, sdkIntProvider = { 35 })
            val connProvider = ConnectivityStatusProvider(
                probeBluetoothAdapterPresent = { true },
                probeBluetoothEnabled = { true },
                probeInternetAvailable = { true },
                probeLocationServicesEnabled = { true },
            )

            val vm = DeviceViewModel(
                deviceRepository = deviceRepo,
                selectableTransport = selectable,
                coordinator = coordinator,
                runtimeConfig = debugRuntimeConfig(),
                permissionStatusProvider = permProvider,
                connectivityStatusProvider = connProvider,
            )
            backgroundScope.launch(testDispatcher) { vm.uiState.collect {} }

            assertFalse(vm.uiState.value.isSimulatorAvailable)
            assertFalse(vm.uiState.value.isSimulatorSelected)

            // Tentar ativar simulador em Debug não surte efeito
            vm.selectSimulatorMode(true)
            assertFalse(selectable.useSimulator.value)
            vm.setupAndConnectSimulatedDevice()
            assertTrue(deviceRepo.observeDevices().first().isEmpty())

            // Escolha simplificada de dispositivo pareado associa e conecta sem campos manuais
            vm.chooseBondedDevice(
                BondedBluetoothDevice(
                    displayName = "HC-06",
                    address = "98:d3:31:f5:12:ab",
                    category = BondedDeviceCategory.LIKELY_PULSEIRA,
                ),
            )
            val primary = deviceRepo.observePrimaryDevice().first()
            assertNotNull(primary)
            assertEquals("PULSEIRA-98D331F512AB", primary!!.deviceId)
            assertEquals("HC-06", primary.displayName)
            assertEquals("98:D3:31:F5:12:AB", primary.bluetoothAddress)
            assertFalse(primary.isSimulatedDemo)
            assertEquals("PULSEIRA-98D331F512AB", physicalFake.lastTarget?.deviceId)
            assertEquals("98:D3:31:F5:12:AB", physicalFake.lastTarget?.bluetoothAddress)
        }

    @Test
    fun `EmergencyViewModel verifyRealPhoneLocation obtains true location without opening SOS or writing Room`() =
        runTest(testDispatcher) {
            val deviceRepo = InMemoryDeviceRepo()
            val historyRepo = InMemoryHistoryRepo()
            val stateMachine = SosStateMachine()
            val physicalFake = StubPhysicalTransport()
            val selectable = SelectableBleTransport(
                physicalTransport = physicalFake,
                demoSimulator = null,
                startInSimulatorMode = false,
            )
            val locCoordinator = SosLocationCoordinator(
                stateMachine = stateMachine,
                realLocationProvider = object : PhoneLocationProvider {
                    override fun currentAvailability() = PhoneLocationAvailability.AVAILABLE
                    override fun observeLocation(config: LocationRequestConfig) = emptyFlow<PhoneLocationSample>()
                    override suspend fun lastKnownLocation(maxAgeMs: Long) = null
                },
                demoLocationProvider = null,
                deviceRepository = deviceRepo,
                historyRepository = historyRepo,
                backendContract = Stage4EmergencyBackendContract(isDemoMode = false),
                notificationController = RecordingSosNotificationController(),
                scope = backgroundScope,
            )

            var locationPermGranted = false
            var gpsEnabled = false
            var sampleToReturn = PhoneLocationSample(
                latitude = -23.550520,
                longitude = -46.633308,
                accuracyMeters = 8.0f,
                capturedAt = Instant.parse("2026-12-02T03:00:00Z"),
                receivedAt = Instant.parse("2026-12-02T03:00:02Z"),
                provider = "fused",
                isMock = false,
            )

            val realProvider = object : PhoneLocationProvider {
                override fun currentAvailability(): PhoneLocationAvailability = when {
                    !locationPermGranted -> PhoneLocationAvailability.PERMISSION_DENIED
                    !gpsEnabled -> PhoneLocationAvailability.PROVIDER_DISABLED
                    else -> PhoneLocationAvailability.AVAILABLE
                }

                override fun observeLocation(config: LocationRequestConfig) = emptyFlow<PhoneLocationSample>()
                override suspend fun lastKnownLocation(maxAgeMs: Long) = null
                override suspend fun requestCurrentLocation(timeoutMs: Long): Result<PhoneLocationSample> =
                    Result.success(sampleToReturn)
            }

            val permProvider = PermissionStatusProvider(
                isPermissionGranted = { locationPermGranted },
                sdkIntProvider = { 35 },
            )
            val connProvider = ConnectivityStatusProvider(
                probeBluetoothAdapterPresent = { true },
                probeBluetoothEnabled = { true },
                probeInternetAvailable = { true },
                probeLocationServicesEnabled = { gpsEnabled },
            )

            val vm = EmergencyViewModel(
                stateMachine = stateMachine,
                bleLinkContract = object : BleLinkContract {
                    override val linkStatus = MutableStateFlow(BleLinkStatus(isContractConfigured = true)).asStateFlow()
                    override suspend fun sendAck(eventId: String) = Result.success(Unit)
                },
                locationCoordinator = locCoordinator,
                notificationController = RecordingSosNotificationController(),
                selectableTransport = selectable,
                simulator = null,
                demoLocationProvider = null,
                deviceRepository = deviceRepo,
                permissionStatusProvider = permProvider,
                connectivityStatusProvider = connProvider,
                runtimeConfig = debugRuntimeConfig(),
                realLocationProvider = realProvider,
            )
            backgroundScope.launch(testDispatcher) { vm.uiState.collect {} }

            assertFalse(vm.uiState.value.allowSimulation)

            // 1. Sem permissão -> orienta permissão
            vm.verifyRealPhoneLocation()
            val failedPerm = vm.uiState.value.locationCheckState as LocationCheckUiState.Failed
            assertTrue(failedPerm.needsPermission)

            // 2. Permissão concedida mas GPS desligado -> orienta ativar localização
            locationPermGranted = true
            vm.verifyRealPhoneLocation()
            val failedGps = vm.uiState.value.locationCheckState as LocationCheckUiState.Failed
            assertTrue(failedGps.needsLocationSettings)

            // 3. Rejeita amostra mock fora do modo Demo
            gpsEnabled = true
            sampleToReturn = sampleToReturn.copy(isMock = true)
            vm.verifyRealPhoneLocation()
            assertTrue(vm.uiState.value.locationCheckState is LocationCheckUiState.Failed)

            // 4. Localização real válida -> retorna Verified sem alterar SosStateMachine ou gravar Room
            sampleToReturn = sampleToReturn.copy(isMock = false)
            vm.verifyRealPhoneLocation()
            val verified = vm.uiState.value.locationCheckState as LocationCheckUiState.Verified
            assertEquals(-23.550520, verified.latitude, 0.00001)
            assertEquals(-46.633308, verified.longitude, 0.00001)
            assertTrue(verified.isPrecisePermission)
            assertFalse(stateMachine.snapshot.value.isEmergencyActive)
            assertTrue(historyRepo.savedSamples.isEmpty())
            assertTrue(historyRepo.observeSessions().first().isEmpty())
        }

    @Test
    fun `ContactsViewModel verifies contact phone via trusted backend OTP and resets verification when phone changes`() =
        runTest(testDispatcher) {
            val contactRepo = InMemoryContactRepo()
            val fakeVerifier = object : ContactVerificationContract {
                override suspend fun syncContactToBackend(contact: EmergencyContact) =
                    Result.success(contact.copy(isVerified = false))

                override suspend fun requestVerification(contactId: String) =
                    Result.success(ContactVerificationRequestOutcome("ver-101", 1_733_200_600_000L, 5))

                override suspend fun confirmVerification(
                    contactId: String,
                    verificationId: String,
                    code: String,
                ): Result<Boolean> = Result.success(verificationId == "ver-101" && code == "654321")
            }

            val vm = ContactsViewModel(
                contactRepository = contactRepo,
                runtimeConfig = debugRuntimeConfig().copy(backendConfigured = true),
                contactVerificationContract = fakeVerifier,
            )
            backgroundScope.launch(testDispatcher) { vm.uiState.collect {} }

            vm.saveContact("Ana Segura", "+5511999990001", optIn = true, isPrimary = true)
            val saved = contactRepo.observeContacts().first().single()
            assertFalse(saved.isVerified)

            vm.requestPhoneVerification(saved.contactId)
            assertNotNull(vm.uiState.value.pendingVerificationByContactId[saved.contactId])

            vm.confirmPhoneVerification(saved.contactId, "654321")
            val verifiedContact = contactRepo.observeContacts().first().single()
            assertTrue(verifiedContact.isVerified)
            assertNull(vm.uiState.value.pendingVerificationByContactId[saved.contactId])

            vm.saveContact(
                name = "Ana Segura",
                phoneE164 = "+5511988887777",
                optIn = true,
                isPrimary = true,
                existingContactId = verifiedContact.contactId,
            )
            assertFalse(contactRepo.observeContacts().first().single().isVerified)
        }

    @Test
    fun `SosFormatters distinguishes all six visual SOS modes accurately`() {
        assertEquals(
            SosVisualMode.NORMAL,
            SosFormatters.resolveSosVisualMode(SosStateSnapshot(state = SosState.MONITORING)),
        )
        assertEquals(
            SosVisualMode.PREPARING,
            SosFormatters.resolveSosVisualMode(SosStateSnapshot(state = SosState.LOCAL_EVENT_SAVED)),
        )
        assertEquals(
            SosVisualMode.ACTIVE,
            SosFormatters.resolveSosVisualMode(
                SosStateSnapshot(state = SosState.TRACKING, hasValidPhoneLocation = true),
            ),
        )
        assertEquals(
            SosVisualMode.LOCATION_UNAVAILABLE,
            SosFormatters.resolveSosVisualMode(
                SosStateSnapshot(state = SosState.DEGRADED, hasValidPhoneLocation = false),
            ),
        )
        assertEquals(
            SosVisualMode.COMM_FAILURE,
            SosFormatters.resolveSosVisualMode(SosStateSnapshot(state = SosState.RETRY_PENDING)),
        )
        assertEquals(
            SosVisualMode.ENDED,
            SosFormatters.resolveSosVisualMode(SosStateSnapshot(state = SosState.CLOSED)),
        )
    }

    @Test
    fun `SosFormatters never claims external notification on demo or unconfigured backend`() {
        val demoText = SosFormatters.alertStateHonestSummary(
            alertState = AlertDeliveryState.ALERT_DELIVERED,
            confirmationLevel = ConfirmationLevel.MESSAGE_DELIVERED,
            isSimulatedSession = true,
            isRealBackendConfigured = true,
        )
        assertTrue(demoText.contains("Simulação", ignoreCase = true))
        assertTrue(demoText.contains("nenhum e-mail real", ignoreCase = true))

        val localOnlyText = SosFormatters.alertStateHonestSummary(
            alertState = AlertDeliveryState.ALERT_SENT,
            confirmationLevel = ConfirmationLevel.LOCAL_PERSISTED,
            isSimulatedSession = false,
            isRealBackendConfigured = false,
        )
        assertTrue(localOnlyText.contains("Salvo somente no celular", ignoreCase = true))
        assertTrue(localOnlyText.contains("aguardando", ignoreCase = true))
    }

    @Test
    fun `SosFormatters formats timestamps in Portuguese and handles null`() {
        val instant = Instant.parse("2026-12-01T15:30:45Z")
        val formatted = SosFormatters.formatTimestampPtBr(instant, ZoneOffset.UTC)
        assertEquals("01/12/2026 às 15:30:45", formatted)
        assertEquals("Não registrado", SosFormatters.formatTimestampPtBr(null))
    }

    @Test
    fun `ContactsViewModel adds, edits preserving contactId, and validates phone`() = runTest(testDispatcher) {
        val repo = InMemoryContactRepo()
        val vm = ContactsViewModel(repo, demoRuntimeConfig())
        backgroundScope.launch(testDispatcher) { vm.uiState.collect {} }

        vm.saveContact("Maria", "11999990001", optIn = true, isPrimary = true)
        assertTrue(repo.observeContacts().first().isEmpty())
        assertTrue(vm.uiState.value.feedbackMessage?.contains("+55") == true)

        vm.saveContact("Maria Silva", "+5511999990001", optIn = true, isPrimary = true)
        val saved = repo.observeContacts().first()
        assertEquals(1, saved.size)
        val originalId = saved.first().contactId

        vm.saveContact(
            name = "Maria Oliveira",
            phoneE164 = "+5511988887777",
            optIn = false,
            isPrimary = true,
            existingContactId = originalId,
        )
        val updated = repo.observeContacts().first()
        assertEquals(1, updated.size)
        assertEquals(originalId, updated.first().contactId)
        assertEquals("Maria Oliveira", updated.first().name)
        assertEquals("+5511988887777", updated.first().phoneE164)
        assertFalse(updated.first().notificationOptIn)
    }

    @Test
    fun `DashboardViewModel guided demo prepares simulated wrist without overwriting real hardware device`() =
        runTest(testDispatcher) {
            val deviceRepo = InMemoryDeviceRepo()
            val contactRepo = InMemoryContactRepo()
            val stateMachine = SosStateMachine()
            val simulator = DemoMockBleSimulator(ReferenceJsonBlePacketCodec(supportedProtocolVersion = 1))
            val physicalFake = StubPhysicalTransport()
            val selectable = SelectableBleTransport(
                physicalTransport = physicalFake,
                demoSimulator = simulator,
                startInSimulatorMode = false,
            )
            val linkContract = object : BleLinkContract {
                private val flow = MutableStateFlow(BleLinkStatus(isContractConfigured = true))
                override val linkStatus: StateFlow<BleLinkStatus> = flow.asStateFlow()
                override suspend fun sendAck(eventId: String): Result<Unit> = Result.success(Unit)
            }
            val permProvider = PermissionStatusProvider(isPermissionGranted = { true }, sdkIntProvider = { 35 })
            val connProvider = ConnectivityStatusProvider(
                probeBluetoothAdapterPresent = { true },
                probeBluetoothEnabled = { true },
                probeInternetAvailable = { true },
                probeLocationServicesEnabled = { true },
            )

            val vm = DashboardViewModel(
                deviceRepository = deviceRepo,
                contactRepository = contactRepo,
                stateMachine = stateMachine,
                bleLinkContract = linkContract,
                permissionStatusProvider = permProvider,
                connectivityStatusProvider = connProvider,
                runtimeConfig = demoRuntimeConfig(),
                selectableTransport = selectable,
            )
            backgroundScope.launch(testDispatcher) { vm.uiState.collect {} }

            vm.activateGuidedDemoDevice()
            assertTrue(selectable.useSimulator.value)
            val demoPrimary = deviceRepo.observePrimaryDevice().first()
            assertNotNull(demoPrimary)
            assertTrue(demoPrimary!!.isSimulatedDemo)
            assertEquals("DEMO-WRIST-001", demoPrimary.deviceId)
            assertEquals(ConnectionState.CONNECTED, simulator.snapshot.value.toConnectionState())

            selectable.selectSimulatorMode(false)
            deviceRepo.saveDevice(
                PairedDevice(
                    deviceId = "PULSEIRA_FISICA_1",
                    displayName = "Minha Pulseira Real",
                    bluetoothAddress = "AA:BB:CC:DD:EE:FF",
                    associationId = null,
                    lastKnownBattery = 90,
                    lastPhoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
                    lastPhoneLocationReceivedAt = null,
                    lastSeenAt = Instant.now(),
                    connectionState = ConnectionState.DISCONNECTED,
                    firmwareVersion = "1.0",
                    isPrimary = true,
                    isSimulatedDemo = false,
                ),
            )
            vm.activateGuidedDemoDevice()
            assertTrue(selectable.useSimulator.value)
            val preservedReal = deviceRepo.observePrimaryDevice().first()
            assertEquals("PULSEIRA_FISICA_1", preservedReal?.deviceId)
            assertFalse(preservedReal!!.isSimulatedDemo)
            assertEquals(ReadinessStatus.NOT_READY, vm.uiState.value.readiness)
        }

    @Test
    fun `production flow rejects PULSEIRA-SMARTPHONE and starts real SOS strictly from associated physical bracelet`() =
        runTest(testDispatcher) {
            val now = Instant.parse("2026-12-02T22:30:00Z")
            val deviceRepo = InMemoryDeviceRepo()
            val contactRepo = InMemoryContactRepo()
            val historyRepo = InMemoryHistoryRepo()
            val stateMachine = SosStateMachine(clock = { now })

            val validator = BlePacketValidator()
            val artificialOutcome = validator.validateSosEvent(
                payload = BleSosEventPayload(
                    protocolVersion = 1,
                    deviceId = "PULSEIRA-SMARTPHONE",
                    eventId = "evt-bad-1",
                    sequence = 1L,
                ),
                associatedDeviceId = "PULSEIRA-98D331F512AB",
                isAlreadyPersistedEvent = false,
                lastAcceptedSequenceForDevice = null,
            )
            assertTrue(artificialOutcome is SosPacketValidationOutcome.Rejected)
            assertFalse(EmergencyViewModel::class.java.methods.any { it.name == "triggerRealAppSos" })
            assertFalse(BleSosCoordinator::class.java.methods.any { it.name == "triggerAppInitiatedSos" })

            deviceRepo.saveDevice(
                PairedDevice(
                    deviceId = "PULSEIRA-98D331F512AB",
                    displayName = "Minha Pulseira SOS",
                    bluetoothAddress = "98:D3:31:F5:12:AB",
                    associationId = null,
                    lastKnownBattery = 89,
                    lastPhoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
                    lastPhoneLocationReceivedAt = null,
                    lastSeenAt = now,
                    connectionState = ConnectionState.CONNECTED,
                    firmwareVersion = "1.0",
                    isPrimary = true,
                    isSimulatedDemo = false,
                ),
            )
            contactRepo.saveContact(
                EmergencyContact(
                    contactId = "c-primary",
                    name = "Ana Segurança",
                    phoneE164 = "+5511999990001",
                    isVerified = true,
                    notificationOptIn = true,
                    isPrimary = true,
                ),
            )

            val fakeFirebaseClient = object : FirebaseRealtimeSessionClient {
                override val isConfigured: Boolean = true
                override suspend fun currentOwnerIdToken(): Result<String> = Result.success("uid-owner-jwt")

                override suspend fun publishSampleAtomic(
                    emergencyId: String,
                    sample: RemoteLocationSamplePayload,
                    updatedAtEpochMs: Long,
                    batteryPercentage: Int?,
                ): Result<Unit> = Result.success(Unit)

                override suspend fun updatePublicStatus(
                    emergencyId: String,
                    fields: Map<String, Any>,
                ): Result<Unit> = Result.success(Unit)

                override suspend fun requestClientClosingFallback(emergencyId: String): Result<Unit> =
                    Result.success(Unit)
            }

            val fakeTrustedApi = object : TrustedBackendApiClient {
                override val isConfigured: Boolean = true
                override suspend fun syncDevice(idToken: String, device: PairedDevice) = Result.success(Unit)
                override suspend fun upsertContact(idToken: String, contact: EmergencyContact) = Result.success(contact)
                override suspend fun requestContactVerification(idToken: String, contactId: String) =
                    Result.failure<ContactVerificationRequestOutcome>(UnsupportedOperationException())
                override suspend fun confirmContactVerification(
                    idToken: String,
                    contactId: String,
                    verificationId: String,
                    code: String,
                ) = Result.success(true)

                override suspend fun createEmergency(
                    idToken: String,
                    request: BackendCreateSessionRequest,
                ) = Result.success(
                    TrustedCreateEmergencyResult(
                        emergencyId = "sos-${request.eventId}",
                        sessionState = "ACTIVE",
                        alertState = AlertDeliveryState.ALERT_ACCEPTED,
                        trackingUrl = "https://pulseira-sos.web.app/#token=pSos_9fK3vR8xL2mN7qW4zT6yB1cD5gH0jP8sU3vX6a",
                        expiresAtMs = now.plusSeconds(3600).toEpochMilli(),
                    ),
                )

                override suspend fun getEmergencyStatus(idToken: String, emergencyId: String) =
                    Result.failure<TrustedEmergencyStatusResult>(UnsupportedOperationException())

                override suspend fun closeEmergency(idToken: String, emergencyId: String) = Result.success(Unit)

                override suspend fun publishLocation(
                    idToken: String,
                    emergencyId: String,
                    sample: PhoneLocationSample,
                    batteryPercentage: Int?,
                ) = Result.success(Unit)
            }

            val firebaseBackend = FirebaseEmergencyBackendRepository(
                isDemoMode = false,
                remoteClient = fakeFirebaseClient,
                trustedApiClient = fakeTrustedApi,
                clock = { now },
            )
            val physicalFake = StubPhysicalTransport()
            val selectable = SelectableBleTransport(
                physicalTransport = physicalFake,
                demoSimulator = null,
                startInSimulatorMode = false,
            )
            val bleCoordinator = BleSosCoordinator(
                transport = selectable,
                codec = ReferenceJsonBlePacketCodec(),
                validator = validator,
                deviceRepository = deviceRepo,
                contactRepository = contactRepo,
                historyRepository = historyRepo,
                backendContract = firebaseBackend,
                stateMachine = stateMachine,
                scope = backgroundScope,
                clock = { now },
                allowSimulatedEvents = false,
            ).also { it.start() }

            val locCoordinator = SosLocationCoordinator(
                stateMachine = stateMachine,
                realLocationProvider = object : PhoneLocationProvider {
                    override fun currentAvailability() = PhoneLocationAvailability.AVAILABLE
                    override fun observeLocation(config: LocationRequestConfig) = emptyFlow<PhoneLocationSample>()
                    override suspend fun lastKnownLocation(maxAgeMs: Long) = null
                },
                demoLocationProvider = null,
                deviceRepository = deviceRepo,
                historyRepository = historyRepo,
                backendContract = firebaseBackend,
                notificationController = RecordingSosNotificationController(),
                scope = backgroundScope,
                clock = { now },
            ).also { it.start() }

            val vm = EmergencyViewModel(
                stateMachine = stateMachine,
                bleLinkContract = bleCoordinator,
                locationCoordinator = locCoordinator,
                notificationController = RecordingSosNotificationController(),
                selectableTransport = selectable,
                simulator = null,
                demoLocationProvider = null,
                deviceRepository = deviceRepo,
                permissionStatusProvider = PermissionStatusProvider(isPermissionGranted = { true }, sdkIntProvider = { 35 }),
                connectivityStatusProvider = ConnectivityStatusProvider(
                    probeBluetoothAdapterPresent = { true },
                    probeBluetoothEnabled = { true },
                    probeInternetAvailable = { true },
                    probeLocationServicesEnabled = { true },
                ),
                runtimeConfig = debugRuntimeConfig().copy(backendConfigured = true),
                contactRepository = contactRepo,
            )
            backgroundScope.launch(testDispatcher) { vm.uiState.collect {} }

            physicalFake.inboundNotifications.emit(
                br.edu.pulseirasos.android.core.ble.BleInboundNotification(
                    role = null,
                    rawPayload = """{"protocol_version":1,"message_type":"SOS_TRIGGER","device_id":"PULSEIRA-98D331F512AB","event_id":"evt-wrist-01","sequence":1}""".toByteArray(),
                    receivedAt = now,
                    isSimulatedDemo = false,
                    sourceDeviceId = "PULSEIRA-98D331F512AB",
                ),
            )

            assertTrue(vm.uiState.value.snapshot.isEmergencyActive)
            val link = vm.uiState.value.activeTrackingUrl
            assertNotNull(link)
            assertTrue(link!!.startsWith("https://pulseira-sos.web.app/#token="))
            assertNotNull(SosPrivateAccessTokenGenerator.extractTokenFromTrackingUrl(link))
            assertEquals("PULSEIRA-98D331F512AB", vm.uiState.value.pairedBraceletId)
            assertEquals("Ana Segurança", vm.uiState.value.primaryContactName)

            val shareText = vm.buildEmergencyShareMessage()
            assertNotNull(shareText)
            assertTrue(shareText!!.contains(link))
            assertTrue(shareText.contains("Minha Pulseira SOS"))

            vm.onTrackingLinkCopied()
            assertTrue(vm.uiState.value.lastActionFeedback.orEmpty().contains("copiado", ignoreCase = true))

            vm.confirmAndCloseSession()
            assertFalse(vm.uiState.value.snapshot.isEmergencyActive)
            assertNull(vm.uiState.value.activeTrackingUrl)
        }

    @Test
    fun `ContactsViewModel saves primary e-mail contact, resets verification when e-mail changes, and formatters cover ALERT_FAILED and duration`() =
        runTest {
            val contactRepo = InMemoryContactRepo()
            val runtime = debugRuntimeConfig().copy(backendConfigured = true)
            val vm = br.edu.pulseirasos.android.presentation.viewmodel.ContactsViewModel(
                contactRepository = contactRepo,
                runtimeConfig = runtime,
            )
            vm.saveContact(
                name = "Ana Souza",
                phoneE164 = "",
                optIn = true,
                isPrimary = true,
                existingContactId = null,
                email = "Ana.Souza@Example.COM",
            )
            kotlinx.coroutines.delay(50)
            val saved = contactRepo.observeContacts().first().single()
            assertEquals("ana.souza@example.com", saved.email)
            assertFalse(saved.isVerified)

            // Simula contato já verificado e confirma perda de verificação ao alterar o e-mail
            contactRepo.saveContact(saved.copy(isVerified = true))
            vm.saveContact(
                name = "Ana Souza",
                phoneE164 = "",
                optIn = true,
                isPrimary = true,
                existingContactId = saved.contactId,
                email = "ana.novo@example.com",
            )
            kotlinx.coroutines.delay(50)
            val updated = contactRepo.observeContacts().first().single()
            assertEquals("ana.novo@example.com", updated.email)
            assertFalse(updated.isVerified)

            val failedSummary = br.edu.pulseirasos.android.presentation.ui.SosFormatters.alertStateHonestSummary(
                alertState = AlertDeliveryState.ALERT_FAILED,
                confirmationLevel = ConfirmationLevel.BACKEND_REGISTERED,
                isSimulatedSession = false,
                isRealBackendConfigured = true,
            )
            assertTrue(failedSummary.contains("e-mail", ignoreCase = true))
            assertTrue(failedSummary.contains("falha", ignoreCase = true))

            val t0 = Instant.parse("2026-12-01T10:00:00Z")
            assertEquals(
                "2 min 05 s",
                br.edu.pulseirasos.android.presentation.ui.SosFormatters.formatDurationPtBr(t0, t0.plusSeconds(125)),
            )
            assertEquals(
                "1 h 05 min",
                br.edu.pulseirasos.android.presentation.ui.SosFormatters.formatDurationPtBr(t0, t0.plusSeconds(3900)),
            )
        }

    private fun debugRuntimeConfig() = AppRuntimeConfig(
        buildModeLabel = "DEBUG",
        isDemoMode = false,
        allowInteractiveBleSimulator = false,
        versionName = "0.3.0-etapa04-debug",
        applicationId = "br.edu.pulseirasos.android.dev.debug",
        protocolVersion = 1,
        coordinateRetentionHours = 24,
        classicSppConfig = ClassicSppConfig(),
        bleContractConfigured = true,
        backendConfigured = false,
    )

    private fun demoRuntimeConfig() = AppRuntimeConfig(
        buildModeLabel = "DEMO",
        isDemoMode = true,
        allowInteractiveBleSimulator = true,
        versionName = "0.3.0-etapa04-demo",
        applicationId = "br.edu.pulseirasos.android.dev.demo",
        protocolVersion = 1,
        coordinateRetentionHours = 24,
        classicSppConfig = ClassicSppConfig(),
        bleContractConfigured = true,
        backendConfigured = false,
    )

    private class InMemoryContactRepo : ContactRepository {
        private val items = MutableStateFlow<List<EmergencyContact>>(emptyList())
        override fun observeContacts(): Flow<List<EmergencyContact>> = items
        override fun observePrimaryContact(): Flow<EmergencyContact?> =
            items.map { list -> list.firstOrNull { it.isPrimary } }

        override suspend fun saveContact(contact: EmergencyContact) {
            val current = items.value.filterNot { it.contactId == contact.contactId }
            val updated = if (contact.isPrimary) {
                current.map { it.copy(isPrimary = false) } + contact
            } else {
                current + contact
            }
            items.value = updated
        }

        override suspend fun setPrimaryContact(contactId: String) {
            items.value = items.value.map { it.copy(isPrimary = it.contactId == contactId) }
        }

        override suspend fun removeContact(contactId: String) {
            items.value = items.value.filterNot { it.contactId == contactId }
        }
    }

    private class InMemoryDeviceRepo : DeviceRepository {
        private val items = MutableStateFlow<List<PairedDevice>>(emptyList())
        override fun observeDevices(): Flow<List<PairedDevice>> = items
        override fun observePrimaryDevice(): Flow<PairedDevice?> =
            items.map { list -> list.firstOrNull { it.isPrimary } }

        override suspend fun saveDevice(device: PairedDevice) {
            val current = items.value.filterNot { it.deviceId == device.deviceId }
            val updated = if (device.isPrimary) {
                current.map { it.copy(isPrimary = false) } + device
            } else {
                current + device
            }
            items.value = updated
        }

        override suspend fun removeDevice(deviceId: String) {
            items.value = items.value.filterNot { it.deviceId == deviceId }
        }
    }

    private class InMemoryHistoryRepo : SosHistoryRepository {
        val savedSamples = mutableListOf<PersistedLocationSample>()
        private val sessions = MutableStateFlow<List<EmergencySession>>(emptyList())
        override fun observeEvents(): Flow<List<SosEvent>> = MutableStateFlow(emptyList())
        override fun observeSessions(): Flow<List<EmergencySession>> = sessions
        override fun observePendingOperations(): Flow<List<PendingOperation>> = MutableStateFlow(emptyList())
        override suspend fun getEventById(eventId: String): SosEvent? = null
        override suspend fun getSessionById(emergencyId: String): EmergencySession? = null
        override suspend fun getLastDeviceSequence(deviceId: String): Long? = null
        override suspend fun saveEvent(event: SosEvent) = Unit
        override suspend fun saveSession(session: EmergencySession) = Unit
        override suspend fun saveLocationSample(sample: PersistedLocationSample) {
            savedSamples += sample
        }

        override suspend fun getReadableLocationSamples(emergencyId: String, now: Instant) =
            emptyList<PersistedLocationSample>()

        override suspend fun finalizeSessionAndApplyRetention(
            emergencyId: String,
            closedOrExpiredAt: Instant,
            expiredByTimeout: Boolean
        ) = null

        override suspend fun purgeExpiredCoordinates(now: Instant) = 0
        override suspend fun enqueuePendingOperation(operation: PendingOperation) = Unit
    }

    private class StubPhysicalTransport : BleTransport {
        var lastTarget: BleConnectionTarget? = null
        private val _snapshot = MutableStateFlow(
            BleTransportSnapshot(
                mode = BleTransportMode.PHYSICAL_SPP,
                isSimulatedDemo = false,
                isContractConfigured = true,
                phase = BleConnectionPhase.DISCONNECTED,
                statusMessage = "Desconectado",
            ),
        )
        override val snapshot: StateFlow<BleTransportSnapshot> = _snapshot.asStateFlow()
        override val inboundNotifications =
            MutableSharedFlow<br.edu.pulseirasos.android.core.ble.BleInboundNotification>()

        override suspend fun connect(target: BleConnectionTarget): Result<Unit> {
            lastTarget = target
            return Result.success(Unit)
        }

        override suspend fun disconnect() {}
        override suspend fun readDeviceStatus(): Result<ByteArray> = Result.success(ByteArray(0))
        override suspend fun writeAppCommand(payload: ByteArray, correlatedEventId: String?): Result<Unit> =
            Result.success(Unit)

        override fun close() {}
    }
}
