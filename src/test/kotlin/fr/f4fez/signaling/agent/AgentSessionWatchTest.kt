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

import fr.f4fez.signaling.management.dal.StationGrantRepository
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import reactor.core.publisher.Mono
import reactor.test.StepVerifier
import java.time.Duration
import java.util.UUID

class AgentSessionWatchTest {
    private val aliceStation = UUID.randomUUID()
    private val bobStation = UUID.randomUUID()

    /** Alice may use the agents of her station only. */
    private val grants = mock(StationGrantRepository::class.java) { invocation ->
        Mono.just(invocation.arguments[0] == aliceStation && invocation.arguments[1] == "alice")
    }
    private val service = AgentSessionService(grants, 10)

    private fun connect(name: String, stationId: UUID): AgentSession {
        val session = service.createSession()!!
        session.agentInformation = AgentInformation(stationId, name, UUID.randomUUID())
        session.doHandshake(AgentClientDescription("type", "1", 0, 2, name, "id", "secret", "desc"))
        return session
    }

    private fun names(list: List<AgentSessionDto>) = list.map { it.name }

    @Test
    fun `the list is sent at once, then again when an agent comes online or goes offline`() {
        lateinit var shack: AgentSession
        StepVerifier.create(service.watchSessions("alice").map(::names))
            .expectNext(emptyList())
            .then { shack = connect("Shack", aliceStation) }
            .expectNext(listOf("Shack"))
            .then { connect("Attic", aliceStation) }
            .expectNext(listOf("Attic", "Shack"))
            .then { shack.onConnectionEnd.accept(shack) }
            .expectNext(listOf("Attic"))
            .thenCancel()
            .verify(Duration.ofSeconds(5))
    }

    @Test
    fun `the agents of another user change nothing for the subscriber`() {
        StepVerifier.create(service.watchSessions("alice").map(::names))
            .expectNext(emptyList())
            .then { connect("Bob's rig", bobStation) }
            .then { connect("Shack", aliceStation) }
            .expectNext(listOf("Shack"))
            .thenCancel()
            .verify(Duration.ofSeconds(5))
    }

    @Test
    fun `an agent already online is in the first list`() {
        connect("Shack", aliceStation)

        StepVerifier.create(service.watchSessions("alice").map(::names))
            .expectNext(listOf("Shack"))
            .thenCancel()
            .verify(Duration.ofSeconds(5))
    }

    @Test
    fun `a connection that ends before its hello changes nothing`() {
        StepVerifier.create(service.watchSessions("alice").map(::names))
            .expectNext(emptyList())
            .then {
                val unauthenticated = service.createSession()!!
                unauthenticated.onConnectionEnd.accept(unauthenticated)
                connect("Shack", aliceStation)
            }
            .expectNext(listOf("Shack"))
            .thenCancel()
            .verify(Duration.ofSeconds(5))
    }
}
