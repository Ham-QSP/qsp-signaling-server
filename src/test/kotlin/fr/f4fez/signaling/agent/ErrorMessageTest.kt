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

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The ERROR message tells the agent whether retrying can help. */
class ErrorMessageTest {
    private val mapper: ObjectMapper =
        jacksonObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)

    @Test
    fun `an error is recoverable unless it says otherwise`() {
        val json = mapper.readTree(mapper.writeValueAsString(GenericErrorResponse(101, "Failed to decode message")))

        assertEquals("ERROR", json["command"].asText())
        assertFalse(json["irrecoverable"].asBoolean())
    }

    @Test
    fun `an irrecoverable error carries the flag`() {
        val json = mapper.readTree(
            mapper.writeValueAsString(GenericErrorResponse(104, "Agent authentication failed", irrecoverable = true)),
        )

        assertTrue(json["irrecoverable"].asBoolean())
    }

    @Test
    fun `an error message sent by an agent is read with its flag, and the former command name is accepted`() {
        for (command in listOf("ERROR", "MESSAGE_ERROR")) {
            val message = mapper.readValue(
                """{"command":"$command","errorCode":102,"errorMessage":"invalid","exchangeId":0,"irrecoverable":true}""",
                AgentSocketMessage::class.java,
            )

            val error = message as GenericErrorResponse
            assertEquals(102, error.errorCode)
            assertTrue(error.irrecoverable, "command $command")
        }
    }

    @Test
    fun `an error message without the flag is recoverable`() {
        val message = mapper.readValue(
            """{"command":"ERROR","errorCode":102,"errorMessage":"invalid","exchangeId":0}""",
            AgentSocketMessage::class.java,
        ) as GenericErrorResponse

        assertFalse(message.irrecoverable)
    }
}
