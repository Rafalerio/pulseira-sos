package br.edu.pulseirasos.android.data.remote

import android.content.Context
import br.edu.pulseirasos.android.core.security.SosPrivateAccessTokenGenerator
import br.edu.pulseirasos.android.domain.model.AlertDeliveryState
import br.edu.pulseirasos.android.domain.model.CoordinateRetentionPolicy
import br.edu.pulseirasos.android.domain.model.EmergencySession
import br.edu.pulseirasos.android.domain.model.LocationValidationResult
import br.edu.pulseirasos.android.domain.model.PhoneLocationSample
import br.edu.pulseirasos.android.domain.model.PhoneLocationState
import br.edu.pulseirasos.android.domain.repository.AlertGatewayMode
import br.edu.pulseirasos.android.domain.repository.BackendCreateSessionRequest
import br.edu.pulseirasos.android.domain.repository.BackendCreateSessionResponse
import br.edu.pulseirasos.android.domain.repository.EmergencyBackendContract
import br.edu.pulseirasos.android.platform.AppRuntimeConfig
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.FirebaseDatabase
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class LocationPublishThrottleConfig(
    val minPublishIntervalMs: Long = 3_000L,
    val forceHeartbeatIntervalMs: Long = 10_000L,
    val minDisplacementMeters: Double = 3.0,
)

data class RemoteSessionAuthMeta(
    val ownerId: String,
    val emergencyId: String,
    val deviceId: String,
    val eventId: String,
    val createdAtEpochMs: Long,
) {
    fun toMap(): Map<String, Any> = mapOf(
        "ownerId" to ownerId,
        "emergencyId" to emergencyId,
        "deviceId" to deviceId,
        "eventId" to eventId,
        "createdAt" to createdAtEpochMs,
    )
}

data class RemoteSessionPayload(
    val emergencyId: String,
    val deviceId: String,
    val deviceName: String?,
    val eventId: String,
    val status: String,
    val phoneLocationState: String,
    val batteryPercentage: Int?,
    val startedAtEpochMs: Long,
    val expiresAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val revoked: Boolean,
) {
    fun toMap(): Map<String, Any> = buildMap {
        put("emergencyId", emergencyId)
        put("deviceId", deviceId)
        deviceName?.trim()?.takeIf { it.isNotEmpty() }?.take(80)?.let { put("deviceName", it) }
        put("eventId", eventId)
        put("status", status)
        put("phoneLocationState", phoneLocationState)
        batteryPercentage?.takeIf { it in 0..100 }?.let { put("batteryPercentage", it) }
        put("startedAt", startedAtEpochMs)
        put("expiresAt", expiresAtEpochMs)
        put("updatedAt", updatedAtEpochMs)
        put("revoked", revoked)
    }
}

data class RemoteLocationSamplePayload(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Double?,
    val capturedAtEpochMs: Long,
    val receivedAtEpochMs: Long,
    val provider: String?,
    val isMock: Boolean,
    val origin: String,
    val sequence: Long,
    val sessionEventId: String,
    val deviceId: String,
) {
    fun toMap(): Map<String, Any> = buildMap {
        put("latitude", latitude)
        put("longitude", longitude)
        accuracyMeters?.let { put("accuracyMeters", it) }
        put("capturedAt", capturedAtEpochMs)
        put("receivedAt", receivedAtEpochMs)
        provider?.let { put("provider", it) }
        put("isMock", isMock)
        put("origin", origin)
        put("sequence", sequence)
        put("sessionEventId", sessionEventId)
        put("deviceId", deviceId)
    }
}

interface FirebaseRealtimeSessionClient {
    val isConfigured: Boolean
    suspend fun ensureAuthenticatedOwnerUid(): Result<String>
    suspend fun createSessionRecord(
        accessToken: String,
        authMeta: RemoteSessionAuthMeta,
        session: RemoteSessionPayload,
    ): Result<Unit>

    suspend fun publishSampleAtomic(
        accessToken: String,
        sample: RemoteLocationSamplePayload,
        updatedAtEpochMs: Long,
        batteryPercentage: Int?,
    ): Result<Unit>

