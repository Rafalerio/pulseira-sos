package br.edu.pulseirasos.android.presentation.navigation

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
import br.edu.pulseirasos.android.presentation.theme.SosBorder
import br.edu.pulseirasos.android.presentation.theme.SosBrand
import br.edu.pulseirasos.android.presentation.theme.SosBrandDark
import br.edu.pulseirasos.android.presentation.theme.SosBrandSoft
import br.edu.pulseirasos.android.presentation.theme.SosTextSecondary
import br.edu.pulseirasos.android.presentation.ui.PulseiraTopHeader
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
    DASHBOARD("dashboard", "Início", Icons.Rounded.Home),
    DEVICE("device", "Pulseira", Icons.Rounded.Watch),
    CONTACTS("contacts", "Contatos", Icons.Rounded.Contacts),
    EMERGENCY("emergency", "SOS", Icons.Rounded.Warning),
    HISTORY("history", "Histórico", Icons.Rounded.History),
    SETTINGS("settings", "Ajustes", Icons.Rounded.Settings),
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

    val useSimulator by container.bleTransport.useSimulator.collectAsStateWithLifecycle()
    val sosSnapshot by container.sosStateMachine.snapshot.collectAsStateWithLifecycle()
    val primaryDevice by container.deviceRepository.observePrimaryDevice()
        .collectAsStateWithLifecycle(initialValue = null)

    val navigateToTopLevel: (SosDestination) -> Unit = { dest ->
        navController.navigate(dest.route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    val isDemoBuild = container.runtimeConfig.isDemoMode
    val simulatorActiveForUi = isDemoBuild && useSimulator

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            if (currentRoute != SosDestination.ONBOARDING.route) {
                PulseiraTopHeader(
                    isDemoBuild = isDemoBuild,
                    isSimulatorActive = simulatorActiveForUi,
                    isEmergencyActive = sosSnapshot.isEmergencyActive,
                    isSimulatedSession = isDemoBuild && sosSnapshot.isSimulatedSession,
                    onOpenEmergency = { navigateToTopLevel(SosDestination.EMERGENCY) },
                )
            }
        },
        bottomBar = {
            if (currentRoute != SosDestination.ONBOARDING.route) {
                Column {
                    HorizontalDivider(color = SosBorder, thickness = 1.dp)
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface,
                        tonalElevation = 0.dp,
                    ) {
                        BottomNavDestinations.forEach { dest ->
                            val selected = currentRoute == dest.route
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateToTopLevel(dest) },
                                icon = {
                                    dest.icon?.let {
                                        Icon(imageVector = it, contentDescription = dest.label)
                                    }
                                },
                                label = {
                                    Text(
                                        text = dest.label,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = SosBrand,
                                    selectedTextColor = SosBrandDark,
                                    indicatorColor = SosBrandSoft,
                                    unselectedIconColor = SosTextSecondary,
                                    unselectedTextColor = SosTextSecondary,
                                ),
                            )
                        }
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
                        isDemoMode = isDemoBuild,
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
                                selectableTransport = container.bleTransport,
                            )
                        },
                    )
                    val state by vm.uiState.collectAsStateWithLifecycle()
                    DashboardScreen(
                        uiState = state,
                        onRefreshStatus = { vm.refreshPlatformState() },
                        onActivateGuidedDemo = { vm.activateGuidedDemoDevice() },
                        onOpenDevice = { navigateToTopLevel(SosDestination.DEVICE) },
                        onOpenContacts = { navigateToTopLevel(SosDestination.CONTACTS) },
                        onOpenEmergency = { navigateToTopLevel(SosDestination.EMERGENCY) },
                        onOpenHistory = { navigateToTopLevel(SosDestination.HISTORY) },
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
                                backendContract = container.backendContract,
                            )
                        },
                    )
                    val state by vm.uiState.collectAsStateWithLifecycle()
                    DeviceScreen(
                        uiState = state,
                        missingBluetoothPermissions = container.permissionStatusProvider.missingBleAndNotificationPermissions(),
                        onChooseBondedDevice = vm::chooseBondedDevice,
                        onSetupAndConnectDemo = vm::setupAndConnectSimulatedDevice,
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
                                contactVerificationContract = container.contactVerificationContract,
                            )
                        },
                    )
                    val state by vm.uiState.collectAsStateWithLifecycle()
                    ContactsScreen(
                        uiState = state,
                        onSaveContact = { name, phone, optIn, primary, existingId, email ->
                            vm.saveContact(name, phone, optIn, primary, existingId, email)
                        },
                        onSetPrimary = vm::setPrimary,
                        onRemoveContact = vm::removeContact,
                        onTestMockGateway = vm::testMockGateway,
                        onRequestPhoneVerification = vm::requestEmailVerification,
                        onConfirmPhoneVerification = vm::confirmEmailVerification,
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
                                realLocationProvider = container.phoneLocationProvider,
                                contactRepository = container.contactRepository,
                            )
                        },
                    )
                    val state by vm.uiState.collectAsStateWithLifecycle()
                    EmergencyScreen(
                        uiState = state,
                        missingLocationPermissions = container.permissionStatusProvider.missingLocationPermissions(),
                        onVerifyRealLocation = vm::verifyRealPhoneLocation,
                        onRefreshDiagnostics = vm::refreshDiagnostics,
                        onTrackingLinkCopied = vm::onTrackingLinkCopied,
                        shareMessageProvider = vm::buildEmergencyShareMessage,
                        onTriggerSimulatedBleSos = vm::triggerSimulatedBleSos,
                        onSimulatePhoneLocationSample = vm::simulateDemoPhoneLocationSample,
                        onConfirmClose = vm::confirmAndCloseSession,
                        onOpenPermissions = { navController.navigate(SosDestination.ONBOARDING.route) },
                    )
                }

                composable(SosDestination.HISTORY.route) {
                    val vm: HistoryViewModel = viewModel(
                        factory = viewModelFactory {
                            HistoryViewModel(
                                historyRepository = container.historyRepository,
                                isRealBackendConfigured = container.runtimeConfig.backendConfigured &&
                                    !container.runtimeConfig.isDemoMode,
                            )
                        },
                    )
                    val state by vm.uiState.collectAsStateWithLifecycle()
                    HistoryScreen(
                        uiState = state,
                        isDemoBuild = isDemoBuild,
                    )
                }

                composable(SosDestination.SETTINGS.route) {
                    val vm: SettingsViewModel = viewModel(
                        factory = viewModelFactory {
                            SettingsViewModel(
                                runtimeConfig = container.runtimeConfig,
                                permissionStatusProvider = container.permissionStatusProvider,
                                connectivityStatusProvider = container.connectivityStatusProvider,
                                ownerAuthRepository = container.ownerAuthRepository,
                            )
                        },
                    )
                    val state by vm.uiState.collectAsStateWithLifecycle()
                    SettingsScreen(
                        uiState = state,
                        primaryDevice = primaryDevice,
                        isSimulatorSelected = simulatorActiveForUi,
                        onRefreshDiagnostics = vm::refresh,
                        onOpenDevice = { navigateToTopLevel(SosDestination.DEVICE) },
                        onOpenPermissions = { navController.navigate(SosDestination.ONBOARDING.route) },
                        onOpenLocationVerification = { navigateToTopLevel(SosDestination.EMERGENCY) },
                        onSignInWithEmail = vm::signInWithEmail,
                        onCreateAccountWithEmail = vm::createAccountWithEmail,
                        onSignOutOwner = vm::signOutOwner,
                    )
                }
            }
        }
    }
}
