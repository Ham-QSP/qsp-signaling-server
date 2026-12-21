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
package fr.f4fez.signaling.management

import fr.f4fez.signaling.agent.AgentSessionService
import fr.f4fez.signaling.error.InvalidRequest
import fr.f4fez.signaling.error.OwnStationAlreadyExistsException
import fr.f4fez.signaling.error.StationGrantAccessDeniedException
import fr.f4fez.signaling.error.StationAlreadyExistsException
import fr.f4fez.signaling.management.dal.AgentEntity
import fr.f4fez.signaling.management.dal.AgentRepository
import fr.f4fez.signaling.agent.AgentSecrets
import fr.f4fez.signaling.management.dal.StationEntity
import fr.f4fez.signaling.management.dal.StationGrantRepository
import fr.f4fez.signaling.management.dal.StationGrantRole
import fr.f4fez.signaling.management.dal.StationRepository
import fr.f4fez.signaling.management.dto.*
import org.springframework.beans.factory.annotation.Value
import org.springframework.dao.DuplicateKeyException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import java.security.SecureRandom
import java.util.*


@Service
class StationService(
    val stationRepository: StationRepository,
    val agentRepository: AgentRepository,
    val stationGrantRepository: StationGrantRepository,
    val sessionsService: AgentSessionService,
    @Value("\${agent.hmac.keyLength}")
    val hmacKeyLength: Int,
) {
    private val secureRandom: SecureRandom = SecureRandom()

    fun deleteStation(id: UUID): Mono<Void> {
        return stationRepository.deleteById(id)
    }

    fun getStations(subject: String): Flux<Station> =
        stationRepository.findGrantedBySubject(subject).map { s -> Station(s.id, s.mainQRZ, s.description, s.role) }

    fun getStation(id: UUID): Mono<Station> =
        stationRepository.findById(id).map { s -> s.toDTO() }

    fun updateStation(id: UUID, station: StationUpdate): Mono<Station> =
        Mono.fromCallable { station.validate() }
            .then(stationRepository.findById(id))
            .map { s -> s.copy(mainQRZ = station.mainQRZ, description = station.description) }
            .flatMap { s -> stationRepository.save(s) }
            .onErrorMap(DuplicateKeyException::class.java) { e -> InvalidRequest("Station ${station.mainQRZ} already exists", e) }
            .map { s -> s.toDTO() }
    @Transactional
    fun createStation(station: StationCreate): Mono<Station> =
        Mono.fromCallable { station.validate() }
            .then(Mono.defer { stationRepository.findByMainQRZ(station.mainQRZ) })
            .flatMap { existing -> Mono.error<StationEntity>(StationAlreadyExistsException(station.mainQRZ, existing.id!!)) }
            .switchIfEmpty(Mono.defer { stationRepository.save(station.toEntity()) })
            // Only reached when a concurrent request created the station in between; the transaction is lost then
            .onErrorMap(DuplicateKeyException::class.java) { e -> InvalidRequest("Station ${station.mainQRZ} already exists", e) }
            .flatMap { s ->
                stationGrantRepository.saveAll(station.grants.map { it.toEntity(s.id!!) })
                    .then(Mono.just(s))
            }
            .map { s -> s.toDTO() }

    /**
     * The user takes a station of their own. The station is created when it does not exist, if the user owns no other
     * station. An existing station is taken only when it is named like the user, whoever owns it.
     */
    @Transactional
    fun takeOwnStation(subject: String, station: StationUpdate): Mono<Station> =
        Mono.fromCallable { station.validate() }
            .then(stationGrantRepository.findBySubjectAndRole(subject, StationGrantRole.OWNER).map { it.stationId }.collectList())
            .flatMap { owned ->
                stationRepository.findByMainQRZ(station.mainQRZ)
                    .flatMap { existing ->
                        when {
                            existing.id in owned -> Mono.just(existing.toDTO())
                            // Whoever owns it, and whatever the user owns: a station named like the user is theirs
                            existing.mainQRZ == subject.uppercase() -> createGrant(existing.id!!, StationGrantUpdate(subject, StationGrantRole.OWNER))
                                .thenReturn(existing.toDTO())
                            else -> Mono.error(StationGrantAccessDeniedException("Station ${existing.mainQRZ} is not yours"))
                        }
                    }
                    .switchIfEmpty(Mono.defer {
                        if (owned.isNotEmpty()) {
                            Mono.error(OwnStationAlreadyExistsException(subject))
                        } else {
                            createStation(
                                StationCreate(
                                    station.mainQRZ,
                                    station.description,
                                    listOf(StationGrantUpdate(subject, StationGrantRole.OWNER)),
                                ),
                            )
                        }
                    })
            }
            .map { it.copy(role = StationGrantRole.OWNER) }

    fun getAgents(stationId: UUID): Flux<Agent> =
        agentRepository.findByStationId(stationId).map { a -> a.toDTO() }
            .map { sessionsService.getSessionByAgentId(it.id!!)?.let(it::copyWithSession) ?: it }

    fun registerAgent(stationId: UUID, agent: AgentUpdate): Mono<Agent> {
        val secret = newSecret()
        val entity = AgentEntity(stationId, agent.displayName, AgentSecrets.hash(secret))
        return agentRepository.save(entity).map { a -> a.toDTOWithSecret(secret) }
    }

    fun deleteAgent(stationId: UUID, agentId: UUID): Mono<Void> =
        agentRepository.deleteByIdAndStationId(agentId, stationId)

    fun generateAgentSecret(stationId: UUID, agentId: UUID): Mono<Agent> {
        val secret = newSecret()
        return agentRepository.findByIdAndStationId(agentId, stationId)
            .map { a -> a.apply { secretHash = AgentSecrets.hash(secret) } }
            .flatMap { a -> agentRepository.save(a) }
            .map { a -> a.toDTOWithSecret(secret) }
    }

    /** Only returned in clear to the caller: the database keeps its hash. */
    private fun newSecret(): String {
        val secretBytes = ByteArray(hmacKeyLength)
        secureRandom.nextBytes(secretBytes)
        return secretBytes.toHex()
    }

    fun getGrants(stationId: UUID): Flux<StationGrant> =
        stationGrantRepository.findByStationId(stationId).map { it.toDTO() }

    /** Idempotent: a subject that already has a grant on the station gets the sent role instead of a second grant. */
    fun createGrant(stationId: UUID, grant: StationGrantUpdate): Mono<StationGrant> =
        stationGrantRepository.findByStationIdAndSubject(stationId, grant.subject)
            .map { existing -> existing.apply { role = grant.role } }
            .switchIfEmpty(Mono.fromCallable { grant.toEntity(stationId) })
            .flatMap { stationGrantRepository.save(it) }
            .map { it.toDTO() }

    fun updateGrant(stationId: UUID, grantId: UUID, grant: StationGrantUpdate): Mono<StationGrant> =
        stationGrantRepository.findByIdAndStationId(grantId, stationId)
            .map { it.apply { subject = grant.subject; role = grant.role } }
            .flatMap { stationGrantRepository.save(it) }
            .map { it.toDTO() }

    fun deleteGrant(stationId: UUID, grantId: UUID): Mono<Void> =
        stationGrantRepository.deleteByIdAndStationId(grantId, stationId)
}

fun ByteArray.toHex(): String = HexFormat.of().formatHex(this)
