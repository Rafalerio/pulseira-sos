package br.edu.pulseirasos.android.presentation.navigation

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import br.edu.pulseirasos.android.app.AppContainer
import br.edu.pulseirasos.android.presentation.screens.ContactsScreen
import br.edu.pulseirasos.android.presentation.screens.DashboardScreen
import br.edu.pulseirasos.android.presentation.screens.DeviceScreen
import br.edu.pulseirasos.android.presentation.screens.EmergencyScreen
import br.edu.pulseirasos.android.presentation.screens.HistoryScreen
import br.edu.pulseirasos.android.presentation.screens.OnboardingScreen
import br.edu.pulseirasos.android.presentation.screens.SettingsScreen
import br.edu.pulseirasos.android.presentation.ui.DemoModeBanner
import br.edu.pulseirasos.android.presentation.viewmodel.ContactsViewModel
import br.edu.pulseirasos.android.presentation.viewmodel.DashboardViewModel
import br.edu.pulseirasos.android.presentation.viewmodel.DeviceViewModel
import br.edu.pulseirasos.android.presentation.viewmodel.EmergencyViewModel
import br.edu.pulseirasos.android.presentation.viewmodel.HistoryViewModel
import br.edu.pulseirasos.android.presentation.viewmodel.SettingsViewModel
import br.edu.pulseirasos.android.presentation.viewmodel.viewModelFactory

enum class SosDestination(
    val route: String,
    val label: String,
    val icon: ImageVector?,
) {
    ONBOARDING("onboarding", "Início", null),
    DASHBOARD("dashboard", "Painel", Icons.Default.Home),
    DEVICE("device", "Pulseira", Icons.Default.Watch),
    CONTACTS("contacts", "Contatos", Icons.Default.Contacts),
    EMERGENCY("emergency", "SOS", Icons.Default.Warning),
    HISTORY("history", "Histórico", Icons.Default.History),
    SETTINGS("settings", "Ajustes", Icons.Default.Settings),
}

private val BottomNavDestinations = listOf(
    SosDestination.DASHBOARD,
    SosDestination.DEVICE,
    SosDestination.CONTACTS,
    SosDestination.EMERGENCY,
    SosDestination.HISTORY,
    SosDestination.SETTINGS,
)

