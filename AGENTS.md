# WoW Telemetry System Guide

This is the root architectural and development guide for the **WoW Telemetry** ecosystem. All AI agents working in this repository must follow the principles, boundaries, and validation rules specified here.

---

## 1. System Overview & Core Architecture

WoW Telemetry is an out-of-process telemetry and companion ecosystem for World of Warcraft combat logs. It is designed to provide real-time battle awareness, retrospective analysis, and mobile voice announcements without interfering with the game client.

```
                      World of Warcraft
                             │
                             ▼ (WoW writes text)
                     WoWCombatLog.txt
                             │
                             ▼ (memchr byte scanning)
               ┌───────────────────────────┐
               │  daemon/ (Rust Sidecar)   │
               │  • Non-intrusive tailing  │
               │  • 64 typed CLEU events   │
               │  • Monotonic seq & replay │
               └─────────────┬─────────────┘
                             │
                             │ WebSocket Stream
                             │ (Protobuf binary default / JSON text)
                             │
                             ▼
               ┌───────────────────────────┐
               │  client/ (Kotlin Multiplatform)
               │  • :data:websocket (eager backoff reconnect)
               │  • :combat-log (deterministic rules & math)
               │  • :agent (Spring AI + Ollama narration)
               │  • :data:local (Room DBs & .wowlog storage)
               │  • :presentation (Compose UI & Nav3)
               │  • :desktopApp (JVM desktop client)
               │  • :androidApp (full mobile client)
               └─────────────┬─────────────┘
                             │
                             │ LAN WebSocket Broadcast (Port 8766)
                             │ (CompanionMessage JSON)
                             │
                             ▼
               ┌───────────────────────────┐
               │    :android-companion     │
               │  • Android TTS voice alerts
               │  • Hands-free audio callouts
               │  • STT player voice commands
               └───────────────────────────┘
```

### Core Design Pillars
1. **Never touch the game**: Zero code injection, zero memory scanning, zero in-game Lua hooks, and zero network packet sniffing. We read only the plain text `WoWCombatLog.txt` written by the game engine.
2. **Strict service boundary**:
   - `daemon/` owns raw file I/O, byte scanning, CSV tokenization, monotonic sequencing, replay buffer, and WebSocket transport.
   - `client/` owns application state, metadata lookups, deterministic combat analysis, session storage, LLM narration, and UI presentation.
   - Neither service depends on the internal implementation of the other; the WebSocket protocol is their sole boundary.
3. **Deterministic analysis**: All combat calculations (damage, healing, absorbs, interrupts, deaths, timings, wipes/kills) are computed strictly by deterministic Kotlin code. **Never use an LLM to decide rules, infer facts, or calculate numbers.**
4. **LLM role & guardrails**: Local LLMs (Ollama via Spring AI) phrase already-computed numbers into natural language battle commentary. Prompts enforce that the model cannot invent facts, alter statistics, or hallucinate causes.
5. **Truthful documentation**: Describe implemented capabilities accurately. Treat roadmap items as plans, never as existing features.

---

## 2. Service Breakdown & Responsibilities

### Rust Daemon (`daemon/`)
- **Language & Runtime**: Rust (2024 edition), standalone binary.
- **Responsibilities**:
  - Tails `WoWCombatLog.txt` in a dedicated background thread.
  - Byte-oriented parsing using `memchr`/`memchr2` with zero intermediate string allocation on the scanning path.
  - Emits recognized events as Protobuf binary frames (`wowtelemetry.v1.Envelope`) by default, or JSON text frames with `--format json`.
  - Maintains a 10 MB in-memory ring buffer (`ReplayBuffer`) for connection resumption.
  - Assigns a monotonic `seq` to every frame and maintains a session `epoch`.
  - Handles OS quirks: file rotation detection (Unix inode / Windows creation time), log truncation, and WoW's stale-pointer NUL-byte padding.
- **Constraints**:
  - Keep bounded channels (`1024` tailer, `8` commands, `8192` per client).
  - Explicit error handling: never panic on bad log lines; wrap into `MalformedEvent` or `UnrecognizedEvent`.
  - Bind to `127.0.0.1:8765` by default. LAN binding (`0.0.0.0`) is unauthenticated and unencrypted.

