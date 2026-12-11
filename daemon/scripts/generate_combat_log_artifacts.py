#!/usr/bin/env python3
"""Generate Rust/Kotlin event models and JSON artifacts from combat-log-spec.yml."""

import argparse
import datetime
import json
import re
import subprocess
import sys
from pathlib import Path

import yaml


ROOT = Path(__file__).resolve().parents[1]
WORKSPACE = ROOT.parent
SPEC_PATH = ROOT / "resources" / "combat-log-spec.yml"
RUST_PATH = ROOT / "src" / "spec_events.rs"
TYPED_RUST_PATH = ROOT / "src" / "typed_events.rs"
JSON_SPEC_PATH = ROOT / "resources" / "combat-log-spec.json"
EVENT_SCHEMA_PATH = ROOT / "resources" / "combat-log-event.schema.json"
KOTLIN_DOMAIN_PATH = WORKSPACE / "client/domain/src/commonMain/kotlin/com/cacaosd/wowtelemetry/domain/CombatLogEvent.kt"
KOTLIN_DECODER_PATH = WORKSPACE / "client/data/src/commonMain/kotlin/com/cacaosd/wowtelemetry/data/network/CombatLogEventDecoder.kt"
PROTO_PATH = ROOT / "proto" / "wow_telemetry.proto"
KOTLIN_PROTO_PATH = WORKSPACE / "client/data/network/src/commonMain/proto/wow_telemetry.proto"
RUST_PROTO_PATH = ROOT / "src" / "proto_events.rs"
KOTLIN_PROTO_MAPPER_PATH = WORKSPACE / "client/data/network/src/commonMain/kotlin/com/cacaosd/wowtelemetry/data/mapper/ProtoCombatLogEventMapper.kt"
ADDITIONAL_EVENTS = ("PLAYER_REGEN_DISABLED", "PLAYER_REGEN_ENABLED")
UNIT_BLOCK_FIELDS = (
    ("guid", "string"),
    ("name", "quoted_string"),
    ("flags", "hex_uint32"),
    ("raid_flags", "hex_uint32"),
)
SPELL_BLOCK_FIELDS = (
    ("id", "integer"),
    ("name", "quoted_string"),
    ("school", "hex_bitfield"),
)
FIELD_TYPE_VARIANTS = {
    "string": "String",
    "quoted_string": "QuotedString",
    "integer": "Integer",
    "long": "Long",
    "float": "Float",
    "hex_uint32": "HexUint32",
    "hex_bitfield": "HexBitfield",
    "bool_or_nil": "BoolOrNil",
    "boolean_int": "BooleanInt",
    "integer_array": "IntegerArray",
    "bracket_value": "BracketValue",
}
COMMON_HEADER_FIELDS = (
    "source_guid",
    "source_name",
    "source_flags",
    "source_raid_flags",
    "dest_guid",
    "dest_name",
    "dest_flags",
    "dest_raid_flags",
)
SPELL_PREFIX_FIELDS = ("spell_id", "spell_name", "spell_school")
KOTLIN_KEYWORDS = {
    "as", "break", "class", "continue", "do", "else", "false", "for", "fun",
    "if", "in", "interface", "is", "null", "object", "package", "return",
    "super", "this", "throw", "true", "try", "typealias", "typeof", "val",
    "var", "when", "while",
}


def advanced_field_names(spec):
    return tuple(
        field["name"] for field in spec["advanced_logging_block"]["fields"]
    )


def advanced_multi_value_names(spec):
    return tuple(
        field["multiValueField"]
        for field in spec["advanced_logging_block"]["fields"]
        if "multiValueField" in field
    )


def inherits(events, event_name, property_name):
    event = events[event_name]
    if property_name in event:
        return event[property_name]
    parent = event.get("inherits")
    if parent is None:
        return None
    if parent not in events:
        raise ValueError(f"{event_name} inherits unknown event {parent}")
    return inherits(events, parent, property_name)


def rust_array(name, values, public=False):
    visibility = "pub " if public else ""
    lines = [f"{visibility}const {name}: &[&str] = &["]
    lines.extend(f'    "{value}",' for value in values)
    lines.extend(["];", ""])
    return lines


def offset_range(offset):
    if isinstance(offset, int):
        return [offset]
    start, end = (int(part) for part in str(offset).split("-", 1))
    return list(range(start, end + 1))


def event_fields(spec, event_name):
    events = spec["events"]
    event = events[event_name]

    def inherited(property_name):
        return inherits(events, event_name, property_name)

    no_source_target = inherited("noSourceTarget") is True
    has_common_header = inherited("hasCommonHeader") is True
    has_spell_prefix = inherited("hasSpellPrefix")
    if has_spell_prefix is None:
        has_spell_prefix = inherited("prefix") == "spell_prefix"
    non_standard_header = (
        event_name.startswith(("SPELL_", "RANGE_"))
        and not has_spell_prefix
        and not no_source_target
        and not has_common_header
    )
    fields = []

    def add_field(offset, name, field_type, advanced=False, variant=0):
        fields.append((offset, name, field_type, advanced, variant))

    if has_common_header or not no_source_target and not non_standard_header:
        for field in spec["common_header"]["fields"][1:]:
            add_field(field["offset"], field["name"], field["type"])

    if has_spell_prefix:
        for field in spec["spell_prefix"]["fields"]:
            add_field(field["offset"], field["name"], field["type"])

    advanced_start = None
    if inherited("hasAdvancedBlock") is True:
        advanced_start = (
            9
            if event_name.startswith("SWING_") and not has_spell_prefix
            or event_name == "ENVIRONMENTAL_DAMAGE"
            else 12
        )
        for field in spec["advanced_logging_block"]["fields"]:
            add_field(
                advanced_start + field["offset"],
                field["name"],
                field["type"],
                advanced=True,
            )

    if event_name == "COMBATANT_INFO":
        combatant_fields = event["csvPortion"]
        for field in combatant_fields:
            offset = field["offset"]
            name = field["name"]
            if name == "crit_rating":
                for suffix, repeated_offset in (
                    ("melee", 11),
                    ("ranged", 12),
                    ("spell", 13),
                ):
                    add_field(repeated_offset, f"crit_rating_{suffix}", field["type"])
            elif name == "haste_rating":
                for suffix, repeated_offset in (
                    ("melee", 16),
                    ("ranged", 17),
                    ("spell", 18),
                ):
                    add_field(repeated_offset, f"haste_rating_{suffix}", field["type"])
            elif name == "versatility_rating":
                for suffix, repeated_offset in (
                    ("damage_done", 21),
                    ("healing_done", 22),
                    ("damage_taken", 23),
                ):
                    add_field(
                        repeated_offset,
                        f"versatility_{suffix}",
                        field["type"],
                    )
            else:
                add_field(offset, name, field["type"])
        bracket_start = max(field["offset"] for field in combatant_fields) + 1
        for field in event["bracketPortion"]:
            add_field(
                bracket_start + field["position"] - 1,
                field["name"],
                "bracket_value",
            )
        return fields, advanced_start, 0

    if event_name == "COMBAT_LOG_VERSION":
        for index, field in enumerate(spec["version_header"]["fields"]):
            add_field(index * 2 + 1, field["name"], field["type"])
        return fields, advanced_start, 0

    if event_name in ("SPELL_ABSORBED", "SPELL_ABSORBED_SUPPORT", "SPELL_HEAL_ABSORBED"):
        for variant, long_layout in ((1, True), (2, False)):
            if long_layout:
                block_names = (
                    ("attacker", UNIT_BLOCK_FIELDS, 1),
                    ("defender", UNIT_BLOCK_FIELDS, 5),
                    ("damage_spell", SPELL_BLOCK_FIELDS, 9),
                    ("absorber", UNIT_BLOCK_FIELDS, 12),
                    ("shield_spell", SPELL_BLOCK_FIELDS, 16),
                )
                amount_offset, total_offset, critical_offset = 19, 20, 21
                support_offset = 22
            else:
                block_names = (
                    ("attacker", UNIT_BLOCK_FIELDS, 1),
                    ("defender", UNIT_BLOCK_FIELDS, 5),
                    ("absorber", UNIT_BLOCK_FIELDS, 9),
                    ("shield_spell", SPELL_BLOCK_FIELDS, 13),
                )
                amount_offset, total_offset, critical_offset = 16, 17, 18
                support_offset = 19
            for block_name, members, start in block_names:
                for index, (member_name, field_type) in enumerate(members):
                    add_field(
                        start + index,
                        f"{block_name}_{member_name}",
                        field_type,
                        variant=variant,
                    )
            add_field(amount_offset, "amount", "integer", variant=variant)
            add_field(total_offset, "total_amount", "integer", variant=variant)
            add_field(critical_offset, "critical", "bool_or_nil", variant=variant)
            if event_name == "SPELL_ABSORBED_SUPPORT":
                add_field(support_offset, "support_player_guid", "string", variant=variant)
        advanced_min_fields = 0
        if advanced_start is not None:
            total_field_count = inherited("totalFieldCount")
            if total_field_count is not None:
                count = re.search(r"\d+", str(total_field_count))
                if count:
                    advanced_min_fields = int(count.group())
            if advanced_min_fields == 0:
                advanced_min_fields = max(offset for offset, *_ in fields) + 1
        return fields, advanced_start, advanced_min_fields

    suffix = inherited("suffix") or []
    for field in suffix:
        offsets = offset_range(field["offset"])
        field_type = field["type"]
        if field_type in ("unit_block", "spell_block"):
            members = UNIT_BLOCK_FIELDS if field_type == "unit_block" else SPELL_BLOCK_FIELDS
            for offset, (member_name, member_type) in zip(offsets, members):
                add_field(offset, f'{field["name"]}_{member_name}', member_type)
        else:
            add_field(offsets[0], field["name"], field_type)

    advanced_min_fields = 0
    if advanced_start is not None:
        total_field_count = inherited("totalFieldCount")
        if total_field_count is not None:
            count = re.search(r"\d+", str(total_field_count))
            if count:
                advanced_min_fields = int(count.group())
        if advanced_min_fields == 0:
            advanced_min_fields = max(offset for offset, *_ in fields) + 1
    return fields, advanced_start, advanced_min_fields


