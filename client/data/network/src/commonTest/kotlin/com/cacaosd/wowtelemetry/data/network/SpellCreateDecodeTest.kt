package com.cacaosd.wowtelemetry.data.network

import com.cacaosd.wowtelemetry.data.mapper.toCombatLogEvent
import com.cacaosd.wowtelemetry.data.model.CombatEventDto
import com.cacaosd.wowtelemetry.data.proto.Header
import com.cacaosd.wowtelemetry.data.proto.LogEvent
import com.cacaosd.wowtelemetry.data.proto.Spell
import com.cacaosd.wowtelemetry.data.proto.SpellCreate
import com.cacaosd.wowtelemetry.domain.SpellCreateEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class SpellCreateDecodeTest {
    @Test
    fun decodesSpellCreateFromJsonAndProtobuf() {
        val json =
            """{"timestamp":"11/28 22:18:11.3540","event":{"type":"SPELL_CREATE","data":{"header":{"source_guid":"Player-1","dest_guid":"GameObject-2","dest_flags":16936},"spell":{"spell_id":"48018","spell_name":"Demonic Circle","spell_school":32}}},"fields":[]}"""
        val jsonEvent = assertIs<SpellCreateEvent>(CombatEventDto.decode(json).event)
        val protobufEvent = assertIs<SpellCreateEvent>(
            LogEvent(
                spell_create = SpellCreate(
                    header_ = Header(source_guid = "Player-1", dest_guid = "GameObject-2", dest_flags = 16936),
                    spell = Spell(spell_id = "48018", spell_name = "Demonic Circle", spell_school = 32),
                ),
            ).toCombatLogEvent(),
        )
        for (event in listOf(jsonEvent, protobufEvent)) {
            assertEquals("Player-1", event.header.sourceGuid)
            assertEquals("GameObject-2", event.header.destGuid)
            assertEquals(16936L, event.header.destFlags)
            assertEquals("48018", event.spell.spellId)
            assertEquals("Demonic Circle", event.spell.spellName)
            assertEquals(32L, event.spell.spellSchool)
        }
    }
}
