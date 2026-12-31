<p align="center">
  <img src="docs/media/banner.svg" alt="Iris — Native Android client for Hermes Agent by wutz.io" width="100%">
</p>

<p align="center">
  <strong>A native Android client for <a href="https://github.com/NousResearch/hermes-agent">Hermes Agent</a>, by <a href="https://wutz.io">wutz.io</a>.</strong><br>
  Your AI agent keeps running on your own computer. Iris is the private, full-featured remote control in your pocket.
</p>

<p align="center">
  <a href="https://github.com/itmitalles-software/iris/releases/latest"><img src="https://img.shields.io/badge/release-v0.3.0-43C0B4?style=flat-square" alt="Latest release v0.3.0"></a>
  <img src="https://img.shields.io/badge/Kotlin_2.4-Jetpack_Compose-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin 2.4 and Jetpack Compose">
  <img src="https://img.shields.io/badge/Android-8.0%E2%80%9317_(API_26%E2%80%9337)-8CC665?style=flat-square&logo=android&logoColor=white" alt="Android 8.0 to 17 (API 26 to 37)">
  <img src="https://img.shields.io/badge/license-Apache--2.0-5B9CF0?style=flat-square" alt="Apache-2.0 License">
  <a href="https://iris.wutz.io"><img src="https://img.shields.io/badge/website-iris.wutz.io-A47CE0?style=flat-square" alt="Website iris.wutz.io"></a>
  <img src="https://img.shields.io/badge/telemetry-none-F59A45?style=flat-square" alt="No telemetry">
</p>

<p align="center">
  <img src="docs/media/demo-preview.webp" alt="Iris v0.3.0 visual walkthrough showing dark and light modes, chat with tool calls, navigation drawer, German localization, and About screen" width="840">
</p>

<p align="center">
  <sub>Animated preview assembled from real v0.3.0 release-build captures · <a href="docs/media/demo.mp4">Watch full H.264 MP4 clip</a></sub>
</p>

