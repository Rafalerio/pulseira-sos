package br.edu.pulseirasos.android.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class GnssSampleTest {

    private fun validSample(
        latitude: Double = -23.55052,
        longitude: Double = -46.633308,
        fixType: GnssFixType = GnssFixType.FIX_3D,
        capturedAtUtc: Instant? = Instant.parse("2026-11-20T05:00:00Z"),
        sequence: Long = 1L,
        deviceId: String = "WRIST-TEST-01",
    ) = GnssSample(
        deviceId = deviceId,
        sessionEventId = "evt-01",
        latitude = latitude,
        longitude = longitude,
        accuracyMeters = 5.0f,
        hdop = 1.1f,
        satellitesUsed = 8,
        fixType = fixType,
        capturedAtUtc = capturedAtUtc,
        receivedAt = Instant.parse("2026-11-20T05:00:02Z"),
        sequence = sequence,
    )

    @Test
    fun `accepts valid GNSS sample with capturedAtUtc present`() {
        val result = validSample().validate()
        assertEquals(GnssValidationResult.Valid, result)
    }

    @Test
    fun `accepts valid GNSS sample preserving null capturedAtUtc without inventing timestamp`() {
        val sample = validSample(capturedAtUtc = null)
        assertNull(sample.capturedAtUtc)
        assertEquals(GnssValidationResult.Valid, sample.validate())
    }

    @Test
    fun `rejects out of range latitude and longitude`() {
        assertTrue(validSample(latitude = 90.001).validate() is GnssValidationResult.Invalid)
        assertTrue(validSample(latitude = -90.001).validate() is GnssValidationResult.Invalid)
        assertTrue(validSample(longitude = 180.001).validate() is GnssValidationResult.Invalid)
        assertTrue(validSample(longitude = -180.001).validate() is GnssValidationResult.Invalid)
        assertTrue(validSample(latitude = Double.NaN).validate() is GnssValidationResult.Invalid)
    }

    @Test
    fun `rejects NO_FIX, UNKNOWN, negative sequence and blank deviceId`() {
        assertTrue(validSample(fixType = GnssFixType.NO_FIX).validate() is GnssValidationResult.Invalid)
        assertTrue(validSample(fixType = GnssFixType.UNKNOWN).validate() is GnssValidationResult.Invalid)
        assertTrue(validSample(sequence = -1L).validate() is GnssValidationResult.Invalid)
        assertTrue(validSample(deviceId = "   ").validate() is GnssValidationResult.Invalid)
    }
}
