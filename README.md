# WoW Telemetry

Out-of-process telemetry and companion ecosystem for World of Warcraft combat logs. It never touches the game process and adds no in-game Lua hooks.

```
WoWCombatLog.txt ──► Rust Daemon ──WebSocket──► Kotlin Client ──► Android Companion
                     (parse & stream)           (analyze & narrate)  (chat & voice)
```

## Components

| Component | Language | Description |
|-----------|----------|-------------|
| [`daemon/`](daemon/) | Rust | Sidecar that tails `WoWCombatLog.txt`, parses CLEU records, and streams typed events over WebSocket (Protobuf binary default, JSON optional). Also writes JSON Lines to stdout. |
| [`client/`](client/) | Kotlin Multiplatform | App suite with desktop, Android, and companion targets. Receives the event stream, runs deterministic combat analysis, narrates via local LLM, and broadcasts voice summaries. |

### Client Applications

| Module | Platform | Purpose |
|--------|----------|---------|
| `:desktopApp` | Desktop/JVM | Main client — connects to daemon, runs combat analysis, Spring AI/Ollama narration, Room databases, and companion WebSocket server |
| `:android-companion` | Android | Companion for shared chat, encounter selection, and voice interaction with the desktop client |
| `:data:websocket` | KMP shared | Centralized `ManagedWebSocketClient` with exponential backoff reconnection and one-shot command execution |