> **Product naming & independence notice:** Iris (formerly **Apollo**, renamed on 2026-10-17) is an independent open-source Android client for Hermes Agent developed by [wutz.io](https://wutz.io). It is not affiliated with or endorsed by Nous Research. Iris started as a fork of [Hermes Mobile](https://github.com/Hy4ri/hermes-mobile) by Hy4ri and has been developed independently since 2026-10-13; see [ORIGIN.md](ORIGIN.md) and [NOTICE](NOTICE).
>
> To let existing installs upgrade in place without losing data, the Android package/application ID (`io.wutz.apollo`), debug ID (`io.wutz.apollo.dev`), `ThemePreset.APOLLO`, persisted preference keys, and signing certificate CN (`CN=Apollo`) intentionally keep their legacy spelling. *(Note: the GitHub repository description currently still references the former name "Apollo".)*

---

## Table of Contents

- [Overview & What It Does](#overview--what-it-does)
- [Visual Showcase](#visual-showcase)
- [Feature Matrix & Status](#feature-matrix--status)
- [Architecture & How It Works](#architecture--how-it-works)
- [Repository Layout & Tech Stack](#repository-layout--tech-stack)
- [Getting Started](#getting-started)
  - [Requirements & Compatibility](#requirements--compatibility)
  - [Install & Verify the APK](#install--verify-the-apk)
- [Connect over Tailscale (recommended)](#connect-over-tailscale-recommended)
  - [Quick setup (Linux with systemd)](#quick-setup-linux-with-systemd)
  - [Manual setup](#manual-setup)
  - [Troubleshooting](#troubleshooting)
- [Building from Source & Distributions](#building-from-source--distributions)
- [Security & Privacy](#security--privacy)
- [Testing, Quality & Development Workflow](#testing-quality--development-workflow)
- [Optional Hermes TUI Skin & Website](#optional-hermes-tui-skin--website)
- [Project Status, Known Limitations & License](#project-status-known-limitations--license)

---

## Overview & What It Does

**Hermes Agent** is a self-hosted AI agent that runs tools, edits files, manages projects, and automates tasks on your own computer. When you step away from your desk, you still need a fast, trustworthy way to chat with it, review code changes, approve sensitive commands, and monitor background jobs.

**Iris** fills that gap as a **direct client** — it runs no backend server, no cloud relay, and no push proxy of its own. Instead, your phone connects directly to your host's `hermes serve` dashboard API and WebSocket JSON-RPC 2.0 gateway (typically over tailnet-only HTTPS via [Tailscale Serve](https://tailscale.com/kb/1312/serve)). Everything stays on hardware you control, while your phone gives you native Compose speed, offline message persistence, hands-free voice chat, and encrypted credential storage.

### Why Iris?

- **Direct & private by design:** Only one optional outbound call ever leaves your server URL — the GitHub release check (completely removed in Google Play and F-Droid builds). No analytics, crash reporters, ads, or trackers exist in the app.
- **Full desktop-parity control:** Not just a chat box — Iris exposes **32 UI feature packages**, covering **185 core REST endpoints**, **40 Kanban plugin routes**, **84 typed WebSocket RPC methods**, and dedicated real-time audio sockets.
- **Built for daily reliability:** After a dropped connection, Iris replays missed events via sequence numbers (`session.events.since`) and restores unresolved approval prompts (`approval.pending`) without closing the server session, so desktop and TUI clients keep their runs.
- **Distinctive, readable UI:** True-black AMOLED dark mode by default, pure-white light mode, customizable OKLCH-verified accents (neutral white-grey/granite, per-screen colorful rotation, or a rainbow hue slider), classical **Cinzel** display typography, and seven additional theme presets plus Material You.

---

## Visual Showcase

Every screenshot below is a real capture from the **v0.3.0 release build** (1080×2400) stored under [`docs/screenshots/`](docs/screenshots/). The walkthrough video ([`docs/media/demo.mp4`](docs/media/demo.mp4), 1280×720 H.264 `yuv420p`) and inline preview above are composed strictly from these unaltered captures. *(An older offline Compose fixture recording from the pre-rename PR #66 unit test is also archived for reference in [`docs/verification/pr-66/chat-screen-recording.mp4`](docs/verification/pr-66/chat-screen-recording.mp4).)*

### System Overview

<p align="center">
  <img src="docs/media/architecture.svg" alt="Iris end-to-end system architecture diagram connecting Android device, Iris client, encrypted transport, and self-hosted Hermes Agent host" width="100%">
</p>

### English Screenshots — Dark Mode (Default) & Light Mode

| Welcome Screen | Chat & Tool Calls | Navigation Drawer | About & Provenance |
| :---: | :---: | :---: | :---: |
| <img src="docs/screenshots/iris-landing-dark.png" width="190" alt="Iris welcome screen in dark mode with rainbow winged bust illustration, emblem, IRIS wordmark, Connections and Sign in buttons"> | <img src="docs/screenshots/iris-chat-dark.png" width="190" alt="Iris chat screen in dark mode showing a terminal tool call card, bash code block with copy button, context meter, and composer"> | <img src="docs/screenshots/iris-navigation-dark.png" width="190" alt="Iris navigation drawer in dark mode grouped into Converse, Automate, and Configure sections"> | <img src="docs/screenshots/iris-about-dark.png" width="190" alt="Iris About screen in dark mode showing version v0.3.0, wutz.io developer credit, licenses, and upstream attribution"> |
| <img src="docs/screenshots/iris-landing.png" width="190" alt="Iris welcome screen in light mode on pure white background"> | <img src="docs/screenshots/iris-chat.png" width="190" alt="Iris chat screen in light mode with crisp bordered cards and dark code block"> | <img src="docs/screenshots/iris-navigation.png" width="190" alt="Iris navigation drawer in light mode with neutral granite selection highlight"> | <img src="docs/screenshots/iris-about.png" width="190" alt="Iris About screen in light mode"> |
| *AMOLED black / white landing with rainbow engraving* | *Streaming reply, tool card, syntax-highlighted code & context bar* | *Converse, Automate & Configure across 32 feature areas* | *Version, build provenance, Cinzel & Apache-2.0 licenses* |

<details>
<summary><strong>German Localization Screenshots (Dark & Light)</strong> — complete EN/DE parity enforced in CI</summary>

<br>

| Startbildschirm | Chat & Werkzeugaufrufe | Navigationsmenü | Über Iris |
| :---: | :---: | :---: | :---: |
| <img src="docs/screenshots/iris-landing-de-dark.png" width="190" alt="Iris welcome screen in German dark mode"> | <img src="docs/screenshots/iris-chat-de-dark.png" width="190" alt="Iris chat screen in German dark mode"> | <img src="docs/screenshots/iris-navigation-de-dark.png" width="190" alt="Iris navigation drawer in German dark mode"> | <img src="docs/screenshots/iris-about-de-dark.png" width="190" alt="Iris About screen in German dark mode"> |
| <img src="docs/screenshots/iris-landing-de.png" width="190" alt="Iris welcome screen in German light mode"> | <img src="docs/screenshots/iris-chat-de.png" width="190" alt="Iris chat screen in German light mode"> | <img src="docs/screenshots/iris-navigation-de.png" width="190" alt="Iris navigation drawer in German light mode"> | <img src="docs/screenshots/iris-about-de.png" width="190" alt="Iris About screen in German light mode"> |

</details>

---

## Feature Matrix & Status

| Area | Implemented Capabilities | Status |
| :--- | :--- | :--- |
| **Chat & Streaming** | Live WebSocket streaming replies, incremental Markdown parser (re-parses only the open tail), native Compose LaTeX math, syntax highlighting, copy buttons, reasoning traces, tool call cards & output-risk indicators, stop/interrupt, steer, branch, `/compress`, reactions, inline media, per-chat drafts, slash commands, and in-chat search including **"Search older messages"**. | Shipped (v0.3.0) |
| **Context References** | Typing `@` in the composer fetches live completions from `complete.path` (`@file:`, `@folder:`, `@diff`, `@staged`, `@git:`, `@url:`, profiles, and plugin providers). | Shipped (gracefully hidden on older servers) |
| **Git Review & Checkpoints** | **Changes** sheet (`/api/git/*`): inspect working directory, branch, and paginated diffs; stage, unstage, commit, push, or discard individual files with confirmations. **Checkpoints** sheet (`rollback.*`): inspect diffs since a checkpoint and restore one or all files (optionally rewinding the chat by one turn). | Shipped (needs server git routes / `checkpoints.enabled: true`) |
| **Approvals & Prompts** | Tool execution approvals, clarify questions, `sudo`, secret, and credential-vault prompts — answerable inline in chat or directly from Android notifications. | Shipped (live connection required; 5 min server default timeout) |
| **Sessions & Projects** | Browse, search, pin, archive, rename, export/import, and prune sessions; group chats into projects; **All profiles** history filter (`GET /api/profiles/sessions`, cross-profile rows switch cleanly when opened); sequence-based event replay (`session.events.since`). | Shipped (v0.3.0) |
| **Files & Share Sheet** | Attach images, PDFs, and arbitrary files, or **share content into Iris from any Android app** via `ShareTargetActivity`. Browse, upload, and download host files. | Shipped (v0.3.0) |
| **Automation** | Scheduled **cron jobs** (editor with blueprints & monitor mode), **Kanban boards & tasks** (live WebSocket tail, AI **triage task decomposition** via `POST /tasks/{id}/decompose`, messenger **home-channel notification switches**), and **webhooks**. | Shipped (v0.3.0) |
| **Agent Management** | Models & providers (including **custom OpenAI-compatible endpoints** validated before save), profiles & `SOUL.md`, skills, MCP servers (catalog & OAuth), plugins, toolsets, connectors (including **account aliases** on Hermes v0.22+), env keys, YAML config, live logs, background processes, subagents, gateway/channels, usage/token analytics, achievements, and billing. | Shipped (server-gated routes hide cleanly when absent) |
| **Voice & Audio** | Dictation and read-aloud through Hermes' audio endpoints, plus a hands-free **voice conversation mode** (`VoiceConversationMachine`: listen → transcribe → send → stream TTS → listen, with barge-in interrupt). | Shipped (physical-phone voice loop check tracked in [#4](https://github.com/itmitalles-software/iris/issues/4)) |
| **Android Integration** | Completion & approval notifications with inline reply, optional foreground background connection, Quick Settings tile, launcher/session shortcuts, digital-assistant role, persistent sidebar on wide screens (`≥ 840 dp`), and `Ctrl+Enter` hardware keyboard send. | Shipped (v0.3.0) |
| **Themes & Localization** | 8 presets (`Iris`/`APOLLO`, `Default`, `Monochrome`, `Gruvbox`, `Catppuccin`, `AMOLED`, `Nord`, `Garnet`), OKLCH accent modes (`Neutral`, `Colorful`, `Custom` rainbow slider), Material You on API 31+. Full **English & German** (`values/` and `values-de/`); partial legacy Arabic, Chinese, Italian, Korean, and Spanish (missing keys fall back to English). | Shipped (v0.3.0) |
| **App Lock & Recovery** | Optional biometric/PIN app lock (hides notification text & actions; uses `FLAG_SECURE` on API 26–32). Encrypted **Keystore AES-256-GCM + DataStore** credential storage with automatic migration from legacy `EncryptedSharedPreferences`, SQLCipher `PRAGMA rekey`, and a confirmed "Reset Iris data" recovery screen (#28). | Shipped (v0.3.0) |

---

## Architecture & How It Works

Iris is a single-module Android app organized into strict package layers under `io.wutz.apollo`:

- **Wiring** (`MainActivity`, `Navigation`, `NavigationController`, `NavigationKeys`, `ScreenRegistry`, `HermesControlApp`) — uses **Jetpack Navigation3** (`NavDisplay` + `rememberNavBackStack` with `@Serializable` keys) and a screen-owned `DrawerGestureController`.
- **Presentation** (`ui/<feature>`, `ui/common`) — 32 feature packages built with Jetpack Compose and Material 3. Complex chat workflows live inside focused delegates under `ui/chat/` (`ChatSessionContext`, `ChatHistoryPager`, `ChatRequestTracker`, `ChatTimelineDelegate`, `ChatContextUsageDelegate`, `ChatCompressionDelegate`, `ChatAtContextDelegate`, `ChatCheckpointsDelegate`, `ChatSlashCommandsDelegate`, and more) instead of bloating `ChatViewModel`.
- **Platform Services** (`notification`, `applock`, `assistant`, `share`, `shortcuts`) — foreground messaging service, notification inline-reply receiver, biometric app lock gate, digital-assistant voice service, Android share target, and Quick Settings tile.
- **Data** (`data/{config,local,model,remote,repository,session,update,voice,ws}`) — combines Retrofit REST calls, the singleton `HermesWsClient` (an instance of `HermesWsConnection` implementing JSON-RPC 2.0 with typed `openrpc.json`-validated descriptors and `ReplayTracker`), dedicated voice WebSockets, `KanbanEventsClient`, Room 3 + SQLCipher caching, and Keystore-backed DataStore secrets.
- **Foundation** (`theme`, `util`) — design tokens, OKLCH accent palette generator, `Cinzel` typography, and pure formatting helpers.

### 1. Client Architecture (Compose, Delegates, Data & Platform)

```mermaid
flowchart TB
    subgraph Wiring["App Wiring & Navigation3"]
        App["HermesControlApp & MainActivity"]
        Nav["NavigationController & ScreenRegistry (NavKey)"]
    end

    subgraph UI["Presentation Layer (32 UI Packages)"]
        Chat["ChatScreen & ChatViewModel"]
        Delegates["Chat Delegates (SessionContext, HistoryPager, @context, Checkpoints, Git)"]
        Md["Incremental Markdown & LaTeX Pipeline"]
        Features["History, Projects, Kanban, Cron, Models, Connectors, Settings"]
        VoiceUI["VoiceConversationController & Machine"]
    end

    subgraph Platform["Android Platform Services"]
        Notif["ChatNotificationService & Reply Receiver"]
        Lock["AppLockGate (Biometric / PIN)"]
        Share["ShareTargetActivity & Shortcuts / QS Tile"]
        Asst["VoiceInteractionService (Assistant Role)"]
    end

    subgraph Data["Data & Networking Layer"]
        Api["ApiClient (Retrofit REST: 185 core + 40 Kanban)"]
        Ws["HermesWsConnection (/api/ws JSON-RPC 2.0 + ReplayTracker)"]
        VoiceWS["VoiceSockets (speak-stream & transcribe-stream)"]
        KanbanWS["KanbanEventsClient (Live board events)"]
        Store["EncryptedDataStoreSecretStore (Keystore AES-256-GCM)"]
        Db["HermesDatabase (Room 3 + SQLCipher)"]
    end

    subgraph Host["Self-Hosted Hermes Agent"]
        Serve["hermes serve (127.0.0.1:9119 via Tailscale HTTPS)"]
    end

    App --> Nav
    App --> Lock
    Share --> Nav
    Asst --> Nav
    Nav --> Chat
    Nav --> Features
    Chat --> Delegates
    Chat --> Md
    Chat --> VoiceUI
    Delegates --> Api
    Delegates --> Ws
    Delegates --> Db
    Features --> Api
    Features --> KanbanWS
    VoiceUI --> VoiceWS
    Notif --> Ws
    Api --> Store
    Ws --> Store
    VoiceWS --> Store
    Api --> Serve
    Ws --> Serve
    VoiceWS --> Serve
    KanbanWS --> Serve
```

### 2. Hermes Agent Streaming Turn, Tool Call, Approval & Replay Sequence

Iris uses **HTTPS REST** for management/auth and a persistent **WebSocket JSON-RPC 2.0** socket (`/api/ws`) for streaming tokens, tool execution, interactive approvals, and sequence-tracked reconnect replay.

```mermaid
sequenceDiagram
    autonumber
    actor User
    participant Iris as Iris Client (ChatViewModel)
    participant WS as HermesWsConnection (/api/ws)
    participant Auth as REST API (hermes serve)
    participant Agent as Hermes Agent Runtime

    Iris->>Auth: "POST login / mint WebSocket ticket"
    Auth-->>Iris: "Session cookie & fresh ?ticket= credential"
    Iris->>WS: "Connect WSS /api/ws?ticket=... (client.capabilities)"
    WS-->>Agent: "Open JSON-RPC 2.0 session"
    Agent-->>WS: "gateway.ready"

    User->>Iris: "Send prompt (with optional @file: or attachment)"
    Iris->>WS: "RPC prompt.submit (session_id, text)"
    WS->>Agent: "Dispatch turn"
    Agent-->>WS: "message.start"
    Agent-->>WS: "reasoning.delta / reasoning.available"
    Agent-->>WS: "tool.start (e.g. terminal command)"
    WS-->>Iris: "Render running tool card"

    opt Dangerous tool requires manual approval
        Agent-->>WS: "approval.request (request_id, full command)"
        WS-->>Iris: "Show approval card (or notification action)"
        Iris->>WS: "RPC approval.received"
        User->>Iris: "Tap Approve or Deny"
        Iris->>WS: "RPC approval.respond (request_id, decision)"
        WS->>Agent: "Resume or block tool"
    end

    Agent-->>WS: "tool.progress / tool.output_risk / tool.complete"
    Agent-->>WS: "message.delta (streamed tokens)"
    WS-->>Iris: "Incremental Markdown tail re-parse"
    Agent-->>WS: "message.complete (text, reasoning, usage)"
    WS-->>Iris: "Persist to Room 3 + SQLCipher"

    opt Connection drops mid-turn & reconnects
        Iris->>WS: "Reconnect with fresh ticket"
        Iris->>WS: "RPC session.events.since (last_seen_seq)"
        WS-->>Iris: "Replay missed events (ReplayTracker)"
        Iris->>WS: "RPC approval.pending"
        WS-->>Iris: "Restore unresolved approval prompts"
    end
```

### 3. Hands-Free Voice Conversation State Machine

`VoiceConversationMachine` (`ui/chat/voice/`) is a pure state machine driving real-time microphone capture (`VoiceActivityDetector`), live speech-to-text (`/api/audio/transcribe-stream` with upload fallback), and streamed text-to-speech playback (`/api/audio/speak-stream`). Losing audio focus or moving the app to `ON_STOP` shuts the loop down cleanly.

```mermaid
stateDiagram-v2
    [*] --> Idle
    Idle --> Listening: "Start voice mode (fresh WS tickets)"
    Listening --> Transcribing: "VAD detects end of speech"
    Transcribing --> Listening: "Empty utterance"
    Transcribing --> WaitingForReply: "prompt.submit (INTERRUPT or QUEUE)"
    WaitingForReply --> Speaking: "First reply tokens -> speak-stream PCM"
    Speaking --> Listening: "Playback complete (turn finished)"
    Speaking --> Listening: "Barge-in detected (stop TTS playback)"
    WaitingForReply --> Idle: "ON_STOP / audio focus lost / user exit"
    Speaking --> Idle: "ON_STOP / audio focus lost / user exit"
    Listening --> Idle: "ON_STOP / audio focus lost / user exit"
```

---

## Repository Layout & Tech Stack

### Annotated Repository Structure

```text
iris/
├── app/
│   ├── build.gradle.kts              # AGP 9.5 config, build types (debug/release/play), custom gates
│   ├── proguard-rules.pro            # R8 minification & keep rules
│   ├── schemas/                      # Exported Room 3 database schemas (preserve for migrations)
│   └── src/
│       ├── main/java/io/wutz/apollo/
│       │   ├── applock/              # Optional biometric / PIN app lock gate
│       │   ├── assistant/            # Digital-assistant VoiceInteractionService
│       │   ├── data/
│       │   │   ├── config/           # ServerStore, ConnectionProfile, URL/header migrations
│       │   │   ├── local/            # AuthManager, Keystore AES-256-GCM DataStore, Room 3 + SQLCipher
│       │   │   ├── model/            # ~75 API/WebSocket DTO files
│       │   │   ├── remote/           # ApiClient, HermesApiService (185), KanbanApiService (40), mTLS/cookies
│       │   │   ├── repository/       # KanbanRepository, KanbanDispatcherNudger, VoiceNoteRepository
│       │   │   ├── session/          # ActiveSessionHolder, ProfileSwitchCoordinator
│       │   │   ├── update/           # GitHub release update checker (disabled in play builds)
│       │   │   ├── voice/            # speak-stream & transcribe-stream WebSocket clients
│       │   │   └── ws/               # HermesWsConnection, WsTransport, ReplayTracker, contract/ (84 RPCs)
│       │   ├── notification/         # ChatNotificationService, NotificationReplyReceiver
│       │   ├── share/                # ShareTargetActivity, ShareInbox (Android share sheet)
│       │   ├── shortcuts/            # Dynamic shortcuts & Quick Settings tile
│       │   ├── theme/                # 8 presets, OKLCH AccentPalette, IrisType (Cinzel)
│       │   ├── ui/                   # 32 feature packages + chat delegates + incremental Markdown
│       │   └── util/                 # Formatting, bidi, locale wrapper
│       ├── play/AndroidManifest.xml  # Removes REQUEST_INSTALL_PACKAGES for Play / F-Droid
│       ├── test/                     # 484 Kotlin test files + vendored gateway-contract/openrpc.json
│       └── androidTest/              # 75 Kotlin Compose UI & DB instrumentation test files
├── docs/
│   ├── media/                        # Lightweight README SVGs (banner, architecture) & showcase video/preview
│   ├── screenshots/                  # 16 real v0.3.0 release-build captures (EN/DE × light/dark)
│   ├── brand/                        # Canonical iris-logo-master.svg, art specs & provenance
│   ├── ARCHITECTURE.md               # Authoritative architecture conventions & dependency rules
│   ├── BRANDING.md                   # Iris design system, palette table & asset pipeline
│   ├── connection-reference.md       # Loopback token, mTLS, private CA, CF Access, multi-server
│   └── FDROID.md                     # F-Droid readiness checklist & reproducible build notes
├── fastlane/metadata/android/        # EN & DE store listings, icons, feature graphics & changelogs
├── integrations/hermes-tui/          # Optional Iris skin (iris.yaml) & patch for Hermes Agent TUI
├── scripts/
│   ├── server/setup-hermes-for-iris.sh  # Automated Linux/systemd Hermes host configurator
│   ├── brand/                        # Logo, illustration & TUI art generators
│   ├── check-fdroid-readiness.sh     # Static F-Droid & metadata compliance checks
│   ├── check_website.py              # Static site link/anchor validator
│   └── sync-gateway-contract.sh      # Refresh vendored OpenRPC contract from hermes-agent
├── website/                          # Static marketing/docs site published to https://iris.wutz.io
└── .github/workflows/                # android.yml, release.yml, codeql.yml, contract-drift.yml, website.yml
```

### Pinned Core Stack (`gradle/libs.versions.toml`)

| Layer | Technology / Library | Pinned Version |
| :--- | :--- | :--- |
| Language & Build | Kotlin · AGP · KSP · JDK | `2.4.21` · `9.5.3` · `2.3.16` · Java `21` |
| UI & Navigation | Jetpack Compose BOM · Material 3 · Navigation3 | `2026.12.00` · `1.2.0` |
| Lifecycle & Async | AndroidX Lifecycle · Coroutines · Kotlinx Serialization | `2.11.0` · `1.11.0` · `1.13.0` |
| Networking | OkHttp · Retrofit | `5.5.1` · `3.0.0` |
| Local Persistence | Room 3 · SQLCipher · Jetpack DataStore | `3.0.3` · `4.22.0` · `1.2.1` |
| Rendering & Media | Native Compose LaTeX · Coil 3 · Media3 (ExoPlayer) | `1.9.1` · `3.7.0` · `1.11.1` |
| Quality & Testing | ktlint · Kover · JUnit 5/4 · MockK · Turbine | `1.8.0` · `0.9.11` · `6.1.3` / `4.13.2` · `1.14.13` · `1.2.1` |

---

## Getting Started

### Requirements & Compatibility

- **Phone, tablet, or foldable** running **Android 8.0 (API 26) or newer** (compiled against API 37.1, targetSdk 37). ABIs packaged: `arm64-v8a`, `armeabi-v7a`, `x86_64` (32-bit `x86` is omitted to save ~2.3 MB).
- **Hermes Agent** with the headless dashboard API (`hermes serve`).
  - Tested extensively with **Hermes Agent v0.21.6** and live-checked on an API 37 emulator against **Hermes 1.0.8** (2026-12-26).
  - Gateway RPC calls are verified against the vendored OpenRPC contract of `NousResearch/hermes-agent` commit [`5ed9f85`](app/src/test/resources/gateway-contract/SOURCE) (2026-12-20, **273 methods**).
  - See [Known Limitations](#project-status-known-limitations--license) for two Hermes version-specific caveats.
- **Tailscale** on both your computer and your phone (strongly recommended for zero open ports and valid HTTPS certificates).

### Install & Verify the APK

Download the signed APK from the [latest GitHub release](https://github.com/itmitalles-software/iris/releases/latest) (`iris-v<version>.apk`) and install it on your device. Updates install cleanly over previous Iris and Apollo releases.

Before installing, verify the signing certificate (`apksigner` ships with the Android SDK build-tools):

```bash
apksigner verify --print-certs iris-v0.3.0.apk | grep SHA-256
```

The SHA-256 digest **must** match [`.github/release-cert.sha256`](.github/release-cert.sha256):

```text
f6ff6e51356e8aa37eb23a518dee62691fad0a1eebb9c68298a0d0bc9880fb3e
```

(`CN=Apollo, O=wutz.io, C=DE` — kept from before the rename so installed apps update seamlessly.)

You can also verify the release checksum and GitHub build provenance attestation:

```bash
sha256sum -c SHA256SUMS
gh attestation verify iris-v0.3.0.apk -R itmitalles-software/iris
```

---

## Connect over Tailscale (recommended)

**Tailscale Serve** exposes your local `127.0.0.1:9119` Hermes dashboard over valid HTTPS **strictly inside your private tailnet** — no router port forwarding, no public IP exposure, and no disabled certificate checks.

### Quick setup (Linux with systemd)

On the computer running Hermes Agent:

```bash
curl -fsSLO https://raw.githubusercontent.com/itmitalles-software/iris/main/scripts/server/setup-hermes-for-iris.sh
less setup-hermes-for-iris.sh        # inspect first — only touches your user account
bash setup-hermes-for-iris.sh        # prompts for a login password
sudo tailscale serve --bg 9119       # exact command printed by the script
```

What the script does:
1. Creates a dashboard login storing only an **scrypt password hash** and random session secret.
2. Writes `~/.config/iris/hermes-serve.env` with mode `600` (reuses an existing `~/.config/apollo` folder from before the rename; leaves `config.yaml` untouched).
3. Installs and starts the systemd user unit `hermes-serve` bound to `127.0.0.1:9119`.
4. Verifies that authentication is enforced and foreign `Host` headers are rejected.

Re-run it anytime — it preserves your existing login unless you pass `--new-login`. Enable lingering once (`loginctl enable-linger $USER`) if you want Hermes to keep running while logged out.

#### `setup-hermes-for-iris.sh` Flags

| Flag | Description |
| :--- | :--- |
| `--user NAME` | Login username (default: `$USER`). |
| `--password-stdin` | Read password from stdin instead of interactive prompt. |
| `--generate-password` | Generate a random password and save it to the login file. |
| `--new-login` | Replace an existing login. |
| `--public-url URL` | HTTPS origin the phone connects to (default: `https://<tailscale name>`). |
| `--port PORT` | Loopback port for `hermes serve` (default: `9119`). |
| `--service-name NAME` | Systemd user unit name (default: `hermes-serve`). |
| `--config-dir DIR` | Env/login directory (default: `~/.config/iris`, or existing `~/.config/apollo`). |
| `--no-service` | Only write the env file and print how to start `hermes serve` manually. |
| `--uninstall` | Stop and remove the unit and files created by the script. |

Then in Iris: tap **Sign in**, enter `https://<machine>.<tailnet>.ts.net`, and log in. Iris probes the auth mode, stores your session in Keystore-encrypted DataStore, and reconnects automatically.

### Manual setup

Configure `hermes serve --host 127.0.0.1 --port 9119` with environment variables or the `dashboard:` block in `config.yaml`:

| Environment variable | `config.yaml` key | Purpose |
| :--- | :--- | :--- |
| `HERMES_DASHBOARD_PUBLIC_URL=https://<machine>.<tailnet>.ts.net` | `dashboard.public_url` | Exact HTTPS origin. Required for proxied requests (`Host` guard) and activates the login gate. |
| `HERMES_DASHBOARD_BASIC_AUTH_USERNAME` | `dashboard.basic_auth.username` | Username for basic-auth login. |
| `HERMES_DASHBOARD_BASIC_AUTH_PASSWORD_HASH` | `dashboard.basic_auth.password_hash` | `scrypt$16384$8$1$<salt>$<key>` password hash. |
| `HERMES_DASHBOARD_BASIC_AUTH_SECRET` | `dashboard.basic_auth.secret` | 32 random bytes, base64-encoded (session signing). |

Additional setups — loopback token, browser sign-in, **mTLS client certificates**, **private certificate authorities**, **Cloudflare Access custom headers**, and **multiple servers** — are documented in [docs/connection-reference.md](docs/connection-reference.md). Plain `http://` is permitted for trusted LAN/emulator networks only; the login screen warns when cleartext is used.

### Troubleshooting

- **`401` after entering the correct password:** `public_url` is unset or set to a loopback address, so Hermes' password gate is disabled. Set `public_url` to the exact HTTPS origin you enter in Iris and restart Hermes.
- **`400 Invalid Host header`:** `public_url` does not exactly match the URL origin Iris sends (scheme, host, and port must match).
- **Cannot reach the server:** Verify Tailscale is connected on the phone and `tailscale serve status` on your host lists port `9119`.
- **Decryption error after restoring a backup on a new phone:** Android Keystore keys do not transfer across devices. Iris detects this and shows a confirmed **Reset Iris data** screen so you can sign in cleanly.
- More scenarios (mTLS, private CAs) are covered in [docs/connection-reference.md](docs/connection-reference.md#troubleshooting).

---

## Building from Source & Distributions

Prerequisites: **JDK 21** (Temurin recommended) and **Android SDK 37** (`platform android-37`, `build-tools 37`), or simply enter the reproducible Nix shell via `nix develop` (uses [`flake.nix`](flake.nix) and `.envrc`). `ktlint 1.8.0` is downloaded automatically by Gradle — no global install required.

```bash
# Optional: set SDK path if ANDROID_HOME is not exported
echo "sdk.dir=/path/to/Android/Sdk" > local.properties

# Run the full local pre-commit gate
./gradlew gate

# Build and install debug APK (installs side by side as io.wutz.apollo.dev / "Iris Dev")
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### Build Types & Distributions

| Distribution | Gradle Task | Output Artifact | Self-Updater | `REQUEST_INSTALL_PACKAGES` |
| :--- | :--- | :--- | :--- | :--- |
| **Debug** | `assembleDebug` | `app/build/outputs/apk/debug/app-debug.apk` | Enabled (`io.wutz.apollo.dev`) | Present |
| **GitHub Release** | `assembleRelease` | `app/build/outputs/apk/release/app-release.apk` | Enabled (`api.github.com` check) | Present |
| **Google Play** | `bundlePlay` | `app/build/outputs/bundle/play/app-play.aab` | Disabled (`SELF_UPDATE_ENABLED=false`) | **Removed** (enforced by `checkPlayPermissions`) |
| **F-Droid (unsigned)** | `assemblePlay` | `app/build/outputs/apk/play/app-play-unsigned.apk` | Disabled | **Removed** |

Signing environment variables for release/Play builds: `KEYSTORE_PATH`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`. Version overrides: `-PversionName=0.3.0 -PversionCode=300` (`versionCode = MAJOR * 10000 + MINOR * 100 + PATCH`). Two separate clean unsigned `assemblePlay` builds matched **byte-for-byte** (13,538,552 bytes, 177 identical ZIP entries) on 2026-12-26; see [BUILD.md](BUILD.md) and [docs/FDROID.md](docs/FDROID.md) for details.

---

## Security & Privacy

- **Zero backend, zero telemetry:** Iris sends no analytics, crash dumps, or identifiers anywhere. The only non-server request is the optional GitHub release check (absent from `play` / F-Droid builds).
- **Modern encrypted storage:** Replaced deprecated `EncryptedSharedPreferences` with **Android Keystore AES-256-GCM + Jetpack DataStore** (`EncryptedDataStoreSecretStore` + `KeystoreAesGcmCipher`), binding each store name as Authenticated Associated Data (AAD) so ciphertext cannot be replayed across stores. A one-time read-back-verified migrator (`LegacyEncryptedPrefsReader`) upgrades existing installs, and `SqlCipherKeyMigrator` re-keys the local **Room 3 + SQLCipher** chat cache.
- **Strict TLS & scoped cookies:** Server certificate and hostname verification are never disabled. Session cookies are only sent to the active server (`CookieManager.isActiveServerUrl`); external release checks use a separate cookie-less `OkHttpProvider.external`. Debug HTTP logging is capped at `Level.BASIC` and release logging is `NONE`.
- **Confirmation before impact:** Destructive actions (deleting sessions/profiles/jobs, discarding git changes, restoring checkpoints, killing processes, resetting credentials) always prompt first. Tool approval cards display the complete command.
- **Optional App Lock:** Off by default under *Settings → Behavior → App lock*. Uses biometric or device PIN, hides notification message text and quick actions while locked, and blocks recents preview (using `FLAG_SECURE` on API 26–32, which also blocks screenshots while enabled).
- Report vulnerabilities privately via [SECURITY.md](SECURITY.md).

---

## Testing, Quality & Development Workflow

Before opening a pull request or committing changes, run the single unified gate:

```bash
./gradlew gate
```

`gate` runs all CI checks except the emulator suite:

1. `ktlintCheck` — ktlint 1.8.0 formatting (120-column limit, ASCII import sorting, trailing commas).
2. `checkColorLiterals` — blocks hardcoded `Color(0x...)` / named colors outside `theme/` and `*Preview.kt`.
3. `checkGermanStrings` — verifies every translatable resource in `values/` also exists in `values-de/`.
4. `testDebugUnitTest` — **484 Kotlin unit test files** (JUnit 5/4, MockK, Turbine, `NoRealApiClientRule`, `GatewayContractTest`, `IncrementalMarkdownParserGoldenTest`).
5. `lintDebug` — Android Lint.
6. `assembleDebug` & `compileDebugAndroidTestKotlin` — compiles both app and instrumented tests.
7. `compileReleaseKotlin` — catches `debugImplementation` leaks into `main/`.
8. `checkPlayPermissions` — fails if `REQUEST_INSTALL_PACKAGES` re-enters the `play` merged manifest.

### Additional Checks & Scripts

```bash
./gradlew ktlintFormat                               # auto-format Kotlin sources
./gradlew testDebugUnitTest --tests '*SomeTest*'     # run targeted unit tests
./gradlew connectedDebugAndroidTest                  # Compose UI & DB tests (emulator/device)
shellcheck scripts/**/*.sh                           # lint server & release shell scripts
scripts/check-fdroid-readiness.sh                    # static F-Droid & Fastlane metadata limits
python3 scripts/check_website.py website             # validate static site links & anchors
scripts/sync-gateway-contract.sh                     # refresh vendored OpenRPC contract
```

### CI/CD Pipelines (`.github/workflows/`)

| Workflow | Purpose |
| :--- | :--- |
| `android.yml` | PR template check, path filter, `ktlint` + color guard, Android Lint, unit tests + Kover coverage, debug APK artifact, release compile + Play permission guard, API 34 ATD emulator tests, and `ci-summary` gate. |
| `release.yml` | Triggered by `v*` SemVer tags on `main`: verifies CI + `CHANGELOG.md`, builds minified signed APK in the tag-gated `release` environment, verifies `.github/release-cert.sha256`, attaches `SHA256SUMS` + build provenance attestation. |
| `codeql.yml` | CodeQL static security analysis. |
| `contract-drift.yml` | Scheduled drift check against `NousResearch/hermes-agent`'s OpenRPC contract. |
| `pr-template.yml` | Auto-labeling and PR description assistance. |
| `website.yml` | Publishes `website/` to GitHub Pages at `https://iris.wutz.io`. |

See [CONTRIBUTING.md](CONTRIBUTING.md), [AGENTS.md](AGENTS.md), and [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for contributor conventions.

---

## Optional Hermes TUI Skin & Website

- **Hermes Terminal UI skin ([`integrations/hermes-tui/`](integrations/hermes-tui/README.md)):** Generated from `docs/brand/iris-logo-master.svg` by `scripts/brand/generate_tui_art.py`, bringing the winged rainbow emblem (kitty block/octant/wedge cell art), 7-band `IRIS` wordmark, and matching code-highlighting palette to the desktop terminal.
- **Website ([`website/`](website/)):** Static English/German site with system-aware light/dark toggle hosted at [iris.wutz.io](https://iris.wutz.io) via GitHub Pages.
- **Brand system ([docs/BRANDING.md](docs/BRANDING.md)):** Master vector emblem, rainbow engraving illustration pipeline (`scripts/brand/process_art.py`), and `Cinzel` display typography notes.

---

## Project Status, Known Limitations & License

**Current release:** `v0.3.0` (`versionCode 300`, tagged 2026-12-31) — the first release under the **Iris** name, shipping the neutral/rainbow redesign, `@` context completion, custom OpenAI-compatible endpoints, cross-profile history, Kanban triage decomposition & notifications, git review, checkpoint rollback, connector account aliases, Keystore DataStore encryption migration, and a major code-review hardening pass. See [CHANGELOG.md](CHANGELOG.md) for full release notes.

### Known Limitations & Open Verification

- **Hermes server version differences:**
  - `rollback.restore` overwrites user edits on Hermes versions up to `0.22.0`; newer versions preserve user edits but delete agent-created files.
  - On **Hermes 1.0**, the legacy RPC methods for compress, branch, and usage are rejected (tracked in [#222](https://github.com/itmitalles-software/iris/issues/222)).
  - Features depending on newer server routes (`@` completion, custom endpoints, git review, checkpoints, connector aliases, cross-profile history, Kanban decomposition) automatically hide or fail gracefully on older servers.
- **Physical-device checks still open:** Most v0.3.0 flows were verified on API 37 emulators and against isolated `hermes serve` instances (v0.21.6 and 1.0.8). End-to-end spoken **voice conversation** on a real phone microphone ([#4](https://github.com/itmitalles-software/iris/issues/4)), Doze/battery behavior for the foreground service ([#29](https://github.com/itmitalles-software/iris/issues/29)), and cross-host `fdroid build` + `diffoscope` verification ([#34](https://github.com/itmitalles-software/iris/issues/34)) remain open.
- **Tracked UI bug:** An unsent draft for an empty new chat can occasionally disappear after certain app restarts ([#224](https://github.com/itmitalles-software/iris/issues/224)).
- **Partial legacy locales:** Arabic, Chinese, Italian, Korean, and Spanish remain at ~1,631–1,644 keys from Hermes Mobile and are unmaintained; newer strings fall back to English.

### License & Attribution

- **Code:** Licensed under the **Apache License 2.0** — see [LICENSE](LICENSE) and [NOTICE](NOTICE).
  - Copyright 2026 M57 (Hy4ri) and contributors ([Hermes Mobile](https://github.com/Hy4ri/hermes-mobile)).
  - Iris modifications, brand assets, and artwork copyright 2026 [wutz.io](https://wutz.io).
- **Typeface:** Bundled **Cinzel** typeface copyright 2020 The Cinzel Project Authors, licensed under the **SIL Open Font License 1.1** ([docs/licenses/Cinzel-OFL.txt](docs/licenses/Cinzel-OFL.txt)).
- **Trademarks:** "Hermes Agent" is used solely as a factual compatibility reference. Iris is an independent client and is not affiliated with, endorsed by, or sponsored by Nous Research or the Hermes Mobile project.
