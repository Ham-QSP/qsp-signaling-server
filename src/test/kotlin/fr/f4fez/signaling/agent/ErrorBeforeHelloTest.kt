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
import java.time.Duration
import java.util.Collections
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** An agent that sends something else than its hello first gets the error and is disconnected. */
class ErrorBeforeHelloTest {
    private val controller = AgentSessionSocketController(
        mock(AgentSessionService::class.java),
        mock(AgentAuthenticator::class.java),
        Duration.ofSeconds(10),
        Duration.ofSeconds(10),
    )

    @Test
    fun `an answer received before the hello is refused with an error and the socket is closed`() {
        val sent: MutableList<AgentSocketMessage> = Collections.synchronizedList(mutableListOf())
        var closed = false
        val session = AgentSession({}, {})
        Flux.create { session.agentSessionSocketEmitter = session.AgentSessionSocketEmitter(it) }
            .doOnComplete { closed = true }
            .subscribe { sent.add(it) }

        controller.processAgentInitResponse(
            session, ClientInitResponseMessage(ClientInitResponsePayload("sdp", "uuid"), 1),
        )

        assertEquals(103, sent.filterIsInstance<GenericErrorResponse>().single().errorCode)
        assertTrue(closed)
    }
}
