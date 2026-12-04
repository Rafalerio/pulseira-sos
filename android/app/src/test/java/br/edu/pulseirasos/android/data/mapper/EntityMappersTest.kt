package br.edu.pulseirasos.android.data.mapper

import br.edu.pulseirasos.android.domain.model.AlertDeliveryState
import br.edu.pulseirasos.android.domain.model.ConnectionState
import br.edu.pulseirasos.android.domain.model.CoordinateRetentionPolicy
import br.edu.pulseirasos.android.domain.model.EmergencyContact
import br.edu.pulseirasos.android.domain.model.EmergencySession
import br.edu.pulseirasos.android.domain.model.LocationOrigin
import br.edu.pulseirasos.android.domain.model.LocationSyncStatus
import br.edu.pulseirasos.android.domain.model.PairedDevice
import br.edu.pulseirasos.android.domain.model.PendingOperation
import br.edu.pulseirasos.android.domain.model.PendingOperationStatus
import br.edu.pulseirasos.android.domain.model.PendingOperationType
import br.edu.pulseirasos.android.domain.model.PersistedLocationSample
import br.edu.pulseirasos.android.domain.model.PhoneLocationState
import br.edu.pulseirasos.android.domain.model.SosEvent
import br.edu.pulseirasos.android.domain.model.SosEventProcessingState
import br.edu.pulseirasos.android.domain.model.SosState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class EntityMappersTest {

    @Test
    fun `round-trip mapping preserves all v1_2 Room v3 entities and separates deviceId from bluetoothAddress`() {
        val now = Instant.ofEpochMilli(1_795_500_000_000L)

        val deviceWithoutBt = PairedDevice(
            deviceId = "WRIST-LOGICAL-01",
            displayName = "Pulseira Principal",
            bluetoothAddress = null,
            associationId = "assoc-1",
            lastKnownBattery = null,
            lastPhoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
            lastPhoneLocationReceivedAt = null,
            lastSeenAt = now,
            connectionState = ConnectionState.DISCONNECTED,
            firmwareVersion = "0.4.0",
            isPrimary = true,
            isSimulatedDemo = false,
        )
        val mappedDevice = deviceWithoutBt.toEntity().toDomain()
        assertEquals(deviceWithoutBt, mappedDevice)
        assertNull(mappedDevice.bluetoothAddress)

        val contact = EmergencyContact(
            contactId = "c-1",
            name = "Contato Teste",
            phoneE164 = "+5511999990001",
            isVerified = true,
            notificationOptIn = true,
            isPrimary = true,
            email = "contato.teste@example.com",
        )
        assertEquals(contact, contact.toEntity().toDomain())
        assertEquals("contato.teste@example.com", contact.toEntity().toDomain().email)

        val event = SosEvent(
            eventId = "evt-1",
            deviceId = "WRIST-LOGICAL-01",
            deviceSequence = 42L,
            protocolVersion = 1,
            receivedAt = now,
            locationAvailable = true,
            lastLocationSequence = 3L,
            triggeredAt = null,
            processingState = SosEventProcessingState.SESSION_CREATED,
            emergencyId = "em-1",
            lastError = null,
            isSimulatedDemo = false,
        )
        assertEquals(event, event.toEntity().toDomain())

        val endedAt = now.plusSeconds(600)
        val retentionUntil = CoordinateRetentionPolicy.computeRetentionUntil(endedAt)
        val session = EmergencySession(
            emergencyId = "em-1",
            eventId = "evt-1",
            startedAt = now,
            endedAt = endedAt,
            sessionState = SosState.CLOSED,
            phoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
            alertState = AlertDeliveryState.ALERT_SENT,
            trackingUrl = null,
            lastLocationSequence = 3L,
            lastPhoneLocationState = PhoneLocationState.VALID,
            expiresAt = now.plusSeconds(3600),
            coordinateRetentionUntil = retentionUntil,
            isSimulatedDemo = false,
        )
        assertEquals(session, session.toEntity().toDomain())

        val persistedSample = PersistedLocationSample(
            sampleId = "em-1:1",
            emergencyId = "em-1",
            eventId = "evt-1",
            sequence = 1L,
            latitude = -23.55052,
            longitude = -46.633308,
            accuracyMeters = 5.4f,
            capturedAt = now.plusSeconds(2),
            receivedAt = now.plusSeconds(3),
            provider = "fused",
            isMock = false,
            origin = LocationOrigin.PHONE,
            syncStatus = LocationSyncStatus.PENDING_BACKEND,
            retainUntil = retentionUntil,
        )
        assertEquals(persistedSample, persistedSample.toEntity().toDomain())

        val op = PendingOperation(
            operationId = "op-loc-1",
            operationType = PendingOperationType.PUBLISH_PHONE_LOCATION,
            idempotencyKey = "loc:em-1:1",
            payloadReference = "sessionLocationSamples/em-1/1",
            createdAt = now,
            attemptCount = 1,
            nextAttemptAt = now.plusSeconds(15),
            status = PendingOperationStatus.PENDING,
        )
        assertEquals(op, op.toEntity().toDomain())
    }
}