    suspend fun updateSessionStatus(
        accessToken: String,
        fields: Map<String, Any>,
    ): Result<Unit>
}

object UnconfiguredFirebaseRealtimeSessionClient : FirebaseRealtimeSessionClient {
    override val isConfigured: Boolean = false

    override suspend fun ensureAuthenticatedOwnerUid(): Result<String> =
        Result.failure(IllegalStateException("Firebase não configurado neste build"))

    override suspend fun createSessionRecord(
        accessToken: String,
        authMeta: RemoteSessionAuthMeta,
        session: RemoteSessionPayload,
    ): Result<Unit> = Result.failure(IllegalStateException("Firebase não configurado neste build"))

    override suspend fun publishSampleAtomic(
        accessToken: String,
        sample: RemoteLocationSamplePayload,
        updatedAtEpochMs: Long,
        batteryPercentage: Int?,
    ): Result<Unit> = Result.failure(IllegalStateException("Firebase não configurado neste build"))

    override suspend fun updateSessionStatus(
        accessToken: String,
        fields: Map<String, Any>,
    ): Result<Unit> = Result.failure(IllegalStateException("Firebase não configurado neste build"))
}

/**
 * Cliente Android real para Firebase Authentication + Firebase Realtime Database
 * (`/privateSessions/{accessToken}`), compatível com Firebase Spark e Firebase Emulator Suite.
 *
 * Nunca inventa chaves: utiliza `google-services.json` quando presente ou propriedades explícitas
 * de ambiente (`pulseiraSos.firebase.*`). Caso ausentes, reporta `isConfigured = false` sem falhar.
 */
