# Daemon Agent Guide

This document is the authoritative engineering guide for AI agents working on `daemon/`. Read the workspace-root `AGENTS.md` for ecosystem context and service boundaries.

---

## 1. Role & Architecture Overview

`daemon/` is a lightweight, out-of-process Rust sidecar (Rust 2024 edition). It tails `WoWCombatLog.txt`, tokenizes and parses Combat Log Event Unfiltered (CLEU) records using `memchr`, and streams strongly-typed events to connected clients via WebSockets as Protobuf binary frames (default) or JSON text frames (`--format json`), while optionally writing JSON Lines to stdout (`--stdout`).

### Core Invariants & Boundaries
- **Zero game intrusion**: Never touch the game process, memory, hooks, or inject Lua.
- **Service boundary**: Low-level byte scanning, CSV parsing, monotonic sequencing, and socket transport live here. Application state, combat rule evaluation, metadata lookups, session persistence, and UI presentation live exclusively in `client/`.
- **Lossless transport**: Keep raw CSV fields in `fields` along with typed structs. Preserve unrecognized lines as `UNRECOGNIZED_EVENT` and unparseable lines as `MALFORMED_EVENT` (with raw bytes and error reason).
- **Strict allocation awareness**: Byte scanning uses `memchr` / `memchr2` slices. Field extraction allocates a `Vec<Option<Cow<str>>>` and strings for unescaped quotes. Frame broadcast clones an `Arc<[u8]>` (not payload copies). Do not describe the pipeline as "zero-allocation".

---

## 2. Concurrency & Threading Model

The daemon uses standard threads with synchronous bounded channels to guarantee predictable memory usage and backpressure:

```
                      ┌──────────────────────┐
                      │   WoWCombatLog.txt   │
                      └──────────┬───────────┘
                                 │ BufReader::read_until(b'\n')
                      ┌──────────▼───────────┐
                      │    tailer thread     │◄───────────────────┐
                      │(combat-log-tailer)   │                    │
                      └──────────┬───────────┘                    │ TailCommand::ClearLog
                                 │ TailMessage (SyncSender 1024)   │ (SyncSender 8)
                      ┌──────────▼───────────┐                    │
                      │   pipeline thread    │                    │
                      │ (parse & serialize)  │                    │
                      └──────────┬───────────┘                    │
                                 │ Frame (Arc<[u8]>)              │
                      ┌──────────▼───────────┐                    │
                      │   WebSocketServer    │────────────────────┘
                      │(10MB ReplayBuffer)   │
                      └──┬─────────────────┬─┘
                         │                 │
         SyncSender 8192 │                 │ SyncSender 8192
                         ▼                 ▼
                  ┌────────────┐    ┌────────────┐
                  │  Client 1  │    │  Client 2  │
                  │Writer Loop │    │Writer Loop │
                  └────────────┘    └────────────┘
```

### Channel Capacities & Backpressure
1. **`Tailer -> Pipeline`**: `SyncSender<TailMessage>` with capacity `1024`.
2. **`Pipeline / WS -> Tailer`**: `SyncSender<TailCommand>` with capacity `8`.
3. **`Pipeline -> Per-Client Writer`**: `SyncSender<Frame>` with capacity `8192` (`CLIENT_QUEUE_SIZE`).
4. **Backpressure Propagation**: If a slow client's 8192-frame queue fills, `broadcast_with()` blocks the pipeline thread, which in turn blocks the tailer thread. No frames are dropped silently.

---

## 3. Module Map & Responsibilities

```
daemon/
├── build.rs                    # Compiles proto/wow_telemetry.proto via prost-build
├── Cargo.toml                  # Dependencies: log, memchr, prost, serde, serde_json, thiserror, tungstenite
├── proto/
│   └── wow_telemetry.proto     # Protobuf schema (Envelope, LogEvent, Control, Command)
├── resources/
│   ├── combat-log-spec.yml     # Master YAML specification for 64 CLEU events
│   ├── combat-log-spec.json    # JSON mirror of spec
│   └── combat-log-event.schema.json # JSON schema for WebSocket JSON frames
├── scripts/
│   ├── generate_combat_log_artifacts.py # Generates proto, Rust specs, and Kotlin models
│   ├── mock_stream.py          # Synthetic event streaming test harness
│   ├── run.sh                  # Interactive Linux/macOS launcher
│   ├── run-windows.bat         # Windows launcher batch file
│   └── run-windows.ps1         # Windows launcher PowerShell script
└── src/
    ├── main.rs                 # CLI entry point, StderrLogger configuration
    ├── lib.rs                  # Module declarations and prost pb include
    ├── cli.rs                  # CLI argument parsing (Config struct, no heavy CLI deps)
    ├── tailer.rs               # Background file tailer thread (rotation, truncation, NUL handling)
    ├── parser.rs               # Byte-level tokenizer and CLEU event parser using memchr
    ├── pipeline.rs             # Central event coordination pipeline
    ├── protocol.rs             # Protocol types, wire formats (Protobuf/JSON), controls, commands
    ├── websocket.rs            # Multi-client WebSocket server, 10 MB replay buffer, client queues
    ├── proto_events.rs         # [GENERATED] Typed event to Protobuf message conversions
    ├── spec_events.rs          # [GENERATED] Event specification lookup tables and field layouts
    └── typed_events.rs         # [GENERATED] Strongly-typed Rust data structures for all event payloads
```

