# Client Agent Guide

This document is the authoritative engineering guide for AI agents working on `client/`. Read the workspace-root
`AGENTS.md` for ecosystem context and service boundaries.

---

## 1. Architectural Principles & Boundaries

The `client/` project is a Kotlin Multiplatform (KMP) suite targeting JVM Desktop and Android (SDK 37). It consumes the
raw event stream from `wow-telemetry-daemon`, performs deterministic combat analysis, generates narrative battle
summaries using local LLMs (Ollama via Spring AI), persists local sessions, and broadcasts real-time spoken alerts to an
Android mobile companion.

### Core Invariants

- **Boundary with Daemon**: The WebSocket protocol (Protobuf binary default, JSON text optional) is the sole boundary.
  Never perform raw file I/O or combat-log parsing inside the client.
- **Deterministic Analysis vs. LLM**: All combat rules, numbers, player damage, healing, interrupts, deaths, and
  encounter stats are calculated deterministically in Kotlin code (`:combat-log`). **Never delegate core math, state
  tracking, or rule logic to an LLM.**
- **LLM Role**: Spring AI/Ollama is used strictly to phrase and narrate pre-computed statistics in natural language.
  Prompts
  enforce that the model cannot invent facts, numbers, or causes.
- **Multiplatform Purity**: Keep JDK-only APIs in `desktopApp` or `jvmMain` source sets. All code in `commonMain` must
  remain fully multiplatform compatible.
- **Structured Concurrency**: Never block the UI thread. Use Kotlin coroutines with appropriate dispatchers
  (`Dispatchers.IO` for file/network, `Dispatchers.Default` for heavy calculations).

---

## 2. Module Dependency Graph & Responsibilities

```
                      ┌───────────────┐
                      │  :desktopApp  │ (Desktop JVM entry point & companion server)
                      └───┬───────┬───┘
                          │       │
                          ▼       │
                 ┌────────────────┼────────────────┐
                 │  :androidApp   │                │
                 │(Full Android)  │                │
                 └────────┬───────┘                │
                          │                        │
                          ▼                        ▼
                 ┌──────────────────────────────────────┐
                 │            :presentation             │ (Compose UI, ViewModels, Nav3)
                 └──────────────┬───────────────────────┘
                                │
        ┌───────────────────────┼───────────────────────┐
        ▼                       ▼                       ▼
┌───────────────┐       ┌───────────────┐       ┌───────────────┐
│     :agent    │       │  :combat-log  │       │     :data     │
│(SpringAI+Olla)│       │ (Analyzer &   │       │               │
└───────┬───────┘       │    Batches)   │       └───┬───┬───┬───┘
        │               └───────┬───────┘           │   │   │
        │                       │        ┌──────────┘   │   └──────────┐
        │                       │        ▼              ▼              ▼
        │                       │  ┌───────────┐ ┌─────────────┐ ┌───────────────┐
        │                       │  │:data:local│ │:data:network│ │:data:websocket│
        │                       │  └─────┬─────┘ └──────┬──────┘ └──────┬────────┘
        │                       │        │              │               │
        └───────────────────────┼────────┴──────────────┴───────────────┘
                                ▼
                         ┌───────────────┐
                         │    :domain    │ (Pure models, interfaces, protocols)
                         └───────────────┘
                                ▲
                                │
                 ┌──────────────┴───────────────┐
                 │      :android-companion      │ (Mobile TTS companion app)
                 └──────────────────────────────┘
```

### Module Breakdown

