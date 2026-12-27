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
import fr.f4fez.signaling.management.dal.StationGrantRepository
import fr.f4fez.signaling.management.dal.StationGrantRole
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.RepeatedTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.reactive.server.WebTestClient
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

class UserInvitationApiTest : StationApiTest() {
    @Autowired
    lateinit var invitations: InvitationRepository

    @Autowired
    lateinit var uses: InvitationUseRepository

    @Autowired
    lateinit var grants: StationGrantRepository

    private val owner = uniqueSubject()
    private val station = lazy { provision(uniqueQrz(), owner to "OWNER") }

    private fun stored(
        kind: InvitationKind = InvitationKind.LINK,
        role: StationGrantRole = StationGrantRole.MEMBER,
        maxUses: Int = 3,
        callsign: String? = null,
        expiresAt: Instant = Instant.now().plusSeconds(3600),
        revokedAt: Instant? = null,
        code: String = InvitationCodes.generate(),
    ): Pair<InvitationEntity, String> {
        val now = Instant.now().truncatedTo(ChronoUnit.MILLIS)
        val entity = invitations.save(
            InvitationEntity(
                stationId = UUID.fromString(station.value), kind = kind, role = role,
                codeHash = InvitationCodes.hash(code), code = if (kind == InvitationKind.LINK) code else null,
                callsign = callsign, email = if (kind == InvitationKind.EMAIL) "a@b.fr" else null, maxUses = maxUses,
                createdBy = owner, createdAt = now, expiresAt = expiresAt.truncatedTo(ChronoUnit.MILLIS),
                revokedAt = revokedAt,
            ),
        ).block()!!
        return entity to code
    }

    private fun post(subject: String, uri: String, code: String? = null): WebTestClient.ResponseSpec {
        val spec = client.asUser(subject).post().uri(uri)
        return if (code == null) spec.exchange() else spec.header("Content-Type", "application/json").bodyValue("""{"code":"$code"}""").exchange()
    }

    private fun roleOf(subject: String): StationGrantRole? =
        grants.findByStationIdAndSubject(UUID.fromString(station.value), subject).block()?.role

    @Test
    fun `lookup of a valid link gives the detail and the current role`() {
        val (inv, code) = stored(role = StationGrantRole.OWNER)
        val user = uniqueSubject()
        val body = json(post(user, "/invitation/lookup", code).expectStatus().isOk)
        assertEquals(inv.id.toString(), body.get("id").asString())
        assertEquals("LINK", body.get("kind").asString())
        assertEquals("OWNER", body.get("role").asString())
        assertEquals(owner, body.get("createdBy").asString())
        assertEquals("desc", body.get("stationDescription").asString())
        assertNotNull(body.get("stationQrz"))
        assertNotNull(body.get("expiresAt"))
        assertTrue(body.get("currentRole") == null || body.get("currentRole").isNull)
        assertEquals("OWNER", json(post(owner, "/invitation/lookup", code).expectStatus().isOk).get("currentRole").asString())
    }

    @Test
    fun `unknown, revoked, expired, full and closed codes give the same 404`() {
        val user = uniqueSubject()
        val bodies = mutableListOf<String>()
        fun check(code: String) {
            val body = json(post(user, "/invitation/lookup", code).expectStatus().isNotFound)
            bodies += "${body.get("status")} ${body.get("error")} ${body.get("path")} ${body.get("message")}"
        }
        check("unknown-code")
        check(stored(revokedAt = Instant.now().minusSeconds(5)).second)
        check(stored(expiresAt = Instant.now().minusSeconds(5)).second)
        val (full, fullCode) = stored(maxUses = 1)
        uses.save(InvitationUseEntity(full.id!!, uniqueSubject(), Instant.now())).block()
        check(fullCode)
        val (closed, closedCode) = stored()
        invitations.save(closed.copy(closedAt = Instant.now())).block()
        check(closedCode)
        assertEquals(1, bodies.toSet().size, bodies.toString())
        post(user, "/invitation/accept", "unknown-code").expectStatus().isNotFound
        post(user, "/invitation/decline", "unknown-code").expectStatus().isNotFound
    }

