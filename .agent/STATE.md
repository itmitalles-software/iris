# Iris (formerly Apollo) — verified state

_Last updated: 2027-01-01 (v0.3.2 released from b80b19b5; PRs #236-#240 merged onto main @ 4c685a32; #31, #32, #60 closed; 10 open issues; no new release tag; handover #180)_

Owner decisions are in `DECISIONS.md`; open work is in GitHub Issues
(#4 real-phone check, #28 credential recovery after a device transfer, and
the deferred improvement items #29-#41).

**Where to continue:** the handover issue #180 (state, next steps in order, open owner
decisions, working notes). Its checklists are #177 (device verification of the 2026-12-21
features), #178 (landing the held-back PRs #150, #158, #161) and #179 (unit tests that reach
the real `ApiClient`).

## Repository

- GitHub: `itmitalles-software/iris` (public again since 2026-11-17; it was
  private after the move from `wutz-io/apollo-hermes-android`, which broke the
  unauthenticated update check). The old URL redirects, also for the API.
  Branch `main`. Rulesets: no force-push or deletion on main (direct pushes
  allowed), `v*` tags admin-only. Merge when CI Summary is green.
- Renamed Apollo → Iris (decision in `DECISIONS.md`): application ID and
  package stay `io.wutz.apollo`; persisted keys, intent extras, keystore alias
  and `CN=Apollo` signer keep their names. Release assets are `iris-<tag>.apk`
  from the first Iris release on; the update checker accepts any `.apk`.
- Started as a fork of `Hy4ri/hermes-mobile` `dev` at `689a2d30`; independent
  since 2026-10-13 (see `ORIGIN.md`). No `upstream` remote; `gh repo
  set-default` points at `itmitalles-software/iris`.
- Package / application ID `io.wutz.apollo` (debug `io.wutz.apollo.dev`).
- History was rewritten on 2026-10-13 (commits from 89b129b2 on no longer
  contain the tailnet host name); the old refs are in the owner's local bundle
  `~/local-archive/apollo-hermes-android-before-history-rewrite-20261013.bundle`.
  GitHub may still serve old commits by SHA until support purges them.
