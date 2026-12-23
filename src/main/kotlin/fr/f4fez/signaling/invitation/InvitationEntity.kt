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
import org.springframework.data.annotation.Id
import org.springframework.data.relational.core.mapping.Table
import java.time.Instant
import java.util.UUID

@Table("invitation")
data class InvitationEntity(
    val stationId: UUID,
    val kind: InvitationKind,
    val role: StationGrantRole,
    val codeHash: String,
    /** Kept in clear for the links only, so that the owner can copy them again. */
    val code: String?,
    val callsign: String?,
    val email: String?,
    val maxUses: Int,
    val createdBy: String,
    val createdAt: Instant,
    val expiresAt: Instant,
    val revokedAt: Instant? = null,
    val closedAt: Instant? = null,

    @Id
    val id: UUID? = null,
) {
    /** The code is a secret: it must never reach a log. */
    override fun toString() = "InvitationEntity(id=$id, stationId=$stationId, kind=$kind, role=$role)"
}
