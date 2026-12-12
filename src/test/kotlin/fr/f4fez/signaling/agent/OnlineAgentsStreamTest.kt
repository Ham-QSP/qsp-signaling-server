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
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContext
import org.springframework.core.ParameterizedTypeReference
import org.springframework.http.MediaType
import org.springframework.http.codec.ServerSentEvent
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.mockJwt
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.springSecurity
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.reactive.server.WebTestClient
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import reactor.core.publisher.Mono
import reactor.test.StepVerifier
import java.time.Duration
import java.util.UUID

/** GET /agent/online as a server-sent event stream, next to the plain JSON list. */
@Testcontainers
@SpringBootTest(properties = ["agent.online.heartbeatInterval=300ms"])
class OnlineAgentsStreamTest {
    @Autowired
    lateinit var context: ApplicationContext

    @Autowired
    lateinit var sessions: AgentSessionService

    @MockitoBean
    lateinit var grants: StationGrantRepository

    private lateinit var client: WebTestClient

    private val events = object : ParameterizedTypeReference<ServerSentEvent<List<AgentSessionDto>>>() {}

    @BeforeEach
    fun setUp() {
        // The matchers return null, which Kotlin refuses for the parameters: a value stands in, the matcher is recorded
        `when`(grants.existsByStationIdAndSubject(any(UUID::class.java) ?: UUID(0, 0), anyString() ?: ""))
            .thenReturn(Mono.just(true))
        client = WebTestClient.bindToApplicationContext(context).apply(springSecurity()).configureClient()
            .responseTimeout(Duration.ofSeconds(10)).build()
            .mutateWith(mockJwt().jwt { it.subject("tester") })
    }

    private fun stream() =
        client.get().uri("/agent/online").accept(MediaType.TEXT_EVENT_STREAM).exchange()
            .expectStatus().isOk
            .expectHeader().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM)
            .expectHeader().valueEquals("X-Accel-Buffering", "no")
            .returnResult(events).responseBody

    @Test
    fun `the stream sends the list, then the agent that comes online`() {
        val name = "Stream test " + UUID.randomUUID()
        StepVerifier.create(stream().filter { it.comment() == null })
            .assertNext { event ->
                kotlin.test.assertEquals(AgentController.ONLINE_AGENTS_EVENT, event.event())
                kotlin.test.assertTrue(event.data()!!.none { it.name == name })
            }
            .then {
                val session = sessions.createSession()!!
                session.agentInformation = AgentInformation(UUID.randomUUID(), name, UUID.randomUUID())
                session.doHandshake(AgentClientDescription("type", "1", 0, 2, name, "id", "secret", "desc"))
            }
            .assertNext { event -> kotlin.test.assertTrue(event.data()!!.any { it.name == name }) }
            .thenCancel()
            .verify(Duration.ofSeconds(10))
    }

    @Test
    fun `an idle stream gets keepalive comments`() {
        StepVerifier.create(stream().filter { it.comment() != null })
            .assertNext { kotlin.test.assertEquals("keepalive", it.comment()) }
            .thenCancel()
            .verify(Duration.ofSeconds(10))
    }

    @Test
    fun `a JSON client still gets the plain list`() {
        for (accept in listOf(MediaType.APPLICATION_JSON, MediaType.ALL)) {
            client.get().uri("/agent/online").accept(accept).exchange()
                .expectStatus().isOk
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)
        }
    }

    @Test
    fun `the stream needs a signed in user`() {
        WebTestClient.bindToApplicationContext(context).apply(springSecurity()).configureClient().build()
            .get().uri("/agent/online").accept(MediaType.TEXT_EVENT_STREAM).exchange()
            .expectStatus().isUnauthorized
    }

    companion object {
        @Container
        @JvmStatic
        val postgres = PostgreSQLContainer("postgres:17")

        @DynamicPropertySource
        @JvmStatic
        fun properties(registry: DynamicPropertyRegistry) {
            registry.add("spring.liquibase.url") { postgres.jdbcUrl }
            registry.add("spring.liquibase.user") { postgres.username }
            registry.add("spring.liquibase.password") { postgres.password }
            registry.add("spring.r2dbc.url") {
                "r2dbc:postgresql://${postgres.host}:${postgres.firstMappedPort}/${postgres.databaseName}"
            }
            registry.add("spring.r2dbc.username") { postgres.username }
            registry.add("spring.r2dbc.password") { postgres.password }
        }
    }
}
