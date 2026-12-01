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

import fr.f4fez.signaling.agent.AgentAuthenticator
import fr.f4fez.signaling.management.dal.AgentSecrets
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContext
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.mockJwt
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.springSecurity
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.reactive.server.WebTestClient
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.sql.DriverManager
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Agent secrets are stored as a SHA-256 hash and returned in clear only at creation and regeneration.
 */
@Testcontainers
@SpringBootTest
class AgentSecretStorageTest {
    @Autowired
    lateinit var context: ApplicationContext

    @Autowired
    lateinit var agentAuthenticator: AgentAuthenticator

    private val mapper = ObjectMapper()

    private lateinit var client: WebTestClient

    @BeforeEach
    fun setUp() {
        client = WebTestClient.bindToApplicationContext(context).apply(springSecurity()).configureClient().build()
    }

    private val owner = "AGENT_OWNER"

    private fun WebTestClient.asOwner() = mutateWith(mockJwt().jwt { it.subject(owner) })

    private fun json(spec: WebTestClient.ResponseSpec): JsonNode =
        mapper.readTree(spec.expectStatus().isOk.expectBody(String::class.java).returnResult().responseBody!!)

    private fun createStation(): String {
        val qrz = "T" + UUID.randomUUID().toString().replace("-", "").take(8).uppercase()
        return json(
            client.mutateWith(mockJwt().authorities(SimpleGrantedAuthority("ROLE_SYS_AUTH"))).post().uri("/station")
                .header("Content-Type", "application/json")
                .bodyValue("""{"mainQRZ":"$qrz","description":"","grants":[{"subject":"$owner","role":"OWNER"}]}""")
                .exchange(),
        ).get("id").asString()
    }

    private fun registerAgent(stationId: String): JsonNode =
        json(
            client.asOwner().post().uri("/station/$stationId/agent")
                .header("Content-Type", "application/json").bodyValue("""{"displayName":"rig"}""").exchange(),
        )

    private fun storedHash(agentId: String): String? =
        DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use { c ->
            c.prepareStatement("select secret_hash from agent where id = ?").use { st ->
                st.setObject(1, UUID.fromString(agentId))
                st.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
            }
        }

    private fun authenticates(agentId: String, secret: String): Boolean =
        agentAuthenticator.authenticate(UUID.fromString(agentId), secret).block() != null

    @Test
    fun `a registered agent gets its secret in clear and the database keeps only its hash`() {
        val agent = registerAgent(createStation())
        val secret = agent.get("secret").asString()
        val id = agent.get("id").asString()

        assertEquals(128, secret.length)
        assertEquals(AgentSecrets.hash(secret), storedHash(id))
        assertNotEquals(secret, storedHash(id))
    }

    @Test
    fun `the agent authenticates with its secret and not with a wrong one or the hash`() {
        val agent = registerAgent(createStation())
        val secret = agent.get("secret").asString()
        val id = agent.get("id").asString()

        assertNotNull(agentAuthenticator.authenticate(UUID.fromString(id), secret).block())
        assertNull(agentAuthenticator.authenticate(UUID.fromString(id), secret.reversed()).block())
        assertNull(agentAuthenticator.authenticate(UUID.fromString(id), storedHash(id)!!).block())
    }

    @Test
    fun `a regenerated secret replaces the previous one`() {
        val stationId = createStation()
        val agent = registerAgent(stationId)
        val id = agent.get("id").asString()
        val previous = agent.get("secret").asString()

        val regenerated = json(client.asOwner().get().uri("/station/$stationId/agent/$id/generate-secret").exchange())
        val current = regenerated.get("secret").asString()

        assertEquals(AgentSecrets.hash(current), storedHash(id))
        assertEquals(false, authenticates(id, previous))
        assertEquals(true, authenticates(id, current))
    }

    @Test
    fun `listing agents does not expose the secret or its hash`() {
        val stationId = createStation()
        val id = registerAgent(stationId).get("id").asString()

        val listed = json(client.asOwner().get().uri("/station/$stationId/agent").exchange())
            .single { it.get("id").asString() == id }

        assertEquals("***", listed.get("secret").asString())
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
            registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri") { "http://localhost:1/jwks" }
        }
    }
}