def render_event_fields(spec):
    lines = [
        "#[derive(Clone, Copy)]",
        "pub enum FieldType {",
    ]
    lines.extend(f"    {variant}," for variant in FIELD_TYPE_VARIANTS.values())
    lines.extend(
        [
            "}",
            "",
            "#[derive(Clone, Copy)]",
            "pub struct EventField {",
            "    pub offset: usize,",
            "    pub name: &'static str,",
            "    pub target_name: &'static str,",
            "    pub field_type: FieldType,",
            "    pub advanced: bool,",
            "    pub advanced_min_fields: usize,",
            "    pub advanced_unit: &'static str,",
            "    pub variant: u8,",
            "}",
            "",
            "pub const EVENT_FIELDS: &[EventField] = &[",
        ]
    )
    event_ranges = []
    start = 0
    for event_name in spec["events"]:
        fields, _, advanced_min_fields = event_fields(spec, event_name)
        advanced_unit = inherits(spec["events"], event_name, "advancedBlockDescribes") or ""
        event_ranges.append((event_name, start, start + len(fields)))
        non_advanced_names = {name for _, name, _, advanced, _ in fields if not advanced}
        for offset, name, field_type, advanced, variant in fields:
            target_name = (
                f"advanced_block_{name}"
                if advanced and name in non_advanced_names
                else name
            )
            lines.extend(
                [
                    "    EventField {",
                    f"        offset: {offset},",
                    f'        name: "{name}",',
                    f'        target_name: "{target_name}",',
                    f"        field_type: FieldType::{FIELD_TYPE_VARIANTS[field_type]},",
                    f"        advanced: {str(advanced).lower()},",
                    f"        advanced_min_fields: {advanced_min_fields},",
                    f'        advanced_unit: "{advanced_unit}",',
                    f"        variant: {variant},",
                    "    },",
                ]
            )
        start += len(fields)
    lines.extend(["];", ""])
    match_arms = " | ".join(f'"{name}"' for name in spec["events"])
    lines.extend(
        [
            "pub fn is_spec_event(event: &str) -> bool {",
            f"    matches!(event, {match_arms})",
            "}",
            "",
            "pub fn event_fields(event: &str) -> &'static [EventField] {",
            "    match event {",
        ]
    )
    for event_name, start, end in event_ranges:
        lines.append(
            f'        "{event_name}" => &EVENT_FIELDS[{start}..{end}],'
        )
    lines.extend(["        _ => &[],", "    }", "}", ""])
    lines.extend(["pub fn advanced_multi_value_field(name: &str) -> Option<&'static str> {", "    match name {"])
    for field in spec["advanced_logging_block"]["fields"]:
        if "multiValueField" in field:
            lines.append(f'        "{field["name"]}" => Some("{field["multiValueField"]}"),')
    lines.extend(["        _ => None,", "    }", "}", ""])
    return "\n".join(lines)


def render_rust(spec):
    events = spec["events"]
    names = list(events)
    spell_prefix_events = [
        name for name in names if inherits(events, name, "prefix") == "spell_prefix"
    ]
    no_source_target_events = [
        name for name in names if inherits(events, name, "noSourceTarget") is True
    ]
    non_standard_header_events = [
        name
        for name in names
        if name.startswith(("SPELL_", "RANGE_"))
        and name not in spell_prefix_events
        and not inherits(events, name, "noSourceTarget")
    ]

    lines = [
        "// Generated by scripts/generate_combat_log_artifacts.py; do not edit.",
        f"// Combat log spec format version {spec['format_version']}.",
        "",
    ]
    lines.extend(rust_array("SPEC_EVENTS", names, public=True))
    lines.append(render_event_fields(spec))
    return "\n".join(lines)