| Module               | Responsibilities                                                                                                                        | Key Classes                                                                                                        |
|----------------------|-----------------------------------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------|
| `:domain`            | Pure business entities, repository interfaces, use cases, companion wire protocol. Zero framework dependencies.                         | `CombatStreamMessage`, `CharacterProfile`, `CompanionMessage`, `NarrationSettings`, `ProcessCombatEventUseCase`    |
| `:data:websocket`    | Centralized managed WebSocket client. Thread-safe connection lifecycle, exponential backoff, isolated one-shot commands.                | `ManagedWebSocketClient`, `WebSocketConfig`                                                                        |
| `:data:network`      | Network transport implementations, Protobuf Wire mappers, JSON decoders, Companion Ktor server controller.                              | `CombatEventRepositoryImpl`, `ProtoCombatLogEventMapper`, `CombatLogEventDecoder`, `CompanionServerControllerImpl` |
| `:data:local`        | Local persistence: Room databases (metadata and character profile), DataStore preferences, `.wowlog` session store.                     | `AppDatabase`, `CharacterProfileDatabase`, `FileCombatLogSessionStore`, `DesktopNarrationSettingsRepository`       |
| `:combat-log`        | Deterministic combat analysis: damage, healing, interrupts, deaths, pet attribution, encounter tracking.                                | `CombatLogAnalyzer`, `CombatEventBatch`, `CombatPlayer`, `PetRegistry`                                             |
| `:agent`             | JVM-only AI narration: Spring AI `ChatClient`, `ChatModelProvider`, bounded in-memory history, supporting documents, prompt guardrails. | `SpringAiCombatNarrator`, `ChatModelProvider`, `SupportingFileReader`                                              |
| `:presentation`      | Presentation layer: shared Compose Multiplatform UI, ViewModel, Navigation 3, design system.                                            | `TelemetryViewModel`, `AppNavigator`, `Route`, `ChronicleTheme`, `ChatScreen`                                      |
| `:desktopApp`        | Desktop launcher: window setup, CLI parsing (`--ws-url`), desktop file chooser, companion server lifecycle.                             | `main.kt`, `CommandLineParser`, `DesktopFileChooser`                                                               |
| `:androidApp`        | Full Android app: runtime `ACCESS_LOCAL_NETWORK` permissions, Android file picker, application lifecycle.                               | `MainActivity.kt`, `WowTelemetryApp.kt`                                                                            |
| `:android-companion` | Standalone Android companion: connects over LAN to desktop companion server, plays live TTS audio callouts.                             | `CompanionViewModel`, `CompanionScreen`, `CompanionSpeechEngine`, `CompanionWebSocketClient`                       |

---

## 3. WebSocket Ingestion & Reconnection (`:data:websocket` & `:data:network`)

- `CombatEventRepositoryImpl` delegates all WebSocket connectivity to `ManagedWebSocketClient`.
- **`WebSocketConfig` Parameters**:
  - `initialBackoffMs`: `500L`
  - `maxBackoffMs`: `5000L`
  - `backoffMultiplier`: `1.5`
  - `autoReconnect`: `true`
- **Session Resumption (`RESUME`)**:
  - On handshake, receives `HELLO` containing daemon's `epoch` and `last_seq`.
  - If reconnected to the same epoch, client automatically sends `RESUME` with `from_seq = lastProcessedSeq + 1`.
  - Daemon replays missing frames from its 10 MB ring buffer.
  - If epoch changed or buffer evicted, daemon sends `REPLAY_GAP`, and client resets stream sequence tracking.
- **One-Shot Command Execution**:
  - Administrative operations like `CLEAR_LOG` call `ManagedWebSocketClient.executeCommand(...)`.
  - Opens a short-lived isolated WebSocket connection to issue the command and await the response, ensuring zero
    disturbance to the continuous event stream flow.

---

## 4. Deterministic Combat Engine (`:combat-log`)

`CombatLogAnalyzer` calculates cumulative combat statistics strictly from event data:

- **Damage Formula**:
  ```kotlin
  effectiveDamage = max(0, baseAmount + blocked + resisted - max(0, overkill))
  ```
  Excludes `SWING_DAMAGE_LANDED`, `*_SUPPORT`, and `DAMAGE_SPLIT` to prevent double-counting.
- **Healing Formula**:
  ```kotlin
  effectiveHealing = max(0, amount - overheal)
  ```
  Plus valid `SPELL_ABSORBED` shields (excluding cheat-death and stagger mechanics).
