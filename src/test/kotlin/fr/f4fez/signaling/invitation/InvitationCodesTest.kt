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
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class InvitationCodesTest {
    @Test
    fun `a generated code has 43 base64url characters`() {
        val code = InvitationCodes.generate()
        assertEquals(43, code.length)
        assertTrue(code.matches(Regex("[A-Za-z0-9_-]{43}")))
    }

    @Test
    fun `two generated codes differ`() {
        assertNotEquals(InvitationCodes.generate(), InvitationCodes.generate())
    }

    @Test
    fun `the hash is 64 hex characters and stable`() {
        val hash = InvitationCodes.hash("abc")
        assertTrue(hash.matches(Regex("[0-9a-f]{64}")))
        assertEquals(hash, InvitationCodes.hash("abc"))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", hash)
        assertNotEquals(hash, InvitationCodes.hash("abd"))
    }
}
