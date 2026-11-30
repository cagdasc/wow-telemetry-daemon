package com.cacaosd.wowtelemetry.data.network

import com.cacaosd.wowtelemetry.data.mapper.toCombatLogEvent
import com.cacaosd.wowtelemetry.data.model.CombatEventDto
import com.cacaosd.wowtelemetry.data.proto.Header
import com.cacaosd.wowtelemetry.data.proto.LogEvent
import com.cacaosd.wowtelemetry.data.proto.PartyKill
import com.cacaosd.wowtelemetry.domain.PartyKillEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class PartyKillDecodeTest {
    @Test
    fun decodesPartyKillFromJsonAndProtobuf() {
        for ((suffix, expected) in listOf("" to null, ",\"unknown\":\"0\"" to "0")) {
            val dto = CombatEventDto.decode(
                """{"timestamp":"11/28 22:16:44.787","event":{"type":"PARTY_KILL","data":{"header":{"source_guid":"Player-1","dest_guid":"Creature-2"}$suffix}},"fields":[]}""",
            )
            val event = assertIs<PartyKillEvent>(dto.event)
            assertEquals("Player-1", event.header.sourceGuid)
            assertEquals("Creature-2", event.header.destGuid)
            assertEquals(expected, event.unknown)
        }
        val event = assertIs<PartyKillEvent>(
            LogEvent(
                party_kill = PartyKill(
                    header_ = Header(source_guid = "Player-1", dest_guid = "Creature-2"),
                    unknown = "0",
                ),
            ).toCombatLogEvent(),
        )
        assertEquals("Player-1", event.header.sourceGuid)
        assertEquals("Creature-2", event.header.destGuid)
        assertEquals("0", event.unknown)
    }
}