The WebSocket protocol is the contract connecting all components. See the [protocol specification](#websocket-protocol) below.

## What Works Today

- **Typed event streaming** — 64 recognized combat-log event types with Protobuf and JSON support
- **Sequenced frames** — monotonic `seq` numbering, 10 MB daemon replay buffer, seamless `RESUME` after client reconnection
- **Resilient transport** — `ManagedWebSocketClient` with configurable backoff (500ms initial, 1.5× multiplier, 5s max)
- **Combat analysis** — deterministic damage, healing, interrupt, and death tracking via `CombatLogAnalyzer`
- **LLM narration** — Ollama model discovery, custom temperature, batch-flush strategies (silence watchdog / flush-on-disconnect)
- **Session storage** — Room-backed local sessions with replay capability
- **Android Companion** — shared chat and encounter selection, text and voice questions, and TTS narration over LAN
- **Mock streaming** — Python test harness for exercising clients without a live WoW log
- **Cross-platform launchers** — interactive shell/batch/PowerShell scripts for Linux, macOS, and Windows

## Quick Start

### Prerequisites

| Component | Requirement |
|-----------|-------------|
| Daemon | Rust toolchain (stable) |
| Client | JDK 17+, Gradle (wrapper included) |
| Android apps | Android SDK, device or emulator |
| LLM narration | [Ollama](https://ollama.ai) running locally (optional) |

### 1. Run the Daemon (Host Machine)

The daemon tails the combat log and listens on `ws://127.0.0.1:8765` by default (or bind to `0.0.0.0:8765` for LAN companion access).

#### Windows (Where World of Warcraft Runs)

- **Interactive Launchers** (easiest):
  - Double-click `daemon\scripts\run-windows.bat`, or
  - Run via PowerShell:
    ```powershell
    .\daemon\scripts\run-windows.ps1
    ```
- **Via Cargo**:
  ```powershell
  cd daemon
  cargo run --release -- "C:\Program Files (x86)\World of Warcraft\_retail_\Logs\WoWCombatLog.txt"
  ```
  For LAN clients (mobile companion):
  ```powershell
  cargo run --release -- "C:\Program Files (x86)\World of Warcraft\_retail_\Logs\WoWCombatLog.txt" --ws-addr 0.0.0.0:8765
  ```

#### Linux & macOS

- **Interactive Launcher**:
  ```sh
  ./daemon/scripts/run.sh
  ```
- **Via Cargo**:
  ```sh
  cd daemon
  cargo run --release -- "path/to/WoWCombatLog.txt"
  ```
  For LAN clients:
  ```sh
  cargo run --release -- "path/to/WoWCombatLog.txt" --ws-addr 0.0.0.0:8765
  ```

### 2. Run the Desktop Client

```sh
cd client && ./gradlew :desktopApp:run
```

Enter the daemon address (default `127.0.0.1:8765`) and click **Connect**.

Prefill the address via CLI or environment variable:

```sh
./gradlew :desktopApp:run --args="--ws-url ws://192.168.0.15:8765"
# or
WOW_TELEMETRY_WS_URL=ws://192.168.1.50:8765 ./gradlew :desktopApp:run
```

### 3. Run the Android Companion (optional)

```sh
cd client && ./gradlew :android-companion:installDebug
```

Connect the desktop client to the daemon and start the companion server in desktop Settings.
Enter the desktop client's LAN IP and companion port in the Android app. Chat and encounter selection
are shared with the desktop; reconnecting restores the current in-memory conversation.
Clearing the shared view resets chat and analyzed combat data on the desktop and companions, without
deleting saved recordings or the daemon log.

The companion server listens on all interfaces without authentication or encryption. Start it only on a
trusted LAN. On systems with a supported system tray, closing the desktop window keeps the runtime
running; use the tray menu to restore the window or quit. Without a system tray, closing the window exits.

### 4. Mock Event Stream (testing without WoW)

```sh
python3 daemon/scripts/mock_stream.py --ws-addr 0.0.0.0:8765
```

## WebSocket Protocol

The daemon sends one frame per recognized combat-log event. Protobuf binary by default (`proto/wow_telemetry.proto`), JSON text with `--format json`.

### JSON Frame Shape

```json
{
  "seq": 42,
  "timestamp": "10/28 15:04:05.123",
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
      "spell": { "spell_id": "1234", "spell_name": "Fireball", "spell_school": 4 },
      "base_amount": 250
    }
  },
  "fields": ["Player-1", "Mage", "0x511", "0", "Creature-2", "Target", "0x10", "0", "1234", "Fireball"]
}
```

### Key Protocol Details

- Every frame carries a monotonic `seq` number.
- `fields` preserves raw CSV values losslessly alongside the typed `event.data`.
- IDs (spell, encounter, map, GUID) remain strings at the boundary.
- `"nil"` input fields become JSON `null`.

### Control Messages (daemon → client)

| Control | Purpose |
|---------|---------|
| `HELLO` | Sent on connect with `epoch` and `last_seq` |
| `LOG_CAUGHT_UP` | Marks the end of a batch of available events |
| `LOG_CLEARED` | Sent after log truncation and replay buffer wipe |
| `REPLAY_GAP` | Frames were evicted or epoch changed; includes `missed_from` and `available_from` |
| `CLEAR_LOG_RESULT` | Result of a client-issued `CLEAR_LOG` command |

### Client Commands (client → daemon)

| Command | Purpose |
|---------|---------|
| `RESUME` | Replay frames from `from_seq` for a given `epoch` |
| `CLEAR_LOG` | Truncate the combat log file and clear the replay buffer |

## Security

> **⚠️ The daemon and companion WebSocket servers are unauthenticated and unencrypted.** Bind to non-loopback addresses (`0.0.0.0`) only on trusted local networks.

## CI

GitHub Actions runs on push/PR to `main`:
- **Artifact freshness check** — verifies generated code matches the YAML specification
- **Rust daemon** — `cargo fmt --check`, `clippy --all-targets -D warnings`, `cargo test`

## Project Structure

```
wow-telemetry/
├── daemon/                    # Rust sidecar (parsing, streaming)
│   ├── src/                   # Rust source modules
│   ├── proto/                 # Protobuf schema
│   ├── resources/             # YAML spec, JSON schema
│   ├── scripts/               # Launchers, mock stream, code generator
│   └── sample_log/            # Sample combat log files for testing
├── client/                    # Kotlin Multiplatform client suite
│   ├── desktopApp/            # Desktop JVM application
│   ├── android-companion/     # Android chat and voice companion
│   ├── domain/                # Domain models and contracts
│   ├── data/                  # Data layer
│   │   ├── network/           # WebSocket transport and DTOs
│   │   ├── local/             # Room database, DAOs, entities
│   │   └── websocket/         # ManagedWebSocketClient (KMP shared)
│   ├── combat-log/            # Deterministic combat analysis
│   ├── agent/                 # Spring AI / Ollama LLM narration (JVM)
│   └── presentation/          # ViewModel, Compose UI, navigation
├── .github/workflows/ci.yml   # CI pipeline
└── AGENTS.md                  # AI agent development guide
```

See [`daemon/README.md`](daemon/README.md) and [`client/README.md`](client/README.md) for component-specific documentation.
