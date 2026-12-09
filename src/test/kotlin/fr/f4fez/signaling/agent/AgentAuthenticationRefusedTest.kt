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

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import fr.f4fez.signaling.management.dal.AgentEntity
import fr.f4fez.signaling.management.dal.AgentRepository
import fr.f4fez.signaling.server.ServerDescription
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.reactivestreams.Publisher
import org.springframework.web.reactive.socket.CloseStatus
import org.springframework.web.reactive.socket.WebSocketMessage
import org.springframework.web.reactive.socket.WebSocketSession
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import java.time.Duration
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** An agent that cannot authenticate is told why when the socket is closed, instead of a bare close. */
class AgentAuthenticationRefusedTest {
    private val mapper: ObjectMapper = jacksonObjectMapper()
    private val agentId = UUID.fromString("9a808d15-958c-4ac7-a789-5d9caed9e651")
    private val secret = "not-the-secret"

    private fun controller(known: Boolean): AgentSessionSocketController {
        val repository = mock(AgentRepository::class.java)
        val found: Mono<AgentEntity> =
            if (known) Mono.just(AgentEntity(UUID.randomUUID(), "Mac dev", AgentSecrets.hash(secret))) else Mono.empty()
        `when`(repository.findByIdAndSecretHash(agentId, AgentSecrets.hash(secret))).thenReturn(found)
        val sessions = mock(AgentSessionService::class.java)
        `when`(sessions.createSession()).thenReturn(AgentSession({}, {}))
        return AgentSessionSocketController(sessions, AgentAuthenticator(repository), Duration.ofSeconds(10), Duration.ofSeconds(10))
    }

    private fun socketSending(agentIdText: String): WebSocketSession {
        val hello = AgentHelloMessage(
            AgentClientDescription("QSP Agent", "0.1.1", 0, 1, "Mac dev", agentIdText, secret, "test"),
        )
        val helloFrame = mock(WebSocketMessage::class.java)
        `when`(helloFrame.payloadAsText).thenReturn(mapper.writeValueAsString(hello))
        val session = mock(WebSocketSession::class.java)
        `when`(session.id).thenReturn("ws-1")
        `when`(session.receive()).thenReturn(Flux.just(helloFrame))
        // the first send is the output of the session, which stays open; the next ones (the error message) complete
        `when`(session.send(any<Publisher<WebSocketMessage>>())).thenReturn(Mono.never(), Mono.empty())
        `when`(session.textMessage(any<String>())).thenReturn(mock(WebSocketMessage::class.java))
        `when`(session.close(any<CloseStatus>())).thenReturn(Mono.empty())
        return session
    }

    @Test
    fun `an unknown agent or a wrong secret closes the socket with a reason`() {
        val session = socketSending(agentId.toString())

        controller(known = false).startSession(session, ServerDescription()).block(Duration.ofSeconds(5))

        verify(session).close(CloseStatus.POLICY_VIOLATION.withReason("Agent authentication failed"))
    }

    @Test
    fun `the refusal is sent first as an irrecoverable error message`() {
        val session = socketSending(agentId.toString())

        controller(known = false).startSession(session, ServerDescription()).block(Duration.ofSeconds(5))

        val texts = ArgumentCaptor.forClass(String::class.java)
        verify(session, org.mockito.Mockito.atLeastOnce()).textMessage(texts.capture())
        val error = texts.allValues.map { mapper.readTree(it) }.single { it["command"].asText() == "ERROR" }
        assertEquals(104, error["errorCode"].asInt())
        assertEquals("Agent authentication failed", error["errorMessage"].asText())
        assertTrue(error["irrecoverable"].asBoolean(), "a wrong secret will not get better by retrying")
    }

    @Test
    fun `a malformed agent id is refused the same way`() {
        val session = socketSending("not-a-uuid")

        controller(known = false).startSession(session, ServerDescription()).block(Duration.ofSeconds(5))

        verify(session).close(CloseStatus.POLICY_VIOLATION.withReason("Agent authentication failed"))
    }

    @Test
    fun `an agent that authenticates is not closed`() {
        val session = socketSending(agentId.toString())
        val controller = controller(known = true)

        // the session stays open: the output never completes, so only wait a moment
        runCatching { controller.startSession(session, ServerDescription()).block(Duration.ofMillis(500)) }

        verify(session, never()).close(any<CloseStatus>())
    }
}
