package br.edu.pulseirasos.android.data.remote

import android.content.Context
import br.edu.pulseirasos.android.domain.model.AlertDeliveryState
import br.edu.pulseirasos.android.domain.model.EmergencyContact
import br.edu.pulseirasos.android.domain.model.EmergencySession
import br.edu.pulseirasos.android.domain.model.LocationValidationResult
import br.edu.pulseirasos.android.domain.model.PairedDevice
import br.edu.pulseirasos.android.domain.model.PhoneLocationSample
import br.edu.pulseirasos.android.domain.model.PhoneLocationState
import br.edu.pulseirasos.android.domain.repository.AlertGatewayMode
import br.edu.pulseirasos.android.domain.repository.BackendCreateSessionRequest
import br.edu.pulseirasos.android.domain.repository.BackendCreateSessionResponse
import br.edu.pulseirasos.android.domain.repository.ContactVerificationContract
import br.edu.pulseirasos.android.domain.repository.ContactVerificationRequestOutcome
import br.edu.pulseirasos.android.domain.repository.EmergencyBackendContract
import br.edu.pulseirasos.android.platform.AppRuntimeConfig
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ServerValue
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

/**
 * Contrato exato de amostra em `/trackingSessions/{emergencyId}/current` e `samples/{sequence}` (`v1.2`).
 * Não inclui `deviceId`, `ownerId`, `emergencyId` ou campos legados GNSS.
 */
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
    }
}

interface FirebaseRealtimeSessionClient {
    val isConfigured: Boolean
    suspend fun currentOwnerIdToken(): Result<String>

    suspend fun publishSampleAtomic(
        emergencyId: String,
        sample: RemoteLocationSamplePayload,
        updatedAtEpochMs: Long,
        batteryPercentage: Int?,
    ): Result<Unit>

    suspend fun updatePublicStatus(
        emergencyId: String,
        fields: Map<String, Any>,
    ): Result<Unit>

    suspend fun requestClientClosingFallback(emergencyId: String): Result<Unit>

    suspend fun fetchAuthoritativeAlertState(emergencyId: String): AlertDeliveryState? = null
}

object UnconfiguredFirebaseRealtimeSessionClient : FirebaseRealtimeSessionClient {
    override val isConfigured: Boolean = false

    override suspend fun currentOwnerIdToken(): Result<String> =
        Result.failure(IllegalStateException("Firebase Auth não configurado neste build"))

    override suspend fun publishSampleAtomic(
        emergencyId: String,
        sample: RemoteLocationSamplePayload,
        updatedAtEpochMs: Long,
        batteryPercentage: Int?,
    ): Result<Unit> = Result.failure(IllegalStateException("Firebase RTDB não configurado neste build"))

    override suspend fun updatePublicStatus(
        emergencyId: String,
        fields: Map<String, Any>,
    ): Result<Unit> = Result.failure(IllegalStateException("Firebase RTDB não configurado neste build"))

    override suspend fun requestClientClosingFallback(emergencyId: String): Result<Unit> =
        Result.failure(IllegalStateException("Firebase RTDB não configurado neste build"))
}