- Branch `pr-assets-13` only holds a PR screenshot, not app code.
- PR evidence (Robolectric renders) lives on orphan branches `pr-assets-*`, for example
  `pr-assets-features`, and is linked from PR bodies by commit-pinned URLs. Do not rewrite or
  delete these branches without checking which PR bodies link them. An early set of renders on
  `pr-assets-features` is an open owner decision (#180).

## Releases

- Latest: v0.3.2 (versionCode 302), released 2027-01-01 from `b80b19b5`: the draft fix (#224) and the
  Hermes 1.0 compatibility (#222). Checksum, signer and attestation verified; the upgrade from the
  published v0.3.1 keeps the sign-in and the sessions, and an unsent draft is back on 3 of 3 starts
  (emulator, API 37, Hermes 0.21.6). Not tested on a phone.
- v0.3.1 (versionCode 301), released 2026-12-31 from `70ffe584`: only the start screen fix
  (#228). Checksum, signer and attestation verified; the upgrade from the published v0.3.0 keeps the
  sign-in and the sessions on an emulator (API 37). Not tested on a phone.
- v0.3.0 (versionCode 300), released 2026-12-31 from `d63cdf3e`. Checksum, signer and
  attestation verified on the published APK; the upgrade from the published v0.2.0 works on an
  emulator (API 37). Not tested on a phone.
- The `release tags` ruleset needs the repository-admin bypass, otherwise nobody can push a `v*`
  tag. It was lost on 2026-10-17 and restored on 2026-12-31.
- Before that: v0.2.0 (versionCode 200), released 2026-10-14 from the improvement
  round (see below). v0.1.6 (versionCode 106) was the full code review
  (v0.1.5 = security hotfix S1-S3, PR #21; PRs #22-#27 the rest).
- Release APKs are signed with the owner's offline release key; signer SHA-256
  `f6ff6e51356e8aa37eb23a518dee62691fad0a1eebb9c68298a0d0bc9880fb3e`
  (`CN=Apollo, O=wutz.io, C=DE`), verified on the downloaded v0.1.4 and v0.1.6
  assets.
- Release pitfall: a v0.1.5 release run failed because Maven Central briefly
  404'd `compose-group-mapping:2.4.21`; rerunning the failed job worked.

## Toolchain and gate

- Local toolchain: Temurin 21 (`~/.cache/codex-toolchains/temurin21`),
  SDK `~/Android/Sdk` (platform 37, build-tools 37), ktlint 1.8.0 in
  `~/.cache/codex-toolchains/ktlint-1.8.0`. `nix develop` provides the same.
- Local gate: `./gradlew gate` (includes `compileDebugAndroidTestKotlin`; CI
  once caught an androidTest compile break that the old hand-written gate
  missed, #27).
- Last combined gate (2026-10-14, before merging #22-#27): 3,701 unit tests
  green, Lint 0 errors. GitHub CI on main green, including instrumented tests
  (API 34 ATD). CodeQL default setup is disabled so `codeql.yml` runs.
- Last full local gate (2026-12-21, on `86467a32`): ktlint, colour and German-string checks,
  lint, release and androidTest compile, 407 test classes, 4,165 unit tests, 0 failures; main CI
  green on `80e39e05`.
- CI job limits: Android Lint 20 minutes (it takes 6 to 10; a 10-minute limit cancelled a run and
  failed CI Summary, #176), unit tests 25, release build and instrumented tests 20.
  `Dispatchers.Main is used concurrently with setting it` in an unrelated test means some test
  reached the real `ApiClient` (`docs/ARCHITECTURE.md`, "Testing Conventions"; #179).
- Known load-sensitive tests (pass alone, failed once under heavy load):
  `HermesWsClientTest.testOpenRequestsReplayUsesTheLiveServerRequestDispatcher`
  and the `ChatViewModelSendTest` case `sendMessage while session create is in
  flight…`.

## Verified against a live Hermes

- Hermes Agent v0.21.6, `hermes serve` with `HERMES_DASHBOARD_PUBLIC_URL` and
  basic auth. Emulator `apollo_api37` (API 37, port 5580) via `adb reverse`,
  and the signed release build against the owner's server through Tailscale
  Serve (the owner's host runs an equivalent `hermes-serve` user service on
  127.0.0.1:9119, published tailnet-only).
- Verified: basic-auth login, streaming chat, tool calls, session list and
  search, share sheet → upload → agent reads the file, German UI, light/dark,
  tablet layout (2560×1600), splash/landing/About, sudo prompt, completion
  notification and inline reply, background prompt notifications (#3),
  ViewModel messages EN/DE (#10), and the 2026-10-14 review fixes (S1 cookie
  probe, S7 forged intent, notification taps, rotation/locale, dialogs EN/DE
  dark/light, voice panel).
- Voice protocol verified against a real server from the JVM.
- Not verified on a device: the spoken voice loop (#4; the emulator's
  PulseAudio input fails on this PipeWire host), P1 transfer, P2 offline reply,
  N6 on API 37, N14 Keystore migration, background connection under Doze (#4).
- 401 pitfall: the password gate is active only for a non-loopback
  `public_url`; otherwise `/api/*` wants the session token. The recipe below
  therefore uses `http://10.0.2.2:19120`.

## Conventions added by the 2026-10-14 fixes

Kanban VMs `attachScreen/detachScreen` from a DisposableEffect (VMs stay
Activity-scoped); back stack via `rememberNavBackStack`; non-GET requests are
never replayed (`NonReplayableFailureInterceptor` + `safeApiCall`);
notification taps go through the non-exported alias `.NotificationEntryAlias`;
session cookies only for the active server (`CookieManager.isActiveServerUrl`),
GitHub calls through the cookie-less `OkHttpProvider.external`. Testing
conventions are in `docs/ARCHITECTURE.md`.

## 2026-10-14: improvement round (v0.2.0)

- Six read-only audits (UX/a11y, performance, code health, build/CI, docs,
  features vs. the Hermes API) produced 116 proposals; reports and the owner's
  decision page are in `~/reviews/apollo-improvements-2026-10-14/` (local).
  The owner confirmed all recommendations; deferred items are issues #29-#41.
- Wave 1 = PRs #42-#48, wave 2 = PR #54 (one merge commit per area).
- Release workflow: verify (SemVer tag on main, green tests and builds, CHANGELOG
  section) -> build (environment `release`, the only job with the signing
  secrets) -> publish (SHA256SUMS, provenance). The signer is pinned in
  `.github/release-cert.sha256`; release notes come from CHANGELOG.md via
  `scripts/release-notes.sh`. A tag must point at a main commit with a CI run on
  main in which the test and build jobs really succeeded, not only the CI Summary
  (since 2026-12-25; pushes to main always run them). Older main commits are often
  cancelled by concurrency and need a re-run first.
- Signing secrets live in the `release` environment (tag policy `v*`); the
  repository-level copies are deleted once a release built from the
  environment succeeded.
- Gate on the merged state: 3,892 unit tests green; the unsigned Play APK is
  12.77 MB (no x86, R8 without blanket keeps, app locales only).
- Emulator-verified (API 37, R8 build, isolated gated hermes serve): login via
  a LAN URL with the Android 17 local-network prompt, chat streaming,
  reactions, drafts per chat, History share/Direct Share/archive undo,
  approval from the notification (with "Stay connected in background"), app
  lock with a PIN, launcher shortcuts (the non-exported alias rejects adb).
- Not device-verified: voice shortcut, Quick Settings tile, JSON
  export/import round trip, memory edit/forget, cron runs, Hermes v0.22.0
  paths, TalkBack walkthrough, large fonts.
- Local builds of several agents in parallel: use an isolated
  GRADLE_USER_HOME and `-Pkotlin.compiler.execution.strategy=in-process`
  (the shared Kotlin daemon runs out of memory); never `./gradlew --stop`.
- Instrumented tests: `-Pandroid.testInstrumentationRunnerArguments.class=`
  takes one class per run here (a comma list ran only the first).

## Refactoring boundary (#31 / #65)

- The first phase-2 slice extracts `ChatSessionContext`: generation, runtime
  identity, event/request applicability and exact send ownership. The stored
  ID and server/profile scope keep their existing owners; lifecycle cleanup
  order, public ViewModel API and gateway protocol are unchanged.
- `ChatHistoryPager` owns the server paging protocol, raw cursor and sync
  overlap detection. Room paging, history jobs, send-pipeline orchestration
  and per-method RPC-result routing remain in `ChatViewModel` (#31, #65).

## Scheduled-job editor (#65)

- `CronJobEditorState` now owns pure form transitions, loaded-job mapping and
  create/update/monitor request construction. `CronJobsViewModel` retains all
  I/O, cancellation, stale-response guards and create/monitor-update/rollback
  ordering; its public API and the screen are unchanged.
- Seven characterization tests pin request normalization, explicit nulls,
  schedule formats, requested job identity and monitor whitespace. All 36
  `CronJobsViewModelTest` cases passed before and after the extraction.
- Full local `gate --offline`: 3,909 unit tests passed, none skipped; Lint
  reported no errors. Debug APK, release Kotlin and instrumentation tests built.
- This is one bounded slice of the full refactoring pass (#65), which remains
  open. No live-server or device check was performed for this slice.

## Website

- Live at https://iris.wutz.io since 2026-11-17 (GitHub Pages, workflow build,
  HTTPS enforced, Let's Encrypt certificate approved). `website.yml` deploys on
  pushes to `website/**` on main.
- Pitfall: the first certificate request hung for over an hour; clearing the
  custom domain (`cname=null`) and setting it again issued it within minutes.

## Brand assets

- The head-and-rainbow logo uses `docs/brand/iris-logo-master.svg` as its
  canonical source. `scripts/brand/generate_brand_assets.py` (FontTools and
  CairoSVG) generates SVG brand documents and PNGs for Android, the website,
  store listings and the Apple touch icon. The finely drawn head is monochrome;
  seven tapered, shaded ribbon bands run from inner red to outer violet. Android
  resource names stay unchanged; detailed artwork uses drawable-nodpi PNGs.
  Provenance and the native output are in `docs/brand/logo-provenance.md` and
  `docs/brand/source/`. `scripts/brand/process_art.py <codex-out>` derives the
  transparent WebPs for app and website from native Codex outputs.
- Hermes TUI skin (2026-12-20): `scripts/brand/generate_tui_art.py` (numpy,
  Pillow and CairoSVG) generates `integrations/hermes-tui/iris.yaml` from the
  same master SVG: solid near-white head, rainbow fitted to the block, octant
  and wedge characters that kitty draws (`scripts/brand/kitty_cells.json`, made
  by `dump_kitty_cells.py` for an 8 × 20 cell), 15 × 2 wordmark, one palette for
  rainbow, interface and code highlighting. The owner's Hermes runs it from
  `~/.hermes/skins/iris.yaml` (the owner chose this default palette on
  2026-12-21; `--palette soft|logo|code` still generates the others) with the
  uncommitted TUI changes saved as
  `integrations/hermes-tui/hermes-agent-tui.patch`; a Hermes update that resets
  its checkout needs that patch applied again (`integrations/hermes-tui/README.md`).
  The earlier skins and patch are in `~/.hermes/backups/iris-tui-20261220/`.
- Iris art batch (2026-11-17): spec and prompt in `docs/brand/art/`,
  provenance in `docs/brand/art/iris-art-provenance.md`, native outputs in
  `~/reviews-local/iris-art-2026-11-17/codex-out/` (local only; the `.jpg`
  files there are Antigravity alternatives for 02/06/08). The 2026-10-13
  Apollo batch lived in `~/reviews/`, which is on the encrypted Data disk.
- Local toolchain without the Data disk: SDK `~/.cache/codex-toolchains/android-sdk`
  (platform 37.0, build-tools 37, emulator, AVD `iris_api37` in
  `~/.cache/codex-toolchains/avd`), JDK 25 for Gradle (foojay provisions 21).

## How to test against a live Hermes

- Pitfall (2026-11-17): `scripts/server/setup-hermes-for-iris.sh` defaults to
  the service name `hermes-serve`, which is the owner's live unit on this host.
  Test it only with `--service-name <scratch-name>` (an `--uninstall` without it
  removed the live unit once; it was restored from agent-config).

The owner's server uses smart approvals (a guardian model approves), so the
approval card never shows there. For approvals, voice and anything that must
not touch the owner's setup, run an isolated instance (verified 2026-10-14):

```bash
H=<scratch>/hermes-test; mkdir -p $H      # own HERMES_HOME; installs its own venv on first start
cat > $H/config.yaml <<'YAML'
_config_version: 50
model: {provider: ollama, base_url: http://127.0.0.1:11434/v1, default: hermes-qwen3-vl:8b-instruct, context_length: 64000}
approvals: {mode: manual}
YAML
# Non-loopback public URL activates the password gate; 10.0.2.2 is the host as seen by the emulator.
HERMES_HOME=$H HERMES_DASHBOARD_PUBLIC_URL=http://10.0.2.2:19120 \
HERMES_DASHBOARD_BASIC_AUTH_USERNAME=apollo-test HERMES_DASHBOARD_BASIC_AUTH_PASSWORD=<random> \
HERMES_DASHBOARD_BASIC_AUTH_SECRET=<random> hermes serve --host 127.0.0.1 --port 19120 --skip-build
adb -s emulator-5580 reverse tcp:19120 tcp:19120   # app URL: http://127.0.0.1:19120/
```

- Ollama model `hermes-qwen3-vl:8b-instruct` has the 64k context Hermes needs
  (`MINIMUM_CONTEXT_LENGTH`). Approval probe: ask it to `rm -r` a missing
  `/tmp` path; prefix `sleep 8` to get the request while the app is in the background.
- Voice: Edge TTS answered 403 on 2026-10-14. Local providers without touching
  the Hermes install: a scratch venv with `piper-tts` and `faster-whisper`
  (decode via ffmpeg; its bundled PyAV is incompatible), wired as
  `tts.providers.<name>` / `stt.providers.<name>` with `type: command`.
- The emulator's PulseAudio input fails on this PipeWire host ("Failed to
  initialize PA context"), so the spoken loop needs a real phone (#4).

## Daily-use round, 2026-12-24

- Unsent prompts: rows of a chat the gateway never stored move to `UNSENT_NEW_CHAT_ID` in
  `ChatSendStore`; the next created chat adopts them. Current Hermes materializes a minted
  chat on resume, so after a drop the row usually stays in its own chat as "delivery unknown".
- `ChatNotificationService` must not stop before `PendingAnnouncements` are posted: the
  disconnect status can arrive milliseconds after the reply.
- Screens that clear state per server/profile use `clearOnScopeChange` (`ui/common/ScopeOwnedState.kt`),
  not a bare `LaunchedEffect(dataScope)`, which also runs after rotation.
- Verified on an API 37 emulator against an isolated Hermes with a stubbed model, not on a
  physical phone. Unit tests only: config YAML error state, kanban drafts, SOUL.md editor.

## Full code review, 2026-12-25

- Reviewed at 80c25e94; all 60 findings fixed in #201 (security, 10), #202 (data loss and
  unwanted actions, 12), #203 (broken features, 22) and #204 (display and handling, 16).
  Entries are under `## Unreleased`; follow-ups and unverified parts are in #205.
- Group chats: edit the shared document only through `GroupChatSyncDocument` (raw JSON, so
  unknown fields, member objects and other rooms survive). Writes send the expected revision
  and retry a bounded number of times; never take over another device's lease.
- Shares and shortcuts reach the UI through `LaunchIntentDelivery`, once per intent and
  independent of activity recreation.
- Sent files are opened through the FileProvider; only `chat-send/` is exposed.
- Events that carry a session id are filtered by the open session before they touch chat state.
- Auxiliary model slots come from the server's task list, not from a fixed list in the app.
- Inline math: a dollar after a digit, or an amount followed by sentence words, is a price
  (`splitInlineMath`, `InlineMathTest`).
- A full local `gate` needs `-Pkotlin.daemon.jvmargs=-Xmx5g` when the host is busy; the
  default daemon heap ran out of memory once.
- Verified on an API 37 emulator against an isolated Hermes with a stubbed model: empty login
  fields after logout, duplicate shell hooks, code indentation next to a file, auxiliary
  tasks, prices, image viewer in the light theme, keyboard and newest message, editable
  server address. Not on a physical phone; billing and group chats with a desktop only in tests.

## Architecture, security, follow-ups and F-Droid check, 2026-12-26

Per the owner's confirmed review decisions (`~/reviews/iris-arch-security-refactor-20261226/`
and `~/reviews/iris-merge-prs-20261226/`):

- **Merged into `main` (head `96d19c9a`, all with green CI Summary + CodeQL before merge):**
  - **PR #218** (`02c548cf`, part of `#30`, `#28`): replaces deprecated `EncryptedSharedPreferences`
    with Android Keystore AES-256-GCM + DataStore (`LegacyEncryptedPrefsReader.kt` is the sole
    `app/src/main/` importer of `androidx.security.crypto.*`), adds read-back-verified one-time
    migration, raw-key SQLCipher `PRAGMA rekey` migration, and hardened `CredentialRecovery`.
    `app/schemas/` untouched. Verified: `worker` `./gradlew gate` 449/4,507, `apollo_api37` 14/14,
    GitHub Actions **13/13 green**.
  - **PR #219** (`678fc454`, part of `#29`, `#205`, `#60`, `#179`): lighter background idle
    keepalive + 300 s backoff cap, multi-provider password re-login, `NoRealApiClientRule` guard +
    expanded `ApiClient`/draft tests, standardized RPC callers across 4 chat delegates. Verified:
    `worker` `./gradlew gate` 447/4,506, `apollo_api37` `ChatScreenTest` 2/2 (smoke screenshot on
    `pr-assets-219-keepalive-tests` @ `90055dd6`), GitHub Actions **13/13 green**.
  - **PR #220** (`595d1c53`, part of `#205`, `#60`): `SessionsViewModel` refreshes loaded pages
    (up to 10) on `sessions.changed` so deleted page 2+ rows drop even if `total` stays equal or
    grows; `ChatCompressionDelegate`/`ChatViewModel` reloads history/usage/sessions when
    `status.update(kind="compacted")` finishes a `pending` `/compress`; removes both
    `Thread.sleep(5)` loops in `ChatViewModelReconnectTest`. Verified: `worker` `./gradlew gate`
    446/4,500, `apollo_api37` 18/18 (`ChatScreenTest` 2/2, `SessionsScreenTest` 16/16; smoke
    screenshot on `pr-assets-review-followups-205` @ `a99a57d4`), GitHub Actions **13/13 green**.
  - **PR #221** (`96d19c9a`, part of `#34`): records verified byte-for-byte identical local double
    clean unsigned `assemblePlay` build of `6fb152b3` (`0.3.0`/`300`, `13,538,552` bytes, SHA-256
    `1eaaecf3fbc28d494bcb3019f6866278f0aaa9f45e25ce60135f1c56fca3efee`, 177 identical ZIP entries)
    in `docs/FDROID.md`. GitHub Actions **5/5 green** (docs-only, 6 code jobs skipped).
- **GitHub hygiene:** created missing `dependencies` label (referenced by `.github/dependabot.yml`
  and PR `#116`).
- **Refactor branches merged into `main` on 2027-01-01 (head `84dd84f4`, both with green CI Summary + CodeQL; local backup tags `backup/refactor-*-20270101` kept):**
  - **PR #236** (`3e085bb3`, part of `#65`): steps 4a (`UiText` → `util/UiText.kt`), 4c (`data → ui` and
    `util → ui` cleared to 0 imports, `app/schemas/` untouched), 7 (`MutableStateFlow.clearToast`/`showToast`,
    26 standard `clearToast()` bodies folded incl. `GitReviewViewModel`), 9 (`BotFormFields`,
    `ChatStatusOverlay`), 10 partial (`ProfilesScreen`, `KanbanCreateTaskDialog`, `ComposerToolbar`;
    `ChatScreen.kt` untouched), and 12 (`ServerStoreSerializer` on `SharedJson.ignoreUnknownKeys`).
    Verified: local `assembleDebug` + `apollo_api37` cold-launch smoke check (screenshot on
    `pr-assets-236-refactor-65` @ `ca5047b2`), GitHub Actions **13/13 green**.
  - **PR #237** (`84dd84f4`, part of `#31`, `#32`, `#60`): `#32` stage 3b (`ConnectionRpcCaller`,
    `ConnectionRpcSender`, injectable `TimeoutHermesRpcCaller`, remaining UI callers wired, `0`
    `mockkObject(HermesWsClient)` remaining across `app/src/test/`; PR #219/#220/#223/#232 delegate
    designs preserved, `contextUsageDelegate` and `branchWithoutBranchWhole` wired quiet), `#31` phase 2
    (`ChatSendPipeline` + `ChatHistoryCoordinator`, `ChatViewModel.kt` 6,596 → 4,143 lines), and `#60`
    (`ChatViewModelSendTest` split into 4 files / 92 tests). All PR #150/#158/#231/#232 behavior and tests
    preserved. Verified: GitHub Actions **13/13 green**; live emulator check on `apollo_api37` (API 37,
    isolated Hermes v0.21.6 with OpenAI-compatible stub model; screenshots on
    `pr-assets-ws-stage3b-chat-phase2` @ `d5e437fc`): dashboard sign-in, 3 sends + replies (`Accepted by
    server`), `/compress` (no crash/spinner/banner; 0.21.6 reported no reduction for 6 short messages),
    `/branch refactor-check` (`Session branched`, 3 turns preserved, no error banner), unsent new-chat
    draft back on **2/2** force-stop/relaunch cycles, empty crash log. Not tested: physical phone, live
    Hermes 1.0 server (Hermes 1.0 fallback paths covered by unit tests).
- **Follow-up hygiene & `#205` verification merged into `main` on 2027-01-01 (head `4c685a32`, no new version/tag cut):**
  - **Issue `#31` closed** (`ChatViewModel.handleRpcResult` verified already split into a compact per-method dispatcher alongside `ChatSessionContext`, `ChatHistoryPager`, `ChatSendPipeline`, and `ChatHistoryCoordinator`).
  - **PR #239** (`da1d98af`, **closed `#60`**): verified `NetworkMonitorTest` passes standalone and eliminated remaining `Thread.sleep` calls in `HermesWsClientTest.kt` and `VoiceSocketSessionTest.kt` (only intentional stalled-driver mock in `MicCaptureTeardownTest.kt` remains). GitHub Actions **13/13 green**.
  - **PR #240** (`4c685a32`, part of `#205`): fixed two Arabic RTL UI bugs caught on `apollo_api37` (`ComposerToolbar.kt` LTR model scroll/viewport clip, `ContextUsageChip.kt` `TextDirection.Content` bidi order; before/after + narrow screenshots on `pr-assets-205-verification` @ `739c2fd8`) and added/extended targeted `androidTest` coverage. Verified: **9/9 instrumented classes (46/46 tests)** passed on `apollo_api37` (incl. `ComposerInteractionTest`, `ContextUsageComponentsTest`, `ModelPillNarrowWidthTest`, `MediaViewerDeviceTest`, `CodeBlockDirectionTest`, `VoiceNoteGestureTest`, `AudioTrack22kHzDeviceTest`, `NotificationReplyUncertainDeviceTest`, `SentFileProviderDeviceTest`), live `apollo_api37` vs isolated Hermes v0.21.6 (320 dp narrow phone, Arabic RTL code block + composer + context meter, Skills screen, System backup Create → Download → Pick → Confirm → Restore — minor picker display quirk: showed document ID `msf:25` instead of filename), zero crashes, GitHub Actions **13/13 green**.
- **Unchanged holds / unverified gates** (#31, #32, #56, #60, #178 and #197 are done; 10 open issues remain: `#4`, `#29`, `#30`, `#34`, `#57`, `#65`, `#177`, `#180`, `#193`, `#205`): `#116` (Kotlin 2.5.0 / CodeQL `v4.39.7`), `#34` (cross-host `fdroid build` +
  `diffoscope`, signature decision, external `fdroiddata` MR), and physical-phone / live-server
  checks (`#177`, `#193`, `#57`, `#4`, `#29` Doze/battery, `#30` in-place upgrade from a previously
  installed APK, `#205` group chats desktop lease/running desktop, EN/DE-only strings, real Nous
  billing cancel/resume, unacked push notification reply, external-app intent, live hub skill uninstall).

## Live check of the held-back PRs, 2026-12-26

- **#150, #158 and #161** were merged on 2026-12-31. They were exercised in the app on an emulator (API 37)
  against an isolated Hermes 1.0.8; CI is green on fb3bd0ba, d4f367c6 and 9666b02a. What was and was
  not checked is in the last comment of #178.
- **PR #223** (`fb6631e8`): a cancelled opening of the draft store no longer switches drafts off, and
  context polls no longer raise the error banner on Hermes 1.0. The in-place upgrade from v0.2.0 to
  an R8 build works on the emulator; the open rest is in #30.
- **Hermes compatibility:** `rollback.restore` overwrites the user's own edits up to Hermes 0.22.0;
  newer versions keep them but delete files the agent created. Hermes 0.22.7 and newer reject the old
  methods for compress, branch and usage; Iris asks with the old method first and falls back to
  `session.mutate` and `session.stats` (#222, PR #232). Checked on an emulator against isolated Hermes
  1.0.8 and 0.21.6; a sudo prompt, Hermes 1.1 and a phone were not checked. With a branch title that is
  already in use, 1.0.8 answers "internal error".
- **A fallback after an "unknown method" answer** must keep that answer away from the shared error
  banner: `ChatWsEventReducer` shows every `RpcError` before the view model handles it, and the banner
  outlives a session switch. Use a quiet caller, or stop the event as `isUnknownBranchWhole` does.
