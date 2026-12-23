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

import fr.f4fez.signaling.management.dal.StationGrantRole
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.mail.javamail.JavaMailSender
import org.springframework.mail.javamail.MimeMessageHelper
import org.springframework.stereotype.Component
import org.thymeleaf.ITemplateEngine
import org.thymeleaf.context.Context
import reactor.core.publisher.Mono
import reactor.core.scheduler.Schedulers
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Sends the mail of an invitation. The [url] carries the secret code: never log it. */
interface InvitationMailer {
    fun send(
        email: String,
        invitedBy: String,
        stationQrz: String,
        role: StationGrantRole,
        expiresAt: Instant,
        url: String,
    ): Mono<Void>
}

@ConfigurationProperties(prefix = "qsp.mail")
class MailProperties {
    /** The sender address of the mails. */
    var from: String = "noreply@localhost"
}

/** The subject and the text body of the invitation mail. The HTML body is the Thymeleaf template `mail/invitation`. */
object InvitationMail {
    private val DATE = DateTimeFormatter.ofPattern("d MMMM yyyy 'at' HH:mm 'UTC'", Locale.ENGLISH).withZone(ZoneOffset.UTC)

    fun subject(invitedBy: String, stationQrz: String): String =
        "${invitedBy} invites you to station ${stationQrz}".replace(Regex("[\\r\\n]"), " ")

    private fun roleLabel(role: StationGrantRole) = role.name.lowercase()

    fun text(invitedBy: String, stationQrz: String, role: StationGrantRole, expiresAt: Instant, url: String): String =
        """
        ${invitedBy} invites you to join the station ${stationQrz} as ${roleLabel(role)}.

        Open this link to accept or decline the invitation (you will need a QSP account):
        ${url}

        The invitation expires on ${DATE.format(expiresAt)}.
        If you were not expecting it, ignore this mail.
        """.trimIndent()

    fun expires(expiresAt: Instant): String = DATE.format(expiresAt)

    fun role(role: StationGrantRole): String = roleLabel(role)
}

/**
 * Sends through the Spring mail sender. Without `spring.mail.host` there is no sender: the server starts, and sending
 * fails (as the authentication server's MailDispatcher does).
 */
@Component
class SmtpInvitationMailer(
    private val mailSender: ObjectProvider<JavaMailSender>,
    private val templates: ITemplateEngine,
    private val properties: MailProperties,
) : InvitationMailer {
    override fun send(
        email: String,
        invitedBy: String,
        stationQrz: String,
        role: StationGrantRole,
        expiresAt: Instant,
        url: String,
    ): Mono<Void> =
        Mono.fromRunnable<Void> {
            val sender = mailSender.getIfAvailable() ?: throw IllegalStateException("No mail server configured: set spring.mail.host")
            val message = sender.createMimeMessage()
            MimeMessageHelper(message, true, StandardCharsets.UTF_8.name()).apply {
                setFrom(properties.from)
                setTo(email)
                setSubject(InvitationMail.subject(invitedBy, stationQrz))
                setText(InvitationMail.text(invitedBy, stationQrz, role, expiresAt, url), html(invitedBy, stationQrz, role, expiresAt, url))
            }
            sender.send(message)
        }.subscribeOn(Schedulers.boundedElastic())

    /** Thymeleaf escapes every interpolated value (`th:text`, `th:href`). */
    private fun html(invitedBy: String, stationQrz: String, role: StationGrantRole, expiresAt: Instant, url: String): String =
        templates.process(
            "mail/invitation",
            Context(
                Locale.ENGLISH,
                mapOf(
                    "title" to InvitationMail.subject(invitedBy, stationQrz),
                    "invitedBy" to invitedBy,
                    "stationQrz" to stationQrz,
                    "role" to InvitationMail.role(role),
                    "expiresAt" to InvitationMail.expires(expiresAt),
                    "url" to url,
                ),
            ),
        )
}
