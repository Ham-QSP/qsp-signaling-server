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

package fr.f4fez.signaling.invitation

import fr.f4fez.signaling.error.InvalidRequest
import fr.f4fez.signaling.invitation.dto.Invitation
import fr.f4fez.signaling.invitation.dto.InvitationCreate
import fr.f4fez.signaling.invitation.dto.InvitationCheck
import fr.f4fez.signaling.invitation.dto.InvitationDetail
import fr.f4fez.signaling.invitation.dto.InvitationPreview
import fr.f4fez.signaling.invitation.dto.InvitationLimits
import fr.f4fez.signaling.management.dal.StationGrantRepository
import fr.f4fez.signaling.management.dal.StationRepository
import fr.f4fez.signaling.management.dto.Station
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.dao.DuplicateKeyException
import org.springframework.transaction.annotation.Transactional
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Optional
import java.util.UUID

private val logger = KotlinLogging.logger {}

@Service
class InvitationService(
    private val invitations: InvitationRepository,
    private val uses: InvitationUseRepository,
    private val grants: StationGrantRepository,
    private val stations: StationRepository,
    private val qsp: QspProperties,
    private val properties: InvitationProperties,
    private val mailer: InvitationMailer,
) {
    fun create(stationId: UUID, subject: String, request: InvitationCreate): Mono<Invitation> =
        Mono.defer {
            when (request.kind) {
                InvitationKind.LINK -> createLink(stationId, subject, request)
                InvitationKind.EMAIL -> createEmail(stationId, subject, request)
            }
        }

    private fun createLink(stationId: UUID, subject: String, request: InvitationCreate): Mono<Invitation> {
        val validity = request.validity
        val maxUses = request.maxUses
        if (validity == null || validity.isZero || validity.isNegative || validity > properties.maxValidity) {
            return Mono.error(InvalidRequest("validity must be positive and at most ${properties.maxValidity}"))
        }
        if (maxUses == null || maxUses < 1 || maxUses > properties.maxUses) {
            return Mono.error(InvalidRequest("maxUses must be between 1 and ${properties.maxUses}"))
        }
        val code = InvitationCodes.generate()
        val now = Instant.now().truncatedTo(ChronoUnit.MILLIS)
        val entity = InvitationEntity(
            stationId = stationId, kind = InvitationKind.LINK, role = request.role,
            codeHash = InvitationCodes.hash(code), code = code, callsign = null, email = null,
            maxUses = maxUses, createdBy = subject, createdAt = now, expiresAt = now.plus(validity),
        )
        return invitations.save(entity).map { toDto(it, 0) }
    }

    /**
     * Saves, then mails; when the mail fails the invitation is deleted, so that no invitation exists that nobody
     * received. The code only goes into the mail: the row keeps its hash.
     */
    private fun createEmail(stationId: UUID, subject: String, request: InvitationCreate): Mono<Invitation> {
        val callsign = InvitationValidation.normalizedCallsign(request.callsign)
            ?: return Mono.error(InvalidRequest("This is not a valid callsign"))
        val email = InvitationValidation.normalizedEmail(request.email)
            ?: return Mono.error(InvalidRequest("This is not a valid email address"))
        val code = InvitationCodes.generate()
        val now = Instant.now().truncatedTo(ChronoUnit.MILLIS)
        val entity = InvitationEntity(
            stationId = stationId, kind = InvitationKind.EMAIL, role = request.role,
            codeHash = InvitationCodes.hash(code), code = null, callsign = callsign, email = email,
            maxUses = 1, createdBy = subject, createdAt = now, expiresAt = now.plus(properties.emailValidity),
        )
        return stations.findById(stationId)
            .switchIfEmpty(Mono.error(ResponseStatusException(HttpStatus.NOT_FOUND)))
            .flatMap { station ->
                invitations.save(entity).flatMap { saved ->
                    val url = "${qsp.portalUrl.trimEnd('/')}/invit?code=$code"
                    mailer.send(email, subject, station.mainQRZ, saved.role, saved.expiresAt, url)
                        .then(Mono.just(toDto(saved, 0)))
                        .onErrorResume { error ->
                            // Neither the message nor the url: they may carry the address or the code
                            logger.warn { "Invitation mail not sent (${error.javaClass.simpleName}), invitation deleted" }
                            invitations.deleteById(saved.id!!)
                                .then(Mono.error(ResponseStatusException(HttpStatus.BAD_GATEWAY, "The invitation mail could not be sent")))
                        }
                }
            }
    }

    fun list(stationId: UUID): Flux<Invitation> {
        val now = Instant.now()
        return invitations.findByStationId(stationId)
            .filter { it.revokedAt == null && it.closedAt == null && it.expiresAt.isAfter(now) }
            .concatMap { entity -> uses.countByInvitationId(entity.id!!).map { entity to it } }
            .filter { (entity, count) -> isUsable(entity, count, now) }
            .map { (entity, count) -> toDto(entity, count) }
    }

    fun revoke(stationId: UUID, id: UUID): Mono<Void> =
        invitations.findByIdAndStationId(id, stationId)
            .switchIfEmpty(Mono.error(ResponseStatusException(HttpStatus.NOT_FOUND)))
            .flatMap { invitations.save(it.copy(revokedAt = it.revokedAt ?: Instant.now().truncatedTo(ChronoUnit.MILLIS))) }
            .then()

    fun limits() = InvitationLimits(properties.maxValidity, properties.maxUses, properties.emailValidity)

    /** Neither revoked, expired nor closed, and not used up. */
    fun isUsable(entity: InvitationEntity, uses: Int, now: Instant): Boolean =
        entity.revokedAt == null && entity.closedAt == null && entity.expiresAt.isAfter(now) && uses < entity.maxUses

    /** The same 404 whatever the reason: unknown, revoked, expired, full, closed or addressed to someone else. */
    private fun notFound() = ResponseStatusException(HttpStatus.NOT_FOUND)

    private fun addressedTo(entity: InvitationEntity, subject: String) =
        entity.kind == InvitationKind.LINK || entity.callsign?.uppercase() == subject.uppercase()

    private fun open(entity: InvitationEntity, now: Instant) =
        entity.revokedAt == null && entity.closedAt == null && entity.expiresAt.isAfter(now)

    fun lookup(subject: String, code: String): Mono<InvitationDetail> =
        invitations.findByCodeHash(InvitationCodes.hash(code))
            .flatMap { detailOf(subject, it) }
            .switchIfEmpty(Mono.error(notFound()))

    /** Public: the station and the inviter of a usable code, before any sign in. Same 404 as [lookup] otherwise. */
    fun preview(code: String): Mono<InvitationPreview> =
        invitations.findByCodeHash(InvitationCodes.hash(code))
            .flatMap { entity ->
                uses.countByInvitationId(entity.id!!)
                    .filter { isUsable(entity, it, Instant.now()) }
                    .flatMap { stations.findById(entity.stationId) }
                    .map { InvitationPreview(it.mainQRZ, entity.createdBy) }
            }
            .switchIfEmpty(Mono.error(notFound()))

    /** Whether the code can still be used, consuming nothing. Never an error: the caller only learns valid or not. */
    fun check(code: String): Mono<InvitationCheck> =
        invitations.findByCodeHash(InvitationCodes.hash(code))
            .flatMap { entity ->
                uses.countByInvitationId(entity.id!!).map { count ->
                    if (isUsable(entity, count, Instant.now())) {
                        InvitationCheck(true, entity.callsign.takeIf { entity.kind == InvitationKind.EMAIL })
                    } else {
                        InvitationCheck(false)
                    }
                }
            }
            .defaultIfEmpty(InvitationCheck(false))

    fun listForCallsign(subject: String): Flux<InvitationDetail> =
        invitations.findOpenEmailByCallsign(subject.uppercase())
            .concatMap { detailOf(subject, it) }

    /** Empty when the invitation is not usable by the subject. */
    private fun detailOf(subject: String, entity: InvitationEntity): Mono<InvitationDetail> {
        if (!addressedTo(entity, subject)) return Mono.empty()
        return uses.countByInvitationId(entity.id!!)
            .filter { isUsable(entity, it, Instant.now()) }
            .flatMap {
                Mono.zip(
                    stations.findById(entity.stationId),
                    grants.findByStationIdAndSubject(entity.stationId, subject).map { g -> Optional.of(g.role) }
                        .defaultIfEmpty(Optional.empty()),
                )
            }
            .map { tuple ->
                val station = tuple.t1
                val role = tuple.t2
                InvitationDetail(
                    id = entity.id, kind = entity.kind, role = entity.role, stationQrz = station.mainQRZ,
                    stationDescription = station.description, createdBy = entity.createdBy, expiresAt = entity.expiresAt,
                    currentRole = role.orElse(null),
                )
            }
    }

    @Transactional
    fun acceptByCode(subject: String, code: String): Mono<Station> =
        accept(subject, invitations.lockByCodeHash(InvitationCodes.hash(code)))

    @Transactional
    fun acceptById(subject: String, id: UUID): Mono<Station> =
        accept(subject, invitations.lockById(id).filter { it.kind == InvitationKind.EMAIL })

    @Transactional
    fun declineByCode(subject: String, code: String): Mono<Void> =
        decline(subject, invitations.lockByCodeHash(InvitationCodes.hash(code)))

    @Transactional
    fun declineById(subject: String, id: UUID): Mono<Void> =
        decline(subject, invitations.lockById(id).filter { it.kind == InvitationKind.EMAIL })

    /**
     * [locked] holds the row lock of the invitation until the end of the transaction, so two acceptances of the last
     * place are serialized: the second one counts the use of the first.
     */
    private fun accept(subject: String, locked: Mono<InvitationEntity>): Mono<Station> =
        locked
            .filter { addressedTo(it, subject) && open(it, Instant.now()) }
            .switchIfEmpty(Mono.error(notFound()))
            .flatMap { invitation ->
                uses.countByInvitationId(invitation.id!!).flatMap { count ->
                    uses.existsByInvitationIdAndSubject(invitation.id, subject).flatMap { already ->
                        if (already || count >= invitation.maxUses) {
                            Mono.error(ResponseStatusException(HttpStatus.CONFLICT))
                        } else {
                            val now = Instant.now().truncatedTo(ChronoUnit.MILLIS)
                            uses.save(InvitationUseEntity(invitation.id, subject, now))
                                .then(grants.upsertRaisingRole(invitation.stationId, subject, invitation.role.name))
                                .then(
                                    if (invitation.kind == InvitationKind.EMAIL) {
                                        invitations.save(invitation.copy(closedAt = now)).then()
                                    } else {
                                        Mono.empty()
                                    },
                                )
                                .then(stationOf(invitation.stationId, subject))
                        }
                    }
                }
            }
            .onErrorMap(DuplicateKeyException::class.java) { ResponseStatusException(HttpStatus.CONFLICT) }

    private fun stationOf(stationId: UUID, subject: String): Mono<Station> =
        Mono.zip(stations.findById(stationId), grants.findByStationIdAndSubject(stationId, subject))
            .map { Station(it.t1.id!!, it.t1.mainQRZ, it.t1.description, it.t2.role) }

    /** Declining a link consumes nothing; declining an e-mail invitation ends it. */
    private fun decline(subject: String, locked: Mono<InvitationEntity>): Mono<Void> =
        locked
            .filter { addressedTo(it, subject) && open(it, Instant.now()) }
            .switchIfEmpty(Mono.error(notFound()))
            .flatMap {
                if (it.kind == InvitationKind.EMAIL) {
                    invitations.save(it.copy(closedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS))).then()
                } else {
                    Mono.empty()
                }
            }

    private fun toDto(entity: InvitationEntity, uses: Int) = Invitation(
        id = entity.id!!, kind = entity.kind, role = entity.role, callsign = entity.callsign, email = entity.email,
        maxUses = entity.maxUses, uses = uses, createdBy = entity.createdBy, createdAt = entity.createdAt,
        expiresAt = entity.expiresAt,
        url = if (entity.kind == InvitationKind.LINK && entity.code != null) {
            "${qsp.portalUrl.trimEnd('/')}/invit?code=${entity.code}"
        } else {
            null
        },
    )
}
