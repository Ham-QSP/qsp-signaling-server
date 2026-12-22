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
import jakarta.mail.Message
import jakarta.mail.Session
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeMultipart
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.ObjectProvider
import org.springframework.mail.MailSendException
import org.springframework.mail.javamail.JavaMailSender
import reactor.test.StepVerifier
import java.time.Instant
import java.util.Properties

class InvitationMailerTest {
    private val expiresAt = Instant.parse("2026-03-05T14:07:00Z")
    private val url = "https://portal.example/invit?code=SECRETCODE"

    private fun properties(from: String = "qsp@example.org") = MailProperties().apply { this.from = from }

    @Suppress("UNCHECKED_CAST")
    private fun providerOf(sender: JavaMailSender?): ObjectProvider<JavaMailSender> {
        val provider = mock(ObjectProvider::class.java) as ObjectProvider<JavaMailSender>
        `when`(provider.getIfAvailable()).thenReturn(sender)
        return provider
    }

    private fun senderWithSession(): JavaMailSender {
        val sender = mock(JavaMailSender::class.java)
        `when`(sender.createMimeMessage()).thenAnswer { MimeMessage(Session.getInstance(Properties())) }
        return sender
    }

    private fun sent(sender: JavaMailSender): MimeMessage {
        val captor = ArgumentCaptor.forClass(MimeMessage::class.java)
        verify(sender).send(captor.capture())
        return captor.value.also { it.saveChanges() }
    }

    /** All the leaf parts of the message, by content type. */
    private fun parts(message: MimeMessage): Map<String, String> {
        val found = mutableMapOf<String, String>()
        fun walk(content: Any?) {
            if (content is MimeMultipart) {
                for (i in 0 until content.count) {
                    val part = content.getBodyPart(i)
                    val inner = part.content
                    if (inner is MimeMultipart) walk(inner) else found[part.contentType.substringBefore(';').trim()] = inner.toString()
                }
            } else {
                found[message.contentType.substringBefore(';').trim()] = content.toString()
            }
        }
        walk(message.content)
        return found
    }

    @Test
    fun `the mail is addressed with the configured sender, a subject, and a text and an HTML body`() {
        val sender = senderWithSession()
        val mailer = SmtpInvitationMailer(providerOf(sender), properties("qsp@example.org"))

        StepVerifier.create(mailer.send("bob@example.org", "F4FEZ", "F6ABC", StationGrantRole.MEMBER, expiresAt, url)).verifyComplete()

        val message = sent(sender)
        assertEquals("qsp@example.org", message.from.single().toString())
        assertEquals("bob@example.org", message.getRecipients(Message.RecipientType.TO).single().toString())
        assertEquals("F4FEZ invites you to station F6ABC", message.subject)
        val bodies = parts(message)
        val text = bodies.getValue("text/plain")
        val html = bodies["text/html"] ?: error("keys: ${bodies.keys}")
        assertTrue(text.contains("F4FEZ invites you to join the station F6ABC as member."), text)
        assertTrue(text.contains("5 March 2026 at 14:07 UTC"), text)
        assertTrue(text.contains(url), text)
        assertTrue(html.contains("""<a href="$url">"""), html)
        assertTrue(html.contains("<strong>F6ABC</strong>"), html)
        assertTrue(html.contains("as member."), html)
    }

    @Test
    fun `the code appears only in the link, never in the subject`() {
        val sender = senderWithSession()
        val mailer = SmtpInvitationMailer(providerOf(sender), properties())

        StepVerifier.create(mailer.send("bob@example.org", "F4FEZ", "F6ABC", StationGrantRole.OWNER, expiresAt, url)).verifyComplete()

        val message = sent(sender)
        assertFalse(message.subject.contains("SECRETCODE"))
        val html = parts(message).getValue("text/html")
        assertEquals(1, Regex("SECRETCODE").findAll(html).count())
        assertTrue(html.contains("""href="$url""""))
        assertTrue(html.contains("as owner."), html)
    }

    @Test
    fun `hostile values are escaped in the HTML and cannot add headers to the subject`() {
        val sender = senderWithSession()
        val mailer = SmtpInvitationMailer(providerOf(sender), properties())
        val hostile = "<script>alert(1)</script> & \"x\" 'y'\r\nBcc: evil@example.org"

        StepVerifier.create(
            mailer.send("bob@example.org", hostile, "<b>QRZ</b>", StationGrantRole.MEMBER, expiresAt, "https://p/invit?code=a&b=\"c\""),
        ).verifyComplete()

        val message = sent(sender)
        assertFalse(message.subject.contains("\r") || message.subject.contains("\n"))
        assertTrue(message.subject.contains("Bcc: evil@example.org"))
        assertNull(message.getHeader("Bcc"), "no Bcc header")
        assertFalse(parts(message).getValue("text/html").contains("<script>"))
    }

    @Test
    fun `escape replaces the five HTML special characters and leaves the rest`() {
        assertEquals("&lt;a href=&quot;x&quot;&gt;Tom &amp; Jerry&#39;s&lt;/a&gt;", InvitationMail.escape("<a href=\"x\">Tom & Jerry's</a>"))
        assertEquals("plain 73", InvitationMail.escape("plain 73"))
    }

    @Test
    fun `the HTML body escapes every interpolated value`() {
        val html = InvitationMail.html("<i>me</i>", "A&B", StationGrantRole.MEMBER, expiresAt, "https://p/?a=1&b=\"2\"")

        assertFalse(html.contains("<i>"))
        assertTrue(html.contains("&lt;i&gt;me&lt;/i&gt;"), html)
        assertTrue(html.contains("A&amp;B"), html)
        assertTrue(html.contains("""href="https://p/?a=1&amp;b=&quot;2&quot;""""), html)
    }

    @Test
    fun `the subject loses its line breaks`() {
        assertEquals("a b  c invites you to station X Y", InvitationMail.subject("a b\r\nc", "X\nY"))
    }

    @Test
    fun `sending fails when no mail server is configured`() {
        val mailer = SmtpInvitationMailer(providerOf(null), properties())

        StepVerifier.create(mailer.send("bob@example.org", "F4FEZ", "F6ABC", StationGrantRole.MEMBER, expiresAt, url))
            .expectErrorSatisfies {
                assertTrue(it is IllegalStateException, it.toString())
                assertTrue(it.message!!.contains("spring.mail.host"))
            }
            .verify()
    }

    @Test
    fun `a failure of the mail server is propagated`() {
        val sender = senderWithSession()
        doThrow(MailSendException("down")).`when`(sender).send(org.mockito.ArgumentMatchers.any(MimeMessage::class.java))
        val mailer = SmtpInvitationMailer(providerOf(sender), properties())

        StepVerifier.create(mailer.send("bob@example.org", "F4FEZ", "F6ABC", StationGrantRole.MEMBER, expiresAt, url))
            .expectError(MailSendException::class.java)
            .verify()
    }

    @Test
    fun `nothing is sent before the mono is subscribed`() {
        val sender = senderWithSession()
        val mailer = SmtpInvitationMailer(providerOf(sender), properties())

        mailer.send("bob@example.org", "F4FEZ", "F6ABC", StationGrantRole.MEMBER, expiresAt, url)

        verify(sender, never()).send(org.mockito.ArgumentMatchers.any(MimeMessage::class.java))
    }
}
