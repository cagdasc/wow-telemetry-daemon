---
name: wow-combat-log-reference
description: Use when changing or reviewing WoW combat-log parsing, typed events, decoding, deterministic analysis, or attribution in this repository.
---

# WoW Combat Log Reference

Use this guide for repository work that consumes Blizzard combat-log rows. The game writes a versioned text format; the daemon parses and preserves rows, generated artifacts define the typed contract, and the Kotlin client computes metrics.

## Canonical reference

Use the living [WoW Combat Log Reference](https://wowcoach.gg/docs/combat-log) as external format evidence. Its eight sections cover [line format](https://wowcoach.gg/docs/combat-log/line-format), [event types](https://wowcoach.gg/docs/combat-log/event-types), [advanced logging](https://wowcoach.gg/docs/combat-log/advanced-logging), [damage and healing](https://wowcoach.gg/docs/combat-log/damage-and-healing), [metadata events](https://wowcoach.gg/docs/combat-log/metadata-events), [COMBATANT_INFO](https://wowcoach.gg/docs/combat-log/combatant-info), [deaths and resurrections](https://wowcoach.gg/docs/combat-log/deaths-and-resurrections), and [gotchas](https://wowcoach.gg/docs/combat-log/gotchas). The machine-readable YAML and JSON are linked from the overview. The reference describes format V22 and retail 12.0+; treat it as living documentation, not a timeless guarantee.

## Repository ownership and audit map

| Layer | Owner | Current behavior and boundary |
|---|---|---|
| Format/event layouts | `daemon/resources/combat-log-spec.yml` | Authority for field layouts, types, event variants, and generated model names. |
| Parsing | `daemon/src/parser.rs` | Splits timestamps and CSV, preserves raw fields, decodes nested `COMBATANT_INFO` values, and emits malformed or unrecognized events without panicking. |
| Typed contracts | `daemon/scripts/generate_combat_log_artifacts.py` | Generates daemon event layouts and types, protobuf mappings, and client models. Never edit generated outputs directly. |
| Client decode | `client/data/network` and `client/domain` | Converts wire events into typed domain events; does not parse raw combat-log rows. |
| Metrics and state | `client/combat-log/.../CombatLogAnalyzer.kt` | Computes damage, healing, absorbs, interrupts, deaths, and encounter summaries deterministically. |

Audit by family before changing code:

| Reference area | Repository coverage |
|---|---|
| Line format and common header | Parser handles two-space/tab separators, quoted commas and escaped quotes, `nil`, and raw field retention. It does not normalize timestamps or infer UTC. |
| Event catalog | YAML drives recognized event names and typed event layouts. Unlisted names remain losslessly available as unrecognized events. |
| Advanced logging | YAML defines the 19-field block and unit side; parser enables it from row width, not the header flag. Pipe-delimited resource values are preserved and exposed as value lists. |
| Damage and healing | Decoder exposes typed values; analyzer applies deterministic formulas and excludes duplicate/split streams. |
| Metadata and suffix events | YAML covers metadata and suffix layouts. Analyzer consumes a narrower subset for its current metrics. |
| `COMBATANT_INFO` | Parser handles mixed nested arrays and tuples. Current generated field positions describe 12.x; older 10.x/11.x offsets are not dynamically selected. |
| Deaths and resurrections | Typed death, instakill, and resurrection events exist. Analyzer reports group-player deaths and latest observed fatal hits; it does not infer a resurrection when the log omits one. |
| Format gotchas | See invariants below. Mid-log `COMBAT_LOG_VERSION` must reset all accumulated analyzer state. |

See [the event-by-event audit matrix](AUDIT.md) for all YAML event names, generated/client coverage, analyzer handling, and remaining limitations.

## Row structure, layouts, and versions

- A row begins with a timestamp, then two or more spaces (or a tab), then comma-separated fields. The timestamp is retained as text; positive UTC offsets have no sign, while negative offsets do.
- Events with actors use a nine-field header: source GUID/name/flags/raid flags, then destination GUID/name/flags/raid flags. Spell and range families usually add spell ID, name, and school; swing events do not.
- Advanced logging adds 19 fields. Spell-family rows place them at fields 12–30, swings and environmental damage at 9–27. Match `infoGUID` to header GUIDs; do not assume which actor the block describes.
- `COMBAT_LOG_VERSION` can mark a logger restart within one file. It is a hard state boundary: clear ownership, player/event aggregates, and open or archived encounter state before accepting following rows.
- `COMBATANT_INFO` contains CSV fields followed by nested bracket arrays and tuples. The 12.x layout adds a field at index 7; 10.x/11.x offsets differ. Do not silently interpret legacy rows with current offsets.
- Advanced logging flag in the header may be stale or missing. Use row width and event shape to decide whether an advanced block exists.
- Run `python3 daemon/scripts/generate_combat_log_artifacts.py` after YAML changes, then `python3 daemon/scripts/generate_combat_log_artifacts.py --check`. Never patch generated files by hand.

## Event families and relationships

| Family | Meaning and relationship |
|---|---|
| Damage | Direct, periodic, ranged, swing, environmental, reflect, split, and instakill events are distinct. `SWING_DAMAGE_LANDED` repeats the swing with target-side advanced data; do not add it to `SWING_DAMAGE`. `DAMAGE_SPLIT` is damage taken, not dealt. |
| Healing and absorbs | Heal events include overheal; absorb events identify attacker, defender, shield owner, and shield spell. `SPELL_ABSORBED` has 19-field self-shield and 22-field other-shield layouts. Damage-row absorbed amounts are informational. |
| `_SUPPORT` | Support rows repeat the underlying hit rather than adding new damage. Damage support carries the supporter GUID in its final field; heal/absorb support variants also append it. Never sum base and support copies together. |
| Auras | Applied, removed, refresh, dose, and broken events describe different transitions. Only `_DOSE` variants carry a stack count at the dose field; other aura rows may carry an amount or no value. |
| Casts and special actions | Start/success/failure, empower, interrupt, dispel, steal, summon, and miss events describe actions or outcomes, not interchangeable damage rows. A dispel row can be a friendly cleanse or hostile purge. |
| Encounter and world metadata | Encounter start/end bracket boss attempts; challenge-mode, zone/map, marker, health, and combatant events provide context. The log has no explicit trash-pull ID. |
| Death and resurrection | Damage or environmental rows can identify a killing blow, followed by aura removals and `UNIT_DIED`. `SPELL_INSTAKILL` and scripted deaths may have no damage row. Some resurrections, including accepting one's own Soulstone, have no resurrection row. |

## Deterministic calculations and attribution

Use only typed event values. Never ask an LLM to infer mechanics or compute totals.

```text
effectiveDamage = max(0, baseAmount + blocked + resisted - max(0, overkill))
effectiveHealing = max(0, amount - overheal)
```

- Treat negative overkill (usually `-1`) as zero. Do not add a damage event's `absorbed` field; count valid `SPELL_ABSORBED` amounts instead.
- Do not subtract heal-to-shield conversion from healing. Exclude absorbed amounts for spell IDs `114556`, `31850`, `31230`, and `115069` from healing totals.
- Attribute pets and guardians using `ownerGUID` from their own advanced blocks or `SPELL_SUMMON`. NPC entry IDs are not owner identities. Ownership can appear after early pet actions, so keep unknown-owner totals reassignable.
- Attribute pet healing, interrupts, dispels, and casts as well as damage when the owner is known. Follow owner links for vehicle or possession actors; do not credit hostile controlled enemies as friendly pets based on `ownerGUID` alone.
- For a council encounter, meaningful combined health requires the latest sample for every encounter boss; a logger-target flag is not a boss identity.
- Apply a consistent encounter window to all metric families. The format notes that some damage trails `ENCOUNTER_END`, while post-end wipe deaths can still belong to the pull; do not silently mix windows.

## High-impact gotchas

- Quoted names can contain commas or doubled quotes; `COMBATANT_INFO` also nests arrays and tuples.
- `SWING_DAMAGE` and `SWING_DAMAGE_LANDED`, and base damage and `_SUPPORT`, are duplicate streams.
- `SPELL_ABSORBED` varies by field count. Do not parse it as one fixed layout.
- Environmental type follows the advanced block, not the common header.
- `0x00010000` marks the logger's current target, not a boss. Reaction flags are relative to the logger and can flip under mind control.
- `SPELL_AURA_REMOVED` rows can precede `UNIT_DIED`; removals in the final burst were active at death. Wipe deaths may follow encounter end.
- `CHALLENGE_MODE_END` completion is not proof that the key was timed. The total includes death penalties.
- Talent triples carry `TraitNodeEntry` IDs, not spell or definition IDs. 12.x `COMBATANT_INFO` shifts ratings and spec ID by one relative to 10.x/11.x.
- Keep original CSV fields beside typed values. Unknown additions should not corrupt or discard raw rows.
