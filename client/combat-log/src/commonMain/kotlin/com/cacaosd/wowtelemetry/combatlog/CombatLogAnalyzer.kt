package com.cacaosd.wowtelemetry.combatlog

import com.cacaosd.wowtelemetry.domain.AdvancedLoggingBlock
import com.cacaosd.wowtelemetry.domain.CharacterProfile
import com.cacaosd.wowtelemetry.domain.CombatEvent
import com.cacaosd.wowtelemetry.domain.CombatLogVersionEvent
import com.cacaosd.wowtelemetry.domain.CombatantInfoEvent
import com.cacaosd.wowtelemetry.domain.CommonHeader
import com.cacaosd.wowtelemetry.domain.DamageShieldEvent
import com.cacaosd.wowtelemetry.domain.EncounterEndEvent
import com.cacaosd.wowtelemetry.domain.EncounterStartEvent
import com.cacaosd.wowtelemetry.domain.EnvironmentalDamageEvent
import com.cacaosd.wowtelemetry.domain.HasCommonHeader
import com.cacaosd.wowtelemetry.domain.HasSpellPrefix
import com.cacaosd.wowtelemetry.domain.RangeDamageEvent
import com.cacaosd.wowtelemetry.domain.SpellAbsorbedEvent
import com.cacaosd.wowtelemetry.domain.SpellCastSuccessEvent
import com.cacaosd.wowtelemetry.domain.SpellDamageEvent
import com.cacaosd.wowtelemetry.domain.SpellHealEvent
import com.cacaosd.wowtelemetry.domain.SpellInstakillEvent
import com.cacaosd.wowtelemetry.domain.SpellInterruptEvent
import com.cacaosd.wowtelemetry.domain.SpellPeriodicDamageEvent
import com.cacaosd.wowtelemetry.domain.SpellPeriodicHealEvent
import com.cacaosd.wowtelemetry.domain.SpellSummonEvent
import com.cacaosd.wowtelemetry.domain.SwingDamageEvent
import com.cacaosd.wowtelemetry.domain.UnitDiedEvent

data class EncounterOption(
    val id: Long,
    val name: String?,
    val startTimestamp: String,
    val endTimestamp: String?,
    val success: Boolean?,
)

/**
 * Deterministic running statistics over processed combat events. Counts only party, raid and
 * own-character sources/targets. Not thread-safe; callers serialize access.
 *
 * Damage calculation uses the community standard formula:
 *   effectiveDamage = max(0, baseAmount + blocked + resisted - max(0, overkill))
 * SWING_DAMAGE_LANDED, *_SUPPORT, and DAMAGE_SPLIT events are excluded.
 *
 * Healing uses:
 *   effectiveHealing = max(0, amount - overheal)
 * plus non-excluded SPELL_ABSORBED shield amounts (excluding cheat-death and stagger mechanics).
 *
 * Pet damage, healing, and interrupts are attributed to their owner.
 */