class AndroidFirebaseRealtimeSessionClient(
    context: Context,
    private val runtimeConfig: AppRuntimeConfig,
) : FirebaseRealtimeSessionClient {

    private val appContext: Context = context.applicationContext
    private var emulatorConfigured: Boolean = false

    private val resolvedFirebaseApp: FirebaseApp? by lazy {
        if (runtimeConfig.isDemoMode) return@lazy null
        runCatching {
            val existing = FirebaseApp.getApps(appContext)
            if (existing.isNotEmpty()) {
                return@runCatching FirebaseApp.getInstance()
            }

            val emulatorHost = runtimeConfig.firebaseEmulatorHost.trim()
            val explicitProjectId = runtimeConfig.firebaseProjectId.trim()
            val explicitAppId = runtimeConfig.firebaseAppId.trim()
            val explicitApiKey = runtimeConfig.firebaseApiKey.trim()
            val explicitDbUrl = runtimeConfig.firebaseDatabaseUrl.trim()

            when {
                explicitProjectId.isNotEmpty() && explicitAppId.isNotEmpty() && explicitApiKey.isNotEmpty() -> {
                    val optionsBuilder = FirebaseOptions.Builder()
                        .setProjectId(explicitProjectId)
                        .setApplicationId(explicitAppId)
                        .setApiKey(explicitApiKey)
                    if (explicitDbUrl.isNotEmpty()) {
                        optionsBuilder.setDatabaseUrl(explicitDbUrl)
                    }
                    FirebaseApp.initializeApp(appContext, optionsBuilder.build(), CUSTOM_APP_NAME)
                }

                emulatorHost.isNotEmpty() -> {
                    val emuProject = explicitProjectId.ifEmpty { "demo-pulseira-sos" }
                    val emuDbUrl = explicitDbUrl.ifEmpty {
                        "http://$emulatorHost:9000?ns=$emuProject"
                    }
                    val options = FirebaseOptions.Builder()
                        .setProjectId(emuProject)
                        .setApplicationId("1:000000000000:android:emulator000000")
                        .setApiKey("emulator-only-local-key")
                        .setDatabaseUrl(emuDbUrl)
                        .build()
                    FirebaseApp.initializeApp(appContext, options, EMULATOR_APP_NAME)
                }

                else -> null
            }
        }.getOrNull()
    }

    private val firebaseAuth: FirebaseAuth? by lazy {
        val app = resolvedFirebaseApp ?: return@lazy null
        runCatching {
            FirebaseAuth.getInstance(app).also { auth ->
                val host = runtimeConfig.firebaseEmulatorHost.trim()
                if (host.isNotEmpty() && !emulatorConfigured) {
                    runCatching { auth.useEmulator(host, 9099) }
                }
            }
        }.getOrNull()
    }

    private val firebaseDatabase: FirebaseDatabase? by lazy {
        val app = resolvedFirebaseApp ?: return@lazy null
        runCatching {
            val customUrl = runtimeConfig.firebaseDatabaseUrl.trim()
            val db = if (customUrl.isNotEmpty()) {
                FirebaseDatabase.getInstance(app, customUrl)
            } else {
                FirebaseDatabase.getInstance(app)
            }
            val host = runtimeConfig.firebaseEmulatorHost.trim()
            if (host.isNotEmpty() && !emulatorConfigured) {
                runCatching { db.useEmulator(host, 9000) }
                emulatorConfigured = true
            }
            db
        }.getOrNull()
    }

    override val isConfigured: Boolean
        get() = !runtimeConfig.isDemoMode && resolvedFirebaseApp != null && firebaseAuth != null && firebaseDatabase != null

    override suspend fun ensureAuthenticatedOwnerUid(): Result<String> = runCatching {
        val auth = firebaseAuth ?: throw IllegalStateException("FirebaseAuth não inicializado")
        auth.currentUser?.uid?.takeIf { it.isNotBlank() }?.let { return@runCatching it }
        val signInResult = auth.signInAnonymously().await()
        signInResult.user?.uid?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Não foi possível autenticar sessão do proprietário no Firebase")
    }

    override suspend fun createSessionRecord(
        accessToken: String,
        authMeta: RemoteSessionAuthMeta,
        session: RemoteSessionPayload,
    ): Result<Unit> = runCatching {
        val db = firebaseDatabase ?: throw IllegalStateException("FirebaseDatabase não inicializado")
        val rootRef = db.getReference("privateSessions").child(accessToken)
        rootRef.child("authMeta").setValue(authMeta.toMap()).await()
        rootRef.child("session").setValue(session.toMap()).await()
    }

    override suspend fun publishSampleAtomic(
        accessToken: String,
        sample: RemoteLocationSamplePayload,
        updatedAtEpochMs: Long,
        batteryPercentage: Int?,
    ): Result<Unit> = runCatching {
        val db = firebaseDatabase ?: throw IllegalStateException("FirebaseDatabase não inicializado")
        val rootRef = db.getReference("privateSessions").child(accessToken)
        val sampleMap = sample.toMap()
        val updates = buildMap<String, Any> {
            put("current", sampleMap)
            put("samples/${sample.sequence}", sampleMap)
            put("session/phoneLocationState", "VALID")
            put("session/updatedAt", updatedAtEpochMs)
            batteryPercentage?.takeIf { it in 0..100 }?.let { put("session/batteryPercentage", it) }
        }
        rootRef.updateChildren(updates).await()
    }

    override suspend fun updateSessionStatus(
        accessToken: String,
        fields: Map<String, Any>,
    ): Result<Unit> = runCatching {
        val db = firebaseDatabase ?: throw IllegalStateException("FirebaseDatabase não inicializado")
        db.getReference("privateSessions")
            .child(accessToken)
            .child("session")
            .updateChildren(fields)
            .await()
    }

    companion object {
        private const val CUSTOM_APP_NAME = "pulseira-sos-explicit"
        private const val EMULATOR_APP_NAME = "pulseira-sos-emulator"
    }
}

