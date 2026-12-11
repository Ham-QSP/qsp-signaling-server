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
import org.springframework.web.reactive.socket.WebSocketMessage
import org.springframework.web.reactive.socket.client.ReactorNettyWebSocketClient
import org.springframework.web.reactive.socket.server.support.WebSocketHandlerAdapter
import org.springframework.web.server.adapter.WebHttpHandlerBuilder
import reactor.core.publisher.Mono
import reactor.netty.DisposableServer
import reactor.netty.http.client.HttpClient
import reactor.netty.http.client.WebsocketClientSpec
import reactor.netty.http.server.HttpServer
import java.net.URI
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val KEEPALIVE_AGENT_ID = UUID.fromString("5f0e7c3a-2a51-4d6e-9d3b-7c1f0e2a9b44")
private const val KEEPALIVE_SECRET = "keepalive-secret"

// Not annotated @Configuration: the tests of Spring Boot scan this package and would load it
@EnableWebFlux
class KeepAliveSocketTestConfiguration {
    @Bean
    fun keepAliveAgentRepository(): AgentRepository {
        val repository = mock(AgentRepository::class.java)
        `when`(repository.findByIdAndSecretHash(KEEPALIVE_AGENT_ID, AgentSecrets.hash(KEEPALIVE_SECRET)))
            .thenReturn(
                Mono.just(AgentEntity(UUID.randomUUID(), "Shack", AgentSecrets.hash(KEEPALIVE_SECRET), KEEPALIVE_AGENT_ID)),
            )
        return repository
    }

    @Bean
    fun sessions() = AgentSessionService(mock(StationGrantRepository::class.java), 100)

    @Bean
    fun keepAliveHandlerMapping(repository: AgentRepository, sessions: AgentSessionService): SimpleUrlHandlerMapping {
        val keepAlive = AgentKeepAlive(Duration.ofMillis(200), Duration.ofMillis(700))
        val controller = AgentSessionSocketController(
            sessions, AgentAuthenticator(repository), Duration.ofSeconds(10), Duration.ofSeconds(10), keepAlive,
        )
        val description = ServerDescription(pingInterval = keepAlive.announcedInterval)
        return SimpleUrlHandlerMapping(mapOf("/server/session" to AgentWebSocketHandler(description, controller)), -1)
    }

    @Bean
    fun webSocketHandlerAdapter() = WebSocketHandlerAdapter()
}

/** The pings of the server over a real WebSocket, with an agent that answers them and one that does not. */
class AgentKeepAliveRealSocketTest {
    private val mapper: ObjectMapper = jacksonObjectMapper()
    private lateinit var context: AnnotationConfigApplicationContext
    private lateinit var server: DisposableServer

    @BeforeEach
    fun startServer() {
        context = AnnotationConfigApplicationContext(KeepAliveSocketTestConfiguration::class.java)
        val handler = ReactorHttpHandlerAdapter(WebHttpHandlerBuilder.applicationContext(context).build())
        server = HttpServer.create().host("127.0.0.1").port(0).handle(handler).bindNow()
    }

    @AfterEach
    fun stopServer() {
        server.disposeNow()
        context.close()
    }

    private class Outcome(
        val texts: List<String>,
        val pings: Int,
        val closeStatus: CloseStatus?,
        val onlineDuring: Boolean,
    )

    /**
     * Connects and logs in, then stays [duration] at most. [answerPings] false: the client gets the pings and does not
     * answer them, like an agent that is gone.
     */
    private fun connect(answerPings: Boolean, duration: Duration): Outcome {
        val texts = CopyOnWriteArrayList<String>()
        var pings = 0
        val status = AtomicReference<CloseStatus?>()
        var onlineDuring = false
        val hello = mapper.writeValueAsString(
            AgentHelloMessage(
                AgentClientDescription("probe", "0", 0, 2, "probe", KEEPALIVE_AGENT_ID.toString(), KEEPALIVE_SECRET, "test"),
            ),
        )
        val client = ReactorNettyWebSocketClient(HttpClient.create()) {
            WebsocketClientSpec.builder().handlePing(!answerPings)
        }
        val sessions = context.getBean(AgentSessionService::class.java)
        client.execute(URI("ws://127.0.0.1:${server.port()}/server/session")) { session ->
            val receiving = session.receive().doOnNext {
                when (it.type) {
                    WebSocketMessage.Type.TEXT -> texts += it.payloadAsText
                    WebSocketMessage.Type.PING -> pings++
                    else -> {}
                }
            }.then()
            val sending = session.send(Mono.just(session.textMessage(hello)))
            val check = Mono.delay(Duration.ofMillis(400)).doOnNext {
                onlineDuring = sessions.getSessionByAgentId(KEEPALIVE_AGENT_ID) != null
            }
            Mono.`when`(receiving, sending, check, session.closeStatus().doOnNext { status.set(it) })
                .take(duration)
        }.onErrorComplete().block(duration.plusSeconds(5))
        return Outcome(texts, pings, status.get(), onlineDuring)
    }

    @Test
    fun `the server hello announces the ping interval`() {
        val outcome = connect(answerPings = true, duration = Duration.ofMillis(300))

        val hello = mapper.readTree(outcome.texts.first())
        assertEquals("SERVER_HELLO", hello["command"].asText())
        assertEquals(2, hello["data"]["protocolMinorVersion"].asInt())
        assertTrue(hello["data"].has("pingInterval"))
    }

    @Test
    fun `an agent that answers the pings stays connected past the idle timeout`() {
        val outcome = connect(answerPings = true, duration = Duration.ofMillis(2000))

        assertNull(outcome.closeStatus, "the server must not close: ${outcome.closeStatus}")
        assertTrue(outcome.onlineDuring)
        // the pongs are not messages: no error came back for them
        assertTrue(outcome.texts.none { mapper.readTree(it)["command"].asText() == "ERROR" }, "${outcome.texts}")
    }

    @Test
    fun `an agent that does not answer is pinged, then closed and no longer online`() {
        val outcome = connect(answerPings = false, duration = Duration.ofMillis(3000))

        assertTrue(outcome.pings >= 2, "pings received: ${outcome.pings}")
        assertEquals(CloseStatus.GOING_AWAY.code, assertNotNull(outcome.closeStatus).code)
        val sessions = context.getBean(AgentSessionService::class.java)
        assertNull(sessions.getSessionByAgentId(KEEPALIVE_AGENT_ID))
    }
}
