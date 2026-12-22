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
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/** No spring.mail.host: the real SmtpInvitationMailer has no JavaMailSender. */
class EmailInvitationWithoutMailServerTest : StationApiTest() {
    @Autowired lateinit var mailer: InvitationMailer

    @Test
    fun `without a mail server an e-mail invitation gives 502 and a link gives 200`() {
        assertTrue(mailer is SmtpInvitationMailer)
        val owner = uniqueSubject()
        val station = provision(uniqueQrz(), owner to "OWNER")
        fun post(body: String) = client.asUser(owner).post().uri("/station/$station/invitation")
            .header("Content-Type", "application/json").bodyValue(body).exchange()
        post("""{"kind":"EMAIL","callsign":"F4ABC","email":"ham@example.org","role":"MEMBER"}""").expectStatus().isEqualTo(502)
        post("""{"kind":"LINK","validity":"PT168H","maxUses":3,"role":"MEMBER"}""").expectStatus().isOk
    }
}