---

## 4. Key Subsystems & Implementation Details

### File Tailing & OS Edge Cases (`tailer.rs`)
- **Cold start**: In default tail mode, if `WoWCombatLog.txt` does not exist, `wait_for_reader` polls every 500ms (`MISSING_FILE_RETRY`).
- **EOF detection**: When `read_until(b'\n')` returns 0 bytes after complete lines, emits `TailMessage::CaughtUp` once, then sleeps 2ms (`EOF_SLEEP`).
- **File rotation detection**:
  - Unix: compares device ID and inode (`open.dev() != current.dev() || open.ino() != current.ino()`).
  - Windows: compares creation time (`open.creation_time() != current.creation_time()`).
  - Truncation: detects if file length is smaller than current stream position.
  - Automatically reopens replacement files from byte offset 0.
- **Log truncation (`CLEAR_LOG`) & NUL-byte handling**:
  - Truncation sets file length to 0 and seeks reader to 0.
  - Because WoW holds an open file handle and continues writing at its stale file pointer, Windows/Linux file systems create a sparse gap filled with NUL bytes (`\0`).
  - `without_leading_nuls()` strips leading NULs before parsing lines, preventing stream corruption.

### Parsing Engine (`parser.rs`)
- Splits timestamp from event using `find_separator()` scanning for 2+ spaces or a tab (`\t`) via `memchr2`.
- `Fields<'a>` iterator handles:
  - Commas within double quotes (`"..."`).
  - Escaped double quotes (`""`).
  - Square brackets (`[...]`) for complex sub-structures (e.g. `COMBATANT_INFO`).
  - `nil` values mapped to `None`.
- Maps fields to typed structs based on `spec_events::event_fields(name)`.
- Fallbacks:
  - Unrecognized event names -> `TypedCombatLogEvent::UnrecognizedEvent`.
  - Unparseable lines -> `TypedCombatLogEvent::MalformedEvent` with error reason and exact original bytes.
- `parse_line` never panics.

### Protocol & WebSocket Server (`websocket.rs`, `protocol.rs`)
- **Sequence numbering**: Every broadcast frame receives a monotonic `u64` `seq` number.
- **Epoch**: Each daemon process launch generates a timestamp `epoch: u64`. Replay requests across epochs return `REPLAY_GAP` (`EPOCH_CHANGED`).
- **Replay Buffer**: In-memory ring buffer limited to 10 MB (`REPLAY_BUFFER_BYTES`). Evicted sequence ranges trigger `REPLAY_GAP` (`BUFFER_EVICTED`).
- **Batching**: Readers emit `LOG_CAUGHT_UP` after completing an idle period's available lines.

---

## 5. Artifact Generation & Spec Updates

The single source of truth for all combat-log events is `daemon/resources/combat-log-spec.yml`.

When modifying or adding combat log events:
1. Update `resources/combat-log-spec.yml`.
2. Run code generator:
   ```sh
   python3 daemon/scripts/generate_combat_log_artifacts.py
   ```
   This regenerates:
   - `daemon/proto/wow_telemetry.proto`
   - `daemon/src/proto_events.rs`
   - `daemon/src/spec_events.rs`
   - `daemon/src/typed_events.rs`
   - `client/data/network/.../ProtoCombatLogEventMapper.kt`
3. Validate artifacts freshness:
   ```sh
   python3 daemon/scripts/generate_combat_log_artifacts.py --check
   ```
4. Update `client/` models if fields changed.

---

## 6. Testing & Validation Checklist

Before submitting changes to `daemon/`:

- [ ] Run test suite:
  ```sh
  cargo test
  ```
  Ensure all 40+ tests pass (covering CLI, parser, protocol, tailer NUL stripping/rotation, and websocket replay).
- [ ] Check format and linter:
  ```sh
  cargo fmt --check
  cargo clippy --all-targets -- -D warnings
  ```
- [ ] Verify artifact freshness:
  ```sh
  python3 scripts/generate_combat_log_artifacts.py --check
  ```
- [ ] Check Windows cross-compilation (if modifying platform-specific code):
  ```sh
  cargo check --target x86_64-pc-windows-gnu
  ```
