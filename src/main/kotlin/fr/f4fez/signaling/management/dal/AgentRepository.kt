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

import org.springframework.data.r2dbc.repository.Query
import org.springframework.data.r2dbc.repository.R2dbcRepository
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import java.util.*

interface AgentRepository : R2dbcRepository<AgentEntity, UUID> {
    fun findByIdAndSecretHash(id: UUID, secretHash: String): Mono<AgentEntity>
    fun findByStationId(stationId: UUID): Flux<AgentEntity>
    fun deleteByIdAndStationId(id: UUID, stationId: UUID): Mono<Void>
    fun findByIdAndStationId(agentId: UUID, stationId: UUID): Mono<AgentEntity>

    @Query("select a.id as id, a.station_id as station_id, a.display_name as display_name, a.secret_hash as secret_hash from agent a join station_grant sg on a.station_id = sg.station_id where sg.subject = :grantedSubject")
    fun findByStationGrantedSubject(grantedSubject: String): Flux<AgentEntity>
}