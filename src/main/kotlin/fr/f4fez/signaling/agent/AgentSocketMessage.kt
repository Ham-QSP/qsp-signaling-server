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

import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import fr.f4fez.signaling.server.ServerDescription

const val MESSAGE_SERVER_HELLO = "SERVER_HELLO"
const val MESSAGE_AGENT_HELLO = "AGENT_HELLO"
const val MESSAGE_CLIENT_INIT = "CLIENT_INIT"
const val MESSAGE_INIT_RESPONSE = "INIT_RESPONSE"
const val MESSAGE_ERROR = "ERROR"
const val MESSAGE_ERROR_LEGACY = "MESSAGE_ERROR"

@JsonTypeInfo(
    use = JsonTypeInfo.Id.NAME,
    include = JsonTypeInfo.As.EXISTING_PROPERTY,
    property = "command"
)
@JsonSubTypes(
    JsonSubTypes.Type(value = AgentHelloMessage::class, name = MESSAGE_AGENT_HELLO),
    JsonSubTypes.Type(value = ClientInitResponseMessage::class, name = MESSAGE_INIT_RESPONSE),
    // "MESSAGE_ERROR" is the name the agent used for its own errors before the two sides agreed on "ERROR"
    JsonSubTypes.Type(value = GenericErrorResponse::class, name = MESSAGE_ERROR, names = [MESSAGE_ERROR_LEGACY])
)
sealed class AgentSocketMessage(
    val command: String,
    val exchangeId: Int = 0,
    open val data: Any? = null,
) {
    override fun toString(): String {
        return "${this.javaClass.name}($data)"
    }
}

interface AgentSocketMessageResponse {
    val errorCode: Int
    val errorMessage: String?
}

/**
 * An error, sent to or by an agent.
 *
 * [irrecoverable] tells the receiver that retrying cannot help (for instance a wrong secret): it must not try
 * again, but stop. False, the default, is a transient error.
 */
class GenericErrorResponse(
    override val errorCode: Int,
    override val errorMessage: String?,
    exchangeId: Int = 0,
    val irrecoverable: Boolean = false,
) :
    AgentSocketMessage(MESSAGE_ERROR, exchangeId), AgentSocketMessageResponse

class ServerHelloMessage(override val data: ServerDescription) : AgentSocketMessage(MESSAGE_SERVER_HELLO)
class AgentHelloMessage(override val data: AgentClientDescription) : AgentSocketMessage(MESSAGE_AGENT_HELLO)

class ClientInitMessage(override val data: ClientInitPayload, exchangeId: Int) :
    AgentSocketMessage(MESSAGE_CLIENT_INIT, exchangeId)

class ClientInitResponseMessage(override val data: ClientInitResponsePayload, exchangeId: Int) :
    AgentSocketMessage(MESSAGE_INIT_RESPONSE, exchangeId)