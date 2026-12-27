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
import tools.jackson.databind.JsonNode
import kotlin.test.assertEquals

/** A TRANSMITTER may use the station, but is not an owner: the owner operations stay refused. */
class StationTransmitterRoleTest : StationApiTest() {
    private val owner = uniqueSubject()
    private val transmitter = uniqueSubject()
    private val member = uniqueSubject()
    private val stationId = lazy { provision(uniqueQrz(), owner to "OWNER", transmitter to "TRANSMITTER", member to "MEMBER") }
    private val station get() = stationId.value

    private fun grants(): JsonNode =
        json(client.asUser(owner).get().uri("/station/$station/grant").exchange().expectStatus().isOk)

    private fun grantId(subject: String) = grants().first { it.get("subject").asString() == subject }.get("id").asString()

    private fun roles() = grants().associate { it.get("subject").asString() to it.get("role").asString() }

    @Test
    fun `a transmitter is refused the owner operations and the grants stay unchanged`() {
        val before = roles()
        val transmitterGrant = grantId(transmitter)
        val memberGrant = grantId(member)
        val json = "application/json"

        client.asUser(transmitter).post().uri("/station/$station/grant").header("Content-Type", json)
            .bodyValue("""{"subject":"${uniqueSubject()}","role":"MEMBER"}""").exchange().expectStatus().isForbidden
        client.asUser(transmitter).post().uri("/station/$station/grant").header("Content-Type", json)
            .bodyValue("""{"subject":"$transmitter","role":"OWNER"}""").exchange().expectStatus().isForbidden
        client.asUser(transmitter).put().uri("/station/$station/grant/$transmitterGrant").header("Content-Type", json)
            .bodyValue("""{"subject":"$transmitter","role":"OWNER"}""").exchange().expectStatus().isForbidden
        client.asUser(transmitter).delete().uri("/station/$station/grant/$memberGrant").exchange().expectStatus().isForbidden
        client.asUser(transmitter).post().uri("/station/$station/invitation").header("Content-Type", json)
            .bodyValue("""{"kind":"LINK","validity":"PT1H","maxUses":1,"role":"MEMBER"}""").exchange().expectStatus().isForbidden

        assertEquals(before, roles())
    }

    @Test
    fun `an owner grants the transmitter role and the station list gives it`() {
        val user = uniqueSubject()
        client.asUser(owner).post().uri("/station/$station/grant").header("Content-Type", "application/json")
            .bodyValue("""{"subject":"$user","role":"TRANSMITTER"}""").exchange().expectStatus().isOk

        assertEquals("TRANSMITTER", roles()[user])
        val listed = json(client.asUser(user).get().uri("/station").exchange().expectStatus().isOk)
        assertEquals("TRANSMITTER", listed.first { it.get("id").asString() == station }.get("role").asString())
    }
}
