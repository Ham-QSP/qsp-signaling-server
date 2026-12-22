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

import org.springframework.data.r2dbc.repository.Query
import org.springframework.data.r2dbc.repository.R2dbcRepository
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import java.util.UUID

interface InvitationRepository : R2dbcRepository<InvitationEntity, UUID> {
    fun findByStationId(stationId: UUID): Flux<InvitationEntity>

    fun findByIdAndStationId(id: UUID, stationId: UUID): Mono<InvitationEntity>

    fun findByCodeHash(codeHash: String): Mono<InvitationEntity>

    /** Takes the row lock: a concurrent acceptance waits for the end of the transaction. */
    @Query("select * from invitation where code_hash = :codeHash for update")
    fun lockByCodeHash(codeHash: String): Mono<InvitationEntity>

    @Query("select * from invitation where id = :id for update")
    fun lockById(id: UUID): Mono<InvitationEntity>

    @Query("select * from invitation where kind = 'EMAIL' and upper(callsign) = :callsign and closed_at is null and revoked_at is null and expires_at > now()")
    fun findOpenEmailByCallsign(callsign: String): Flux<InvitationEntity>
}
