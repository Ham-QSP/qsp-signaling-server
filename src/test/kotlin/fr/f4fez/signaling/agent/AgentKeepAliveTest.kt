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

import org.junit.jupiter.api.Test
import reactor.test.StepVerifier
import reactor.test.scheduler.VirtualTimeScheduler
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AgentKeepAliveTest {
    private val keepAlive = AgentKeepAlive(Duration.ofSeconds(25), Duration.ofSeconds(75))

    @Test
    fun `an agent that answers is pinged at each interval, after the first delay`() {
        val scheduler = VirtualTimeScheduler.create()
        val lastReceived = AtomicLong(0)

        StepVerifier.withVirtualTime({
            keepAlive.ticks({ lastReceived.get() }, scheduler, firstDelay = Duration.ofSeconds(7))
                .doOnNext { lastReceived.set(scheduler.now(TimeUnit.MILLISECONDS)) } // the pong comes back at once
        }, { scheduler }, Long.MAX_VALUE)
            .expectSubscription()
            .expectNoEvent(Duration.ofSeconds(7))
            .expectNext(KeepAliveTick.PING)
            .expectNoEvent(Duration.ofSeconds(25))
            .expectNext(KeepAliveTick.PING)
            .thenAwait(Duration.ofHours(1))
            .expectNextCount(144)
            .thenCancel()
            .verify()
    }

    @Test
    fun `an agent from which nothing comes is dead once the idle timeout is over, and the ticks stop`() {
        val scheduler = VirtualTimeScheduler.create()

        StepVerifier.withVirtualTime({
            keepAlive.ticks({ 0L }, scheduler, firstDelay = Duration.ZERO)
        }, { scheduler }, Long.MAX_VALUE)
            .expectSubscription()
            .expectNext(KeepAliveTick.PING) // 0 s
            .thenAwait(Duration.ofSeconds(50))
            .expectNext(KeepAliveTick.PING, KeepAliveTick.PING) // 25 s, 50 s: still within the 75 s
            .thenAwait(Duration.ofSeconds(25))
            .expectNext(KeepAliveTick.DEAD) // 75 s
            .verifyComplete()
    }

    @Test
    fun `the first ping comes at a random time within the interval, so that reconnected agents are spread`() {
        val scheduler = VirtualTimeScheduler.create()
        val firstTicks = (1..200).map {
            val start = scheduler.now(TimeUnit.MILLISECONDS)
            var at = -1L
            val subscription = keepAlive.ticks({ scheduler.now(TimeUnit.MILLISECONDS) }, scheduler)
                .subscribe { if (at < 0) at = scheduler.now(TimeUnit.MILLISECONDS) - start }
            scheduler.advanceTimeBy(Duration.ofSeconds(25))
            subscription.dispose()
            at
        }

        assertTrue(firstTicks.all { it in 0..25_000 })
        // 200 draws over 25 s: not all in the same second
        assertTrue(firstTicks.map { it / 1000 }.toSet().size > 10, "first ticks: $firstTicks")
    }

    @Test
    fun `a zero interval disables the pings and is not announced`() {
        val disabled = AgentKeepAlive(Duration.ZERO, Duration.ZERO)

        assertNull(disabled.announcedInterval)
        StepVerifier.withVirtualTime { disabled.ticks({ 0L }) }
            .expectSubscription()
            .expectNoEvent(Duration.ofDays(1))
            .thenCancel()
            .verify()
    }

    @Test
    fun `the interval is announced in seconds`() {
        assertEquals(25, keepAlive.announcedInterval)
    }

    @Test
    fun `an idle timeout not longer than the interval is refused`() {
        assertFailsWith<IllegalArgumentException> { AgentKeepAlive(Duration.ofSeconds(25), Duration.ofSeconds(25)) }
        assertFailsWith<IllegalArgumentException> { AgentKeepAlive(Duration.ofSeconds(-1), Duration.ofSeconds(25)) }
    }
}
