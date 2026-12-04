package br.edu.pulseirasos.android.domain.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmergencyContactTest {

    @Test
    fun `accepts valid E164 international phone numbers`() {
        assertTrue(EmergencyContact.isValidE164("+5511999990001"))
        assertTrue(EmergencyContact.isValidE164("+14155552671"))
    }

    @Test
    fun `rejects invalid phone formats without country prefix or invalid characters`() {
        assertFalse(EmergencyContact.isValidE164("11999990001"))
        assertFalse(EmergencyContact.isValidE164("+05511999990001"))
        assertFalse(EmergencyContact.isValidE164("+55 11 99999-0001"))
        assertFalse(EmergencyContact.isValidE164("+1234"))
    }

    @Test
    fun `validates primary e-mail channel cleanly`() {
        assertTrue(EmergencyContact.isValidEmail("ana.souza@example.com"))
        assertTrue(EmergencyContact.isValidEmail(" contato+sos@dominio.edu.br "))
        assertFalse(EmergencyContact.isValidEmail(""))
        assertFalse(EmergencyContact.isValidEmail("sem-arroba.com"))
        assertFalse(EmergencyContact.isValidEmail("usuario@localhost"))
    }
}
