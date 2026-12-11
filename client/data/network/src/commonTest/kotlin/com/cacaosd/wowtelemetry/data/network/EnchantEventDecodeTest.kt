package com.cacaosd.wowtelemetry.data.network

import com.cacaosd.wowtelemetry.data.mapper.toCombatLogEvent
import com.cacaosd.wowtelemetry.data.model.CombatEventDto
import com.cacaosd.wowtelemetry.data.proto.EnchantApplied
import com.cacaosd.wowtelemetry.data.proto.EnchantRemoved
import com.cacaosd.wowtelemetry.data.proto.Header
import com.cacaosd.wowtelemetry.data.proto.LogEvent
import com.cacaosd.wowtelemetry.domain.EnchantAppliedEvent
import com.cacaosd.wowtelemetry.domain.EnchantRemovedEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class EnchantEventDecodeTest {
    private val atlasName = "Thalassian Phoenix Oil |A:Professions-ChatIcon-Quality-12-Tier2:20:20|a"

    @Test
    fun decodesEnchantEventsFromJson() {
        val removal = assertIs<EnchantRemovedEvent>(
            CombatEventDto.decode(
                """{"timestamp":"12/10/2026 23:46:11.6990","event":{"type":"ENCHANT_REMOVED","data":{"header":{"source_guid":"0000000000000000","source_name":null,"dest_guid":"Player-1","dest_name":"Lumeren-Doomhammer-EU"},"spell_name":"$atlasName","item_id":"251156","item_name":"Fallen Speaker's Staff"}},"fields":[]}""",
            ).event,
        )
        assertEquals(null, removal.header.sourceName)
        assertEquals(atlasName, removal.spellName)
        assertEquals("251156", removal.itemId)
        assertEquals("Fallen Speaker's Staff", removal.itemName)

        val application = assertIs<EnchantAppliedEvent>(
            CombatEventDto.decode(
                """{"timestamp":"12/10/2026 23:46:11.6990","event":{"type":"ENCHANT_APPLIED","data":{"header":{"source_guid":"Player-1","dest_guid":"Player-1"},"spell_name":"$atlasName","item_id":"251156","item_name":"Fallen Speaker's Staff"}},"fields":[]}""",
            ).event,
        )
        assertEquals("Player-1", application.header.sourceGuid)
        assertEquals(atlasName, application.spellName)
    }

    @Test
    fun decodesEnchantEventsFromProtobuf() {
        val removed = assertIs<EnchantRemovedEvent>(
            LogEvent(
                enchant_removed = EnchantRemoved(
                    header_ = Header(source_guid = "0000000000000000", dest_guid = "Player-1"),
                    spell_name = atlasName,
                    item_id = "251156",
                    item_name = "Fallen Speaker's Staff",
                ),
            ).toCombatLogEvent(),
        )
        assertEquals("Player-1", removed.header.destGuid)
        assertEquals(atlasName, removed.spellName)
        assertEquals("251156", removed.itemId)

        val applied = assertIs<EnchantAppliedEvent>(
            LogEvent(
                enchant_applied = EnchantApplied(
                    header_ = Header(source_guid = "Player-1", dest_guid = "Player-1"),
                    spell_name = atlasName,
                    item_id = "251156",
                    item_name = "Fallen Speaker's Staff",
                ),
            ).toCombatLogEvent(),
        )
        assertEquals("Player-1", applied.header.sourceGuid)
        assertEquals(atlasName, applied.spellName)
    }
}
