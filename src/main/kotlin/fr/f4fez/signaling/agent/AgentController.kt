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

import fr.f4fez.signaling.security.currentUserSubject
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.MediaType
import org.springframework.http.codec.ServerSentEvent
import org.springframework.http.server.reactive.ServerHttpResponse
import org.springframework.web.bind.annotation.*
import reactor.core.publisher.Flux
import java.time.Duration

@RestController
@RequestMapping("/agent")
class AgentController(val agentService: AgentService,
                      val agentSessionService: AgentSessionService,
                      /** Time between two comments on an idle event stream, so that proxies do not close it. */
                      @Value("\${agent.online.heartbeatInterval:25s}")
                      val heartbeatInterval: Duration) {

    @PostMapping("client-signal")
    fun signal(@RequestBody clientSignalCommand: ClientSignalCommand) =
        currentUserSubject().flatMap { subject -> agentService.signalClient(clientSignalCommand, subject) }

    @GetMapping("online")
    fun listAgents() = currentUserSubject().flatMapMany { subject -> agentSessionService.getSessions(subject) }

    /**
     * The same list as a server-sent event stream (`Accept: text/event-stream`): an `agents` event with the whole list
     * at once, then again each time it changes, and a `keepalive` comment every [heartbeatInterval].
     */
    @GetMapping("online", produces = [MediaType.TEXT_EVENT_STREAM_VALUE])
    fun streamAgents(response: ServerHttpResponse): Flux<ServerSentEvent<List<AgentSessionDto>>> {
        // A proxy nginx in front would hold the events back in its buffer
        response.headers.set("X-Accel-Buffering", "no")
        return currentUserSubject().flatMapMany { subject ->
            val lists = agentSessionService.watchSessions(subject)
                .map { ServerSentEvent.builder(it).event(ONLINE_AGENTS_EVENT).build() }
            val heartbeats = Flux.interval(heartbeatInterval)
                .map { ServerSentEvent.builder<List<AgentSessionDto>>().comment("keepalive").build() }
            Flux.merge(lists, heartbeats)
        }
    }

    @GetMapping
    fun getAgents() = currentUserSubject().flatMapMany { subject -> agentService.getAgentsForSubject(subject) }

    companion object {
        /** The name of the events that carry the list of the online agents. */
        const val ONLINE_AGENTS_EVENT = "agents"
    }
}