def render_event_schema(spec):
    event_names = list(spec["events"]) + list(ADDITIONAL_EVENTS)
    json_types = {
        "integer": ["integer", "null"],
        "long": ["integer", "null"],
        "float": ["number", "null"],
        "hex_uint32": ["integer", "null"],
        "hex_bitfield": ["integer", "null"],
        "bool_or_nil": ["boolean", "null"],
        "boolean_int": ["boolean", "null"],
        "integer_array": ["array", "object", "string", "number", "boolean", "null"],
        "multi_integer": ["array", "null"],
        "bracket_value": ["array", "object", "string", "number", "boolean", "null"],
        "string": ["string", "null"],
        "quoted_string": ["string", "null"],
    }
    common_types = {
        field["name"]: field["type"]
        for field in spec["common_header"]["fields"][1:]
    }
    spell_types = {field["name"]: field["type"] for field in spec["spell_prefix"]["fields"]}
    advanced_types = {field["name"]: field["type"] for field in spec["advanced_logging_block"]["fields"]}

    def field_schema(name, field_type):
        types = ["string", "null"] if is_identifier_field(name) else json_types[field_type]
        if field_type == "multi_integer":
            return {"type": types, "items": {"type": "integer"}}
        if name in ("affixes", "pvp_talents"):
            return {
                "type": ["array", "null"],
                "items": {"type": ["integer", "null"]},
            }
        if name == "talents":
            return {
                "type": ["array", "null"],
                "items": {
                    "type": "array",
                    "items": {"type": ["integer", "null"]},
                },
            }
        if name == "gear":
            return {
                "type": ["array", "null"],
                "items": {
                    "type": "array",
                    "prefixItems": [
                        {"type": ["integer", "null"]},
                        {"type": ["integer", "null"]},
                        {"type": "array", "items": {"type": ["integer", "null"]}},
                        {"type": "array", "items": {"type": ["integer", "null"]}},
                        {"type": "array", "items": {"type": ["integer", "null"]}},
                    ],
                    "minItems": 5,
                    "maxItems": 5,
                },
            }
        if name == "active_auras":
            return {
                "type": ["array", "null"],
                "items": {"type": "array"},
            }
        return {"type": types}

    def object_schema(fields):
        return {
            "type": "object",
            "properties": {
                name: field_schema(name, field_type)
                for name, field_type in fields
            },
            "additionalProperties": False,
        }

    definitions = {
        "common_header": object_schema([
            (name, common_types[name]) for name in COMMON_HEADER_FIELDS
        ]),
        "spell_prefix": object_schema([
            (name, spell_types[name]) for name in SPELL_PREFIX_FIELDS
        ]),
        "advanced_block": object_schema(
            [("unit", "string")]
            + [
                (name, advanced_types[name])
                for name in advanced_field_names(spec)
            ]
            + [(name, "multi_integer") for name in advanced_multi_value_names(spec)]
        ),
    }

    event_variants = []
    for event_name in event_names:
        has_header, has_spell, advanced_fields, extra_fields = (
            event_model(spec, event_name)
            if event_name in spec["events"]
            else (False, False, [], [])
        )
        data_properties = {}
        if has_header:
            data_properties["header"] = {"$ref": "#/$defs/common_header"}
        if has_spell:
            data_properties["spell"] = {"$ref": "#/$defs/spell_prefix"}
        if advanced_fields:
            data_properties["advanced_block"] = {
                "oneOf": [
                    {"$ref": "#/$defs/advanced_block"},
                    {"type": "null"},
                ]
            }
        data_properties.update({
            field[1]: field_schema(field[1], field[2])
            for field in extra_fields
        })
        event_variants.append({
            "type": "object",
            "required": ["type", "data"],
            "properties": {
                "type": {"const": event_name},
                "data": {
                    "type": "object",
                    "properties": data_properties,
                    "additionalProperties": False,
                },
            },
            "additionalProperties": False,
        })
    event_variants.extend([
        {
            "type": "object",
            "required": ["type", "data"],
            "properties": {
                "type": {"const": "UNRECOGNIZED_EVENT"},
                "data": object_schema([("event_name", "string")]),
            },
            "additionalProperties": False,
        },
        {
            "type": "object",
            "required": ["type", "data"],
            "properties": {
                "type": {"const": "MALFORMED_EVENT"},
                "data": {
                    "type": "object",
                    "properties": {
                        "reason": {"type": "string"},
                        "raw_bytes": {
                            "oneOf": [
                                {"type": "string"},
                                {
                                    "type": "array",
                                    "items": {"type": "integer", "minimum": 0, "maximum": 255},
                                },
                            ],
                        },
                    },
                    "required": ["reason", "raw_bytes"],
                    "additionalProperties": False,
                },
            },
            "additionalProperties": False,
        },
    ])
    return json.dumps(
        {
            "$schema": "https://json-schema.org/draft/2020-12/schema",
            "$id": "https://github.com/cagdasc/wow-telemetry-daemon/blob/main/daemon/resources/combat-log-event.schema.json",
            "title": "WoW Telemetry Combat Event",
            "description": (
                "WebSocket event emitted by the daemon. The event is a tagged, "
                "typed payload; fields preserves raw CSV values losslessly."
            ),
            "$defs": definitions,
            "type": "object",
            "additionalProperties": False,
            "required": ["timestamp", "event", "fields"],
            "properties": {
                "timestamp": {"type": "string"},
                "event": {"oneOf": event_variants},
                "fields": {
                    "type": "array",
                    "items": {"type": ["string", "null"]},
                    "description": (
                        "Ordered CSV payload after the event name. Values remain "
                        "strings regardless of their source type in the combat log."
                    ),
                },
            },
        },
        indent=2,
        ensure_ascii=False,
    ) + "\n"


def event_model(spec, event_name):
    events = spec["events"]
    fields, _, _ = event_fields(spec, event_name)
    no_source_target = inherits(events, event_name, "noSourceTarget") is True
    has_common_header = inherits(events, event_name, "hasCommonHeader") is True
    has_spell_prefix = inherits(events, event_name, "hasSpellPrefix")
    if has_spell_prefix is None:
        has_spell_prefix = inherits(events, event_name, "prefix") == "spell_prefix"
    non_standard_header = (
        event_name.startswith(("SPELL_", "RANGE_"))
        and not has_spell_prefix
        and not no_source_target
        and not has_common_header
    )
    has_header = has_common_header or not no_source_target and not non_standard_header
    advanced_fields = []
    extra_fields = []
    seen_advanced = set()
    seen_extra = set()
    for field in fields:
        if field[3] and field[1] not in seen_advanced:
            advanced_fields.append(field)
            seen_advanced.add(field[1])
        elif (
            not field[3]
            and field[1] not in COMMON_HEADER_FIELDS
            and (field[1] not in SPELL_PREFIX_FIELDS or not has_spell_prefix)
            and field[1] not in seen_extra
        ):
            extra_fields.append(field)
            seen_extra.add(field[1])
    return has_header, has_spell_prefix, advanced_fields, extra_fields


def is_identifier_field(name):
    return name.endswith(("_id", "_guid")) or name in ("id", "guid")


def rust_field_type(name, field_type):
    if is_identifier_field(name):
        return "String"
    if field_type == "multi_integer":
        return "Vec<Option<i64>>"
    if name in ("affixes", "pvp_talents"):
        return "Vec<Option<i64>>"
    if name == "talents":
        return "Vec<TalentEntry>"
    if name == "gear":
        return "Vec<GearSlot>"
    if name == "active_auras":
        return "Vec<Vec<Value>>"
    return {
        "string": "String",
        "quoted_string": "String",
        "integer": "i64",
        "long": "i64",
        "float": "f64",
        "hex_uint32": "u32",
        "hex_bitfield": "u64",
        "bool_or_nil": "bool",
        "boolean_int": "bool",
        "integer_array": "Value",
        "bracket_value": "Value",
    }[field_type]


def rust_string_slice(values):
    return "&[" + ", ".join(f'"{value}"' for value in values) + "]"


def kotlin_field_type(name, field_type):
    if is_identifier_field(name):
        return "String?"
    if field_type == "multi_integer":
        return "List<Long?>?"
    if name in ("affixes", "pvp_talents"):
        return "List<Long?>?"
    if name == "talents":
        return "List<TalentEntry>?"
    if name == "gear":
        return "List<GearSlot>?"
    if name == "active_auras":
        return "List<List<JsonElement>>?"
    return {
        "string": "String?",
        "quoted_string": "String?",
        "integer": "Long?",
        "long": "Long?",
        "float": "Double?",
        "hex_uint32": "Long?",
        "hex_bitfield": "Long?",
        "bool_or_nil": "Boolean?",
        "boolean_int": "Boolean?",
        "integer_array": "JsonElement?",
        "bracket_value": "JsonElement?",
    }[field_type]


def camel_case(name):
    parts = name.split("_")
    result = parts[0] + "".join(part[:1].upper() + part[1:] for part in parts[1:])
    return f"`{result}`" if result in KOTLIN_KEYWORDS else result


def pascal_case(name):
    return "".join(part[:1].upper() + part[1:].lower() for part in name.split("_"))