### Kotlin Multiplatform Client (`client/`)
- **Language & Runtime**: Kotlin 2.4.21, Jetpack Compose Multiplatform 1.12.2, Android SDK 37, JVM 17+.
- **Modules**:
  - **`:desktopApp`**: Desktop JVM application. Runs analysis, Room databases, Spring AI narration, and hosts the companion broadcast server.
  - **`:androidApp`**: Full Android client with `ACCESS_LOCAL_NETWORK` permission handling.
  - **`:android-companion`**: Mobile companion app. Connects to desktop over LAN and provides hands-free Text-To-Speech (TTS) audio callouts.
  - **`:data:websocket`**: Shared KMP managed WebSocket library (`ManagedWebSocketClient`, `WebSocketConfig`).
  - **`:data:network`**: Wire Protobuf mappers, JSON decoders, repository implementations.
  - **`:data:local`**: Room databases (`AppDatabase`, `CharacterProfileDatabase`), DataStore settings, `.wowlog` session store.
  - **`:combat-log`**: Deterministic metrics engine (`CombatLogAnalyzer`, `CombatEventBatch`, `PetRegistry`).
  - **`:agent`**: JVM-only Spring AI narration integration (`SpringAiCombatNarrator`, `ChatModelProvider`), supporting document retriever.
  - **`:domain`**: Pure entities, repository interfaces, use cases, companion protocol.
  - **`:presentation`**: Shared UI, `TelemetryViewModel`, Navigation 3.
- **Constraints**:
  - Keep JDK-only APIs in `desktopApp` or `jvmMain`, not `commonMain`.
  - Use structured coroutines; keep blocking I/O off the main thread.
  - Expose UI state reactively via `StateFlow`.

---

## 3. Data Contract & WebSocket Protocol

### Wire Formats
1. **Protobuf (Binary frames, default)**:
   - Schema: `daemon/proto/wow_telemetry.proto`
   - Top-level message: `Envelope { uint64 seq, oneof body { LogEvent event, Control control } }`
   - Generated on client via Square Wire in `:data:network`.
2. **JSON (Text frames, via `--format json`)**:
   ```json
   {
     "seq": 1042,
     "timestamp": "10/31 00:25:23.412",
     "event": {
       "type": "SPELL_DAMAGE",
       "data": {
         "header": {
           "source_guid": "Player-1",
           "source_name": "Mage",
           "source_flags": 1297,
           "source_raid_flags": 0,
           "dest_guid": "Creature-2",
           "dest_name": "Target",
           "dest_flags": 16,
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
     "fields": ["Player-1", "Mage", "0x511", "0", "Creature-2", "Target", "0x10", "0", "116", "Frostbolt", "0x10", "15234"]
   }
   ```

### Control Messages (Daemon → Client)
- `HELLO`: Dispatched upon connect with `epoch` and `last_seq`.
- `LOG_CAUGHT_UP`: Emitted when the reader reaches EOF for an idle period (delimits event batches).
- `LOG_CLEARED`: Emitted after log file truncation and replay buffer wipe.
- `REPLAY_GAP`: Dispatched if requested sequence numbers were evicted or the epoch changed.
- `CLEAR_LOG_RESULT`: Response to a client `CLEAR_LOG` command.

### Client Commands (Client → Daemon)
- `RESUME`: Requests replay of frames from `from_seq` for a given `epoch`.
- `CLEAR_LOG`: Truncates `WoWCombatLog.txt` and wipes the daemon replay buffer.

### Companion Protocol (`CompanionMessage` JSON over LAN)
- Desktop → Companion: `tts_speak`, `tts_stop`, `encounter_start`, `status_info`
- Companion → Desktop: `voice_command`, `status_update`

---

## 4. Development & AI Guardrails

1. **Read scoped guides first**: Always read `daemon/AGENTS.md` before modifying `daemon/`, and `client/AGENTS.md` before modifying `client/`.
2. **Preserve idiomatic patterns**:
   - Rust: explicit error handling with `thiserror`, clear ownership, bounded channels, no panics on hot paths.
   - Kotlin: structured concurrency, multiplatform separation, Koin modules at boundaries, reactive StateFlows.
3. **Spec-driven artifacts**: Never manually edit generated files (`proto_events.rs`, `spec_events.rs`, `typed_events.rs`, `ProtoCombatLogEventMapper.kt`). Edit `daemon/resources/combat-log-spec.yml` and run `python3 daemon/scripts/generate_combat_log_artifacts.py`.
4. **Network security**: All listeners (daemon WS and desktop companion WS) are unauthenticated. Keep them bound to `127.0.0.1` by default and document security implications when binding to `0.0.0.0`.

---

## 5. Validation Rules

- **Daemon Validation**:
  - Run all unit and integration tests from `daemon/`:
    ```sh
    cargo test
    ```
  - Verify formatting, clippy, and code generator freshness:
    ```sh
    cargo fmt --check
    cargo clippy --all-targets -- -D warnings
    python3 daemon/scripts/generate_combat_log_artifacts.py --check
    ```
- **Client Validation**:
  - **Do NOT run client test tasks** unless the user explicitly requests them.
  - When build validation is needed, compile desktop JVM bytecode only:
    ```sh
    cd client && ./gradlew :desktopApp:compileKotlin
    ```
