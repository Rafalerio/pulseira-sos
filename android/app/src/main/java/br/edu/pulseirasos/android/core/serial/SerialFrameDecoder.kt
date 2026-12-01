package br.edu.pulseirasos.android.core.serial

/**
 * Decodificador determinístico de quadros seriais delimitados por `LF` (`0x0A`), com suporte a `CRLF`.
 *
 * Responsabilidades estritas:
 * - Reconstruir linhas completas a partir de blocos arbitrários recebidos de um fluxo de bytes contínuo;
 * - Aceitar `CRLF` removendo apenas o `CR` (`0x0D`) imediatamente anterior ao `LF`;
 * - Ignorar linhas vazias (`\n` ou `\r\n`) sem emitir quadros vazios;
 * - Aplicar limite fixo configurável [maxLineBytes] (sem contar `LF` nem o `CR` opcional de `CRLF`),
 *   com buffer estático pré-alocado e descarte seguro em caso de linha excedente sem contaminar
 *   mensagens subsequentes;
 * - Descartar linhas parciais no encerramento do stream ([onStreamClosed]) ou [reset].
 *
 * Não interpreta UTF-8, não analisa JSON e não possui qualquer dependência de Android ou `BluetoothSocket`.
 */
class SerialFrameDecoder(
    val maxLineBytes: Int = SerialFramingDefaults.PROVISIONAL_DEFAULT_MAX_LINE_BYTES,
) {
    init {
        require(maxLineBytes > 0) { "maxLineBytes deve ser positivo ($maxLineBytes)" }
    }

    private val buffer = ByteArray(maxLineBytes)
    private var length: Int = 0
    private var pendingCr: Boolean = false
    private var discardingOversizedLine: Boolean = false

    /** Indica se há bytes parciais aguardando delimitador `LF` no buffer. */
    val hasPendingPartialLine: Boolean
        get() = length > 0 || pendingCr

    /** Indica se o decoder está descartando o restante de uma linha que excedeu [maxLineBytes]. */
    val isDiscardingOversizedLine: Boolean
        get() = discardingOversizedLine

    /**
     * Alimenta o decoder com um chunk arbitrário de bytes e retorna os quadros/erros completos em ordem FIFO.
     */
    fun feed(bytes: ByteArray): List<SerialFrameResult> = feed(bytes, offset = 0, byteCount = bytes.size)

    /**
     * Alimenta o decoder com a janela `[offset, offset + byteCount)` de [bytes], útil ao ler diretamente
     * de um buffer reutilizável de `InputStream.read(...)`.
     */
    fun feed(bytes: ByteArray, offset: Int, byteCount: Int): List<SerialFrameResult> {
        require(offset >= 0) { "offset negativo: $offset" }
        require(byteCount >= 0) { "byteCount negativo: $byteCount" }
        require(offset <= bytes.size - byteCount) {
            "Janela inválida: offset=$offset, byteCount=$byteCount, size=${bytes.size}"
        }
        if (byteCount == 0) return emptyList()

        val results = ArrayList<SerialFrameResult>()
        val end = offset + byteCount

        for (i in offset until end) {
            val byte = bytes[i]

            if (discardingOversizedLine) {
                if (byte == SerialFramingDefaults.LF_BYTE) {
                    discardingOversizedLine = false
                }
                continue
            }

            if (byte == SerialFramingDefaults.LF_BYTE) {
                pendingCr = false
                if (length > 0) {
                    results.add(SerialFrameResult.Frame(buffer.copyOf(length)))
                    length = 0
                }
                continue
            }

            if (pendingCr) {
                // O CR anterior não precedeu LF; faz parte do conteúdo literal da linha.
                pendingCr = false
                if (length == maxLineBytes) {
                    enterOverflow(results)
                    continue
                }
                buffer[length++] = SerialFramingDefaults.CR_BYTE
            }

            if (byte == SerialFramingDefaults.CR_BYTE) {
                pendingCr = true
            } else {
                if (length == maxLineBytes) {
                    enterOverflow(results)
                    continue
                }
                buffer[length++] = byte
            }
        }

        return results
    }

    /**
     * Sinaliza encerramento do stream (EOF / desconexão física).
     * Qualquer linha parcial sem `LF` é descartada sem emissão e todo o estado interno é limpo.
     */
    fun onStreamClosed(): List<SerialFrameResult> {
        reset()
        return emptyList()
    }

    /**
     * Limpa completamente o buffer acumulado e eventuais estados de `CR` pendente ou overflow.
     */
    fun reset() {
        if (length > 0) {
            buffer.fill(0, 0, length)
        }
        length = 0
        pendingCr = false
        discardingOversizedLine = false
    }

    private fun enterOverflow(results: MutableList<SerialFrameResult>) {
        if (length > 0) {
            buffer.fill(0, 0, length)
        }
        length = 0
        pendingCr = false
        discardingOversizedLine = true
        results.add(
            SerialFrameResult.Rejected(
                error = SerialFrameDecodeError.FRAME_TOO_LARGE,
                maxLineBytes = maxLineBytes,
                sanitizedReason = "Linha serial excedeu o limite configurado de $maxLineBytes bytes; descartando até o próximo LF",
            ),
        )
    }
}
