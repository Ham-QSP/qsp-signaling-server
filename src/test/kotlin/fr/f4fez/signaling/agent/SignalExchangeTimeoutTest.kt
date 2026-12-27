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

import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import reactor.core.publisher.Flux
import reactor.test.StepVerifier
import java.time.Duration
import java.util.Collections
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SignalExchangeTimeoutTest {
    private val signalTimeout = Duration.ofMillis(200)

    private val controller = AgentSessionSocketController(
        mock(AgentSessionService::class.java),
        mock(AgentAuthenticator::class.java),
        Duration.ofSeconds(10),
        signalTimeout,
    )

    private val sent: MutableList<AgentSocketMessage> = Collections.synchronizedList(mutableListOf())
    private var closed = false

    private fun connectedSession(): AgentSession {
        val session = AgentSession({}, {})
        Flux.create { session.agentSessionSocketEmitter = session.AgentSessionSocketEmitter(it) }
            .doOnComplete { closed = true }
            .subscribe { sent.add(it) }
        session.doHandshake(AgentClientDescription("type", "1", 0, 1, "name", "id", "secret", "desc"))
        return session
    }

    @Test
    fun `a signal the agent never answers fails after the timeout and leaves no callback`() {
        val session = connectedSession()

        StepVerifier.create(controller.clientSignal(session, "sdp", false))
            .expectError(AgentSignalTimeoutException::class.java)
            .verify(Duration.ofSeconds(5))

        assertTrue(session.sessionExchangeCallbacks.isEmpty())
    }

    @Test
    fun `an answer within the timeout is returned`() {
        val session = connectedSession()

        StepVerifier.create(controller.clientSignal(session, "sdp", false))
            .then {
                val exchangeId = sent.filterIsInstance<ClientInitMessage>().single().exchangeId
                controller.processAgentInitResponse(
                    session, ClientInitResponseMessage(ClientInitResponsePayload("answer", "uuid"), exchangeId),
                )
            }
            .expectNext(ClientInitResponsePayload("answer", "uuid"))
            .verifyComplete()

        assertTrue(session.sessionExchangeCallbacks.isEmpty())
    }

    @Test
    fun `an answer arriving after the timeout is ignored without closing the agent session`() {
        val session = connectedSession()
        StepVerifier.create(controller.clientSignal(session, "sdp", false))
            .expectError(AgentSignalTimeoutException::class.java)
            .verify(Duration.ofSeconds(5))
        val exchangeId = sent.filterIsInstance<ClientInitMessage>().single().exchangeId

        controller.processAgentInitResponse(
            session, ClientInitResponseMessage(ClientInitResponsePayload("late", "uuid"), exchangeId),
        )

        assertEquals(0, sent.filterIsInstance<GenericErrorResponse>().size)
        assertEquals(false, closed)
    }

    @Test
    fun `closing the agent session fails the pending exchanges and leaves no callback`() {
        val session = connectedSession()

        StepVerifier.create(controller.clientSignal(session, "sdp", false))
            .then {
                controller.processAgentInitResponse(
                    session, ClientInitResponseMessage(ClientInitResponsePayload("forged", "uuid"), 42),
                )
            }
            .expectError(AgentDisconnectedException::class.java)
            .verify(Duration.ofSeconds(5))

        assertTrue(session.sessionExchangeCallbacks.isEmpty())
    }

    @Test
    fun `an answer to an exchange that was never sent still closes the agent session`() {
        val session = connectedSession()

        controller.processAgentInitResponse(
            session, ClientInitResponseMessage(ClientInitResponsePayload("forged", "uuid"), 42),
        )

        assertEquals(103, sent.filterIsInstance<GenericErrorResponse>().single().errorCode)
        assertTrue(closed)
    }
}
