package br.edu.pulseirasos.android.domain.statemachine

import br.edu.pulseirasos.android.domain.model.AlertDeliveryState
import br.edu.pulseirasos.android.domain.model.ConfirmationLevel
import br.edu.pulseirasos.android.domain.model.LocationOrigin
import br.edu.pulseirasos.android.domain.model.PhoneLocationSample
import br.edu.pulseirasos.android.domain.model.PhoneLocationState
import br.edu.pulseirasos.android.domain.model.SosEvent
import br.edu.pulseirasos.android.domain.model.SosEventProcessingState
import br.edu.pulseirasos.android.domain.model.SosState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class SosStateMachineTest {

    private var nowEpoch = 1_795_500_000_000L
    private fun nextNow(): Instant {
        nowEpoch += 1_000L
        return Instant.ofEpochMilli(nowEpoch)
    }

    private fun makeEvent(
        eventId: String = "evt-1",
        deviceId: String = "WRIST-01",
        sequence: Long = 1L,
    ) = SosEvent(
        eventId = eventId,
        deviceId = deviceId,
        deviceSequence = sequence,
        protocolVersion = 1,
        receivedAt = Instant.ofEpochMilli(nowEpoch),
        locationAvailable = null,
        lastLocationSequence = null,
        triggeredAt = null,
        processingState = SosEventProcessingState.TRIGGER_RECEIVED,
        emergencyId = null,
        lastError = null,
        isSimulatedDemo = false,
    )

    private fun makePhoneSample(
        sequence: Long,
        eventId: String? = "evt-1",
        isMock: Boolean = false,
    ) = PhoneLocationSample(
        latitude = -23.55052,
        longitude = -46.633308,
        accuracyMeters = 7.5f,
        capturedAt = Instant.ofEpochMilli(nowEpoch),
        receivedAt = Instant.ofEpochMilli(nowEpoch),
        provider = "fused",
        isMock = isMock,
        origin = LocationOrigin.PHONE,
        sequence = sequence,
        sessionEventId = eventId,
    )

    @Test
    fun `complete v1_2 SOS lifecycle transitions from IDLE to WAITING_LOCATION to TRACKING to CLOSED`() {
        val sm = SosStateMachine(clock = ::nextNow)

        assertTrue(sm.dispatch(SosAction.ArmMonitoring("WRIST-01")) is SosTransitionResult.Applied)
        assertEquals(SosState.MONITORING, sm.snapshot.value.state)
        assertEquals(PhoneLocationState.INACTIVE_OUTSIDE_SOS, sm.snapshot.value.phoneLocationState)

        assertTrue(sm.dispatch(SosAction.ReceiveSosTrigger(makeEvent("evt-1"))) is SosTransitionResult.Applied)
        assertEquals(SosState.TRIGGER_RECEIVED, sm.snapshot.value.state)
        assertEquals(ConfirmationLevel.BLE_RECEIVED, sm.snapshot.value.confirmationLevel)

        assertTrue(sm.dispatch(SosAction.ConfirmLocalEventSaved("evt-1")) is SosTransitionResult.Applied)
        assertEquals(SosState.LOCAL_EVENT_SAVED, sm.snapshot.value.state)
        assertEquals(ConfirmationLevel.LOCAL_PERSISTED, sm.snapshot.value.confirmationLevel)

        assertTrue(sm.dispatch(SosAction.RequestRemoteSession("evt-1")) is SosTransitionResult.Applied)
        assertEquals(SosState.SESSION_CREATING, sm.snapshot.value.state)
        assertTrue(sm.dispatch(SosAction.ConfirmSessionCreated("em-1", hasPhoneLocation = false)) is SosTransitionResult.Applied)
        assertEquals(SosState.WAITING_LOCATION, sm.snapshot.value.state)
        assertEquals(ConfirmationLevel.BACKEND_REGISTERED, sm.snapshot.value.confirmationLevel)

        assertTrue(sm.dispatch(SosAction.UpdateAlertState(AlertDeliveryState.ALERT_SENT)) is SosTransitionResult.Applied)
        assertEquals(AlertDeliveryState.ALERT_SENT, sm.snapshot.value.alertDeliveryState)
        assertEquals(SosState.WAITING_LOCATION, sm.snapshot.value.state)

        assertTrue(sm.dispatch(SosAction.ReceivePhoneLocationSample(makePhoneSample(1L))) is SosTransitionResult.Applied)
        assertEquals(SosState.TRACKING, sm.snapshot.value.state)
        assertEquals(PhoneLocationState.VALID, sm.snapshot.value.phoneLocationState)
        assertEquals(1L, sm.snapshot.value.lastLocationSequence)

        assertTrue(sm.dispatch(SosAction.RequestCloseSession) is SosTransitionResult.Applied)
        assertEquals(SosState.CLOSING, sm.snapshot.value.state)

        // Após CLOSING, coordenadas adicionais do telefone são rejeitadas (v1.2 §8.2, §13)
        assertTrue(sm.dispatch(SosAction.ReceivePhoneLocationSample(makePhoneSample(2L))) is SosTransitionResult.Rejected)

        assertTrue(sm.dispatch(SosAction.ConfirmSessionClosed) is SosTransitionResult.Applied)
        assertEquals(SosState.CLOSED, sm.snapshot.value.state)

        assertTrue(sm.dispatch(SosAction.ResetAfterTerminalState(rearmMonitoring = true)) is SosTransitionResult.Applied)
        assertEquals(SosState.MONITORING, sm.snapshot.value.state)
        assertTrue(sm.dispatch(SosAction.ReceiveSosTrigger(makeEvent("evt-1"))) is SosTransitionResult.IdempotentIgnored)
    }

    @Test
    fun `rejects phone location outside active SOS, rejects mock in production, and enforces monotonic sequence`() {
        val sm = SosStateMachine(clock = ::nextNow)
        sm.dispatch(SosAction.ArmMonitoring("WRIST-01"))

        assertTrue(sm.dispatch(SosAction.ReceivePhoneLocationSample(makePhoneSample(1L))) is SosTransitionResult.Rejected)

        sm.dispatch(SosAction.ReceiveSosTrigger(makeEvent("evt-2")))
        sm.dispatch(SosAction.ConfirmLocalEventSaved("evt-2"))
        sm.dispatch(SosAction.RequestRemoteSession("evt-2"))
        sm.dispatch(SosAction.ConfirmSessionCreated("em-2", hasPhoneLocation = false))

        assertTrue(
            sm.dispatch(
                SosAction.ReceivePhoneLocationSample(
                    sample = makePhoneSample(10L, eventId = "evt-2", isMock = true),
                    allowMockInDemo = false,
                ),
            ) is SosTransitionResult.Rejected,
        )

        assertTrue(sm.dispatch(SosAction.ReceivePhoneLocationSample(makePhoneSample(10L, eventId = "evt-2"))) is SosTransitionResult.Applied)
        assertTrue(sm.dispatch(SosAction.ReceivePhoneLocationSample(makePhoneSample(10L, eventId = "evt-2"))) is SosTransitionResult.IdempotentIgnored)
        assertTrue(sm.dispatch(SosAction.ReceivePhoneLocationSample(makePhoneSample(9L, eventId = "evt-2"))) is SosTransitionResult.IdempotentIgnored)
        assertTrue(sm.dispatch(SosAction.ReceivePhoneLocationSample(makePhoneSample(11L, eventId = "evt-other"))) is SosTransitionResult.Rejected)
    }

    @Test
    fun `missing smartphone location never blocks SOS session creation`() {
        val sm = SosStateMachine(clock = ::nextNow)
        sm.dispatch(SosAction.ArmMonitoring("WRIST-01"))
        sm.dispatch(SosAction.ReceiveSosTrigger(makeEvent("evt-no-loc")))
        sm.dispatch(SosAction.ConfirmLocalEventSaved("evt-no-loc"))
        sm.dispatch(SosAction.RequestRemoteSession("evt-no-loc"))

        val res = sm.dispatch(SosAction.ConfirmSessionCreated("em-no-loc", hasPhoneLocation = false))
        assertTrue(res is SosTransitionResult.Applied)
        assertEquals(SosState.WAITING_LOCATION, sm.snapshot.value.state)
        assertFalse(sm.snapshot.value.hasValidPhoneLocation)
        assertNull(sm.snapshot.value.lastPhoneLocationSample)
    }

    @Test
    fun `rejects trigger from unassociated device and respects hydrated eventIds`() {
        val sm = SosStateMachine(clock = ::nextNow)
        sm.dispatch(SosAction.HydrateProcessedEventIds(setOf("evt-persisted-before")))
        sm.dispatch(SosAction.ArmMonitoring("WRIST-01"))

        assertTrue(sm.dispatch(SosAction.ReceiveSosTrigger(makeEvent("evt-persisted-before"))) is SosTransitionResult.IdempotentIgnored)
        assertTrue(sm.dispatch(SosAction.ReceiveSosTrigger(makeEvent("evt-x", deviceId = "WRIST-INTRUDER"))) is SosTransitionResult.Rejected)
        assertEquals(SosState.MONITORING, sm.snapshot.value.state)
    }
}
