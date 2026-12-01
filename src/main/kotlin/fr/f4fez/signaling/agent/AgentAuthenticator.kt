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
package fr.f4fez.signaling.agent

import fr.f4fez.signaling.management.dal.AgentEntity
import fr.f4fez.signaling.management.dal.AgentRepository
import fr.f4fez.signaling.management.dal.AgentSecrets
import org.springframework.stereotype.Component
import reactor.core.publisher.Mono
import java.util.*

@Component
class AgentAuthenticator(private val agentRepository: AgentRepository) {
    /** The agent whose stored hash matches the secret sent in its hello, or empty. */
    fun authenticate(agentId: UUID, secret: String): Mono<AgentEntity> =
        agentRepository.findByIdAndSecretHash(agentId, AgentSecrets.hash(secret))
}
