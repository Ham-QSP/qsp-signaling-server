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

import fr.f4fez.signaling.management.dal.AgentSecrets
import liquibase.Contexts
import liquibase.LabelExpression
import liquibase.Liquibase
import liquibase.database.jvm.JdbcConnection
import liquibase.resource.ClassLoaderResourceAccessor
import org.junit.jupiter.api.Test
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager
import kotlin.test.assertEquals

/**
 * Agents registered before the secrets were hashed keep working: the migration hashes their clear secret.
 */
@Testcontainers
class AgentSecretMigrationTest {

    private fun connection(): Connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)

    @Test
    fun `existing clear secrets are replaced by their hash`() {
        connection().use { c ->
            val liquibase = Liquibase(
                "db/changelog/db.changelog-master.yaml", ClassLoaderResourceAccessor(), JdbcConnection(c),
            )
            liquibase.update(CHANGESETS_BEFORE_HASHING, Contexts(), LabelExpression())
            c.createStatement().use { st ->
                st.execute(
                    "insert into station (id, main_qrz, description) values " +
                        "('00000000-0000-0000-0000-000000000001', 'F4OLD', '')",
                )
                st.execute(
                    "insert into agent (id, station_id, display_name, secret) values " +
                        "('00000000-0000-0000-0000-000000000002', '00000000-0000-0000-0000-000000000001', 'old', 'cafe42')",
                )
            }

            liquibase.update(Contexts(), LabelExpression())

            val stored = c.createStatement().use { st ->
                st.executeQuery("select secret_hash from agent").use { rs -> rs.next(); rs.getString(1) }
            }
            assertEquals(AgentSecrets.hash("cafe42"), stored)
        }
    }

    companion object {
        private const val CHANGESETS_BEFORE_HASHING = 4

        @Container
        @JvmStatic
        val postgres = PostgreSQLContainer("postgres:17")
    }
}
