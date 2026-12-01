package br.edu.pulseirasos.android.core.ble

import br.edu.pulseirasos.android.core.serial.SerialFramingDefaults
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

enum class BleCodecError {
    EMPTY_PAYLOAD,
    PAYLOAD_TOO_SMALL,
    PAYLOAD_TOO_LARGE,
    INVALID_UTF8,
    MALFORMED_SYNTAX,
    UNEXPECTED_CHARACTERISTIC_ROLE,
    UNKNOWN_MESSAGE_TYPE,
    UNSUPPORTED_PROTOCOL_VERSION,
    MISSING_REQUIRED_FIELD,
    INVALID_FIELD_VALUE,
    PROHIBITED_LOCATION_FIELD,
}

sealed interface BleDecodeResult {
    data class SosEventDecoded(val payload: BleSosEventPayload) : BleDecodeResult
    data class DeviceStatusDecoded(val payload: BleDeviceStatusPayload) : BleDecodeResult
    data class Rejected(val error: BleCodecError, val sanitizedReason: String) : BleDecodeResult
}

/**
 * Abstração substituível de parser/codec de mensagens da pulseira (`v1.2 §4.4`, `§16` e ADR SPP).
 * Desacoplada de UI, Room e Android Framework (zero `android.*` ou `org.json.*`).
 */
interface BlePacketCodec {
    val codecIdentifier: String

    /**
     * Decodifica um quadro de entrada completo já desenquadrado da camada serial SPP (sem `LF`/`CRLF`),
     * roteando exclusivamente pelo campo JSON `"message_type"`, sem depender de características GATT.
     */
    fun decodeInboundFrame(rawBytes: ByteArray): BleDecodeResult

    /**
     * Decodificador legado acoplado a [BleCharacteristicRole] para compatibilidade temporária com o
     * adaptador BLE GATT durante a migração para Bluetooth Classic SPP.
     */
    fun decodeNotification(role: BleCharacteristicRole, rawBytes: ByteArray): BleDecodeResult

    fun encodeAck(command: BleAckCommand): Result<ByteArray>

    /** Utilitários usados exclusivamente por testes unitários e pelo simulador explícito DEMO/MOCK. */
    fun encodeSosEventFrame(payload: BleSosEventPayload): ByteArray
    fun encodeDeviceStatusFrame(payload: BleDeviceStatusPayload): ByteArray
}

/**
 * Codec de referência baseado em envelope JSON UTF-8 plano (`v1.2 §3.5`, `§16` e ADR SPP).
 *
 * Mantém dois limites distintos de payload:
 * - [maxPayloadBytes] (`244` bytes): contrato legado de características BLE GATT.
 * - [maxSerialPayloadBytes] (`256` bytes provisórios): limite padrão de quadros seriais SPP
 *   (sujeito à validação com o firmware e buffers UART/SRAM reais do Arduino UNO R3).
 *
 * Implementa validação determinística sem `org.json` (evitando stubs do `android.jar` em testes JVM).
 */
