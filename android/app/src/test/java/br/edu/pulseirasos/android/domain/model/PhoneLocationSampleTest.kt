package br.edu.pulseirasos.android.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class PhoneLocationSampleTest {

    private fun validSample(
        latitude: Double = -23.55052,
        longitude: Double = -46.633308,
        accuracyMeters: Float? = 6.5f,
        capturedAt: Instant = Instant.parse("2026-11-24T05:00:00Z"),
        receivedAt: Instant = Instant.parse("2026-11-24T05:00:02Z"),
        isMock: Boolean = false,
        sequence: Long = 1L,
    ) = PhoneLocationSample(
        latitude = latitude,
        longitude = longitude,
        accuracyMeters = accuracyMeters,
        capturedAt = capturedAt,
        receivedAt = receivedAt,
        provider = "fused",
        isMock = isMock,
        origin = LocationOrigin.PHONE,
        sequence = sequence,
        sessionEventId = "evt-01",
    )

    @Test
    fun `accepts valid smartphone location sample with PHONE origin`() {
        val sample = validSample()
        assertEquals(LocationOrigin.PHONE, sample.origin)
        assertEquals(LocationValidationResult.Valid, sample.validate(allowMockInDemo = false))
        assertFalse(sample.isStale())
    }

    @Test
    fun `rejects out of range latitude and longitude`() {
        assertTrue(validSample(latitude = 90.001).validate() is LocationValidationResult.Invalid)
        assertTrue(validSample(latitude = -90.001).validate() is LocationValidationResult.Invalid)
        assertTrue(validSample(longitude = 180.001).validate() is LocationValidationResult.Invalid)
        assertTrue(validSample(longitude = -180.001).validate() is LocationValidationResult.Invalid)
        assertTrue(validSample(latitude = Double.NaN).validate() is LocationValidationResult.Invalid)
        assertTrue(validSample(longitude = Double.POSITIVE_INFINITY).validate() is LocationValidationResult.Invalid)
    }

    @Test
    fun `rejects non-positive or non-finite accuracy`() {
        assertTrue(validSample(accuracyMeters = 0f).validate() is LocationValidationResult.Invalid)
        assertTrue(validSample(accuracyMeters = -3.2f).validate() is LocationValidationResult.Invalid)
        assertTrue(validSample(accuracyMeters = Float.NaN).validate() is LocationValidationResult.Invalid)
        assertTrue(validSample(accuracyMeters = Float.POSITIVE_INFINITY).validate() is LocationValidationResult.Invalid)
        assertEquals(LocationValidationResult.Valid, validSample(accuracyMeters = null).validate())
    }

    @Test
    fun `rejects invalid or inconsistent timestamps and detects stale samples`() {
        // Epoch 0 ou negativo é inválido
        assertTrue(validSample(capturedAt = Instant.EPOCH).validate() is LocationValidationResult.Invalid)
        assertTrue(validSample(receivedAt = Instant.EPOCH).validate() is LocationValidationResult.Invalid)

        // capturedAt mais de 60s no futuro em relação a receivedAt é inconsistente
        val received = Instant.parse("2026-11-24T05:00:00Z")
        val futureCaptured = received.plusSeconds(120)
        assertTrue(validSample(capturedAt = futureCaptured, receivedAt = received).validate() is LocationValidationResult.Invalid)

        // Amostra com 10 minutos de idade é marcada como stale (não pode ser exibida como atual)
        val oldCaptured = received.minusSeconds(600)
        val staleSample = validSample(capturedAt = oldCaptured, receivedAt = received)
        assertTrue(staleSample.isStale(referenceTime = received))
    }

    @Test
    fun `rejects simulated DEMO_MOCK sample as real production location`() {
        val mockSample = validSample(isMock = true)
        assertTrue(mockSample.validate(allowMockInDemo = false) is LocationValidationResult.Invalid)
        assertEquals(LocationValidationResult.Valid, mockSample.validate(allowMockInDemo = true))
    }

    @Test
    fun `enforces fixed 24h retention calculation and fail-closed read checks`() {
        val endedAt = Instant.parse("2026-11-24T06:00:00Z")
        val retainUntil = CoordinateRetentionPolicy.computeRetentionUntil(endedAt)
        assertEquals(endedAt.plusSeconds(24L * 3600L), retainUntil)

        // 23h59: legível e não elegível para expurgo
        val at23h59 = endedAt.plusSeconds(24L * 3600L - 60L)
        assertTrue(CoordinateRetentionPolicy.isReadableAt(retainUntil, isSessionClosedOrExpired = true, now = at23h59))
        assertFalse(CoordinateRetentionPolicy.isEligibleForPurge(retainUntil, isSessionClosedOrExpired = true, now = at23h59))

        // Exatamente 24h: leitura bloqueada e elegível para expurgo
        assertFalse(CoordinateRetentionPolicy.isReadableAt(retainUntil, isSessionClosedOrExpired = true, now = retainUntil))
        assertTrue(CoordinateRetentionPolicy.isEligibleForPurge(retainUntil, isSessionClosedOrExpired = true, now = retainUntil))

        // Ausência de retainUntil em sessão encerrada bloqueia leitura (fail-closed)
        assertFalse(CoordinateRetentionPolicy.isReadableAt(null, isSessionClosedOrExpired = true, now = endedAt))
    }
}