- **Pet Attribution**:
  - `PetRegistry` tracks pet-to-owner mappings via `SPELL_SUMMON`, `COMBATANT_INFO`, and unit flags.
  - Pet damage, healing, and interrupts are credited to the owning player.
- **Encounter Tracking**:
  - `ENCOUNTER_START` creates a new active encounter context.
  - `ENCOUNTER_END` finalizes fight metrics, duration, wipe/kill status.
  - Keeps a history of the last 20 encounters (`MAX_ENCOUNTERS = 20`).

---

## 5. AI Narration Pipeline (`:agent`)

- Integrates **Spring AI** (`org.springframework.ai:spring-ai-client-chat`, `org.springframework.ai:spring-ai-ollama`)
  programmatically inside Koin (no Spring Boot).
- Connects to local Ollama instance at `http://localhost:11434`. Available models are dynamically queried from
  `/api/tags`.
- **Narration Settings (`NarrationSettings`)**:
  - `model`: default `llama3.2:latest`
  - `temperature`: `0.0 .. 2.0` (default `0.5`)
  - `batchFlushStrategy`: `SILENCE_WATCHDOG` (default) or `FLUSH_ON_DISCONNECT`
  - `batchSilenceTimeoutSeconds`: range `5..20` (default `10` seconds)
- **Supporting Documentation Retrieval**:
  - Up to 3 Markdown/text files are selected from `./knowledge` based on keyword overlap with active boss/zone names.
- **Strict Hallucination Prevention**:
  The system prompt strictly commands the LLM:
  1. Never ask questions; respond as a self-contained monologue.
  2. Never quote or display raw combat-log lines.
  3. Supporting documents provide background lore only; computed statistics are the sole source of truth.
  4. Never recalculate or invent numbers, names, timings, causes, or combat outcomes.

---

## 6. Persistence & Storage (`:data:local`)

- **Room Multiplatform**:
  - `AppDatabase` (`wow-telemetry`): Caches `Spell`, `SpellName`, and `Creature` metadata queried by ID.
  - `CharacterProfileDatabase` (`wow-telemetry-profile`): Stores local player character profile (`characterName`,
    `characterClass`, `realm`).
- **DataStore Preferences**:
  - `DesktopNarrationSettingsRepository` manages persistent user settings (selected Ollama model, temperature, flush
    strategies).
- **Session Files (`.wowlog`)**:
  - When ingest mode is `COLLECT`, `FileCombatLogSessionStore` writes raw incoming frames to an append-only binary
    session file.
  - Replay loads and processes stored sessions in 2,000-frame chunks.

---

## 7. Android Companion App & Protocol (`:android-companion`)

- Connects over LAN WebSocket to the desktop companion server hosted on port `8766`.
- **Protocol Messages (`CompanionMessage`)**:
  - `tts_speak(text, priority, utteranceId)`: Sent by desktop to trigger speech playback.
  - `tts_stop(reason)`: Sent by desktop to interrupt speech immediately on boss pull or barge-in.
  - `encounter_start(encounterName)`: Notifies companion of combat engagement.
  - `voice_command(text, timestamp)`: Sent by companion when player speaks a voice command via STT.
  - `status_update(status, details)`: Sent by companion to reflect connection or microphone states.
- Handled on Android by `CompanionSpeechEngine` using Android's native `TextToSpeech` engine.

---

## 8. Development Constraints & Guardrails

- **Client Tests**: **Do not run client test tasks** unless the user explicitly requests them. Running client tests can
  trigger heavy Gradle test workers and emulator hooks.
- **Compilation Check**: If build verification is needed, compile desktop bytecode only:
  ```sh
  ./gradlew :desktopApp:compileKotlin
  ```
- **Koin Dependency Injection**: Keep Koin module definitions at application and data boundaries (`appModule`,
  `networkDataModule`, `localDataModule`, `agentModule`). Never leak Koin into domain interfaces.
- **Network Boundaries**: LAN connections are unauthenticated. Keep desktop companion server and daemon bound to
  `127.0.0.1` by default; bind to `0.0.0.0` only on explicitly trusted local networks.