def render_rust_typed_events(spec):
    names = list(spec["events"]) + list(ADDITIONAL_EVENTS)
    models = {
        name: event_model(spec, name) if name in spec["events"] else (
            False, False, [], [],
        )
        for name in names
    }
    lines = [
        "// Generated by scripts/generate_combat_log_artifacts.py; do not edit.",
        "use serde::{Deserialize, Serialize};",
        "use serde_json::{Map, Value, json};",
        "",
        "#[derive(Debug, Deserialize, Serialize)]",
        "pub struct CommonHeader {",
    ]
    common_types = {
        field["name"]: field["type"]
        for field in spec["common_header"]["fields"][1:]
    }
    for name in COMMON_HEADER_FIELDS:
        lines.append(f"    pub {name}: Option<{rust_field_type(name, common_types[name])}>,")
    lines.extend(["}", "", "#[derive(Debug, Deserialize, Serialize)]", "pub struct SpellPrefix {"])
    spell_types = {field["name"]: field["type"] for field in spec["spell_prefix"]["fields"]}
    for name in SPELL_PREFIX_FIELDS:
        lines.append(f"    pub {name}: Option<{rust_field_type(name, spell_types[name])}>,")
    lines.extend(["}", "", "#[derive(Debug, Deserialize, Serialize)]", "pub struct AdvancedLoggingBlock {"])
    advanced_types = {field["name"]: field["type"] for field in spec["advanced_logging_block"]["fields"]}
    lines.append("    pub unit: Option<String>,")
    for name in advanced_field_names(spec):
        lines.append(f"    pub {name}: Option<{rust_field_type(name, advanced_types[name])}>,")
    for name in advanced_multi_value_names(spec):
        lines.append('    #[serde(skip_serializing_if = "Option::is_none")]')
        lines.append(f"    pub {name}: Option<Vec<Option<i64>>>,")
    lines.extend(["}", ""])
    lines.extend([
        "#[derive(Debug, Deserialize, Serialize)]",
        "pub struct TalentEntry(",
        "    pub Option<i64>,",
        "    pub Option<i64>,",
        "    pub Option<i64>,",
        ");",
        "",
        "#[derive(Debug, Deserialize, Serialize)]",
        "pub struct GearSlot(",
        "    pub Option<i64>,",
        "    pub Option<i64>,",
        "    pub Vec<Option<i64>>,",
        "    pub Vec<Option<i64>>,",
        "    pub Vec<Option<i64>>,",
        ");",
        "",
    ])

    for name in names:
        has_header, has_spell, advanced_fields, extra_fields = models[name]
        lines.extend([
            "#[derive(Debug, Deserialize, Serialize)]",
            f"pub struct {pascal_case(name)}EventData {{",
        ])
        if has_header:
            lines.append("    pub header: CommonHeader,")
        if has_spell:
            lines.append("    pub spell: SpellPrefix,")
        if advanced_fields:
            lines.append("    pub advanced_block: Option<AdvancedLoggingBlock>,")
        for _, field_name, field_type, _, _ in extra_fields:
            lines.append(
                f"    pub {field_name}: Option<{rust_field_type(field_name, field_type)}>,"
            )
        lines.extend(["}", ""])
    lines.extend([
        "#[derive(Debug, Deserialize, Serialize)]",
        "pub struct UnrecognizedEventEventData {",
        "    pub event_name: String,",
        "}",
        "",
        "pub fn serialize_hex_bytes<S>(bytes: &[u8], serializer: S) -> Result<S::Ok, S::Error>",
        "where",
        "    S: serde::Serializer,",
        "{",
        "    let mut hex = String::with_capacity(bytes.len() * 2);",
        "    for &b in bytes {",
        "        use std::fmt::Write;",
        "        let _ = write!(hex, \"{:02x}\", b);",
        "    }",
        "    serializer.serialize_str(&hex)",
        "}",
        "",
        "pub fn deserialize_hex_or_array_bytes<'de, D>(deserializer: D) -> Result<Vec<u8>, D::Error>",
        "where",
        "    D: serde::Deserializer<'de>,",
        "{",
        "    struct BytesVisitor;",
        "    impl<'de> serde::de::Visitor<'de> for BytesVisitor {",
        "        type Value = Vec<u8>;",
        "        fn expecting(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {",
        "            formatter.write_str(\"a hex string or array of bytes\")",
        "        }",
        "        #[allow(clippy::manual_is_multiple_of)]",
        "        fn visit_str<E>(self, v: &str) -> Result<Self::Value, E>",
        "        where",
        "            E: serde::de::Error,",
        "        {",
        "            if v.len() % 2 != 0 {",
        "                return Err(E::custom(\"invalid odd-length hex string\"));",
        "            }",
        "            (0..v.len())",
        "                .step_by(2)",
        "                .map(|i| u8::from_str_radix(&v[i..i + 2], 16).map_err(E::custom))",
        "                .collect()",
        "        }",
        "        fn visit_seq<A>(self, mut seq: A) -> Result<Self::Value, A::Error>",
        "        where",
        "            A: serde::de::SeqAccess<'de>,",
        "        {",
        "            let mut bytes = Vec::new();",
        "            while let Some(byte) = seq.next_element()? {",
        "                bytes.push(byte);",
        "            }",
        "            Ok(bytes)",
        "        }",
        "    }",
        "    deserializer.deserialize_any(BytesVisitor)",
        "}",
        "",
        "#[derive(Debug, Deserialize, Serialize)]",
        "pub struct MalformedEventEventData {",
        "    pub reason: String,",
        "    #[serde(serialize_with = \"serialize_hex_bytes\", deserialize_with = \"deserialize_hex_or_array_bytes\")]",
        "    pub raw_bytes: Vec<u8>,",
        "}",
        "",
    ])
    lines.extend([
        "#[derive(Debug, Deserialize, Serialize)]",
        "#[serde(tag = \"type\", content = \"data\")]",
        "pub enum TypedCombatLogEvent {",
    ])
    for name in names:
        lines.append(
            f'    #[serde(rename = "{name}")] {pascal_case(name)}({pascal_case(name)}EventData),'
        )
    lines.extend([
        '    #[serde(rename = "UNRECOGNIZED_EVENT")] UnrecognizedEvent(UnrecognizedEventEventData),',
        '    #[serde(rename = "MALFORMED_EVENT")] MalformedEvent(MalformedEventEventData),',
    ])
    lines.extend(["}", "", "impl TypedCombatLogEvent {", "    #[cfg(test)]", "    pub fn event_name(&self) -> &'static str {", "        match self {"])
    for name in names:
        lines.append(
            f'            Self::{pascal_case(name)}(_) => "{name}",'
        )
    lines.extend([
        '            Self::UnrecognizedEvent(_) => "UNRECOGNIZED_EVENT",',
        '            Self::MalformedEvent(_) => "MALFORMED_EVENT",',
    ])
    lines.extend(["        }", "    }", "}", ""])
    lines.extend([
        "fn move_fields(source: &mut Map<String, Value>, target: &mut Map<String, Value>, names: &[&str]) {",
        "    for name in names {",
        "        if let Some(value) = source.remove(*name) {",
        "            target.insert((*name).to_owned(), value);",
        "        }",
        "    }",
        "}",
        "",
        "pub fn from_decoded(",
        "    event_name: &str,",
        "    mut decoded_fields: Map<String, Value>,",
        ") -> Result<TypedCombatLogEvent, serde_json::Error> {",
        "    let mut data = Map::new();",
        "    match event_name {",
    ])
    for name in names:
        has_header, has_spell, advanced_fields, extra_fields = models[name]
        lines.append(f'        "{name}" => {{')
        if has_header:
            lines.append("            let mut header = Map::new();")
            lines.append(
                f"            move_fields(&mut decoded_fields, &mut header, {rust_string_slice(COMMON_HEADER_FIELDS)});"
            )
            lines.append('            data.insert("header".to_owned(), Value::Object(header));')
        if has_spell:
            lines.append("            let mut spell = Map::new();")
            lines.append(
                f"            move_fields(&mut decoded_fields, &mut spell, {rust_string_slice(SPELL_PREFIX_FIELDS)});"
            )
            lines.append('            data.insert("spell".to_owned(), Value::Object(spell));')
        if advanced_fields:
            lines.append("            let mut advanced = Map::new();")
            extra_names = {field[1] for field in extra_fields}
            advanced_aliases = tuple(
                field[1] for field in advanced_fields if field[1] in extra_names
            )
            advanced_names = tuple(
                f"advanced_block_{field[1]}"
                if field[1] in advanced_aliases
                else field[1]
                for field in advanced_fields
            ) + advanced_multi_value_names(spec)
            lines.append(
                f"            move_fields(&mut decoded_fields, &mut advanced, {rust_string_slice(advanced_names)});"
            )
            for field_name in advanced_aliases:
                lines.append(
                    f'            if let Some(value) = advanced.remove("advanced_block_{field_name}") {{'
                )
                lines.append(
                    f'                advanced.insert("{field_name}".to_owned(), value);'
                )
                lines.append("            }")
            lines.append('            if let Some(unit) = decoded_fields.remove("advanced_block_unit") {')
            lines.append('                advanced.insert("unit".to_owned(), unit);')
            lines.append("            }")
            lines.append("            if !advanced.is_empty() {")
            lines.append('                data.insert("advanced_block".to_owned(), Value::Object(advanced));')
            lines.append("            }")
        extra_names = tuple(field[1] for field in extra_fields)
        if extra_names:
            lines.append(
                f"            move_fields(&mut decoded_fields, &mut data, {rust_string_slice(extra_names)});"
            )
        lines.extend(["        }"])
    lines.extend([
        '        _ => return Ok(TypedCombatLogEvent::UnrecognizedEvent(UnrecognizedEventEventData { event_name: event_name.to_owned() })),',
        "    }",
        "    serde_json::from_value(json!({",
        '        "type": event_name,',
        '        "data": Value::Object(data),',
        "    }))",
        "}",
        "",
    ])
    return "\n".join(lines)


