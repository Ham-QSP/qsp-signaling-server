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
package fr.f4fez.signaling.management

import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContext
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.mockJwt
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.springSecurity
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.reactive.server.WebTestClient
import org.testcontainers.postgresql.PostgreSQLContainer
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.util.UUID

/** A real database and the web client the tests of the station API share. */
@SpringBootTest
abstract class StationApiTest {
    @Autowired
    lateinit var context: ApplicationContext

    protected val mapper = ObjectMapper()

    protected lateinit var client: WebTestClient

    @BeforeEach
    fun setUpClient() {
        client = WebTestClient.bindToApplicationContext(context).apply(springSecurity()).configureClient().build()
    }

    protected fun WebTestClient.asRole(role: String, subject: String = "tester") =
        mutateWith(mockJwt().authorities(SimpleGrantedAuthority("ROLE_$role")).jwt { it.subject(subject) })

    protected fun WebTestClient.asUser(subject: String) = mutateWith(mockJwt().jwt { it.subject(subject) })

    protected fun uniqueQrz() = "T" + UUID.randomUUID().toString().replace("-", "").take(8).uppercase()

    /** A subject no other test uses, so that the stations of a test are its own. */
    protected fun uniqueSubject() = "U_" + UUID.randomUUID().toString().replace("-", "").take(10).uppercase()

    protected fun json(spec: WebTestClient.ResponseSpec): JsonNode =
        mapper.readTree(spec.expectBody(String::class.java).returnResult().responseBody!!)

    /** Creates a station as the authentication server, with the given grants: subject to role. */
    protected fun provision(qrz: String, vararg grants: Pair<String, String>): String {
        val body = grants.joinToString(",") { (subject, role) -> """{"subject":"$subject","role":"$role"}""" }
        return json(
            client.asRole("SYS_AUTH").post().uri("/station")
                .header("Content-Type", "application/json")
                .bodyValue("""{"mainQRZ":"$qrz","description":"desc","grants":[$body]}""").exchange()
                .expectStatus().isOk,
        ).get("id").asString()
    }

    companion object {
        /**
         * Started once for every test class that extends this one, and stopped with the JVM: Spring keeps the context
         * of the first class, whose connections would point to a container stopped after it.
         */
        @JvmStatic
        val postgres = PostgreSQLContainer("postgres:17").apply { start() }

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
            registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri") { "http://localhost:1/jwks" }
        }
    }
}
