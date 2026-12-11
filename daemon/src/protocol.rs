//! Wire formats for the WebSocket stream: protobuf (default) and JSON.

use prost::Message as _;
use serde_json::{Value, json};
use tungstenite::Message;

use crate::parser::CombatEvent;
use crate::pb;
use crate::typed_events::{GearSlot, TalentEntry};

pub const PROTOCOL_VERSION: u32 = 2;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum WireFormat {
    Protobuf,
    Json,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ReplayGapReason {
    EpochChanged,
    InvalidResume,
    BufferEvicted {
        missed_from: u64,
        available_from: u64,
    },
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Control {
    Hello {
        epoch: u64,
        last_seq: u64,
    },
    LogCaughtUp,
    LogCleared,
    ReplayGap(ReplayGapReason),
    ClearLogResult {
        success: bool,
        message: Option<String>,
    },
}

impl Control {
    pub fn to_json(&self) -> String {
        match self {
            Self::Hello { epoch, last_seq } => {
                json!({"control": "HELLO", "epoch": epoch, "last_seq": last_seq, "protocol_version": PROTOCOL_VERSION})
            }
            Self::LogCaughtUp => json!({"control": "LOG_CAUGHT_UP"}),
            Self::LogCleared => json!({"control": "LOG_CLEARED"}),
            Self::ReplayGap(ReplayGapReason::EpochChanged) => {
                json!({"control": "REPLAY_GAP", "reason": "EPOCH_CHANGED"})
            }
            Self::ReplayGap(ReplayGapReason::InvalidResume) => {
                json!({"control": "REPLAY_GAP", "reason": "INVALID_RESUME"})
            }
            Self::ReplayGap(ReplayGapReason::BufferEvicted {
                missed_from,
                available_from,
            }) => json!({
                "control": "REPLAY_GAP",
                "reason": "BUFFER_EVICTED",
                "missed_from": missed_from,
                "available_from": available_from
            }),
            Self::ClearLogResult { success, message } => {
                let mut value = json!({"control": "CLEAR_LOG_RESULT", "success": success});
                if let Some(message) = message {
                    value["message"] = Value::String(message.clone());
                }
                value
            }
        }
        .to_string()
    }

    fn to_pb(&self) -> pb::Control {
        use pb::control::Kind;
        let kind = match self {
            Self::Hello { epoch, last_seq } => Kind::Hello(pb::Hello {
                epoch: *epoch,
                last_seq: *last_seq,
                protocol_version: PROTOCOL_VERSION,
            }),
            Self::LogCaughtUp => Kind::LogCaughtUp(pb::Empty {}),
            Self::LogCleared => Kind::LogCleared(pb::Empty {}),
            Self::ReplayGap(reason) => Kind::ReplayGap(match reason {
                ReplayGapReason::EpochChanged => pb::ReplayGap {
                    reason: pb::ReplayGapReason::EpochChanged.into(),
                    ..Default::default()
                },
                ReplayGapReason::InvalidResume => pb::ReplayGap {
                    reason: pb::ReplayGapReason::InvalidResume.into(),
                    ..Default::default()
                },
                ReplayGapReason::BufferEvicted {
                    missed_from,
                    available_from,
                } => pb::ReplayGap {
                    reason: pb::ReplayGapReason::BufferEvicted.into(),
                    missed_from: Some(*missed_from),
                    available_from: Some(*available_from),
                },
            }),
            Self::ClearLogResult { success, message } => Kind::ClearLogResult(pb::ClearLogResult {
                success: *success,
                message: message.clone(),
            }),
        };
        pb::Control { kind: Some(kind) }
    }
}

/// Prepends `seq` to a serialized JSON object.
pub fn json_with_seq(seq: u64, payload: &str) -> String {
    let body = payload.strip_prefix('{').unwrap_or(payload);
    let separator = if body.starts_with('}') { "" } else { "," };
    format!(r#"{{"seq":{seq}{separator}{body}"#)
}

/// Builds a control frame in `format`; unsequenced frames carry seq 0 in protobuf and no seq in JSON.
pub fn control_message(format: WireFormat, seq: Option<u64>, control: &Control) -> Message {
    match format {
        WireFormat::Protobuf => Message::Binary(encode_control(seq.unwrap_or(0), control).into()),
        WireFormat::Json => {
            let json = control.to_json();
            Message::Text(
                match seq {
                    Some(seq) => json_with_seq(seq, &json),
                    None => json,
                }
                .into(),
            )
        }
    }
}

/// Builds a sequenced event frame in `format`; `json` is the already serialized event, if any.
pub fn event_message(
    format: WireFormat,
    seq: u64,
    event: CombatEvent<'_>,
    json: Option<&str>,
) -> Result<Message, serde_json::Error> {
    Ok(match format {
        WireFormat::Protobuf => Message::Binary(encode_event(seq, log_event(event)).into()),
        WireFormat::Json => {
            let json_with_seq = match json {
                Some(json) => json_with_seq(seq, json),
                None => json_with_seq(seq, &serde_json::to_string(&event)?),
            };
            Message::Text(json_with_seq.into())
        }
    })
}

/// Encodes a control frame as a protobuf binary message body.
pub fn encode_control(seq: u64, control: &Control) -> Vec<u8> {
    pb::Envelope {
        seq,
        body: Some(pb::envelope::Body::Control(control.to_pb())),
    }
    .encode_to_vec()
}

/// Encodes an event frame as a protobuf binary message body.
pub fn encode_event(seq: u64, event: pb::LogEvent) -> Vec<u8> {
    pb::Envelope {
        seq,
        body: Some(pb::envelope::Body::Event(event)),
    }
    .encode_to_vec()
}

/// Converts a parsed event into its protobuf form, preserving the raw fields.
pub fn log_event(event: CombatEvent<'_>) -> pb::LogEvent {
    let mut fields = Vec::with_capacity(event.fields.len());
    let mut null_fields = Vec::new();
    for (index, field) in event.fields.into_iter().enumerate() {
        match field {
            Some(value) => fields.push(value.into_owned()),
            None => {
                fields.push(String::new());
                null_fields.push(index as u32);
            }
        }
    }
    pb::LogEvent {
        timestamp: event.timestamp.into_owned(),
        fields,
        null_fields,
        data: Some(event.typed_event.into()),
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Command {
    Resume {
        epoch: Option<u64>,
        from_seq: Option<u64>,
    },
    ClearLog,
}

impl Command {
    pub fn from_json(text: &str) -> Result<Self, String> {
        let request: Value =
            serde_json::from_str(text).map_err(|error| format!("Invalid command JSON: {error}"))?;
        match request.get("command").and_then(Value::as_str) {
            Some("RESUME") => Ok(Self::Resume {
                epoch: request.get("epoch").and_then(Value::as_u64),
                from_seq: request.get("from_seq").and_then(Value::as_u64),
            }),
            Some("CLEAR_LOG") => Ok(Self::ClearLog),
            _ => Err("Unsupported WebSocket command.".to_owned()),
        }
    }

    pub fn from_protobuf(bytes: &[u8]) -> Result<Self, String> {
        let command =
            pb::Command::decode(bytes).map_err(|error| format!("Invalid command: {error}"))?;
        match command.kind {
            Some(pb::command::Kind::Resume(resume)) => Ok(Self::Resume {
                epoch: Some(resume.epoch),
                from_seq: Some(resume.from_seq),
            }),
            Some(pb::command::Kind::ClearLog(_)) => Ok(Self::ClearLog),
            None => Err("Unsupported WebSocket command.".to_owned()),
        }
    }
}

impl From<Value> for pb::JsonValue {
    fn from(value: Value) -> Self {
        use pb::json_value::Kind;
        let kind = match value {
            Value::Null => Kind::NullValue(true),
            Value::Bool(value) => Kind::BoolValue(value),
            Value::Number(number) => match number.as_i64() {
                Some(value) => Kind::IntValue(value),
                None => Kind::DoubleValue(number.as_f64().unwrap_or(f64::NAN)),
            },
            Value::String(value) => Kind::StringValue(value),
            Value::Array(values) => Kind::ListValue(values.into()),
            // The parser never produces objects; keep their JSON text rather than drop them.
            Value::Object(object) => Kind::StringValue(Value::Object(object).to_string()),
        };
        Self { kind: Some(kind) }
    }
}

impl From<Vec<Value>> for pb::JsonList {
    fn from(values: Vec<Value>) -> Self {
        Self {
            values: values.into_iter().map(Into::into).collect(),
        }
    }
}

impl From<Vec<Option<i64>>> for pb::NullableIntList {
    fn from(values: Vec<Option<i64>>) -> Self {
        Self {
            values: values
                .into_iter()
                .map(|value| pb::NullableInt { value })
                .collect(),
        }
    }
}

impl From<Vec<TalentEntry>> for pb::Talents {
    fn from(entries: Vec<TalentEntry>) -> Self {
        Self {
            entries: entries
                .into_iter()
                .map(|TalentEntry(node_id, entry_id, rank)| pb::Talent {
                    node_id,
                    entry_id,
                    rank,
                })
                .collect(),
        }
    }
}

impl From<Vec<GearSlot>> for pb::Gears {
    fn from(slots: Vec<GearSlot>) -> Self {
        Self {
            slots: slots
                .into_iter()
                .map(
                    |GearSlot(item_id, item_level, enchants, bonus_ids, gems)| pb::Gear {
                        item_id,
                        item_level,
                        enchants: Some(enchants.into()),
                        bonus_ids: Some(bonus_ids.into()),
                        gems: Some(gems.into()),
                    },
                )
                .collect(),
        }
    }
}

impl From<Vec<Vec<Value>>> for pb::ActiveAuras {
    fn from(entries: Vec<Vec<Value>>) -> Self {
        Self {
            entries: entries.into_iter().map(Into::into).collect(),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::parser::parse_line;

    #[test]
    fn protobuf_event_preserves_typed_data_and_raw_fields() {
        let event = parse_line(
            b"10/28 15:04:05.123  SPELL_DAMAGE,Player-1,Mage,0x511,0,Creature-2,nil,0x10,0,1234,Fireball,4,250,0",
        );
        let bytes = encode_event(7, log_event(event));
        let envelope = pb::Envelope::decode(bytes.as_slice()).unwrap();
        assert_eq!(envelope.seq, 7);
        let Some(pb::envelope::Body::Event(event)) = envelope.body else {
            panic!("expected event body");
        };
        assert_eq!(event.timestamp, "10/28 15:04:05.123");
        assert_eq!(event.fields[1], "Mage");
        assert_eq!(event.null_fields, vec![5]);
        let Some(pb::log_event::Data::SpellDamage(damage)) = event.data else {
            panic!("expected SPELL_DAMAGE");
        };
        assert_eq!(damage.base_amount, Some(250));
        assert_eq!(damage.header.unwrap().source_flags, Some(0x511));
        assert_eq!(damage.spell.unwrap().spell_id.as_deref(), Some("1234"));
    }

    #[test]
    fn protobuf_preserves_multi_value_advanced_power_fields() {
        let line = b"11/28/2026 22:28:56.7920  SPELL_CAST_SUCCESS,Player-1,Caster,0x512,0,Player-2,Target,0x512,0,85673,Word of Glory,0x2,Player-1,0000000000000000,951800,951800,3788,646,3104,675,453,0,9|0,4|250000,5|250000,3|37500,-946.76,3118.22,1004,1.9153,334";
        let bytes = encode_event(7, log_event(parse_line(line)));
        let envelope = pb::Envelope::decode(bytes.as_slice()).unwrap();
        let Some(pb::envelope::Body::Event(event)) = envelope.body else {
            panic!("expected event body");
        };
        assert_eq!(event.fields[22], "4|250000");
        let Some(pb::log_event::Data::SpellCastSuccess(cast)) = event.data else {
            panic!("expected SPELL_CAST_SUCCESS");
        };
        let block = cast.advanced_block.unwrap();
        for (scalar, values, expected) in [
            (block.power_type, block.power_type_values, [9, 0]),
            (block.current_power, block.current_power_values, [4, 250000]),
            (block.max_power, block.max_power_values, [5, 250000]),
            (block.power_cost, block.power_cost_values, [3, 37500]),
        ] {
            assert_eq!(scalar, None);
            assert_eq!(
                values
                    .unwrap()
                    .values
                    .into_iter()
                    .map(|value| value.value)
                    .collect::<Vec<_>>(),
                expected.into_iter().map(Some).collect::<Vec<_>>()
            );
        }
    }

    #[test]
    fn protobuf_party_kill_and_existing_event_tags_are_stable() {
        let line =
            b"11/28 22:16:44.787  PARTY_KILL,Player-1,Killer,0x512,0,Creature-2,Target,0x10,0,0";
        let bytes = encode_event(7, log_event(parse_line(line)));
        let envelope = pb::Envelope::decode(bytes.as_slice()).unwrap();
        let Some(pb::envelope::Body::Event(event)) = envelope.body else {
            panic!("expected event body");
        };
        assert_eq!(event.fields[8], "0");
        let Some(pb::log_event::Data::PartyKill(kill)) = event.data else {
            panic!("expected PARTY_KILL");
        };
        assert_eq!(kill.unknown.as_deref(), Some("0"));
        let header = kill.header.unwrap();
        assert_eq!(header.source_guid.as_deref(), Some("Player-1"));
        assert_eq!(header.dest_guid.as_deref(), Some("Creature-2"));

        for (data, tag) in [
            (
                pb::log_event::Data::PlayerRegenDisabled(pb::PlayerRegenDisabled {}),
                72,
            ),
            (
                pb::log_event::Data::PlayerRegenEnabled(pb::PlayerRegenEnabled {}),
                73,
            ),
            (
                pb::log_event::Data::UnrecognizedEvent(pb::UnrecognizedEvent::default()),
                74,
            ),
            (
                pb::log_event::Data::MalformedEvent(pb::MalformedEvent::default()),
                75,
            ),
            (pb::log_event::Data::PartyKill(pb::PartyKill::default()), 76),
            (
                pb::log_event::Data::SpellCreate(pb::SpellCreate::default()),
                77,
            ),
            (
                pb::log_event::Data::EnchantRemoved(pb::EnchantRemoved::default()),
                78,
            ),
            (
                pb::log_event::Data::EnchantApplied(pb::EnchantApplied::default()),
                79,
            ),
        ] {
            let event = pb::LogEvent {
                data: Some(data),
                ..Default::default()
            };
            let encoded = event.encode_to_vec();
            let wire_key = u32::from(encoded[0] & 0x7f) | (u32::from(encoded[1]) << 7);
            assert_eq!(wire_key >> 3, tag);
        }
    }

    #[test]
    fn protobuf_spell_create_preserves_header_and_spell() {
        let line = b"11/28 22:18:11.3540  SPELL_CREATE,Player-1,Caster,0x512,0x80000000,GameObject-2,Demonic Circle: Summon,0x4228,0x80000000,48018,Demonic Circle,0x20";
        let envelope =
            pb::Envelope::decode(encode_event(7, log_event(parse_line(line))).as_slice()).unwrap();
        let Some(pb::envelope::Body::Event(event)) = envelope.body else {
            panic!("expected event body");
        };
        assert_eq!(event.fields[10], "0x20");
        let Some(pb::log_event::Data::SpellCreate(create)) = event.data else {
            panic!("expected SPELL_CREATE");
        };
        let header = create.header.unwrap();
        assert_eq!(header.source_guid.as_deref(), Some("Player-1"));
        assert_eq!(header.dest_guid.as_deref(), Some("GameObject-2"));
        assert_eq!(header.dest_flags, Some(0x4228));
        let spell = create.spell.unwrap();
        assert_eq!(spell.spell_id.as_deref(), Some("48018"));
        assert_eq!(spell.spell_school, Some(0x20));
    }

    #[test]
    fn protobuf_enchant_events_preserve_atlas_names_and_item_ids() {
        let line = b"12/10/2026 23:46:11.6990  ENCHANT_REMOVED,0000000000000000,nil,0x80000000,0x80000000,Player-1,Player,0x511,0x80000000,\"Thalassian Phoenix Oil |A:Professions-ChatIcon-Quality-12-Tier2:20:20|a\",251156,\"Fallen Speaker's Staff\"";
        let envelope =
            pb::Envelope::decode(encode_event(7, log_event(parse_line(line))).as_slice()).unwrap();
        let Some(pb::envelope::Body::Event(event)) = envelope.body else {
            panic!("expected event body");
        };
        assert_eq!(
            event.fields[8],
            "Thalassian Phoenix Oil |A:Professions-ChatIcon-Quality-12-Tier2:20:20|a"
        );
        let Some(pb::log_event::Data::EnchantRemoved(enchant)) = event.data else {
            panic!("expected ENCHANT_REMOVED");
        };
        assert_eq!(
            enchant.spell_name.as_deref(),
            Some("Thalassian Phoenix Oil |A:Professions-ChatIcon-Quality-12-Tier2:20:20|a")
        );
        assert_eq!(enchant.item_id.as_deref(), Some("251156"));
        assert_eq!(enchant.item_name.as_deref(), Some("Fallen Speaker's Staff"));
        assert_eq!(enchant.header.unwrap().source_name, None);
    }

    #[test]
    fn commands_decode_from_json_and_protobuf() {
        assert_eq!(
            Command::from_json(r#"{"command":"RESUME","epoch":3,"from_seq":9}"#),
            Ok(Command::Resume {
                epoch: Some(3),
                from_seq: Some(9)
            })
        );
        assert_eq!(
            Command::from_json(r#"{"command":"CLEAR_LOG"}"#),
            Ok(Command::ClearLog)
        );
        assert!(Command::from_json(r#"{"command":"NOPE"}"#).is_err());

        let resume = pb::Command {
            kind: Some(pb::command::Kind::Resume(pb::Resume {
                epoch: 3,
                from_seq: 9,
            })),
        };
        assert_eq!(
            Command::from_protobuf(&resume.encode_to_vec()),
            Ok(Command::Resume {
                epoch: Some(3),
                from_seq: Some(9)
            })
        );
        let clear = pb::Command {
            kind: Some(pb::command::Kind::ClearLog(pb::Empty {})),
        };
        assert_eq!(
            Command::from_protobuf(&clear.encode_to_vec()),
            Ok(Command::ClearLog)
        );
    }

    #[test]
    fn control_json_matches_the_documented_shape() {
        assert_eq!(
            Control::LogCaughtUp.to_json(),
            r#"{"control":"LOG_CAUGHT_UP"}"#
        );
        let gap = Control::ReplayGap(ReplayGapReason::BufferEvicted {
            missed_from: 2,
            available_from: 5,
        });
        let value: Value = serde_json::from_str(&gap.to_json()).unwrap();
        assert_eq!(value["reason"], "BUFFER_EVICTED");
        assert_eq!(value["available_from"], 5);
    }
}