def render_kotlin_domain_models(spec):
    names = list(spec["events"]) + list(ADDITIONAL_EVENTS)
    models = {
        name: event_model(spec, name) if name in spec["events"] else (
            False, False, [], [],
        )
        for name in names
    }
    lines = [
        "// Generated by scripts/generate_combat_log_artifacts.py; do not edit.",
        "package com.cacaosd.wowtelemetry.domain",
        "",
        "import kotlinx.serialization.json.JsonElement",
        "",
        "sealed interface CombatLogEvent {",
        "    val type: String",
        "}",
        "",
        "data class CommonHeader(",
    ]
    common_types = {
        field["name"]: field["type"]
        for field in spec["common_header"]["fields"][1:]
    }
    for name in COMMON_HEADER_FIELDS:
        lines.append(f"    val {camel_case(name)}: {kotlin_field_type(name, common_types[name])},")
    lines.extend([
        ")",
        "",
        "interface HasCommonHeader {",
        "    val header: CommonHeader",
        "}",
        "",
        "interface HasSpellPrefix {",
        "    val spell: SpellPrefix",
        "}",
        "",
        "interface HasBaseAmount {",
        "    val baseAmount: Long?",
        "}",
        "",
        "data class SpellPrefix(",
    ])
    spell_types = {field["name"]: field["type"] for field in spec["spell_prefix"]["fields"]}
    for name in SPELL_PREFIX_FIELDS:
        lines.append(f"    val {camel_case(name)}: {kotlin_field_type(name, spell_types[name])},")
    lines.extend([")", "", "data class AdvancedLoggingBlock("])
    lines.append("    val unit: String?,")
    advanced_types = {field["name"]: field["type"] for field in spec["advanced_logging_block"]["fields"]}
    for name in advanced_field_names(spec):
        lines.append(f"    val {camel_case(name)}: {kotlin_field_type(name, advanced_types[name])},")
    lines.extend([
        ")",
        "",
        "data class TalentEntry(",
        "    val nodeId: Long?,",
        "    val entryId: Long?,",
        "    val rank: Long?,",
        ")",
        "",
        "data class GearSlot(",
        "    val itemId: Long?,",
        "    val itemLevel: Long?,",
        "    val enchants: List<Long?>,",
        "    val bonusIds: List<Long?>,",
        "    val gems: List<Long?>,",
        ")",
        "",
    ])

    for name in names:
        has_header, has_spell, advanced_fields, extra_fields = models[name]
        class_name = f"{pascal_case(name)}Event"
        has_base_amount = any(field[1] == "base_amount" for field in extra_fields)
        interfaces = ["CombatLogEvent"]
        if has_header:
            interfaces.append("HasCommonHeader")
        if has_spell:
            interfaces.append("HasSpellPrefix")
        if has_base_amount:
            interfaces.append("HasBaseAmount")
        if not (has_header or has_spell or advanced_fields or extra_fields):
            lines.extend([
                f"data object {class_name} : {', '.join(interfaces)} {{",
                f'    override val type: String = "{name}"',
                "}",
                "",
            ])
            continue
        lines.append(f"data class {class_name}(")
        if has_header:
            lines.append("    override val header: CommonHeader,")
        if has_spell:
            lines.append("    override val spell: SpellPrefix,")
        if advanced_fields:
            lines.append("    val advancedBlock: AdvancedLoggingBlock?,")
        for _, field_name, field_type, _, _ in extra_fields:
            lines.append(
                f"    {'override ' if field_name == 'base_amount' else ''}val {camel_case(field_name)}: {kotlin_field_type(field_name, field_type)},"
            )
        if has_header or has_spell or advanced_fields or extra_fields:
            lines[-1] = lines[-1].removesuffix(",")
        lines.extend([
            f") : {', '.join(interfaces)} {{",
            f'    override val type: String = "{name}"',
            "}",
            "",
        ])
    lines.extend([
        "data class UnrecognizedEventEvent(",
        "    val eventName: String,",
        ") : CombatLogEvent {",
        '    override val type: String = "UNRECOGNIZED_EVENT"',
        "}",
        "",
        "data class MalformedEventEvent(",
        "    val reason: String,",
        "    val rawBytes: List<Int>,",
        ") : CombatLogEvent {",
        '    override val type: String = "MALFORMED_EVENT"',
        "}",
        "",
    ])
    return "\n".join(lines)


def kotlin_decoder_expression(name, field_type, receiver="data"):
    field = camel_case(name)
    if name in ("affixes", "pvp_talents"):
        return f'{receiver}.optionalLongList("{name}")'
    if name == "talents":
        return f'{receiver}.optionalTalentEntries("{name}")'
    if name == "gear":
        return f'{receiver}.optionalGearSlots("{name}")'
    if name == "active_auras":
        return f'{receiver}.optionalNestedJsonList("{name}")'
    if is_identifier_field(name) or field_type in ("string", "quoted_string"):
        return f'{receiver}.optionalString("{name}")'
    if field_type in ("integer", "long", "hex_uint32", "hex_bitfield"):
        return f'{receiver}.optionalLong("{name}")'
    if field_type == "float":
        return f'{receiver}.optionalDouble("{name}")'
    if field_type in ("bool_or_nil", "boolean_int"):
        return f'{receiver}.optionalBoolean("{name}")'
    return f'{receiver}.optionalJsonElement("{name}")'