    @Test
    fun `accepting creates a grant with the role of the invitation and counts one use`() {
        val (inv, code) = stored(role = StationGrantRole.MEMBER)
        val user = uniqueSubject()
        val body = json(post(user, "/invitation/accept", code).expectStatus().isOk)
        assertEquals(station.value, body.get("id").asString())
        assertEquals("MEMBER", body.get("role").asString())
        assertEquals(StationGrantRole.MEMBER, roleOf(user))
        assertEquals(1, uses.countByInvitationId(inv.id!!).block())
    }

    @Test
    fun `the same user cannot accept a link twice`() {
        val (inv, code) = stored()
        val user = uniqueSubject()
        post(user, "/invitation/accept", code).expectStatus().isOk
        post(user, "/invitation/accept", code).expectStatus().isEqualTo(409)
        assertEquals(1, uses.countByInvitationId(inv.id!!).block())
    }

    @Test
    fun `accepting a full link gives 409`() {
        val (_, code) = stored(maxUses = 1)
        post(uniqueSubject(), "/invitation/accept", code).expectStatus().isOk
        post(uniqueSubject(), "/invitation/accept", code).expectStatus().isEqualTo(409)
    }

    @Test
    fun `declining a link consumes nothing`() {
        val (inv, code) = stored(maxUses = 1)
        val user = uniqueSubject()
        post(user, "/invitation/decline", code).expectStatus().isNoContent
        assertEquals(0, uses.countByInvitationId(inv.id!!).block())
        assertNull(roleOf(user))
        post(user, "/invitation/accept", code).expectStatus().isOk
    }

    @Test
    fun `a member invitation leaves an owner owner, an owner invitation promotes a member`() {
        val (_, memberCode) = stored(role = StationGrantRole.MEMBER)
        post(owner, "/invitation/accept", memberCode).expectStatus().isOk
        assertEquals(StationGrantRole.OWNER, roleOf(owner))

        val member = uniqueSubject()
        post(member, "/invitation/accept", memberCode).expectStatus().isOk
        assertEquals(StationGrantRole.MEMBER, roleOf(member))
        val (_, ownerCode) = stored(role = StationGrantRole.OWNER)
        val body = json(post(member, "/invitation/accept", ownerCode).expectStatus().isOk)
        assertEquals("OWNER", body.get("role").asString())
        assertEquals(StationGrantRole.OWNER, roleOf(member))
    }

    @Test
    fun `a transmitter invitation raises a member`() {
        val member = uniqueSubject()
        post(member, "/invitation/accept", stored(role = StationGrantRole.MEMBER).second).expectStatus().isOk
        assertEquals(StationGrantRole.MEMBER, roleOf(member))
        post(member, "/invitation/accept", stored(role = StationGrantRole.TRANSMITTER).second).expectStatus().isOk
        assertEquals(StationGrantRole.TRANSMITTER, roleOf(member))
    }

    @Test
    fun `a transmitter invitation never lowers an owner`() {
        post(owner, "/invitation/accept", stored(role = StationGrantRole.TRANSMITTER).second).expectStatus().isOk
        assertEquals(StationGrantRole.OWNER, roleOf(owner))
    }

    @Test
    fun `an owner invitation raises a transmitter to owner`() {
        val user = uniqueSubject()
        post(user, "/invitation/accept", stored(role = StationGrantRole.TRANSMITTER).second).expectStatus().isOk
        post(user, "/invitation/accept", stored(role = StationGrantRole.OWNER).second).expectStatus().isOk
        assertEquals(StationGrantRole.OWNER, roleOf(user))
    }

    @Test
    fun `a member invitation never lowers a transmitter`() {
        val user = uniqueSubject()
        post(user, "/invitation/accept", stored(role = StationGrantRole.TRANSMITTER).second).expectStatus().isOk
        post(user, "/invitation/accept", stored(role = StationGrantRole.MEMBER).second).expectStatus().isOk
        assertEquals(StationGrantRole.TRANSMITTER, roleOf(user))
    }

    @RepeatedTest(5)
    fun `two users racing for the last place yield exactly one success`() {
        val (inv, code) = stored(maxUses = 1)
        val statuses = Flux.merge(
            listOf(uniqueSubject(), uniqueSubject()).map { user ->
                Mono.fromCallable { post(user, "/invitation/accept", code).returnResult(String::class.java).status.value() }
                    .subscribeOn(reactor.core.scheduler.Schedulers.boundedElastic())
            },
        ).collectList().block()!!.sorted()
        assertEquals(listOf(200, 409), statuses)
        assertEquals(1, uses.countByInvitationId(inv.id!!).block())
    }

