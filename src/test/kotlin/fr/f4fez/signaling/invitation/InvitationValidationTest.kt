/*
This program is free software: you can redistribute it and/or modify
it under the terms of the GNU General Public License as published by
the Free Software Foundation, either version 3 of the License,
or (at your option) any later version.

This program is distributed in the hope that it will be useful, but
WITHOUT ANY WARRANTY; without even the implied warranty of
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
General Public License for more details.

You should have received a copy of the GNU General Public License
along with this program. If not, see <https://www.gnu.org/licenses/>
 */

package fr.f4fez.signaling.invitation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class InvitationValidationTest {
    @Test
    fun `a callsign is trimmed and upper-cased`() {
        assertEquals("F4FEZ", InvitationValidation.normalizedCallsign("  f4fez "))
    }

    @Test
    fun `a null callsign is rejected`() {
        assertNull(InvitationValidation.normalizedCallsign(null))
    }

    @Test
    fun `a blank or malformed callsign is rejected`() {
        assertNull(InvitationValidation.normalizedCallsign("   "))
        assertNull(InvitationValidation.normalizedCallsign("hello world"))
        assertNull(InvitationValidation.normalizedCallsign("1234"))
    }

    @Test
    fun `an email is trimmed and keeps its case`() {
        assertEquals("Bob@Example.org", InvitationValidation.normalizedEmail("  Bob@Example.org "))
    }

    @Test
    fun `a null or blank email is rejected`() {
        assertNull(InvitationValidation.normalizedEmail(null))
        assertNull(InvitationValidation.normalizedEmail("   "))
    }

    @Test
    fun `an email that is not a bare address is rejected`() {
        assertNull(InvitationValidation.normalizedEmail("Bob <bob@example.org>"))
        assertNull(InvitationValidation.normalizedEmail("bob@localhost"))
        assertNull(InvitationValidation.normalizedEmail("bob@example.org, eve@example.org"))
        assertNull(InvitationValidation.normalizedEmail("no-at-sign"))
    }

    @Test
    fun `an email longer than 320 characters is rejected even when its shape is valid`() {
        val tooLong = "a".repeat(InvitationValidation.MAX_EMAIL_LENGTH - "@example.org".length + 1) + "@example.org"
        assertEquals(InvitationValidation.MAX_EMAIL_LENGTH + 1, tooLong.length)
        assertNull(InvitationValidation.normalizedEmail(tooLong))
        val atLimit = tooLong.substring(1)
        assertEquals(atLimit, InvitationValidation.normalizedEmail(atLimit))
    }
}
