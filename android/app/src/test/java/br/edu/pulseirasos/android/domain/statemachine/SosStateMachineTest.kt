package br.edu.pulseirasos.android.domain.statemachine

import br.edu.pulseirasos.android.domain.model.AlertDeliveryState
import br.edu.pulseirasos.android.domain.model.ConfirmationLevel
import br.edu.pulseirasos.android.domain.model.GnssFixType
import br.edu.pulseirasos.android.domain.model.GnssSample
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

    private var nowEpoch = 1_795_000_000_000L
    private fun nextNow(): Instant {
        nowEpoch += 1_000L
        return Instant.ofEpochMilli(nowEpoch)
    }

    private fun makeEvent(
        eventId: String = "evt-1",
        deviceId: String = "WRIST-01",
        sequence: Long = 1L,
        gnssFixValid: Boolean = true,
    ) = SosEvent(
        eventId = eventId,
        deviceId = deviceId,
        deviceSequence = sequence,
        protocolVersion = 1,
        receivedAt = Instant.ofEpochMilli(nowEpoch),
        gnssFixValid = gnssFixValid,
        lastLocationSequence = if (gnssFixValid) 10L else null,
        triggeredAt = null,
        processingState = SosEventProcessingState.TRIGGER_RECEIVED,
        emergencyId = null,
        lastError = null,
        isSimulatedDemo = false,
    )

    private fun makeSample(
        sequence: Long,
        deviceId: String = "WRIST-01",
        eventId: String? = "evt-1",
        fixType: GnssFixType = GnssFixType.FIX_3D,
    ) = GnssSample(
        deviceId = deviceId,
        sessionEventId = eventId,
        latitude = -23.55052,
        longitude = -46.633308,
        accuracyMeters = 5.0f,
        hdop = 1.0f,
        satellitesUsed = 8,
        fixType = fixType,
        capturedAtUtc = Instant.ofEpochMilli(nowEpoch),
        receivedAt = Instant.ofEpochMilli(nowEpoch),
        sequence = sequence,
    )

    @Test
    fun `complete SOS lifecycle transitions cleanly from IDLE to CLOSED and preserves event idempotency`() {
        val sm = SosStateMachine(clock = ::nextNow)

        assertTrue(sm.dispatch(SosAction.ArmMonitoring("WRIST-01")) is SosTransitionResult.Applied)
        assertEquals(SosState.MONITORING, sm.snapshot.value.state)

        // Trigger recebido -> BLE_RECEIVED
        assertTrue(sm.dispatch(SosAction.ReceiveSosTrigger(makeEvent("evt-1"))) is SosTransitionResult.Applied)
        assertEquals(SosState.TRIGGER_RECEIVED, sm.snapshot.value.state)
        assertEquals(ConfirmationLevel.BLE_RECEIVED, sm.snapshot.value.confirmationLevel)

        // Persistência local -> LOCAL_PERSISTED
        assertTrue(sm.dispatch(SosAction.ConfirmLocalEventSaved("evt-1")) is SosTransitionResult.Applied)
        assertEquals(SosState.LOCAL_EVENT_SAVED, sm.snapshot.value.state)
        assertEquals(ConfirmationLevel.LOCAL_PERSISTED, sm.snapshot.value.confirmationLevel)

        // Criação remota -> BACKEND_REGISTERED
        assertTrue(sm.dispatch(SosAction.RequestRemoteSession("evt-1")) is SosTransitionResult.Applied)
        assertEquals(SosState.SESSION_CREATING, sm.snapshot.value.state)
        assertTrue(sm.dispatch(SosAction.ConfirmSessionCreated("em-1", hasGnssFix = false)) is SosTransitionResult.Applied)
        assertEquals(SosState.WAITING_GNSS, sm.snapshot.value.state)
        assertEquals(ConfirmationLevel.BACKEND_REGISTERED, sm.snapshot.value.confirmationLevel)

        // Alerta evolui de forma independente
        assertTrue(sm.dispatch(SosAction.UpdateAlertState(AlertDeliveryState.ALERT_SENT)) is SosTransitionResult.Applied)
        assertEquals(AlertDeliveryState.ALERT_SENT, sm.snapshot.value.alertDeliveryState)
        assertEquals(SosState.WAITING_GNSS, sm.snapshot.value.state)

        // Primeira amostra GNSS válida -> TRACKING
        assertTrue(sm.dispatch(SosAction.ReceiveGnssSample(makeSample(1L))) is SosTransitionResult.Applied)
        assertEquals(SosState.TRACKING, sm.snapshot.value.state)
        assertEquals(1L, sm.snapshot.value.lastGnssSequence)

        // Encerramento com confirmação
        assertTrue(sm.dispatch(SosAction.RequestCloseSession) is SosTransitionResult.Applied)
        assertEquals(SosState.CLOSING, sm.snapshot.value.state)

        // Após CLOSING, novas amostras GNSS são rejeitadas
        assertTrue(sm.dispatch(SosAction.ReceiveGnssSample(makeSample(2L))) is SosTransitionResult.Rejected)

        assertTrue(sm.dispatch(SosAction.ConfirmSessionClosed) is SosTransitionResult.Applied)
        assertEquals(SosState.CLOSED, sm.snapshot.value.state)

        // Reset preserva processedEventIds para impedir duplicidade após fechamento
        assertTrue(sm.dispatch(SosAction.ResetAfterTerminalState(rearmMonitoring = true)) is SosTransitionResult.Applied)
        assertEquals(SosState.MONITORING, sm.snapshot.value.state)
        assertTrue(
            sm.dispatch(SosAction.ReceiveSosTrigger(makeEvent("evt-1"))) is SosTransitionResult.IdempotentIgnored,
        )
    }

    @Test
    fun `rejects GNSS sample outside active session and rejects non-monotonic sequence`() {
        val sm = SosStateMachine(clock = ::nextNow)
        sm.dispatch(SosAction.ArmMonitoring("WRIST-01"))

        // Sem sessão ativa
        assertTrue(sm.dispatch(SosAction.ReceiveGnssSample(makeSample(1L))) is SosTransitionResult.Rejected)

        // Abre sessão
        sm.dispatch(SosAction.ReceiveSosTrigger(makeEvent("evt-2")))
        sm.dispatch(SosAction.ConfirmLocalEventSaved("evt-2"))
        sm.dispatch(SosAction.RequestRemoteSession("evt-2"))
        sm.dispatch(SosAction.ConfirmSessionCreated("em-2", hasGnssFix = true))

        assertTrue(sm.dispatch(SosAction.ReceiveGnssSample(makeSample(10L, eventId = "evt-2"))) is SosTransitionResult.Applied)
        // Sequência repetida ou regressiva ignorada
        assertTrue(sm.dispatch(SosAction.ReceiveGnssSample(makeSample(10L, eventId = "evt-2"))) is SosTransitionResult.IdempotentIgnored)
        assertTrue(sm.dispatch(SosAction.ReceiveGnssSample(makeSample(9L, eventId = "evt-2"))) is SosTransitionResult.IdempotentIgnored)
        // Dispositivo diferente rejeitado
        assertTrue(
            sm.dispatch(SosAction.ReceiveGnssSample(makeSample(11L, deviceId = "WRIST-OTHER", eventId = "evt-2"))) is SosTransitionResult.Rejected,
        )
        // Amostra de outro evento rejeitada
        assertTrue(
            sm.dispatch(SosAction.ReceiveGnssSample(makeSample(11L, eventId = "evt-other"))) is SosTransitionResult.Rejected,
        )
        // Amostra sem fix válido rejeitada
        assertTrue(
            sm.dispatch(SosAction.ReceiveGnssSample(makeSample(11L, eventId = "evt-2", fixType = GnssFixType.NO_FIX))) is SosTransitionResult.Rejected,
        )
    }

    @Test
    fun `missing GNSS fix does not block SOS session creation`() {
        val sm = SosStateMachine(clock = ::nextNow)
        sm.dispatch(SosAction.ArmMonitoring("WRIST-01"))
        sm.dispatch(SosAction.ReceiveSosTrigger(makeEvent("evt-no-fix", gnssFixValid = false)))
        sm.dispatch(SosAction.ConfirmLocalEventSaved("evt-no-fix"))
        sm.dispatch(SosAction.RequestRemoteSession("evt-no-fix"))

        val res = sm.dispatch(SosAction.ConfirmSessionCreated("em-no-fix", hasGnssFix = false))
        assertTrue(res is SosTransitionResult.Applied)
        assertEquals(SosState.WAITING_GNSS, sm.snapshot.value.state)
        assertFalse(sm.snapshot.value.hasValidGnssFix)
        assertNull(sm.snapshot.value.lastGnssSample)
    }

    @Test
    fun `rejects trigger from unassociated device when armed`() {
        val sm = SosStateMachine(clock = ::nextNow)
        sm.dispatch(SosAction.ArmMonitoring("WRIST-01"))

        val res = sm.dispatch(SosAction.ReceiveSosTrigger(makeEvent("evt-x", deviceId = "WRIST-INTRUDER")))
        assertTrue(res is SosTransitionResult.Rejected)
        assertEquals(SosState.MONITORING, sm.snapshot.value.state)
    }
}
