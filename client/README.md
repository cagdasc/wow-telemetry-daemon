# WoW Telemetry Client

A Kotlin Multiplatform (KMP) client suite for `wow-telemetry-daemon`. It connects to the daemon's WebSocket stream,
performs deterministic combat analysis, generates narrative battle summaries using local LLMs (Ollama via Spring AI),
persists combat sessions, and broadcasts real-time spoken alerts to an Android mobile companion.

```
                  ┌──────────────────────┐
                  │ wow-telemetry-daemon │
                  │ (ws://127.0.0.1:8765)│
                  └──────────┬───────────┘
                             │ Protobuf / JSON frames
                             ▼
┌────────────────────────────────────────────────────────┐
│                      :desktopApp                       │
│                                                        │
│  ┌──────────────────┐          ┌────────────────────┐  │
│  │:data:websocket   │          │:combat-log         │  │
│  │ManagedWSClient   │─────────►│CombatLogAnalyzer   │  │
│  └──────────────────┘          │(damage, heals, etc)│  │
│                                └─────────┬──────────┘  │
│                                          │             │
│  ┌──────────────────┐          ┌─────────▼──────────┐  │
│  │:data:local       │          │:agent              │  │
│  │Room (metadata)   │          │CombatEventNarrator │  │
│  │.wowlog (sessions)│          │(Spring AI+Ollama) │  │
│  └──────────────────┘          └─────────┬──────────┘  │
│                                          │             │
│  ┌───────────────────────────────────────▼──────────┐  │
│  │:presentation (Compose Multiplatform Desktop UI)  │  │
│  └──────────────────┬───────────────────────────────┘  │
│                     │ Ktor WebSocket Server            │
└─────────────────────┼──────────────────────────────────┘
                      │ LAN Broadcast
                      ▼
┌────────────────────────────────────────────────────────┐
│                  :android-companion                    │
│                                                        │
│  ┌──────────────────┐          ┌────────────────────┐  │
│  │CompanionWSClient │─────────►│SpeechEngine        │  │
│  │(LAN connection)  │          │(Android TTS / STT) │  │
│  └──────────────────┘          └────────────────────┘  │
│  ┌──────────────────────────────────────────────────┐  │
│  │Compose UI (connection, audio volume, status)     │  │
│  └──────────────────────────────────────────────────┘  │
└────────────────────────────────────────────────────────┘
```

---

## Applications & Modules

| Module                   | Platform         | Description                                                                                                                                                                                                                   |
|--------------------------|------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`:desktopApp`**        | Desktop / JVM    | Main desktop application. Connects to the daemon, runs combat metrics, hosts local Room databases, executes Ollama LLM narration via Spring AI, and broadcasts voice alerts via an embedded Ktor WebSocket server.            |
| **`:androidApp`**        | Android (SDK 37) | Full Android client application providing live stream ingestion, combat overview, and local session playback on mobile devices.                                                                                               |
| **`:android-companion`** | Android          | Hands-free companion app. Connects over LAN to the desktop companion server and delivers real-time voice callouts using Android Text-To-Speech (TTS).                                                                         |
| **`:data:websocket`**    | KMP shared       | Centralized managed WebSocket client library (`ManagedWebSocketClient`, `WebSocketConfig`). Features exponential backoff reconnection, connection state tracking, and isolated one-shot command execution (`executeCommand`). |
| **`:data:network`**      | KMP shared       | Wire Protobuf mappers (`ProtoCombatLogEventMapper`), JSON DTO decoders, repository implementations, and companion server controller.                                                                                          |
| **`:data:local`**        | KMP shared       | Multiplatform Room databases (`AppDatabase`, `CharacterProfileDatabase`), DataStore settings (`DesktopNarrationSettingsRepository`), and `.wowlog` session file persistence.                                                  |
| **`:combat-log`**        | KMP shared       | Deterministic combat event transformation, pet attribution, encounter tracking, and cumulative statistics calculation (`CombatLogAnalyzer`).                                                                                  |
| **`:agent`**             | JVM only         | Spring AI narration integration (`SpringAiCombatNarrator`, `ChatModelProvider`), supporting documentation retrieval (`SupportingFileReader`), and prompt guardrails.                                                          |
| **`:domain`**            | KMP shared       | Pure domain models, companion wire protocol (`CompanionMessage`), repository interfaces, and use cases. Free of UI and framework dependencies.                                                                                |
| **`:presentation`**      | KMP shared       | Reactive ViewModel (`TelemetryViewModel`), Navigation 3 routing (`Route`, `AppNavigator`), Chronicle theme, and Compose UI components.                                                                                        |

---

## Quick Start

### Prerequisites