class CombatLogAnalyzer(
    private val maxEncounters: Int = MAX_ENCOUNTERS,
) {
    private val petRegistry = PetRegistry()
    private val playerMap = LinkedHashMap<String, CombatPlayer>()
    private var localProfile: CharacterProfile? = null
    private var overall = Stats(petRegistry)
    private var unassociated = Stats(petRegistry)
    private val encounters = ArrayDeque<EncounterStats>()
    private var current: EncounterStats? = null
    private var nextEncounterId = 0L
    private var evictedEncounters = 0L

    fun setCharacterProfile(profile: CharacterProfile?) {
        localProfile = profile
        if (profile != null && profile.characterName.isNotBlank() && profile.characterClass.isNotBlank()) {
            for ((guid, player) in playerMap.entries.toList()) {
                if (player.name.equals(profile.characterName, ignoreCase = true) && player.className == null) {
                    playerMap[guid] = player.copy(className = profile.characterClass)
                }
            }
        }
    }

    val players: List<CombatPlayer>
        get() {
            val profName = localProfile?.characterName
            return playerMap.values.sortedWith(
                compareBy<CombatPlayer> { !(profName != null && it.name.equals(profName, ignoreCase = true)) }
                    .thenBy { it.name }
            )
        }

    fun reset() {
        petRegistry.clear()
        playerMap.clear()
        overall = Stats(petRegistry)
        unassociated = Stats(petRegistry)
        encounters.clear()
        current = null
        evictedEncounters = 0
    }

    fun accept(combatEvent: CombatEvent) {
        val event = combatEvent.event
        if (event is CombatLogVersionEvent) {
            reset()
        }

        learnMetadata(event)

        if (event is EncounterStartEvent) {
            overall.closeAttributionInterval()
            unassociated.closeAttributionInterval()
            current?.let(::archive)
            check(nextEncounterId < Long.MAX_VALUE) { "Encounter IDs exhausted" }
            current = EncounterStats(
                ++nextEncounterId,
                event.encounterName,
                event.encounterId,
                combatEvent.timestamp,
                event.groupSize,
                petRegistry
            )
        }
        overall.accept(combatEvent)
        current?.stats?.accept(combatEvent)
        if (current == null && event !is EncounterStartEvent && event !is EncounterEndEvent) {
            unassociated.accept(combatEvent)
        }
        if (event is EncounterEndEvent) {
            current?.let {
                it.endTimestamp = combatEvent.timestamp
                it.success = event.success
                it.durationMs = event.durationMs
                archive(it)
            }
            current = null
            overall.closeAttributionInterval()
            unassociated.closeAttributionInterval()
        }
    }

    val eventCount: Long get() = overall.eventCount

    val hasData: Boolean get() = eventCount > 0

    /** True between an `ENCOUNTER_START` and its `ENCOUNTER_END`. */
    val hasOpenEncounter: Boolean get() = current != null

    val firstTimestamp: String? get() = overall.firstTimestamp

    val lastTimestamp: String? get() = overall.lastTimestamp

    /** Retained pulls in observation order, including an open pull if present. */
    val encounterOptions: List<EncounterOption>
        get() = (encounters + listOfNotNull(current)).map {
            EncounterOption(it.selectionId, it.name, it.startTimestamp, it.endTimestamp, it.success)
        }

    /**
     * Compact narration text: only computed results, never raw log rows.
     * The legacy question argument is ignored; use questionSummary for explicit selection.
     */
    @Suppress("UNUSED_PARAMETER")
    fun summaryText(topN: Int = DEFAULT_TOP_N, question: String? = null): String {
        if (!hasData) return "No combat events have been processed yet."
        return buildString {
            appendLine("Events processed: ${formatNumber(overall.eventCount)} (${overall.firstTimestamp} to ${overall.lastTimestamp})")
            appendLine("Scope: party, raid and own-character units only.")
            overall.appendTo(this, topN, durationMs = null, indent = "")
            val all = encounters + listOfNotNull(current)
            if (all.isNotEmpty()) {
                appendLine("Encounters (${formatNumber(all.size.toLong())}, oldest first):")
                all.forEachIndexed { index, encounter ->
                    appendLine("${formatNumber(index.toLong() + 1)}. ${encounter.header()}")
                    encounter.stats.appendTo(this, ENCOUNTER_TOP_N, encounter.durationMs, indent = "   ")
                }
            }
        }.trimEnd()
    }

    /**
     * Summarizes all observed data, or exactly the selected retained pulls.
     * Empty selections and unknown IDs throw IllegalArgumentException. Unlimited output requires
     * an explicit selection and remains subject to source retention and missing log data.
     */
    fun questionSummary(encounterIds: Set<Long>? = null, unlimited: Boolean = false): String {
        require(!unlimited || !encounterIds.isNullOrEmpty()) {
            "Unlimited question summaries require a nonempty encounter selection"
        }
        val all = encounters + listOfNotNull(current)
        val selected = if (encounterIds == null) all else {
            require(encounterIds.isNotEmpty()) { "Encounter selection must not be empty" }
            val retainedIds = all.mapTo(HashSet()) { it.selectionId }
            val missingIds = (encounterIds - retainedIds).sorted()
            require(missingIds.isEmpty()) { "Unknown or expired encounter IDs: $missingIds" }
            all.filter { it.selectionId in encounterIds }
        }
        val displayed = if (unlimited) selected
        else if (encounterIds == null) selected.takeLast(QUESTION_MAX_ENCOUNTERS)
        else selected.take(QUESTION_MAX_ENCOUNTERS)
        val result = buildString {
            appendLine("Scope: ${if (encounterIds == null) "all observed data" else "${selected.size} selected pulls only"}; party, raid and own-character events only.")
            appendLine("Completeness: observed events only; missing log events and missing values cannot be inferred.")
            appendLine("Source retention: at most $MAX_LISTED death records and $MAX_LISTED interrupt records stored per group; total observed counts include records not stored.")
            if (unlimited) {
                appendLine("Display limits: none; source retention limits still apply.")
            } else {
                appendLine("Display limits: $QUESTION_TOP_N actors per ranking and detail list, $QUESTION_MAX_ACTORS roster actors, $QUESTION_DETAIL_N entries per detail, $QUESTION_MAX_RECORDS deaths and interrupts per group, $QUESTION_MAX_ENCOUNTERS encounters, $QUESTION_MAX_CHARS characters.")
            }
            if (encounterIds == null) {
                if (!hasData) appendLine("No combat events have been processed yet.")
                appendLine("Encounter groups: showing ${displayed.size} of ${all.size} retained pulls; ${all.size - displayed.size} omitted by display limit; $evictedEncounters pulls evicted since reset.")
                appendLine("Overall (includes events outside encounters and evicted pulls):")
                overall.appendFocused(this, unlimited, null, "  ", playerMap.values)
                appendLine("Unassociated events (outside observed encounters):")
                unassociated.appendFocused(this, unlimited, null, "  ", playerMap.values)
            } else {
                appendLine("Encounter groups: showing ${displayed.size} of ${selected.size} selected pulls; ${selected.size - displayed.size} omitted by display limit.")
            }
            if (displayed.isEmpty()) appendLine("No encounter pulls are retained.")
            for (encounter in displayed) {
                appendLine("Encounter: ${encounter.header()} [selection id ${encounter.selectionId}]")
                appendLine("  ${if (encounter.endTimestamp == null) "Open or interrupted; no end observed." else "End observed; log completeness is not guaranteed."}")
                encounter.stats.appendFocused(this, unlimited, encounter.durationMs, "  ", playerMap.values)
            }
        }
        val trimmed = result.trimEnd()
        val marker = "\n[Summary truncated by $QUESTION_MAX_CHARS-character limit; remaining content omitted.]"
        return if (unlimited || trimmed.length <= QUESTION_MAX_CHARS) trimmed
        else {
            val limit = QUESTION_MAX_CHARS - marker.length
            val lineEnd = trimmed.lastIndexOf('\n', limit)
            trimmed.take(if (lineEnd >= 0) lineEnd else 0) + marker
        }
    }

    private fun archive(encounter: EncounterStats) {
        encounters.addLast(encounter)
        while (encounters.size > maxEncounters) {
            encounters.removeFirst()
            evictedEncounters++
        }
    }

    private fun learnMetadata(event: Any?) {
        when (event) {
            is CombatantInfoEvent -> {
                val guid = event.playerGuid ?: return
                val specInfo = event.specId?.let { SPEC_MAP[it] }
                val current = playerMap[guid]
                val name = current?.name ?: petRegistry.guidToName[guid] ?: guid
                val className = specInfo?.className ?: current?.className ?: resolveClassFromProfile(name)
                val specName = specInfo?.specName ?: current?.specName
                playerMap[guid] = CombatPlayer(guid = guid, name = name, className = className, specName = specName)
            }

            is SpellSummonEvent -> {
                learnHeaderNames(event.header)
                if (isGroup(event.header.sourceFlags)) {
                    registerOwner(event.header.destGuid, event.header.sourceGuid)
                }
            }

            is SpellAbsorbedEvent -> {
                learnName(event.attackerGuid, event.attackerName)
                learnName(event.defenderGuid, event.defenderName)
                learnName(event.absorberGuid, event.absorberName)
            }

            else -> {
                if (event is HasCommonHeader) {
                    learnHeaderNames(event.header)
                    val block = extractAdvancedBlock(event)
                    val infoGuid = block?.infoGuid
                    if (infoGuid != null && block.ownerGuid != null) {
                        val flags = when (infoGuid) {
                            event.header.sourceGuid -> event.header.sourceFlags
                            event.header.destGuid -> event.header.destFlags
                            else -> null
                        }
                        if (isGroup(flags) && !isPlayer(flags)) registerOwner(infoGuid, block.ownerGuid)
                    }

                    val sourceGuid = event.header.sourceGuid
                    val sourceFlags = event.header.sourceFlags
                    val srcName = event.header.sourceName
                    if (sourceGuid != null && isPlayer(sourceFlags) && isGroup(sourceFlags)) {
                        trackPlayer(
                            guid = sourceGuid,
                            name = srcName,
                            spellName = (event as? HasSpellPrefix)?.spell?.spellName
                        )
                    }

                    val destGuid = event.header.destGuid
                    val destName = event.header.destName
                    val destFlags = event.header.destFlags
                    if (destGuid != null && isPlayer(destFlags) && isGroup(destFlags)) {
                        trackPlayer(
                            guid = destGuid,
                            name = destName,
                            spellName = null
                        )
                    }
                }
            }
        }
    }

    private fun trackPlayer(guid: String, name: String?, spellName: String?) {
        val current = playerMap[guid]
        val resolvedName = name ?: current?.name ?: petRegistry.guidToName[guid] ?: guid
        var className = current?.className
        val specName = current?.specName

        if (className == null && spellName != null) {
            className = SPELL_TO_CLASS[spellName]
        }
        if (className == null) {
            className = resolveClassFromProfile(resolvedName)
        }

        playerMap[guid] = CombatPlayer(
            guid = guid,
            name = resolvedName,
            className = className,
            specName = specName,
        )
    }

    private fun resolveClassFromProfile(name: String): String? {
        val profile = localProfile ?: return null
        return if (profile.characterName.isNotBlank() && profile.characterName.equals(name, ignoreCase = true)) {
            profile.characterClass.takeIf { it.isNotBlank() }
        } else null
    }

    private fun registerOwner(petGuid: String?, ownerGuid: String?) {
        if (petGuid == null || ownerGuid == null) return
        if (ownerGuid == petGuid || ownerGuid.isEmpty() || ownerGuid == "0000000000000000" || ownerGuid == "0x0") return
        val existing = petRegistry.petToOwner[petGuid]
        if (existing != ownerGuid) {
            petRegistry.registerOwner(petGuid, ownerGuid)
            overall.reassignPet(petGuid, ownerGuid)
            current?.stats?.reassignPet(petGuid, ownerGuid)
            unassociated.reassignPet(petGuid, ownerGuid)
        }
    }

    private fun learnName(guid: String?, name: String?) {
        if (guid.isNullOrBlank() || name.isNullOrBlank()) return
        val old = petRegistry.guidToName[guid]
        if (old != name) {
            petRegistry.learnName(guid, name)
            overall.onNameLearned(guid, name)
            current?.stats?.onNameLearned(guid, name)
            unassociated.onNameLearned(guid, name)
            val p = playerMap[guid]
            if (p != null && (p.name == guid || p.name != name)) {
                val cls = p.className ?: resolveClassFromProfile(name)
                playerMap[guid] = p.copy(name = name, className = cls)
            }
        }
    }

    private fun learnHeaderNames(header: CommonHeader) {
        learnName(header.sourceGuid, header.sourceName)
        learnName(header.destGuid, header.destName)
    }

    private fun extractAdvancedBlock(event: Any?): AdvancedLoggingBlock? = when (event) {
        is SpellDamageEvent -> event.advancedBlock
        is SpellPeriodicDamageEvent -> event.advancedBlock
        is RangeDamageEvent -> event.advancedBlock
        is DamageShieldEvent -> event.advancedBlock
        is SwingDamageEvent -> event.advancedBlock
        is SpellCastSuccessEvent -> event.advancedBlock
        is SpellHealEvent -> event.advancedBlock
        is SpellPeriodicHealEvent -> event.advancedBlock
        else -> null
    }

    private class PetRegistry {
        val guidToName = HashMap<String, String>()
        val petToOwner = HashMap<String, String>()

        fun clear() {
            guidToName.clear()
            petToOwner.clear()
        }

        fun learnName(guid: String, name: String) {
            guidToName[guid] = name
        }

        fun registerOwner(petGuid: String, ownerGuid: String) {
            petToOwner[petGuid] = ownerGuid
        }
    }

    private class EncounterStats(
        val selectionId: Long,
        val name: String?,
        val id: String?,
        val startTimestamp: String,
        val groupSize: Long?,
        petRegistry: PetRegistry,
    ) {
        val stats = Stats(petRegistry)
        var endTimestamp: String? = null
        var success: Boolean? = null
        var durationMs: Long? = null

        fun header(): String = buildString {
            append(name ?: "Unknown encounter")
            id?.let { append(" (id $it)") }
            append(" from $startTimestamp")
            append(endTimestamp?.let { " to $it" } ?: " (still running or incomplete)")
            append(
                when (success) {
                    true -> ", kill"
                    false -> ", wipe"
                    null -> if (endTimestamp != null) ", result unknown" else ""
                }
            )
            durationMs?.let { append(", duration ${formatDuration(it)}") }
            groupSize?.let { append(", group size ${formatNumber(it)}") }
        }
    }

    private class Stats(private val petRegistry: PetRegistry) {
        var eventCount = 0L
        var firstTimestamp: String? = null
        var lastTimestamp: String? = null
        val damageDone = HashMap<String, Long>()
        val damageTaken = HashMap<String, Long>()
        val healingDone = HashMap<String, Long>()
        val spellDamage = HashMap<String, Long>()
        val deaths = ArrayList<String>()
        private val deathActors = ArrayList<Actor>()
        var deathCount = 0L
        val interrupts = ArrayList<String>()
        var interruptCount = 0L

        private data class Actor(
            val guid: String?,
            val name: String?,
            val player: Boolean,
            val owner: String?,
            val interval: Int
        )

        private var attributionInterval = 0
        private val initiallyUnresolvedOwners = HashMap<Pair<String, Int>, String>()
        private val interruptActors = ArrayList<Actor>()

        private fun actor(guid: String?, name: String?, flags: Long?): Actor =
            Actor(
                guid,
                name,
                isPlayer(flags),
                if (isPlayer(flags)) null else guid?.let { petRegistry.petToOwner[it] },
                attributionInterval
            )

        fun closeAttributionInterval() {
            attributionInterval++
            unownedPetDamage.clear()
            unownedPetSpells.clear()
            unownedPetHealing.clear()
        }

        private val focusedDamage = HashMap<Pair<Actor, String>, Long>()
        private val focusedDamageTargets = HashMap<Pair<Actor, String>, Long>()
        private val focusedHealing = HashMap<Pair<Actor, String>, Long>()
        private val focusedHealingTargets = HashMap<Pair<Actor, String>, Long>()
        private val focusedShields = HashMap<Pair<Actor, String>, Long>()
        private val focusedShieldTargets = HashMap<Pair<Actor, String>, Long>()
        private val focusedTaken = HashMap<Pair<Actor, String>, Long>()
        private var missingAmounts = 0L

        private val unownedPetDamage = HashMap<String, Long>()
        private val unownedPetSpells = HashMap<String, HashMap<String, Long>>()
        private val unownedPetHealing = HashMap<String, Long>()
        private val lastFatalHit = HashMap<String, String>()

        fun accept(combatEvent: CombatEvent) {
            eventCount++
            if (firstTimestamp == null) firstTimestamp = combatEvent.timestamp
            lastTimestamp = combatEvent.timestamp
            when (val e = combatEvent.event) {
                is SpellDamageEvent -> {
                    if (e.baseAmount == null) missingAmounts++
                    val eff = calculateEffectiveDamage(e.baseAmount, e.blocked, e.resisted, e.overkill)
                    damage(combatEvent.timestamp, e.header, eff, e.spell.spellName, e.overkill, e.baseAmount != null)
                }

                is SpellPeriodicDamageEvent -> {
                    if (e.baseAmount == null) missingAmounts++
                    val eff = calculateEffectiveDamage(e.baseAmount, e.blocked, e.resisted, e.overkill)
                    damage(combatEvent.timestamp, e.header, eff, e.spell.spellName, e.overkill, e.baseAmount != null)
                }

                is RangeDamageEvent -> {
                    if (e.baseAmount == null) missingAmounts++
                    val eff = calculateEffectiveDamage(e.baseAmount, e.blocked, e.resisted, e.overkill)
                    damage(combatEvent.timestamp, e.header, eff, e.spell.spellName, e.overkill, e.baseAmount != null)
                }

                is DamageShieldEvent -> {
                    if (e.baseAmount == null) missingAmounts++
                    val eff = calculateEffectiveDamage(e.baseAmount, e.blocked, e.resisted, e.overkill)
                    damage(combatEvent.timestamp, e.header, eff, e.spell.spellName, e.overkill, e.baseAmount != null)
                }

                is SwingDamageEvent -> {
                    if (e.baseAmount == null) missingAmounts++
                    val eff = calculateEffectiveDamage(e.baseAmount, e.blocked, e.resisted, e.overkill)
                    damage(combatEvent.timestamp, e.header, eff, "Melee", e.overkill, e.baseAmount != null)
                }

                is EnvironmentalDamageEvent -> {
                    if (e.baseAmount == null) missingAmounts++
                    val eff = calculateEffectiveDamage(e.baseAmount, e.blocked, e.resisted, e.overkill)
                    environmentalDamage(
                        combatEvent.timestamp,
                        e.header,
                        eff,
                        e.environmentalType ?: "Environmental",
                        e.overkill,
                        e.baseAmount != null
                    )
                }

                is SpellHealEvent -> {
                    val amount = e.amount
                    val overheal = e.overheal
                    if (amount == null || overheal == null) missingAmounts++
                    val eff = if (amount != null && overheal != null) maxOf(0L, amount - overheal) else 0L
                    heal(
                        e.header.sourceGuid,
                        e.header.sourceName,
                        e.header.sourceFlags,
                        eff,
                        e.spell.spellName,
                        e.header.destName,
                        false,
                        amount != null && overheal != null
                    )
                }

                is SpellPeriodicHealEvent -> {
                    val amount = e.amount
                    val overheal = e.overheal
                    if (amount == null || overheal == null) missingAmounts++
                    val eff = if (amount != null && overheal != null) maxOf(0L, amount - overheal) else 0L
                    heal(
                        e.header.sourceGuid,
                        e.header.sourceName,
                        e.header.sourceFlags,
                        eff,
                        e.spell.spellName,
                        e.header.destName,
                        false,
                        amount != null && overheal != null
                    )
                }

                is SpellAbsorbedEvent -> absorb(e)
                is SpellInterruptEvent -> interrupt(combatEvent.timestamp, e)
                is SpellInstakillEvent -> instakill(combatEvent.timestamp, e)
                is UnitDiedEvent -> death(combatEvent.timestamp, e.header)
                else -> Unit
            }
        }

        private fun damage(
            timestamp: String,
            header: CommonHeader,
            effectiveDamage: Long,
            spellName: String?,
            overkill: Long?,
            amountKnown: Boolean
        ) {
            val spell = spellName?.takeIf { it.isNotBlank() } ?: "Unknown spell"
            val destGuid = header.destGuid

            if (destGuid != null && isPlayer(header.destFlags) && isGroup(header.destFlags)) {
                if (overkill != null && overkill >= 0L) {
                    val killer = header.sourceName ?: (header.sourceGuid?.let { petRegistry.guidToName[it] })
                    ?: header.sourceGuid ?: UNKNOWN
                    lastFatalHit[destGuid] = "$timestamp $killer - $spell"
                }
            }

            if (!amountKnown || effectiveDamage <= 0L) return

            if (isGroup(header.sourceFlags)) {
                val actor = actor(header.sourceGuid, header.sourceName, header.sourceFlags)
                focusedDamage.merge(actor to spell, effectiveDamage, Long::plus)
                focusedDamageTargets.merge(actor to (header.destName?.takeIf { it.isNotBlank() }
                    ?: header.destGuid?.takeIf { it.isNotBlank() } ?: "Unknown target"), effectiveDamage, Long::plus)
                val sourceGuid = header.sourceGuid
                val sourceName = header.sourceName
                val sourceFlags = header.sourceFlags

                if (isPlayer(sourceFlags)) {
                    val source = sourceName ?: (sourceGuid?.let { petRegistry.guidToName[it] }) ?: sourceGuid ?: UNKNOWN
                    damageDone.merge(source, effectiveDamage, Long::plus)
                    spellDamage.merge("$source - $spell", effectiveDamage, Long::plus)
                } else {
                    val ownerGuid = sourceGuid?.let { petRegistry.petToOwner[it] }
                    if (ownerGuid != null) {
                        val ownerName = petRegistry.guidToName[ownerGuid] ?: ownerGuid
                        damageDone.merge(ownerName, effectiveDamage, Long::plus)
                        spellDamage.merge("$ownerName - $spell", effectiveDamage, Long::plus)
                    } else {
                        val petName = sourceName ?: petRegistry.guidToName[sourceGuid] ?: sourceGuid ?: UNKNOWN
                        damageDone.merge(petName, effectiveDamage, Long::plus)
                        spellDamage.merge("$petName - $spell", effectiveDamage, Long::plus)
                        if (sourceGuid != null) {
                            unownedPetDamage.merge(sourceGuid, effectiveDamage, Long::plus)
                            unownedPetSpells.getOrPut(sourceGuid) { HashMap() }
                                .merge(spell, effectiveDamage, Long::plus)
                        }
                    }
                }
            }

            if (isGroup(header.destFlags)) {
                val actor = actor(header.destGuid, header.destName, header.destFlags)
                focusedTaken.merge(actor to spell, effectiveDamage, Long::plus)
                val target = header.destName ?: (header.destGuid?.let { petRegistry.guidToName[it] }) ?: header.destGuid
                ?: UNKNOWN
                damageTaken.merge(target, effectiveDamage, Long::plus)
            }
        }

        private fun environmentalDamage(
            timestamp: String,
            header: CommonHeader,
            effectiveDamage: Long,
            hazard: String,
            overkill: Long?,
            amountKnown: Boolean,
        ) {
            val destGuid = header.destGuid
            if (destGuid != null && isPlayer(header.destFlags) && isGroup(header.destFlags)) {
                if (overkill != null && overkill >= 0L) {
                    lastFatalHit[destGuid] = "$timestamp $hazard"
                }
            }

            if (!amountKnown || effectiveDamage <= 0L) return

            if (isGroup(header.destFlags)) {
                val actor = actor(header.destGuid, header.destName, header.destFlags)
                focusedTaken.merge(actor to hazard, effectiveDamage, Long::plus)
                val target = header.destName ?: (header.destGuid?.let { petRegistry.guidToName[it] }) ?: header.destGuid
                ?: UNKNOWN
                damageTaken.merge(target, effectiveDamage, Long::plus)
            }
        }

        private fun heal(
            sourceGuid: String?,
            sourceName: String?,
            sourceFlags: Long?,
            effectiveHealing: Long,
            spellName: String?,
            targetName: String?,
            shield: Boolean,
            amountKnown: Boolean,
        ) {
            if (!amountKnown || !isGroup(sourceFlags) || effectiveHealing <= 0L) return

            val actor = actor(sourceGuid, sourceName, sourceFlags)
            val spells = if (shield) focusedShields else focusedHealing
            val targets = if (shield) focusedShieldTargets else focusedHealingTargets
            spells.merge(actor to (spellName?.takeIf { it.isNotBlank() } ?: "Unknown spell"),
                effectiveHealing,
                Long::plus)
            targets.merge(actor to (targetName?.takeIf { it.isNotBlank() } ?: "Unknown target"),
                effectiveHealing,
                Long::plus)
            if (isPlayer(sourceFlags)) {
                val source = sourceName ?: (sourceGuid?.let { petRegistry.guidToName[it] }) ?: sourceGuid ?: UNKNOWN
                healingDone.merge(source, effectiveHealing, Long::plus)
            } else {
                val ownerGuid = sourceGuid?.let { petRegistry.petToOwner[it] }
                if (ownerGuid != null) {
                    val ownerName = petRegistry.guidToName[ownerGuid] ?: ownerGuid
                    healingDone.merge(ownerName, effectiveHealing, Long::plus)
                } else {
                    val petName =
                        sourceName ?: (sourceGuid?.let { petRegistry.guidToName[it] }) ?: sourceGuid ?: UNKNOWN
                    healingDone.merge(petName, effectiveHealing, Long::plus)
                    if (sourceGuid != null) {
                        unownedPetHealing.merge(sourceGuid, effectiveHealing, Long::plus)
                    }
                }
            }
        }

        private fun absorb(event: SpellAbsorbedEvent) {
            val shieldSpellId = event.shieldSpellId
            if (shieldSpellId != null && shieldSpellId in HEALING_EXCLUSION_SPELL_IDS) return
            val amount = event.amount
            if (amount == null) {
                missingAmounts++
                return
            }
            if (amount <= 0L) return
            heal(
                event.absorberGuid,
                event.absorberName,
                event.absorberFlags,
                amount,
                event.shieldSpellName,
                event.defenderName,
                true,
                true
            )
        }

        private fun interrupt(timestamp: String, event: SpellInterruptEvent) {
            if (!isGroup(event.header.sourceFlags)) return
            interruptCount++
            if (interrupts.size < MAX_LISTED) {
                val sourceGuid = event.header.sourceGuid
                val sourceName = event.header.sourceName
                val sourceFlags = event.header.sourceFlags
                interruptActors += actor(sourceGuid, sourceName, sourceFlags)

                val source = if (isPlayer(sourceFlags)) {
                    sourceName ?: (sourceGuid?.let { petRegistry.guidToName[it] }) ?: sourceGuid ?: UNKNOWN
                } else {
                    val ownerGuid = sourceGuid?.let { petRegistry.petToOwner[it] }
                    if (ownerGuid != null) {
                        val ownerName = petRegistry.guidToName[ownerGuid] ?: ownerGuid
                        val petName = sourceName ?: petRegistry.guidToName[sourceGuid]
                        if (petName != null && petName != ownerName) {
                            "$ownerName ($petName)"
                        } else {
                            ownerName
                        }
                    } else {
                        sourceName ?: (sourceGuid?.let { petRegistry.guidToName[it] }) ?: sourceGuid ?: UNKNOWN
                    }
                }

                val target =
                    event.header.destName ?: (event.header.destGuid?.let { petRegistry.guidToName[it] }) ?: UNKNOWN
                val interruptedSpell = event.interruptedSpellName ?: "unknown spell"
                val withSpell = event.spell.spellName ?: "unknown spell"
                interrupts += "$timestamp $source interrupted $target's $interruptedSpell with $withSpell"
            }
        }

        private fun instakill(timestamp: String, event: SpellInstakillEvent) {
            val targetGuid = event.header.destGuid
            if (targetGuid != null && isPlayer(event.header.destFlags) && isGroup(event.header.destFlags)) {
                val killer = event.header.sourceName ?: (event.header.sourceGuid?.let { petRegistry.guidToName[it] })
                ?: event.header.sourceGuid ?: UNKNOWN
                val spell = event.spell.spellName ?: "Instakill"
                lastFatalHit[targetGuid] = "$timestamp $killer - $spell"
            }
        }

        private fun death(timestamp: String, header: CommonHeader) {
            val flags = header.destFlags ?: return
            if (!isGroup(flags) || flags and TYPE_PLAYER == 0L) return
            deathCount++
            val fatalCause = header.destGuid?.let { lastFatalHit.remove(it) }
            if (deaths.size < MAX_LISTED) {
                val targetName =
                    header.destName ?: (header.destGuid?.let { petRegistry.guidToName[it] }) ?: header.destGuid
                    ?: UNKNOWN
                val entry = if (fatalCause != null) {
                    "$timestamp $targetName (earlier overkill or instakill observed: $fatalCause; cause not confirmed)"
                } else {
                    "$timestamp $targetName"
                }
                deaths += entry
                deathActors += actor(header.destGuid, header.destName, header.destFlags)
            }
        }

        fun reassignPet(petGuid: String, ownerGuid: String) {
            initiallyUnresolvedOwners.getOrPut(petGuid to attributionInterval) { ownerGuid }
            val pendingDmg = unownedPetDamage.remove(petGuid)
            val petName = petRegistry.guidToName[petGuid] ?: petGuid
            val ownerName = petRegistry.guidToName[ownerGuid] ?: ownerGuid

            if (pendingDmg != null && pendingDmg > 0L) {
                val curDmg = damageDone[petName] ?: 0L
                if (curDmg <= pendingDmg) {
                    damageDone.remove(petName)
                } else {
                    damageDone[petName] = curDmg - pendingDmg
                }
                damageDone.merge(ownerName, pendingDmg, Long::plus)
            }

            val pendingSpells = unownedPetSpells.remove(petGuid)
            if (pendingSpells != null) {
                for ((spell, amt) in pendingSpells) {
                    val petKey = "$petName - $spell"
                    val cur = spellDamage[petKey] ?: 0L
                    if (cur <= amt) {
                        spellDamage.remove(petKey)
                    } else {
                        spellDamage[petKey] = cur - amt
                    }
                    spellDamage.merge("$ownerName - $spell", amt, Long::plus)
                }
            }

            val pendingHeal = unownedPetHealing.remove(petGuid)
            if (pendingHeal != null && pendingHeal > 0L) {
                val curHeal = healingDone[petName] ?: 0L
                if (curHeal <= pendingHeal) {
                    healingDone.remove(petName)
                } else {
                    healingDone[petName] = curHeal - pendingHeal
                }
                healingDone.merge(ownerName, pendingHeal, Long::plus)
            }
        }

        fun onNameLearned(guid: String, name: String) {
            if (guid == name) return
            migrateKey(damageDone, guid, name)
            migrateKey(damageTaken, guid, name)
            migrateKey(healingDone, guid, name)

            val keysToMigrate = spellDamage.keys.filter { it.startsWith("$guid - ") }
            for (oldKey in keysToMigrate) {
                val amt = spellDamage.remove(oldKey) ?: continue
                val newKey = name + oldKey.substring(guid.length)
                spellDamage.merge(newKey, amt, Long::plus)
            }
        }

        private fun migrateKey(map: HashMap<String, Long>, from: String, to: String) {
            val value = map.remove(from) ?: return
            map.merge(to, value, Long::plus)
        }

        private fun resolveActor(actor: Actor, creditOwner: Boolean): String {
            val owner = if (creditOwner && !actor.player) {
                actor.owner ?: actor.guid?.let { initiallyUnresolvedOwners[it to actor.interval] }
            } else null
            if (owner != null) return petRegistry.guidToName[owner] ?: owner
            val name = actor.guid?.let { petRegistry.guidToName[it] } ?: actor.name?.takeIf { it.isNotBlank() }
            ?: actor.guid?.takeIf { it.isNotBlank() } ?: "Unknown actor"
            return if (creditOwner && !actor.player) "$name (owner unresolved)" else name
        }

        private fun actorGuid(actor: Actor, creditOwner: Boolean): String? =
            (if (creditOwner && !actor.player) actor.owner
                ?: actor.guid?.let { initiallyUnresolvedOwners[it to actor.interval] } else null)
                ?: actor.guid?.takeIf { it.isNotBlank() }

        private fun actorIdentity(actor: Actor, creditOwner: Boolean): String =
            actorGuid(actor, creditOwner) ?: actor.name ?: "Unknown actor"

        private fun resolved(
            map: Map<Pair<Actor, String>, Long>,
            creditOwner: Boolean,
            label: (Actor, Boolean) -> String,
        ): Map<Pair<String, String>, Long> {
            val result = HashMap<Pair<String, String>, Long>()
            for ((key, amount) in map) {
                result.merge(label(key.first, creditOwner) to key.second, amount, Long::plus)
            }
            return result
        }

        fun appendFocused(
            out: StringBuilder,
            unlimited: Boolean,
            durationMs: Long?,
            indent: String,
            players: Collection<CombatPlayer>
        ) {
            val actorLimit = if (unlimited) Int.MAX_VALUE else QUESTION_TOP_N
            val rosterLimit = if (unlimited) Int.MAX_VALUE else QUESTION_MAX_ACTORS
            val detailLimit = if (unlimited) Int.MAX_VALUE else QUESTION_DETAIL_N
            val recordLimit = if (unlimited) Int.MAX_VALUE else QUESTION_MAX_RECORDS
            val outgoing = listOf(
                focusedDamage,
                focusedDamageTargets,
                focusedHealing,
                focusedHealingTargets,
                focusedShields,
                focusedShieldTargets
            )
            val identities = HashMap<String, MutableSet<String>>()
            fun addIdentity(actor: Actor, credit: Boolean) {
                val name = resolveActor(actor, credit).removeSuffix(" (owner unresolved)")
                identities.getOrPut(name.lowercase()) { HashSet() }.add(actorIdentity(actor, credit))
            }
            outgoing.forEach { map -> map.keys.forEach { addIdentity(it.first, true) } }
            focusedTaken.keys.forEach { addIdentity(it.first, false) }
            interruptActors.forEach { addIdentity(it, true) }
            deathActors.forEach { addIdentity(it, false) }
            players.forEach { identities.getOrPut(it.name.lowercase()) { HashSet() }.add(it.guid) }
            fun label(actor: Actor, credit: Boolean): String {
                val name = resolveActor(actor, credit)
                val base = name.removeSuffix(" (owner unresolved)")
                return if ((identities[base.lowercase()]?.size ?: 0) > 1) "$name [${
                    actorIdentity(
                        actor,
                        credit
                    )
                }]" else name
            }

            val damage = resolved(focusedDamage, true, ::label)
            val damageTargets = resolved(focusedDamageTargets, true, ::label)
            val healing = resolved(focusedHealing, true, ::label)
            val healingTargets = resolved(focusedHealingTargets, true, ::label)
            val shields = resolved(focusedShields, true, ::label)
            val shieldTargets = resolved(focusedShieldTargets, true, ::label)
            val taken = resolved(focusedTaken, false, ::label)
            val maps = listOf(damage, healing, shields, taken)
            val observedActors = (
                    maps.flatMap { map -> map.keys.map { it.first } } +
                            interruptActors.map { label(it, true) } +
                            deathActors.map { label(it, false) }
                    ).distinct().sorted()
            val listedActors = observedActors.take(rosterLimit)
            out.appendLine("${indent}Events: ${formatNumber(eventCount)} (${firstTimestamp ?: "unknown"} to ${lastTimestamp ?: "unknown"}).")
            out.appendLine("${indent}Metrics use observed effective amounts; healing and shields are separate. Missing metrics are not zero.")
            out.appendLine(
                "${indent}Actors with recorded metrics or stored deaths/interrupts (showing ${listedActors.size} of ${observedActors.size}): ${
                    listedActors.joinToString(
                        "; "
                    ).ifEmpty { "none observed" }
                }."
            )
            if (missingAmounts > 0) out.appendLine("${indent}Events with missing amounts: ${formatNumber(missingAmounts)}; totals may be incomplete.")
            fun ranking(label: String, map: Map<Pair<String, String>, Long>, rate: Boolean) {
                val totals = map.entries.groupBy({ it.key.first }, { it.value }).mapValues { it.value.sum() }
                if (totals.isEmpty()) {
                    out.appendLine("$indent$label: not observed.")
                    return
                }
                val ordered =
                    totals.entries.sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key })
                val total = totals.values.sum()
                out.appendLine("$indent$label (top ${minOf(actorLimit, ordered.size)} of ${ordered.size}):")
                ordered.take(actorLimit).forEach { (name, value) ->
                    out.appendLine(
                        "$indent  $name: ${formatNumber(value)}${
                            rateText(
                                value,
                                if (rate) durationMs else null
                            )
                        }; ${percent(value, total)} of observed $label"
                    )
                }
            }
            ranking("Damage done", damage, true)
            ranking("Effective healing excluding shields", healing, true)
            ranking("Shield healing", shields, true)
            ranking("Damage taken", taken, false)

            val actors = maps.flatMap { map ->
                map.entries.groupBy({ it.key.first }, { it.value }).mapValues { it.value.sum() }.entries
                    .sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key })
                    .map { it.key }
            }.distinct()
            val detailActors = actors.take(actorLimit)
            out.appendLine("${indent}Actor details: showing ${detailActors.size} of ${actors.size} actors with amounts.")
            fun details(actor: String, label: String, map: Map<Pair<String, String>, Long>) {
                val entries = map.filterKeys { it.first == actor }.entries
                    .sortedWith(compareByDescending<Map.Entry<Pair<String, String>, Long>> { it.value }.thenBy { it.key.second })
                if (entries.isEmpty()) return
                val total = entries.sumOf { it.value }
                val displayed = entries.take(detailLimit)
                out.appendLine(
                    "$indent  $label (showing ${displayed.size} of ${entries.size}): " +
                            displayed.joinToString("; ") {
                                "${it.key.second} ${formatNumber(it.value)} (${
                                    percent(
                                        it.value,
                                        total
                                    )
                                })"
                            })
            }
            for (actor in detailActors) {
                out.appendLine("${indent}Details for $actor:")
                fun actorTotal(label: String, map: Map<Pair<String, String>, Long>) {
                    val entries = map.filterKeys { it.first == actor }
                    if (entries.isNotEmpty()) {
                        val total = entries.values.sum()
                        out.appendLine("$indent  $label: ${formatNumber(total)}${rateText(total, durationMs)}")
                    }
                }
                actorTotal("Damage done", damage)
                actorTotal("Effective healing excluding shields", healing)
                actorTotal("Shield healing", shields)
                actorTotal("Damage taken", taken)
                details(actor, "Damage by spell", damage)
                details(actor, "Damage by target", damageTargets)
                details(actor, "Healing excluding shields by spell", healing)
                details(actor, "Healing excluding shields by target", healingTargets)
                details(actor, "Shield healing by spell", shields)
                details(actor, "Shield healing by target", shieldTargets)
                details(actor, "Damage taken by spell", taken)
            }
            appendDeaths(out, recordLimit, indent, "Player deaths (observed evidence, not confirmed causes)")
            if (interruptCount > 0) {
                val indices = interrupts.indices.take(recordLimit)
                out.appendLine("${indent}Interrupts (${formatNumber(interruptCount)} total observed, ${interrupts.size} stored, ${indices.size} shown; ${interruptCount - interrupts.size} omitted by source retention, ${interrupts.size - indices.size} omitted by display limit):")
                indices.forEach { out.appendLine("$indent  - ${interrupts[it]}") }
            }
        }

        fun appendDeaths(out: StringBuilder, recordLimit: Int, indent: String, label: String) {
            if (deathCount == 0L) return
            val indices = deaths.indices.take(recordLimit)
            out.appendLine("$indent$label (${formatNumber(deathCount)} total observed, ${deaths.size} stored, ${indices.size} shown; ${deathCount - deaths.size} omitted by source retention, ${deaths.size - indices.size} omitted by display limit):")
            indices.forEach { out.appendLine("$indent  - ${deaths[it]}") }
        }

        fun appendTo(out: StringBuilder, topN: Int, durationMs: Long?, indent: String) {
            if (missingAmounts > 0) out.appendLine("${indent}Events with missing amounts: ${formatNumber(missingAmounts)}; excluded from totals.")
            out.appendTop("${indent}Damage done", damageDone, topN, durationMs)
            if (durationMs == null) out.appendTop("${indent}Top spells by damage", spellDamage, topN, null)
            out.appendTop("${indent}Effective healing", healingDone, topN, durationMs)
            out.appendTop("${indent}Damage taken", damageTaken, topN, null)
            out.appendList("${indent}Player deaths", deaths, deathCount, topN * 2, indent)
            out.appendList("${indent}Interrupts", interrupts, interruptCount, topN * 2, indent)
        }
    }

    companion object {
        const val DEFAULT_TOP_N = 8
        private const val ENCOUNTER_TOP_N = 5
        private const val MAX_ENCOUNTERS = 50
        private const val MAX_LISTED = 500
        const val QUESTION_MAX_ENCOUNTERS = 20
        private const val QUESTION_MAX_ACTORS = 100
        private const val QUESTION_TOP_N = 32
        private const val QUESTION_DETAIL_N = 12
        private const val QUESTION_MAX_RECORDS = 100
        private const val QUESTION_MAX_CHARS = 128_000
        private const val UNKNOWN = "Unknown"
        private const val AFFILIATION_GROUP_MASK = 0x7L
        private const val TYPE_PLAYER = 0x400L

        private val HEALING_EXCLUSION_SPELL_IDS = setOf("114556", "31850", "31230", "115069")

        private fun isGroup(flags: Long?): Boolean = flags != null && flags and AFFILIATION_GROUP_MASK != 0L

        private fun isPlayer(flags: Long?): Boolean = flags != null && flags and TYPE_PLAYER != 0L

        private fun calculateEffectiveDamage(
            baseAmount: Long?,
            blocked: Long?,
            resisted: Long?,
            overkill: Long?
        ): Long {
            val base = baseAmount ?: return 0L
            val blk = blocked ?: 0L
            val res = resisted ?: 0L
            val over = if (overkill != null && overkill > 0L) overkill else 0L
            return maxOf(0L, base + blk + res - over)
        }

        private fun StringBuilder.appendTop(label: String, totals: Map<String, Long>, topN: Int, durationMs: Long?) {
            if (totals.isEmpty()) return
            val top = totals.entries.sortedByDescending { it.value }.take(topN)
            append(label).append(" (top ${formatNumber(top.size.toLong())} of ${formatNumber(totals.size.toLong())}): ")
            appendLine(top.joinToString("; ") { (name, total) ->
                val perSecond = durationMs?.takeIf { it > 0 }?.let {
                    " (${formatNumber((total.toDouble() * 1000.0 / it).toLong())}/s, entire encounter duration)"
                } ?: ""
                "$name ${formatNumber(total)}$perSecond"
            })
        }

        private fun StringBuilder.appendList(
            label: String,
            items: List<String>,
            total: Long,
            limit: Int,
            indent: String
        ) {
            if (total == 0L) return
            append(label).append(" (${formatNumber(total)}")
            if (total > minOf(items.size, limit).toLong()) append(
                ", first ${
                    formatNumber(
                        minOf(
                            items.size,
                            limit
                        ).toLong()
                    )
                } shown"
            )
            appendLine("):")
            items.take(limit).forEach { appendLine("$indent  - $it") }
        }

        private fun formatNumber(value: Long): String {
            val text = value.toString()
            val sign = if (text.startsWith('-')) "-" else ""
            val digits = text.removePrefix("-")
            return sign + digits.reversed().chunked(3).joinToString(",").reversed()
        }

        private fun rateText(value: Long, durationMs: Long?): String {
            if (durationMs == null || durationMs <= 0) return ""
            val perSecond = (value.toDouble() * 1000.0 / durationMs).toLong()
            return " (${formatNumber(perSecond)}/s over entire observed encounter duration)"
        }

        private fun percent(value: Long, total: Long): String {
            if (total <= 0) return "unavailable"
            val tenths = (value.toDouble() * 1000.0 / total + 0.5).toLong()
            return "${tenths / 10}.${tenths % 10}%"
        }

        private fun formatDuration(ms: Long): String {
            val seconds = ms / 1000
            return "${formatNumber(seconds / 60)}m${(seconds % 60).toString().padStart(2, '0')}s"
        }

        private data class SpecInfo(val className: String, val specName: String)

        private val SPEC_MAP = mapOf(
            "250" to SpecInfo("Death Knight", "Blood"),
            "251" to SpecInfo("Death Knight", "Frost"),
            "252" to SpecInfo("Death Knight", "Unholy"),
            "577" to SpecInfo("Demon Hunter", "Havoc"),
            "581" to SpecInfo("Demon Hunter", "Vengeance"),
            "1480" to SpecInfo("Demon Hunter", "Devourer"),
            "102" to SpecInfo("Druid", "Balance"),
            "103" to SpecInfo("Druid", "Feral"),
            "104" to SpecInfo("Druid", "Guardian"),
            "105" to SpecInfo("Druid", "Restoration"),
            "1467" to SpecInfo("Evoker", "Devastation"),
            "1468" to SpecInfo("Evoker", "Preservation"),
            "1473" to SpecInfo("Evoker", "Augmentation"),
            "253" to SpecInfo("Hunter", "Beast Mastery"),
            "254" to SpecInfo("Hunter", "Marksmanship"),
            "255" to SpecInfo("Hunter", "Survival"),
            "62" to SpecInfo("Mage", "Arcane"),
            "63" to SpecInfo("Mage", "Fire"),
            "64" to SpecInfo("Mage", "Frost"),
            "268" to SpecInfo("Monk", "Brewmaster"),
            "269" to SpecInfo("Monk", "Windwalker"),
            "270" to SpecInfo("Monk", "Mistweaver"),
            "65" to SpecInfo("Paladin", "Holy"),
            "66" to SpecInfo("Paladin", "Protection"),
            "70" to SpecInfo("Paladin", "Retribution"),
            "256" to SpecInfo("Priest", "Discipline"),
            "257" to SpecInfo("Priest", "Holy"),
            "258" to SpecInfo("Priest", "Shadow"),
            "259" to SpecInfo("Rogue", "Assassination"),
            "260" to SpecInfo("Rogue", "Outlaw"),
            "261" to SpecInfo("Rogue", "Subtlety"),
            "262" to SpecInfo("Shaman", "Elemental"),
            "263" to SpecInfo("Shaman", "Enhancement"),
            "264" to SpecInfo("Shaman", "Restoration"),
            "265" to SpecInfo("Warlock", "Affliction"),
            "266" to SpecInfo("Warlock", "Demonology"),
            "267" to SpecInfo("Warlock", "Destruction"),
            "71" to SpecInfo("Warrior", "Arms"),
            "72" to SpecInfo("Warrior", "Fury"),
            "73" to SpecInfo("Warrior", "Protection"),
        )

        private val SPELL_TO_CLASS = mapOf(
            "Death Strike" to "Death Knight",
            "Obliterate" to "Death Knight",
            "Howling Blast" to "Death Knight",
            "Frost Strike" to "Death Knight",
            "Scourge Strike" to "Death Knight",
            "Festering Strike" to "Death Knight",
            "Heart Strike" to "Death Knight",
            "Marrowrend" to "Death Knight",
            "Blood Boil" to "Death Knight",
            "Death Coil" to "Death Knight",
            "Death and Decay" to "Death Knight",
            "Army of the Dead" to "Death Knight",
            "Anti-Magic Shell" to "Death Knight",
            "Vampiric Blood" to "Death Knight",
            "Dancing Rune Weapon" to "Death Knight",
            "Chaos Strike" to "Demon Hunter",
            "Annihilation" to "Demon Hunter",
            "Blade Dance" to "Demon Hunter",
            "Death Sweep" to "Demon Hunter",
            "Eye Beam" to "Demon Hunter",
            "Fel Rush" to "Demon Hunter",
            "Immolation Aura" to "Demon Hunter",
            "Demon's Bite" to "Demon Hunter",
            "Metamorphosis" to "Demon Hunter",
            "The Hunt" to "Demon Hunter",
            "Soul Carver" to "Demon Hunter",
            "Spirit Bomb" to "Demon Hunter",
            "Fracture" to "Demon Hunter",
            "Shear" to "Demon Hunter",
            "Moonfire" to "Druid",
            "Sunfire" to "Druid",
            "Starfall" to "Druid",
            "Starsurge" to "Druid",
            "Wrath" to "Druid",
            "Starfire" to "Druid",
            "Shred" to "Druid",
            "Rip" to "Druid",
            "Rake" to "Druid",
            "Ferocious Bite" to "Druid",
            "Mangle" to "Druid",
            "Ironfur" to "Druid",
            "Maul" to "Druid",
            "Frenzied Regeneration" to "Druid",
            "Rejuvenation" to "Druid",
            "Regrowth" to "Druid",
            "Wild Growth" to "Druid",
            "Swiftmend" to "Druid",
            "Lifebloom" to "Druid",
            "Disintegrate" to "Evoker",
            "Pyre" to "Evoker",
            "Living Flame" to "Evoker",
            "Azure Strike" to "Evoker",
            "Fire Breath" to "Evoker",
            "Eternity Surge" to "Evoker",
            "Upheaval" to "Evoker",
            "Deep Breath" to "Evoker",
            "Verdant Embrace" to "Evoker",
            "Spiritbloom" to "Evoker",
            "Dream Breath" to "Evoker",
            "Echo" to "Evoker",
            "Ebon Might" to "Evoker",
            "Prescience" to "Evoker",
            "Barbed Shot" to "Hunter",
            "Kill Command" to "Hunter",
            "Aimed Shot" to "Hunter",
            "Rapid Fire" to "Hunter",
            "Arcane Shot" to "Hunter",
            "Multi-Shot" to "Hunter",
            "Cobra Shot" to "Hunter",
            "Kill Shot" to "Hunter",
            "Wildfire Bomb" to "Hunter",
            "Raptor Strike" to "Hunter",
            "Mongoose Bite" to "Hunter",
            "Frostbolt" to "Mage",
            "Ice Lance" to "Mage",
            "Flurry" to "Mage",
            "Blizzard" to "Mage",
            "Frozen Orb" to "Mage",
            "Fireball" to "Mage",
            "Pyroblast" to "Mage",
            "Fire Blast" to "Mage",
            "Scorch" to "Mage",
            "Flamestrike" to "Mage",
            "Phoenix Flames" to "Mage",
            "Arcane Blast" to "Mage",
            "Arcane Missiles" to "Mage",
            "Arcane Barrage" to "Mage",
            "Arcane Surge" to "Mage",
            "Tiger Palm" to "Monk",
            "Blackout Kick" to "Monk",
            "Rising Sun Kick" to "Monk",
            "Fists of Fury" to "Monk",
            "Spinning Crane Kick" to "Monk",
            "Whirling Dragon Punch" to "Monk",
            "Keg Smash" to "Monk",
            "Purifying Brew" to "Monk",
            "Celestial Brew" to "Monk",
            "Breath of Fire" to "Monk",
            "Vivify" to "Monk",
            "Enveloping Mist" to "Monk",
            "Soothing Mist" to "Monk",
            "Essence Font" to "Monk",
            "Revival" to "Monk",
            "Judgment" to "Paladin",
            "Templar's Verdict" to "Paladin",
            "Final Verdict" to "Paladin",
            "Blade of Justice" to "Paladin",
            "Crusader Strike" to "Paladin",
            "Wake of Ashes" to "Paladin",
            "Shield of the Righteous" to "Paladin",
            "Avenger's Shield" to "Paladin",
            "Blessed Hammer" to "Paladin",
            "Hammer of the Righteous" to "Paladin",
            "Holy Shock" to "Paladin",
            "Word of Glory" to "Paladin",
            "Flash of Light" to "Paladin",
            "Holy Light" to "Paladin",
            "Light of Dawn" to "Paladin",
            "Hammer of Wrath" to "Paladin",
            "Smite" to "Priest",
            "Holy Fire" to "Priest",
            "Penance" to "Priest",
            "Power Word: Shield" to "Priest",
            "Power Word: Radiance" to "Priest",
            "Flash Heal" to "Priest",
            "Heal" to "Priest",
            "Prayer of Healing" to "Priest",
            "Circle of Healing" to "Priest",
            "Holy Nova" to "Priest",
            "Shadow Word: Pain" to "Priest",
            "Purge the Wicked" to "Priest",
            "Shadow Word: Death" to "Priest",
            "Mind Blast" to "Priest",
            "Mind Flay" to "Priest",
            "Mind Spike" to "Priest",
            "Void Torrent" to "Priest",
            "Devouring Plague" to "Priest",
            "Sinister Strike" to "Rogue",
            "Dispatch" to "Rogue",
            "Pistol Shot" to "Rogue",
            "Blade Flurry" to "Rogue",
            "Between the Eyes" to "Rogue",
            "Mutilate" to "Rogue",
            "Envenom" to "Rogue",
            "Garrote" to "Rogue",
            "Rupture" to "Rogue",
            "Backstab" to "Rogue",
            "Gloomblade" to "Rogue",
            "Shadowstrike" to "Rogue",
            "Eviscerate" to "Rogue",
            "Secret Technique" to "Rogue",
            "Lightning Bolt" to "Shaman",
            "Chain Lightning" to "Shaman",
            "Lava Burst" to "Shaman",
            "Flame Shock" to "Shaman",
            "Earth Shock" to "Shaman",
            "Elemental Blast" to "Shaman",
            "Earthquake" to "Shaman",
            "Stormstrike" to "Shaman",
            "Windstrike" to "Shaman",
            "Lava Lash" to "Shaman",
            "Ice Strike" to "Shaman",
            "Crash Lightning" to "Shaman",
            "Riptide" to "Shaman",
            "Healing Wave" to "Shaman",
            "Healing Surge" to "Shaman",
            "Chain Heal" to "Shaman",
            "Healing Rain" to "Shaman",
            "Shadow Bolt" to "Warlock",
            "Chaos Bolt" to "Warlock",
            "Incinerate" to "Warlock",
            "Conflagrate" to "Warlock",
            "Immolate" to "Warlock",
            "Rain of Fire" to "Warlock",
            "Drain Soul" to "Warlock",
            "Corruption" to "Warlock",
            "Agony" to "Warlock",
            "Unstable Affliction" to "Warlock",
            "Malefic Rapture" to "Warlock",
            "Vile Taint" to "Warlock",
            "Hand of Gul'dan" to "Warlock",
            "Demonbolt" to "Warlock",
            "Call Dreadstalkers" to "Warlock",
            "Mortal Strike" to "Warrior",
            "Overpower" to "Warrior",
            "Colossus Smash" to "Warrior",
            "Warbreaker" to "Warrior",
            "Bloodthirst" to "Warrior",
            "Bloodbath" to "Warrior",
            "Raging Blow" to "Warrior",
            "Crushing Blow" to "Warrior",
            "Rampage" to "Warrior",
            "Execute" to "Warrior",
            "Shield Slam" to "Warrior",
            "Revenge" to "Warrior",
            "Devastate" to "Warrior",
            "Thunder Clap" to "Warrior",
            "Shockwave" to "Warrior",
            "Shield Block" to "Warrior",
            "Whirlwind" to "Warrior",
            "Slam" to "Warrior",
        )
    }
}
