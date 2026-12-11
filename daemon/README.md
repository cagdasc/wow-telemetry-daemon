# wow-telemetry-daemon

A high-performance, lightweight Rust sidecar that tails a World of Warcraft combat log (`WoWCombatLog.txt`), tokenizes and parses Combat Log Event Unfiltered (CLEU) records, and streams typed events over WebSockets to connected clients (e.g. the Kotlin Multiplatform client suite).

It operates completely out-of-process: **it never attaches to the game, touches game memory, or uses in-game Lua scripts**.

```
WoWCombatLog.txt
       │
       ▼ (memchr byte scanning)
[ Tailer Thread ] ──► [ Pipeline Thread ] ──► [ WebSocket Server ]
                        (parse & seq)            │ (10MB ReplayBuffer)
                                                 ├─► Client 1 (Protobuf binary)
                                                 └─► Client 2 (JSON text)
```

---

## Features

- **Out-of-process sidecar**: Tails the combat log file with zero impact on game performance and zero risk of game policy violations.
- **High-throughput, low-allocation parser**: Uses `memchr` byte scanning for sub-millisecond line tokenization and CSV parsing.
- **Broad CLEU coverage**: Recognizes 64 combat-log event types (62 spec events + combat state events) with lossless fallback for unknown or malformed lines.
- **Dual wire formats**:
  - **Protobuf** (binary frames, default) via `wowtelemetry.v1.Envelope` for maximum efficiency and low bandwidth.
  - **JSON** (text frames, via `--format json`) matching stdout JSON Lines format for debugging or simple integrations.
- **Connection resiliency**: Monotonic sequencing (`seq`), unique session epochs (`epoch`), and a 10 MB in-memory replay buffer supporting `RESUME` queries after reconnection.
- **Log management**: Supports remote log truncation and reader rewinding (`CLEAR_LOG`) while gracefully handling WoW's stale-handle NUL-byte gaps.
- **Backpressure-aware**: Bounded queues ensure slow network consumers pause processing rather than silently dropping events.
- **Cross-platform**: Tested on Linux, macOS, and Windows with automatic file rotation and replacement detection (inode on Unix, creation time on Windows).

---

## Quick Start

### Prerequisites

