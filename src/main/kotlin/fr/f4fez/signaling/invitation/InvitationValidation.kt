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

/**
 * Copies of the rules of the authentication server, so that an invitation is addressed to a callsign that can exist
 * and to an address a mail library delivers as is.
 *
 * Originals: Callsigns.VALID and RegistrationService.BARE_EMAIL / MAX_EMAIL_LENGTH
 * (authentication, package fr.f4fez.authorizationserver.registration).
 */
object InvitationValidation {
    const val MAX_EMAIL_LENGTH = 320

    private val CALLSIGN = Regex("(?:[A-Z]{1,2}|[0-9][A-Z]|[A-Z][0-9])[0-9]{1,4}[A-Z0-9]{0,3}[A-Z]")

    // A bare address only: no display name, comment or list, which mail libraries would still deliver
    private val BARE_EMAIL =
        Regex(
            "[A-Za-z0-9.!#\\$%&'*+/=?^_{|}~-]+@[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)+",
        )

    /** The callsign in upper case, or null when it is not valid. */
    fun normalizedCallsign(callsign: String?): String? =
        callsign?.trim()?.uppercase()?.takeIf { CALLSIGN.matches(it) }

    /** The address trimmed, or null when it is not a bare address of at most 320 characters. */
    fun normalizedEmail(email: String?): String? =
        email?.trim()?.takeIf { it.length <= MAX_EMAIL_LENGTH && BARE_EMAIL.matches(it) }
}