- **JDK 17+** (Java 21 recommended)
- **Android SDK** (for `:androidApp` and `:android-companion`)
- **[Ollama](https://ollama.ai)** running locally with a model pulled (e.g. `ollama run llama3.2`) for AI narration

### 1. Run the Desktop Client

```sh
cd client
./gradlew :desktopApp:run
```

#### Prefill Connection Address

Configure the daemon address via command-line argument or environment variable:

```sh
# Via Gradle CLI argument
./gradlew :desktopApp:run --args="--ws-url ws://127.0.0.1:8765"

# Via environment variable
WOW_TELEMETRY_WS_URL=ws://192.168.1.100:8765 ./gradlew :desktopApp:run
```

### 2. Run the Android Companion App

```sh
cd client
./gradlew :android-companion:installDebug
```

1. Launch the app on your Android device.
2. Enter your desktop machine's LAN IP address and the companion server port (default `8766`).
3. Tap **Connect** to start receiving real-time spoken battle announcements.

### 3. Run the Full Android App

```sh
cd client
./gradlew :androidApp:installDebug
```

---

## Key Features

### 1. Centralized WebSocket Client (`:data:websocket`)

All WebSocket communication delegates to `ManagedWebSocketClient`, configured via `WebSocketConfig`:

- **Initial retry delay**: 500 ms (eager connection retry)
- **Backoff multiplier**: 1.5×
- **Maximum backoff delay**: 5,000 ms
- **Automated Reconnect**: Re-establishes connection and sends `RESUME` with `epoch` and `last_seq` to replay missed
  frames from the daemon's ring buffer.
- **One-Shot Command Execution**: `executeCommand` opens a short-lived isolated WebSocket session for administrative
  commands (e.g. `CLEAR_LOG`) without interrupting the continuous combat event stream.

### 2. Ingest Modes & Session Replay

- **`LIVE` (default)**: Parses and processes combat events in real time as they arrive from the daemon.
- **`COLLECT`**: In addition to live analysis, spills raw frames into an append-only `.wowlog` session file via
  `CombatLogSessionStore`.
- **Session Replay**: Saved `.wowlog` sessions can be replayed at any time in 2,000-frame chunks for post-match review
  and retrospective AI narration.

### 3. Deterministic Combat Analysis (`:combat-log`)

Core calculations never rely on an LLM:

- **Effective Damage**: Community-standard formula `max(0, baseAmount + blocked + resisted - max(0, overkill))`.
  Excludes support, landed-support, and split duplicates.
- **Effective Healing**: `max(0, amount - overheal)` plus non-excluded `SPELL_ABSORBED` shields.
- **Pet Attribution**: `PetRegistry` automatically maps pet damage, healing, and interrupts back to their player owner.
- **Encounters**: Tracks dungeon and raid boss encounters with pull timings, wipe/kill detection, and player rosters.

### 4. AI Combat Narration (`:agent`)

- Powered by **[Spring AI](https://spring.io/projects/spring-ai)** connecting to local **Ollama**
  (`http://localhost:11434`).
- **Batch-flush strategies**:
  - `SILENCE_WATCHDOG` (default): Flushes on `LOG_CAUGHT_UP` or after silence timeout (5–20s, default 10s).
  - `FLUSH_ON_DISCONNECT`: Flushes on `LOG_CAUGHT_UP` or when daemon connection drops.
- **Context Injection**: Automatically incorporates up to 3 relevant knowledge files from `knowledge/` based on
  encounter keywords.
- **Strict Guardrails**: Prompts enforce that the model only phrases computed statistics as facts and never hallucinates
  numbers, timings, or combat outcomes.

### 5. Android Companion Voice System (`:android-companion`)

- Communicates via `CompanionMessage` JSON protocol over LAN WebSocket.
- Supported message types:
  - `tts_speak`: Speaks narrated battle summaries via Android TTS.
  - `tts_stop`: Immediately cancels active speech upon encounter start or barge-in.
  - `voice_command`: Captures speech input from the player via Android STT to send queries back to desktop.
  - `encounter_start`: Alerts mobile companion of boss engage.

---

## Security & LAN Configuration

- **Unauthenticated & Unencrypted**: Both the daemon and desktop companion WebSocket servers are plain HTTP/WS. Expose
  them on `0.0.0.0` only on secure, trusted private local networks.
- **Android Network Security**: Cleartext `ws://` traffic is permitted via `network_security_config.xml`.
- **Android Permissions**: On Android 14+ (SDK 34–37), ensure local network permissions are allowed when connecting to
  desktop over LAN.
- **Emulator Tip**: When testing on the Android Emulator, use `10.0.2.2` to access the host machine's `127.0.0.1`.

---

## Build Targets

```sh
# Build shared WebSocket module
./gradlew :data:websocket:build

# Compile Desktop target
./gradlew :desktopApp:compileKotlin

# Assemble Android debug APKs
./gradlew :androidApp:assembleDebug
./gradlew :android-companion:assembleDebug
```

> **Note**: Per workspace development guidelines, do not invoke Gradle test tasks unless specifically requested.
