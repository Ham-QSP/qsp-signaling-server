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
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

class InternalInvitationTest : StationApiTest() {
    @Autowired
    lateinit var invitations: InvitationRepository

    @Autowired
    lateinit var uses: InvitationUseRepository

    private val owner = uniqueSubject()
    private val station = lazy { provision(uniqueQrz(), owner to "OWNER") }

    private fun stored(
        kind: InvitationKind = InvitationKind.LINK,
        maxUses: Int = 3,
        callsign: String? = null,
        expiresAt: Instant = Instant.now().plusSeconds(3600),
        revokedAt: Instant? = null,
        closedAt: Instant? = null,
    ): Pair<InvitationEntity, String> {
        val code = InvitationCodes.generate()
        val now = Instant.now().truncatedTo(ChronoUnit.MILLIS)
        val entity = invitations.save(
            InvitationEntity(
                stationId = UUID.fromString(station.value), kind = kind, role = StationGrantRole.MEMBER,
                codeHash = InvitationCodes.hash(code), code = if (kind == InvitationKind.LINK) code else null,
                callsign = callsign, email = if (kind == InvitationKind.EMAIL) "a@b.fr" else null, maxUses = maxUses,
                createdBy = owner, createdAt = now, expiresAt = expiresAt.truncatedTo(ChronoUnit.MILLIS),
                revokedAt = revokedAt, closedAt = closedAt,
            ),
        ).block()!!
        return entity to code
    }

    private fun check(role: String, code: String): WebTestClient.ResponseSpec =
        client.asRole(role).post().uri("/internal/invitation/check")
            .header("Content-Type", "application/json").bodyValue("""{"code":"$code"}""").exchange()

    private fun assertInvalid(code: String) {
        val body = json(check("SYS_AUTH", code).expectStatus().isOk)
        assertFalse(body.get("valid").asBoolean())
        assertTrue(body.get("callsign") == null || body.get("callsign").isNull)
    }

    @Test
    fun `a valid link is valid without callsign`() {
        val body = json(check("SYS_AUTH", stored().second).expectStatus().isOk)
        assertTrue(body.get("valid").asBoolean())
        assertTrue(body.get("callsign") == null || body.get("callsign").isNull)
    }

    @Test
    fun `a valid email invitation gives its callsign`() {
        val body = json(check("SYS_AUTH", stored(InvitationKind.EMAIL, 1, "F4ABC").second).expectStatus().isOk)
        assertTrue(body.get("valid").asBoolean())
        assertEquals("F4ABC", body.get("callsign").asString())
    }

    @Test
    fun `unknown, revoked, expired, full and closed invitations are invalid`() {
        assertInvalid("unknown-code")
        assertInvalid(stored(revokedAt = Instant.now().minusSeconds(5)).second)
        assertInvalid(stored(expiresAt = Instant.now().minusSeconds(5)).second)
        val (full, fullCode) = stored(maxUses = 1)
        uses.save(InvitationUseEntity(full.id!!, uniqueSubject(), Instant.now())).block()
        assertInvalid(fullCode)
        assertInvalid(stored(InvitationKind.EMAIL, 1, "F4ABC", closedAt = Instant.now().minusSeconds(5)).second)
    }

    @Test
    fun `checking consumes nothing`() {
        val (inv, code) = stored(maxUses = 1)
        repeat(2) { assertTrue(json(check("SYS_AUTH", code).expectStatus().isOk).get("valid").asBoolean()) }
        assertEquals(0, uses.countByInvitationId(inv.id!!).block())
    }

    @Test
    fun `only SYS_AUTH may check`() {
        val code = stored().second
        client.asUser(uniqueSubject()).post().uri("/internal/invitation/check")
            .header("Content-Type", "application/json").bodyValue("""{"code":"$code"}""").exchange()
            .expectStatus().isForbidden
        check("ADMIN", code).expectStatus().isForbidden
        client.post().uri("/internal/invitation/check")
            .header("Content-Type", "application/json").bodyValue("""{"code":"$code"}""").exchange()
            .expectStatus().isUnauthorized
    }
}
