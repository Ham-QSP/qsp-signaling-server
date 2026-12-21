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
import org.springframework.test.web.reactive.server.WebTestClient
import tools.jackson.databind.JsonNode
import kotlin.test.assertEquals

class OwnStationTest : StationApiTest() {
    private fun takeOwn(subject: String, qrz: String, description: String = "mine"): WebTestClient.ResponseSpec =
        client.asUser(subject).post().uri("/station/@me")
            .header("Content-Type", "application/json")
            .bodyValue("""{"mainQRZ":"$qrz","description":"$description"}""").exchange()

    /** The grants of a station, read by one of its owners. */
    private fun grants(stationId: String, owner: String): Map<String, String> =
        client.asUser(owner).get().uri("/station/$stationId/grant").exchange()
            .expectStatus().isOk.let(::json).associate { it.get("subject").asString() to it.get("role").asString() }

    private fun station(stationId: String, owner: String): JsonNode =
        json(client.asUser(owner).get().uri("/station/$stationId").exchange().expectStatus().isOk)

    @Test
    fun `a user creates a station of their own`() {
        val alice = uniqueSubject()

        val created = json(takeOwn(alice, uniqueQrz()).expectStatus().isOk)

        assertEquals("OWNER", created.get("role").asString())
        assertEquals(mapOf(alice to "OWNER"), grants(created.get("id").asString(), alice))
    }

    @Test
    fun `asking again for the same station changes nothing`() {
        val alice = uniqueSubject()
        val qrz = uniqueQrz()
        val id = json(takeOwn(alice, qrz).expectStatus().isOk).get("id").asString()

        val again = json(takeOwn(alice, qrz).expectStatus().isOk)

        assertEquals(id, again.get("id").asString())
        assertEquals("OWNER", again.get("role").asString())
        assertEquals(mapOf(alice to "OWNER"), grants(id, alice))
    }

    @Test
    fun `the user named like an existing station becomes its owner`() {
        val bob = uniqueSubject()
        val qrz = uniqueQrz()
        val id = provision(qrz, bob to "OWNER")
        // The name of the user is compared to the QRZ without the case
        val user = qrz.lowercase()

        val taken = json(takeOwn(user, qrz, description = "other").expectStatus().isOk)

        assertEquals(id, taken.get("id").asString())
        assertEquals("OWNER", taken.get("role").asString())
        assertEquals(mapOf(bob to "OWNER", user to "OWNER"), grants(id, bob))
        assertEquals("desc", station(id, bob).get("description").asString())
    }

    @Test
    fun `the user named like an existing station becomes its owner even as a member or owner of another one`() {
        val bob = uniqueSubject()
        val qrz = uniqueQrz()
        val id = provision(qrz, bob to "OWNER", qrz to "MEMBER")
        takeOwn(qrz, uniqueQrz()).expectStatus().isOk

        takeOwn(qrz, qrz).expectStatus().isOk

        assertEquals(mapOf(bob to "OWNER", qrz to "OWNER"), grants(id, bob))
    }

    @Test
    fun `a station that is not named like the user cannot be taken`() {
        val alice = uniqueSubject()
        val bob = uniqueSubject()
        val qrz = uniqueQrz()
        val id = provision(qrz, bob to "OWNER", alice to "MEMBER")
        val stranger = uniqueSubject()

        takeOwn(alice, qrz).expectStatus().isForbidden
        takeOwn(stranger, qrz).expectStatus().isForbidden

        assertEquals(mapOf(bob to "OWNER", alice to "MEMBER"), grants(id, bob))
    }

    @Test
    fun `a second own station is refused`() {
        val alice = uniqueSubject()
        takeOwn(alice, uniqueQrz()).expectStatus().isOk

        takeOwn(alice, uniqueQrz()).expectStatus().isEqualTo(409)

        client.asUser(alice).get().uri("/station").exchange().expectStatus().isOk
            .expectBody(String::class.java).returnResult().responseBody!!
            .let { assertEquals(1, mapper.readTree(it).size()) }
    }

    @Test
    fun `an invalid indicative is refused`() {
        takeOwn(uniqueSubject(), "f4-xyz").expectStatus().isBadRequest
    }

    @Test
    fun `the body cannot choose the owner`() {
        val alice = uniqueSubject()
        val qrz = uniqueQrz()

        val created = json(
            client.asUser(alice).post().uri("/station/@me").header("Content-Type", "application/json")
                .bodyValue("""{"mainQRZ":"$qrz","description":"","grants":[{"subject":"SOMEONE_ELSE","role":"OWNER"}]}""")
                .exchange().expectStatus().isOk,
        )

        assertEquals(mapOf(alice to "OWNER"), grants(created.get("id").asString(), alice))
    }

    @Test
    fun `an anonymous caller is refused`() {
        client.post().uri("/station/@me").header("Content-Type", "application/json")
            .bodyValue("""{"mainQRZ":"${uniqueQrz()}","description":""}""").exchange()
            .expectStatus().isUnauthorized
    }

    @Test
    fun `creating a station stays reserved to the administrators`() {
        client.asUser(uniqueSubject()).post().uri("/station").header("Content-Type", "application/json")
            .bodyValue("""{"mainQRZ":"${uniqueQrz()}","description":"","grants":[{"subject":"A","role":"OWNER"}]}""")
            .exchange().expectStatus().isForbidden
    }
}