/**
 * Cliente Android real para Firebase Authentication + Realtime Database em `/trackingSessions/{emergencyId}`
 * (`Docs/Pulseira_SOS_Backend_Firebase_Etapa01.md` v1.2).
 *
 * - Não realiza `signInAnonymously()` automático e nunca escreve em `/privateSessions`.
 * - Criação da sessão, tokens, verificação de contatos e encerramento definitivo pertencem ao backend confiável.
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

    internal fun resolvedFirebaseAuthOrNull(): FirebaseAuth? = firebaseAuth

    override val isConfigured: Boolean
        get() = !runtimeConfig.isDemoMode && resolvedFirebaseApp != null && firebaseAuth != null && firebaseDatabase != null

    override suspend fun currentOwnerIdToken(): Result<String> = runCatching {
        val auth = firebaseAuth ?: throw IllegalStateException("FirebaseAuth não inicializado")
        val user = auth.currentUser
            ?: throw IllegalStateException("Faça login autenticado com a conta do proprietário no Firebase")
        if (user.isAnonymous) {
            throw IllegalStateException("Conta anônima não autorizada para operações SOS reais")
        }
        val tokenResult = user.getIdToken(false).await()
        tokenResult.token?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Não foi possível obter token de autenticação do proprietário")
    }

    override suspend fun publishSampleAtomic(
        emergencyId: String,
        sample: RemoteLocationSamplePayload,
        updatedAtEpochMs: Long,
        batteryPercentage: Int?,
    ): Result<Unit> = runCatching {
        val db = firebaseDatabase ?: throw IllegalStateException("FirebaseDatabase não inicializado")
        val sessionRoot = db.getReference("trackingSessions").child(emergencyId)
        val sampleMap = sample.toMap()
        val updates = buildMap<String, Any> {
            put("current", sampleMap)
            put("samples/${sample.sequence}", sampleMap)
            put("publicStatus/phoneLocationState", "VALID")
            put("publicStatus/lastUpdatedAt", updatedAtEpochMs)
            batteryPercentage?.takeIf { it in 0..100 }?.let { put("publicStatus/batteryPercentage", it) }
        }
        sessionRoot.updateChildren(updates).await()
    }

    override suspend fun updatePublicStatus(
        emergencyId: String,
        fields: Map<String, Any>,
    ): Result<Unit> = runCatching {
        val db = firebaseDatabase ?: throw IllegalStateException("FirebaseDatabase não inicializado")
        db.getReference("trackingSessions")
            .child(emergencyId)
            .child("publicStatus")
            .updateChildren(fields)
            .await()
    }

    override suspend fun requestClientClosingFallback(emergencyId: String): Result<Unit> = runCatching {
        val db = firebaseDatabase ?: throw IllegalStateException("FirebaseDatabase não inicializado")
        val updates = mapOf<String, Any>(
            "status" to "CLOSING",
            "closeRequestedAt" to ServerValue.TIMESTAMP,
        )
        db.getReference("trackingSessions")
            .child(emergencyId)
            .child("meta")
            .updateChildren(updates)
            .await()
    }

    override suspend fun fetchAuthoritativeAlertState(emergencyId: String): AlertDeliveryState? {
        val db = firebaseDatabase ?: return null
        val raw = runCatching {
            db.getReference("trackingSessions")
                .child(emergencyId)
                .child("serviceStatus")
                .child("alertState")
                .get()
                .await()
                .getValue(String::class.java)
        }.getOrNull() ?: return null
        val clean = raw.trim().uppercase()
        return if (clean == "FAILED" || clean == "ALERT_FAILED") {
            AlertDeliveryState.ALERT_FAILED
        } else {
            AlertDeliveryState.entries.firstOrNull { it.name == clean }
        }
    }

    companion object {
        private const val CUSTOM_APP_NAME = "pulseira-sos-explicit"
        private const val EMULATOR_APP_NAME = "pulseira-sos-emulator"
    }
}

/**
 * Repositório unificado de integração real (`v1.2`):
 * - Operações privilegiadas (criar sessão, gerar token/hash, verificar contatos, encerrar sessão)
 *   executam exclusivamente via `TrustedBackendApiClient`;
 * - Amostras contínuas de localização real do smartphone (`origin = "PHONE"`, `isMock = false`)
 *   são publicadas em `/trackingSessions/{emergencyId}/current` e `samples/{sequence}`.
 * - Modo `DEMO / MOCK` permanece estritamente local e nunca chama backend real ou Firebase.
 */
