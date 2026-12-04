package br.edu.pulseirasos.android.data.remote

import br.edu.pulseirasos.android.platform.AppRuntimeConfig
import br.edu.pulseirasos.android.platform.ConnectivityStatusProvider
import br.edu.pulseirasos.android.platform.PermissionStatusProvider
import br.edu.pulseirasos.android.platform.bluetooth.ClassicSppConfig
import br.edu.pulseirasos.android.presentation.viewmodel.SettingsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OwnerAuthAndFirebaseConfigTest {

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
    fun `FirebaseOwnerAuthRepository stays isolated in demo mode and rejects auth calls`() = runTest {
        val repo = FirebaseOwnerAuthRepository(
            isDemoMode = true,
            authProvider = { null },
        )

        val state = repo.observeAuthState().value
        assertTrue(state.isDemoMode)
        assertFalse(state.isFirebaseConfigured)
        assertFalse(state.isSignedIn)

        val signInRes = repo.signInWithEmailAndPassword("owner@example.test", "123456")
        assertTrue(signInRes.isFailure)
        assertTrue(signInRes.exceptionOrNull()?.message?.contains("Modo Demo") == true)

        val googleRes = repo.signInWithGoogleIdToken("fake-google-id-token")
        assertTrue(googleRes.isFailure)
    }

    @Test
    fun `FirebaseOwnerAuthRepository reports unconfigured state safely when FirebaseAuth is null`() = runTest {
        val repo = FirebaseOwnerAuthRepository(
            isDemoMode = false,
            authProvider = { null },
        )

        val state = repo.observeAuthState().value
        assertFalse(state.isDemoMode)
        assertFalse(state.isFirebaseConfigured)
        assertFalse(state.isSignedIn)

        val createRes = repo.createAccountWithEmailAndPassword("owner@example.test", "123456")
        assertTrue(createRes.isFailure)
        assertTrue(createRes.exceptionOrNull()?.message?.contains("google-services.json") == true)
    }

    @Test
    fun `SettingsViewModel reflects sign-in, create account, errors and sign-out via OwnerAuthRepository`() = runTest {
        val fakeRepo = FakeOwnerAuthRepository()
        val runtimeConfig = AppRuntimeConfig(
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
            firebaseProjectId = "pulseira-sos",
        )
        val viewModel = SettingsViewModel(
            runtimeConfig = runtimeConfig,
            permissionStatusProvider = PermissionStatusProvider(isPermissionGranted = { true }, sdkIntProvider = { 35 }),
            connectivityStatusProvider = ConnectivityStatusProvider(
                probeBluetoothAdapterPresent = { true },
                probeBluetoothEnabled = { true },
                probeInternetAvailable = { true },
                probeLocationServicesEnabled = { true },
            ),
            ownerAuthRepository = fakeRepo,
        )

        assertTrue(viewModel.uiState.value.authState.isFirebaseConfigured)
        assertFalse(viewModel.uiState.value.authState.isSignedIn)
        assertEquals("pulseira-sos", viewModel.uiState.value.runtimeConfig.firebaseProjectId)
        assertFalse(viewModel.uiState.value.runtimeConfig.backendConfigured)

        viewModel.signInWithEmail("invalido", "123")
        assertTrue(viewModel.uiState.value.authFeedbackIsError)
        assertFalse(viewModel.uiState.value.authState.isSignedIn)

        viewModel.signInWithEmail("maria@example.test", "senha-segura")
        assertFalse(viewModel.uiState.value.authFeedbackIsError)
        assertTrue(viewModel.uiState.value.authState.isSignedIn)
        assertEquals("maria@example.test", viewModel.uiState.value.authState.email)

        viewModel.signOutOwner()
        assertFalse(viewModel.uiState.value.authState.isSignedIn)
        assertNull(viewModel.uiState.value.authState.email)

        viewModel.createAccountWithEmail("novo@example.test", "senha-forte")
        assertTrue(viewModel.uiState.value.authState.isSignedIn)
        assertEquals("novo@example.test", viewModel.uiState.value.authState.email)
    }

    private class FakeOwnerAuthRepository : OwnerAuthRepository {
        private val state = MutableStateFlow(
            OwnerAuthState(
                isFirebaseConfigured = true,
                isDemoMode = false,
                isSignedIn = false,
            ),
        )

        override fun observeAuthState(): StateFlow<OwnerAuthState> = state.asStateFlow()

        override fun refreshState() = Unit

        override suspend fun signInWithEmailAndPassword(
            email: String,
            password: String,
        ): Result<OwnerAuthState> {
            if (!email.contains("@") || password.length < 6) {
                return Result.failure(IllegalArgumentException("Credenciais inválidas."))
            }
            val next = OwnerAuthState(
                isFirebaseConfigured = true,
                isDemoMode = false,
                isSignedIn = true,
                uid = "uid-owner-1",
                email = email.trim(),
                providerId = "password",
            )
            state.value = next
            return Result.success(next)
        }

        override suspend fun createAccountWithEmailAndPassword(
            email: String,
            password: String,
        ): Result<OwnerAuthState> = signInWithEmailAndPassword(email, password)

        override suspend fun signInWithGoogleIdToken(
            googleIdToken: String,
        ): Result<OwnerAuthState> {
            if (googleIdToken.isBlank()) {
                return Result.failure(IllegalArgumentException("Token vazio"))
            }
            val next = OwnerAuthState(
                isFirebaseConfigured = true,
                isDemoMode = false,
                isSignedIn = true,
                uid = "uid-google-1",
                email = "google-owner@example.test",
                providerId = "google.com",
            )
            state.value = next
            return Result.success(next)
        }

        override fun signOut(): Result<Unit> {
            state.value = OwnerAuthState(
                isFirebaseConfigured = true,
                isDemoMode = false,
                isSignedIn = false,
            )
            return Result.success(Unit)
        }
    }
}
