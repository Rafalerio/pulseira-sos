package br.edu.pulseirasos.android.presentation

import br.edu.pulseirasos.android.core.ble.BleConnectionTarget
import br.edu.pulseirasos.android.core.ble.BleTransport
import br.edu.pulseirasos.android.core.ble.BleTransportMode
import br.edu.pulseirasos.android.core.ble.BleTransportSnapshot
import br.edu.pulseirasos.android.core.ble.BleConnectionPhase
import br.edu.pulseirasos.android.core.ble.DemoMockBleSimulator
import br.edu.pulseirasos.android.core.ble.ReferenceJsonBlePacketCodec
import br.edu.pulseirasos.android.core.ble.SelectableBleTransport
import br.edu.pulseirasos.android.domain.model.AlertDeliveryState
import br.edu.pulseirasos.android.domain.model.ConfirmationLevel
import br.edu.pulseirasos.android.domain.model.ConnectionState
import br.edu.pulseirasos.android.domain.model.EmergencyContact
import br.edu.pulseirasos.android.domain.model.PairedDevice
import br.edu.pulseirasos.android.domain.model.PhoneLocationState
import br.edu.pulseirasos.android.domain.model.ReadinessStatus
import br.edu.pulseirasos.android.domain.model.SosState
import br.edu.pulseirasos.android.domain.repository.BleLinkContract
import br.edu.pulseirasos.android.domain.repository.BleLinkStatus
import br.edu.pulseirasos.android.domain.repository.ContactRepository
import br.edu.pulseirasos.android.domain.repository.DeviceRepository
import br.edu.pulseirasos.android.domain.statemachine.SosStateMachine
import br.edu.pulseirasos.android.domain.statemachine.SosStateSnapshot
import br.edu.pulseirasos.android.platform.AppRuntimeConfig
import br.edu.pulseirasos.android.platform.ConnectivityStatusProvider
import br.edu.pulseirasos.android.platform.PermissionStatusProvider
import br.edu.pulseirasos.android.platform.bluetooth.ClassicSppConfig
import br.edu.pulseirasos.android.presentation.ui.SosFormatters
import br.edu.pulseirasos.android.presentation.ui.SosVisualMode
import br.edu.pulseirasos.android.presentation.viewmodel.ContactsViewModel
import br.edu.pulseirasos.android.presentation.viewmodel.DashboardViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
        assertTrue(demoText.contains("nenhuma mensagem real", ignoreCase = true))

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

        // Telefone inválido é rejeitado sem gravar
        vm.saveContact("Maria", "11999990001", optIn = true, isPrimary = true)
        assertTrue(repo.observeContacts().first().isEmpty())
        assertTrue(vm.uiState.value.feedbackMessage?.contains("+55") == true)

        // Salvar contato válido
        vm.saveContact("Maria Silva", "+5511999990001", optIn = true, isPrimary = true)
        val saved = repo.observeContacts().first()
        assertEquals(1, saved.size)
        val originalId = saved.first().contactId

        // Editar preservando contactId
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
    fun `DashboardViewModel guided demo prepares simulated wrist without overwriting real hardware device`() = runTest(testDispatcher) {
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

        // Caso 1: sem pulseira salva -> cria e conecta DEMO-WRIST-001
        vm.activateGuidedDemoDevice()
        assertTrue(selectable.useSimulator.value)
        val demoPrimary = deviceRepo.observePrimaryDevice().first()
        assertNotNull(demoPrimary)
        assertTrue(demoPrimary!!.isSimulatedDemo)
        assertEquals("DEMO-WRIST-001", demoPrimary.deviceId)
        assertEquals(ConnectionState.CONNECTED, simulator.snapshot.value.toConnectionState())

        // Caso 2: se houver pulseira física real cadastrada, não a sobrescreve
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

    private fun demoRuntimeConfig() = AppRuntimeConfig(
        buildModeLabel = "DEMO",
        isDemoMode = true,
        allowInteractiveBleSimulator = true,
        versionName = "0.3.0-etapa04-demo",
        applicationId = "br.edu.pulseirasos.android.dev.demo",
        protocolVersion = 1,
        coordinateRetentionHours = 96,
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

    private class StubPhysicalTransport : BleTransport {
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
        override val inboundNotifications = MutableSharedFlow<br.edu.pulseirasos.android.core.ble.BleInboundNotification>()
        override suspend fun connect(target: BleConnectionTarget): Result<Unit> = Result.success(Unit)
        override suspend fun disconnect() {}
        override suspend fun readDeviceStatus(): Result<ByteArray> = Result.success(ByteArray(0))
        override suspend fun writeAppCommand(payload: ByteArray, correlatedEventId: String?): Result<Unit> = Result.success(Unit)
        override fun close() {}
    }
}