class FirebaseEmergencyBackendRepository(
    private val isDemoMode: Boolean,
    private val remoteClient: FirebaseRealtimeSessionClient = UnconfiguredFirebaseRealtimeSessionClient,
    private val trustedApiClient: TrustedBackendApiClient = UnconfiguredTrustedBackendApiClient,
    private val throttleConfig: LocationPublishThrottleConfig = LocationPublishThrottleConfig(),
    private val clock: () -> Instant = { Instant.now() },
) : EmergencyBackendContract, ContactVerificationContract {

    private data class ActiveSessionBinding(
        val emergencyId: String,
        val deviceId: String,
        val eventId: String,
        val startedAtMs: Long,
        val expiresAtMs: Long,
        var batteryPercentage: Int?,
        var closed: Boolean = false,
        var lastPublicStatusUpdatedAtMs: Long = startedAtMs,
        var lastPublishedSample: PhoneLocationSample? = null,
    )

    private val mutex = Mutex()
    private val bindingsByEmergencyId = ConcurrentHashMap<String, ActiveSessionBinding>()
    private val bindingsByEventId = ConcurrentHashMap<String, ActiveSessionBinding>()

    override val isRealBackendConfigured: Boolean
        get() = !isDemoMode && trustedApiClient.isConfigured && remoteClient.isConfigured

    override val gatewayMode: AlertGatewayMode
        get() = when {
            isDemoMode -> AlertGatewayMode.DEMO_MOCK
            trustedApiClient.isConfigured && remoteClient.isConfigured -> AlertGatewayMode.TRUSTED_BACKEND
            else -> AlertGatewayMode.UNCONFIGURED
        }

    override fun prepareLocalSessionTrackingUrl(
        eventId: String,
        deviceId: String,
        deviceName: String?,
        batteryPercentage: Int?,
    ): String? {
        // Por segurança (SEG05 / fronteira de confiança v1.2), o cliente nunca gera nem inventa
        // trackingUrl antes de o backend confiável registrar o tokenHash e criar a sessão.
        return null
    }

    override fun restoreActiveSessionContext(
        session: EmergencySession,
        deviceId: String,
        deviceName: String?,
        batteryPercentage: Int?,
    ) {
        if (isDemoMode || session.isSimulatedDemo) return
        if (session.emergencyId.startsWith("local-session-")) return
        if (deviceId.isBlank() || deviceId.equals("PULSEIRA-SMARTPHONE", ignoreCase = true)) return

        val startedMs = session.startedAt.toEpochMilli()
        val expiresMs = session.expiresAt?.toEpochMilli() ?: (startedMs + SESSION_DURATION_MS)
        val binding = ActiveSessionBinding(
            emergencyId = session.emergencyId,
            deviceId = deviceId,
            eventId = session.eventId,
            startedAtMs = startedMs,
            expiresAtMs = expiresMs,
            batteryPercentage = batteryPercentage,
            closed = false,
            lastPublicStatusUpdatedAtMs = maxOf(startedMs, clock().toEpochMilli()),
        )
        registerBinding(binding)
    }

    override suspend fun syncDeviceToBackend(device: PairedDevice): Result<Unit> {
        if (isDemoMode || device.isSimulatedDemo || !isRealBackendConfigured) return Result.success(Unit)
        val idToken = remoteClient.currentOwnerIdToken().getOrElse { return Result.failure(it) }
        return trustedApiClient.syncDevice(idToken, device)
    }

    override suspend fun syncContactToBackend(contact: EmergencyContact): Result<EmergencyContact> {
        if (isDemoMode || !isRealBackendConfigured) return Result.success(contact.copy(isVerified = false))
        val idToken = remoteClient.currentOwnerIdToken().getOrElse { return Result.failure(it) }
        return trustedApiClient.upsertContact(idToken, contact)
    }

    override suspend fun requestVerification(contactId: String): Result<ContactVerificationRequestOutcome> {
        if (isDemoMode || !isRealBackendConfigured) {
            return Result.failure(
                IllegalStateException("Serviço confiável não configurado para enviar código de verificação"),
            )
        }
        val idToken = remoteClient.currentOwnerIdToken().getOrElse { return Result.failure(it) }
        return trustedApiClient.requestContactVerification(idToken, contactId)
    }

    override suspend fun confirmVerification(
        contactId: String,
        verificationId: String,
        code: String,
    ): Result<Boolean> {
        if (isDemoMode || !isRealBackendConfigured) {
            return Result.failure(
                IllegalStateException("Serviço confiável não configurado para validar código de verificação"),
            )
        }
        val idToken = remoteClient.currentOwnerIdToken().getOrElse { return Result.failure(it) }
        return trustedApiClient.confirmContactVerification(idToken, contactId, verificationId, code)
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

        if (request.deviceId.isBlank() ||
            request.deviceId.equals("PULSEIRA-SMARTPHONE", ignoreCase = true) ||
            request.deviceId.startsWith("DEMO-")
        ) {
            return Result.failure(
                IllegalStateException("Apenas pulseira física associada pode iniciar emergência SOS"),
            )
        }

        if (!isRealBackendConfigured) {
            return Result.failure(
                IllegalStateException(
                    "Backend confiável ainda não configurado; evento mantido na outbox local",
                ),
            )
        }

        val idToken = remoteClient.currentOwnerIdToken().getOrElse { return Result.failure(it) }
        val apiRes = trustedApiClient.createEmergency(idToken, request).getOrElse {
            return Result.failure(it)
        }

        val nowMs = clock().toEpochMilli()
        val binding = ActiveSessionBinding(
            emergencyId = apiRes.emergencyId,
            deviceId = request.deviceId,
            eventId = request.eventId,
            startedAtMs = nowMs,
            expiresAtMs = apiRes.expiresAtMs,
            batteryPercentage = request.batteryPercentage,
        )
        mutex.withLock {
            registerBinding(binding)
        }

        return Result.success(
            BackendCreateSessionResponse(
                emergencyId = apiRes.emergencyId,
                trackingUrl = apiRes.trackingUrl,
                alertState = apiRes.alertState,
                isSimulatedDemo = false,
            ),
        )
    }

    override suspend fun publishLocation(
        emergencyId: String,
        sample: PhoneLocationSample,
    ): Result<Unit> {
        if (isDemoMode) return Result.success(Unit)
        if (sample.isMock) {
            return Result.failure(
                SecurityException("Amostra simulada (isMock=true) bloqueada no envio real ao Firebase"),
            )
        }
        val validation = sample.validate(allowMockInDemo = false)
        if (validation is LocationValidationResult.Invalid) {
            return Result.failure(IllegalArgumentException(validation.reason))
        }
        if (!isRealBackendConfigured) {
            return Result.failure(
                IllegalStateException("Backend confiável não configurado; coordenada mantida na outbox local"),
            )
        }

        val binding = resolveBinding(emergencyId, sample.sessionEventId)
            ?: return Result.failure(
                IllegalStateException("Sessão remota ainda não criada no backend; coordenada aguardando sincronização"),
            )

        if (binding.closed) {
            return Result.failure(IllegalStateException("Sessão SOS já encerrada; envio bloqueado"))
        }

        return mutex.withLock {
            if (binding.closed) {
                return@withLock Result.failure(IllegalStateException("Sessão SOS encerrada"))
            }
            val nowMs = clock().toEpochMilli()
            if (nowMs >= binding.expiresAtMs) {
                return@withLock Result.failure(IllegalStateException("Sessão SOS expirada; envio bloqueado"))
            }
            if (shouldThrottleSample(binding.lastPublishedSample, sample)) {
                return@withLock Result.success(Unit)
            }

            val updatedAtMs = maxOf(
                sample.receivedAt.toEpochMilli(),
                binding.lastPublicStatusUpdatedAtMs,
                binding.startedAtMs,
            ).coerceAtMost(binding.expiresAtMs)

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
            )

            val directRes = remoteClient.publishSampleAtomic(
                emergencyId = binding.emergencyId,
                sample = payload,
                updatedAtEpochMs = updatedAtMs,
                batteryPercentage = binding.batteryPercentage,
            )
            val finalRes = if (directRes.isSuccess) {
                directRes
            } else {
                val idToken = remoteClient.currentOwnerIdToken().getOrNull()
                if (idToken != null) {
                    trustedApiClient.publishLocation(
                        idToken = idToken,
                        emergencyId = binding.emergencyId,
                        sample = sample.copy(isMock = false, provider = cleanProvider),
                        batteryPercentage = binding.batteryPercentage,
                    )
                } else {
                    directRes
                }
            }
            if (finalRes.isSuccess) {
                binding.lastPublishedSample = sample
                binding.lastPublicStatusUpdatedAtMs = updatedAtMs
            }
            finalRes
        }
    }

    override suspend fun syncSessionLocationState(
        emergencyId: String,
        locationState: PhoneLocationState,
        batteryPercentage: Int?,
    ): Result<Unit> {
        if (isDemoMode || !isRealBackendConfigured) return Result.success(Unit)
        val binding = resolveBinding(emergencyId, null) ?: return Result.success(Unit)
        if (binding.closed) return Result.success(Unit)

        return mutex.withLock {
            if (binding.closed) return@withLock Result.success(Unit)
            val nowMs = clock().toEpochMilli()
            if (nowMs >= binding.expiresAtMs) return@withLock Result.success(Unit)
            if (batteryPercentage != null && batteryPercentage in 0..100) {
                binding.batteryPercentage = batteryPercentage
            }
            val nextUpdatedAt = maxOf(nowMs, binding.lastPublicStatusUpdatedAtMs, binding.startedAtMs)
                .coerceAtMost(binding.expiresAtMs)
            val mappedState = when (locationState) {
                PhoneLocationState.UNKNOWN -> "WAITING_PROVIDER"
                else -> locationState.name
            }
            val fields = buildMap<String, Any> {
                put("phoneLocationState", mappedState)
                put("lastUpdatedAt", nextUpdatedAt)
                binding.batteryPercentage?.takeIf { it in 0..100 }?.let { put("batteryPercentage", it) }
            }
            val res = remoteClient.updatePublicStatus(binding.emergencyId, fields)
            if (res.isSuccess) {
                binding.lastPublicStatusUpdatedAtMs = nextUpdatedAt
            }
            res
        }
    }

    override suspend fun fetchAuthoritativeAlertState(emergencyId: String): AlertDeliveryState? {
        if (isDemoMode || !isRealBackendConfigured) return null
        val binding = resolveBinding(emergencyId, null)
        val targetId = binding?.emergencyId ?: emergencyId
        if (targetId.startsWith("local-session-")) return null

        val fromRtdb = remoteClient.fetchAuthoritativeAlertState(targetId)
        if (fromRtdb != null) return fromRtdb

        val idToken = remoteClient.currentOwnerIdToken().getOrNull() ?: return null
        return trustedApiClient.getEmergencyStatus(idToken, targetId).getOrNull()?.alertState
    }

    override suspend fun requestCloseEmergency(emergencyId: String): Result<Unit> =
        closeSessionViaTrustedBackend(emergencyId)

    override suspend fun notifySessionExpired(emergencyId: String): Result<Unit> =
        closeSessionViaTrustedBackend(emergencyId)

    private suspend fun closeSessionViaTrustedBackend(emergencyId: String): Result<Unit> {
        if (isDemoMode) return Result.success(Unit)
        val binding = resolveBinding(emergencyId, null)
        val targetEmergencyId = binding?.emergencyId ?: emergencyId
        mutex.withLock {
            binding?.closed = true
        }
        if (targetEmergencyId.startsWith("local-session-")) {
            return Result.success(Unit)
        }
        if (!isRealBackendConfigured) {
            return Result.failure(
                IllegalStateException("Backend confiável não configurado localmente; encerramento registrado no aparelho"),
            )
        }

        val idToken = remoteClient.currentOwnerIdToken().getOrElse {
            remoteClient.requestClientClosingFallback(targetEmergencyId)
            return Result.failure(it)
        }

        val closeRes = trustedApiClient.closeEmergency(idToken, targetEmergencyId)
        if (closeRes.isFailure) {
            // Fallback seguro nas Security Rules: solicita CLOSING para revogar acesso externo imediatamente
            remoteClient.requestClientClosingFallback(targetEmergencyId)
        }
        return closeRes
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

    companion object {
        const val SESSION_DURATION_MS: Long = 60L * 60L * 1000L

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
