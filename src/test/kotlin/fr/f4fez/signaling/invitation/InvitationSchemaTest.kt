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
import fr.f4fez.signaling.management.dal.StationGrantRepository
import fr.f4fez.signaling.management.dal.StationGrantRole
import fr.f4fez.signaling.management.dal.StationRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

class InvitationSchemaTest : StationApiTest() {
    @Autowired
    lateinit var invitations: InvitationRepository

    @Autowired
    lateinit var uses: InvitationUseRepository

    @Autowired
    lateinit var stations: StationRepository

    @Autowired
    lateinit var grants: StationGrantRepository

    private fun invitation(stationId: UUID, codeHash: String = InvitationCodes.hash(InvitationCodes.generate())): InvitationEntity {
        val now = Instant.now().truncatedTo(ChronoUnit.MILLIS)
        return InvitationEntity(
            stationId = stationId, kind = InvitationKind.LINK, role = StationGrantRole.MEMBER, codeHash = codeHash,
            code = "clear", callsign = null, email = null, maxUses = 5, createdBy = "owner",
            createdAt = now, expiresAt = now.plusSeconds(3600),
        )
    }

    private fun station() = UUID.fromString(provision(uniqueQrz(), uniqueSubject() to "OWNER"))

    @Test
    fun `an invitation is stored with its kind and role`() {
        val saved = invitations.save(invitation(station())).block()!!
        val read = invitations.findById(saved.id!!).block()!!
        assertEquals(InvitationKind.LINK, read.kind)
        assertEquals(StationGrantRole.MEMBER, read.role)
        assertEquals(saved, read)
    }

    @Test
    fun `the transmitter role fits in the grant and invitation tables`() {
        val stationId = station()
        val saved = invitations.save(invitation(stationId).copy(role = StationGrantRole.TRANSMITTER)).block()!!
        assertEquals(StationGrantRole.TRANSMITTER, invitations.findById(saved.id!!).block()!!.role)

        grants.upsertRaisingRole(stationId, "transmitter", StationGrantRole.TRANSMITTER.name).block()
        assertEquals(StationGrantRole.TRANSMITTER, grants.findByStationIdAndSubject(stationId, "transmitter").block()!!.role)
    }

    @Test
    fun `the same subject cannot use an invitation twice`() {
        val saved = invitations.save(invitation(station())).block()!!
        val use = InvitationUseEntity(saved.id!!, "someone", Instant.now())
        uses.save(use).block()
        assertThrows(DataIntegrityViolationException::class.java) { uses.save(use).block() }
    }

    @Test
    fun `deleting a station deletes its invitations and their uses`() {
        val stationId = station()
        val saved = invitations.save(invitation(stationId)).block()!!
        val use = uses.save(InvitationUseEntity(saved.id!!, "someone", Instant.now())).block()!!
        stations.deleteById(stationId).block()
        assertEquals(false, invitations.existsById(saved.id!!).block())
        assertEquals(false, uses.existsById(use.id!!).block())
    }

    @Test
    fun `the code hash is unique`() {
        val stationId = station()
        val hash = InvitationCodes.hash(InvitationCodes.generate())
        invitations.save(invitation(stationId, hash)).block()
        assertThrows(DataIntegrityViolationException::class.java) { invitations.save(invitation(stationId, hash)).block() }
    }
}
