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
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import reactor.core.publisher.Sinks
import java.util.*
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@Service
class AgentSessionService(
    private val stationGrantRepository: StationGrantRepository,
    @Value("\${agent.session.maxPendingConnections:100}")
    private val maxPendingConnections: Int,
) {
    private val sessions: MutableMap<UUID, AgentSession> = Collections.synchronizedMap(mutableMapOf())

    /** Open connections that have not completed the agent hello handshake yet. */
    private val pendingConnections = AtomicInteger(0)

    val pendingConnectionCount: Int get() = pendingConnections.get()

    /** A signal at each agent that comes online or goes offline. */
    private val changes = Sinks.many().multicast().directBestEffort<Unit>()

    private fun notifyChange() {
        // A sink must not be emitted to from two threads at once
        synchronized(changes) { changes.tryEmitNext(Unit) }
    }

    private fun registerSession(session: AgentSession) {
        sessions[session.sessionId] = session
        notifyChange()
    }

    private fun unregisterSession(sessionId: UUID) {
        if (sessions.remove(sessionId) != null) notifyChange()
    }

    fun getSession(sessionId: String): AgentSession? =
        runCatching { UUID.fromString(sessionId) }.getOrNull()?.let { sessions[it] }
    fun getSession(sessionId: UUID): AgentSession? = sessions[sessionId]

    /** The case is ignored: the hello is authenticated with the id read as a UUID, so an id in capitals finds its session.
     *  A session is registered at its handshake: those of the table are all done. */
    fun getSessionByAgentId(agentId: UUID) = sessions.values.firstOrNull {
        agentId.toString().equals(it.agentDescription?.agentId, ignoreCase = true)
    }


    fun getSessions(subject: String): Flux<AgentSessionDto> =
        Flux.fromIterable(sessions.values)
            .filterWhen { session ->
                val stationId = session.agentInformation?.stationId
                if (stationId == null) Mono.just(false)
                else stationGrantRepository.existsByStationIdAndSubject(stationId, subject)
            }
            .map {
                AgentSessionDto(
                    it.agentDescription!!.agentName, it.sessionId.toString(), it.agentDescription!!.description,
                    it.agentDescription!!.version, it.agentDescription!!.agentType
                )
            }

    /**
     * The online agents that [subject] may use: the list now, then again each time it changes. A change of an agent
     * of another user does not send the list again.
     */
    fun watchSessions(subject: String): Flux<List<AgentSessionDto>> =
        // Subscribed to the changes before the first list is read, so that no change is missed in between
        Flux.merge(changes.asFlux(), Mono.just(Unit))
            .onBackpressureLatest()
            .concatMap({ getSessions(subject).sort(compareBy({ it.name }, { it.id })).collectList() }, 1)
            .distinctUntilChanged()

    /** Returns null when too many connections are waiting for their hello. */
    fun createSession(): AgentSession? {
        if (pendingConnections.incrementAndGet() > maxPendingConnections) {
            pendingConnections.decrementAndGet()
            return null
        }
        val released = AtomicBoolean(false)
        val releasePending = { if (released.compareAndSet(false, true)) pendingConnections.decrementAndGet() }
        return AgentSession(
            { releasePending(); registerSession(it) },
            { releasePending(); unregisterSession(it.sessionId) },
        )
    }
}