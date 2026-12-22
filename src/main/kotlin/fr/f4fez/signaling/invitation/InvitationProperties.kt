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

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/** The general settings of the server. */
@ConfigurationProperties(prefix = "qsp")
class QspProperties {
    /** Public URL of the portal, the base of the links of the invitations. */
    var portalUrl: String = "http://localhost:3000"
}

@ConfigurationProperties(prefix = "qsp.invitation")
class InvitationProperties {
    /** The longest validity an invitation may be given. */
    var maxValidity: Duration = Duration.ofDays(30)

    /** The validity of an invitation sent by e-mail. */
    var emailValidity: Duration = Duration.ofDays(7)

    /** The most uses a link may be given. */
    var maxUses: Int = 50
}
