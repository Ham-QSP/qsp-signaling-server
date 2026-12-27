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

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import fr.f4fez.signaling.management.dal.AgentEntity
import fr.f4fez.signaling.server.ServerDescription
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import org.springframework.web.reactive.socket.CloseStatus
import org.springframework.web.reactive.socket.WebSocketMessage
import org.springframework.web.reactive.socket.WebSocketSession
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import reactor.core.publisher.Sinks
import reactor.core.scheduler.Scheduler
import reactor.core.scheduler.Schedulers
import java.time.Duration
import java.util.*
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Error code of the message sent to an agent that could not be authenticated. */
const val ERROR_AUTHENTICATION_FAILED = 104

/** Close reason sent to an agent that could not be authenticated (at most 123 bytes, a WebSocket limit). */
const val AUTHENTICATION_FAILED_REASON = "Agent authentication failed"

/** Calls [close] when the agent has not completed its hello handshake after [timeout]. */
fun helloWatchdog(agentSession: AgentSession, timeout: Duration, close: () -> Mono<Void>): Mono<Void> =
    Mono.delay(timeout)
        .filter { !agentSession.handshakeDoneFlag }
        .flatMap { close() }

@Component
class AgentSessionSocketController(
    private val agentSessionService: AgentSessionService,
    private val agentAuthenticator: AgentAuthenticator,
    @Value("\${agent.session.helloTimeout:10s}")
    private val helloTimeout: Duration,
    @Value("\${agent.session.signalTimeout:10s}")
    private val signalTimeout: Duration,
    private val keepAlive: AgentKeepAlive = AgentKeepAlive(Duration.ZERO, Duration.ZERO),
    private val keepAliveScheduler: Scheduler = Schedulers.parallel(),
) {
    private val logger = KotlinLogging.logger {}
    internal val objectMapper: ObjectMapper =
        jacksonObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)

    fun startSession(
        session: WebSocketSession,
        serverDescription: ServerDescription,
    ): Mono<Void> {
        logger.debug { "{${session.id}} Start session" }
        val agentSession = agentSessionService.createSession()
        if (agentSession == null) {
            logger.warn { "{${session.id}} Too many pending connections, rejecting" }
            return session.close(CloseStatus.SERVICE_OVERLOAD)
        }

        // Any frame of the agent, the pongs included, shows that it is still there
        val lastReceived = AtomicLong(keepAliveScheduler.now(TimeUnit.MILLISECONDS))
        val input = messageProcessing(
            agentSession,
            session.receive().doOnNext { lastReceived.set(keepAliveScheduler.now(TimeUnit.MILLISECONDS)) },
        )

        val helloFlux = Flux.from(Mono.just(ServerHelloMessage(serverDescription)))
        val connectionFlux = Flux.create {
            agentSession.agentSessionSocketEmitter = agentSession.AgentSessionSocketEmitter(it)
        }

        val source = connectionFlux.startWith(helloFlux)
            .doOnError {
                logger.info { "{${agentSession.sessionId}} Session received error: ${it.message}" }
                processConnectionEnd(agentSession)
            }.doAfterTerminate {
                logger.info { "{${agentSession.sessionId}} Session terminated" }
                processConnectionEnd(agentSession)
            }.doOnComplete {
                logger.info { "{${agentSession.sessionId}} Session completed" }
                processConnectionEnd(agentSession)
            }.doOnCancel {
                logger.info { "{${agentSession.sessionId}} Session canceled" }
                processConnectionEnd(agentSession)
            }
        val sourceEnded = Sinks.empty<Void>()
        val messages = source.map { objectMapper.writeValueAsString(it) }.map(session::textMessage)
            .doFinally { sourceEnded.tryEmitEmpty() }
        // The pings stop with the messages, so that the output completes (and the close reason of a refusal is sent)
        val pings = keepAlive.ticks(lastReceived::get, keepAliveScheduler)
            .takeUntilOther(sourceEnded.asMono())
            .concatMap { tick ->
                if (tick == KeepAliveTick.DEAD) {
                    logger.info { "{${agentSession.sessionId}} Nothing from the agent for ${keepAlive.idleTimeout}, closing" }
                    session.close(CloseStatus.GOING_AWAY).then(Mono.empty())
                } else {
                    Mono.just(session.pingMessage { it.wrap(ByteArray(0)) })
                }
            }
        val output = session.send(Flux.merge(messages, pings))
            // The close reason is for the agents that do not read the error message of a refusal. It is sent when
            // the error message is written, before the end of the input, which closes the socket without a status.
            .then(Mono.defer {
                if (agentSession.authenticationRefused) {
                    session.close(CloseStatus.POLICY_VIOLATION.withReason(AUTHENTICATION_FAILED_REASON))
                } else {
                    Mono.empty()
                }
            })

        val watchdog = helloWatchdog(agentSession, helloTimeout) {
            logger.info { "{${agentSession.sessionId}} No agent hello after $helloTimeout, closing" }
            session.close(CloseStatus.POLICY_VIOLATION)
        }.subscribe()

        return Mono.zip(input, output).then()
            .doFinally { watchdog.dispose() }
    }

    fun clientSignal(agentSession: AgentSession, sdp: String, canTransmit: Boolean): Mono<ClientInitResponsePayload> {
        logger.debug { "{${agentSession.sessionId}} Send client init" }
        val exchangeId = agentSession.exchangeIdCounter.getAndIncrement()
        val mono = Mono.create<AgentSocketMessage> {
            agentSession.sessionExchangeCallbacks[exchangeId] = agentSession.AgentSessionExchangeCallback(it)
        }.map { it.data as ClientInitResponsePayload }
            .timeout(signalTimeout, Mono.defer {
                logger.info { "{${agentSession.sessionId}} No answer to exchange $exchangeId after $signalTimeout" }
                Mono.error(AgentSignalTimeoutException("The agent did not answer within $signalTimeout"))
            })
            .doFinally { agentSession.sessionExchangeCallbacks.remove(exchangeId) }
        logger.trace { "{${agentSession.sessionId}} Register signal exchange callback for exchangeId: $exchangeId" }
        sendExchange(agentSession, ClientInitMessage(ClientInitPayload(sdp, canTransmit), exchangeId))

        return mono
    }

    private fun sendExchange(agentSession: AgentSession, agentSocketMessage: AgentSocketMessage) {
        if (!agentSession.handshakeDoneFlag) throw SessionNotFoundException("Handshake not established")
        logger.debug { "{${agentSession.sessionId}} Send message: ${agentSocketMessage.javaClass.simpleName}" }
        agentSession.agentSessionSocketEmitter?.sendExchange(agentSocketMessage)
    }

    private fun messageProcessing(
        agentSession: AgentSession,
        webSocketMessageFlux: Flux<WebSocketMessage>
    ): Mono<Void> {
        // The pongs (and any other control frame) are not messages of the protocol
        return webSocketMessageFlux.filter { it.type == WebSocketMessage.Type.TEXT }
            .mapNotNull { deserializeMessage(agentSession, it) }
            .flatMap { message -> checkAuthentication(agentSession, message!!) }
            .doOnNext { it?.let { processDeserializedMessage(agentSession, it) } }
            .doOnError { logger.error(it) { "${agentSession.sessionId} Failed to process message" } }
            .then()
    }

    private fun checkAuthentication(agentSession: AgentSession, message: AgentSocketMessage): Mono<AgentSocketMessage> {
        // After a refusal the session ends: nothing else is processed
        if (agentSession.authenticationRefused) return Mono.empty()
        if (message !is AgentHelloMessage) return Mono.just(message)

        val agentId = try {
            UUID.fromString(message.data.agentId)
        } catch (e: IllegalArgumentException) {
            return refuseAgent(agentSession, "Malformed agent id")
        }
        logger.debug { "${agentSession.sessionId} Agent hello for agent id $agentId" }
        return agentAuthenticator.authenticate(agentId, message.data.agentSecret)
            .switchIfEmpty(Mono.defer { refuseAgent<AgentEntity>(agentSession, "Agent not found or wrong secret") })
            .map { it.toAgentInformation() }
            .doOnNext { agentSession.agentInformation = it }
            .doOnNext { logger.debug { "${agentSession.sessionId} Login for agent id ${it.id}" } }
            .map { _ -> message }
    }

    /**
     * Tells the agent that it is refused, and that retrying cannot help, then ends the session. The reason is the same
     * whatever the cause, so that it does not reveal whether an agent id exists.
     *
     * This is not an error of the input: an error cancels the reading of the socket, and Reactor Netty closes the
     * socket then, before the message is written. The message goes out through the output, which then completes.
     */
    private fun <T : Any> refuseAgent(agentSession: AgentSession, why: String): Mono<T> {
        logger.info { "${agentSession.sessionId} Agent authentication refused: $why" }
        agentSession.authenticationRefused = true
        agentSession.agentSessionSocketEmitter?.sendExchange(
            GenericErrorResponse(ERROR_AUTHENTICATION_FAILED, AUTHENTICATION_FAILED_REASON, irrecoverable = true),
        )
        agentSession.agentSessionSocketEmitter?.close()
        return Mono.empty()
    }

    private fun deserializeMessage(agentSession: AgentSession, message: WebSocketMessage): AgentSocketMessage? {
        try {
            return objectMapper.readValue(message.payloadAsText, AgentSocketMessage::class.java)
        } catch (e: JsonProcessingException) {
            sendErrorAndClose(agentSession, 101, "Failed to decode message ${e.message}")
            return null
        }
    }

    private fun processDeserializedMessage(agentSession: AgentSession, message: AgentSocketMessage) {
        when (message) {
            is AgentHelloMessage -> processAgentHello(agentSession, message)
            is ClientInitResponseMessage -> processAgentInitResponse(agentSession, message)
            is GenericErrorResponse -> processInvalidMessageCommand(agentSession, message.command)
            is ClientInitMessage -> processInvalidMessageCommand(agentSession, message.command)
            is ServerHelloMessage -> processInvalidMessageCommand(agentSession, message.command)
        }
    }

    private fun processAgentHello(agentSession: AgentSession, message: AgentHelloMessage) {
        if (agentSession.handshakeDoneFlag) {
            sendErrorAndClose(
                agentSession,
                104,
                "Received Agent hello more than one time. ${message.data}",
                message.exchangeId
            )
        } else {
            agentSession.doHandshake(message.data)
            logger.info { "{${agentSession.sessionId}} Agent registered ${message.data}" }
        }
    }

    internal fun processAgentInitResponse(agentSession: AgentSession, message: ClientInitResponseMessage) {
        val callback = agentSession.sessionExchangeCallbacks.remove(message.exchangeId)
        logger.trace { "{${agentSession.sessionId}} Call callback for exchangeId: ${message.exchangeId}" }
        when {
            callback != null -> callback.responseReceived(message)
            // An exchange this server sent but gave up on (timeout or client gone): the agent was only slow
            message.exchangeId in 1..<agentSession.exchangeIdCounter.get() ->
                logger.info { "{${agentSession.sessionId}} Ignoring late answer to exchange ${message.exchangeId}" }
            else -> sendErrorAndClose(agentSession, 103, "Can't find client init SDP request", message.exchangeId)
        }
    }

    private fun processInvalidMessageCommand(agentSession: AgentSession, commandName: String) {
        sendErrorAndClose(agentSession, 102, "Server received invalid command name: $commandName not allowed.")
    }

    private fun sendErrorAndClose(agentSession: AgentSession, code: Int, message: String, exchangeId: Int = 0) {
        logger.debug { "[${agentSession.agentDescription?.agentName}] $message" }
        // Not through sendExchange: an agent that has not sent its hello yet must get the error too
        agentSession.agentSessionSocketEmitter?.sendExchange(GenericErrorResponse(code, message, exchangeId))
        agentSession.agentSessionSocketEmitter?.close()
        processConnectionEnd(agentSession)
    }

    private fun processConnectionEnd(agentSession: AgentSession) {
        agentSession.onConnectionEnd.accept(agentSession)
        // Copied first: failing a callback removes it from the map (doFinally in clientSignal)
        val pending = synchronized(agentSession.sessionExchangeCallbacks) {
            agentSession.sessionExchangeCallbacks.values.toList()
        }
        pending.forEach { it.error(AgentDisconnectedException("Remote agent disconnected")) }
    }

}