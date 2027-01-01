# Refactoring inventory and plan

Step 1 of [#65](https://github.com/itmitalles-software/iris/issues/65): what the code base looks like today, measured, and the
small steps that follow from it. Behavior stays unchanged; every step is one PR with CI green. This is a snapshot of
`origin/main` at `c7050710` (2026-12-21). Re-measure before acting on a number, and update the status of the plan when a
step lands. Sections 3, 4 and 8 describe the state before steps 1-3 and 11; each plan step below carries its status.

How to read it: counts come from `wc`, `grep`, `find` and small scripts over `app/src`. Function lengths and clone detection are
heuristics (indentation and brace matching, 8-line windows). Unreferenced-code findings are grep-based, not compiler-based, so
every deletion must still pass `./gradlew gate`.

## 1. Package and layer map

Lines per package tree (`find <dir> -name '*.kt' | xargs cat | wc -l`):

| Package | Lines | Files | Purpose |
|---|---:|---:|---|
| root (`io.wutz.apollo`) | 1,661 | 8 | Activity, Application, Navigation3 wiring (`Navigation`, `NavigationController`, `NavigationKeys`, `ScreenRegistry`) |
| `ui/` (all) | 110,122 | 392 | Compose screens + ViewModels, 30 feature packages + `common` |
| `ui/chat` | 46,407 | 187 | Chat screen, `ChatViewModel` + ~25 delegates, markdown, tool rendering, fullbleed list, voice mode (incl. subpackages) |
| `ui/kanban` | 8,123 | 19 | Kanban board + task screens/VMs |
| `ui/sessions` | 5,844 | 23 | Session list, search, transfer |
| `ui/bots` | 5,164 | 13 | Bots and group chat |
| `ui/settings` | 4,461 | 18 | Settings pages + app-update VM |
| `ui/common` | 4,008 | 26 | Shared scaffold, dialogs, state views, `UiText`, `ViewModelExt` helpers |
| `data/` (all) | 22,997 | 189 | Everything below the UI |
| `data/ws` (+`contract`) | 7,563 | 50 | `HermesWsClient`, transport, event parser, typed RPC contract, WS repositories |
| `data/model` | 5,403 | 76 | REST/WS DTOs |
| `data/remote` | 5,209 | 33 | Retrofit/OkHttp, cookies, TLS, `ApiClient`, `NetworkResult` |
| `data/local` | 2,183 | 13 | `AuthManager`, Room, cache stores |
| `data/repository` `config` `session` `update` `voice` | 750 / 471 / 170 / 700 / 548 | 3/6/2/4/2 | Kanban/voice repos, server store, active-session holder, update check, voice sockets |
| `notification` | 2,606 | 11 | Notification service, reply tracking, turn correlation |
| `theme` (+`presets`) | 2,172 | 19 | 8 presets, palette template, tokens |
| `applock` `assistant` `share` `shortcuts` `util` | 424 / 121 / 216 / 330 / 602 | 4/4/2/3/6 | App lock, assistant role, share target, shortcuts, helpers |

Dependency direction (script a small script: counts `^import io.wutz.apollo.<pkg>` per source/target package, own package
excluded; `R`/`BuildConfig` excluded below where noted).
Intended order is `ui → data`, `ui → theme/util`, `notification → data`. Measured:

| Edge | Imports / files | Verdict |
|---|---|---|
| `ui → data` | 924 / 202 | expected |
| `ui → theme` / `util` / `notification` | 151/100, 23/22, 12/8 | expected |
| `notification → data` | 29 / 8 | expected |
| `data → theme` / `util` | 6/3, 2/2 | tolerated: `ThemePreference`/`ThemePreset` in `data/config` + `AuthManager`, `ConnectorUrlValidator` in two `data/model` files (missing from the first version of this table; re-measured 2026-12-21) |
| `root → ui` / `data` | 53/4, 15/4 | expected (wiring) |
| **`data → ui`** | **0** (was 9 / 5, originally 13 / 8; steps 4a/4b/4c) | **cleared**: `UiText` moved to `util/UiText.kt`, persistence rules moved to `data/local/ChatMessagePersistenceRules.kt`, and `ChatMessageMapper.kt` moved to `ui/chat/` |
| **`data → notification`** | 1 | `data/remote/ClientCertificates.kt` → `notification.NotificationHelper` |
| **`data → root`** | 7 / 6 | `BuildConfig` (5, fine) + `ExternalActivityLifecycleGuard` (`ClientCertificates.kt`) |
| **`util → ui`** | **0** (was 1; step 4a) | **cleared**: `util/CronExpressionFormatter.kt` → `util/UiText.kt` |
| **`notification → ui`** | 2 / 2 | → `ui.chat` |
| **`applock → ui`** | 1 | → `ui.common` |
| `theme → root` | 1 | `R` only (fine) |

`ui → root` 297 imports are 253× `R`, 5× `BuildConfig`, and 39 real ones: `NavigationController` (15), `ExternalActivityLifecycleGuard` (5),
Nav keys (`SettingsConnection`, `KanbanTaskDetailKey`, … ≈12). Features reach into the root navigation types, not through an interface.

Tangles at sub-package level (a small script):

- **`data.local ↔ data.remote`**: `AuthManager` (local) imports only `CookieManager` from remote since plan step 5 (it also imported `CleartextPolicy`,
  `ServerEndpoint`, `ServerHeaders` before); 7 remote files import `AuthManager` (`ApiClient`, `CookieManager`, `TokenRefreshAuthenticator`, `ProfileScopeInterceptor`,
  `DashboardSessionTokenRefresher`, `GatewayFileClient`, `MediaDataSourceProvider`). After step 5 `data.config → data.remote` is 1 import (`ServerStoreMigration` → `OkHttpProvider`; was 9),
  `data.local → data.remote` 4 (was 7), `data.local → data.config` 12 (was 9) and `data.remote → data.config` 6 (new, the intended direction).
  `ServerEndpoint`/`CleartextPolicy`/`CustomHeaders`/`ScopedServerHeaders`/`ServerHeaders` (value types) now live in `data/config`; only the OkHttp `ServerHeadersInterceptor` stays in `data/remote`.
- **`data.model → data.ws`** (2 files import `toAny`) and `data.remote → data.ws` (`ClientCertificates` → `HermesWsClient`, `PasswordLoginClient` → `WsTicketResponse`) while `data.ws → data.remote` is 20 imports: model/remote ↔ ws cycle.
- **`ui.chat ↔ ui.settings`**: chat → settings 2 (`ChatScreen` → `SettingsViewModel`, `ChatAppUpdateSection` → `AppUpdateViewModel`), settings → chat 1 (`AppearanceSection` → `ui.chat.label`).
- Feature coupling otherwise clean: every feature depends on `ui.common`; cross-feature edges are `bots → chat` (13 imports/4 files), `connectors → chat` (4), `memory → plugins` (2), `profiles/kanban/chat → model` (1 each).
- `ui → data` splits as model 29 features, local 28, remote 27, ws 14: 64 `ui` files import `data.remote`, 43 import `data.ws`, 61 import `data.local` directly (no repository layer for most features; `data/repository` has 3 files).

---

## 2. Largest files and functions

Files (`find ... | xargs wc -l | sort -rn`). Main files >1000: 15; >700: 36; >500: 60. Test files >1000: 13; >700: 24.

| Main file | Lines | | Test file | Lines |
|---|---:|---|---|---:|
| `ui/chat/ChatViewModel.kt` | 6,201 (211 funs) | | `ui/chat/ChatViewModelSendTest.kt` | 3,492 |
| `ui/kanban/KanbanScreen.kt` | 1,722 | | `ui/chat/ChatViewModelHistoryTest.kt` | 2,424 |
| `ui/chat/ChatWsEventReducer.kt` | 1,600 | | `data/ws/HermesWsClientTest.kt` | 2,056 |
| `ui/kanban/KanbanTaskScreen.kt` | 1,547 | | `ui/chat/ChatWsEventReducerTest.kt` | 1,974 |
| `ui/kanban/KanbanViewModel.kt` | 1,485 | | `ui/chat/ChatConnectorsDelegateTest.kt` | 1,403 |
| `ui/sessions/SessionsViewModel.kt` | 1,478 | | `E2eIntegrationTest.kt` | 1,375 |
| `ui/chat/ChatScreen.kt` | 1,296 | | `data/ws/EventParserTest.kt` | 1,368 |
| `ui/bots/group/GroupChatViewModel.kt` | 1,214 | | `ui/sessions/SessionsViewModelTest.kt` | 1,277 |
| `ui/sessions/SessionsScreen.kt` | 1,184 | | `ui/chat/ChatPagingMergeTest.kt` | 1,267 |
| `ui/system/SystemViewModel.kt` | 1,125 | | `ui/chat/ChatViewModelSessionTest.kt` | 1,220 |
| `ui/chat/components/SubagentInspectionSheet.kt` | 1,115 | | androidTest max: `ChatMessagePagingDeviceTest` | 637 |
| `data/remote/HermesApiService.kt` | 1,086 | | | |

`ChatViewModel` alone is 4.4% of main code. ViewModels total 25,460 lines in 38 files; next largest are 1,485/1,478/1,214/1,125.

Functions (heuristic: a small script, brace/indent end-matching, skips abstract interface decls; 3,926 funs found):
>100 lines: 211 (149 are `@Composable`); >200 lines: 64. Top 15 (C = Compose):

| Len | | Location | Name |
|---:|---|---|---|
| 1026 | C | `ui/chat/ChatScreen.kt:197` | `ChatScreen` |
| 915 | C | `ui/profiles/ProfilesScreen.kt:82` | `ProfilesScreen` |
| 619 | C | `ui/chat/components/ComposerToolbar.kt:113` | `ComposerToolbar` |
| 548 | C | `ui/kanban/components/KanbanCreateTaskDialog.kt:70` | `KanbanCreateTaskDialog` |
| 515 | C | `ui/chat/MarkdownText.kt:123` | `MarkdownText` |
| 504 | C | `ui/kanban/KanbanScreen.kt:113` | `KanbanScreen` |
| 489 | C | `ui/chat/fullbleed/FullBleedChatList.kt:96` | `FullBleedChatList` |
| 455 |   | `data/ws/EventParser.kt:67` | `parseParams` |
| 437 | C | `ui/chat/components/MediaViewerDialog.kt:106` | `MediaViewerContent` |
| 415 | C | `ui/bots/BotsScreen.kt:86` | `BotsScreen` |
| 397 |   | `ui/chat/ChatViewModel.kt:2022` | `handleRpcResult` (one `when (method)`) |
| 373 | C | `ui/settings/components/AppearanceSection.kt:180` | `ChatSection` |
| 364 | C | `ui/chat/components/SessionIntegrationsSheet.kt:291` | `SessionIntegrationsContent` |
| 351 | C | `ui/chat/components/ChatMediaLaunchers.kt:58` | `rememberChatMediaLaunchers` |
| 342 |   | `ui/system/components/OperationsSection.kt:55` | `operationsSection` |

Also in `ChatViewModel`: `handleWsEvent` 298 (`:1181`), `dispatchPrompt` 297 (`:3762`), `sendMessage` 232 (`:3359`), `mergeHistoryPage` 189 (`:4785`);
`GroupChatViewModel.executeBotTurn` 247 (`:656`). `ChatViewModel` also holds 20 of the 103 `catch (e: Exception|Throwable)` blocks in main.

---

## 3. Duplication (evidence)

Methods: a small script (hash of 8 consecutive non-trivial normalized lines, clusters appearing in ≥2 files), plus targeted greps.

1. **Compose clones (8-line windows shared)**: `ui/bots/CreateBotDialog.kt` ↔ `EditBotBottomSheet.kt` (60 windows; 254 vs 294 lines);
   `ChatLoadingOverlay.kt` ↔ `ChatResumeErrorOverlay.kt` (13); `ui/common/DetailDialog.kt` ↔ `ui/plugins/components/PluginDetailDialog.kt` (12);
   `ui/chat/components/VaultPromptCards.kt` ↔ `ui/settings/components/VaultSection.kt` (12); `SearchResultCard.kt` ↔ `SessionCard.kt` (11);
   `ui/memory/MemoryScreen.kt:186` ↔ `ui/plugins/MemoryProviderDetailScreen.kt` (6); `AchievementsScreen.kt:429` ↔ `WebhooksScreen.kt` (5).
2. **JSON normalization copied in `data/ws`**: `anyToJsonElement` exists 4× (`BillingRepository.kt:60`, `SubagentRepository.kt:102`, `SessionLiveStatusSource.kt:111`, `VaultRepository.kt:43`) plus `Any?.toJsonElement()` in `JsonRpcModels.kt:47` and `ConnectorParser.toJsonElement` (`:341`).
   The Subagent and SessionLiveStatus copies hash identically over 13 lines; `decode(result: Any?)` exists 3× (`BillingRepository.kt:44`, `SubagentRepository.kt:73`, `VaultRepository.kt:30`).
3. **`Json { … }` builders**: 21 sites (`grep -rn 'Json {'`), e.g. `EncryptedCookieStore.kt:61`, `ServerStore.kt:58`, `ConnectorParser.kt:26`, `SubagentRepository.kt:24`, `SessionLiveStatusSource.kt:34`, `ToolJson.kt:17/325`, `OkHttpProvider.kt:114` (the shared one, `OkHttpProvider.json`, is used by Billing/Vault only).
4. **Request/scope-guard boilerplate in ViewModels**: `runCatching { AuthManager.currentDataScope() }.getOrNull()` 52× in 12 files (SessionsViewModel 14, ConfigViewModel 9, CronJobsViewModel 7, PluginsViewModel 6, `ViewModelExt.kt` 3 …);
   guard `currentScope != requestScope` 17× in 9 files (`SessionsViewModel.kt:526,557,606,1280`, `CronJobsViewModel.kt:124,155,203`, `PluginsViewModel.kt:374`). `ViewModelExt.kt` already has `safeLaunchLoad` (16 uses/7 files), `safeLaunchSwrLoad` (14/14), `safeLaunchAction`, `refreshOnChange` (5/5) — most ViewModels still hand-roll `safeApiCall` + `when (result)`.
5. **safeApiCall + result handling**: `safeApiCall` 328 call sites in 47 files (top: `SystemViewModel` 39, `KanbanRepository` 38, `ProfilesViewModel` 18); `is NetworkResult.Success` 233× in 39 files, `is NetworkResult.Failure` 193×, plus 5 fully qualified `is io.wutz.apollo.data.remote.NetworkResult.Failure` branches (`AuthLoginViewModel.kt:566`, `ChannelsViewModel.kt:403,453,572`, `FilesScreen.kt:536`) and `(result as? NetworkResult.Failure)?.error?.toUiText()` 9× (`BotsViewModel`, `ConfigViewModel`, `ProfilesViewModel`, `SessionsViewModel:1323`, …).
6. **Toast state**: 29 `val toastMessage` in `*UiState`, 27 `override fun clearToast()` (25 with the identical body `copy(toastMessage = null)`), 6 identical `fun showToast(message: UiText)` in `FilesViewModel:418`, `KeysViewModel:364`, `BotsViewModel:338`, `KanbanViewModel:1463`, `KanbanTaskViewModel:718`, `SystemViewModel:858`.
7. **`clearScopeOwnedState()`**: declared 14×, called 14× (`KeysViewModel:77`, `GatewayViewModel:39`, `CronJobsViewModel:53`, `ToolsetsViewModel:44`, `PluginsViewModel:119`, `ProvidersViewModel:92`, `PairingViewModel:50`, …) — same shape (cancel jobs, reset state), no shared interface.
8. **Loading flag pattern**: `isLoading = false` 160× in 38 files; `_uiState.update { it.copy(isLoading = true` 42×/29 files; `errorMessage =` 208×/40 files.
9. **Dialogs**: `AlertDialog(` 80× in 43 files (`KanbanScreen` 9, `ProfilesScreen` 6, `SessionsDialogs` 5) vs the shared `ConfirmDialog` used 18× in 15 files; `OutlinedTextField(` 129×/49 files; `CircularProgressIndicator(` 102×/65.
10. Same-name sibling helpers: `togglePinModel` in 4 files (`ProfilesViewModel:683`, `ChatModelSwitchDelegate:233`, `ChatViewModel:4715`, `ModelViewModel:703`), `loadModelOptions` in 4 (`KanbanViewModel:461`, `KanbanTaskViewModel:196`, `ProfilesViewModel:647`, `ChatModelSwitchDelegate:164`), `formatTimestamp` in 3 (`ChannelsScreen:470`, `AchievementsScreen:755`, `MessageTimestamp.kt:7`) — **not** verified as identical bodies (`formatTokens` ×2 and `SectionHeader` ×2 were checked and are different implementations, so they are not clones).
11. Inline fully-qualified `io.wutz.apollo.…` outside `import`/`package` lines: 133 lines in 60 files (includes some string literals); worst `MoaConfigDialog.kt` 11, `AppShortcuts.kt` 8, `ModelScreen.kt` 7.

---

## 4. Dead code (verified)

Method: a script that lists every `fun/class/object/interface/val/var` in main whose name token occurs exactly once in main (comments stripped) and not in res/manifest, then
`grep -rnw <name> app/src` per candidate. Reflection/serialization: DTO properties in `data/model` (163 `val`s with one hit) are **not** reported (JSON shape);
Retrofit methods are checked. No unreferenced class/object/interface was found (0 hits among declarations).

Already known — **all four are gone on `origin/main`** (`grep -rnw clearAllMessages|pruneOldSessions|getAsync app/src` → no hit; `ChatMessageDao` has no `deleteAll`; `AnalyticsCacheStore` has no `fun clear`).

Verified unreferenced in main, test, androidTest and res (tier A, safe to delete):

- `HermesApiService.getHealth` (`data/remote/HermesApiService.kt:189`): only the declaration; with it `data/model/HealthStatus.kt` has no other user (`grep -rnw HealthStatus` → the file, import `:43`, `getHealth`).
- `ToggleRow` (`ui/common/SharedComponents.kt:143`): only the declaration + KDoc.
- `WsMethods.SESSION_HISTORY`, `SESSION_TITLE`, `SESSION_EVENTS_STATS` (`data/ws/WsMethods.kt:9,16,25`): 3 of 82 consts have no use outside the file; `GatewayContractTest` only checks the remaining consts against the contract via `declaredFields`.
- `AuthManager.KEY_SELECTED_PROFILE_ID`, `KEY_SESSION_COOKIE` (`data/local/AuthManager.kt:55-56`), `KanbanPreferencesStore.MODE_BOARD` (`:31`).
- `ChatMessage.clarifyInfo` (`ui/chat/ChatMessage.kt:66`), `ChatMessage.isPending` (`:156`), `ChatViewModel.parentSessionId` (`:352`), `SystemViewModel.downloadableBackup` (`:75`), `ProfileContext.isProfileScoped` (`data/local/ProfileContext.kt:17`).
- `NavigationController.pendingSessionId` (`NavigationController.kt:61`, one hit) — its sibling `consumePendingSessionId` (`:166`) is only used by tests (5 test hits); verify they are the same leftover.
- `Spacing.xxl` (`theme/Spacing.kt:26`): unused, and the KDoc table in the same file says `xxl = 48 dp` (`:16`) while the value is `36.dp` — doc/code mismatch, decide before deleting.
- `BidiUtils.RLI`, `FSI`, `LRM` (`util/BidiUtils.kt:11,12,14`).
- `buildThemeLightOnly` (`theme/PaletteTemplate.kt:120`): only the declaration and 2 mentions in `theme/THEMES.md` (docs would need an edit).

Used by tests only (tier B; deleting needs test edits, not behavior-neutral for the suite): `KeysViewModel.toggleCategory` (`:167`, `KeysViewModelTest`), `KanbanViewModel.renameBoard` (`:744`, `KanbanMutationTest:447`),
`KanbanApiService.switchBoard` (`:93`, `KanbanScopeTest:243`), `HermesApiService.getLatestDescendant` (`:311`, fake in `ChatViewModelSessionTest:103`),
`ChatTranscriptMerge.mergeIncrementalTranscriptPage` (`:842`, `ChatToolDedupeTest:550`), `NavigationController.consumePendingSessionId`.
Also test-only-accessor style (`*ForTest*` names): see section 5.

---

## 5. TODO / FIXME / HACK / @Suppress

Method: `grep -rn` over `app/src/{main,test,androidTest}`.

- `TODO|FIXME|HACK|XXX`: **0** (main, test, androidTest). `workaround`: 1 KDoc mention (`ui/common/HermesScaffold.kt:80`, issue #619). `@Ignore`: 0. `GlobalScope`: 0. `runBlocking` in main: 0 (314 in tests). `lateinit` main: 4. `!!` in main: 28 in 15 files. `Thread.sleep` in main: 1 (`ui/chat/voice/AndroidVoiceAudio.kt:170`, drain poll).
- `@Suppress`/`@file:Suppress` lines: main 54, test 17, androidTest 2. By kind (all sets): `UNCHECKED_CAST` 48, `DEPRECATION` 22, `OVERRIDE_DEPRECATION` 1, `FunctionName` 1. `@SuppressLint`: 1 (`StartActivityAndCollapseDeprecated`).
  Top main files: `ChatViewModel.kt` 11, `data/ws/EventParser.kt` 9, `ChatApprovalsDelegate.kt` 3; the `UNCHECKED_CAST` blocks are the `Map<String, Any?>` handling of WS results.
- `@Suppress("DEPRECATION")` list (22 = 14 main, 7 test, 2 androidTest minus 1 override):
  main: `data/config/ServerStoreMigration.kt:132`, `data/local/AuthManager.kt:213,216`, `data/remote/EncryptedCookieStore.kt:68,71` (all security-crypto `EncryptedSharedPreferences`/`MasterKey`), `util/LocaleContextWrapper.kt:79`, `ui/chat/SpeechInputHelper.kt:32`, `ui/chat/VoiceNoteRecorder.kt:55`,
  `applock/AppLockPrompt.kt:83,128`, `shortcuts/NewChatTileService.kt:46`, `ui/system/components/OperationsSection.kt:333,381`; `OVERRIDE_DEPRECATION` at `assistant/AssistantSession.kt:37`.
  test: `AuthManagerTest:41,112,139`, `Issue647ProfileUrlTest:47`, `ConnectionAuthIsolationTest:29`, `ServerStoreMigrationTest:36` (all "mocks the deprecated security-crypto API"), `ShareIntentParserTest:29`.
  androidTest: `PendingSendRecoveryTest:207`, `MediaViewerDeviceTest:194`. `@Deprecated` declarations: 0.
  The security-crypto cluster (3 main files + 5 test files + `mockkStatic(MasterKeys/EncryptedSharedPreferences)` 8×) is the only real "deprecated API" debt.
- Production code written for tests: 150 matches of `ForTest|ForTesting|@VisibleForTesting` in main (37 `fun *ForTest*` definitions, 67 `@VisibleForTesting`), concentrated in `data/ws/HermesWsClient.kt` 62, `WsTransport.kt` 37, `ReplayTracker.kt` 9, `AuthManager.kt` 7, `ReplyNotificationTracker.kt` 5, `ConnectionHealth.kt` 5 (see #32, section 7).
- Logging: 117 `Log.[dvie](` calls in main, 0 `println`. `runCatching`: 200. `catch (e: Exception|Throwable)`: 103+; `catch (e: CancellationException)`: 63.
- Lint config: `.editorconfig` + pinned ktlint (`app/build.gradle.kts:313`), no detekt/spotless.

---

## 6. Test landscape

- Unit: 392 files (377 with `@Test`, 374 `*Test.kt`), **3,921** `@Test` annotations; androidTest: 56 files, 253 `@Test`. (`docs/ARCHITECTURE.md` says "about 3,700".)
- Test dependencies: JUnit 4 + JUnit 5 vintage, MockK 1.14.11, Turbine; Robolectric in 2 files; `runBlocking` 314×, `Thread.sleep` 15× (3 files: `data/ws/HermesWsClientTest.kt`, `data/voice/VoiceSocketSessionTest.kt`, `ui/system/SystemViewModelActionPollingTest.kt`) although `docs/ARCHITECTURE.md` says replace sleeps.
- **`Dispatchers.setMain` by hand: 55 files / 56 calls (17,588 lines in those files), `resetMain` in the same 55**; `MainDispatcherRule` (`test/testutil/MainDispatcherRule.kt`) is used only by `ChatViewModelHarness`. Ten largest by-hand files:
  `E2eIntegrationTest` 1,375; `ui/sessions/SessionsViewModelTest` 1,277; `ui/cron/CronJobsViewModelTest` 980; `ui/kanban/KanbanMutationTest` 820; `ui/kanban/KanbanTaskViewModelTest` 660;
  `ui/settings/AppUpdateViewModelTest` 640; `ui/profiles/ProfilesViewModelTest` 600; `ui/bots/group/GroupChatViewModelTest` 584; `ui/bots/BotsViewModelTest` 557; `ui/kanban/KanbanViewModelTest` 523.
  By directory: kanban 6, system 4, authlogin 4, settings 3, mcp 3, plugins/keys/cron/common 2 each.
- `mockkObject(...)`: 197 calls in 76 files. Top targets: `AuthManager` 57(+3 FQN), `ApiClient` 38, `HermesWsClient` 28, `NetworkMonitor` 14, `DashboardSessionTokenRefresher` 13, `ChatNotificationService` 10, `ProfileSwitchCoordinator` 8, `GatewayFileClient` 7, `OkHttpProvider` 6, `ServerTrust` 4.
  `mockkStatic`: 87 in 47 files (`Log` 37, `Uri` 26, `MasterKeys`/`EncryptedSharedPreferences` 8); `unmockkAll` in 89 files. `mockkStatic(Dispatchers)`: 0 real uses (the 7 matches are "do not" comments).
- Test files >1000 lines: 13 (list in section 2; 9 of them are `ui/chat` ViewModel/reducer tests, structured by feature already via `ChatViewModelTestBase` + `ChatViewModelHarness`).
- Main files >300 lines with no test or androidTest file mentioning their basename (heuristic `grep -w`; several are covered through other classes): `ui/kanban/KanbanScreen.kt` 1,722, `KanbanTaskScreen.kt` 1,547, `SessionsScreen.kt` 1,184, `ComposerToolbar.kt` 1,028, `ChatTranscriptMerge.kt` 863 (functions tested by name, 37 hits for `sameLogicalMessage`), `ProfileBuilderView.kt` 774, `AchievementsScreen.kt` 758.
  ViewModels with no test mentioning them: `AnalyticsViewModel` (237), `AchievementsViewModel` (240), `ToolsetsViewModel` (131). `ProfilesScreen` is only referenced by `E2eIntegrationTest`/`NavigationControllerTest`; `ChatScreen` additionally by `androidTest/ui/chat/ChatScreenTest`.

---

## 7. Singletons / `object` state holders (testability, #32)

Method: for each `object X`, count lines mentioning `X` outside its file excluding imports (`calls`), distinct main files, and test files; "state" = `MutableStateFlow|@Volatile|mutableMapOf|…|var ` after the declaration in the file (rough). 156 `object` declarations in main; the stateful/shared ones:

| Object | File:line (file lines) | Main files / call lines | Test files | Notes |
|---|---|---:|---:|---|
| `AuthManager` | `data/local/AuthManager.kt:49` (941) | 82 / 396 | 71 | credentials, profiles, scope flows; `AuthManager.` in 24 of 38 ViewModels and 25 non-VM UI files |
| `ApiClient` | `data/remote/ApiClient.kt:20` (210) | 46 / 253 | 55 | holds `@Volatile retrofit/service/okHttpClient`; `ApiClient.hermesApi` 242× in 42 files; 32 of 38 ViewModels |
| `HermesWsClient` | `data/ws/HermesWsClient.kt:45` (405) | 44 / 124 | 51 | WS singleton; 62 `ForTest/VisibleForTesting` lines in the file, 37 more in `WsTransport.kt` (issue #32, open) |
| `OkHttpProvider` | `data/remote/OkHttpProvider.kt:12` (118) | 35 / 66 | 55 | also owns the shared `json` |
| `RpcMethods` | `data/ws/contract/RpcMethod.kt:36` (628) | 26 / 100 | 40 | immutable registry; `HermesRpcCaller` (`:29`) wraps `HermesWsClient` |
| `WsMethods` | `data/ws/WsMethods.kt:4` (237) | 9 / 131 | 37 | string consts; 41 raw uses in `ChatViewModel`, 69 inside `RpcMethods` |
| `NavigationController` | `NavigationController.kt:33` (205) | 19 / 76 | 2 | 9 state members; 15 `ui` files import it |
| `ActiveSessionHolder` | `data/session/ActiveSessionHolder.kt:18` | 11 / 28 | 18 | |
| `ProfileSwitchCoordinator` | `data/session/ProfileSwitchCoordinator.kt:36` | 8 / 20 | 24 | |
| `NetworkMonitor` | `data/remote/NetworkMonitor.kt:17` | 5 / 8 | 4 | 12 state members |
| `CookieManager` | `data/remote/CookieManager.kt:30` | 5 / 19 | 19 | `setJarForTest` used in 21 test lines |
| `UpdateNoticeManager` | `data/update/UpdateNoticeManager.kt:29` | 5 / 10 | 2 | 9 state members; `resetForTests` |
| `ReplyNotificationTracker` / `TurnCorrelationTracker` | `notification/…:55` / `:…` | 5 / 24, — | 4 | `onReplyNotificationPosted`, `setTargetForTest` |
| `ExternalActivityLifecycleGuard` | root, `:7` (104) | 7 / 20 | 2 | imported by `data/remote/ClientCertificates.kt` (reverse edge) |
| `SessionListCacheStore`, `AnalyticsCacheStore`, `AppUpdateCache`, `AppLock` | `data/local`, `data/update`, `applock` | 4 / 8, —, 4 / 34, 5 / 17 | 1–2 | stores built on `OkHttpProvider`/prefs |

ViewModels do take an `ioDispatcher` (22 of 38) but resolve everything else through the singletons; 32/38 touch `ApiClient`, 24/38 `AuthManager`, 8/38 `HermesWsClient`. Tests compensate with `mockkObject` (section 6), which is why shared-JVM leaks are a documented risk.

**#32 status (stage 1 done, branch `refactor/ws-connection-instance`):** `HermesWsClient` is now `object HermesWsClient : HermesWsConnection()`.
`HermesWsConnection` (`data/ws/HermesWsConnection.kt`) owns the scope, transport, RPC channel, replay tracker, connection health and the
init-time collectors per instance; its constructor takes `scope`, `nowMs`, `json` and a `WsAuthSource` (`data/ws/WsAuthSource.kt`, production:
`AuthManagerWsAuthSource`). No caller changed. The 62 `*ForTest`/`@VisibleForTesting` lines on the facade are gone; tests build a
`TestWsConnection` and reach the components (`client.transport`, `client.rpcChannel`, …) directly, so lines matching `ForTest` in
`app/src/main` went from 151 to 92 (`*ForTest` members without the annotation: 75 to 45; `@VisibleForTesting` lines: 76 to 47, including the
four new `otherwise = PRIVATE` markers on the component properties). The component hooks in `WsTransport`, `ReplayTracker`, `ConnectionHealth`,
`RpcChannel` and `ReconnectPolicy` remain, used by their own unit tests and the migrated client tests. `ChatClarifyDelegate` takes a
`HermesWsConnection`, so `ChatPromptProtocolTest` uses a plain mock; `mockkObject(HermesWsClient)` went from 13 test classes to 12.
Still global inside a connection (stage 2 candidates): `NetworkMonitor`, `OkHttpProvider.websocket`, `ActiveSessionHolder`, `ChangeEventHub`,
`WsProfileParams` (reads `AuthManager.activeProfileId`) and `android.util.Log`. The remaining `mockkObject(HermesWsClient)` users are code that
hard-wires the singleton (`BotsViewModel`, `GroupChatViewModel`, `SettingsViewModel`, `ProfilesViewModel`, `ProfileSwitchCoordinator`,
`BackgroundConnectionController`, `NotificationReplyReceiver`, `SubagentRepository`, `KanbanEventsClient`, `ChatViewModel` via
`ChatViewModelHarness`) or tests the production delegation itself (`AccountConnectorRpcCaller`, `HermesRpcCaller` cancellation).

**#32 status (stage 2 merged in #215):** The remaining global dependencies inside `HermesWsConnection` and
`WsTransport` are now defaulted constructor parameters backed by narrow internal seams (`data/ws/WsConnectionDependencies.kt`):
`WsNetworkSource` (`NetworkMonitorWsNetworkSource`), `WebSocket.Factory` (`defaultWebSocketFactory()`), `WsSessionState`
(`ActiveSessionHolderWsSessionState`), `onChangeEvent` (`ChangeEventHub::emit`), `decorateParams` (`WsProfileParams::decorate`) and
`WsLogger` (`AndroidWsLogger` / `NoOpWsLogger`). Neither `HermesWsClient` nor any caller changed. `HermesWsConnectionZeroGlobalsTest` runs a
connection without static `Log` mocks or global singletons.

**#32 status (stage 3a merged in #216):** Injected `HermesWsConnection` (defaulting to `HermesWsClient`) into the
6 non-UI callers (`SubagentRepository`, `KanbanEventsClient`, `ProfileSwitchCoordinator`, `BackgroundConnectionController`,
`NotificationReplyReceiver`, `ApprovalActionReceiver`) and removed `mockkObject(HermesWsClient)` from their 7 test classes.

**#32 status (stage 3b, branch `refactor/ws-stage3b-and-chat-phase2`):** Added `ConnectionRpcCaller` and
`ConnectionRpcSender`, extended `TimeoutHermesRpcCaller` with an injectable `HermesWsConnection`, injected
`HermesWsConnection` into `BotsViewModel`, `GroupChatViewModel`, `SettingsViewModel`, `ChatViewModel`
(wiring `ChatCompressionDelegate`, `ChatContextUsageDelegate`, `ChatProcessesDelegate`, `ChatSlashCommandsDelegate`,
`ChatAtContextDelegate`, `ChatApprovalsDelegate`, `ChatReactionsDelegate`, `ChatSubagentsDelegate`, and
`ModelOptionsRepository`), and replaced `mockkObject(HermesWsClient)` across the remaining 8 test files (`0` remaining
across `app/src/test/`).

**#31 status (phase 2, branch `refactor/ws-stage3b-and-chat-phase2`):** Extracted `ChatSendPipeline` (send
orchestration, FIFO attachment reservations, durable receipt transitions, retry/ack/discard) and
`ChatHistoryCoordinator` (Room cache paging, REST hydration, incremental sync, older-page loading, history merging,
pending-receipt lookup) from `ChatViewModel` (6,596 -> 4,143 lines), with focused unit tests in
`ChatSendPipelineTest` and `ChatHistoryCoordinatorTest`.

---

## 8. Docs: what was stale

Status: all findings below were re-verified against `origin/main` at `c139b41f` and fixed in the docs-refresh PR (plan step 11),
except where noted. The `docs/ARCHITECTURE.md` items about the model count, missing packages, test count and the `NavigationKeys` count
were corrected earlier together with this inventory; the layer and dependency rules are now section "Layers and dependency rules" in
`docs/ARCHITECTURE.md`. The `CONTRIBUTING.md` file name was a false positive: `gateway-contract.openrpc.json` is the upstream name of the
vendored file, and the path next to it (`app/src/test/resources/gateway-contract/`) is correct.

Method: a small script checks every backticked file name / CamelCase symbol in `docs/ARCHITECTURE.md`, `AGENTS.md`, `DESIGN.md`, `BUILD.md`, `CONTRIBUTING.md`, `docs/*.md`, `.agent/*.md` against files and Kotlin/XML identifiers; plus manual checks of claims.
(The `.github/workflows/*.yml` hits were false positives of the script and exist.)

- **`.agent/ARCHITECTURE.md` does not exist** (`.agent/` has `STATE.md` and `DECISIONS.md`). Decision: the architecture text stays in
  `docs/ARCHITECTURE.md`, where the new layer section lives; no duplicate under `.agent/`.
- `docs/ARCHITECTURE.md` (fixed): `data/model` now says "about 75 files" (75 files, 5,386 lines); the Project Layout lists `applock/`,
  `shortcuts/`, `data/ws/contract/` and the `ui/chat` subpackages; `NavigationKeys.kt` is described without a count (44 declarations: 40 `data object`,
  4 `data class`); the test count reads "about 3,900" (3,941 `@Test` in `app/src/test`); the delegate paragraph names the delegates that exist (17 `Chat*Delegate.kt`
  files plus `ChatSessionContext`, `ChatHistoryPager`) and the "thin forwarders" rule stays as a rule.
- Testing rules vs code (fixed by stating the debt): `Thread.sleep` is still to be replaced, with the 13 remaining calls (2 files:
  `HermesWsClientTest` 9, `VoiceSocketSessionTest` 4; the 2 in `SystemViewModelActionPollingTest` are gone) named; `MainDispatcherRule` is
  documented as the rule for new tests while about 55 older files still set Main by hand (plan step 6).
- `.agent/STATE.md` "Latest" line now names v0.2.0 (versionCode 200 = 0·10000 + 2·100 + 0), the newest tag and GitHub release; v0.1.6 stays as the previous release.
- `docs/ARCHITECTURE.md` still carries inherited Hermes Mobile wording ("Hermes Mobile `AGENTS.md`") on purpose: the file says so and
  `ORIGIN.md` explains it. Symbols named in it (`ChatViewModelHarness`, `ChatTimingConfig.TEST`, `RawRpcParamsRatchetTest`, `MockWebSocketCleanup`, `HermesScaffold`, `safeLaunchLoad`, `WsProfileParams.decorate`) all exist.
- `.agent/DECISIONS.md:57` mentions `ApolloScheme` (no longer exists, historical context, acceptable). `theme/THEMES.md` documents `buildThemeLightOnly`, which still exists and has no caller (kept by plan step 1, so the docs are consistent with the code).
- `docs/ARCHITECTURE.md` theme text says 8 presets: matches `theme/presets` (8 files). "30+ screens", "30 feature packages" match (30 dirs under `ui/` excluding `common`).

---

## Plan: prioritized steps (small, behavior-neutral, one PR each)

Order = (risk low → high) × (value high → low). Safety nets name existing tests; every PR must pass `./gradlew gate` (not run here).

1. **Delete verified-unreferenced code (tier A of section 4).** Files: `data/remote/HermesApiService.kt` (+ `data/model/HealthStatus.kt`), `ui/common/SharedComponents.kt` (`ToggleRow`), `data/ws/WsMethods.kt` (3 consts), `data/local/AuthManager.kt` (2 consts), `KanbanPreferencesStore.kt`, `ui/chat/ChatMessage.kt`, `ChatViewModel.kt:352`, `SystemViewModel.kt:75`, `ProfileContext.kt:17`, `NavigationController.kt:61`, `util/BidiUtils.kt`, `theme/Spacing.kt` (+ fix KDoc 48 vs 36 dp), `theme/PaletteTemplate.kt` + `THEMES.md`. Scope ≈ 14 files, −120 to −200 lines. Net: compiler is the proof (single module + `compileDebugAndroidTestKotlin`), `GatewayContractTest` for `WsMethods`. Risk: low. Re-run a small script-style grep immediately before the PR.
   **Status: done, PR #142** (11 files, −107 lines). Deliberately kept: `Spacing.xxl` (KDoc says 48 dp, value is 36 dp; needs a decision), `buildThemeLightOnly` (documented in `THEMES.md`), and the two private `AuthManager` key constants `KEY_SELECTED_PROFILE_ID`/`KEY_SESSION_COOKIE` (still declaration-only; check the preference migration code before removing them).
2. **Consolidate WS JSON normalization.** One internal `anyToJsonElement` + `inline fun <reified T> decodeRpcResult(result: Any?, json: Json): T?` next to `Any?.toJsonElement()` in `data/ws/JsonRpcModels.kt`; replace 4 + 3 copies in `BillingRepository`, `SubagentRepository`, `SessionLiveStatusSource`, `VaultRepository`. Diff the four bodies first (Billing/Vault differ after line 13). Scope ≈ 5 files, −90 lines. Net: `HermesWsClientBillingVaultTest`, `SubagentRepositoryTest`, `SessionLiveStatusSourceTest`, `ConnectorParserTest`. Risk: low–medium (subtle null/number handling per copy).
   **Status: done, PR #141.**
3. **Scope-guard helpers in `ui/common/ViewModelExt.kt`.** Add `currentDataScopeOrNull()` (replaces 52× `runCatching { AuthManager.currentDataScope() }.getOrNull()` in 12 files) and an `isScopeCurrent(requestScope)` check for the 17 `currentScope != requestScope` guards; no signature change to public VM API. Scope ≈ 12 files, mostly one-line edits. Net: `ViewModelExtTest`, `RefreshOnChangeTest`, `SessionsViewModelTest`, `CronJobsViewModelTest`, `PluginsViewModelTest`, `ConfigViewModelTest`. Risk: low (keep the "requestScope == null ⇒ do not guard" semantics: `CronJobsViewModel:124` vs `MemoryViewModel:131` differ — only fold identical forms).
   **Status: done, PR #143.**
4. **Move value types out of `ui` that `data`/`util` depend on (removes 13+3 reverse imports).** (a) `UiText` (`ui/common/UiText.kt`) → `util/` (`data/update` ×2, `util/CronExpressionFormatter`, `applock`); (b) `MediaKind`/`classifyMedia` and `TodoItem`/`extractTodosFromMap` → `data/model`; (c) leave `ChatMessage` mapping (`ChatMessageMapper`, `ChatMessageEntity`, `ChatMessageDao`) for a later step. Pure package moves; `UiText` touches 71 main + 67 test files (imports only), so do (b) first and `UiText` as its own PR. Net: compiler + `UiTextTest`, `EventParserTest`, `ChatMessageMapper*` tests. Risk: low (mechanical) but large diff; use IDE/`sed` on imports only, watch ktlint import ordering (#1 CI failure per docs).
   **Status: done, branch `refactor/full-codebase-pass-65`.** Steps (a) `UiText` → `util/UiText.kt` (keeping Compose `UiText.asString()` in `ui/common/UiTextCompose.kt`; 156 files updated) and (c) `data/local/ChatMessagePersistenceRules.kt` + moving `ChatMessageMapper.kt` (and `ChatMessageMapperTest.kt`) to `ui/chat/` are complete; `data → ui` and `util → ui` are both **0** imports, and `app/schemas/` is unchanged. Step (b) was merged earlier (`refactor/chat-value-types-to-model`).
5. **Move `ServerEndpoint`, `CleartextPolicy`, `ServerHeaders` from `data/remote` to `data/config`** (18/7/3 main files, 12/9/1 test files). Cuts `data.config → data.remote` (9 imports), `data.local → data.remote` partially, and takes the `AuthManager ↔ remote` cycle from 4 type imports to `CookieManager` only. Net: `ServerEndpointTest`, `ServerStoreMigrationTest`, `ConnectionAuthIsolationTest`, `AuthManagerTest`. Risk: low–medium (serialized names are unaffected by package; check no `@Serializable` class is persisted by FQN — grep `ServerEndpoint` in prefs migration code first).
   **Status: done, in this PR (`refactor/server-types-to-config`).** Moved `ServerEndpoint`, `CleartextPolicy`, `CustomHeaders`, `ScopedServerHeaders` and `object ServerHeaders` to `data/config`; `ServerHeadersInterceptor` moved into its own file `data/remote/ServerHeadersInterceptor.kt`; `ServerEndpointTest` moved with its type. None of the moved types is `@Serializable` and no non-Kotlin file (ProGuard, resources, lint baselines, test resources) names them; only the docs did. 32 main/test files got import changes. Measured after the move: `data.config → data.remote` 9 → 1, `data.local → data.remote` 7 → 4.
6. **Migrate hand-rolled `Dispatchers.setMain/resetMain` to `MainDispatcherRule` (test-only).** 55 files, ~8–12 lines each (≈ −500 lines); start with the 10 largest listed in section 6, one PR per directory group (kanban, system+authlogin, settings+mcp+plugins). Also replace the 15 `Thread.sleep` in 3 test files with virtual time/latches. Net: the tests themselves; run the touched classes in the 2-fork configuration. Risk: low; watch tests that keep a shared `TestDispatcher` instance across `@Before`, and rule ordering with other `@get:Rule`s.
   **Status: done, PR #154** (53 unit test classes on `MainDispatcherRule`; `AuthLoginBasicAuthFlowTest` is JUnit 5 and was left out; the `Thread.sleep` calls in `HermesWsClientTest` and `VoiceSocketSessionTest` remain).
7. **Toast boilerplate → one helper.** Introduce `ToastHost` default behavior via a small `ToastState` field holder or an extension on `MutableStateFlow` so the 6 `showToast` copies and 25 identical `clearToast` bodies disappear; keep `ToastHost` interface so screens don't change. Scope ≈ 30 files, −150 lines. Net: `UiTextTest`, `HermesSnackbarTest`, each VM test that asserts `toastMessage` (`KeysViewModelTest`, `FilesViewModelTest`, `BotsViewModelTest`, `KanbanMutationTest`, `SystemViewModel*Test`). Risk: medium (28 implementors; `_uiState` types differ → helper must be generic; do 6 `showToast` copies first, `clearToast` second).
   **Status: done, branch `refactor/full-codebase-pass-65`.** Added `MutableStateFlow<S>.clearToast` and `showToast` inline helpers in `ui/common/ViewModelExt.kt` and folded all 26 standard `override fun clearToast()` bodies (including `GitReviewViewModel`) without changing any `UiState` field or public signature.
8. **Split `ChatViewModel.handleRpcResult` (397 lines) into one private function per RPC method** (`when (method)` branches → `onSessionCreateResult`, `onSessionResumeResult`, …), no logic change; then the same for `handleWsEvent` (298) and `dispatchPrompt` (297). Scope: 1 file, ±0 net lines, first PR only `handleRpcResult`. Net: `ChatViewModelSessionTest`, `ChatViewModelHistoryTest`, `ChatCompressRpcTest`, `ChatViewModelEventsTest`, `ChatViewModelSendTest`, `ReadNotificationReviewRegressionTest` (≈ 9,000 test lines on this class). Risk: medium (shared mutable fields and early returns; keep `return` semantics by returning `Boolean`/using `return@when` carefully) — this is the entry to the open "send pipeline extraction" follow-up (#31).
9. **Extract shared bot form** from `ui/bots/CreateBotDialog.kt` (254) and `EditBotBottomSheet.kt` (294): 60 shared 8-line windows → one `BotForm` composable + state class; same approach for `ChatLoadingOverlay`/`ChatResumeErrorOverlay` (13 windows) as a second small PR. Scope 2–3 files, ≈ −150 lines. Net: `BotsViewModelTest` covers state only; **no unit tests cover these composables** — add a `BotFormTest` (Compose test on androidTest, compile-checked by the gate) or accept visual verification on a device. Risk: medium (Compose recomposition/state hoisting), so keep the PR purely structural.
   **Status: done, branch `refactor/full-codebase-pass-65`.** Extracted `ui/bots/BotFormFields.kt` (`BotFormDefaults`, `BotFormAvatarPreview`, `BotFormAvatarPickers`) + `BotFormStateTest.kt` and `ui/chat/components/ChatStatusOverlay.kt` shared by `ChatLoadingOverlay` and `ChatResumeErrorOverlay` (zero visual change).
10. **Break up the two largest screens into private sub-composables, no state change:** `ProfilesScreen` (915 lines, `ui/profiles/ProfilesScreen.kt:82`) first, then `ChatScreen` (1,026, `ui/chat/ChatScreen.kt:197`), `ComposerToolbar` (619), `KanbanCreateTaskDialog` (548). Pure extract-function of existing `item {}`/dialog blocks that already take explicit params. Net: `NavigationControllerTest`/`E2eIntegrationTest` (reference only), `androidTest/ui/chat/ChatScreenTest`; for Profiles/Kanban there is essentially no UI test → compare screenshots on device before/after. Risk: medium; keep `remember`/`rememberSaveable` keys and `LaunchedEffect` keys in the same composable.
    **Status: partial, branch `refactor/full-codebase-pass-65`.** Extracted private sub-composables for `ProfilesScreen` (915 → 203 lines), `KanbanCreateTaskDialog` (548 → 198 lines), and `ComposerToolbar` (619 → 207 lines) with zero visual/behavioral change. `ChatScreen.kt` stays untouched in this pass so the diff stays focused on the three already-split screens; it can be split in a follow-up.
11. **Docs refresh (docs-only PR, can ship first).** Fix the stale statements of section 8 (`data/model` count, missing `applock`/`shortcuts`/`contract`/`ui/chat` subpackages, NavigationKeys count, 3,921 tests, delegate list, CONTRIBUTING contract path, `STATE.md` release line) and add the layer/dependency-rule section produced from sections 1 and 7 (allowed edges, the 5 known reverse edges, the 3 known cycles as tracked exceptions). Risk: none; no code.
    **Status: done, in this PR (`docs/refactoring-refresh`).** The inventory itself got one correction (section 1 lacked the `data → theme`/`util` edge).
12. **Audit the 21 `Json { … }` builders and unify configs that are byte-identical** (`ignoreUnknownKeys = true` only): candidates `SessionTransferViewModel.kt:61`, `ChatNotificationService.kt:128`, `McpJsonParser.kt:25`, `ServerStore.kt:58`, `SubagentRepository.kt:24`, `SessionLiveStatusSource.kt:34`, `ConnectorParser.kt:26` → one shared instance in `data/ws` or `OkHttpProvider.json`. Net: the repository/parser tests above. Risk: low–medium (differences such as `encodeDefaults`, `explicitNulls`, naming strategy must be preserved — leave non-identical ones untouched).
    **Status: done, PR #148 + branch `refactor/full-codebase-pass-65`.** Consolidated 13 byte-identical builders into `util/SharedJson.kt` (`ignoreUnknownKeys`, `lenient`, `lenientCoercing`), and unified `ServerStoreSerializer` onto `SharedJson.ignoreUnknownKeys`; the 4 remaining distinct `Json { }` sites in `app/src/main` (`EncryptedCookieStore`, `OkHttpProvider.json`, `ToolJson`, `SessionSearchFormatting`) intentionally keep their own config.

Not proposed here (belongs to other issues): making `HermesWsClient`/`ApiClient`/`AuthManager` instantiable (#32, large), the `@VisibleForTesting` hooks, replacing `WsMethods` consts by typed `RpcMethods` in `ChatViewModel` (41 raw uses, guarded by `RawRpcParamsRatchetTest`), any `ui → data.remote` repository-layer introduction (64 `ui` files).

---

## Limits of this inventory

- Nothing was built or run for the inventory: no coverage numbers, and no compiler proof that the listed deletions compile.
- No compiler-grade unused-symbol analysis (Android Lint `UnusedResources`, IDE inspections). `strings.xml` and drawables were not checked.
- No profiling data. Function lengths and clones are heuristics; the bodies of `formatTimestamp`, `togglePinModel` and `loadModelOptions`
  were not diffed.
