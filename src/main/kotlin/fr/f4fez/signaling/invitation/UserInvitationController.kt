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

import fr.f4fez.signaling.invitation.dto.CodeRequest
import fr.f4fez.signaling.invitation.dto.InvitationCheck
import fr.f4fez.signaling.invitation.dto.InvitationDetail
import fr.f4fez.signaling.invitation.dto.InvitationPreview
import fr.f4fez.signaling.management.dto.Station
import fr.f4fez.signaling.security.currentUserSubject
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.*
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import java.util.UUID

/** Routes of any authenticated user: no ownership of the station is required. */
@RestController
@RequestMapping("/invitation")
class UserInvitationController(private val service: InvitationService) {

    /** Called by the authentication server only (role SYS_AUTH, see SecurityConfiguration). */
    @PostMapping("/check")
    fun check(@RequestBody request: CodeRequest): Mono<InvitationCheck> = service.check(request.code)

    /** Open to anyone (see SecurityConfiguration): the code is the secret. Gives only the station and the inviter. */
    @PostMapping("/preview")
    fun preview(@RequestBody request: CodeRequest): Mono<InvitationPreview> = service.preview(request.code)

    @PostMapping("/lookup")
    fun lookup(@RequestBody request: CodeRequest): Mono<InvitationDetail> =
        currentUserSubject().flatMap { service.lookup(it, request.code) }

    @PostMapping("/accept")
    fun accept(@RequestBody request: CodeRequest): Mono<Station> =
        currentUserSubject().flatMap { service.acceptByCode(it, request.code) }

    @PostMapping("/decline")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun decline(@RequestBody request: CodeRequest): Mono<Void> =
        currentUserSubject().flatMap { service.declineByCode(it, request.code) }

    @GetMapping("/@me")
    fun mine(): Flux<InvitationDetail> = currentUserSubject().flatMapMany { service.listForCallsign(it) }

    @PostMapping("/{id}/accept")
    fun acceptById(@PathVariable("id") id: UUID): Mono<Station> =
        currentUserSubject().flatMap { service.acceptById(it, id) }

    @PostMapping("/{id}/decline")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun declineById(@PathVariable("id") id: UUID): Mono<Void> =
        currentUserSubject().flatMap { service.declineById(it, id) }
}
