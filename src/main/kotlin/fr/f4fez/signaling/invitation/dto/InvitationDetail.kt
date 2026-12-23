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

package fr.f4fez.signaling.invitation.dto

import fr.f4fez.signaling.invitation.InvitationKind
import fr.f4fez.signaling.management.dal.StationGrantRole
import java.time.Instant
import java.util.UUID

/** What a user sees of an invitation addressed to them: never the code. */
class InvitationDetail(
    val id: UUID,
    val kind: InvitationKind,
    val role: StationGrantRole,
    val stationQrz: String,
    val stationDescription: String,
    val createdBy: String,
    val expiresAt: Instant,
    /** The role the caller already has on the station, if any. */
    val currentRole: StationGrantRole?,
)
