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
import fr.f4fez.signaling.management.dal.StationGrantRepository
import fr.f4fez.signaling.server.ServerDescription
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.http.server.reactive.ReactorHttpHandlerAdapter
import org.springframework.web.reactive.config.EnableWebFlux
import org.springframework.web.reactive.handler.SimpleUrlHandlerMapping
import org.springframework.web.reactive.socket.CloseStatus
import org.springframework.web.reactive.socket.client.ReactorNettyWebSocketClient
import org.springframework.web.reactive.socket.server.support.WebSocketHandlerAdapter
import org.springframework.web.server.adapter.WebHttpHandlerBuilder
import reactor.core.publisher.Mono
import reactor.netty.DisposableServer
import reactor.netty.http.server.HttpServer
import java.net.URI
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private val AGENT_ID = UUID.fromString("9a808d15-958c-4ac7-a789-5d9caed9e651")
private const val GOOD_SECRET = "the-secret"

// Not annotated @Configuration (a stereotype): the tests of Spring Boot scan this package and would load it
@EnableWebFlux
class RealSocketTestConfiguration {
    @Bean
    fun agentRepository(): AgentRepository {
        val repository = mock(AgentRepository::class.java)
        // only the right secret is known; anything else finds nothing
        `when`(repository.findByIdAndSecretHash(AGENT_ID, AgentSecrets.hash(GOOD_SECRET)))
            .thenReturn(Mono.just(AgentEntity(UUID.randomUUID(), "Mac dev", AgentSecrets.hash(GOOD_SECRET), AGENT_ID)))
        `when`(repository.findByIdAndSecretHash(AGENT_ID, AgentSecrets.hash("a wrong secret"))).thenReturn(Mono.empty())
        return repository
    }

    @Bean
    fun handlerMapping(repository: AgentRepository): SimpleUrlHandlerMapping {
        val sessions = AgentSessionService(mock(StationGrantRepository::class.java), 100)
        val controller = AgentSessionSocketController(sessions, AgentAuthenticator(repository), Duration.ofSeconds(10), Duration.ofSeconds(10))
        return SimpleUrlHandlerMapping(mapOf("/server/session" to AgentWebSocketHandler(ServerDescription(), controller)), -1)
    }

    @Bean
    fun webSocketHandlerAdapter() = WebSocketHandlerAdapter()
}

/**
 * The refusal of an agent over a real WebSocket: a server of Reactor Netty and a real client. The mocks of the other tests
 * cannot show what is written on the socket, nor the status of the close.
 */
class AgentAuthenticationRealSocketTest {
    private val mapper: ObjectMapper = jacksonObjectMapper()
    private lateinit var context: AnnotationConfigApplicationContext
    private lateinit var server: DisposableServer

    @BeforeEach
    fun startServer() {
        context = AnnotationConfigApplicationContext(RealSocketTestConfiguration::class.java)
        val handler = ReactorHttpHandlerAdapter(WebHttpHandlerBuilder.applicationContext(context).build())
        server = HttpServer.create().host("127.0.0.1").port(0).handle(handler).bindNow()
    }

    @AfterEach
    fun stopServer() {
        server.disposeNow()
        context.close()
    }

    private class Outcome(val messages: List<String>, val closeStatus: CloseStatus?)

    /** Connects, answers the hello of the server with the given secret and waits for the end of the connection. */
    private fun connectWith(secret: String, agentId: String = AGENT_ID.toString()): Outcome {
        val messages = CopyOnWriteArrayList<String>()
        val status = AtomicReference<CloseStatus?>()
        val hello = mapper.writeValueAsString(
            AgentHelloMessage(AgentClientDescription("probe", "0", 0, 1, "probe", agentId, secret, "test")),
        )
        ReactorNettyWebSocketClient().execute(URI("ws://127.0.0.1:${server.port()}/server/session")) { session ->
            val receiving = session.receive().doOnNext { messages += it.payloadAsText }.then()
            val sending = session.send(Mono.just(session.textMessage(hello)).delaySubscription(Duration.ofMillis(200)))
            Mono.`when`(receiving, sending, session.closeStatus().doOnNext { status.set(it) })
        }.block(Duration.ofSeconds(10))
        return Outcome(messages, status.get())
    }

    @Test
    fun `a wrong secret is told by an irrecoverable error and the close reason`() {
        val outcome = connectWith("a wrong secret")

        val commands = outcome.messages.map { mapper.readTree(it)["command"].asText() }
        assertEquals(listOf("SERVER_HELLO", "ERROR"), commands, "messages=${outcome.messages} close=${outcome.closeStatus}")
        val error = mapper.readTree(outcome.messages[1])
        assertEquals(104, error["errorCode"].asInt())
        assertTrue(error["irrecoverable"].asBoolean())
        val status = assertNotNull(outcome.closeStatus)
        assertEquals(CloseStatus.POLICY_VIOLATION.code, status.code)
        assertEquals("Agent authentication failed", status.reason)
    }

    @Test
    fun `a malformed agent id is refused the same way`() {
        val outcome = connectWith("whatever", agentId = "not-a-uuid")

        assertEquals(listOf("SERVER_HELLO", "ERROR"), outcome.messages.map { mapper.readTree(it)["command"].asText() })
        assertEquals(104, mapper.readTree(outcome.messages[1])["errorCode"].asInt())
        assertEquals("Agent authentication failed", assertNotNull(outcome.closeStatus).reason)
    }

    @Test
    fun `the right secret is not refused`() {
        val outcome = runCatching { connectWith(GOOD_SECRET) }

        // the connection stays open until the client gives up: no error message
        val commands = outcome.getOrNull()?.messages?.map { mapper.readTree(it)["command"].asText() } ?: listOf("SERVER_HELLO")
        assertTrue(commands.none { it == "ERROR" })
    }
}
