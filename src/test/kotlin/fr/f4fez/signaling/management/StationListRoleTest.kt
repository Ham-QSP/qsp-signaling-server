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
package fr.f4fez.signaling.management

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class StationListRoleTest : StationApiTest() {
    private fun roles(subject: String): Map<String, String?> =
        json(client.asUser(subject).get().uri("/station").exchange().expectStatus().isOk)
            .associate { it.get("id").asString() to it.get("role")?.asString() }

    @Test
    fun `the list gives the role of the caller on each station`() {
        val alice = uniqueSubject()
        val bob = uniqueSubject()
        val first = provision(uniqueQrz(), alice to "OWNER")
        val second = provision(uniqueQrz(), alice to "MEMBER", bob to "OWNER")

        assertEquals(mapOf(first to "OWNER", second to "MEMBER"), roles(alice))
        assertEquals(mapOf(second to "OWNER"), roles(bob))
    }
}
