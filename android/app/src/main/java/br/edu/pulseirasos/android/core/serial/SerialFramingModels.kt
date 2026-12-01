package br.edu.pulseirasos.android.core.serial

/**
 * Constantes padrão da camada de framing serial para o enlace Bluetooth Classic SPP/RFCOMM.
 *
 * IMPORTANTE: O valor [PROVISIONAL_DEFAULT_MAX_LINE_BYTES] (`256` bytes úteis, sem delimitadores)
 * é um limite **provisório** específico da camada de framing serial SPP e **não** deriva do limite
 * GATT anterior (`244` bytes). Esse limite ainda precisa ser validado em conjunto com o firmware
 * e os buffers UART/SRAM reais do Arduino UNO R3 (`ATmega328P`).
 */
object SerialFramingDefaults {
    const val LF_BYTE: Byte = 0x0A
    const val CR_BYTE: Byte = 0x0D
    const val PROVISIONAL_DEFAULT_MAX_LINE_BYTES: Int = 256
}

/**
 * Erros emitidos pelo [SerialFrameDecoder] durante a reconstrução de linhas no fluxo serial.
 */
enum class SerialFrameDecodeError {
    /** A linha excedeu [SerialFrameDecoder.maxLineBytes] (sem contar LF nem CR final de CRLF). */
    FRAME_TOO_LARGE,
}

/**
 * Resultado unitário emitido pelo [SerialFrameDecoder] para cada evento relevante do stream serial.
 */
sealed interface SerialFrameResult {
    /**
     * Quadro completo delimitado por LF (`0x0A`), já sem o `\n` e sem eventual `\r` de `CRLF`.
     * Contém somente os bytes crus do conteúdo para interpretação posterior pelo codec.
     */
    data class Frame(val payload: ByteArray) : SerialFrameResult {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Frame) return false
            return payload.contentEquals(other.payload)
        }

        override fun hashCode(): Int = payload.contentHashCode()

        override fun toString(): String = "Frame(size=${payload.size})"
    }

    /**
     * Erro determinístico de enquadramento (ex.: linha acima do limite máximo configurado).
     */
    data class Rejected(
        val error: SerialFrameDecodeError,
        val maxLineBytes: Int,
        val sanitizedReason: String,
    ) : SerialFrameResult
}

/**
 * Erros possíveis na preparação de saída pelo [SerialFrameEncoder].
 */
enum class SerialFrameEncodeError {
    /** Payload vazio não pode ser enviado como linha serial válida. */
    EMPTY_PAYLOAD,

    /** Payload excede o limite configurado [SerialFrameEncoder.maxLineBytes]. */
    PAYLOAD_TOO_LARGE,

    /** Payload contém `LF` (`0x0A`) ou `CR` (`0x0D`) interno, o que causaria injeção de múltiplos frames. */
    CONTAINS_LINE_DELIMITER,
}

/**
 * Resultado da codificação de enquadramento pelo [SerialFrameEncoder].
 */
sealed interface SerialFrameEncodeResult {
    /** Bytes prontos para transmissão serial (payload original + exatamente um `LF` `0x0A`). */
    data class Encoded(val framedBytes: ByteArray) : SerialFrameEncodeResult {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Encoded) return false
            return framedBytes.contentEquals(other.framedBytes)
        }

        override fun hashCode(): Int = framedBytes.contentHashCode()

        override fun toString(): String = "Encoded(size=${framedBytes.size})"
    }

    /** Rejeição determinística antes do envio físico. */
    data class Rejected(
        val error: SerialFrameEncodeError,
        val sanitizedReason: String,
    ) : SerialFrameEncodeResult
}

/**
 * Exceção tipada usada por [SerialFrameEncoder.encodeToResult] quando o payload viola o contrato de framing.
 */
class SerialFrameEncodingException(
    val error: SerialFrameEncodeError,
    message: String,
) : IllegalArgumentException(message)
