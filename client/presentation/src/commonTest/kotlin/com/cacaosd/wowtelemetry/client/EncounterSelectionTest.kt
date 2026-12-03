package com.cacaosd.wowtelemetry.client

import com.cacaosd.wowtelemetry.combatlog.EncounterOption
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EncounterSelectionTest {
    @Test
    fun togglesMultiplePullsAndReturnsToAllWhenCleared() {
        val first = toggleEncounterSelection(null, 1)
        assertEquals(setOf(1L), first)
        val both = toggleEncounterSelection(first, 2)
        assertEquals(setOf(1L, 2L), both)
        val second = toggleEncounterSelection(both, 1)
        assertEquals(setOf(2L), second)
        assertNull(toggleEncounterSelection(second, 2))
    }

    @Test
    fun selectionRequiresEveryPullToRemainAvailable() {
        val options = listOf(EncounterOption(1, "Boss", "start", null, null))
        assertTrue(encounterSelectionAvailable(null, options))
        assertTrue(encounterSelectionAvailable(setOf(1), options))
        assertFalse(encounterSelectionAvailable(setOf(1, 2), options))
    }
}
