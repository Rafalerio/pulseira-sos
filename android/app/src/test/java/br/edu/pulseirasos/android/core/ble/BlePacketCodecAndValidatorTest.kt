package br.edu.pulseirasos.android.core.ble

import br.edu.pulseirasos.android.core.serial.SerialFrameDecoder
import br.edu.pulseirasos.android.core.serial.SerialFrameEncodeResult
import br.edu.pulseirasos.android.core.serial.SerialFrameEncoder
import br.edu.pulseirasos.android.core.serial.SerialFrameResult
import br.edu.pulseirasos.android.core.serial.SerialFramingDefaults
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class BlePacketCodecAndValidatorTest {

    private val codec = ReferenceJsonBlePacketCodec()
    private val validator = BlePacketValidator()

    @Test
    fun `decodes valid SOS_EVENT and encodes correlated ACK without any coordinate fields`() {
        val original = BleSosEventPayload(
            protocolVersion = 1,
            deviceId = "WRIST-001",
            eventId = "a8f31c92-unique-id",
            sequence = 41L,
        )
        val wireBytes = codec.encodeSosEventFrame(original)
        val wireText = String(wireBytes, StandardCharsets.UTF_8)
        assertFalse(wireText.contains("lat"))
        assertFalse(wireText.contains("lng"))

        val decoded = codec.decodeNotification(BleCharacteristicRole.SOS_EVENT, wireBytes)
        assertTrue(decoded is BleDecodeResult.SosEventDecoded)
        assertEquals(original, (decoded as BleDecodeResult.SosEventDecoded).payload)

        val ackBytes = codec.encodeAck(
            BleAckCommand(
                protocolVersion = 1,
                eventId = "a8f31c92-unique-id",
                status = BleAckStatus.LOCAL_PERSISTED,
            ),
        ).getOrThrow()
        val ackJson = String(ackBytes, StandardCharsets.UTF_8)
        assertTrue(ackJson.contains("\"message_type\":\"ACK\""))
        assertTrue(ackJson.contains("\"event_id\":\"a8f31c92-unique-id\""))
        assertTrue(ackJson.contains("\"ack_status\":\"LOCAL_PERSISTED\""))
    }

    @Test
    fun `decodes DEVICE_STATUS both with optional battery omitted and with valid battery`() {
        val noBattery = BleDeviceStatusPayload(
            protocolVersion = 1,
            deviceId = "WRIST-001",
            operationalState = "READY",
            firmwareVersion = "0.3.0",
            batteryPercentage = null,
        )
        val res1 = codec.decodeNotification(
            BleCharacteristicRole.DEVICE_STATUS,
            codec.encodeDeviceStatusFrame(noBattery),
        )
        assertTrue(res1 is BleDecodeResult.DeviceStatusDecoded)
        assertNull((res1 as BleDecodeResult.DeviceStatusDecoded).payload.batteryPercentage)

        val withBattery = noBattery.copy(batteryPercentage = 84)
        val res2 = codec.decodeNotification(
            BleCharacteristicRole.DEVICE_STATUS,
            codec.encodeDeviceStatusFrame(withBattery),
        )
        assertEquals(84, (res2 as BleDecodeResult.DeviceStatusDecoded).payload.batteryPercentage)
    }

    @Test
    fun `rejects malformed, empty, oversized, invalid UTF-8, incompatible version and prohibited location fields`() {
        // Vazio e curto demais
        assertEquals(
            BleCodecError.EMPTY_PAYLOAD,
            (codec.decodeNotification(BleCharacteristicRole.SOS_EVENT, ByteArray(0)) as BleDecodeResult.Rejected).error,
        )
        assertEquals(
            BleCodecError.PAYLOAD_TOO_SMALL,
            (codec.decodeNotification(BleCharacteristicRole.SOS_EVENT, "{}".toByteArray()) as BleDecodeResult.Rejected).error,
        )

        // Maior que o limite GATT configurado
        val huge = ByteArray(300) { 'a'.code.toByte() }
        assertEquals(
            BleCodecError.PAYLOAD_TOO_LARGE,
            (codec.decodeNotification(BleCharacteristicRole.SOS_EVENT, huge) as BleDecodeResult.Rejected).error,
        )

        // UTF-8 inválido
        val badUtf8 = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0xFD.toByte(), 0, 1, 2, 3, 4, 5)
        assertEquals(
            BleCodecError.INVALID_UTF8,
            (codec.decodeNotification(BleCharacteristicRole.SOS_EVENT, badUtf8) as BleDecodeResult.Rejected).error,
        )

        // JSON truncado / malformado
        val malformed = "{\"protocol_version\":1,\"message_type\":\"SOS_TRIGGER\"".toByteArray()
        assertEquals(
            BleCodecError.MALFORMED_SYNTAX,
            (codec.decodeNotification(BleCharacteristicRole.SOS_EVENT, malformed) as BleDecodeResult.Rejected).error,
        )

        // Versão incompatível
        val v99 = "{\"protocol_version\":99,\"message_type\":\"SOS_TRIGGER\",\"device_id\":\"W1\",\"event_id\":\"E1\",\"sequence\":1}".toByteArray()
        assertEquals(
            BleCodecError.UNSUPPORTED_PROTOCOL_VERSION,
            (codec.decodeNotification(BleCharacteristicRole.SOS_EVENT, v99) as BleDecodeResult.Rejected).error,
        )

        // Proibição arquitetural v1.2: pacote BLE tentando transportar coordenadas é bloqueado
        val withGeo = "{\"protocol_version\":1,\"message_type\":\"SOS_TRIGGER\",\"device_id\":\"W1\",\"event_id\":\"E1\",\"sequence\":1,\"latitude\":-23}".toByteArray()
        assertEquals(
            BleCodecError.PROHIBITED_LOCATION_FIELD,
            (codec.decodeNotification(BleCharacteristicRole.SOS_EVENT, withGeo) as BleDecodeResult.Rejected).error,
        )

        // Sequência negativa
        val negSeq = "{\"protocol_version\":1,\"message_type\":\"SOS_TRIGGER\",\"device_id\":\"W1\",\"event_id\":\"E1\",\"sequence\":-5}".toByteArray()
        assertEquals(
            BleCodecError.INVALID_FIELD_VALUE,
            (codec.decodeNotification(BleCharacteristicRole.SOS_EVENT, negSeq) as BleDecodeResult.Rejected).error,
        )
    }

    @Test
    fun `BleGattConfig remains UNCONFIGURED without invented UUIDs and validates test fixtures`() {
        val defaultConfig = BleGattConfig(
            serviceUuidRaw = "UNCONFIGURED",
            sosEventCharUuidRaw = "UNCONFIGURED",
            deviceStatusCharUuidRaw = "",
            appCommandCharUuidRaw = null,
        )
        assertFalse(defaultConfig.isConfigured)
        assertTrue(defaultConfig.missingElementsSummary().contains("SOS_SERVICE"))

        // Fixture exclusiva de teste unitário (nunca usada em produção — v1.2 §16)
        val fixtureConfig = BleGattConfig(
            serviceUuidRaw = "00000001-0000-1000-8000-00805f9b34fb",
            sosEventCharUuidRaw = "00000002-0000-1000-8000-00805f9b34fb",
            deviceStatusCharUuidRaw = "00000003-0000-1000-8000-00805f9b34fb",
            appCommandCharUuidRaw = "00000004-0000-1000-8000-00805f9b34fb",
        )
        assertTrue(fixtureConfig.isConfigured)
    }

    @Test
    fun `validator enforces associated device, duplicate idempotency, and monotonic sequence`() {
        val payload = BleSosEventPayload(1, "WRIST-01", "evt-10", 10L)

        // Sem dispositivo associado
        val noAssoc = validator.validateSosEvent(payload, associatedDeviceId = null, isAlreadyPersistedEvent = false, lastAcceptedSequenceForDevice = null)
        assertEquals(BleValidationError.NO_ASSOCIATED_DEVICE, (noAssoc as SosPacketValidationOutcome.Rejected).error)

        // Dispositivo intruso
        val intruder = validator.validateSosEvent(payload, associatedDeviceId = "WRIST-OWNER", isAlreadyPersistedEvent = false, lastAcceptedSequenceForDevice = null)
        assertEquals(BleValidationError.UNASSOCIATED_DEVICE, (intruder as SosPacketValidationOutcome.Rejected).error)

        // Novo válido
        val valid = validator.validateSosEvent(payload, associatedDeviceId = "WRIST-01", isAlreadyPersistedEvent = false, lastAcceptedSequenceForDevice = 9L)
        assertTrue(valid is SosPacketValidationOutcome.ValidNewEvent)

        // Duplicado já persistido -> DuplicateEvent (para envio de ACK idempotente)
        val dup = validator.validateSosEvent(payload, associatedDeviceId = "WRIST-01", isAlreadyPersistedEvent = true, lastAcceptedSequenceForDevice = 10L)
        assertTrue(dup is SosPacketValidationOutcome.DuplicateEvent)

        // Novo eventId mas sequência regressiva ou igual -> rejeitado
        val regressive = validator.validateSosEvent(
            payload.copy(eventId = "evt-11", sequence = 10L),
            associatedDeviceId = "WRIST-01",
            isAlreadyPersistedEvent = false,
            lastAcceptedSequenceForDevice = 10L,
        )
        assertEquals(BleValidationError.NON_MONOTONIC_SEQUENCE, (regressive as SosPacketValidationOutcome.Rejected).error)
    }

    @Test
    fun `decodeInboundFrame decodes SOS_TRIGGER by message_type without GATT role`() {
        val raw = """{"protocol_version":1,"message_type":"SOS_TRIGGER","device_id":"PULSEIRA_001","event_id":"evt-000001","sequence":1}"""
            .toByteArray(StandardCharsets.UTF_8)

        val result = codec.decodeInboundFrame(raw)

        assertTrue(result is BleDecodeResult.SosEventDecoded)
        assertEquals(
            BleSosEventPayload(
                protocolVersion = 1,
                deviceId = "PULSEIRA_001",
                eventId = "evt-000001",
                sequence = 1L,
            ),
            (result as BleDecodeResult.SosEventDecoded).payload,
        )
    }

    @Test
    fun `decodeInboundFrame decodes DEVICE_STATUS with null, omitted, and numeric battery_pct`() {
        val withNullBattery =
            """{"protocol_version":1,"message_type":"DEVICE_STATUS","device_id":"PULSEIRA_001","state":"READY","firmware_version":"1.0","battery_pct":null}"""
                .toByteArray(StandardCharsets.UTF_8)
        val resNull = codec.decodeInboundFrame(withNullBattery)
        assertTrue(resNull is BleDecodeResult.DeviceStatusDecoded)
        assertEquals(
            BleDeviceStatusPayload(
                protocolVersion = 1,
                deviceId = "PULSEIRA_001",
                operationalState = "READY",
                firmwareVersion = "1.0",
                batteryPercentage = null,
            ),
            (resNull as BleDecodeResult.DeviceStatusDecoded).payload,
        )

        val withNumericBattery =
            """{"protocol_version":1,"message_type":"DEVICE_STATUS","device_id":"PULSEIRA_001","state":"READY","battery_pct":92}"""
                .toByteArray(StandardCharsets.UTF_8)
        val resNum = codec.decodeInboundFrame(withNumericBattery)
        assertTrue(resNum is BleDecodeResult.DeviceStatusDecoded)
        val payloadNum = (resNum as BleDecodeResult.DeviceStatusDecoded).payload
        assertNull(payloadNum.firmwareVersion)
        assertEquals(92, payloadNum.batteryPercentage)
    }

    @Test
    fun `decodeInboundFrame rejects unknown message_type and inbound ACK`() {
        val unknownType =
            """{"protocol_version":1,"message_type":"STATUS_QUERY","device_id":"PULSEIRA_001"}"""
                .toByteArray(StandardCharsets.UTF_8)
        val unknownResult = codec.decodeInboundFrame(unknownType) as BleDecodeResult.Rejected
        assertEquals(BleCodecError.UNKNOWN_MESSAGE_TYPE, unknownResult.error)

        val inboundAckLocal =
            """{"protocol_version":1,"message_type":"ACK","event_id":"evt-000001","ack_status":"LOCAL_PERSISTED"}"""
                .toByteArray(StandardCharsets.UTF_8)
        val ackResult1 = codec.decodeInboundFrame(inboundAckLocal) as BleDecodeResult.Rejected
        assertEquals(BleCodecError.UNKNOWN_MESSAGE_TYPE, ackResult1.error)

        val inboundAckDuplicate =
            """{"protocol_version":1,"message_type":"ACK","event_id":"evt-000001","ack_status":"DUPLICATE_PERSISTED"}"""
                .toByteArray(StandardCharsets.UTF_8)
        val ackResult2 = codec.decodeInboundFrame(inboundAckDuplicate) as BleDecodeResult.Rejected
        assertEquals(BleCodecError.UNKNOWN_MESSAGE_TYPE, ackResult2.error)
    }

    @Test
    fun `decodeInboundFrame rejects malformed JSON, duplicate keys, empty, invalid UTF-8, version mismatch, and missing fields`() {
        assertEquals(
            BleCodecError.EMPTY_PAYLOAD,
            (codec.decodeInboundFrame(ByteArray(0)) as BleDecodeResult.Rejected).error,
        )
        assertEquals(
            BleCodecError.PAYLOAD_TOO_SMALL,
            (codec.decodeInboundFrame("{}".toByteArray(StandardCharsets.UTF_8)) as BleDecodeResult.Rejected).error,
        )

        val badUtf8 = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0xFD.toByte(), 0x80.toByte(), 1, 2, 3, 4, 5)
        assertEquals(
            BleCodecError.INVALID_UTF8,
            (codec.decodeInboundFrame(badUtf8) as BleDecodeResult.Rejected).error,
        )

        val truncatedJson =
            """{"protocol_version":1,"message_type":"SOS_TRIGGER","device_id":"P1""""
                .toByteArray(StandardCharsets.UTF_8)
        assertEquals(
            BleCodecError.MALFORMED_SYNTAX,
            (codec.decodeInboundFrame(truncatedJson) as BleDecodeResult.Rejected).error,
        )

        val duplicateKeys =
            """{"protocol_version":1,"message_type":"SOS_TRIGGER","device_id":"P1","device_id":"P2","event_id":"e1","sequence":1}"""
                .toByteArray(StandardCharsets.UTF_8)
        assertEquals(
            BleCodecError.MALFORMED_SYNTAX,
            (codec.decodeInboundFrame(duplicateKeys) as BleDecodeResult.Rejected).error,
        )

        val wrongVersion =
            """{"protocol_version":2,"message_type":"SOS_TRIGGER","device_id":"PULSEIRA_001","event_id":"evt-1","sequence":1}"""
                .toByteArray(StandardCharsets.UTF_8)
        assertEquals(
            BleCodecError.UNSUPPORTED_PROTOCOL_VERSION,
            (codec.decodeInboundFrame(wrongVersion) as BleDecodeResult.Rejected).error,
        )

        // Campos obrigatórios ausentes
        val missingVersion =
            """{"message_type":"SOS_TRIGGER","device_id":"P1","event_id":"e1","sequence":1}"""
                .toByteArray(StandardCharsets.UTF_8)
        val missingType =
            """{"protocol_version":1,"device_id":"P1","event_id":"e1","sequence":1}"""
                .toByteArray(StandardCharsets.UTF_8)
        val missingEventId =
            """{"protocol_version":1,"message_type":"SOS_TRIGGER","device_id":"P1","sequence":1}"""
                .toByteArray(StandardCharsets.UTF_8)
        val missingState =
            """{"protocol_version":1,"message_type":"DEVICE_STATUS","device_id":"P1"}"""
                .toByteArray(StandardCharsets.UTF_8)

        assertEquals(BleCodecError.MISSING_REQUIRED_FIELD, (codec.decodeInboundFrame(missingVersion) as BleDecodeResult.Rejected).error)
        assertEquals(BleCodecError.MISSING_REQUIRED_FIELD, (codec.decodeInboundFrame(missingType) as BleDecodeResult.Rejected).error)
        assertEquals(BleCodecError.MISSING_REQUIRED_FIELD, (codec.decodeInboundFrame(missingEventId) as BleDecodeResult.Rejected).error)
        assertEquals(BleCodecError.MISSING_REQUIRED_FIELD, (codec.decodeInboundFrame(missingState) as BleDecodeResult.Rejected).error)
    }

    @Test
    fun `decodeInboundFrame enforces prohibited geo fields architectural rule`() {
        val geoKeys = listOf("lat", "lng", "lon", "latitude", "longitude", "hdop", "satellites", "fix_type", "gps_location", "gnss")
        for (geoKey in geoKeys) {
            val payload =
                """{"protocol_version":1,"message_type":"SOS_TRIGGER","device_id":"PULSEIRA_001","event_id":"evt-1","sequence":1,"$geoKey":-23}"""
                    .toByteArray(StandardCharsets.UTF_8)
            val result = codec.decodeInboundFrame(payload) as BleDecodeResult.Rejected
            assertEquals("Chave proibida $geoKey não bloqueada", BleCodecError.PROHIBITED_LOCATION_FIELD, result.error)
        }
    }

    @Test
    fun `decodeInboundFrame accepts valid 256-byte serial payload and rejects 257-byte while preserving 244-byte GATT limit`() {
        assertEquals(256, SerialFramingDefaults.PROVISIONAL_DEFAULT_MAX_LINE_BYTES)
        assertEquals(244, BleProtocol.MAX_PAYLOAD_BYTES)

        val deviceId50 = "PULSEIRA_SPP_" + "D".repeat(37)
        val state45 = "READY_STATE_" + "S".repeat(33)
        val fw42 = "1.0.0-UNO-" + "F".repeat(32)
        val json256 =
            """{"protocol_version":1,"message_type":"DEVICE_STATUS","device_id":"$deviceId50","state":"$state45","firmware_version":"$fw42","battery_pct":100}"""
        val bytes256 = json256.toByteArray(StandardCharsets.UTF_8)
        assertEquals(256, bytes256.size)

        // Serial aceita 256 bytes semanticamente válido
        val serialAccepted = codec.decodeInboundFrame(bytes256)
        assertTrue(serialAccepted is BleDecodeResult.DeviceStatusDecoded)
        val decoded256 = (serialAccepted as BleDecodeResult.DeviceStatusDecoded).payload
        assertEquals(deviceId50, decoded256.deviceId)
        assertEquals(state45, decoded256.operationalState)
        assertEquals(fw42, decoded256.firmwareVersion)
        assertEquals(100, decoded256.batteryPercentage)

        // Contrato GATT legado continua impondo 244 bytes sem alteração silenciosa
        val legacyRejected = codec.decodeNotification(BleCharacteristicRole.DEVICE_STATUS, bytes256) as BleDecodeResult.Rejected
        assertEquals(BleCodecError.PAYLOAD_TOO_LARGE, legacyRejected.error)

        // 257 bytes válido semanticamente excede limite serial de 256 bytes
        val fw43 = "1.0.0-UNO-" + "F".repeat(33)
        val json257 =
            """{"protocol_version":1,"message_type":"DEVICE_STATUS","device_id":"$deviceId50","state":"$state45","firmware_version":"$fw43","battery_pct":100}"""
        val bytes257 = json257.toByteArray(StandardCharsets.UTF_8)
        assertEquals(257, bytes257.size)

        val serialRejected = codec.decodeInboundFrame(bytes257) as BleDecodeResult.Rejected
        assertEquals(BleCodecError.PAYLOAD_TOO_LARGE, serialRejected.error)
    }

    @Test
    fun `legacy decodeNotification enforces characteristic roles and APP_COMMAND remains write-only`() {
        val statusFrame = codec.encodeDeviceStatusFrame(
            BleDeviceStatusPayload(1, "WRIST-01", "READY", "0.3.0", 75),
        )
        val sosFrame = codec.encodeSosEventFrame(
            BleSosEventPayload(1, "WRIST-01", "evt-99", 99L),
        )

        // APP_COMMAND rejeitado na leitura
        val appCmdRejected = codec.decodeNotification(BleCharacteristicRole.APP_COMMAND, sosFrame) as BleDecodeResult.Rejected
        assertEquals(BleCodecError.UNEXPECTED_CHARACTERISTIC_ROLE, appCmdRejected.error)

        // Papel trocado continua rejeitado no contrato GATT legado
        val wrongRole1 = codec.decodeNotification(BleCharacteristicRole.SOS_EVENT, statusFrame) as BleDecodeResult.Rejected
        val wrongRole2 = codec.decodeNotification(BleCharacteristicRole.DEVICE_STATUS, sosFrame) as BleDecodeResult.Rejected
        assertEquals(BleCodecError.UNKNOWN_MESSAGE_TYPE, wrongRole1.error)
        assertEquals(BleCodecError.UNKNOWN_MESSAGE_TYPE, wrongRole2.error)
    }

    @Test
    fun `encodeAck preserves exact JSON schema without LF or CR and integrates with serial framing`() {
        val ackLocal = codec.encodeAck(
            BleAckCommand(
                protocolVersion = 1,
                eventId = "evt-000001",
                status = BleAckStatus.LOCAL_PERSISTED,
            ),
        ).getOrThrow()
        val ackLocalText = String(ackLocal, StandardCharsets.UTF_8)
        assertEquals(
            """{"protocol_version":1,"message_type":"ACK","event_id":"evt-000001","ack_status":"LOCAL_PERSISTED"}""",
            ackLocalText,
        )
        assertFalse(ackLocal.contains(SerialFramingDefaults.LF_BYTE))
        assertFalse(ackLocal.contains(SerialFramingDefaults.CR_BYTE))

        val ackDup = codec.encodeAck(
            BleAckCommand(
                protocolVersion = 1,
                eventId = "evt-000001",
                status = BleAckStatus.DUPLICATE_PERSISTED,
            ),
        ).getOrThrow()
        assertEquals(
            """{"protocol_version":1,"message_type":"ACK","event_id":"evt-000001","ack_status":"DUPLICATE_PERSISTED"}""",
            String(ackDup, StandardCharsets.UTF_8),
        )

        // Integração limpa: SerialFrameDecoder -> BlePacketCodec.decodeInboundFrame e encodeAck -> SerialFrameEncoder
        val decoder = SerialFrameDecoder()
        val encoder = SerialFrameEncoder()
        val inboundWire = (
            """{"protocol_version":1,"message_type":"SOS_TRIGGER","device_id":"PULSEIRA_001","event_id":"evt-000001","sequence":1}""" +
                "\r\n"
            ).toByteArray(StandardCharsets.UTF_8)

        val frames = decoder.feed(inboundWire)
        val decoded = codec.decodeInboundFrame((frames.single() as SerialFrameResult.Frame).payload)
        assertTrue(decoded is BleDecodeResult.SosEventDecoded)

        val encodedWire = (encoder.encode(ackLocal) as SerialFrameEncodeResult.Encoded).framedBytes
        assertArrayEquals(ackLocal + byteArrayOf(SerialFramingDefaults.LF_BYTE), encodedWire)
    }
}