- [Rust Toolchain](https://rustup.rs/) (stable, edition 2024 supported)

### Build & Run

```sh
# Run with default settings (tails WoWCombatLog.txt, listens on ws://127.0.0.1:8765)
cargo run --release

# Specify combat log path
cargo run --release -- "C:\Program Files (x86)\World of Warcraft\_retail_\Logs\WoWCombatLog.txt"

# Bind to all interfaces for LAN mobile companion access
cargo run --release -- "path/to/WoWCombatLog.txt" --ws-addr 0.0.0.0:8765
```

---

## Command-Line Options

| Option | Flag | Description | Default |
|---|---|---|---|
| `[PATH]` | | Positional path to the combat log file | `WoWCombatLog.txt` |
| `--file <PATH>` | `-f`, `--log-file` | One-shot mode: reads an existing file from the beginning, waits for a client to connect, streams all events, and exits | Disabled (continuous tailing) |
| `--ws-addr <ADDR>` | | WebSocket listener address | `127.0.0.1:8765` |
| `--format <FORMAT>` | | Wire format: `protobuf` or `json` | `protobuf` |
| `--from-start` | | Read the log file from the beginning instead of seeking to EOF | Disabled (seeks to end) |
| `--stdout` | | Enable JSON Lines streaming to stdout | Disabled |
| `--quiet` | | Suppress stdout JSON Lines (recommended with Protobuf) | Enabled |
| `--no-websocket` | | Disable the WebSocket server entirely (stdout-only mode) | WebSocket enabled |
| `--help` | `-h` | Display usage information and flags | |

---

## Interactive Launchers

Pre-configured launcher scripts are provided in `scripts/`:

- **Linux & macOS**: `scripts/run.sh`
- **Windows**: `scripts/run-windows.bat` or `scripts/run-windows.ps1`

### Launcher Menu Options

1. **`[1] New Live Log`**: Backs up existing logs to a timestamped `Backups/` folder, removes them, and waits for WoW to create a fresh log file.
2. **`[2] Latest Live Log`**: Automatically finds and tails the most recently modified combat log.
3. **`[3] Pick Existing Log`**: Scans the log directory and `sample_log/`, presents a numbered list of available files with sizes, and runs `--file <selected>`.
4. **`[4] Custom Log File`**: Prompts for a custom path to stream with `--file`.
5. **`[5] Settings`**: Configure log directory, default WebSocket address, or wire format (`protobuf` / `json`).

### Non-Interactive Launcher Usage

```sh
# Linux / macOS
./scripts/run.sh --latest
./scripts/run.sh --file sample_log/WoWCombatLog-103126_002522.txt

# Windows PowerShell
.\scripts\run-windows.ps1 -Mode Latest -Format protobuf
.\scripts\run-windows.ps1 -Mode File -File sample_log\WoWCombatLog-103126_002522.txt
```

---

## Mock Stream Testing Harness

To test clients without running World of Warcraft, use `scripts/mock_stream.py`. It starts the daemon against a temporary empty file and streams lines from `sample_log/`:

```sh
# Stream 10,000 events in batches of 100 every 100ms
python3 scripts/mock_stream.py --ws-addr 0.0.0.0:8765

# Stream continuously until Ctrl+C
python3 scripts/mock_stream.py --events 0 --ws-addr 0.0.0.0:8765

# One-write bulk benchmark (reports events/sec)
python3 scripts/mock_stream.py --bulk --events 50000 --ws-addr 0.0.0.0:8765
```

---

## WebSocket Protocol & Wire Formats

Clients can determine the wire format by the WebSocket frame type:
- **Binary frames**: Protobuf serialization using the schema in `proto/wow_telemetry.proto`.
- **Text frames**: JSON serialization.

### JSON Event Frame Format

```json
{
  "seq": 1042,
  "timestamp": "10/31 00:25:23.412",
  "event": {
    "type": "SPELL_DAMAGE",
    "data": {
      "header": {
        "source_guid": "Player-3674-0B123456",
        "source_name": "Mageplayer",
        "source_flags": 1297,
        "source_raid_flags": 0,
        "dest_guid": "Creature-0-3134-2522-16-1897-0000000000",
        "dest_name": "Target Dummy",
        "dest_flags": 68168,
        "dest_raid_flags": 0
      },
      "spell": {
        "spell_id": "116",
        "spell_name": "Frostbolt",
        "spell_school": 16
      },
      "base_amount": 15234
    }
  },
  "fields": [
    "Player-3674-0B123456", "Mageplayer", "0x511", "0x0",
    "Creature-0-3134-2522-16-1897-0000000000", "Target Dummy", "0x10a48", "0x0",
    "116", "Frostbolt", "0x10", "15234"
  ]
}
```

### Control Messages (Daemon → Client)

| Message | Format (JSON) | Description |
|---|---|---|
| `HELLO` | `{"control":"HELLO","epoch":<u64>,"last_seq":<u64>}` | Dispatched immediately upon client connection |
| `LOG_CAUGHT_UP` | `{"control":"LOG_CAUGHT_UP"}` | Emitted when reader reaches EOF after parsing available complete lines |
| `LOG_CLEARED` | `{"control":"LOG_CLEARED"}` | Broadcast after log truncation and replay buffer wipe |
| `REPLAY_GAP` | `{"control":"REPLAY_GAP","reason":"BUFFER_EVICTED","missed_from":10,"available_from":100}` | Indicates requested seq frames are no longer in the 10 MB buffer |
| `CLEAR_LOG_RESULT` | `{"control":"CLEAR_LOG_RESULT","success":true}` | Response to a client-issued `CLEAR_LOG` command |

### Client Commands (Client → Daemon)

Commands may be sent as JSON text or Protobuf binary `Command`:

- **`RESUME`**: Request frame replay from `from_seq` after reconnecting:
  ```json
  {"command":"RESUME","epoch":1732924800,"from_seq":1020}
  ```
- **`CLEAR_LOG`**: Truncate combat log file and wipe replay buffer:
  ```json
  {"command":"CLEAR_LOG"}
  ```

---

## Supported Combat Log Events

The parser recognizes combat-log event types generated from `resources/combat-log-spec.yml`:

- **Damage**: `SPELL_DAMAGE`, `SPELL_PERIODIC_DAMAGE`, `RANGE_DAMAGE`, `DAMAGE_SHIELD`, `DAMAGE_SPLIT`, `SPELL_DAMAGE_SUPPORT`, `SPELL_PERIODIC_DAMAGE_SUPPORT`, `RANGE_DAMAGE_SUPPORT`, `SWING_DAMAGE_LANDED_SUPPORT`, `SWING_DAMAGE`, `SWING_DAMAGE_LANDED`, `ENVIRONMENTAL_DAMAGE`
- **Healing & Absorbs**: `SPELL_HEAL`, `SPELL_PERIODIC_HEAL`, `SPELL_HEAL_SUPPORT`, `SPELL_PERIODIC_HEAL_SUPPORT`, `SPELL_ABSORBED`, `SPELL_ABSORBED_SUPPORT`, `SPELL_HEAL_ABSORBED`
- **Auras & Utility**: `SPELL_AURA_APPLIED`, `SPELL_AURA_REMOVED`, `SPELL_AURA_REFRESH`, `SPELL_AURA_BROKEN`, `SPELL_AURA_BROKEN_SPELL`, `SPELL_AURA_APPLIED_DOSE`, `SPELL_AURA_REMOVED_DOSE`, `SPELL_INTERRUPT`, `SPELL_DISPEL`, `SPELL_DISPEL_FAILED`, `SPELL_STOLEN`, `SPELL_ENERGIZE`, `SPELL_DRAIN`, `SPELL_LEECH`, `SPELL_PERIODIC_ENERGIZE`, `SPELL_CAST_START`, `SPELL_CAST_SUCCESS`, `SPELL_EMPOWER_START`, `SPELL_EMPOWER_END`, `SPELL_EMPOWER_INTERRUPT`, `SPELL_CAST_FAILED`, `SWING_MISSED`, `SPELL_MISSED`, `RANGE_MISSED`, `SPELL_PERIODIC_MISSED`, `DAMAGE_SHIELD_MISSED`, `SPELL_SUMMON`, `SPELL_CREATE`, `SPELL_RESURRECT`, `SPELL_INSTAKILL`, `ENCHANT_APPLIED`, `ENCHANT_REMOVED`
- **Unit, Encounter & Zone**: `PARTY_KILL`, `UNIT_DIED`, `UNIT_DESTROYED`, `UNIT_DISSIPATES`, `UNIT_HEALTH`, `ENCOUNTER_START`, `ENCOUNTER_END`, `CHALLENGE_MODE_START`, `CHALLENGE_MODE_END`, `ZONE_CHANGE`, `MAP_CHANGE`, `WORLD_MARKER_PLACED`, `WORLD_MARKER_REMOVED`, `COMBATANT_INFO`, `COMBAT_LOG_VERSION`
- **Combat State**: `PLAYER_REGEN_DISABLED`, `PLAYER_REGEN_ENABLED`
- **Fallbacks**: `UNRECOGNIZED_EVENT` (preserves name and parsed CSV fields), `MALFORMED_EVENT` (preserves raw bytes and parse error reason)

`PARTY_KILL` identifies the killer in the source header and the killed unit in the destination header. Some text logs contain an optional `unknown` field after the header, observed as `0`; its meaning is not established. The daemon preserves it as a string and also retains the raw fields.

`SPELL_CREATE` identifies the creator in the source header, the created object in the destination header, and the spell in the spell prefix. It is distinct from `SPELL_SUMMON`.

`ENCHANT_APPLIED` and `ENCHANT_REMOVED` expose the affected player and weapon item ID/name. `spell_name` is the enhancement name and preserves inline UI atlas markup as logged; item IDs remain strings in typed output to match the protocol's lossless identifier convention. A removal and application at the same timestamp for the same player and item may represent a refresh, but the daemon does not pair or normalize events. These records do not identify a weapon slot, so identical dual-wielded items remain ambiguous.

Adding these typed events changes the WebSocket protocol version to 2. Upgrade the daemon and client together; the client rejects a daemon with a different protocol version.

---

## Code Generation

The parser specifications, Rust typed event models, Protobuf schemas, and Kotlin Protobuf mapper are generated deterministically from `resources/combat-log-spec.yml`. Kotlin domain models and the JSON decoder are maintained separately.

```sh
python3 scripts/generate_combat_log_artifacts.py
# Check that artifacts are fresh without modifying:
python3 scripts/generate_combat_log_artifacts.py --check
```

---

## Testing & Verification

```sh
# Run all unit and integration tests
cargo test

# Run format and clippy checks
cargo fmt --check
cargo clippy --all-targets -- -D warnings
```

---

## Security Note

> ⚠️ The WebSocket listener provides **no authentication or encryption**. Binding to non-loopback addresses (`0.0.0.0`) exposes the stream to your local network. Use it only on trusted private LANs.
