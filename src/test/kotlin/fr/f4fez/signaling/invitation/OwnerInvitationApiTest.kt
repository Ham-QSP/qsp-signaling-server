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

import fr.f4fez.signaling.management.StationApiTest
import fr.f4fez.signaling.management.dal.StationGrantRole
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.reactive.server.WebTestClient
import tools.jackson.databind.JsonNode
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

class OwnerInvitationApiTest : StationApiTest() {
    @Autowired
    lateinit var invitations: InvitationRepository

    @Autowired
    lateinit var uses: InvitationUseRepository

    private val owner = uniqueSubject()
    private val member = uniqueSubject()
    private lateinit var station: String

    private fun setUpStation() {
        station = provision(uniqueQrz(), owner to "OWNER", member to "MEMBER")
    }

    private fun create(subject: String, body: String): WebTestClient.ResponseSpec {
        setUpStationIfNeeded()
        return client.asUser(subject).post().uri("/station/$station/invitation")
            .header("Content-Type", "application/json").bodyValue(body).exchange()
    }

    private fun setUpStationIfNeeded() {
        if (!::station.isInitialized) setUpStation()
    }

    private fun link(validity: String = "PT168H", maxUses: Int = 5) =
        """{"kind":"LINK","validity":"$validity","maxUses":$maxUses,"role":"MEMBER"}"""

    private fun list(subject: String = owner): WebTestClient.ResponseSpec {
        setUpStationIfNeeded()
        return client.asUser(subject).get().uri("/station/$station/invitation").exchange()
    }

    private fun listed(): List<JsonNode> = json(list().expectStatus().isOk).toList()

    private fun stored(
        kind: InvitationKind = InvitationKind.LINK,
        expiresAt: Instant = Instant.now().plusSeconds(3600),
        revokedAt: Instant? = null,
        code: String? = InvitationCodes.generate(),
    ): InvitationEntity {
        setUpStationIfNeeded()
        val now = Instant.now().truncatedTo(ChronoUnit.MILLIS)
        return invitations.save(
            InvitationEntity(
                stationId = UUID.fromString(station), kind = kind, role = StationGrantRole.MEMBER,
                codeHash = InvitationCodes.hash(code ?: InvitationCodes.generate()), code = code,
                callsign = null, email = if (kind == InvitationKind.EMAIL) "a@b.fr" else null, maxUses = 3,
                createdBy = owner, createdAt = now, expiresAt = expiresAt.truncatedTo(ChronoUnit.MILLIS),
                revokedAt = revokedAt,
            ),
        ).block()!!
    }

    @Test
    fun `an owner creates a link whose url carries the code`() {
        val body = json(create(owner, link()).expectStatus().isOk)
        val url = body.get("url").asString()
        assertTrue(url.startsWith("http://localhost:3000/invit?code="), url)
        assertEquals(43, url.substringAfter("code=").length)
        assertEquals("LINK", body.get("kind").asString())
        assertEquals("MEMBER", body.get("role").asString())
        assertEquals(5, body.get("maxUses").asInt())
        assertEquals(0, body.get("uses").asInt())
        assertEquals(owner, body.get("createdBy").asString())
    }

    @Test
    fun `the list gives the same url again, and none for an e-mail invitation`() {
        val created = json(create(owner, link()).expectStatus().isOk)
        val email = stored(kind = InvitationKind.EMAIL, code = null)
        val items = listed()
        assertEquals(created.get("url").asString(), items.single { it.get("id").asString() == created.get("id").asString() }.get("url").asString())
        val emailItem = items.single { it.get("id").asString() == email.id.toString() }
        assertTrue(emailItem.get("url") == null || emailItem.get("url").isNull)
        assertEquals("EMAIL", emailItem.get("kind").asString())
    }

    @Test
    fun `a member and a stranger get 403 on create, list and revoke`() {
        setUpStation()
        val id = stored().id
        listOf(member, uniqueSubject()).forEach { subject ->
            create(subject, link()).expectStatus().isForbidden
            list(subject).expectStatus().isForbidden
            client.asUser(subject).delete().uri("/station/$station/invitation/$id").exchange().expectStatus().isForbidden
            client.asUser(subject).get().uri("/station/$station/invitation/limits").exchange().expectStatus().isForbidden
        }
    }

    @Test
    fun `an admin without a grant is refused`() {
        setUpStation()
        client.asRole("ADMIN").get().uri("/station/$station/invitation").exchange().expectStatus().isForbidden
    }

    @Test
    fun `values above the limits or below one are refused with 400`() {
        create(owner, link(validity = "PT721H")).expectStatus().isBadRequest
        create(owner, link(maxUses = 51)).expectStatus().isBadRequest
        create(owner, link(maxUses = 0)).expectStatus().isBadRequest
        create(owner, link(validity = "PT0S")).expectStatus().isBadRequest
        create(owner, link(validity = "PT720H")).expectStatus().isOk
        create(owner, link(maxUses = 50)).expectStatus().isOk
    }

    @Test
    fun `the e-mail kind is not available yet`() {
        create(owner, """{"kind":"EMAIL","validity":"PT168H","maxUses":1,"role":"MEMBER"}""").expectStatus().isBadRequest
    }

    @Test
    fun `the list counts the uses and leaves out revoked, expired and closed invitations`() {
        val used = stored()
        uses.save(InvitationUseEntity(used.id!!, "someone", Instant.now().truncatedTo(ChronoUnit.MILLIS))).block()
        val revoked = stored(revokedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS))
        val expired = stored(expiresAt = Instant.now().minusSeconds(60))
        val closed = invitations.save(stored().copy(closedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS))).block()!!
        val full = stored()
        repeat(3) { uses.save(InvitationUseEntity(full.id!!, "s$it", Instant.now().truncatedTo(ChronoUnit.MILLIS))).block() }
        val items = listed()
        assertEquals(1, items.single { it.get("id").asString() == used.id.toString() }.get("uses").asInt())
        val ids = items.map { it.get("id").asString() }
        listOf(revoked, expired, closed, full).forEach { assertFalse(ids.contains(it.id.toString())) }
    }

    @Test
    fun `revoking removes the invitation from the list`() {
        val created = json(create(owner, link()).expectStatus().isOk).get("id").asString()
        client.asUser(owner).delete().uri("/station/$station/invitation/$created").exchange().expectStatus().isNoContent
        assertFalse(listed().any { it.get("id").asString() == created })
    }

    @Test
    fun `revoking an invitation of another station gives 404`() {
        val other = provision(uniqueQrz(), owner to "OWNER")
        val foreign = json(
            client.asUser(owner).post().uri("/station/$other/invitation")
                .header("Content-Type", "application/json").bodyValue(link()).exchange().expectStatus().isOk,
        ).get("id").asString()
        setUpStationIfNeeded()
        client.asUser(owner).delete().uri("/station/$station/invitation/$foreign").exchange().expectStatus().isNotFound
    }

    @Test
    fun `limits gives the configured values`() {
        setUpStation()
        val body = json(client.asUser(owner).get().uri("/station/$station/invitation/limits").exchange().expectStatus().isOk)
        assertEquals("PT720H", body.get("maxValidity").asString())
        assertEquals(50, body.get("maxUses").asInt())
        assertEquals("PT168H", body.get("emailValidity").asString())
    }
}
