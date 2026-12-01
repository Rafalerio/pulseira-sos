package br.edu.pulseirasos.android.core.serial

/**
 * Codificador de enquadramento serial de saída (Android → dispositivo via enlace serial).
 *
 * Responsabilidades estritas:
 * - Receber bytes de uma mensagem já serializada (ex.: JSON UTF-8 produzido pelo codec);
 * - Rejeitar payloads vazios, excedentes ao limite [maxLineBytes] ou contendo `LF`/`CR` internos;
 * - Acrescentar exatamente um `LF` (`0x0A`) ao final, sem acrescentar `CR` (`0x0D`);
 * - Não interpretar JSON, não alterar o conteúdo útil e não assumir regra de domínio.
 */
class SerialFrameEncoder(
    val maxLineBytes: Int = SerialFramingDefaults.PROVISIONAL_DEFAULT_MAX_LINE_BYTES,
) {
    init {
        require(maxLineBytes > 0) { "maxLineBytes deve ser positivo ($maxLineBytes)" }
    }

    /**
     * Enquadra [payload] adicionando exatamente um `LF` (`0x0A`) ao final, retornando resultado tipado.
     */
    fun encode(payload: ByteArray): SerialFrameEncodeResult {
        if (payload.isEmpty()) {
            return SerialFrameEncodeResult.Rejected(
                error = SerialFrameEncodeError.EMPTY_PAYLOAD,
                sanitizedReason = "Payload serial vazio não pode ser enquadrado",
            )
        }

        for (b in payload) {
            if (b == SerialFramingDefaults.LF_BYTE || b == SerialFramingDefaults.CR_BYTE) {
                return SerialFrameEncodeResult.Rejected(
                    error = SerialFrameEncodeError.CONTAINS_LINE_DELIMITER,
                    sanitizedReason = "Payload contém delimitador de linha (CR ou LF) proibido no enquadramento",
                )
            }
        }

        if (payload.size > maxLineBytes) {
            return SerialFrameEncodeResult.Rejected(
                error = SerialFrameEncodeError.PAYLOAD_TOO_LARGE,
                sanitizedReason = "Payload excede o limite configurado de $maxLineBytes bytes (${payload.size} bytes)",
            )
        }

        val framed = ByteArray(payload.size + 1)
        payload.copyInto(framed, destinationOffset = 0)
        framed[payload.size] = SerialFramingDefaults.LF_BYTE
        return SerialFrameEncodeResult.Encoded(framed)
    }

    /**
     * Variante conveniente baseada em [Result] com [SerialFrameEncodingException] em caso de rejeição.
     */
    fun encodeToResult(payload: ByteArray): Result<ByteArray> = when (val result = encode(payload)) {
        is SerialFrameEncodeResult.Encoded -> Result.success(result.framedBytes)
        is SerialFrameEncodeResult.Rejected -> Result.failure(
            SerialFrameEncodingException(result.error, result.sanitizedReason),
        )
    }
}
