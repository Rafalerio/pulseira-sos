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
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
    }

    private sealed interface FlatJsonValue {
        data class StringVal(val value: String) : FlatJsonValue
        data class LongVal(val value: Long) : FlatJsonValue
        data class BoolVal(val value: Boolean) : FlatJsonValue
        data object NullVal : FlatJsonValue
    }

    /**
     * Parser JSON plano determinístico para envelopes BLE sem dependência de bibliotecas externas
     * nem de `org.json.JSONObject` (stub no `android.jar` durante testes unitários locais).
     */
    private object FlatJsonParser {
        fun parseObject(src: String): Map<String, FlatJsonValue>? {
            val s = src.trim()
            if (s.length < 2 || s.first() != '{' || s.last() != '}') return null
            var idx = 1
            val end = s.length - 1
            val result = LinkedHashMap<String, FlatJsonValue>()

            idx = skipWs(s, idx, end)
            if (idx == end) return result

            while (idx < end) {
                idx = skipWs(s, idx, end)
                val (key, afterKey) = readString(s, idx, end) ?: return null
                if (result.containsKey(key)) return null // chaves duplicadas rejeitadas
                idx = skipWs(s, afterKey, end)
                if (idx >= end || s[idx] != ':') return null
                idx = skipWs(s, idx + 1, end)
                val (value, afterVal) = readValue(s, idx, end) ?: return null
                result[key] = value
                idx = skipWs(s, afterVal, end)
                if (idx == end) break
                if (s[idx] != ',') return null
                idx += 1
                idx = skipWs(s, idx, end)
                if (idx == end) return null // vírgula pendente no fim é inválida em JSON
            }
            return result
        }

        private fun skipWs(s: String, start: Int, end: Int): Int {
            var i = start
            while (i < end && s[i].isWhitespace()) i++
            return i
        }

        private fun readString(s: String, start: Int, end: Int): Pair<String, Int>? {
            if (start >= end || s[start] != '"') return null
            val sb = StringBuilder()
            var i = start + 1
            while (i < end) {
                val c = s[i]
                if (c == '"') return sb.toString() to (i + 1)
                if (c < ' ') return null
                if (c == '\\') {
                    i += 1
                    if (i >= end) return null
                    when (val esc = s[i]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        else -> return null
                    }
                } else {
                    sb.append(c)
                }
                i += 1
            }
            return null
        }

        private fun readValue(s: String, start: Int, end: Int): Pair<FlatJsonValue, Int>? {
            if (start >= end) return null
            return when (val c = s[start]) {
                '"' -> readString(s, start, end)?.let { (v, next) -> FlatJsonValue.StringVal(v) to next }
                't' -> if (s.regionMatches(start, "true", 0, 4) && isDelimiter(s, start + 4, end)) {
                    FlatJsonValue.BoolVal(true) to (start + 4)
                } else {
                    null
                }
                'f' -> if (s.regionMatches(start, "false", 0, 5) && isDelimiter(s, start + 5, end)) {
                    FlatJsonValue.BoolVal(false) to (start + 5)
                } else {
                    null
                }
                'n' -> if (s.regionMatches(start, "null", 0, 4) && isDelimiter(s, start + 4, end)) {
                    FlatJsonValue.NullVal to (start + 4)
                } else {
                    null
                }
                '-', in '0'..'9' -> {
                    var i = start
                    if (s[i] == '-') i++
                    if (i >= end || !s[i].isDigit()) return null
                    while (i < end && s[i].isDigit()) i++
                    if (!isDelimiter(s, i, end)) return null
                    val parsed = s.substring(start, i).toLongOrNull() ?: return null
                    FlatJsonValue.LongVal(parsed) to i
                }
                else -> null
            }
        }

        private fun isDelimiter(s: String, idx: Int, end: Int): Boolean =
            idx == end || s[idx] == ',' || s[idx].isWhitespace()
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
