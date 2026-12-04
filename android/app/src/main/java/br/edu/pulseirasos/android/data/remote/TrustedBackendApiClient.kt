package br.edu.pulseirasos.android.data.remote

import br.edu.pulseirasos.android.domain.model.AlertDeliveryState
import br.edu.pulseirasos.android.domain.model.EmergencyContact
import br.edu.pulseirasos.android.domain.model.PairedDevice
import br.edu.pulseirasos.android.domain.model.PhoneLocationSample
import br.edu.pulseirasos.android.domain.repository.BackendCreateSessionRequest
import br.edu.pulseirasos.android.domain.repository.ContactVerificationRequestOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class TrustedCreateEmergencyResult(
    val emergencyId: String,
    val sessionState: String,
    val alertState: AlertDeliveryState,
    val trackingUrl: String?,
    val expiresAtMs: Long,
)

data class TrustedEmergencyStatusResult(
    val emergencyId: String,
    val sessionState: String,
    val alertState: AlertDeliveryState,
    val expiresAtMs: Long?,
)

interface TrustedBackendApiClient {
    val isConfigured: Boolean
    suspend fun syncDevice(idToken: String, device: PairedDevice): Result<Unit>
    suspend fun upsertContact(idToken: String, contact: EmergencyContact): Result<EmergencyContact>
    suspend fun requestContactVerification(
        idToken: String,
        contactId: String,
    ): Result<ContactVerificationRequestOutcome>

    suspend fun confirmContactVerification(
        idToken: String,
        contactId: String,
        verificationId: String,
        code: String,
    ): Result<Boolean>

    suspend fun createEmergency(
        idToken: String,
        request: BackendCreateSessionRequest,
    ): Result<TrustedCreateEmergencyResult>

    suspend fun getEmergencyStatus(
        idToken: String,
        emergencyId: String,
    ): Result<TrustedEmergencyStatusResult>

    suspend fun closeEmergency(
        idToken: String,
        emergencyId: String,
    ): Result<Unit>

    suspend fun publishLocation(
        idToken: String,
        emergencyId: String,
        sample: PhoneLocationSample,
        batteryPercentage: Int? = null,
    ): Result<Unit>
}

object UnconfiguredTrustedBackendApiClient : TrustedBackendApiClient {
    override val isConfigured: Boolean = false

    private fun fail(): Result<Nothing> =
        Result.failure(IllegalStateException("Backend confiável não configurado neste build"))

    override suspend fun syncDevice(idToken: String, device: PairedDevice): Result<Unit> = fail()
    override suspend fun upsertContact(idToken: String, contact: EmergencyContact): Result<EmergencyContact> = fail()
    override suspend fun requestContactVerification(
        idToken: String,
        contactId: String,
    ): Result<ContactVerificationRequestOutcome> = fail()

    override suspend fun confirmContactVerification(
        idToken: String,
        contactId: String,
        verificationId: String,
        code: String,
    ): Result<Boolean> = fail()

    override suspend fun createEmergency(
        idToken: String,
        request: BackendCreateSessionRequest,
    ): Result<TrustedCreateEmergencyResult> = fail()

    override suspend fun getEmergencyStatus(
        idToken: String,
        emergencyId: String,
    ): Result<TrustedEmergencyStatusResult> = fail()

    override suspend fun closeEmergency(idToken: String, emergencyId: String): Result<Unit> = fail()
    override suspend fun publishLocation(
        idToken: String,
        emergencyId: String,
        sample: PhoneLocationSample,
        batteryPercentage: Int?,
    ): Result<Unit> = fail()
}

