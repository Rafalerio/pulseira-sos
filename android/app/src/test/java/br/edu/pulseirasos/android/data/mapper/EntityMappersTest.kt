package br.edu.pulseirasos.android.data.mapper

import br.edu.pulseirasos.android.domain.model.AlertDeliveryState
import br.edu.pulseirasos.android.domain.model.ConnectionState
import br.edu.pulseirasos.android.domain.model.EmergencyContact
import br.edu.pulseirasos.android.domain.model.EmergencySession
import br.edu.pulseirasos.android.domain.model.PairedDevice
import br.edu.pulseirasos.android.domain.model.PendingOperation
import br.edu.pulseirasos.android.domain.model.PendingOperationStatus
import br.edu.pulseirasos.android.domain.model.PendingOperationType
import br.edu.pulseirasos.android.domain.model.PhoneLocationState
import br.edu.pulseirasos.android.domain.model.SosEvent
import br.edu.pulseirasos.android.domain.model.SosEventProcessingState
import br.edu.pulseirasos.android.domain.model.SosState
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

class EntityMappersTest {

    @Test
    fun `round-trip mapping preserves all v1_2 domain and Room entity fields`() {
        val now = Instant.ofEpochMilli(1_795_500_000_000L)

        val device = PairedDevice(
            deviceId = "WRIST-001",
            displayName = "Pulseira Uno R3",
            associationId = "assoc-1",
            lastKnownBattery = null,
            lastPhoneLocationState = PhoneLocationState.INACTIVE_OUTSIDE_SOS,
            lastPhoneLocationReceivedAt = null,
            lastSeenAt = now,
            connectionState = ConnectionState.CONNECTED,
            firmwareVersion = "0.3.0",
            isPrimary = true,
            isSimulatedDemo = false,
        )
        assertEquals(device, device.toEntity().toDomain())

        val contact = EmergencyContact(
            contactId = "c-1",
            name = "Contato Teste",
            phoneE164 = "+5511999990001",
            isVerified = false,
            notificationOptIn = true,
            isPrimary = true,
        )
        assertEquals(contact, contact.toEntity().toDomain())

        val event = SosEvent(
            eventId = "evt-1",
            deviceId = "WRIST-001",
            deviceSequence = 42L,
            protocolVersion = 1,
            receivedAt = now,
            locationAvailable = false,
            lastLocationSequence = null,
            triggeredAt = null,
            processingState = SosEventProcessingState.LOCAL_EVENT_SAVED,
            emergencyId = null,
            lastError = null,
            isSimulatedDemo = true,
        )
        assertEquals(event, event.toEntity().toDomain())

        val session = EmergencySession(
            emergencyId = "em-1",
            eventId = "evt-1",
            startedAt = now,
            endedAt = null,
            sessionState = SosState.WAITING_LOCATION,
            phoneLocationState = PhoneLocationState.WAITING_PROVIDER,
            alertState = AlertDeliveryState.ALERT_PENDING,
            trackingUrl = null,
            lastLocationSequence = null,
            lastPhoneLocationState = PhoneLocationState.WAITING_PROVIDER,
            expiresAt = now.plusSeconds(3600),
            isSimulatedDemo = true,
        )
        assertEquals(session, session.toEntity().toDomain())

        val op = PendingOperation(
            operationId = "op-ack-1",
            operationType = PendingOperationType.SEND_BLE_ACK,
            idempotencyKey = "ack:evt-1",
            payloadReference = "sosEvents/evt-1",
            createdAt = now,
            attemptCount = 1,
            nextAttemptAt = now.plusSeconds(5),
            status = PendingOperationStatus.PENDING,
        )
        assertEquals(op, op.toEntity().toDomain())
    }
}
