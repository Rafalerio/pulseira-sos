package br.edu.pulseirasos.android.data.remote

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await

/**
 * Estado autenticado do proprietário no Firebase Auth.
 *
 * Regras de segurança do Pulseira SOS:
 * - Contas anônimas (`isAnonymous`) e Custom Tokens não são aceitos como proprietário.
 * - O modo `demo` nunca inicializa ou autentica contra o Firebase real.
 */
data class OwnerAuthState(
    val isFirebaseConfigured: Boolean = false,
    val isDemoMode: Boolean = false,
    val isSignedIn: Boolean = false,
    val uid: String? = null,
    val email: String? = null,
    val displayName: String? = null,
    val providerId: String? = null,
    val isAnonymous: Boolean = false,
)

interface OwnerAuthRepository {
    fun observeAuthState(): StateFlow<OwnerAuthState>
    fun refreshState()
    suspend fun signInWithEmailAndPassword(email: String, password: String): Result<OwnerAuthState>
    suspend fun createAccountWithEmailAndPassword(email: String, password: String): Result<OwnerAuthState>
    suspend fun signInWithGoogleIdToken(googleIdToken: String): Result<OwnerAuthState>
    fun signOut(): Result<Unit>
}

class FirebaseOwnerAuthRepository(
    private val isDemoMode: Boolean,
    private val authProvider: () -> FirebaseAuth?,
) : OwnerAuthRepository {

    private var listenerAttached: Boolean = false
    private val _authState = MutableStateFlow(readCurrentState())

    private val authStateListener = FirebaseAuth.AuthStateListener {
        _authState.value = readCurrentState()
    }

    init {
        attachListenerIfPossible()
    }

    override fun observeAuthState(): StateFlow<OwnerAuthState> = _authState.asStateFlow()

    override fun refreshState() {
        attachListenerIfPossible()
        _authState.value = readCurrentState()
    }

    override suspend fun signInWithEmailAndPassword(
        email: String,
        password: String,
    ): Result<OwnerAuthState> = runCatching {
        val auth = requireConfiguredAuth()
        val normalizedEmail = email.trim()
        require(normalizedEmail.isNotEmpty() && normalizedEmail.contains("@")) {
            "Informe um e-mail válido para entrar."
        }
        require(password.isNotEmpty()) { "Informe a senha da conta." }

        val authResult = auth.signInWithEmailAndPassword(normalizedEmail, password).await()
        val user = authResult.user ?: auth.currentUser
            ?: throw IllegalStateException("Falha ao carregar sessão autenticada no Firebase.")
        if (user.isAnonymous) {
            auth.signOut()
            throw IllegalStateException("Conta anônima não é permitida para o proprietário.")
        }
        val state = mapUserToState(isFirebaseConfigured = true, user = user)
        _authState.value = state
        state
    }

    override suspend fun createAccountWithEmailAndPassword(
        email: String,
        password: String,
    ): Result<OwnerAuthState> = runCatching {
        val auth = requireConfiguredAuth()
        val normalizedEmail = email.trim()
        require(normalizedEmail.isNotEmpty() && normalizedEmail.contains("@")) {
            "Informe um e-mail válido para criar a conta."
        }
        require(password.length >= 6) {
            "A senha precisa ter pelo menos 6 caracteres."
        }

        val authResult = auth.createUserWithEmailAndPassword(normalizedEmail, password).await()
        val user = authResult.user ?: auth.currentUser
            ?: throw IllegalStateException("Falha ao criar conta do proprietário no Firebase.")
        val state = mapUserToState(isFirebaseConfigured = true, user = user)
        _authState.value = state
        state
    }

    /**
     * Compatível com Google Sign-In via Credential Manager / Google ID Token.
     * Requer habilitar o provedor Google no Firebase Console e cadastrar SHA-1/SHA-256 do app Android.
     */
    override suspend fun signInWithGoogleIdToken(
        googleIdToken: String,
    ): Result<OwnerAuthState> = runCatching {
        val auth = requireConfiguredAuth()
        val trimmedToken = googleIdToken.trim()
        require(trimmedToken.isNotEmpty()) {
            "Token de ID Google ausente para autenticação."
        }

        val credential = GoogleAuthProvider.getCredential(trimmedToken, null)
        val authResult = auth.signInWithCredential(credential).await()
        val user = authResult.user ?: auth.currentUser
            ?: throw IllegalStateException("Falha ao concluir autenticação Google no Firebase.")
        if (user.isAnonymous) {
            auth.signOut()
            throw IllegalStateException("Conta anônima não é permitida para o proprietário.")
        }
        val state = mapUserToState(isFirebaseConfigured = true, user = user)
        _authState.value = state
        state
    }

    override fun signOut(): Result<Unit> = runCatching {
        if (isDemoMode) return@runCatching
        val auth = authProvider() ?: return@runCatching
        auth.signOut()
        _authState.value = readCurrentState()
    }

    private fun requireConfiguredAuth(): FirebaseAuth {
        if (isDemoMode) {
            throw IllegalStateException("Modo Demo é local e não autentica no Firebase real.")
        }
        attachListenerIfPossible()
        return authProvider()
            ?: throw IllegalStateException(
                "Firebase não configurado neste build. Adicione android/app/google-services.json ou configure android/local.properties.",
            )
    }

    private fun attachListenerIfPossible() {
        if (isDemoMode || listenerAttached) return
        val auth = runCatching { authProvider() }.getOrNull() ?: return
        runCatching {
            auth.addAuthStateListener(authStateListener)
            listenerAttached = true
        }
    }

    private fun readCurrentState(): OwnerAuthState {
        if (isDemoMode) {
            return OwnerAuthState(isFirebaseConfigured = false, isDemoMode = true)
        }
        val auth = runCatching { authProvider() }.getOrNull()
            ?: return OwnerAuthState(isFirebaseConfigured = false, isDemoMode = false)
        return mapUserToState(isFirebaseConfigured = true, user = auth.currentUser)
    }

    private fun mapUserToState(
        isFirebaseConfigured: Boolean,
        user: FirebaseUser?,
    ): OwnerAuthState {
        if (user == null) {
            return OwnerAuthState(
                isFirebaseConfigured = isFirebaseConfigured,
                isDemoMode = isDemoMode,
                isSignedIn = false,
            )
        }
        val anonymous = user.isAnonymous
        val primaryProvider = user.providerData
            .firstOrNull { it.providerId != "firebase" }
            ?.providerId
            ?: user.providerId
        return OwnerAuthState(
            isFirebaseConfigured = isFirebaseConfigured,
            isDemoMode = isDemoMode,
            isSignedIn = !anonymous,
            uid = user.uid,
            email = user.email,
            displayName = user.displayName,
            providerId = primaryProvider,
            isAnonymous = anonymous,
        )
    }
}