class ReferenceJsonBlePacketCodec(
    private val supportedProtocolVersion: Int = BleProtocol.SUPPORTED_PROTOCOL_VERSION,
    private val minPayloadBytes: Int = BleProtocol.MIN_PAYLOAD_BYTES,
    private val maxPayloadBytes: Int = BleProtocol.MAX_PAYLOAD_BYTES,
    private val maxSerialPayloadBytes: Int = SerialFramingDefaults.PROVISIONAL_DEFAULT_MAX_LINE_BYTES,
) : BlePacketCodec {

    init {
        require(minPayloadBytes > 0) { "minPayloadBytes deve ser positivo ($minPayloadBytes)" }
        require(maxPayloadBytes >= minPayloadBytes) {
            "maxPayloadBytes ($maxPayloadBytes) deve ser >= minPayloadBytes ($minPayloadBytes)"
        }
        require(maxSerialPayloadBytes >= minPayloadBytes) {
            "maxSerialPayloadBytes ($maxSerialPayloadBytes) deve ser >= minPayloadBytes ($minPayloadBytes)"
        }
    }

    override val codecIdentifier: String = "REF_UTF8_JSON_V1_PENDING_FIRMWARE"

    override fun decodeInboundFrame(rawBytes: ByteArray): BleDecodeResult {
        val envelope = when (val parsed = parseInboundEnvelope(rawBytes, maxAllowedBytes = maxSerialPayloadBytes)) {
            is ParsedInboundEnvelope.Invalid -> return parsed.rejected
            is ParsedInboundEnvelope.Valid -> parsed
        }

        return when (envelope.messageType) {
            BleProtocol.MSG_TYPE_SOS_TRIGGER -> decodeSosEventFields(envelope.version, envelope.fields)
            BleProtocol.MSG_TYPE_DEVICE_STATUS -> decodeDeviceStatusFields(envelope.version, envelope.fields)
            BleProtocol.MSG_TYPE_ACK -> BleDecodeResult.Rejected(
                BleCodecError.UNKNOWN_MESSAGE_TYPE,
                "ACK é mensagem exclusiva de saída (Android -> Pulseira) e não é aceito na entrada",
            )
            else -> BleDecodeResult.Rejected(
                BleCodecError.UNKNOWN_MESSAGE_TYPE,
                "message_type desconhecido na entrada (${envelope.messageType})",
            )
        }
    }

    override fun decodeNotification(role: BleCharacteristicRole, rawBytes: ByteArray): BleDecodeResult {
        if (role == BleCharacteristicRole.APP_COMMAND) {
            return BleDecodeResult.Rejected(
                BleCodecError.UNEXPECTED_CHARACTERISTIC_ROLE,
                "APP_COMMAND é somente escrita (Android -> Pulseira)",
            )
        }

        val envelope = when (val parsed = parseInboundEnvelope(rawBytes, maxAllowedBytes = maxPayloadBytes)) {
            is ParsedInboundEnvelope.Invalid -> return parsed.rejected
            is ParsedInboundEnvelope.Valid -> parsed
        }

        return when (role) {
            BleCharacteristicRole.SOS_EVENT -> {
                if (envelope.messageType != BleProtocol.MSG_TYPE_SOS_TRIGGER) {
                    BleDecodeResult.Rejected(
                        BleCodecError.UNKNOWN_MESSAGE_TYPE,
                        "message_type inesperado em SOS_EVENT (${envelope.messageType})",
                    )
                } else {
                    decodeSosEventFields(envelope.version, envelope.fields)
                }
            }
            BleCharacteristicRole.DEVICE_STATUS -> {
                if (envelope.messageType != BleProtocol.MSG_TYPE_DEVICE_STATUS) {
                    BleDecodeResult.Rejected(
                        BleCodecError.UNKNOWN_MESSAGE_TYPE,
                        "message_type inesperado em DEVICE_STATUS (${envelope.messageType})",
                    )
                } else {
                    decodeDeviceStatusFields(envelope.version, envelope.fields)
                }
            }
            BleCharacteristicRole.APP_COMMAND -> BleDecodeResult.Rejected(
                BleCodecError.UNEXPECTED_CHARACTERISTIC_ROLE,
                "Papel inesperado",
            )
        }
    }

    private sealed interface ParsedInboundEnvelope {
        data class Valid(
            val version: Int,
            val messageType: String,
            val fields: Map<String, FlatJsonValue>,
        ) : ParsedInboundEnvelope

        data class Invalid(val rejected: BleDecodeResult.Rejected) : ParsedInboundEnvelope
    }

    private fun parseInboundEnvelope(rawBytes: ByteArray, maxAllowedBytes: Int): ParsedInboundEnvelope {
        if (rawBytes.isEmpty()) {
            return ParsedInboundEnvelope.Invalid(
                BleDecodeResult.Rejected(BleCodecError.EMPTY_PAYLOAD, "Payload vazio"),
            )
        }
        if (rawBytes.size < minPayloadBytes) {
            return ParsedInboundEnvelope.Invalid(
                BleDecodeResult.Rejected(
                    BleCodecError.PAYLOAD_TOO_SMALL,
                    "Payload menor que o mínimo (${rawBytes.size} < $minPayloadBytes bytes)",
                ),
            )
        }
        if (rawBytes.size > maxAllowedBytes) {
            return ParsedInboundEnvelope.Invalid(
                BleDecodeResult.Rejected(
                    BleCodecError.PAYLOAD_TOO_LARGE,
                    "Payload excede o limite de $maxAllowedBytes bytes (${rawBytes.size} bytes)",
                ),
            )
        }

        val text = decodeStrictUtf8(rawBytes)
            ?: return ParsedInboundEnvelope.Invalid(
                BleDecodeResult.Rejected(BleCodecError.INVALID_UTF8, "Bytes não formam UTF-8 válido"),
            )

        val fields = FlatJsonParser.parseObject(text)
            ?: return ParsedInboundEnvelope.Invalid(
                BleDecodeResult.Rejected(BleCodecError.MALFORMED_SYNTAX, "Estrutura sintática JSON do pacote inválida"),
            )

        if (fields.keys.any { it.lowercase() in PROHIBITED_GEO_KEYS }) {
            return ParsedInboundEnvelope.Invalid(
                BleDecodeResult.Rejected(
                    BleCodecError.PROHIBITED_LOCATION_FIELD,
                    "Pacote rejeitado: transporte de coordenadas pela pulseira é proibido na arquitetura v1.2",
                ),
            )
        }

        val versionVal = fields["protocol_version"]
            ?: return ParsedInboundEnvelope.Invalid(
                BleDecodeResult.Rejected(BleCodecError.MISSING_REQUIRED_FIELD, "Campo protocol_version ausente"),
            )
        val versionLong = (versionVal as? FlatJsonValue.LongVal)?.value
            ?: return ParsedInboundEnvelope.Invalid(
                BleDecodeResult.Rejected(BleCodecError.INVALID_FIELD_VALUE, "protocol_version deve ser inteiro"),
            )
        if (versionLong != supportedProtocolVersion.toLong()) {
            return ParsedInboundEnvelope.Invalid(
                BleDecodeResult.Rejected(
                    BleCodecError.UNSUPPORTED_PROTOCOL_VERSION,
                    "Versão de protocolo incompatível ($versionLong != $supportedProtocolVersion)",
                ),
            )
        }

        val messageTypeVal = fields["message_type"]
            ?: return ParsedInboundEnvelope.Invalid(
                BleDecodeResult.Rejected(BleCodecError.MISSING_REQUIRED_FIELD, "Campo message_type ausente"),
            )
        val messageType = (messageTypeVal as? FlatJsonValue.StringVal)?.value
            ?: return ParsedInboundEnvelope.Invalid(
                BleDecodeResult.Rejected(BleCodecError.INVALID_FIELD_VALUE, "Campo message_type deve ser string"),
            )

        return ParsedInboundEnvelope.Valid(
            version = versionLong.toInt(),
            messageType = messageType,
            fields = fields,
        )
    }

    private fun decodeSosEventFields(
        version: Int,
        fields: Map<String, FlatJsonValue>,
    ): BleDecodeResult {
        val deviceId = (fields["device_id"] as? FlatJsonValue.StringVal)?.value?.trim()
            ?: return BleDecodeResult.Rejected(BleCodecError.MISSING_REQUIRED_FIELD, "Campo device_id ausente")
        val eventId = (fields["event_id"] as? FlatJsonValue.StringVal)?.value?.trim()
            ?: return BleDecodeResult.Rejected(BleCodecError.MISSING_REQUIRED_FIELD, "Campo event_id ausente")
        val sequenceVal = fields["sequence"]
            ?: return BleDecodeResult.Rejected(BleCodecError.MISSING_REQUIRED_FIELD, "Campo sequence ausente")
        val sequence = (sequenceVal as? FlatJsonValue.LongVal)?.value
            ?: return BleDecodeResult.Rejected(BleCodecError.INVALID_FIELD_VALUE, "Campo sequence deve ser inteiro")

        if (deviceId.isEmpty() || deviceId.length > BleProtocol.MAX_IDENTIFIER_LENGTH) {
            return BleDecodeResult.Rejected(BleCodecError.INVALID_FIELD_VALUE, "device_id vazio ou excede limite")
        }
        if (eventId.isEmpty() || eventId.length > BleProtocol.MAX_IDENTIFIER_LENGTH) {
            return BleDecodeResult.Rejected(BleCodecError.INVALID_FIELD_VALUE, "event_id vazio ou excede limite")
        }
        if (sequence < 0L) {
            return BleDecodeResult.Rejected(BleCodecError.INVALID_FIELD_VALUE, "sequence negativo inválido")
        }

        return BleDecodeResult.SosEventDecoded(
            BleSosEventPayload(
                protocolVersion = version,
                deviceId = deviceId,
                eventId = eventId,
                sequence = sequence,
            ),
        )
    }

    private fun decodeDeviceStatusFields(
        version: Int,
        fields: Map<String, FlatJsonValue>,
    ): BleDecodeResult {
        val deviceId = (fields["device_id"] as? FlatJsonValue.StringVal)?.value?.trim()
            ?: return BleDecodeResult.Rejected(BleCodecError.MISSING_REQUIRED_FIELD, "Campo device_id ausente")
        val operationalState = (fields["state"] as? FlatJsonValue.StringVal)?.value?.trim()
            ?: return BleDecodeResult.Rejected(BleCodecError.MISSING_REQUIRED_FIELD, "Campo state ausente")

        if (deviceId.isEmpty() || deviceId.length > BleProtocol.MAX_IDENTIFIER_LENGTH) {
            return BleDecodeResult.Rejected(BleCodecError.INVALID_FIELD_VALUE, "device_id inválido em DEVICE_STATUS")
        }
        if (operationalState.isEmpty() || operationalState.length > BleProtocol.MAX_IDENTIFIER_LENGTH) {
            return BleDecodeResult.Rejected(BleCodecError.INVALID_FIELD_VALUE, "state inválido em DEVICE_STATUS")
        }

        val firmwareVersion = when (val fw = fields["firmware_version"]) {
            null, FlatJsonValue.NullVal -> null
            is FlatJsonValue.StringVal -> {
                val trimmed = fw.value.trim()
                if (trimmed.length > BleProtocol.MAX_IDENTIFIER_LENGTH) {
                    return BleDecodeResult.Rejected(BleCodecError.INVALID_FIELD_VALUE, "firmware_version excede limite")
                }
                trimmed.takeIf { it.isNotEmpty() }
            }
            else -> return BleDecodeResult.Rejected(BleCodecError.INVALID_FIELD_VALUE, "firmware_version inválido")
        }

        val battery = when (val bat = fields["battery_pct"]) {
            null, FlatJsonValue.NullVal -> null
            is FlatJsonValue.LongVal -> {
                if (bat.value !in 0L..100L) {
                    return BleDecodeResult.Rejected(BleCodecError.INVALID_FIELD_VALUE, "battery_pct fora de [0, 100]")
                }
                bat.value.toInt()
            }
            else -> return BleDecodeResult.Rejected(BleCodecError.INVALID_FIELD_VALUE, "battery_pct deve ser inteiro")
        }

        return BleDecodeResult.DeviceStatusDecoded(
            BleDeviceStatusPayload(
                protocolVersion = version,
                deviceId = deviceId,
                operationalState = operationalState,
                firmwareVersion = firmwareVersion,
                batteryPercentage = battery,
            ),
        )
    }

    override fun encodeAck(command: BleAckCommand): Result<ByteArray> {
        val cleanEventId = command.eventId.trim()
        if (cleanEventId.isEmpty() || cleanEventId.length > BleProtocol.MAX_IDENTIFIER_LENGTH) {
            return Result.failure(IllegalArgumentException("eventId inválido para ACK BLE"))
        }
        if (command.protocolVersion != supportedProtocolVersion) {
            return Result.failure(IllegalArgumentException("Versão de protocolo inválida para ACK BLE"))
        }
        val json = buildString {
            append('{')
            append("\"protocol_version\":").append(command.protocolVersion).append(',')
            append("\"message_type\":\"").append(BleProtocol.MSG_TYPE_ACK).append("\",")
            append("\"event_id\":\"").append(escapeJson(cleanEventId)).append("\",")
            append("\"ack_status\":\"").append(command.status.name).append('"')
            append('}')
        }
        val bytes = json.toByteArray(StandardCharsets.UTF_8)
        if (bytes.size > maxPayloadBytes) {
            return Result.failure(IllegalArgumentException("Payload ACK excede limite GATT ($maxPayloadBytes bytes)"))
        }
        return Result.success(bytes)
    }

    override fun encodeSosEventFrame(payload: BleSosEventPayload): ByteArray {
        val json = buildString {
            append('{')
            append("\"protocol_version\":").append(payload.protocolVersion).append(',')
            append("\"message_type\":\"").append(BleProtocol.MSG_TYPE_SOS_TRIGGER).append("\",")
            append("\"device_id\":\"").append(escapeJson(payload.deviceId)).append("\",")
            append("\"event_id\":\"").append(escapeJson(payload.eventId)).append("\",")
            append("\"sequence\":").append(payload.sequence)
            append('}')
        }
        return json.toByteArray(StandardCharsets.UTF_8)
    }

    override fun encodeDeviceStatusFrame(payload: BleDeviceStatusPayload): ByteArray {
        val json = buildString {
            append('{')
            append("\"protocol_version\":").append(payload.protocolVersion).append(',')
            append("\"message_type\":\"").append(BleProtocol.MSG_TYPE_DEVICE_STATUS).append("\",")
            append("\"device_id\":\"").append(escapeJson(payload.deviceId)).append("\",")
            append("\"state\":\"").append(escapeJson(payload.operationalState)).append('"')
            if (payload.firmwareVersion != null) {
                append(",\"firmware_version\":\"").append(escapeJson(payload.firmwareVersion)).append('"')
            }
            if (payload.batteryPercentage != null) {
                append(",\"battery_pct\":").append(payload.batteryPercentage)
            }
            append('}')
        }
        return json.toByteArray(StandardCharsets.UTF_8)
    }

    private fun decodeStrictUtf8(bytes: ByteArray): String? {
        val decoder = StandardCharsets.UTF_8
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            null
        }
    }

    private fun escapeJson(value: String): String = buildString(value.length) {
        for (ch in value) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        append("\\u")
                        append(ch.code.toString(16).padStart(4, '0'))
                    } else {
                        append(ch)
                    }
                }
            }
        }
    }

    private sealed interface FlatJsonValue {
        data class StringVal(val value: String) : FlatJsonValue
        data class LongVal(val value: Long) : FlatJsonValue
        data class DecimalOrBigNumberVal(val raw: String) : FlatJsonValue
        data class BoolVal(val value: Boolean) : FlatJsonValue
        data object NullVal : FlatJsonValue
    }

    /**
     * Parser JSON plano determinístico conforme RFC 8259 (apenas objetos planos) para envelopes
     * da pulseira sem dependência de bibliotecas externas nem de `org.json.JSONObject`
     * (stub no `android.jar` durante testes unitários JVM).
     */
    private object FlatJsonParser {
        fun parseObject(src: String): Map<String, FlatJsonValue>? {
            var idx = skipWs(src, 0)
            if (idx >= src.length || src[idx] != '{') return null
            idx = skipWs(src, idx + 1)
            val result = LinkedHashMap<String, FlatJsonValue>()

            if (idx < src.length && src[idx] == '}') {
                idx = skipWs(src, idx + 1)
                return if (idx == src.length) result else null
            }

            while (idx < src.length) {
                val (key, afterKey) = readString(src, idx) ?: return null
                if (result.containsKey(key)) return null // chaves duplicadas rejeitadas
                idx = skipWs(src, afterKey)
                if (idx >= src.length || src[idx] != ':') return null
                idx = skipWs(src, idx + 1)
                val (value, afterVal) = readValue(src, idx) ?: return null
                result[key] = value
                idx = skipWs(src, afterVal)
                if (idx >= src.length) return null
                if (src[idx] == '}') {
                    idx = skipWs(src, idx + 1)
                    return if (idx == src.length) result else null
                }
                if (src[idx] != ',') return null
                idx = skipWs(src, idx + 1)
                if (idx >= src.length || src[idx] != '"') return null // vírgula pendente rejeitada
            }
            return null
        }

        private fun isJsonWhitespace(c: Char): Boolean =
            c == ' ' || c == '\t' || c == '\n' || c == '\r'

        private fun skipWs(s: String, start: Int): Int {
            var i = start
            while (i < s.length && isJsonWhitespace(s[i])) i++
            return i
        }

        private fun readString(s: String, start: Int): Pair<String, Int>? {
            if (start >= s.length || s[start] != '"') return null
            val sb = StringBuilder()
            var i = start + 1
            while (i < s.length) {
                val c = s[i]
                if (c == '"') return sb.toString() to (i + 1)
                if (c.code < 0x20) return null // caracteres de controle não escapados proibidos na RFC 8259
                if (c == '\\') {
                    i += 1
                    if (i >= s.length) return null
                    when (val esc = s[i]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            val codeUnit = parseHex4(s, i + 1) ?: return null
                            i += 4
                            if (codeUnit in 0xD800..0xDBFF) {
                                // High surrogate exige low surrogate imediato via \uXXXX
                                if (i + 6 >= s.length || s[i + 1] != '\\' || s[i + 2] != 'u') {
                                    return null
                                }
                                val lowUnit = parseHex4(s, i + 3) ?: return null
                                if (lowUnit !in 0xDC00..0xDFFF) return null
                                sb.append(codeUnit.toChar())
                                sb.append(lowUnit.toChar())
                                i += 6
                            } else if (codeUnit in 0xDC00..0xDFFF) {
                                // Low surrogate isolado é inválido em Unicode/JSON
                                return null
                            } else {
                                sb.append(codeUnit.toChar())
                            }
                        }
                        else -> return null
                    }
                } else if (c.isHighSurrogate()) {
                    if (i + 1 >= s.length || !s[i + 1].isLowSurrogate()) return null
                    sb.append(c)
                    sb.append(s[i + 1])
                    i += 1
                } else if (c.isLowSurrogate()) {
                    return null
                } else {
                    sb.append(c)
                }
                i += 1
            }
            return null
        }

        private fun parseHex4(s: String, start: Int): Int? {
            if (start + 4 > s.length) return null
            var acc = 0
            for (offset in 0 until 4) {
                val digit = hexValue(s[start + offset])
                if (digit < 0) return null
                acc = (acc shl 4) or digit
            }
            return acc
        }

        private fun hexValue(c: Char): Int = when (c) {
            in '0'..'9' -> c.code - '0'.code
            in 'a'..'f' -> c.code - 'a'.code + 10
            in 'A'..'F' -> c.code - 'A'.code + 10
            else -> -1
        }

        private fun readValue(s: String, start: Int): Pair<FlatJsonValue, Int>? {
            if (start >= s.length) return null
            return when (s[start]) {
                '"' -> readString(s, start)?.let { (v, next) -> FlatJsonValue.StringVal(v) to next }
                't' -> if (s.regionMatches(start, "true", 0, 4) && isValueTerminator(s, start + 4)) {
                    FlatJsonValue.BoolVal(true) to (start + 4)
                } else {
                    null
                }
                'f' -> if (s.regionMatches(start, "false", 0, 5) && isValueTerminator(s, start + 5)) {
                    FlatJsonValue.BoolVal(false) to (start + 5)
                } else {
                    null
                }
                'n' -> if (s.regionMatches(start, "null", 0, 4) && isValueTerminator(s, start + 4)) {
                    FlatJsonValue.NullVal to (start + 4)
                } else {
                    null
                }
                '-', in '0'..'9' -> readNumber(s, start)
                else -> null
            }
        }

        private fun readNumber(s: String, start: Int): Pair<FlatJsonValue, Int>? {
            var i = start
            if (s[i] == '-') i++
            if (i >= s.length) return null

            if (s[i] == '0') {
                i++
                // Zeros à esquerda (ex.: 00, 01, -01) são proibidos pela RFC 8259
                if (i < s.length && s[i] in '0'..'9') return null
            } else if (s[i] in '1'..'9') {
                i++
                while (i < s.length && s[i] in '0'..'9') i++
            } else {
                return null
            }

            var isIntegerLexeme = true
            if (i < s.length && s[i] == '.') {
                isIntegerLexeme = false
                i++
                if (i >= s.length || s[i] !in '0'..'9') return null
                while (i < s.length && s[i] in '0'..'9') i++
            }

            if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
                isIntegerLexeme = false
                i++
                if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
                if (i >= s.length || s[i] !in '0'..'9') return null
                while (i < s.length && s[i] in '0'..'9') i++
            }

            if (!isValueTerminator(s, i)) return null
            val raw = s.substring(start, i)
            val parsedValue = if (isIntegerLexeme) {
                raw.toLongOrNull()?.let { FlatJsonValue.LongVal(it) }
                    ?: FlatJsonValue.DecimalOrBigNumberVal(raw)
            } else {
                FlatJsonValue.DecimalOrBigNumberVal(raw)
            }
            return parsedValue to i
        }

        private fun isValueTerminator(s: String, idx: Int): Boolean =
            idx < s.length && (s[idx] == ',' || s[idx] == '}' || isJsonWhitespace(s[idx]))
    }

    companion object {
        private val PROHIBITED_GEO_KEYS: Set<String> = setOf(
            "lat",
            "lng",
            "lon",
            "latitude",
            "longitude",
            "hdop",
            "satellites",
            "fix_type",
            "gps_location",
            "gnss",
        )
    }
}
