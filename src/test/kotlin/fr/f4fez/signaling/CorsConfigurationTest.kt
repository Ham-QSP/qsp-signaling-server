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
package fr.f4fez.signaling

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContext
import org.springframework.http.HttpHeaders
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.mockJwt
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.springSecurity
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.reactive.server.WebTestClient
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer

/**
 * The browser origins allowed to call the API come from qsp.cors.allowed-origins, not from the code.
 */
@Testcontainers
@SpringBootTest(properties = ["qsp.cors.allowed-origins=https://portal.example.org,https://other.example.org"])
class CorsConfigurationTest {
    @Autowired
    lateinit var context: ApplicationContext

    private lateinit var client: WebTestClient

    @BeforeEach
    fun setUp() {
        // A host for the request, without which the CORS check finds every origin malformed
        client = WebTestClient.bindToApplicationContext(context).apply(springSecurity()).configureClient()
            .baseUrl("https://signaling.example.org").build()
    }

    private fun preflight(origin: String) =
        client.options().uri("/client/agents")
            .header(HttpHeaders.ORIGIN, origin)
            .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET")
            .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization")
            .exchange()

    @Test
    fun `a configured origin passes the preflight`() {
        for (origin in listOf("https://portal.example.org", "https://other.example.org")) {
            preflight(origin)
                .expectStatus().isOk
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, origin)
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true")
        }
    }

    @Test
    fun `an origin that is not configured is refused, localhost included`() {
        for (origin in listOf("http://localhost:3000", "https://evil.example.org")) {
            preflight(origin)
                .expectStatus().isForbidden
                .expectHeader().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)
        }
    }

    @Test
    fun `an authenticated call from a configured origin gets the CORS header`() {
        client.mutateWith(mockJwt().jwt { it.subject("tester") })
            .get().uri("/client/agents")
            .header(HttpHeaders.ORIGIN, "https://portal.example.org")
            .exchange()
            .expectStatus().isOk
            .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "https://portal.example.org")
    }

    @Test
    fun `the portal served from the same origin needs no configuration`() {
        client.mutateWith(mockJwt().jwt { it.subject("tester") })
            .get().uri("/client/agents")
            .header(HttpHeaders.ORIGIN, "https://signaling.example.org")
            .exchange()
            .expectStatus().isOk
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
