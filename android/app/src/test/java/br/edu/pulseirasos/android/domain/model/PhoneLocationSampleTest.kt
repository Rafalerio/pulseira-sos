package br.edu.pulseirasos.android.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class PhoneLocationSampleTest {

    private fun validSample(
        latitude: Double = -23.55052,
        longitude: Double = -46.633308,
        accuracyMeters: Float? = 6.5f,
        isMock: Boolean = false,
        sequence: Long = 1L,
    ) = PhoneLocationSample(
        latitude = latitude,
        longitude = longitude,
        accuracyMeters = accuracyMeters,
        capturedAt = Instant.parse("2026-11-24T05:00:00Z"),
        receivedAt = Instant.parse("2026-11-24T05:00:01Z"),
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
    }

    @Test
    fun `rejects mock location in production flow and allows only when demo flag is explicit`() {
        val mockSample = validSample(isMock = true)
        assertTrue(mockSample.validate(allowMockInDemo = false) is LocationValidationResult.Invalid)
        assertEquals(LocationValidationResult.Valid, mockSample.validate(allowMockInDemo = true))
    }

    @Test
    fun `rejects out of range coordinates and non-positive accuracy`() {
        assertTrue(validSample(latitude = 90.001).validate() is LocationValidationResult.Invalid)
        assertTrue(validSample(latitude = -90.001).validate() is LocationValidationResult.Invalid)
        assertTrue(validSample(longitude = 180.001).validate() is LocationValidationResult.Invalid)
        assertTrue(validSample(longitude = -180.001).validate() is LocationValidationResult.Invalid)
        assertTrue(validSample(latitude = Double.NaN).validate() is LocationValidationResult.Invalid)
        assertTrue(validSample(accuracyMeters = 0f).validate() is LocationValidationResult.Invalid)
        assertTrue(validSample(accuracyMeters = -2f).validate() is LocationValidationResult.Invalid)
        assertTrue(validSample(sequence = -1L).validate() is LocationValidationResult.Invalid)
    }
}