@Composable
fun SosRootApp(container: AppContainer) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    val navigateToTopLevel: (SosDestination) -> Unit = { dest ->
        navController.navigate(dest.route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    Scaffold(
        topBar = {
            DemoModeBanner(
                buildModeLabel = container.runtimeConfig.buildModeLabel,
                isDemoMode = container.runtimeConfig.isDemoMode,
            )
        },
        bottomBar = {
            if (currentRoute != SosDestination.ONBOARDING.route) {
                NavigationBar {
                    BottomNavDestinations.forEach { dest ->
                        NavigationBarItem(
                            selected = currentRoute == dest.route,
                            onClick = { navigateToTopLevel(dest) },
                            icon = {
                                dest.icon?.let { Icon(imageVector = it, contentDescription = dest.label) }
                            },
                            label = { Text(dest.label, maxLines = 1) },
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            NavHost(
                navController = navController,
                startDestination = SosDestination.ONBOARDING.route,
            ) {
                composable(SosDestination.ONBOARDING.route) {
                    val settingsVm: SettingsViewModel = viewModel(
                        factory = viewModelFactory {
                            SettingsViewModel(
                                runtimeConfig = container.runtimeConfig,
                                permissionStatusProvider = container.permissionStatusProvider,
                                connectivityStatusProvider = container.connectivityStatusProvider,
                            )
                        },
                    )
                    val settingsState by settingsVm.uiState.collectAsStateWithLifecycle()
                    OnboardingScreen(
                        permissions = settingsState.permissions,
                        missingBleAndNotificationPermissions = container.permissionStatusProvider.missingBleAndNotificationPermissions(),
                        missingLocationPermissions = container.permissionStatusProvider.missingLocationPermissions(),
                        onPermissionsUpdated = { settingsVm.refresh() },
                        onContinueToDashboard = {
                            navController.navigate(SosDestination.DASHBOARD.route) {
                                popUpTo(SosDestination.ONBOARDING.route) { inclusive = true }
                            }
                        },
                    )
                }

                composable(SosDestination.DASHBOARD.route) {
                    val vm: DashboardViewModel = viewModel(
                        factory = viewModelFactory {
                            DashboardViewModel(
                                deviceRepository = container.deviceRepository,
                                contactRepository = container.contactRepository,
                                stateMachine = container.sosStateMachine,
                                bleLinkContract = container.bleLinkContract,
                                permissionStatusProvider = container.permissionStatusProvider,
                                connectivityStatusProvider = container.connectivityStatusProvider,
                                runtimeConfig = container.runtimeConfig,
                            )
                        },
                    )
                    val state by vm.uiState.collectAsStateWithLifecycle()
                    DashboardScreen(
                        uiState = state,
                        onRefreshStatus = { vm.refreshPlatformState() },
                        onOpenDevice = { navigateToTopLevel(SosDestination.DEVICE) },
                        onOpenContacts = { navigateToTopLevel(SosDestination.CONTACTS) },
                        onOpenEmergency = { navigateToTopLevel(SosDestination.EMERGENCY) },
                        onOpenOnboarding = { navController.navigate(SosDestination.ONBOARDING.route) },
                    )
                }

                composable(SosDestination.DEVICE.route) {
                    val vm: DeviceViewModel = viewModel(
                        factory = viewModelFactory {
                            DeviceViewModel(
                                deviceRepository = container.deviceRepository,
                                selectableTransport = container.bleTransport,
                                coordinator = container.bleCoordinator,
                                runtimeConfig = container.runtimeConfig,
                                permissionStatusProvider = container.permissionStatusProvider,
                                connectivityStatusProvider = container.connectivityStatusProvider,
                                bondedDevicesProvider = container.bondedDevicesProvider,
                            )
                        },
                    )
                    val state by vm.uiState.collectAsStateWithLifecycle()
                    DeviceScreen(
                        uiState = state,
                        onSaveDevice = vm::saveManualDevice,
                        onRemoveDevice = vm::removeDevice,
                        onRefreshBondedDevices = vm::refreshBondedDevices,
                        onSelectSimulatorMode = vm::selectSimulatorMode,
                        onConnectTransport = vm::connectTransport,
                        onDisconnectTransport = vm::disconnectTransport,
                        onToggleFailNextAck = vm::toggleFailNextAckWrite,
                        onSimEmitValidSos = vm::simEmitValidSos,
                        onSimEmitDeviceStatus = vm::simEmitDeviceStatus,
                        onSimEmitDuplicateSos = vm::simEmitDuplicateSos,
                        onSimEmitRegressiveSeq = vm::simEmitRegressiveSequence,
                        onSimEmitMalformed = vm::simEmitMalformedPayload,
                        onSimEmitIncompatibleVersion = vm::simEmitIncompatibleVersion,
                        onSimEmitUnassociatedDevice = vm::simEmitUnassociatedDevice,
                        onSimConnectionLoss = vm::simConnectionLoss,
                    )
                }

                composable(SosDestination.CONTACTS.route) {
                    val vm: ContactsViewModel = viewModel(
                        factory = viewModelFactory {
                            ContactsViewModel(
                                contactRepository = container.contactRepository,
                                runtimeConfig = container.runtimeConfig,
                            )
                        },
                    )
                    val state by vm.uiState.collectAsStateWithLifecycle()
                    ContactsScreen(
                        uiState = state,
                        onSaveContact = vm::saveContact,
                        onSetPrimary = vm::setPrimary,
                        onRemoveContact = vm::removeContact,
                        onTestMockGateway = vm::testMockGateway,
                    )
                }

                composable(SosDestination.EMERGENCY.route) {
                    val vm: EmergencyViewModel = viewModel(
                        factory = viewModelFactory {
                            EmergencyViewModel(
                                stateMachine = container.sosStateMachine,
                                bleLinkContract = container.bleLinkContract,
                                locationCoordinator = container.sosLocationCoordinator,
                                notificationController = container.sosNotificationController,
                                selectableTransport = container.bleTransport,
                                simulator = container.demoMockBleSimulator,
                                demoLocationProvider = container.demoFakeLocationProvider,
                                deviceRepository = container.deviceRepository,
                                permissionStatusProvider = container.permissionStatusProvider,
                                connectivityStatusProvider = container.connectivityStatusProvider,
                                runtimeConfig = container.runtimeConfig,
                            )
                        },
                    )
                    val state by vm.uiState.collectAsStateWithLifecycle()
                    EmergencyScreen(
                        uiState = state,
                        onRefreshDiagnostics = vm::refreshDiagnostics,
                        onTriggerSimulatedBleSos = vm::triggerSimulatedBleSos,
                        onSimulatePhoneLocationSample = vm::simulateDemoPhoneLocationSample,
                        onConfirmClose = vm::confirmAndCloseSession,
                    )
                }

                composable(SosDestination.HISTORY.route) {
                    val vm: HistoryViewModel = viewModel(
                        factory = viewModelFactory {
                            HistoryViewModel(container.historyRepository)
                        },
                    )
                    val state by vm.uiState.collectAsStateWithLifecycle()
                    HistoryScreen(uiState = state)
                }

                composable(SosDestination.SETTINGS.route) {
                    val vm: SettingsViewModel = viewModel(
                        factory = viewModelFactory {
                            SettingsViewModel(
                                runtimeConfig = container.runtimeConfig,
                                permissionStatusProvider = container.permissionStatusProvider,
                                connectivityStatusProvider = container.connectivityStatusProvider,
                            )
                        },
                    )
                    val state by vm.uiState.collectAsStateWithLifecycle()
                    SettingsScreen(
                        uiState = state,
                        onRefreshDiagnostics = vm::refresh,
                    )
                }
            }
        }
    }
}
