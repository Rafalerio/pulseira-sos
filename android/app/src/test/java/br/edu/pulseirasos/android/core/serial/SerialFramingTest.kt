package br.edu.pulseirasos.android.core.serial

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class SerialFramingTest {

    @Test
    fun `01 decodes single complete message terminated by LF preserving exact bytes`() {
        val decoder = SerialFrameDecoder()
        val msg = """{"protocol_version":1,"message_type":"SOS_TRIGGER","device_id":"PULSEIRA_001","event_id":"evt-000001","sequence":1}"""
        val expectedBytes = msg.toByteArray(StandardCharsets.UTF_8)

        val results = decoder.feed(expectedBytes + byteArrayOf(SerialFramingDefaults.LF_BYTE))

        assertEquals(1, results.size)
        val frame = results.single() as SerialFrameResult.Frame
        assertArrayEquals(expectedBytes, frame.payload)
        assertFalse(decoder.hasPendingPartialLine)
    }

    @Test
    fun `02 decodes single complete message terminated by CRLF stripping CR and LF`() {
        val decoder = SerialFrameDecoder()
        val expectedBytes = """{"protocol_version":1,"message_type":"DEVICE_STATUS","state":"READY"}"""
            .toByteArray(StandardCharsets.UTF_8)

        val results = decoder.feed(
            expectedBytes + byteArrayOf(SerialFramingDefaults.CR_BYTE, SerialFramingDefaults.LF_BYTE),
        )

        assertEquals(1, results.size)
        assertArrayEquals(expectedBytes, (results.single() as SerialFrameResult.Frame).payload)

        // CRLF dividido entre duas leituras consecutivas + CR isolado preservado no conteúdo
        val part1 = "A\rB\r".toByteArray(StandardCharsets.US_ASCII)
        val part2 = "\n".toByteArray(StandardCharsets.US_ASCII)
        assertEquals(emptyList<SerialFrameResult>(), decoder.feed(part1))
        val splitResults = decoder.feed(part2)
        assertEquals(1, splitResults.size)
        assertArrayEquals(
            byteArrayOf('A'.code.toByte(), SerialFramingDefaults.CR_BYTE, 'B'.code.toByte()),
            (splitResults.single() as SerialFrameResult.Frame).payload,
        )
    }

    @Test
    fun `03 reassembles message fragmented across two feed calls`() {
        val decoder = SerialFrameDecoder()
        val full = """{"protocol_version":1,"event_id":"evt-02"}""".toByteArray(StandardCharsets.UTF_8)
        val wire = full + byteArrayOf(SerialFramingDefaults.LF_BYTE)

        val first = decoder.feed(wire.copyOfRange(0, 17))
        assertTrue(first.isEmpty())
        assertTrue(decoder.hasPendingPartialLine)

        val second = decoder.feed(wire.copyOfRange(17, wire.size))
        assertEquals(1, second.size)
        assertArrayEquals(full, (second.single() as SerialFrameResult.Frame).payload)
        assertFalse(decoder.hasPendingPartialLine)
    }

    @Test
    fun `04 reassembles message fragmented byte by byte`() {
        val decoder = SerialFrameDecoder()
        val expected = byteArrayOf(0x01, 0x7B, 0x22, 0x61, 0x22, 0x3A, 0x31, 0x7D, 0xFF.toByte())
        val wire = expected + byteArrayOf(SerialFramingDefaults.CR_BYTE, SerialFramingDefaults.LF_BYTE)

        val collected = mutableListOf<SerialFrameResult>()
        for (index in wire.indices) {
            collected += decoder.feed(byteArrayOf(wire[index]))
            if (index < wire.lastIndex) {
                assertTrue(collected.isEmpty())
            }
        }

        assertEquals(1, collected.size)
        assertArrayEquals(expected, (collected.single() as SerialFrameResult.Frame).payload)
    }

    @Test
    fun `05 decodes two or more concatenated messages in single feed call`() {
        val decoder = SerialFrameDecoder()
        val m1 = "MSG_ONE".toByteArray(StandardCharsets.UTF_8)
        val m2 = "MSG_TWO".toByteArray(StandardCharsets.UTF_8)
        val m3 = "MSG_THREE".toByteArray(StandardCharsets.UTF_8)

        val wire = m1 + byteArrayOf(SerialFramingDefaults.LF_BYTE) +
            m2 + byteArrayOf(SerialFramingDefaults.CR_BYTE, SerialFramingDefaults.LF_BYTE) +
            m3 + byteArrayOf(SerialFramingDefaults.LF_BYTE)

        val results = decoder.feed(wire)

        assertEquals(3, results.size)
        assertArrayEquals(m1, (results[0] as SerialFrameResult.Frame).payload)
        assertArrayEquals(m2, (results[1] as SerialFrameResult.Frame).payload)
        assertArrayEquals(m3, (results[2] as SerialFrameResult.Frame).payload)
    }

    @Test
    fun `06 emits complete message followed by trailing partial held until next LF`() {
        val decoder = SerialFrameDecoder()
        val firstPayload = "FIRST_OK".toByteArray(StandardCharsets.UTF_8)
        val secondPayload = "SECOND_LATER".toByteArray(StandardCharsets.UTF_8)

        val chunk1 = firstPayload + byteArrayOf(SerialFramingDefaults.LF_BYTE) +
            secondPayload.copyOfRange(0, 6)
        val r1 = decoder.feed(chunk1)

        assertEquals(1, r1.size)
        assertArrayEquals(firstPayload, (r1[0] as SerialFrameResult.Frame).payload)
        assertTrue(decoder.hasPendingPartialLine)

        val r2 = decoder.feed(secondPayload.copyOfRange(6, secondPayload.size) + byteArrayOf(SerialFramingDefaults.LF_BYTE))
        assertEquals(1, r2.size)
        assertArrayEquals(secondPayload, (r2[0] as SerialFrameResult.Frame).payload)
        assertFalse(decoder.hasPendingPartialLine)
    }

    @Test
    fun `07 preserves strict FIFO ordering across mixed feed boundaries`() {
        val decoder = SerialFrameDecoder()
        val expected = (1..5).map { idx -> "SEQ_$idx".toByteArray(StandardCharsets.UTF_8) }

        val chunkA = expected[0] + byteArrayOf(0x0A) + expected[1] + byteArrayOf(0x0D, 0x0A) +
            expected[2].copyOfRange(0, 3)
        val chunkB = expected[2].copyOfRange(3, expected[2].size) + byteArrayOf(0x0A) +
            expected[3] + byteArrayOf(0x0A) + expected[4].copyOfRange(0, 2)
        val chunkC = expected[4].copyOfRange(2, expected[4].size) + byteArrayOf(0x0A)

        val all = decoder.feed(chunkA) + decoder.feed(chunkB) + decoder.feed(chunkC)

        assertEquals(5, all.size)
        expected.forEachIndexed { idx, bytes ->
            assertArrayEquals(bytes, (all[idx] as SerialFrameResult.Frame).payload)
        }
    }

    @Test
    fun `08 ignores empty lines caused by bare LF or CRLF sequences`() {
        val decoder = SerialFrameDecoder()
        val msg = "VALID_PAYLOAD".toByteArray(StandardCharsets.UTF_8)

        val wire = byteArrayOf(0x0A, 0x0D, 0x0A, 0x0A) +
            msg + byteArrayOf(0x0D, 0x0A, 0x0A, 0x0D, 0x0A)

        val results = decoder.feed(wire)

        assertEquals(1, results.size)
        assertArrayEquals(msg, (results.single() as SerialFrameResult.Frame).payload)
    }

    @Test
    fun `09 accepts payload at exact maxLineBytes boundary with LF and CRLF`() {
        val decoder = SerialFrameDecoder()
        assertEquals(256, SerialFramingDefaults.PROVISIONAL_DEFAULT_MAX_LINE_BYTES)

        val exact256 = ByteArray(256) { index -> ('A'.code + (index % 26)).toByte() }

        // Exatamente 256 bytes + LF
        val rLf = decoder.feed(exact256 + byteArrayOf(SerialFramingDefaults.LF_BYTE))
        assertEquals(1, rLf.size)
        assertArrayEquals(exact256, (rLf.single() as SerialFrameResult.Frame).payload)

        // Exatamente 256 bytes + CRLF divididos entre duas chamadas no último byte
        assertTrue(decoder.feed(exact256 + byteArrayOf(SerialFramingDefaults.CR_BYTE)).isEmpty())
        val rCrlf = decoder.feed(byteArrayOf(SerialFramingDefaults.LF_BYTE))
        assertEquals(1, rCrlf.size)
        assertArrayEquals(exact256, (rCrlf.single() as SerialFrameResult.Frame).payload)
    }

    @Test
    fun `10 rejects payload exceeding maxLineBytes without emitting partial bytes`() {
        val decoder = SerialFrameDecoder(maxLineBytes = 256)
        val tooLarge257 = ByteArray(257) { 'X'.code.toByte() }

        val results = decoder.feed(tooLarge257 + byteArrayOf(SerialFramingDefaults.LF_BYTE))

        assertEquals(1, results.size)
        val rejected = results.single() as SerialFrameResult.Rejected
        assertEquals(SerialFrameDecodeError.FRAME_TOO_LARGE, rejected.error)
        assertEquals(256, rejected.maxLineBytes)
        assertFalse(decoder.isDiscardingOversizedLine)
    }

    @Test
    fun `11 discards remaining bytes of oversized line across multiple chunks emitting single error until next LF`() {
        val decoder = SerialFrameDecoder(maxLineBytes = 16)

        val r1 = decoder.feed(ByteArray(17) { 'A'.code.toByte() })
        assertEquals(1, r1.size)
        assertEquals(SerialFrameDecodeError.FRAME_TOO_LARGE, (r1.single() as SerialFrameResult.Rejected).error)
        assertTrue(decoder.isDiscardingOversizedLine)

        // Múltiplos blocos enormes sem LF não podem emitir erros repetidos nem expandir buffer
        val r2 = decoder.feed(ByteArray(4096) { 'B'.code.toByte() })
        val r3 = decoder.feed(ByteArray(4096) { 'C'.code.toByte() })
        assertTrue(r2.isEmpty())
        assertTrue(r3.isEmpty())
        assertTrue(decoder.isDiscardingOversizedLine)

        // Apenas o LF encerra o descarte
        val rEnd = decoder.feed(byteArrayOf('Z'.code.toByte(), SerialFramingDefaults.LF_BYTE))
        assertTrue(rEnd.isEmpty())
        assertFalse(decoder.isDiscardingOversizedLine)
    }

    @Test
    fun `12 receives subsequent valid message cleanly right after an oversized line`() {
        val decoder = SerialFrameDecoder(maxLineBytes = 16)
        val oversized = ByteArray(40) { '9'.code.toByte() }
        val validNext = "SOS_OK_1".toByteArray(StandardCharsets.UTF_8)

        val wire = oversized + byteArrayOf(SerialFramingDefaults.CR_BYTE, SerialFramingDefaults.LF_BYTE) +
            validNext + byteArrayOf(SerialFramingDefaults.LF_BYTE)

        val results = decoder.feed(wire)

        assertEquals(2, results.size)
        assertEquals(SerialFrameDecodeError.FRAME_TOO_LARGE, (results[0] as SerialFrameResult.Rejected).error)
        assertArrayEquals(validNext, (results[1] as SerialFrameResult.Frame).payload)
    }

    @Test
    fun `13 reset discards partial message and pending CR in buffer`() {
        val decoder = SerialFrameDecoder()
        val stale = "STALE_PARTIAL\r".toByteArray(StandardCharsets.UTF_8)

        assertTrue(decoder.feed(stale).isEmpty())
        assertTrue(decoder.hasPendingPartialLine)

        decoder.reset()

        assertFalse(decoder.hasPendingPartialLine)
        assertFalse(decoder.isDiscardingOversizedLine)
    }

    @Test
    fun `14 onStreamClosed discards partial message without emitting frame and clears overflow state`() {
        val decoder = SerialFrameDecoder(maxLineBytes = 8)

        // Caso A: linha parcial sem LF no EOF
        assertTrue(decoder.feed("TRUNC".toByteArray(StandardCharsets.UTF_8)).isEmpty())
        val closeResultA = decoder.onStreamClosed()
        assertTrue(closeResultA.isEmpty())
        assertFalse(decoder.hasPendingPartialLine)

        // Caso B: stream fechado durante descarte de linha excedente
        val rOverflow = decoder.feed("123456789".toByteArray(StandardCharsets.UTF_8))
        assertEquals(1, rOverflow.size)
        assertTrue(decoder.isDiscardingOversizedLine)

        val closeResultB = decoder.onStreamClosed()
        assertTrue(closeResultB.isEmpty())
        assertFalse(decoder.isDiscardingOversizedLine)
        assertFalse(decoder.hasPendingPartialLine)
    }

    @Test
    fun `15 new session after reset or onStreamClosed never receives old bytes`() {
        val decoder = SerialFrameDecoder(maxLineBytes = 16)
        decoder.feed("OLD_UNFINISHED".toByteArray(StandardCharsets.UTF_8))
        decoder.onStreamClosed()

        val fresh = "NEW_SESSION".toByteArray(StandardCharsets.UTF_8)
        val results = decoder.feed(fresh + byteArrayOf(SerialFramingDefaults.LF_BYTE))

        assertEquals(1, results.size)
        assertArrayEquals(fresh, (results.single() as SerialFrameResult.Frame).payload)
    }

    @Test
    fun `16 encoder appends exactly one LF preserving payload bytes including boundary size`() {
        val encoder = SerialFrameEncoder()
        assertEquals(256, encoder.maxLineBytes)

        val payload = ByteArray(256) { index -> (0x20 + (index % 90)).toByte() }
        val encoded = encoder.encode(payload) as SerialFrameEncodeResult.Encoded

        assertEquals(257, encoded.framedBytes.size)
        assertArrayEquals(payload, encoded.framedBytes.copyOfRange(0, 256))
        assertEquals(SerialFramingDefaults.LF_BYTE, encoded.framedBytes[256])

        // encodeToResult deve devolver exatamente os mesmos bytes
        assertArrayEquals(encoded.framedBytes, encoder.encodeToResult(payload).getOrThrow())
    }

    @Test
    fun `17 encoder does not append CR byte`() {
        val encoder = SerialFrameEncoder()
        val payload = """{"protocol_version":1,"message_type":"ACK"}""".toByteArray(StandardCharsets.UTF_8)

        val encoded = encoder.encode(payload) as SerialFrameEncodeResult.Encoded

        assertFalse(encoded.framedBytes.contains(SerialFramingDefaults.CR_BYTE))
        assertEquals(payload.size + 1, encoded.framedBytes.size)
        assertEquals(SerialFramingDefaults.LF_BYTE, encoded.framedBytes.last())
    }

    @Test
    fun `18 encoder rejects empty payload`() {
        val encoder = SerialFrameEncoder()

        val result = encoder.encode(ByteArray(0))
        val rejected = result as SerialFrameEncodeResult.Rejected

        assertEquals(SerialFrameEncodeError.EMPTY_PAYLOAD, rejected.error)
        assertTrue(encoder.encodeToResult(ByteArray(0)).isFailure)
    }

    @Test
    fun `19 encoder rejects internal or trailing CR and LF to prevent frame injection`() {
        val encoder = SerialFrameEncoder()

        val withLf = "LINE1\nLINE2".toByteArray(StandardCharsets.UTF_8)
        val resLf = encoder.encode(withLf) as SerialFrameEncodeResult.Rejected
        assertEquals(SerialFrameEncodeError.CONTAINS_LINE_DELIMITER, resLf.error)

        val withCr = "LINE1\rLINE2".toByteArray(StandardCharsets.UTF_8)
        val resCr = encoder.encode(withCr) as SerialFrameEncodeResult.Rejected
        assertEquals(SerialFrameEncodeError.CONTAINS_LINE_DELIMITER, resCr.error)

        val trailingLf = "LINE1\n".toByteArray(StandardCharsets.UTF_8)
        val resTrailing = encoder.encode(trailingLf) as SerialFrameEncodeResult.Rejected
        assertEquals(SerialFrameEncodeError.CONTAINS_LINE_DELIMITER, resTrailing.error)
    }

    @Test
    fun `20 encoder rejects payload exceeding maxLineBytes`() {
        val encoder = SerialFrameEncoder(maxLineBytes = 256)
        val overLimit = ByteArray(257) { 'Z'.code.toByte() }

        val result = encoder.encode(overLimit) as SerialFrameEncodeResult.Rejected

        assertEquals(SerialFrameEncodeError.PAYLOAD_TOO_LARGE, result.error)
        val failure = encoder.encodeToResult(overLimit).exceptionOrNull()
        assertTrue(failure is SerialFrameEncodingException)
        assertEquals(
            SerialFrameEncodeError.PAYLOAD_TOO_LARGE,
            (failure as SerialFrameEncodingException).error,
        )
    }

    @Test
    fun `21 decoder supports InputStream read slice offset and byteCount without touching surrounding bytes`() {
        val decoder = SerialFrameDecoder()
        val payload = "SLICE_OK".toByteArray(StandardCharsets.UTF_8)
        val reusableBuffer = ByteArray(64) { 0x7F }
        payload.copyInto(reusableBuffer, destinationOffset = 10)
        reusableBuffer[10 + payload.size] = SerialFramingDefaults.LF_BYTE

        val results = decoder.feed(reusableBuffer, offset = 10, byteCount = payload.size + 1)

        assertEquals(1, results.size)
        assertArrayEquals(payload, (results.single() as SerialFrameResult.Frame).payload)
    }

    @Test
    fun `22 round-trip encoder to decoder does not parse JSON or validate UTF-8`() {
        val encoder = SerialFrameEncoder()
        val decoder = SerialFrameDecoder()
        // Bytes arbitrários (incluindo sequência UTF-8 inválida 0xFF 0xFE e texto não-JSON)
        val arbitraryBytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), '{'.code.toByte(), 'x'.code.toByte(), 0x80.toByte())

        val wire = (encoder.encode(arbitraryBytes) as SerialFrameEncodeResult.Encoded).framedBytes
        val decoded = decoder.feed(wire)

        assertEquals(1, decoded.size)
        assertArrayEquals(arbitraryBytes, (decoded.single() as SerialFrameResult.Frame).payload)
    }
}
