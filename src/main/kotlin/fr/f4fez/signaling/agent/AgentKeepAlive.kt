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

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import reactor.core.publisher.Flux
import reactor.core.scheduler.Scheduler
import reactor.core.scheduler.Schedulers
import java.time.Duration
import java.util.concurrent.ThreadLocalRandom

/** What the keep-alive of a session asks for at a tick. */
enum class KeepAliveTick {
    /** Send a WebSocket ping: the pong, or any message, shows that the agent is still there. */
    PING,

    /** Nothing came from the agent for [AgentKeepAlive.idleTimeout]: the connection is dead. */
    DEAD,
}

/**
 * Keeps the connections of the agents open through proxies that close idle connections, and finds the agents that are
 * gone without closing (network cut, machine off), so that they no longer show as online.
 *
 * Each session pings on a timer of its own, not in a loop over all the sessions, and starts at a random time within
 * the first interval: when all the agents connect again together (after a restart of the server), their pings are
 * spread over the interval from the first one.
 *
 * WebSocket pings are control frames, below the JSON protocol: every agent answers them, whatever its version.
 */
@Component
class AgentKeepAlive(
    /** Time between two pings. Zero disables the pings, and the detection of dead agents. */
    @Value("\${agent.session.pingInterval:25s}")
    val interval: Duration,
    /** An agent from which nothing came for this long is dead. Longer than [interval], to allow for a lost pong. */
    @Value("\${agent.session.idleTimeout:75s}")
    val idleTimeout: Duration,
) {
    init {
        require(!interval.isNegative) { "agent.session.pingInterval must not be negative" }
        require(interval.isZero || idleTimeout > interval) {
            "agent.session.idleTimeout ($idleTimeout) must be longer than agent.session.pingInterval ($interval)"
        }
    }

    val enabled: Boolean get() = !interval.isZero

    /** The interval in seconds, as announced to the agents in the server hello; null when there are no pings. */
    val announcedInterval: Long? get() = if (enabled) interval.toSeconds().coerceAtLeast(1) else null

    /**
     * The ticks of one session: [KeepAliveTick.PING] at each interval, then a single [KeepAliveTick.DEAD] when nothing
     * was received for [idleTimeout]. [lastReceived] gives the time, read on [scheduler], of the last frame of the agent.
     */
    fun ticks(
        lastReceived: () -> Long,
        scheduler: Scheduler = Schedulers.parallel(),
        firstDelay: Duration = randomFirstDelay(),
    ): Flux<KeepAliveTick> {
        if (!enabled) return Flux.never()
        return Flux.interval(firstDelay, interval, scheduler)
            .map {
                val silence = scheduler.now(java.util.concurrent.TimeUnit.MILLISECONDS) - lastReceived()
                if (silence >= idleTimeout.toMillis()) KeepAliveTick.DEAD else KeepAliveTick.PING
            }
            .takeUntil { it == KeepAliveTick.DEAD }
    }

    private fun randomFirstDelay(): Duration =
        Duration.ofMillis(ThreadLocalRandom.current().nextLong(interval.toMillis().coerceAtLeast(1)))
}
