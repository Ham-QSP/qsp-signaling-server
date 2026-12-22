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

import fr.f4fez.signaling.management.StationApiTest
import fr.f4fez.signaling.management.dal.StationGrantRole
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.test.web.reactive.server.WebTestClient
import reactor.core.publisher.Mono
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

class RecordingInvitationMailer : InvitationMailer {
    class Sent(val email: String, val invitedBy: String, val stationQrz: String, val role: StationGrantRole, val expiresAt: Instant, val url: String)

    val sent = CopyOnWriteArrayList<Sent>()
    @Volatile var failure: Throwable? = null

    override fun send(email: String, invitedBy: String, stationQrz: String, role: StationGrantRole, expiresAt: Instant, url: String): Mono<Void> {
        failure?.let { return Mono.error(it) }
        sent.add(Sent(email, invitedBy, stationQrz, role, expiresAt, url))
        return Mono.empty()
    }
}

@TestConfiguration
class RecordingMailerConfiguration {
    @Bean
    @Primary
    fun recordingInvitationMailer() = RecordingInvitationMailer()
}

@Import(RecordingMailerConfiguration::class)
class EmailInvitationTest : StationApiTest() {
    @Autowired lateinit var mailer: RecordingInvitationMailer
    @Autowired lateinit var invitations: InvitationRepository

    private val owner = uniqueSubject()
    private val member = uniqueSubject()
    private lateinit var station: String
    private lateinit var qrz: String

    @BeforeEach
    fun reset() {
        mailer.sent.clear()
        mailer.failure = null
        qrz = uniqueQrz()
        station = provision(qrz, owner to "OWNER", member to "MEMBER")
    }

    private fun create(subject: String, callsign: String, email: String, role: String = "MEMBER"): WebTestClient.ResponseSpec =
        client.asUser(subject).post().uri("/station/$station/invitation").header("Content-Type", "application/json")
            .bodyValue("""{"kind":"EMAIL","callsign":"$callsign","email":"$email","role":"$role"}""").exchange()

    @Test
    fun `an e-mail invitation is mailed with a link whose code finds it`() {
        val body = json(create(owner, "f4abc", "ham@example.org", "OWNER").expectStatus().isOk)
        assertTrue(body.get("url") == null || body.get("url").isNull)
        assertEquals("EMAIL", body.get("kind").asString())
        assertEquals("F4ABC", body.get("callsign").asString())
        assertEquals("ham@example.org", body.get("email").asString())
        assertEquals(1, body.get("maxUses").asInt())
        val mail = mailer.sent.single()
        assertEquals("ham@example.org", mail.email)
        assertEquals(owner, mail.invitedBy)
        assertEquals(qrz, mail.stationQrz)
        assertEquals(StationGrantRole.OWNER, mail.role)
        assertTrue(mail.url.startsWith("http://localhost:3000/invit?code="), mail.url)
        val stored = invitations.findByCodeHash(InvitationCodes.hash(mail.url.substringAfter("code="))).block()!!
        assertEquals(body.get("id").asString(), stored.id.toString())
        assertNull(stored.code)
        assertEquals(owner, stored.createdBy)
        assertEquals(mail.expiresAt, stored.expiresAt)
        assertTrue(stored.expiresAt.isAfter(Instant.now().plus(Duration.ofDays(7)).minusSeconds(60)))
        assertTrue(stored.expiresAt.isBefore(Instant.now().plus(Duration.ofDays(7)).plusSeconds(60)))
    }

    @Test
    fun `invalid callsigns and addresses are refused with 400 and nothing is sent`() {
        create(owner, "not a call", "ham@example.org").expectStatus().isBadRequest
        create(owner, "F4ABC", "ham").expectStatus().isBadRequest
        create(owner, "F4ABC", "Ham <ham@example.org>").expectStatus().isBadRequest
        create(owner, "F4ABC", "a".repeat(320) + "@example.org").expectStatus().isBadRequest
        assertTrue(mailer.sent.isEmpty())
    }

    @Test
    fun `when the mailer fails the answer is 502 without the code and no invitation is kept`() {
        mailer.failure = IllegalStateException("smtp down")
        val body = create(owner, "F4ABC", "ham@example.org").expectStatus().isEqualTo(502)
            .expectBody(String::class.java).returnResult().responseBody.orEmpty()
        assertFalse(body.contains("code="))
        val listed = json(client.asUser(owner).get().uri("/station/$station/invitation").exchange().expectStatus().isOk)
        assertEquals(0, listed.size())
    }

    @Test
    fun `a member gets 403`() {
        create(member, "F4ABC", "ham@example.org").expectStatus().isForbidden
        assertTrue(mailer.sent.isEmpty())
    }

    @Test
    fun `the list shows callsign and e-mail but no url`() {
        create(owner, "F4ABC", "ham@example.org").expectStatus().isOk
        val item = json(client.asUser(owner).get().uri("/station/$station/invitation").exchange().expectStatus().isOk).single()
        assertEquals("F4ABC", item.get("callsign").asString())
        assertEquals("ham@example.org", item.get("email").asString())
        assertTrue(item.get("url") == null || item.get("url").isNull)
    }

    @Test
    fun `the mail escapes what it interpolates`() {
        val html = InvitationMail.html("<b>x</b>", "A&B", StationGrantRole.MEMBER, Instant.now(), "http://h/invit?code=a\"b&c=<")
        assertFalse(html.contains("<b>x"))
        assertTrue(html.contains("&lt;b&gt;x"))
        assertTrue(html.contains("A&amp;B"))
        assertTrue(html.contains("a&quot;b&amp;c=&lt;"))
        assertNotNull(InvitationMail.text("a", "b", StationGrantRole.MEMBER, Instant.now(), "u"))
    }
}