/**
 * Repositório de integração com o Firebase Realtime Database para sessões SOS reais,
 * mantendo isolamento absoluto do modo `DEMO / MOCK` (`Docs/Pulseira_SOS_Backend_Firebase_Etapa01.md`).
 *
 * Funcionalidades:
 * - Geração e recuperação idempotente de token privado CSPRNG (256 bits, URL-safe) vinculado a
 *   `(emergencyId, deviceId)`.
 * - Construção de link privado `<portalBaseUrl>/#token=<accessToken>` sem expor o segredo em query/logs.
 * - Envio contínuo resiliente de `PhoneLocationSample` (`origin = "PHONE"`, `isMock = false`) com
 *   throttling configurável para economia de bateria/rede.
 * - Bootstrap automático da sessão remota caso o SOS tenha iniciado sem internet e reconectado depois.
 * - Encerramento/cancelamento limpo com revogação imediata (`status = "CLOSED"`, `revoked = true`,
 *   `endedAt` e `coordinateRetentionUntil = endedAt + 96h`).
 */
class FirebaseEmergencyBackendRepository(
    private val isDemoMode: Boolean,
    private val portalBaseUrl: String = DEFAULT_PORTAL_BASE_URL,
    private val remoteClient: FirebaseRealtimeSessionClient = UnconfiguredFirebaseRealtimeSessionClient,
    private val tokenGenerator: SosPrivateAccessTokenGenerator = SosPrivateAccessTokenGenerator(),
    private val throttleConfig: LocationPublishThrottleConfig = LocationPublishThrottleConfig(),
    private val clock: () -> Instant = { Instant.now() },
) : EmergencyBackendContract {

    private data class ActiveSessionBinding(
        val emergencyId: String,
        val accessToken: String,
        val trackingUrl: String,
        val deviceId: String,
        val deviceName: String?,
        val eventId: String,
        val startedAtMs: Long,
        val expiresAtMs: Long,
        var batteryPercentage: Int?,
        var remoteInitialized: Boolean = false,
        var restoredFromPersistence: Boolean = false,
        var closed: Boolean = false,
        var lastSessionUpdatedAtMs: Long = startedAtMs,
        var lastPublishedSample: PhoneLocationSample? = null,
    )

    private val mutex = Mutex()
    private val bindingsByEmergencyId = ConcurrentHashMap<String, ActiveSessionBinding>()
    private val bindingsByEventId = ConcurrentHashMap<String, ActiveSessionBinding>()

    override val isRealBackendConfigured: Boolean
        get() = !isDemoMode && remoteClient.isConfigured

    override val gatewayMode: AlertGatewayMode
        get() = when {
            isDemoMode -> AlertGatewayMode.DEMO_MOCK
            remoteClient.isConfigured -> AlertGatewayMode.FIREBASE_REALTIME
            else -> AlertGatewayMode.UNCONFIGURED
        }

    override fun prepareLocalSessionTrackingUrl(
        eventId: String,
        deviceId: String,
        deviceName: String?,
        batteryPercentage: Int?,
    ): String? {
        if (isDemoMode || eventId.isBlank() || deviceId.isBlank()) return null
        val normalizedPortal = normalizedPortalUrlOrNull() ?: return null
        val binding = getOrCreateBinding(
            emergencyId = "local-session-$eventId",
            eventId = eventId,
            deviceId = deviceId,
            deviceName = deviceName,
            batteryPercentage = batteryPercentage,
            existingTrackingUrl = null,
            normalizedPortalUrl = normalizedPortal,
        )
        return binding.trackingUrl
    }

    override fun restoreActiveSessionContext(
        session: EmergencySession,
        deviceId: String,
        deviceName: String?,
        batteryPercentage: Int?,
    ) {
        if (isDemoMode || session.isSimulatedDemo) return
        val extractedToken = SosPrivateAccessTokenGenerator.extractTokenFromTrackingUrl(session.trackingUrl)
        val normalizedPortal = normalizedPortalUrlOrNull()
        val token = extractedToken ?: if (normalizedPortal != null) tokenGenerator.generateToken() else return
        val url = session.trackingUrl?.takeIf { extractedToken != null }
            ?: normalizedPortal?.let { tokenGenerator.buildPrivateTrackingUrl(it, token) }
            ?: return

        val startedMs = session.startedAt.toEpochMilli()
        val expiresMs = session.expiresAt?.toEpochMilli() ?: (startedMs + SESSION_DURATION_MS)
        val binding = ActiveSessionBinding(
            emergencyId = session.emergencyId,
            accessToken = token,
            trackingUrl = url,
            deviceId = deviceId.ifBlank { "PULSEIRA-ASSOCIADA" },
            deviceName = deviceName,
            eventId = session.eventId,
            startedAtMs = startedMs,
            expiresAtMs = expiresMs,
            batteryPercentage = batteryPercentage,
            remoteInitialized = false,
            restoredFromPersistence = true,
            closed = false,
            lastSessionUpdatedAtMs = maxOf(startedMs, clock().toEpochMilli()),
        )
        registerBinding(binding)
    }

    override suspend fun createEmergency(
        request: BackendCreateSessionRequest,
    ): Result<BackendCreateSessionResponse> {
        if (isDemoMode) {
            return Result.success(
                BackendCreateSessionResponse(
                    emergencyId = "demo-session-${request.eventId}",
                    trackingUrl = "https://demo.local.invalid/#token=demo-${request.eventId}",
                    alertState = AlertDeliveryState.ALERT_PENDING,
                    isSimulatedDemo = true,
                ),
            )
        }

        val normalizedPortal = normalizedPortalUrlOrNull()
            ?: return Result.failure(IllegalStateException("URL base do portal web não configurada"))

        val emergencyId = "sos-${request.eventId}"
        val binding = mutex.withLock {
            getOrCreateBinding(
                emergencyId = emergencyId,
                eventId = request.eventId,
                deviceId = request.deviceId,
                deviceName = request.deviceName,
                batteryPercentage = request.batteryPercentage,
                existingTrackingUrl = request.existingTrackingUrl,
                normalizedPortalUrl = normalizedPortal,
            )
        }

        if (!remoteClient.isConfigured) {
            return Result.failure(
                IllegalStateException(
                    "Firebase ainda não configurado localmente (adicione google-services.json); evento e link retidos localmente",
                ),
            )
        }

        val initRes = mutex.withLock {
            ensureRemoteSessionInitializedLocked(binding)
        }
        if (initRes.isFailure) {
            return Result.failure(
                initRes.exceptionOrNull()
                    ?: IllegalStateException("Falha ao registrar sessão SOS no Firebase"),
            )
        }

        return Result.success(
            BackendCreateSessionResponse(
                emergencyId = binding.emergencyId,
                trackingUrl = binding.trackingUrl,
                alertState = AlertDeliveryState.ALERT_PENDING,
                isSimulatedDemo = false,
            ),
        )
    }

    override suspend fun publishLocation(
        emergencyId: String,
        sample: PhoneLocationSample,
    ): Result<Unit> {
        if (isDemoMode) {
            return Result.success(Unit)
        }
        if (sample.isMock) {
            return Result.failure(
                SecurityException("Amostra simulada (isMock=true) bloqueada no envio real ao Firebase"),
            )
        }
        val validation = sample.validate(allowMockInDemo = false)
        if (validation is LocationValidationResult.Invalid) {
            return Result.failure(IllegalArgumentException(validation.reason))
        }

        val binding = resolveBinding(emergencyId, sample.sessionEventId)
            ?: return Result.failure(IllegalStateException("Sessão SOS não encontrada para envio de localização"))

        if (binding.closed) {
            return Result.failure(IllegalStateException("Sessão SOS já encerrada; envio de coordenada bloqueado"))
        }
        if (!remoteClient.isConfigured) {
            return Result.failure(
                IllegalStateException("Firebase não configurado localmente; coordenada mantida na outbox local"),
            )
        }

        return mutex.withLock {
            if (binding.closed) {
                return@withLock Result.failure(IllegalStateException("Sessão SOS encerrada"))
            }
            val initRes = ensureRemoteSessionInitializedLocked(binding)
            if (initRes.isFailure) {
                return@withLock initRes
            }

            if (shouldThrottleSample(binding.lastPublishedSample, sample)) {
                return@withLock Result.success(Unit)
            }

            val updatedAtMs = maxOf(sample.receivedAt.toEpochMilli(), binding.lastSessionUpdatedAtMs)
            val cleanProvider = sample.provider?.trim()?.takeIf {
                it.isNotEmpty() &&
                    it.length <= 64 &&
                    it != "DEMO_MOCK_PHONE" &&
                    !it.equals("mock", ignoreCase = true) &&
                    !it.equals("demo", ignoreCase = true)
            }
            val cleanAccuracy = sample.accuracyMeters
                ?.takeIf { it.isFinite() && it > 0f && it <= 50_000f }
                ?.toDouble()

            val payload = RemoteLocationSamplePayload(
                latitude = sample.latitude,
                longitude = sample.longitude,
                accuracyMeters = cleanAccuracy,
                capturedAtEpochMs = sample.capturedAt.toEpochMilli(),
                receivedAtEpochMs = sample.receivedAt.toEpochMilli(),
                provider = cleanProvider,
                isMock = false,
                origin = "PHONE",
                sequence = sample.sequence,
                sessionEventId = binding.eventId,
                deviceId = binding.deviceId,
            )

            val publishRes = remoteClient.publishSampleAtomic(
                accessToken = binding.accessToken,
                sample = payload,
                updatedAtEpochMs = updatedAtMs,
                batteryPercentage = binding.batteryPercentage,
            )
            if (publishRes.isSuccess) {
                binding.lastPublishedSample = sample
                binding.lastSessionUpdatedAtMs = updatedAtMs
            }
            publishRes
        }
    }

    override suspend fun syncSessionLocationState(
        emergencyId: String,
        locationState: PhoneLocationState,
        batteryPercentage: Int?,
    ): Result<Unit> {
        if (isDemoMode || !remoteClient.isConfigured) return Result.success(Unit)
        val binding = resolveBinding(emergencyId, null) ?: return Result.success(Unit)
        if (binding.closed) return Result.success(Unit)

        return mutex.withLock {
            if (binding.closed) return@withLock Result.success(Unit)
            if (batteryPercentage != null && batteryPercentage in 0..100) {
                binding.batteryPercentage = batteryPercentage
            }
            if (!binding.remoteInitialized) {
                val initRes = ensureRemoteSessionInitializedLocked(binding)
                if (initRes.isFailure) return@withLock initRes
            }
            val nextUpdatedAt = maxOf(clock().toEpochMilli(), binding.lastSessionUpdatedAtMs)
            val mappedState = when (locationState) {
                PhoneLocationState.UNKNOWN -> "WAITING_PROVIDER"
                else -> locationState.name
            }
            val fields = buildMap<String, Any> {
                put("phoneLocationState", mappedState)
                put("updatedAt", nextUpdatedAt)
                binding.batteryPercentage?.takeIf { it in 0..100 }?.let { put("batteryPercentage", it) }
            }
            val res = remoteClient.updateSessionStatus(binding.accessToken, fields)
            if (res.isSuccess) {
                binding.lastSessionUpdatedAtMs = nextUpdatedAt
            }
            res
        }
    }

    override suspend fun requestCloseEmergency(emergencyId: String): Result<Unit> =
        finalizeRemoteSession(emergencyId = emergencyId, terminalStatus = "CLOSED")

    override suspend fun notifySessionExpired(emergencyId: String): Result<Unit> =
        finalizeRemoteSession(emergencyId = emergencyId, terminalStatus = "EXPIRED")

    private suspend fun finalizeRemoteSession(
        emergencyId: String,
        terminalStatus: String,
    ): Result<Unit> {
        if (isDemoMode) return Result.success(Unit)
        val binding = resolveBinding(emergencyId, null)
            ?: return if (remoteClient.isConfigured) {
                Result.success(Unit)
            } else {
                Result.failure(IllegalStateException("Firebase não configurado localmente"))
            }

        return mutex.withLock {
            binding.closed = true
            if (!remoteClient.isConfigured) {
                return@withLock Result.failure(
                    IllegalStateException("Firebase não configurado localmente; encerramento registrado no aparelho"),
                )
            }
            if (!binding.remoteInitialized && !binding.restoredFromPersistence) {
                return@withLock Result.success(Unit)
            }

            val authRes = remoteClient.ensureAuthenticatedOwnerUid()
            if (authRes.isFailure) return@withLock Result.failure(authRes.exceptionOrNull()!!)

            val nowMs = clock().toEpochMilli()
            val endedAtMs = if (terminalStatus == "EXPIRED") {
                minOf(binding.expiresAtMs, nowMs)
            } else {
                maxOf(nowMs, binding.startedAtMs)
            }
            val retentionUntilMs = endedAtMs + CoordinateRetentionPolicy.FIXED_RETENTION_MS
            val updatedAtMs = maxOf(endedAtMs, binding.lastSessionUpdatedAtMs)

            val closeFields = mapOf<String, Any>(
                "status" to terminalStatus,
                "phoneLocationState" to "INACTIVE_OUTSIDE_SOS",
                "revoked" to true,
                "endedAt" to endedAtMs,
                "coordinateRetentionUntil" to retentionUntilMs,
                "updatedAt" to updatedAtMs,
            )
            remoteClient.updateSessionStatus(binding.accessToken, closeFields)
        }
    }

    private suspend fun ensureRemoteSessionInitializedLocked(binding: ActiveSessionBinding): Result<Unit> {
        if (binding.remoteInitialized) return Result.success(Unit)

        val ownerUid = remoteClient.ensureAuthenticatedOwnerUid().getOrElse {
            return Result.failure(it)
        }
        val nowMs = clock().toEpochMilli()
        val effectiveStartedMs = binding.startedAtMs
        val effectiveExpiresMs = maxOf(binding.expiresAtMs, nowMs + MIN_REMAINING_VALIDITY_MS)
            .coerceAtMost(effectiveStartedMs + SESSION_DURATION_MS)
        val initialUpdatedAt = maxOf(effectiveStartedMs, nowMs)

        val createRes = remoteClient.createSessionRecord(
            accessToken = binding.accessToken,
            authMeta = RemoteSessionAuthMeta(
                ownerId = ownerUid,
                emergencyId = binding.emergencyId,
                deviceId = binding.deviceId,
                eventId = binding.eventId,
                createdAtEpochMs = nowMs,
            ),
            session = RemoteSessionPayload(
                emergencyId = binding.emergencyId,
                deviceId = binding.deviceId,
                deviceName = binding.deviceName,
                eventId = binding.eventId,
                status = "ACTIVE",
                phoneLocationState = "WAITING_PROVIDER",
                batteryPercentage = binding.batteryPercentage,
                startedAtEpochMs = effectiveStartedMs,
                expiresAtEpochMs = effectiveExpiresMs,
                updatedAtEpochMs = initialUpdatedAt,
                revoked = false,
            ),
        )

        if (createRes.isSuccess) {
            binding.remoteInitialized = true
            binding.lastSessionUpdatedAtMs = initialUpdatedAt
            return Result.success(Unit)
        }

        // Caso a sessão tenha sido restaurada após recriação de processo e já exista no RTDB para este ownerUid
        if (binding.restoredFromPersistence) {
            val probeUpdate = remoteClient.updateSessionStatus(
                accessToken = binding.accessToken,
                fields = mapOf("updatedAt" to initialUpdatedAt),
            )
            if (probeUpdate.isSuccess) {
                binding.remoteInitialized = true
                binding.lastSessionUpdatedAtMs = initialUpdatedAt
                return Result.success(Unit)
            }
        }

        return createRes
    }

    private fun getOrCreateBinding(
        emergencyId: String,
        eventId: String,
        deviceId: String,
        deviceName: String?,
        batteryPercentage: Int?,
        existingTrackingUrl: String?,
        normalizedPortalUrl: String,
    ): ActiveSessionBinding {
        val existing = bindingsByEventId[eventId] ?: bindingsByEmergencyId[emergencyId]
        if (existing != null) {
            if (batteryPercentage != null && batteryPercentage in 0..100) {
                existing.batteryPercentage = batteryPercentage
            }
            if (existing.emergencyId != emergencyId && !emergencyId.startsWith("local-session-")) {
                val promoted = existing.copy(emergencyId = emergencyId)
                registerBinding(promoted)
                return promoted
            }
            registerBinding(existing)
            return existing
        }

        val extractedToken = SosPrivateAccessTokenGenerator.extractTokenFromTrackingUrl(existingTrackingUrl)
        val token = extractedToken ?: tokenGenerator.generateToken()
        val trackingUrl = existingTrackingUrl?.takeIf { extractedToken != null }
            ?: tokenGenerator.buildPrivateTrackingUrl(normalizedPortalUrl, token)

        val nowMs = clock().toEpochMilli()
        val created = ActiveSessionBinding(
            emergencyId = emergencyId,
            accessToken = token,
            trackingUrl = trackingUrl,
            deviceId = deviceId,
            deviceName = deviceName,
            eventId = eventId,
            startedAtMs = nowMs,
            expiresAtMs = nowMs + SESSION_DURATION_MS,
            batteryPercentage = batteryPercentage,
        )
        registerBinding(created)
        return created
    }

    private fun registerBinding(binding: ActiveSessionBinding) {
        bindingsByEmergencyId[binding.emergencyId] = binding
        bindingsByEmergencyId["local-session-${binding.eventId}"] = binding
        bindingsByEmergencyId["sos-${binding.eventId}"] = binding
        bindingsByEventId[binding.eventId] = binding
    }

    private fun resolveBinding(emergencyId: String, eventId: String?): ActiveSessionBinding? {
        bindingsByEmergencyId[emergencyId]?.let { return it }
        if (!eventId.isNullOrBlank()) {
            bindingsByEventId[eventId]?.let { return it }
        }
        val inferredEventId = emergencyId
            .removePrefix("local-session-")
            .removePrefix("sos-")
        return bindingsByEventId[inferredEventId]
    }

    private fun shouldThrottleSample(
        previous: PhoneLocationSample?,
        candidate: PhoneLocationSample,
    ): Boolean {
        if (previous == null) return false
        val elapsedMs = candidate.receivedAt.toEpochMilli() - previous.receivedAt.toEpochMilli()
        if (elapsedMs < throttleConfig.minPublishIntervalMs) {
            return true
        }
        if (elapsedMs >= throttleConfig.forceHeartbeatIntervalMs) {
            return false
        }
        val prevAcc = previous.accuracyMeters
        val candAcc = candidate.accuracyMeters
        if (prevAcc != null && candAcc != null && candAcc <= prevAcc * 0.75f) {
            return false
        }
        val distanceMeters = haversineMeters(
            lat1 = previous.latitude,
            lon1 = previous.longitude,
            lat2 = candidate.latitude,
            lon2 = candidate.longitude,
        )
        return distanceMeters < throttleConfig.minDisplacementMeters
    }

    private fun normalizedPortalUrlOrNull(): String? {
        val clean = portalBaseUrl.trim().trimEnd('/')
        if (clean.isEmpty() || clean == "UNCONFIGURED" || clean == "DEMO_MOCK_LOCAL") {
            return null
        }
        return if (clean.startsWith("https://", ignoreCase = true) ||
            clean.startsWith("http://", ignoreCase = true)
        ) {
            clean
        } else {
            null
        }
    }

    companion object {
        const val DEFAULT_PORTAL_BASE_URL: String = "https://pulseira-sos.web.app"
        const val SESSION_DURATION_MS: Long = 60L * 60L * 1000L
        private const val MIN_REMAINING_VALIDITY_MS: Long = 60_000L

        internal fun haversineMeters(
            lat1: Double,
            lon1: Double,
            lat2: Double,
            lon2: Double,
        ): Double {
            val earthRadiusMeters = 6_371_000.0
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2).pow(2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
            val c = 2 * atan2(sqrt(a), sqrt(1.0 - a))
            return earthRadiusMeters * c
        }
    }
}
