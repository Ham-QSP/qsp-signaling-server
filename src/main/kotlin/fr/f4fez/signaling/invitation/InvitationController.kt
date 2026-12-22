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

import fr.f4fez.signaling.invitation.dto.Invitation
import fr.f4fez.signaling.invitation.dto.InvitationCreate
import fr.f4fez.signaling.invitation.dto.InvitationLimits
import fr.f4fez.signaling.security.currentUserSubject
import org.springframework.http.HttpStatus
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.parameters.P
import org.springframework.web.bind.annotation.*
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import java.util.UUID

@RestController
@RequestMapping("/station/{stationId}/invitation")
class InvitationController(private val service: InvitationService) {

    @PreAuthorize("@stationAccess.isOwner(#stationId)")
    @PostMapping
    fun create(@P("stationId") @PathVariable("stationId") stationId: UUID, @RequestBody request: InvitationCreate): Mono<Invitation> =
        currentUserSubject().flatMap { subject -> service.createLink(stationId, subject, request) }

    @PreAuthorize("@stationAccess.isOwner(#stationId)")
    @GetMapping
    fun list(@P("stationId") @PathVariable("stationId") stationId: UUID): Flux<Invitation> = service.list(stationId)

    @PreAuthorize("@stationAccess.isOwner(#stationId)")
    @GetMapping("/limits")
    fun limits(@P("stationId") @PathVariable("stationId") stationId: UUID): Mono<InvitationLimits> = Mono.just(service.limits())

    @PreAuthorize("@stationAccess.isOwner(#stationId)")
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun revoke(@P("stationId") @PathVariable("stationId") stationId: UUID, @PathVariable("id") id: UUID): Mono<Void> =
        service.revoke(stationId, id)
}
