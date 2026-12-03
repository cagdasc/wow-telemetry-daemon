package com.cacaosd.wowtelemetry.combatlog

import com.cacaosd.wowtelemetry.domain.AdvancedLoggingBlock
import com.cacaosd.wowtelemetry.domain.CombatEvent
import com.cacaosd.wowtelemetry.domain.CombatLogVersionEvent
import com.cacaosd.wowtelemetry.domain.CommonHeader
import com.cacaosd.wowtelemetry.domain.EncounterEndEvent
import com.cacaosd.wowtelemetry.domain.EncounterStartEvent
import com.cacaosd.wowtelemetry.domain.SpellAbsorbedEvent
import com.cacaosd.wowtelemetry.domain.SpellDamageEvent
import com.cacaosd.wowtelemetry.domain.SpellHealEvent
import com.cacaosd.wowtelemetry.domain.SpellInterruptEvent
import com.cacaosd.wowtelemetry.domain.SpellPrefix
import com.cacaosd.wowtelemetry.domain.UnitDiedEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CombatLogAnalyzerTest {
    private val playerFlags = 0x401L
    private val petFlags = 0x1001L
    private fun header(source: String, sourceFlags: Long, target: String, targetFlags: Long = 0L) =
        CommonHeader(source, source, sourceFlags, 0, target, target, targetFlags, 0)

    private fun damage(
        header: CommonHeader,
        amount: Long?,
        spell: String = "Bolt",
        block: AdvancedLoggingBlock? = null
    ) =
        SpellDamageEvent(
            header,
            SpellPrefix("1", spell, 1),
            block,
            amount,
            amount,
            -1,
            1,
            0,
            0,
            0,
            false,
            false,
            false,
            null
        )

    private fun block(info: String?, owner: String?) = AdvancedLoggingBlock(
        unit = null, infoGuid = info, ownerGuid = owner, currentHp = null, maxHp = null,
        attackPower = null, spellPower = null, armor = null, absorb = null, unknown1 = null, unknown2 = null,
        powerType = null, currentPower = null, maxPower = null, powerCost = null, positionX = null,
        positionY = null, uiMapId = null, facing = null, itemLevel = null,
    )

    private fun CombatLogAnalyzer.record(
        event: com.cacaosd.wowtelemetry.domain.CombatLogEvent,
        time: String = "10/28 15:04:05.123"
    ) {
        accept(CombatEvent(time, event))
    }

    @Test
    fun actorDetailsIncludeSeparateHealingAndShields() {
        val analyzer = CombatLogAnalyzer()
        analyzer.record(damage(header("Leader", playerFlags, "Boss"), 10000))
        analyzer.record(damage(header("Alice", playerFlags, "Boss"), 1250, "Frostbolt"))
        analyzer.record(
            SpellHealEvent(
                header("Alice", playerFlags, "Tank", playerFlags),
                SpellPrefix("2", "Heal", 1),
                null,
                null,
                1500,
                500,
                null,
                false
            )
        )
        analyzer.record(
            SpellAbsorbedEvent(
                "Boss", "Boss", 0, 0, "Tank", "Tank", playerFlags, 0,
                null, null, null, "Alice", "Alice", playerFlags, 0, "3", "Barrier", 1, 400, null, false
            )
        )
        val result = analyzer.questionSummary()
        assertTrue(result.contains("Details for Alice:"))
        assertTrue(result.contains("Frostbolt 1,250 (100.0%)"))
        assertTrue(result.contains("Heal 1,000 (100.0%)"))
        assertTrue(result.contains("Barrier 400 (100.0%)"))
        assertTrue(result.contains("Shield healing"))
    }

    @Test
    fun advancedOwnerBelongsToInfoGuidNotSource() {
        val analyzer = CombatLogAnalyzer()
        analyzer.record(damage(header("PetA", petFlags, "Boss"), 100))
        analyzer.record(damage(header("PetA", petFlags, "PetB", petFlags), 200, block = block("PetB", "OwnerB")))
        var result = analyzer.questionSummary()
        assertTrue(result.contains("PetA (owner unresolved): 300"))
        assertFalse(result.contains("OwnerB: 300"))
        analyzer.record(damage(header("PetA", petFlags, "Boss"), 50, block = block("PetA", "OwnerA")))
        result = analyzer.questionSummary()
        assertTrue(result.contains("OwnerA: 350"))
        assertFalse(result.contains("PetA (owner unresolved)"))
    }

    @Test
    fun encounterEndIsObservedAndLaterDeathIsUnassociated() {
        val analyzer = CombatLogAnalyzer()
        analyzer.record(EncounterStartEvent("1", "Boss", "16", 20, "1"))
        analyzer.record(damage(header("Alice", playerFlags, "Boss"), 1200))
        analyzer.record(EncounterEndEvent("1", "Boss", "16", 20, true, 2000))
        analyzer.record(UnitDiedEvent(header("Boss", 0, "Alice", playerFlags)), "10/28 15:04:06.123")
        val result = analyzer.questionSummary()
        assertTrue(result.contains("End observed; log completeness is not guaranteed."))
        assertTrue(result.contains("600/s over entire observed encounter duration"))
        assertTrue(result.substringAfter("Unassociated events").substringBefore("Encounter:").contains("Alice"))
        assertFalse(result.substringAfter("Encounter:").contains("Player deaths"))
    }

    @Test
    fun deathReportsPriorEvidenceWithoutAssertingCause() {
        val analyzer = CombatLogAnalyzer()
        val hit = damage(header("Boss", 0, "Alice", playerFlags), 200).copy(overkill = 20)
        analyzer.record(hit, "10/28 15:04:05.123")
        analyzer.record(UnitDiedEvent(header("Boss", 0, "Alice", playerFlags)), "10/28 15:04:06.123")
        val result = analyzer.questionSummary()
        assertTrue(result.contains("earlier overkill or instakill observed: 10/28 15:04:05.123 Boss - Bolt; cause not confirmed"))
        assertFalse(result.contains("killed by"))
    }

    @Test
    fun missingAmountsAndUnknownMetricsAreNotInvented() {
        val analyzer = CombatLogAnalyzer()
        analyzer.record(damage(header("Alice", playerFlags, "Boss"), null))
        val result = analyzer.questionSummary()
        assertTrue(result.contains("Events with missing amounts: 1"))
        assertTrue(result.contains("Damage done: not observed."))
        assertFalse(result.contains("Alice: 0"))
    }

    @Test
    fun actorTotalsRatesAndInterruptsAreReported() {
        val analyzer = CombatLogAnalyzer()
        analyzer.record(EncounterStartEvent("1", "Boss", "16", 20, "1"))
        analyzer.record(damage(header("Leader", playerFlags, "Boss"), 10000))
        analyzer.record(damage(header("Alice", playerFlags, "Boss"), 2000))
        repeat(3) {
            analyzer.record(
                SpellInterruptEvent(
                    header("Leader", playerFlags, "Boss"),
                    SpellPrefix("1", "Kick", 1),
                    "2",
                    "Cast",
                    1
                )
            )
        }
        analyzer.record(
            SpellInterruptEvent(
                header("Alice", playerFlags, "Boss"),
                SpellPrefix("1", "Kick", 1),
                "2",
                "Cast",
                1
            )
        )
        analyzer.record(EncounterEndEvent("1", "Boss", "16", 20, true, 2000))
        val result = analyzer.questionSummary(setOf(analyzer.encounterOptions.single().id))
        assertTrue(result.contains("Damage done: 2,000 (1,000/s over entire observed encounter duration)"))
        assertTrue(result.contains("Alice interrupted Boss's Cast"))
        assertTrue(result.contains("Details for Leader:"))
        assertTrue(analyzer.summaryText().contains("Leader 10,000 (5,000/s, entire encounter duration)"))
    }

    @Test
    fun missingAmountsAreExcludedFromBothSummaries() {
        val analyzer = CombatLogAnalyzer()
        analyzer.record(damage(header("Alice", playerFlags, "Boss"), null).copy(blocked = 500))
        analyzer.record(
            SpellHealEvent(
                header("Alice", playerFlags, "Tank", playerFlags),
                SpellPrefix("2", "Heal", 1),
                null,
                null,
                1500,
                null,
                null,
                false
            )
        )
        for (result in listOf(analyzer.summaryText(), analyzer.questionSummary())) {
            assertTrue(result.contains("Events with missing amounts: 2"))
            assertFalse(result.contains("1,500"))
            assertFalse(result.contains("500"))
        }
    }

    @Test
    fun ownerChangesDoNotRewritePriorEventsOrArchivedUnresolvedPets() {
        val analyzer = CombatLogAnalyzer()
        analyzer.record(EncounterStartEvent("1", "First", "16", 20, "1"))
        analyzer.record(damage(header("PetA", petFlags, "Boss"), 100))
        analyzer.record(EncounterEndEvent("1", "First", "16", 20, true, 2000))
        analyzer.record(EncounterStartEvent("2", "Second", "16", 20, "1"))
        analyzer.record(damage(header("PetA", petFlags, "Boss"), 50))
        analyzer.record(damage(header("PetA", petFlags, "Boss"), 200, block = block("PetA", "OwnerA")))
        analyzer.record(damage(header("PetA", petFlags, "Boss"), 300, block = block("PetA", "OwnerB")))
        analyzer.record(EncounterEndEvent("2", "Second", "16", 20, true, 2000))
        val first = analyzer.questionSummary(setOf(analyzer.encounterOptions[0].id))
        val second = analyzer.questionSummary(setOf(analyzer.encounterOptions[1].id))
        assertTrue(first.substringAfter("Encounter: First").contains("PetA (owner unresolved): 100"))
        assertTrue(second.contains("OwnerA: 250"))
        assertTrue(second.contains("OwnerB: 300"))
        assertFalse(first.substringAfter("Encounter: First").contains("OwnerB: 100"))
        val default = analyzer.summaryText()
        assertTrue(default.contains("OwnerA 250"))
        assertTrue(default.contains("OwnerB 300"))
        assertTrue(default.contains("PetA 100"))
    }

    @Test
    fun duplicateAndShortNamesAreReportedWithoutQuestionMatching() {
        val analyzer = CombatLogAnalyzer()
        analyzer.record(
            damage(
                header("one", playerFlags, "Boss").copy(sourceGuid = "Player-1", sourceName = "Alex"),
                100
            )
        )
        analyzer.record(
            damage(
                header("two", playerFlags, "Boss").copy(sourceGuid = "Player-2", sourceName = "Alex"),
                200
            )
        )
        analyzer.record(damage(header("Al", playerFlags, "Boss"), 300))
        val result = analyzer.questionSummary()
        assertTrue(result.contains("Details for Al:"))
        assertTrue(result.contains("Details for Alex [Player-1]:"))
        assertTrue(result.contains("Details for Alex [Player-2]:"))
        assertEquals(analyzer.summaryText(), analyzer.summaryText(question = "Player-1"))
    }

    @Test
    fun explicitSelectionDistinguishesPullsAndDefaultIncludesAllScopes() {
        val analyzer = CombatLogAnalyzer()
        analyzer.record(damage(header("Outside", playerFlags, "Boss"), 10))
        analyzer.record(EncounterStartEvent("1", "Boss", "16", 20, "1"), "start-1")
        val firstId = analyzer.encounterOptions.single().id
        analyzer.record(damage(header("First", playerFlags, "Boss"), 100))
        analyzer.record(EncounterEndEvent("1", "Boss", "16", 20, false, 2000), "end-1")
        analyzer.record(EncounterStartEvent("1", "Boss", "16", 20, "1"), "start-2")
        analyzer.record(damage(header("Second", playerFlags, "Boss"), 200))
        val options = analyzer.encounterOptions
        assertEquals(EncounterOption(firstId, "Boss", "start-1", "end-1", false), options[0])
        assertEquals(EncounterOption(options[1].id, "Boss", "start-2", null, null), options[1])
        assertTrue(firstId != options[1].id)
        val first = analyzer.questionSummary(setOf(firstId))
        assertTrue(first.contains("First: 100"))
        assertFalse(first.contains("Second: 200"))
        assertFalse(first.contains("Outside: 10"))
        val all = analyzer.questionSummary()
        assertTrue(all.contains("First: 100"))
        assertTrue(all.contains("Second: 200"))
        assertTrue(all.contains("Outside: 10"))
        assertTrue(all.contains("showing 2 of 2 retained pulls"))
        assertTrue(all.contains("Open or interrupted"))
        assertEquals(all, analyzer.questionSummary(null))
    }

    @Test
    fun staleIdsNeverSelectAnotherPullAfterEvictionOrReset() {
        val analyzer = CombatLogAnalyzer(maxEncounters = 1)
        analyzer.record(EncounterStartEvent("1", null, "16", 20, "1"))
        val evicted = analyzer.encounterOptions.single().id
        analyzer.record(EncounterEndEvent("1", null, "16", 20, null, null))
        analyzer.record(EncounterStartEvent("1", "Next", "16", 20, "1"))
        val second = analyzer.encounterOptions.last().id
        analyzer.record(EncounterEndEvent("1", "Next", "16", 20, true, 1000))
        assertFailsWith<IllegalArgumentException> { analyzer.questionSummary(setOf(evicted)) }
        assertFailsWith<IllegalArgumentException> { analyzer.questionSummary(setOf(evicted), unlimited = true) }
        assertFailsWith<IllegalArgumentException> { analyzer.questionSummary(setOf(evicted, second)) }
        assertFailsWith<IllegalArgumentException> { analyzer.questionSummary(emptySet()) }
        assertTrue(analyzer.questionSummary().contains("1 pulls evicted since reset"))
        analyzer.reset()
        assertFailsWith<IllegalArgumentException> { analyzer.questionSummary(setOf(second)) }
        analyzer.record(EncounterStartEvent("1", "New", "16", 20, "1"))
        assertTrue(analyzer.encounterOptions.single().id > second)
        assertFailsWith<IllegalArgumentException> { analyzer.questionSummary(setOf(evicted)) }
    }

    @Test
    fun multiSelectionUsesObservationOrderAndDeduplicatesIds() {
        val analyzer = CombatLogAnalyzer()
        repeat(3) {
            analyzer.record(EncounterStartEvent("$it", "Boss $it", "16", 20, "1"))
            analyzer.record(damage(header("Player$it", playerFlags, "Boss"), 100L + it))
            analyzer.record(EncounterEndEvent("$it", "Boss $it", "16", 20, true, 1000))
        }
        val ids = analyzer.encounterOptions.map { it.id }
        val result = analyzer.questionSummary(linkedSetOf(ids[2], ids[0], ids[2]))
        assertTrue(result.contains("2 selected pulls only"))
        assertTrue(result.contains("showing 2 of 2 selected pulls; 0 omitted"))
        assertTrue(result.indexOf("Encounter: Boss 0") < result.indexOf("Encounter: Boss 2"))
        assertTrue(result.contains("Player0: 100"))
        assertTrue(result.contains("Player2: 102"))
        assertFalse(result.contains("Encounter: Boss 1"))
        assertFalse(result.contains("Player1: 101"))
        assertFalse(result.contains("Overall"))
        assertEquals(1, Regex("Encounter: Boss 2").findAll(result).count())
    }

    @Test
    fun summaryDisclosesEncounterAndTextTruncation() {
        val analyzer = CombatLogAnalyzer()
        repeat(22) {
            analyzer.record(EncounterStartEvent("$it", "Boss $it", "16", 20, "1"))
            analyzer.record(EncounterEndEvent("$it", "Boss $it", "16", 20, true, 1000))
        }
        assertTrue(analyzer.questionSummary().contains("showing 20 of 22 retained pulls"))
        val selected = analyzer.questionSummary(analyzer.encounterOptions.map { it.id }.reversed().toSet())
        assertTrue(selected.contains("showing 20 of 22 selected pulls; 2 omitted"))
        assertTrue(selected.contains("Encounter: Boss 0"))
        assertTrue(selected.contains("Encounter: Boss 19"))
        assertFalse(selected.contains("Encounter: Boss 20"))
        val full = analyzer.questionSummary(analyzer.encounterOptions.map { it.id }.toSet(), unlimited = true)
        assertTrue(full.contains("showing 22 of 22 selected pulls; 0 omitted"))
        assertTrue(full.contains("Encounter: Boss 21"))
        analyzer.record(damage(header("X".repeat(140_000), playerFlags, "Boss"), 10))
        val summary = analyzer.questionSummary()
        assertTrue(summary.length <= 128_000)
        assertTrue(summary.endsWith("[Summary truncated by 128000-character limit; remaining content omitted.]"))
    }

    @Test
    fun summaryDisclosesActorAndSpellLimits() {
        val analyzer = CombatLogAnalyzer()
        repeat(105) { analyzer.record(damage(header("Player$it", playerFlags, "Boss"), 100L + it)) }
        repeat(13) { analyzer.record(damage(header("Player104", playerFlags, "Boss"), 10L, "Spell$it")) }
        val summary = analyzer.questionSummary()
        assertTrue(summary.contains("Damage done (top 32 of 105):"))
        assertTrue(summary.contains("stored deaths/interrupts (showing 100 of 105):"))
        assertTrue(summary.contains("Actor details: showing 32 of 105"))
        assertTrue(summary.contains("Damage by spell (showing 12 of 14):"))
    }

    @Test
    fun unlimitedSelectionShowsAllRetainedRecordsAndActors() {
        val analyzer = CombatLogAnalyzer()
        analyzer.record(EncounterStartEvent("1", "Boss", "16", 20, "1"))
        repeat(105) { analyzer.record(damage(header("Player$it", playerFlags, "Boss"), 100L + it)) }
        repeat(13) { analyzer.record(damage(header("Player104", playerFlags, "Boss"), 10L, "Spell$it")) }
        repeat(501) {
            analyzer.record(
                SpellInterruptEvent(
                    header("Player104", playerFlags, "Boss"),
                    SpellPrefix("1", "Kick", 1),
                    "2",
                    "Cast$it",
                    1
                )
            )
            analyzer.record(UnitDiedEvent(header("Boss", 0, "Player104", playerFlags)), "death-$it")
        }
        val id = analyzer.encounterOptions.single().id
        val bounded = analyzer.questionSummary(setOf(id))
        assertTrue(bounded.contains("501 total observed, 500 stored, 100 shown; 1 omitted by source retention, 400 omitted by display limit"))
        assertFalse(bounded.contains("death-100"))
        val full = analyzer.questionSummary(setOf(id), unlimited = true)
        assertTrue(full.contains("Display limits: none; source retention limits still apply."))
        assertTrue(full.contains("Damage done (top 105 of 105):"))
        assertTrue(full.contains("stored deaths/interrupts (showing 105 of 105):"))
        assertTrue(full.contains("Actor details: showing 105 of 105"))
        assertTrue(full.contains("Damage by spell (showing 14 of 14):"))
        assertEquals(
            2,
            Regex("501 total observed, 500 stored, 500 shown; 1 omitted by source retention, 0 omitted by display limit").findAll(
                full
            ).count()
        )
        assertTrue(full.contains("death-499"))
        assertTrue(full.contains("Cast499"))
        assertFalse(full.contains("death-500"))
        assertFalse(full.contains("Cast500"))
    }

    @Test
    fun unlimitedSelectionBypassesCharacterLimitAndRejectsAllScope() {
        val analyzer = CombatLogAnalyzer()
        assertFailsWith<IllegalArgumentException> { analyzer.questionSummary(unlimited = true) }
        assertFailsWith<IllegalArgumentException> { analyzer.questionSummary(emptySet(), unlimited = true) }
        analyzer.record(EncounterStartEvent("1", "Boss", "16", 20, "1"))
        val longName = "X".repeat(130_000)
        analyzer.record(damage(header(longName, playerFlags, "Boss"), 10))
        val id = analyzer.encounterOptions.single().id
        val full = analyzer.questionSummary(setOf(id), unlimited = true)
        assertTrue(full.length > 128_000)
        assertTrue(full.contains("Details for $longName:"))
        assertFalse(full.contains("[Summary truncated"))
        assertFailsWith<IllegalArgumentException> { analyzer.questionSummary(setOf(id + 1), unlimited = true) }
    }

    @Test
    fun midLogVersionHeaderResetsAccumulatedCombatState() {
        val analyzer = CombatLogAnalyzer()
        analyzer.accept(
            CombatEvent(
                timestamp = "10/28 15:04:05.123",
                event = EncounterStartEvent(
                    encounterId = "1",
                    encounterName = "Previous encounter",
                    difficultyId = "16",
                    groupSize = 20,
                    instanceId = "1",
                ),
            ),
        )
        assertTrue(analyzer.hasOpenEncounter)

        analyzer.accept(
            CombatEvent(
                timestamp = "10/28 15:05:05.123",
                event = CombatLogVersionEvent(
                    formatVersion = 22,
                    advancedLogEnabled = true,
                    buildVersion = "12.0.0",
                    projectId = "1",
                ),
            ),
        )

        assertFalse(analyzer.hasOpenEncounter)
        assertEquals(1L, analyzer.eventCount)
        assertFalse(analyzer.summaryText().contains("Previous encounter"))
    }
}
