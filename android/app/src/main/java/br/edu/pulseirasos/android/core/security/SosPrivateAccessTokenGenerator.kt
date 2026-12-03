package br.edu.pulseirasos.android.core.security

import java.security.SecureRandom
import java.util.Base64

/**
 * Gerador e validador de tokens privados de alta entropia para links de acompanhamento SOS
 * vinculados à sessão e à pulseira (`SEG05` e `SEG08`).
 *
 * - Utiliza `SecureRandom` (CSPRNG) com 32 bytes (256 bits de entropia, acima do mínimo de 128 bits).
 * - Codifica em Base64 URL-safe sem padding (`43` caracteres `[A-Za-z0-9_-]`).
 * - Constrói URL com fragmento `#token=...` para evitar vazamento do segredo em cabeçalhos `Referer`
 *   ou logs de requisição HTTP.
 * - Nunca registra tokens em `Logcat`.
 */
class SosPrivateAccessTokenGenerator(
    private val secureRandom: SecureRandom = SecureRandom(),
) {
    fun generateToken(): String {
        val randomBytes = ByteArray(TOKEN_BYTES)
        secureRandom.nextBytes(randomBytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes)
    }

    fun buildPrivateTrackingUrl(portalBaseUrl: String, accessToken: String): String {
        require(isValidToken(accessToken)) { "Token privado inválido ou com entropia insuficiente" }
        val trimmedBase = portalBaseUrl.trim().trimEnd('/')
        require(
            trimmedBase.startsWith("https://", ignoreCase = true) ||
                trimmedBase.startsWith("http://", ignoreCase = true),
        ) {
            "URL base do portal web inválida"
        }
        return "$trimmedBase/#token=$accessToken"
    }

    companion object {
        /** 32 bytes = 256 bits de entropia criptográfica (mínimo exigido: 128 bits). */
        const val TOKEN_BYTES: Int = 32

        /** 22 caracteres Base64url correspondem a 132 bits (>= 128 bits). */
        const val MIN_TOKEN_LENGTH: Int = 22
        const val MAX_TOKEN_LENGTH: Int = 128

        private val TOKEN_REGEX = Regex("^[A-Za-z0-9_-]{$MIN_TOKEN_LENGTH,$MAX_TOKEN_LENGTH}$")

        fun isValidToken(candidate: String?): Boolean {
            if (candidate.isNullOrBlank()) return false
            return TOKEN_REGEX.matches(candidate.trim())
        }

        fun extractTokenFromTrackingUrl(trackingUrl: String?): String? {
            if (trackingUrl.isNullOrBlank()) return null
            val clean = trackingUrl.trim()
            if (clean.contains(".invalid/", ignoreCase = true) || clean.contains(".invalid#", ignoreCase = true)) {
                return null
            }

            val fragmentPart = clean.substringAfter('#', missingDelimiterValue = "")
            if (fragmentPart.isNotEmpty()) {
                val fromFragment = parseParamValue(fragmentPart, "token")
                if (isValidToken(fromFragment)) return fromFragment
            }

            val queryPart = clean.substringBefore('#').substringAfter('?', missingDelimiterValue = "")
            if (queryPart.isNotEmpty()) {
                val fromQuery = parseParamValue(queryPart, "token")
                if (isValidToken(fromQuery)) return fromQuery
            }
            return null
        }

        private fun parseParamValue(rawParams: String, key: String): String? {
            for (pair in rawParams.split('&')) {
                val idx = pair.indexOf('=')
                if (idx <= 0) continue
                val k = pair.substring(0, idx).trim()
                val v = pair.substring(idx + 1).trim()
                if (k.equals(key, ignoreCase = true)) {
                    return v
                }
            }
            return null
        }
    }
}
