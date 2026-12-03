# Combat-log compatibility audit

Compared the [WowCoach.gg reference](https://wowcoach.gg/docs/combat-log) and its eight sections/specification with `daemon/resources/combat-log-spec.yml`, `daemon/src/parser.rs`, generated artifacts, client decoding, and `CombatLogAnalyzer`.

The YAML has 64 event definitions. Each is emitted through generated daemon and client models; the parser retains raw fields for forward compatibility. Generated artifacts were refreshed from YAML, and the generator check passes.

## Event-by-event matrix

“Typed path” means the source YAML defines the event, the parser uses its generated layout, and generated protobuf/client models carry its typed payload. “Ignored” means the analyzer preserves the event but does not include it in current metrics.

| Event | Typed path | Analyzer behavior |
|---|---|---|
| `SPELL_DAMAGE` | Yes | Damage formula and owner metadata |
| `SPELL_PERIODIC_DAMAGE` | Yes | Damage formula and owner metadata |
| `RANGE_DAMAGE` | Yes | Damage formula and owner metadata |
| `DAMAGE_SHIELD` | Yes | Damage formula and owner metadata |
| `DAMAGE_SPLIT` | Yes | Ignored; damage taken, not dealt |
| `SPELL_DAMAGE_SUPPORT` | Yes | Ignored; duplicate support stream |
| `SPELL_PERIODIC_DAMAGE_SUPPORT` | Yes | Ignored; duplicate support stream |
| `RANGE_DAMAGE_SUPPORT` | Yes | Ignored; duplicate support stream |
| `SWING_DAMAGE_LANDED_SUPPORT` | Yes | Ignored; duplicate support stream |
| `SWING_DAMAGE` | Yes | Damage formula and owner metadata |
| `SWING_DAMAGE_LANDED` | Yes | Ignored; duplicate swing |
| `ENVIRONMENTAL_DAMAGE` | Yes | Damage taken and fatal-hazard tracking |
| `SPELL_HEAL` | Yes | Effective healing and owner metadata |
| `SPELL_PERIODIC_HEAL` | Yes | Effective healing and owner metadata |
| `SPELL_HEAL_SUPPORT` | Yes | Ignored; support event is not separately summed |
| `SPELL_PERIODIC_HEAL_SUPPORT` | Yes | Ignored; support event is not separately summed |
| `SPELL_ABSORBED` | Yes | Shield healing, excluding configured non-healing absorbs |
| `SPELL_ABSORBED_SUPPORT` | Yes | Ignored; duplicate support stream |
| `SPELL_HEAL_ABSORBED` | Yes | Ignored; no current analyzer metric |
| `SPELL_AURA_APPLIED` | Yes | Ignored; no current aura-state metric |
| `SPELL_AURA_REMOVED` | Yes | Ignored; no current aura-state metric |
| `SPELL_AURA_REFRESH` | Yes | Ignored; no current aura-state metric |
| `SPELL_AURA_BROKEN` | Yes | Ignored; no current aura-state metric |
| `SPELL_AURA_BROKEN_SPELL` | Yes | Ignored; no current aura-state metric |
| `SPELL_AURA_APPLIED_DOSE` | Yes | Ignored; no current aura-state metric |
| `SPELL_AURA_REMOVED_DOSE` | Yes | Ignored; no current aura-state metric |
| `SPELL_INTERRUPT` | Yes | Interrupt count and summary |
| `SPELL_DISPEL` | Yes | Ignored; no current dispel metric |
| `SPELL_DISPEL_FAILED` | Yes | Ignored; no current dispel metric |
| `SPELL_STOLEN` | Yes | Ignored; no current steal metric |
| `SPELL_ENERGIZE` | Yes | Ignored; no current resource metric |
| `SPELL_DRAIN` | Yes | Ignored; no current resource metric |
| `SPELL_LEECH` | Yes | Ignored; no current resource metric |
| `SPELL_PERIODIC_ENERGIZE` | Yes | Ignored; no current resource metric |
| `SPELL_CAST_START` | Yes | Ignored; no current cast metric |
| `SPELL_CAST_SUCCESS` | Yes | Owner metadata and player tracking |
| `SPELL_EMPOWER_START` | Yes | Ignored; no current empower metric |
| `SPELL_EMPOWER_END` | Yes | Ignored; no current empower metric |
| `SPELL_EMPOWER_INTERRUPT` | Yes | Ignored; no current empower metric |
| `SPELL_CAST_FAILED` | Yes | Ignored; no current cast-failure metric |
| `SWING_MISSED` | Yes | Ignored; no current miss metric |
| `SPELL_MISSED` | Yes | Ignored; no current miss metric |
| `RANGE_MISSED` | Yes | Ignored; no current miss metric |
| `SPELL_PERIODIC_MISSED` | Yes | Ignored; no current miss metric |
| `DAMAGE_SHIELD_MISSED` | Yes | Ignored; no current miss metric |
| `SPELL_SUMMON` | Yes | Registers summoned-unit ownership |
| `SPELL_RESURRECT` | Yes | Ignored; no resurrection metric |
| `SPELL_INSTAKILL` | Yes | Records fatal cause |
| `UNIT_DIED` | Yes | Counts group-player deaths |
| `UNIT_DESTROYED` | Yes | Ignored; no current destruction metric |
| `UNIT_DISSIPATES` | Yes | Ignored; no current dissipation metric |
| `UNIT_HEALTH` | Yes | Ignored; no current health timeline |
| `ENCOUNTER_START` | Yes | Opens encounter stats |
| `ENCOUNTER_END` | Yes | Finalizes encounter stats |
| `CHALLENGE_MODE_START` | Yes | Ignored; no current keystone metric |
| `CHALLENGE_MODE_END` | Yes | Ignored; no current keystone metric |
| `ZONE_CHANGE` | Yes | Ignored; no current zone metric |
| `MAP_CHANGE` | Yes | Ignored; no current map metric |
| `WORLD_MARKER_PLACED` | Yes | Ignored; no current marker metric |
| `WORLD_MARKER_REMOVED` | Yes | Ignored; no current marker metric |
| `COMBATANT_INFO` | Yes | Tracks player name/spec metadata |
| `COMBAT_LOG_VERSION` | Yes | Resets accumulated analyzer state |
| `PARTY_KILL` | Yes | Ignored; death metrics use `UNIT_DIED` |
| `SPELL_CREATE` | Yes | Ignored; no current creation metric |

## Findings and limits

- **Fixed:** Before this audit, `COMBAT_LOG_VERSION` cleared only pet ownership. The reference defines a mid-log version row as a hard boundary; the analyzer now resets aggregate, player, encounter, and ownership state before counting the boundary event.
- **Fixed:** The generated `ProtoCombatLogEventMapper.kt` was stale against the generator. It was regenerated; no generated file was edited manually.
- **Version limitation:** The reference documents 10.x/11.x `COMBATANT_INFO` offsets as one field earlier than 12.x. This repository's YAML and generated model describe 12.x only, and the daemon has no build-version state when decoding subsequent rows. Legacy logs can therefore decode spec/rating offsets incorrectly. Supporting them needs version-aware parser state and generated layout metadata; not changed in this narrow patch.
- **Metric boundary:** The typed transport covers the catalog, but the analyzer intentionally consumes only the metric-bearing subset listed above. Absence of a metric is not a parser or decoder gap.
- **Encounter boundary:** The reference says some wipe deaths after `ENCOUNTER_END` still belong to the pull, but gives no exact association window. The analyzer currently closes encounter stats at that event. Avoid retroactive attribution without a defined window.
