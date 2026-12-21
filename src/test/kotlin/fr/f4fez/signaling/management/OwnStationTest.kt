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

/** `POST /station/@me`: the station of the user is named like their account, which the request does not give. */
class OwnStationTest : StationApiTest() {
    private fun takeOwn(subject: String, body: String = """{"description":"mine"}"""): WebTestClient.ResponseSpec =
        client.asUser(subject).post().uri("/station/@me")
            .header("Content-Type", "application/json").bodyValue(body).exchange()

    /** The grants of a station, read by one of its owners. */
    private fun grants(stationId: String, owner: String): Map<String, String> =
        client.asUser(owner).get().uri("/station/$stationId/grant").exchange()
            .expectStatus().isOk.let(::json).associate { it.get("subject").asString() to it.get("role").asString() }

    private fun station(stationId: String, owner: String): JsonNode =
        json(client.asUser(owner).get().uri("/station/$stationId").exchange().expectStatus().isOk)

    @Test
    fun `a user creates the station named like their account`() {
        val alice = uniqueQrz()

        val created = json(takeOwn(alice).expectStatus().isOk)

        assertEquals(alice, created.get("mainQRZ").asString())
        assertEquals("mine", created.get("description").asString())
        assertEquals("OWNER", created.get("role").asString())
        assertEquals(mapOf(alice to "OWNER"), grants(created.get("id").asString(), alice))
    }

    @Test
    fun `asking again changes nothing`() {
        val alice = uniqueQrz()
        val id = json(takeOwn(alice).expectStatus().isOk).get("id").asString()

        val again = json(takeOwn(alice, """{"description":"other"}""").expectStatus().isOk)

        assertEquals(id, again.get("id").asString())
        assertEquals("OWNER", again.get("role").asString())
        assertEquals("mine", again.get("description").asString())
        assertEquals(mapOf(alice to "OWNER"), grants(id, alice))
    }

    @Test
    fun `the user becomes owner of an existing station named like their account, whoever owns it`() {
        val bob = uniqueSubject()
        val qrz = uniqueQrz()
        val id = provision(qrz, bob to "OWNER", qrz to "MEMBER")

        val taken = json(takeOwn(qrz, """{"description":"other"}""").expectStatus().isOk)

        assertEquals(id, taken.get("id").asString())
        assertEquals("OWNER", taken.get("role").asString())
        assertEquals(mapOf(bob to "OWNER", qrz to "OWNER"), grants(id, bob))
        assertEquals("desc", station(id, bob).get("description").asString())
    }

    @Test
    fun `the name of the account is compared to the QRZ without the case`() {
        val bob = uniqueSubject()
        val qrz = uniqueQrz()
        val id = provision(qrz, bob to "OWNER")
        val user = qrz.lowercase()

        takeOwn(user).expectStatus().isOk

        assertEquals(mapOf(bob to "OWNER", user to "OWNER"), grants(id, bob))
    }

    @Test
    fun `the station named like the account is taken even by an owner of another station`() {
        val bob = uniqueSubject()
        val alice = uniqueQrz()
        provision(uniqueQrz(), alice to "OWNER")
        val id = provision(alice, bob to "OWNER")

        takeOwn(alice).expectStatus().isOk

        assertEquals(mapOf(bob to "OWNER", alice to "OWNER"), grants(id, bob))
    }

    @Test
    fun `a second own station is refused`() {
        val alice = uniqueQrz()
        provision(uniqueQrz(), alice to "OWNER")

        takeOwn(alice).expectStatus().isEqualTo(409)
    }

    @Test
    fun `an account name that is not a QRZ is refused`() {
        takeOwn("bad-name").expectStatus().isBadRequest
        takeOwn("A".repeat(21)).expectStatus().isBadRequest
    }

    @Test
    fun `the body can neither name the station nor choose the owner`() {
        val alice = uniqueQrz()

        val created = json(
            takeOwn(
                alice,
                """{"mainQRZ":"SOMEONE_ELSE","description":"","grants":[{"subject":"SOMEONE_ELSE","role":"OWNER"}]}""",
            ).expectStatus().isOk,
        )

        assertEquals(alice, created.get("mainQRZ").asString())
        assertEquals(mapOf(alice to "OWNER"), grants(created.get("id").asString(), alice))
    }

    @Test
    fun `a description is not required`() {
        val alice = uniqueQrz()

        assertEquals("", json(takeOwn(alice, "{}").expectStatus().isOk).get("description").asString())
    }

    @Test
    fun `an anonymous caller is refused`() {
        client.post().uri("/station/@me").header("Content-Type", "application/json")
            .bodyValue("""{"description":""}""").exchange()
            .expectStatus().isUnauthorized
    }

    @Test
    fun `creating a station stays reserved to the administrators`() {
        client.asUser(uniqueSubject()).post().uri("/station").header("Content-Type", "application/json")
            .bodyValue("""{"mainQRZ":"${uniqueQrz()}","description":"","grants":[{"subject":"A","role":"OWNER"}]}""")
            .exchange().expectStatus().isForbidden
    }
}
