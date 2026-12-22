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

/** The text and HTML bodies of the invitation mail: every interpolated value is escaped in the HTML. */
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

    fun html(invitedBy: String, stationQrz: String, role: StationGrantRole, expiresAt: Instant, url: String): String {
        val link = escape(url)
        return """
            <html><body>
            <p><strong>${escape(invitedBy)}</strong> invites you to join the station <strong>${escape(stationQrz)}</strong>
            as ${escape(roleLabel(role))}.</p>
            <p><a href="${link}">Accept or decline the invitation</a> (you will need a QSP account).</p>
            <p>The invitation expires on ${escape(DATE.format(expiresAt))}.<br>
            If you were not expecting it, ignore this mail.</p>
            </body></html>
        """.trimIndent()
    }

    fun escape(value: String): String =
        buildString {
            value.forEach {
                when (it) {
                    '&' -> append("&amp;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '"' -> append("&quot;")
                    '\'' -> append("&#39;")
                    else -> append(it)
                }
            }
        }
}

/**
 * Sends through the Spring mail sender. Without `spring.mail.host` there is no sender: the server starts, and sending
 * fails (as the authentication server's MailDispatcher does).
 */
@Component
class SmtpInvitationMailer(
    private val mailSender: ObjectProvider<JavaMailSender>,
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
                setText(
                    InvitationMail.text(invitedBy, stationQrz, role, expiresAt, url),
                    InvitationMail.html(invitedBy, stationQrz, role, expiresAt, url),
                )
            }
            sender.send(message)
        }.subscribeOn(Schedulers.boundedElastic())
}