def render_kotlin_decoder(spec):
    names = list(spec["events"]) + list(ADDITIONAL_EVENTS)
    models = {
        name: event_model(spec, name) if name in spec["events"] else (
            False, False, [], [],
        )
        for name in names
    }
    lines = [
        "// Generated by scripts/generate_combat_log_artifacts.py; do not edit.",
        "package com.cacaosd.wowtelemetry.data.network",
        "",
        "import com.cacaosd.wowtelemetry.domain.*",
        "import kotlinx.serialization.json.JsonElement",
        "import kotlinx.serialization.json.JsonArray",
        "import kotlinx.serialization.json.JsonNull",
        "import kotlinx.serialization.json.JsonObject",
        "import kotlinx.serialization.json.JsonPrimitive",
        "import kotlinx.serialization.json.booleanOrNull",
        "import kotlinx.serialization.json.doubleOrNull",
        "import kotlinx.serialization.json.intOrNull",
        "import kotlinx.serialization.json.longOrNull",
        "",
        "internal fun decodeCombatLogEvent(type: String, data: JsonObject): CombatLogEvent = when (type) {",
    ]
    for name in names:
        has_header, has_spell, advanced_fields, extra_fields = models[name]
        args = []
        if has_header:
            args.append('header = data.requiredObject("header").decodeHeader()')
        if has_spell:
            args.append('spell = data.requiredObject("spell").decodeSpellPrefix()')
        if advanced_fields:
            args.append('advancedBlock = data.optionalObject("advanced_block")?.decodeAdvancedBlock()')
        for _, field_name, field_type, _, _ in extra_fields:
            args.append(f"{camel_case(field_name)} = {kotlin_decoder_expression(field_name, field_type)}")
        if args:
            lines.append(f'    "{name}" -> {pascal_case(name)}Event(')
            lines.extend(f"        {argument}," for argument in args)
            lines.append("    )")
        else:
            lines.append(f'    "{name}" -> {pascal_case(name)}Event')
    lines.extend([
        '    "UNRECOGNIZED_EVENT" -> UnrecognizedEventEvent(data.requiredString("event_name"))',
        '    "MALFORMED_EVENT" -> MalformedEventEvent(',
        '        reason = data.requiredString("reason"),',
        '        rawBytes = data.decodeRawBytes("raw_bytes"),',
        "    )",
    ])
    lines.extend([
        '    else -> throw CombatEventDecodeException("Unknown event type: $type")',
        "}",
        "",
        "private fun JsonObject.decodeHeader() = CommonHeader(",
    ])
    common_types = {
        field["name"]: field["type"]
        for field in spec["common_header"]["fields"][1:]
    }
    for name in COMMON_HEADER_FIELDS:
        lines.append(
            f'    {camel_case(name)} = {kotlin_decoder_expression(name, common_types[name], "this")},'
        )
    lines.extend([")", "", "private fun JsonObject.decodeSpellPrefix() = SpellPrefix("])
    spell_types = {field["name"]: field["type"] for field in spec["spell_prefix"]["fields"]}
    for name in SPELL_PREFIX_FIELDS:
        lines.append(
            f'    {camel_case(name)} = {kotlin_decoder_expression(name, spell_types[name], "this")},'
        )
    lines.extend([")", "", "private fun JsonObject.decodeAdvancedBlock() = AdvancedLoggingBlock("])
    lines.append('    unit = optionalString("unit"),')
    advanced_types = {field["name"]: field["type"] for field in spec["advanced_logging_block"]["fields"]}
    for name in advanced_field_names(spec):
        lines.append(
            f'    {camel_case(name)} = {kotlin_decoder_expression(name, advanced_types[name], "this")},'
        )
    lines.extend([
        ")",
        "",
        'private fun JsonObject.requiredString(name: String): String =',
        "    (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content",
        '        ?: throw CombatEventDecodeException("\'$name\' must be a string")',
        "",
        'private fun JsonObject.requiredObject(name: String): JsonObject =',
        "    this[name] as? JsonObject",
        "        ?: throw CombatEventDecodeException(\"Event data must include object '$name'\")",
        "",
        'private fun JsonObject.optionalObject(name: String): JsonObject? = when (val value = this[name]) {',
        "    null, JsonNull -> null",
        "    is JsonObject -> value",
        "    else -> throw CombatEventDecodeException(\"'$name' must be an object or null\")",
        "}",
        "",
        'private fun JsonObject.optionalString(name: String): String? = when (val value = this[name]) {',
        "    null, JsonNull -> null",
        "    is JsonPrimitive -> if (value.isString) value.content else throw CombatEventDecodeException(\"'$name' must be a string or null\")",
        "    else -> throw CombatEventDecodeException(\"'$name' must be a string or null\")",
        "}",
        "",
        'private fun JsonObject.optionalLong(name: String): Long? = when (val value = this[name]) {',
        "    null, JsonNull -> null",
        "    is JsonPrimitive -> if (!value.isString) value.longOrNull ?: throw CombatEventDecodeException(\"'$name' must be an integer or null\") else throw CombatEventDecodeException(\"'$name' must be an integer or null\")",
        "    else -> throw CombatEventDecodeException(\"'$name' must be an integer or null\")",
        "}",
        "",
        'private fun JsonObject.optionalDouble(name: String): Double? = when (val value = this[name]) {',
        "    null, JsonNull -> null",
        "    is JsonPrimitive -> if (!value.isString) value.doubleOrNull ?: throw CombatEventDecodeException(\"'$name' must be a number or null\") else throw CombatEventDecodeException(\"'$name' must be a number or null\")",
        "    else -> throw CombatEventDecodeException(\"'$name' must be a number or null\")",
        "}",
        "",
        'private fun JsonObject.optionalBoolean(name: String): Boolean? = when (val value = this[name]) {',
        "    null, JsonNull -> null",
        "    is JsonPrimitive -> if (!value.isString) value.booleanOrNull ?: throw CombatEventDecodeException(\"'$name' must be a boolean or null\") else throw CombatEventDecodeException(\"'$name' must be a boolean or null\")",
        "    else -> throw CombatEventDecodeException(\"'$name' must be a boolean or null\")",
        "}",
        "",
        'private fun JsonObject.optionalJsonElement(name: String): JsonElement? =',
        "    this[name]?.takeUnless { it == JsonNull }",
        "",
        'private fun JsonObject.decodeRawBytes(name: String): List<Int> = when (val value = this[name]) {',
        '    is JsonPrimitive -> if (value.isString) {',
        '        val hex = value.content',
        '        if (hex.length % 2 != 0) throw CombatEventDecodeException("\'$name\' has invalid hex length")',
        '        hex.chunked(2).map { it.toIntOrNull(16) ?: throw CombatEventDecodeException("\'$name\' has invalid hex characters") }',
        '    } else throw CombatEventDecodeException("\'$name\' must be a hex string or byte array")',
        '    is JsonArray -> value.mapIndexed { index, item ->',
        '        val number = (item as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull',
        '            ?: throw CombatEventDecodeException("\'$name[$index]\' must be an integer")',
        '        if (number !in 0..255) throw CombatEventDecodeException("\'$name[$index]\' must be a byte value")',
        '        number',
        '    }',
        '    else -> throw CombatEventDecodeException("\'$name\' must be a hex string or byte array")',
        '}',
        "",
        'private fun JsonObject.optionalLongList(name: String): List<Long?>? = when (val value = this[name]) {',
        "    null, JsonNull -> null",
        '    is JsonArray -> value.longItems(name)',
        "    else -> throw CombatEventDecodeException(\"'$name' must be an array or null\")",
        "}",
        "",
        'private fun JsonObject.optionalTalentEntries(name: String): List<TalentEntry>? = when (val value = this[name]) {',
        "    null, JsonNull -> null",
        "    is JsonArray -> value.mapIndexed { index, entry ->",
        "        val fields = entry as? JsonArray ?: throw CombatEventDecodeException(\"'$name[$index]' must be an array\")",
        "        if (fields.size != 3) throw CombatEventDecodeException(\"'$name[$index]' must contain 3 values\")",
        '        TalentEntry(fields[0].longItemOrNull("$name[$index][0]"), fields[1].longItemOrNull("$name[$index][1]"), fields[2].longItemOrNull("$name[$index][2]"))',
        "    }",
        "    else -> throw CombatEventDecodeException(\"'$name' must be an array or null\")",
        "}",
        "",
        'private fun JsonObject.optionalGearSlots(name: String): List<GearSlot>? = when (val value = this[name]) {',
        "    null, JsonNull -> null",
        "    is JsonArray -> value.mapIndexed { index, slot ->",
        "        val fields = slot as? JsonArray ?: throw CombatEventDecodeException(\"'$name[$index]' must be an array\")",
        "        if (fields.size != 5) throw CombatEventDecodeException(\"'$name[$index]' must contain 5 values\")",
        '        GearSlot(fields[0].longItemOrNull("$name[$index][0]"), fields[1].longItemOrNull("$name[$index][1]"), fields[2].longArray("$name[$index][2]"), fields[3].longArray("$name[$index][3]"), fields[4].longArray("$name[$index][4]"))',
        "    }",
        "    else -> throw CombatEventDecodeException(\"'$name' must be an array or null\")",
        "}",
        "",
        'private fun JsonObject.optionalNestedJsonList(name: String): List<List<JsonElement>>? = when (val value = this[name]) {',
        "    null, JsonNull -> null",
        "    is JsonArray -> value.mapIndexed { index, item ->",
        "        item as? JsonArray ?: throw CombatEventDecodeException(\"'$name[$index]' must be an array\")",
        "    }",
        "    else -> throw CombatEventDecodeException(\"'$name' must be an array or null\")",
        "}",
        "",
        'private fun JsonArray.longItems(field: String): List<Long?> =',
        '    mapIndexed { index, value -> value.longItemOrNull("$field[$index]") }',
        "",
        'private fun JsonElement.longArray(field: String): List<Long?> =',
        "    (this as? JsonArray)?.longItems(field)",
        "        ?: throw CombatEventDecodeException(\"'$field' must be an array\")",
        "",
        'private fun JsonElement.longItemOrNull(field: String): Long? = when (this) {',
        "    JsonNull -> null",
        "    is JsonPrimitive -> if (!isString) longOrNull ?: throw CombatEventDecodeException(\"'$field' must be an integer or null\") else throw CombatEventDecodeException(\"'$field' must be an integer or null\")",
        "    else -> throw CombatEventDecodeException(\"'$field' must be an integer or null\")",
        "}",
        "",
    ])
    return "\n".join(lines)


