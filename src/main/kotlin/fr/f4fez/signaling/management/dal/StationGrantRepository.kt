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
package fr.f4fez.signaling.management.dal

import org.springframework.data.r2dbc.repository.Modifying
import org.springframework.data.r2dbc.repository.Query
import org.springframework.data.r2dbc.repository.R2dbcRepository
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import java.util.*

interface StationGrantRepository : R2dbcRepository<StationGrantEntity, UUID> {
    fun findByStationId(stationId: UUID): Flux<StationGrantEntity>
    fun findByIdAndStationId(id: UUID, stationId: UUID): Mono<StationGrantEntity>
    fun deleteByIdAndStationId(id: UUID, stationId: UUID): Mono<Void>
    fun findByStationIdAndSubject(stationId: UUID, subject: String): Mono<StationGrantEntity>
    fun findBySubjectAndRole(subject: String, role: StationGrantRole): Flux<StationGrantEntity>
    fun existsByStationIdAndSubject(stationId: UUID, subject: String): Mono<Boolean>

    /** Creates the grant, or raises an existing one to the highest of both roles (OWNER, TRANSMITTER, MEMBER): a grant is never lowered. */
    @Modifying
    @Query(
        "insert into station_grant (station_id, subject, role) values (:stationId, :subject, :role) " +
            "on conflict on constraint uq_station_grant_station_id_subject " +
            "do update set role = case " +
            "when 'OWNER' in (excluded.role, station_grant.role) then 'OWNER' " +
            "when 'TRANSMITTER' in (excluded.role, station_grant.role) then 'TRANSMITTER' " +
            "else station_grant.role end",
    )
    fun upsertRaisingRole(stationId: UUID, subject: String, role: String): Mono<Long>
}
