package br.edu.pulseirasos.android.core.ble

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
}
