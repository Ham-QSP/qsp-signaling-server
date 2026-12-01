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

import java.security.MessageDigest
import java.util.*

/**
 * Agent secrets are random values of `agent.hmac.keyLength` bytes, so a plain SHA-256 is enough to store them.
 * Must match the hashing done by the `00004_agent_secret_hash` migration.
 */
object AgentSecrets {
    private const val HASH_ALGORITHM = "SHA-256"

    fun hash(secret: String): String =
        HexFormat.of().formatHex(MessageDigest.getInstance(HASH_ALGORITHM).digest(secret.toByteArray(Charsets.UTF_8)))
}