PROTO_SCALARS = {
    "string": "string",
    "quoted_string": "string",
    "integer": "int64",
    "long": "int64",
    "float": "double",
    "hex_uint32": "uint64",
    "hex_bitfield": "uint64",
    "bool_or_nil": "bool",
    "boolean_int": "bool",
    "integer_array": "JsonValue",
    "bracket_value": "JsonValue",
    "multi_integer": "NullableIntList",
}
PROTO_COMPOUNDS = {
    "affixes": "NullableIntList",
    "pvp_talents": "NullableIntList",
    "talents": "Talents",
    "gear": "Gears",
    "active_auras": "ActiveAuras",
}


def proto_field_type(name, field_type):
    """Return (proto type, has explicit `optional` marker)."""
    if name in PROTO_COMPOUNDS:
        return PROTO_COMPOUNDS[name], False
    if field_type == "multi_integer":
        return "NullableIntList", False
    if is_identifier_field(name):
        return "string", True
    proto_type = PROTO_SCALARS[field_type]
    return proto_type, proto_type != "JsonValue"


def proto_message_name(event_name):
    return pascal_case(event_name)


def block_field_types(spec):
    common = {f["name"]: f["type"] for f in spec["common_header"]["fields"][1:]}
    spell = {f["name"]: f["type"] for f in spec["spell_prefix"]["fields"]}
    advanced = {f["name"]: f["type"] for f in spec["advanced_logging_block"]["fields"]}
    return (
        [(n, common[n]) for n in COMMON_HEADER_FIELDS],
        [(n, spell[n]) for n in SPELL_PREFIX_FIELDS],
        [("unit", "string")]
        + [(n, advanced[n]) for n in advanced_field_names(spec)]
        + [(n, "multi_integer") for n in advanced_multi_value_names(spec)],
    )


def event_models(spec):
    names = list(spec["events"]) + list(ADDITIONAL_EVENTS)
    return names, {
        name: event_model(spec, name) if name in spec["events"] else (False, False, [], [])
        for name in names
    }


def proto_field_line(name, field_type, number, indent="  "):
    proto_type, explicit_optional = proto_field_type(name, field_type)
    prefix = "optional " if explicit_optional else ""
    return f"{indent}{prefix}{proto_type} {name} = {number};"


PROTO_PREAMBLE = """// Generated by scripts/generate_combat_log_artifacts.py; do not edit.
//
// Binary form of the daemon's WebSocket contract. Existing field numbers must
// remain stable; new event types may specify an explicit protoTag in the spec.
syntax = "proto3";

package wowtelemetry.v1;

option java_package = "com.cacaosd.wowtelemetry.data.proto";
option java_multiple_files = true;

// Recursive JSON-like value for bracket/array fields without a fixed shape.
message JsonValue {
  oneof kind {
    bool null_value = 1;
    bool bool_value = 2;
    sint64 int_value = 3;
    double double_value = 4;
    string string_value = 5;
    JsonList list_value = 6;
  }
}

message JsonList {
  repeated JsonValue values = 1;
}

message NullableInt {
  optional int64 value = 1;
}

message NullableIntList {
  repeated NullableInt values = 1;
}

message Talent {
  optional int64 node_id = 1;
  optional int64 entry_id = 2;
  optional int64 rank = 3;
}

message Talents {
  repeated Talent entries = 1;
}

message Gear {
  optional int64 item_id = 1;
  optional int64 item_level = 2;
  NullableIntList enchants = 3;
  NullableIntList bonus_ids = 4;
  NullableIntList gems = 5;
}

message Gears {
  repeated Gear slots = 1;
}

message ActiveAuras {
  repeated JsonList entries = 1;
}

// One frame per WebSocket binary message. seq is 0 for frames outside the
// replayable sequence (HELLO, REPLAY_GAP, CLEAR_LOG_RESULT).
message Envelope {
  uint64 seq = 1;
  oneof body {
    LogEvent event = 2;
    Control control = 3;
  }
}

message Control {
  oneof kind {
    Hello hello = 1;
    Empty log_caught_up = 2;
    Empty log_cleared = 3;
    ReplayGap replay_gap = 4;
    ClearLogResult clear_log_result = 5;
  }
}

message Empty {}

message Hello {
  uint64 epoch = 1;
  uint64 last_seq = 2;
  uint32 protocol_version = 3;
}

enum ReplayGapReason {
  REPLAY_GAP_REASON_UNSPECIFIED = 0;
  EPOCH_CHANGED = 1;
  INVALID_RESUME = 2;
  BUFFER_EVICTED = 3;
}

message ReplayGap {
  ReplayGapReason reason = 1;
  optional uint64 missed_from = 2;
  optional uint64 available_from = 3;
}

message ClearLogResult {
  bool success = 1;
  optional string message = 2;
}

// Client to daemon.
message Command {
  oneof kind {
    Resume resume = 1;
    Empty clear_log = 2;
  }
}

message Resume {
  uint64 epoch = 1;
  uint64 from_seq = 2;
}

message Header {
%(header)s
}

message Spell {
%(spell)s
}

message AdvancedBlock {
%(advanced)s
}

message UnrecognizedEvent {
  string event_name = 1;
}

message MalformedEvent {
  string reason = 1;
  bytes raw_bytes = 2;
}
"""

PROTOCOL_VERSION = 1


def render_proto(spec):
    names, models = event_models(spec)
    header_fields, spell_fields, advanced_fields = block_field_types(spec)
    text = PROTO_PREAMBLE % {
        "header": "\n".join(
            proto_field_line(n, t, i) for i, (n, t) in enumerate(header_fields, 1)
        ),
        "spell": "\n".join(
            proto_field_line(n, t, i) for i, (n, t) in enumerate(spell_fields, 1)
        ),
        "advanced": "\n".join(
            proto_field_line(n, t, i) for i, (n, t) in enumerate(advanced_fields, 1)
        ),
    }
    lines = [text.rstrip("\n"), ""]
    for name in names:
        has_header, has_spell, advanced, extra = models[name]
        lines.append(f"message {proto_message_name(name)} {{")
        if has_header:
            lines.append("  Header header = 1;")
        if has_spell:
            lines.append("  Spell spell = 2;")
        if advanced:
            lines.append("  AdvancedBlock advanced_block = 3;")
        for number, (_, field_name, field_type, _, _) in enumerate(extra, 4):
            lines.append(proto_field_line(field_name, field_type, number))
        lines.extend(["}", ""])
    lines.extend([
        "message LogEvent {",
        "  string timestamp = 1;",
        "  // Raw ordered fields; null_fields lists the indexes that were nil.",
        "  repeated string fields = 2;",
        "  repeated uint32 null_fields = 3;",
        "  oneof data {",
    ])
    legacy_names = [name for name in names if "protoTag" not in spec["events"].get(name, {})]
    members = [(proto_message_name(n), n.lower()) for n in legacy_names]
    members += [("UnrecognizedEvent", "unrecognized_event"), ("MalformedEvent", "malformed_event")]
    used_tags = set(range(10, 10 + len(members)))
    for number, (message, field) in enumerate(members, 10):
        lines.append(f"    {message} {field} = {number};")
    for name in names:
        tag = spec["events"].get(name, {}).get("protoTag")
        if tag is not None:
            if not isinstance(tag, int) or tag < 10 or tag in used_tags or 19000 <= tag <= 19999 or tag > 536870911:
                raise ValueError(f"invalid or duplicate Protobuf tag {tag} for {name}")
            used_tags.add(tag)
            lines.append(f"    {proto_message_name(name)} {name.lower()} = {tag};")
    lines.extend(["  }", "}", ""])
    return "\n".join(lines)


def rust_proto_value(name, field_type, expr):
    if field_type == "multi_integer":
        return f"{expr}.map(pb::NullableIntList::from)"
    if name in PROTO_COMPOUNDS:
        return f"{expr}.map(pb::{PROTO_COMPOUNDS[name]}::from)"
    if field_type == "hex_uint32" and not is_identifier_field(name):
        return f"{expr}.map(u64::from)"
    if field_type in ("integer_array", "bracket_value") and not is_identifier_field(name):
        return f"{expr}.map(pb::JsonValue::from)"
    return expr


