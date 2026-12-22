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

import fr.f4fez.signaling.error.InvalidRequest
import fr.f4fez.signaling.invitation.dto.InvitationCreate
import fr.f4fez.signaling.management.dal.StationEntity
import fr.f4fez.signaling.management.dal.StationGrantRepository
import fr.f4fez.signaling.management.dal.StationGrantRole
import fr.f4fez.signaling.management.dal.StationRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import reactor.core.publisher.Mono
import reactor.test.StepVerifier
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** The rejections and failure paths of the service, without a database. */
class InvitationServiceRulesTest {
    private val stationId = UUID.randomUUID()
    private val saves = mutableListOf<InvitationEntity>()
    private val deleted = mutableListOf<UUID>()
    private val invitations = mock(InvitationRepository::class.java) { call ->
        when (call.method.name) {
            "save" -> (call.arguments[0] as InvitationEntity).copy(id = UUID.randomUUID()).also { saves.add(it) }.let { Mono.just(it) }
            "deleteById" -> { deleted.add(call.arguments[0] as UUID); Mono.empty<Void>() }
            else -> null
        }
    }
    private val uses = mock(InvitationUseRepository::class.java)
    private val grants = mock(StationGrantRepository::class.java)
    private val stations = mock(StationRepository::class.java)
    private var mailResult: Mono<Void> = Mono.empty()
    private var mails = 0
    private val mailer = object : InvitationMailer {
        override fun send(email: String, invitedBy: String, stationQrz: String, role: StationGrantRole, expiresAt: Instant, url: String): Mono<Void> {
            mails++
            return mailResult
        }
    }
    private val properties = InvitationProperties()
    private val service = InvitationService(invitations, uses, grants, stations, QspProperties(), properties, mailer)

    private fun link(validity: Duration? = Duration.ofDays(1), maxUses: Int? = 2) =
        InvitationCreate(InvitationKind.LINK, StationGrantRole.MEMBER, validity = validity, maxUses = maxUses)

    private fun email(callsign: String? = "F4FEZ", email: String? = "bob@example.org") =
        InvitationCreate(InvitationKind.EMAIL, StationGrantRole.MEMBER, callsign = callsign, email = email)

    private fun assertInvalid(request: InvitationCreate, fragment: String) {
        StepVerifier.create(service.create(stationId, "owner", request))
            .expectErrorSatisfies {
                assertTrue(it is InvalidRequest, it.toString())
                assertTrue(it.message!!.contains(fragment), it.message)
            }
            .verify()
        assertEquals(0, saves.size)
        assertEquals(0, mails)
    }

    @Test
    fun `a link without validity is rejected`() = assertInvalid(link(validity = null), "validity")

    @Test
    fun `a link with a zero validity is rejected`() = assertInvalid(link(validity = Duration.ZERO), "validity")

    @Test
    fun `a link with a negative validity is rejected`() = assertInvalid(link(validity = Duration.ofHours(-1)), "validity")

    @Test
    fun `a link valid longer than the maximum is rejected`() =
        assertInvalid(link(validity = properties.maxValidity.plusSeconds(1)), "validity")

    @Test
    fun `a link without a use count is rejected`() = assertInvalid(link(maxUses = null), "maxUses")

    @Test
    fun `a link with fewer than one use is rejected`() = assertInvalid(link(maxUses = 0), "maxUses")

    @Test
    fun `a link with more uses than the maximum is rejected`() = assertInvalid(link(maxUses = properties.maxUses + 1), "maxUses")

    @Test
    fun `an email invitation without a callsign is rejected`() = assertInvalid(email(callsign = null), "callsign")

    @Test
    fun `an email invitation with an invalid callsign is rejected`() = assertInvalid(email(callsign = "not a callsign"), "callsign")

    @Test
    fun `an email invitation without an address is rejected`() = assertInvalid(email(email = null), "email")

    @Test
    fun `an email invitation with an invalid address is rejected`() = assertInvalid(email(email = "Bob <bob@example.org>"), "email")

    @Test
    fun `an email invitation to an unknown station is a 404 and mails nothing`() {
        `when`(stations.findById(stationId)).thenReturn(Mono.empty())

        StepVerifier.create(service.create(stationId, "owner", email()))
            .expectErrorSatisfies { assertEquals(HttpStatus.NOT_FOUND, (it as ResponseStatusException).statusCode) }
            .verify()
        assertEquals(0, saves.size)
        assertEquals(0, mails)
    }

    @Test
    fun `an invitation whose mail fails is deleted and answered with a 502`() {
        `when`(stations.findById(stationId)).thenReturn(Mono.just(StationEntity("F6ABC", "d", stationId)))
        mailResult = Mono.error(IllegalStateException("smtp down"))

        StepVerifier.create(service.create(stationId, "owner", email()))
            .expectErrorSatisfies {
                assertEquals(HttpStatus.BAD_GATEWAY, (it as ResponseStatusException).statusCode)
                assertNull(it.cause)
            }
            .verify()
        assertEquals(listOf(saves.single().id), deleted)
        assertEquals(1, mails)
    }

    @Test
    fun `an invitation is usable only while it has places and is neither revoked, closed nor expired`() {
        val now = Instant.now()
        val base = InvitationEntity(
            stationId = stationId, kind = InvitationKind.LINK, role = StationGrantRole.MEMBER, codeHash = "h", code = "c",
            callsign = null, email = null, maxUses = 2, createdBy = "o", createdAt = now, expiresAt = now.plusSeconds(60),
        )
        assertTrue(service.isUsable(base, 1, now))
        assertEquals(false, service.isUsable(base, 2, now))
        assertEquals(false, service.isUsable(base.copy(revokedAt = now), 0, now))
        assertEquals(false, service.isUsable(base.copy(closedAt = now), 0, now))
        assertEquals(false, service.isUsable(base.copy(expiresAt = now.minusSeconds(1)), 0, now))
    }
}
