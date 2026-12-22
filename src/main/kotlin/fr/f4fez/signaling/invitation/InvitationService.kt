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
import fr.f4fez.signaling.invitation.dto.Invitation
import fr.f4fez.signaling.invitation.dto.InvitationCreate
import fr.f4fez.signaling.invitation.dto.InvitationLimits
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@Service
class InvitationService(
    private val invitations: InvitationRepository,
    private val uses: InvitationUseRepository,
    private val qsp: QspProperties,
    private val properties: InvitationProperties,
) {
    fun createLink(stationId: UUID, subject: String, request: InvitationCreate): Mono<Invitation> {
        if (request.kind != InvitationKind.LINK) throw InvalidRequest("Only link invitations can be created")
        if (request.validity.isZero || request.validity.isNegative || request.validity > properties.maxValidity) {
            throw InvalidRequest("validity must be positive and at most ${properties.maxValidity}")
        }
        if (request.maxUses < 1 || request.maxUses > properties.maxUses) {
            throw InvalidRequest("maxUses must be between 1 and ${properties.maxUses}")
        }
        val code = InvitationCodes.generate()
        val now = Instant.now().truncatedTo(ChronoUnit.MILLIS)
        val entity = InvitationEntity(
            stationId = stationId, kind = InvitationKind.LINK, role = request.role,
            codeHash = InvitationCodes.hash(code), code = code, callsign = null, email = null,
            maxUses = request.maxUses, createdBy = subject, createdAt = now, expiresAt = now.plus(request.validity),
        )
        return invitations.save(entity).map { toDto(it, 0) }
    }

    fun list(stationId: UUID): Flux<Invitation> {
        val now = Instant.now()
        return invitations.findByStationId(stationId)
            .filter { it.revokedAt == null && it.closedAt == null && it.expiresAt.isAfter(now) }
            .concatMap { entity -> uses.countByInvitationId(entity.id!!).map { entity to it } }
            .filter { (entity, count) -> isUsable(entity, count, now) }
            .map { (entity, count) -> toDto(entity, count) }
    }

    fun revoke(stationId: UUID, id: UUID): Mono<Void> =
        invitations.findByIdAndStationId(id, stationId)
            .switchIfEmpty(Mono.error(ResponseStatusException(HttpStatus.NOT_FOUND)))
            .flatMap { invitations.save(it.copy(revokedAt = it.revokedAt ?: Instant.now().truncatedTo(ChronoUnit.MILLIS))) }
            .then()

    fun limits() = InvitationLimits(properties.maxValidity, properties.maxUses, properties.emailValidity)

    /** Neither revoked, expired nor closed, and not used up. */
    fun isUsable(entity: InvitationEntity, uses: Int, now: Instant): Boolean =
        entity.revokedAt == null && entity.closedAt == null && entity.expiresAt.isAfter(now) && uses < entity.maxUses

    private fun toDto(entity: InvitationEntity, uses: Int) = Invitation(
        id = entity.id!!, kind = entity.kind, role = entity.role, callsign = entity.callsign, email = entity.email,
        maxUses = entity.maxUses, uses = uses, createdBy = entity.createdBy, createdAt = entity.createdAt,
        expiresAt = entity.expiresAt,
        url = if (entity.kind == InvitationKind.LINK && entity.code != null) {
            "${qsp.portalUrl.trimEnd('/')}/invit?code=${entity.code}"
        } else {
            null
        },
    )
}