    @Test
    fun `me lists the usable e-mail invitations of the caller callsign only`() {
        val user = uniqueSubject()
        val (mine, _) = stored(kind = InvitationKind.EMAIL, maxUses = 1, callsign = user)
        stored(kind = InvitationKind.EMAIL, maxUses = 1, callsign = uniqueSubject())
        stored(kind = InvitationKind.LINK)
        stored(kind = InvitationKind.EMAIL, maxUses = 1, callsign = user, expiresAt = Instant.now().minusSeconds(5))
        val items = json(client.asUser(user.lowercase()).get().uri("/invitation/@me").exchange().expectStatus().isOk).toList()
        assertEquals(listOf(mine.id.toString()), items.map { it.get("id").asString() })
        assertEquals("EMAIL", items.single().get("kind").asString())
    }

    @Test
    fun `an e-mail invitation of another callsign gives 404 on lookup, accept and by id`() {
        val (inv, code) = stored(kind = InvitationKind.EMAIL, maxUses = 1, callsign = uniqueSubject())
        val user = uniqueSubject()
        post(user, "/invitation/lookup", code).expectStatus().isNotFound
        post(user, "/invitation/accept", code).expectStatus().isNotFound
        post(user, "/invitation/${inv.id}/accept").expectStatus().isNotFound
        post(user, "/invitation/${inv.id}/decline").expectStatus().isNotFound
        assertNull(invitations.findById(inv.id!!).block()!!.closedAt)
    }

    @Test
    fun `accepting an e-mail invitation by id grants and closes it`() {
        val user = uniqueSubject()
        val (inv, _) = stored(kind = InvitationKind.EMAIL, maxUses = 1, callsign = user, role = StationGrantRole.OWNER)
        val body = json(post(user, "/invitation/${inv.id}/accept").expectStatus().isOk)
        assertEquals("OWNER", body.get("role").asString())
        assertEquals(StationGrantRole.OWNER, roleOf(user))
        assertNotNull(invitations.findById(inv.id!!).block()!!.closedAt)
        post(user, "/invitation/${inv.id}/accept").expectStatus().isNotFound
    }

    @Test
    fun `declining an e-mail invitation closes it without a grant`() {
        val user = uniqueSubject()
        val (inv, _) = stored(kind = InvitationKind.EMAIL, maxUses = 1, callsign = user)
        post(user, "/invitation/${inv.id}/decline").expectStatus().isNoContent
        assertNotNull(invitations.findById(inv.id!!).block()!!.closedAt)
        assertNull(roleOf(user))
    }

    @Test
    fun `an e-mail invitation is accepted by its code too, and closed`() {
        val user = uniqueSubject()
        val (inv, code) = stored(kind = InvitationKind.EMAIL, maxUses = 1, callsign = user)
        post(user, "/invitation/accept", code).expectStatus().isOk
        assertNotNull(invitations.findById(inv.id!!).block()!!.closedAt)
    }

    private fun preview(code: String): WebTestClient.ResponseSpec =
        client.post().uri("/invitation/preview").header("Content-Type", "application/json").bodyValue("{\"code\":\"$code\"}").exchange()

    @Test
    fun `preview without sign in gives only the station and the inviter`() {
        val (_, code) = stored(role = StationGrantRole.OWNER)
        val body = json(preview(code).expectStatus().isOk)
        assertNotNull(body.get("stationQrz"))
        assertEquals(owner, body.get("createdBy").asString())
        assertEquals(setOf("stationQrz", "createdBy"), body.propertyNames().toSet())
    }

    @Test
    fun `preview gives the same 404 for unknown, revoked and expired codes`() {
        val codes = listOf(
            "unknown",
            stored(revokedAt = Instant.now().minusSeconds(5)).second,
            stored(expiresAt = Instant.now().minusSeconds(5)).second,
        )
        val bodies = codes.map { json(preview(it).expectStatus().isNotFound).let { b -> "${b.get("status")} ${b.get("error")} ${b.get("message")}" } }
        assertEquals(1, bodies.toSet().size, bodies.toString())
    }

    @Test
    fun `the user routes need authentication`() {
        client.post().uri("/invitation/lookup").header("Content-Type", "application/json").bodyValue("""{"code":"x"}""")
            .exchange().expectStatus().isUnauthorized
    }
}
