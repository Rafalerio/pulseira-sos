package br.edu.pulseirasos.android.platform

import android.Manifest
import br.edu.pulseirasos.android.platform.bluetooth.ClassicSppConfig
import br.edu.pulseirasos.android.presentation.viewmodel.SettingsViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectivityAndSettingsStartupTest {

    @Test
    fun `connectivity snapshot returns false for internet without crashing on SecurityException`() {
        val provider = ConnectivityStatusProvider(
            probeBluetoothAdapterPresent = { true },
            probeBluetoothEnabled = { true },
            probeInternetAvailable = {
                throw SecurityException(
                    "ConnectivityService: Neither user 10235 nor current process has android.permission.ACCESS_NETWORK_STATE.",
                )
            },
            probeLocationServicesEnabled = { true },
        )

        val snapshot = provider.currentSnapshot()

        assertTrue(snapshot.bluetoothSupported)
        assertTrue(snapshot.bluetoothEnabled)
        assertFalse(snapshot.internetAvailable)
        assertTrue(snapshot.locationServicesEnabled)
    }

    @Test
    fun `connectivity snapshot returns false when offline or on RuntimeException`() {
        val offlineProvider = ConnectivityStatusProvider(
            probeBluetoothAdapterPresent = { true },
            probeBluetoothEnabled = { false },
            probeInternetAvailable = { false },
            probeLocationServicesEnabled = { false },
        )
        val runtimeFailureProvider = ConnectivityStatusProvider(
            probeBluetoothAdapterPresent = { true },
            probeBluetoothEnabled = { false },
            probeInternetAvailable = { throw IllegalStateException("ConnectivityService unavailable") },
            probeLocationServicesEnabled = { false },
        )

        assertFalse(offlineProvider.currentSnapshot().internetAvailable)
        assertFalse(runtimeFailureProvider.currentSnapshot().internetAvailable)
    }

    @Test
    fun `connectivity snapshot isolates SecurityException on bluetooth and location probes`() {
        val provider = ConnectivityStatusProvider(
            probeBluetoothAdapterPresent = { true },
            probeBluetoothEnabled = { throw SecurityException("BLUETOOTH_CONNECT denied") },
            probeInternetAvailable = { true },
            probeLocationServicesEnabled = { throw SecurityException("Location service unavailable") },
        )

        val snapshot = provider.currentSnapshot()

        assertTrue(snapshot.bluetoothSupported)
        assertFalse(snapshot.bluetoothEnabled)
        assertTrue(snapshot.internetAvailable)
        assertFalse(snapshot.locationServicesEnabled)
    }

    @Test
    fun `connectivity snapshot skips bluetooth enabled check when adapter is absent`() {
        var enabledProbeCalled = false
        val provider = ConnectivityStatusProvider(
            probeBluetoothAdapterPresent = { false },
            probeBluetoothEnabled = {
                enabledProbeCalled = true
                true
            },
            probeInternetAvailable = { true },
            probeLocationServicesEnabled = { true },
        )

        val snapshot = provider.currentSnapshot()

        assertFalse(snapshot.bluetoothSupported)
        assertFalse(snapshot.bluetoothEnabled)
        assertFalse(enabledProbeCalled)
        assertTrue(snapshot.internetAvailable)
        assertTrue(snapshot.locationServicesEnabled)
    }

    @Test
    fun `SettingsViewModel initializes offline and recovers on refresh`() {
        var failNetwork = true
        var internetOnline = false

        val connectivityProvider = ConnectivityStatusProvider(
            probeBluetoothAdapterPresent = { true },
            probeBluetoothEnabled = { true },
            probeInternetAvailable = {
                if (failNetwork) {
                    throw SecurityException("Missing ACCESS_NETWORK_STATE")
                }
                internetOnline
            },
            probeLocationServicesEnabled = { true },
        )
        val permissionProvider = PermissionStatusProvider(
            isPermissionGranted = { false },
            sdkIntProvider = { 35 },
        )
        val viewModel = SettingsViewModel(
            runtimeConfig = sampleRuntimeConfig(),
            permissionStatusProvider = permissionProvider,
            connectivityStatusProvider = connectivityProvider,
        )

        assertFalse(viewModel.uiState.value.connectivity.internetAvailable)
        assertTrue(viewModel.uiState.value.connectivity.bluetoothEnabled)

        failNetwork = false
        internetOnline = false
        viewModel.refresh()
        assertFalse(viewModel.uiState.value.connectivity.internetAvailable)

        internetOnline = true
        viewModel.refresh()
        assertTrue(viewModel.uiState.value.connectivity.internetAvailable)
    }

    @Test
    fun `PermissionStatusProvider never requests background location or bluetooth scan`() {
        val provider = PermissionStatusProvider(
            isPermissionGranted = { false },
            sdkIntProvider = { 35 },
        )

        val missingBleAndNotif = provider.missingBleAndNotificationPermissions()
        val missingLocation = provider.missingLocationPermissions()
        val allMissing = missingBleAndNotif + missingLocation

        assertEquals(
            listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS),
            missingBleAndNotif,
        )
        assertEquals(
            listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
            missingLocation,
        )
        assertFalse(allMissing.contains("android.permission.ACCESS_BACKGROUND_LOCATION"))
        assertFalse(allMissing.contains(Manifest.permission.BLUETOOTH_SCAN))
    }

    @Test
    fun `AppRuntimeConfig enables Classic SPP contract by default without GATT UUIDs`() {
        val cfg = sampleRuntimeConfig()
        assertTrue(cfg.classicSppConfig.isConfigured)
        assertTrue(cfg.bleContractConfigured)
        assertEquals(ClassicSppConfig.STANDARD_SPP_UUID, cfg.classicSppConfig.rfcommUuid)
    }

    private fun sampleRuntimeConfig(): AppRuntimeConfig = AppRuntimeConfig(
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
}