class HttpUrlConnectionTrustedBackendApiClient(
    baseUrlRaw: String,
    private val allowHttpLocalDev: Boolean = false,
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 15_000,
) : TrustedBackendApiClient {

    private val normalizedBaseUrl: String? = normalizeBaseUrl(baseUrlRaw, allowHttpLocalDev)

    override val isConfigured: Boolean
        get() = normalizedBaseUrl != null

    override suspend fun syncDevice(idToken: String, device: PairedDevice): Result<Unit> {
        val body = JSONObject().apply {
            put("deviceId", device.deviceId)
            put("displayName", device.displayName)
            put("connectionState", device.connectionState.name)
            put("isPrimary", device.isPrimary)
            device.associationId?.let { put("associationId", it) }
            device.firmwareVersion?.let { put("firmwareVersion", it) }
            device.lastKnownBattery?.let { put("lastKnownBattery", it) }
        }
        return requestJson("POST", "/v1/devices", idToken, body).map { }
    }

    override suspend fun upsertContact(idToken: String, contact: EmergencyContact): Result<EmergencyContact> {
        val cleanEmail = contact.email.trim().lowercase()
        val cleanPhone = contact.phoneE164.trim()
        val body = JSONObject().apply {
            put("contactId", contact.contactId)
            put("name", contact.name)
            if (cleanEmail.isNotEmpty()) put("email", cleanEmail)
            if (cleanPhone.isNotEmpty()) put("phoneE164", cleanPhone)
            put("notificationOptIn", contact.notificationOptIn)
            put("isPrimary", contact.isPrimary)
        }
        return requestJson("POST", "/v1/contacts", idToken, body).map { json ->
            contact.copy(
                email = cleanEmail,
                phoneE164 = cleanPhone,
                isVerified = json.optBoolean("isVerified", false),
            )
        }
    }

    override suspend fun requestContactVerification(
        idToken: String,
        contactId: String,
    ): Result<ContactVerificationRequestOutcome> {
        val safeId = encodePathSegment(contactId)
            ?: return Result.failure(IllegalArgumentException("contactId inválido"))
        return requestJson("POST", "/v1/contacts/$safeId/verify/request", idToken, JSONObject()).mapCatching { json ->
            val verificationId = json.optString("verificationId", "")
            if (verificationId.isBlank()) {
                val msg = json.optString("status", "Contato já verificado ou envio indisponível")
                throw IllegalStateException(msg)
            }
            ContactVerificationRequestOutcome(
                verificationId = verificationId,
                expiresAtMs = json.optLong("expiresAtMs", 0L),
                maxAttempts = json.optInt("maxAttempts", 5),
            )
        }
    }

    override suspend fun confirmContactVerification(
        idToken: String,
        contactId: String,
        verificationId: String,
        code: String,
    ): Result<Boolean> {
        val safeId = encodePathSegment(contactId)
            ?: return Result.failure(IllegalArgumentException("contactId inválido"))
        val body = JSONObject().apply {
            put("verificationId", verificationId)
            put("code", code)
        }
        return requestJson("POST", "/v1/contacts/$safeId/verify/confirm", idToken, body).map { json ->
            json.optBoolean("verified", false)
        }
    }

    override suspend fun createEmergency(
        idToken: String,
        request: BackendCreateSessionRequest,
    ): Result<TrustedCreateEmergencyResult> {
        val body = JSONObject().apply {
            put("deviceId", request.deviceId)
            put("eventId", request.eventId)
            put("protocolVersion", request.protocolVersion)
            put("deviceSequence", request.deviceSequence)
            put("contactId", request.contactId)
            request.deviceName?.let { put("deviceName", it) }
        }
        return requestJson("POST", "/v1/emergencies", idToken, body).map { json ->
            TrustedCreateEmergencyResult(
                emergencyId = json.getString("emergencyId"),
                sessionState = json.optString("sessionState", "ACTIVE"),
                alertState = parseAlertState(json.optString("alertState", "ALERT_PENDING")),
                trackingUrl = json.optString("trackingUrl", "").takeIf { it.isNotBlank() && it != "null" },
                expiresAtMs = json.optLong("expiresAtMs", System.currentTimeMillis() + 3_600_000L),
            )
        }
    }

    override suspend fun getEmergencyStatus(
        idToken: String,
        emergencyId: String,
    ): Result<TrustedEmergencyStatusResult> {
        val safeId = encodePathSegment(emergencyId)
            ?: return Result.failure(IllegalArgumentException("emergencyId inválido"))
        return requestJson("GET", "/v1/emergencies/$safeId", idToken, null).map { json ->
            TrustedEmergencyStatusResult(
                emergencyId = json.optString("emergencyId", emergencyId),
                sessionState = json.optString("sessionState", "ACTIVE"),
                alertState = parseAlertState(json.optString("alertState", "ALERT_PENDING")),
                expiresAtMs = if (json.has("expiresAtMs")) json.optLong("expiresAtMs") else null,
            )
        }
    }

    override suspend fun closeEmergency(idToken: String, emergencyId: String): Result<Unit> {
        val safeId = encodePathSegment(emergencyId)
            ?: return Result.failure(IllegalArgumentException("emergencyId inválido"))
        return requestJson("POST", "/v1/emergencies/$safeId/close", idToken, JSONObject()).map { }
    }

    override suspend fun publishLocation(
        idToken: String,
        emergencyId: String,
        sample: PhoneLocationSample,
        batteryPercentage: Int?,
    ): Result<Unit> {
        val safeId = encodePathSegment(emergencyId)
            ?: return Result.failure(IllegalArgumentException("emergencyId inválido"))
        val body = JSONObject().apply {
            put("latitude", sample.latitude)
            put("longitude", sample.longitude)
            put("capturedAt", sample.capturedAt.toEpochMilli())
            put("receivedAt", sample.receivedAt.toEpochMilli())
            put("sequence", sample.sequence)
            put("origin", "PHONE")
            put("isMock", false)
            sample.accuracyMeters?.takeIf { it.isFinite() && it > 0f }?.let {
                put("accuracyMeters", it.toDouble())
            }
            sample.provider?.trim()?.takeIf { it.isNotEmpty() }?.let {
                put("provider", it)
            }
            sample.sessionEventId?.trim()?.takeIf { it.isNotEmpty() }?.let {
                put("sessionEventId", it)
            }
            batteryPercentage?.takeIf { it in 0..100 }?.let {
                put("batteryPercentage", it)
            }
        }
        return requestJson("POST", "/v1/emergencies/$safeId/location", idToken, body).map { }
    }

    private suspend fun requestJson(
        method: String,
        path: String,
        idToken: String,
        body: JSONObject?,
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        val base = normalizedBaseUrl
            ?: return@withContext Result.failure(IllegalStateException("URL do backend confiável não configurada"))
        runCatching {
            val conn = (URL("$base$path").openConnection() as HttpURLConnection).apply {
                requestMethod = method
                instanceFollowRedirects = false
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("Authorization", "Bearer $idToken")
                setRequestProperty("Accept", "application/json")
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
            }
            try {
                if (body != null) {
                    conn.outputStream.use { out ->
                        out.write(body.toString().toByteArray(Charsets.UTF_8))
                    }
                }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val rawResponse = stream?.bufferedReader(Charsets.UTF_8)?.use(BufferedReader::readText).orEmpty()
                val json = if (rawResponse.isNotBlank()) {
                    runCatching { JSONObject(rawResponse) }.getOrNull() ?: JSONObject()
                } else {
                    JSONObject()
                }
                if (code !in 200..299) {
                    val errMsg = json.optString("message", "")
                        .takeIf { it.isNotBlank() }
                        ?: "Erro HTTP $code no backend confiável"
                    throw IllegalStateException(errMsg)
                }
                json
            } finally {
                conn.disconnect()
            }
        }
    }

    companion object {
        private val SAFE_PATH_SEGMENT_REGEX = Regex("^[A-Za-z0-9_-]{1,80}$")

        internal fun encodePathSegment(raw: String?): String? {
            val clean = raw?.trim() ?: return null
            if (!SAFE_PATH_SEGMENT_REGEX.matches(clean)) return null
            return URLEncoder.encode(clean, "UTF-8")
        }

        private fun parseAlertState(raw: String): AlertDeliveryState = when (raw.trim().uppercase()) {
            "FAILED", "ALERT_FAILED" -> AlertDeliveryState.ALERT_FAILED
            else -> AlertDeliveryState.entries.firstOrNull { it.name == raw.trim().uppercase() }
                ?: AlertDeliveryState.ALERT_PENDING
        }

        fun normalizeBaseUrl(raw: String?, allowHttpLocalDev: Boolean): String? {
            val clean = raw?.trim()?.trimEnd('/') ?: return null
            if (clean.isEmpty() || clean == "UNCONFIGURED" || clean == "DEMO_MOCK_LOCAL") return null
            if (clean.startsWith("https://", ignoreCase = true)) return clean
            if (allowHttpLocalDev && clean.startsWith("http://", ignoreCase = true)) {
                val host = runCatching { URL(clean).host.lowercase() }.getOrDefault("")
                if (host == "10.0.2.2" || host == "localhost" || host == "127.0.0.1") {
                    return clean
                }
            }
            return null
        }
    }
}
