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

import fr.f4fez.signaling.error.StationGrantAccessDeniedException
import fr.f4fez.signaling.management.dal.AgentRepository
import fr.f4fez.signaling.management.dal.StationGrantEntity
import fr.f4fez.signaling.management.dal.StationGrantRepository
import fr.f4fez.signaling.management.dal.StationGrantRole
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import reactor.test.StepVerifier
import java.time.Duration
import java.util.Collections
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The offer sent to the agent says whether the web user may transmit, from the role of the user's grant. */
class ClientTransmitRightTest {
    private val stationId = UUID.randomUUID()
    private val sessionsService = mock(AgentSessionService::class.java)
    private val grants = mock(StationGrantRepository::class.java)
    private val socketController = AgentSessionSocketController(
        sessionsService, mock(AgentAuthenticator::class.java), Duration.ofSeconds(10), Duration.ofSeconds(5),
    )
    private val service = AgentService(sessionsService, socketController, grants, mock(AgentRepository::class.java))

    private val sent: MutableList<AgentSocketMessage> = Collections.synchronizedList(mutableListOf())
    private val session = AgentSession({}, {})

    init {
        Flux.create { session.agentSessionSocketEmitter = session.AgentSessionSocketEmitter(it) }
            .subscribe { sent.add(it) }
        session.agentInformation = AgentInformation(stationId, "station", UUID.randomUUID())
        session.doHandshake(AgentClientDescription("type", "1", 0, 1, "name", "id", "secret", "desc"))
        `when`(sessionsService.getSession(session.sessionId.toString())).thenReturn(session)
    }

    private fun grant(role: StationGrantRole) {
        `when`(grants.findByStationIdAndSubject(stationId, "user"))
            .thenReturn(Mono.just(StationGrantEntity(stationId = stationId, subject = "user", role = role)))
    }

    private fun offered(): List<ClientInitMessage> = sent.filterIsInstance<ClientInitMessage>()

    @Test
    fun `the offer carries the right to transmit of the role`() {
        listOf(
            StationGrantRole.OWNER to true,
            StationGrantRole.TRANSMITTER to true,
            StationGrantRole.MEMBER to false,
        ).forEachIndexed { index, (role, expected) ->
            grant(role)
            StepVerifier.create(service.signalClient(ClientSignalCommand(session.sessionId.toString(), "sdp"), "user"))
                .then {
                    val message = offered()[index]
                    assertEquals(expected, message.data.canTransmit, "role $role")
                    assertEquals("sdp", message.data.sdp)
                    socketController.processAgentInitResponse(
                        session, ClientInitResponseMessage(ClientInitResponsePayload("answer", "uuid"), message.exchangeId),
                    )
                }
                .expectNextCount(1)
                .verifyComplete()
        }
    }

    @Test
    fun `a subject without a grant is refused`() {
        `when`(grants.findByStationIdAndSubject(stationId, "user")).thenReturn(Mono.empty())

        StepVerifier.create(service.signalClient(ClientSignalCommand(session.sessionId.toString(), "sdp"), "user"))
            .expectError(StationGrantAccessDeniedException::class.java)
            .verify(Duration.ofSeconds(5))

        assertTrue(offered().isEmpty())
    }

    @Test
    fun `the offer is written to the agent as the CLIENT_INIT JSON`() {
        listOf(true, false).forEach { canTransmit ->
            val json = socketController.objectMapper.readTree(
                socketController.objectMapper.writeValueAsString(ClientInitMessage(ClientInitPayload("s", canTransmit), 1)),
            )
            val expected = socketController.objectMapper.readTree(
                """{"command":"CLIENT_INIT","exchangeId":1,"data":{"sdp":"s","canTransmit":$canTransmit}}""",
            )
            assertEquals(expected, json)
        }
    }
}