def render_rust_proto_events(spec):
    names, models = event_models(spec)
    header_fields, spell_fields, advanced_fields = block_field_types(spec)
    lines = [
        "// Generated by scripts/generate_combat_log_artifacts.py; do not edit.",
        "use crate::pb;",
        "use crate::typed_events as typed;",
        "",
    ]
    for typed_name, pb_name, fields in (
        ("CommonHeader", "Header", header_fields),
        ("SpellPrefix", "Spell", spell_fields),
        ("AdvancedLoggingBlock", "AdvancedBlock", advanced_fields),
    ):
        lines.extend([
            f"impl From<typed::{typed_name}> for pb::{pb_name} {{",
            f"    fn from(value: typed::{typed_name}) -> Self {{",
            "        Self {",
        ])
        for name, field_type in fields:
            lines.append(f"            {name}: {rust_proto_value(name, field_type, f'value.{name}')},")
        lines.extend(["        }", "    }", "}", ""])

    lines.extend([
        "impl From<typed::TypedCombatLogEvent> for pb::log_event::Data {",
        "    fn from(event: typed::TypedCombatLogEvent) -> Self {",
        "        match event {",
    ])
    for name in names:
        has_header, has_spell, advanced, extra = models[name]
        pascal = pascal_case(name)
        if not (has_header or has_spell or advanced or extra):
            lines.append(
                f"            typed::TypedCombatLogEvent::{pascal}(_) => Self::{pascal}(pb::{pascal} {{}}),"
            )
            continue
        lines.append(f"            typed::TypedCombatLogEvent::{pascal}(data) => Self::{pascal}(pb::{pascal} {{")
        if has_header:
            lines.append("                header: Some(data.header.into()),")
        if has_spell:
            lines.append("                spell: Some(data.spell.into()),")
        if advanced:
            lines.append("                advanced_block: data.advanced_block.map(Into::into),")
        for _, field_name, field_type, _, _ in extra:
            lines.append(
                f"                {field_name}: {rust_proto_value(field_name, field_type, f'data.{field_name}')},"
            )
        lines.append("            }),")
    lines.extend([
        "            typed::TypedCombatLogEvent::UnrecognizedEvent(data) => {",
        "                Self::UnrecognizedEvent(pb::UnrecognizedEvent {",
        "                    event_name: data.event_name,",
        "                })",
        "            }",
        "            typed::TypedCombatLogEvent::MalformedEvent(data) => {",
        "                Self::MalformedEvent(pb::MalformedEvent {",
        "                    reason: data.reason,",
        "                    raw_bytes: data.raw_bytes,",
        "                })",
        "            }",
        "        }",
        "    }",
        "}",
        "",
    ])
    return "\n".join(lines)


def kotlin_proto_value(name, field_type):
    field = name
    if field_type == "multi_integer":
        return f"{field}?.toLongs()"
    if name in PROTO_COMPOUNDS:
        converter = {
            "NullableIntList": "toLongs",
            "Talents": "toTalentEntries",
            "Gears": "toGearSlots",
            "ActiveAuras": "toActiveAuras",
        }[PROTO_COMPOUNDS[name]]
        return f"{field}?.{converter}()"
    if not is_identifier_field(name) and field_type in ("integer_array", "bracket_value"):
        return f"{field}?.toJsonElement()"
    return field


def render_kotlin_proto_mapper(spec):
    names, models = event_models(spec)
    header_fields, spell_fields, advanced_fields = block_field_types(spec)
    lines = [
        "// Generated by scripts/generate_combat_log_artifacts.py; do not edit.",
        "package com.cacaosd.wowtelemetry.data.mapper",
        "",
        "import com.cacaosd.wowtelemetry.data.model.CombatEventDecodeException",
        "import com.cacaosd.wowtelemetry.data.proto.*",
        "import com.cacaosd.wowtelemetry.domain.*",
        "",
        "internal fun LogEvent.toCombatLogEvent(): CombatLogEvent =",
    ]
    members = [n.lower() for n in names] + ["unrecognized_event", "malformed_event"]
    for member in members:
        lines.append(f"    {member}?.toDomain()")
        lines.append("        ?:")
    lines[-1] = '        ?: throw CombatEventDecodeException("Log event has no event data")'
    lines.append("")
    for domain_name, pb_name, fields in (
        ("CommonHeader", "Header", header_fields),
        ("SpellPrefix", "Spell", spell_fields),
        ("AdvancedLoggingBlock", "AdvancedBlock", advanced_fields),
    ):
        lines.append(f"private fun {pb_name}.toDomain() = {domain_name}(")
        for name, field_type in fields:
            lines.append(f"    {camel_case(name)} = {kotlin_proto_value(name, field_type)},")
        lines.extend([")", ""])
    for name in names:
        has_header, has_spell, advanced, extra = models[name]
        pascal = pascal_case(name)
        if not (has_header or has_spell or advanced or extra):
            lines.append(f"private fun {pascal}.toDomain(): CombatLogEvent = {pascal}Event")
            lines.append("")
            continue
        lines.append(f"private fun {pascal}.toDomain() = {pascal}Event(")
        if has_header:
            lines.append('    header = requireNotNull(header_) { "Missing header" }.toDomain(),')
        if has_spell:
            lines.append('    spell = requireNotNull(spell) { "Missing spell" }.toDomain(),')
        if advanced:
            lines.append("    advancedBlock = advanced_block?.toDomain(),")
        for _, field_name, field_type, _, _ in extra:
            lines.append(
                f"    {camel_case(field_name)} = {kotlin_proto_value(field_name, field_type)},"
            )
        lines.extend([")", ""])
    lines.extend([
        "private fun UnrecognizedEvent.toDomain() = UnrecognizedEventEvent(event_name)",
        "",
        "private fun MalformedEvent.toDomain() = MalformedEventEvent(",
        "    reason = reason,",
        "    rawBytes = raw_bytes.toByteArray().map { it.toInt() and 0xFF },",
        ")",
        "",
    ])
    return "\n".join(lines)



def json_safe(value):
    if isinstance(value, (datetime.date, datetime.datetime)):
        return value.isoformat()
    if isinstance(value, dict):
        return {key: json_safe(item) for key, item in value.items()}
    if isinstance(value, list):
        return [json_safe(item) for item in value]
    return value


def format_rust(source):
    result = subprocess.run(
        ["rustfmt", "--edition", "2024", "--emit", "stdout"],
        input=source,
        capture_output=True,
        text=True,
        check=False,
    )
    if result.returncode:
        raise RuntimeError(f"rustfmt failed: {result.stderr.strip()}")
    return result.stdout


def artifacts(spec):
    return {
        RUST_PATH: format_rust(render_rust(spec)),
        TYPED_RUST_PATH: format_rust(render_rust_typed_events(spec)),
        JSON_SPEC_PATH: json.dumps(json_safe(spec), indent=2, ensure_ascii=False) + "\n",
        EVENT_SCHEMA_PATH: render_event_schema(spec),
        PROTO_PATH: render_proto(spec),
        KOTLIN_PROTO_PATH: render_proto(spec),
        RUST_PROTO_PATH: format_rust(render_rust_proto_events(spec)),
        KOTLIN_PROTO_MAPPER_PATH: render_kotlin_proto_mapper(spec),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--check",
        action="store_true",
        help="fail if generated files do not match the YAML specification",
    )
    args = parser.parse_args()

    spec = yaml.safe_load(SPEC_PATH.read_text(encoding="utf-8"))
    if not isinstance(spec.get("events"), dict):
        raise ValueError("specification must define an events mapping")

    failed = False
    for path, content in artifacts(spec).items():
        if args.check:
            if not path.exists() or path.read_text(encoding="utf-8") != content:
                print(f"out of date: {path.relative_to(WORKSPACE)}", file=sys.stderr)
                failed = True
        else:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content, encoding="utf-8")
            print(f"generated {path.relative_to(WORKSPACE)}")
    return 1 if failed else 0


if __name__ == "__main__":
    raise SystemExit(main())
