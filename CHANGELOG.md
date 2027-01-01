# Changelog

All notable Iris changes (called Apollo before 2026-10-17). Iris follows
Semantic Versioning. Since 2026-10-13 Iris no longer merges Hermes Mobile
changes (see [ORIGIN.md](ORIGIN.md)); fixes ported by hand are listed like any
other change. The entries below keep the names used at the time.

## 0.3.2 — 2027-01-01

### Fixed

- Text typed into a new, empty chat is back after every app start. After some starts the field
  stayed empty, although the text was still stored (#224).
- `/compress` and `/branch` work with Hermes 1.0, and the "compressed" badge counts again (#222).
  `/compress --preview` shows the report, and compressing during a reply says what to do.

## 0.3.1 — 2026-12-31

### Changed

- The start screen shows Iris only once: the small logo below the illustration is gone.

## 0.3.0 — 2026-12-31

The first release as Iris: a new name, logo and look, new features for
providers, the composer, history, Kanban, checkpoints and code changes, and a
large round of security and reliability fixes.

### New

- **New look.** The light theme is white and the accent colour is free to choose
  (Settings > Appearance): the default is neutral, white-grey in dark mode and
  granite in light mode, Colorful gives every screen its own colour, and a
  rainbow slider picks any hue. Accents are chosen so that text and icons keep
  their contrast. The illustrations are drawn in rainbow colours and corners are
  nearly square throughout the app.
- **New logo.** A head with seven rainbow ribbons replaces the old emblem in the
  app icon, the app, the notification icon, the store graphics and the website.
- Hermes terminal UI: an optional Iris skin (`integrations/hermes-tui/`) draws the
  logo as block-character art on the start screen and uses the Iris palette.
- Chat composer: typing `@` completes context references. The suggestions come
  from the server (`complete.path`: `@file:`, `@folder:`, `@diff`, `@staged`,
  `@git:`, `@url:`, agent profiles and plugin providers); tapping one replaces
  only the `@` word under the cursor, and Hermes expands the reference when the
  message is sent. File names with spaces are quoted. A server without the
  method simply shows no suggestions (#37).
- Providers: a "Custom endpoints" section lists the OpenAI-compatible endpoints
  configured on the Hermes server and adds, activates and deletes them
  (issue #38). An endpoint has to pass the server's check (reachability, API
  key, model list) before it can be saved. Activating asks first because it
  replaces the server's default model provider; deleting asks first and
  removes the stored key. The API key is masked, sent once and never kept in
  the app. Servers without the routes (older Hermes) do not show the section.
- History can list the conversations of **all profiles** (#39): an "All profiles"
  filter (shown when the server has more than one profile; the choice is kept)
  tags every row with its profile. Opening a row of another profile switches to
  that profile first, like the Profiles screen; a failed switch stays on the
  list. Rows of another profile are read-only in this list (no pin, archive,
  rename, delete, share or select), prune and empty-session cleanup are hidden
  there, and search still covers the active profile only. A server without
  `GET /api/profiles/sessions` simply does not offer the filter.
- Kanban: a task in **triage** can be **decomposed into subtasks** from its
  detail screen (`POST /tasks/{id}/decompose`). Iris asks for confirmation first
  because the server creates child tasks, shows progress while the helper model
  works (up to a few minutes, with a matching read timeout and no automatic
  retry), reports a refusal in the server's words and reloads the task so the
  new subtasks appear.
- Kanban: a task's detail shows a **Notifications** card with one switch per
  messenger that has a home channel, to subscribe the task to or unsubscribe it
  from that channel. A refused change flips the switch back and says why; the
  card is hidden when the server has no home channel or does not know the route.
- When the stored sign-in data cannot be decrypted (for example after restoring
  the app data on a new phone), the error screen offers a confirmed "Reset Iris
  data" action instead of failing on every start (#28).
- Review the agent's code changes from the chat menu (**Changes**, #35): the
  session's working directory and branch, the changed files with their diffs
  (long diffs load in steps), stage and unstage single files, commit with a
  message, push the branch, and discard the changes to a single file. Every
  action asks first and says what happens; discarding says that the change is
  lost. Needs a Hermes server with the git routes (`/api/git/*`); on older
  servers the entry stays hidden.
- Undo the agent's file changes from the chat menu (**Checkpoints**, #36): the
  session's checkpoints with time and message, the files that changed since
  one (with diffs; the server sends at most the first 4,000 characters), and
  restore of one file or of all files. Every restore asks first and says what can
  be overwritten or deleted, and the result names files Hermes kept because you
  edited them. Restoring all files can also rewind the chat by one turn; the
  history is then reloaded. Needs `checkpoints.enabled: true` on the Hermes server;
  without it the sheet explains how to switch it on, and on servers without
  `rollback.*` the entry stays hidden.
- Connectors: name your connector accounts (issue #41). The account list shows
  the name, a new Rename action sets it, and the connect dialog asks for an
  optional name. Names are lowercase letters, digits and hyphens, up to 32
  characters, and cannot be cleared again. This needs Hermes v0.22.0 or newer;
  on an older server Rename disappears after the first try and the connect
  dialog stays as it was.
- In-chat search can continue into older messages that are not loaded yet
  ("Search older messages"), instead of reporting "0/0" for text that exists.

### Changed

- Settings → Behavior: under "Stay connected in background" a hint explains that
  approval requests (Approve / Deny) need a live connection and that the agent
  waits at most 5 minutes for the answer (server default). It shows only while
  neither this switch nor "Notify when a session completes" keeps Iris connected (#58).
- Long replies render faster while streaming: only the still-open end of a reply
  is parsed again on each update, and the replies around the viewport of an
  opened chat are prepared in the background, so the first scroll does not parse
  them on the main thread (#155).
- Apollo is now **Iris**: new app name and launcher label, brand line "IRIS —
  For Hermes Agent — by wutz.io", renamed in-app texts (English and German),
  About and licence screens, notification channel names, launcher shortcuts,
  Play/F-Droid store texts and the wordmark. The developer stays wutz.io.
- README and Fastlane screenshots show the Iris look (light default; dark, German
  and dark German variants in `docs/screenshots`), captured from a release build
  (#112). German Fastlane phone screenshots were added.
- The GitHub repository is now `itmitalles-software/iris` (was
  `wutz-io/apollo-hermes-android`; GitHub redirects the old address). The About
  screen, the in-app update checker and all documentation use the new address.
- Release APKs are named `iris-<tag>.apk` (was `apollo-<tag>.apk`); the release
  title is "Iris <tag> — by wutz.io". The update checker accepts both asset
  names, so installed Apollo builds update to Iris through the same
  application ID (`io.wutz.apollo`) and signing key.
- The website moves to `iris.wutz.io` (was `apollo.wutz.io`) and links the
  imprint and privacy policy at itmitalles.de; its privacy section now states
  what the app does and does not do with your data.
- The server setup script is now `scripts/server/setup-hermes-for-iris.sh`. It
  keeps using an existing `~/.config/apollo` directory and otherwise defaults to
  `~/.config/iris`.
- Kept for compatibility: the package and application ID `io.wutz.apollo`, the
  `ThemePreset.APOLLO` setting value, stored preference and database names, and
  notification channel IDs, so settings, drafts and installs carry over.
- Light mode: cards that were white on the white page (settings sections, stat
  tiles, the History list, the System screen, memory, licenses, cron, files, tool settings and
  others) now have a fine neutral border so they stay visible. Dark mode, the
  other themes and Material You are unchanged.
- Signing out asks for confirmation first, because it discards the local drafts
  of all profiles and queued messages (chats stay on the server). A connection
  test result always belongs to the active profile.
- Dependencies are updated (Gradle, Android Gradle Plugin, Compose, Coil,
  SQLCipher, OkHttp and more) and the app compiles against Android 37.1.
- Under the hood: the WebSocket client is an instance of `HermesWsConnection`
  now, large chat and RPC functions were split into smaller ones, and flaky unit
  tests were fixed (no visible change).
- A voice note that could not be transcribed is kept on the device, also when
  there is no connection. "Retry" puts its text into the input field.
- Sign-in: the keyboard's Go key checks the server and signs in, so the button
  under the keyboard is no longer needed, and password managers can fill in the
  user name and password.
- In-chat search is ready for typing as soon as it opens, and Back closes the
  search instead of leaving the chat.

### Fixed

- Busy chats: older messages stay reachable by scrolling after a large sync gap
  (before, rows could be skipped or "older history" stayed disabled).
- Back closes an open navigation drawer; the sign-in page is titled "Sign in".
- Security: with the app lock on, notification previews are redacted and carry
  no reply or approve actions, inline replies need authentication and the Recents
  preview is hidden. The self-updater accepts only HTTPS GitHub hosts and checks
  the APK's package, version and signing certificate before installing. Cookies
  are kept per server, and a first sign-in to a new address no longer loses its
  own cookie. Unsafe Markdown links (`file:`, `content:`) are blocked and shared
  extras are whitelisted.
- Reliability: the WebSocket health check, event replay and request cancellation,
  profile switching, cookie loading, database recovery, caches and voice
  recording were hardened.
- Kanban task: the parent-task ID field in the Dependencies card now has the
  full card width in every language and at large font scales (the long German
  "Add parent" button no longer squeezes it to a sliver); the button sits below
  the field (#151).
- The time, copy icon and token count on your messages keep a readable contrast
  (at least 4.5:1) in the light theme.
- Account connectors: error messages follow the app language instead of always
  being English.
- Unsent messages are kept again when Iris starts: a chat that changed while the
  draft store was still opening switched drafts off until the next start.
- A Hermes 1.0 server no longer greets every chat with a `session.usage` error.
- Background reply notifications now recover from the REST transcript via the
  armed turn boundary when a `message.complete` event is missed during a long
  disconnect gap, failing closed when no reply can be confirmed (`#193`).
- UI-only WebSocket refreshes (`session.list`, context usage, and non-pending
  resumes) are deferred while the app is backgrounded and flushed on resume.
- Chat notifications now use an explicit group summary that opens Iris without
  jumping to the last chat or dismissing unread notifications when tapped.
- Uninstalling a hub skill now waits for the background action to finish before
  reporting success or failure and reloading skills.
- In-chat re-login ignores a late ticket if the server or session changed while
  signing in.
- Media streaming auth headers now match the configured reverse-proxy base path
  prefix in addition to origin.
- Repeated runs of `ChatScreenTest` now clear persisted composer drafts before and
  after each test.
- Open dialogs, sheets and form inputs across Kanban, Bots, Profiles, Plugins, MCP,
  Skills, System, Webhooks, Toolsets, Memory, Models, Pairing, Cron, Channels,
  Achievements, Settings and Chat survive screen rotation.
- Switching between Kanban tasks no longer flashes the previous task's comments.
- Updating, overwriting or deleting a revealed API key keeps its visible value in sync
  and blocks stale reveal responses from restoring old text.
- The webhook delete button uses the full 48 dp touch target.
- Resuming a chat whose turn is still running keeps its tool rows below the user's
  message instead of moving them above history.
- Images regenerated at the same path load fresh per chat message instead of reusing
  an older message's cached copy.
- The session list keeps its loaded rows when the server reports a change.
- Dollar prices stay text instead of turning into formulas.
- The buttons of the image viewer and the GIF and video badges are readable in every
  theme; zooming out no longer closes the viewer and a short drag springs back.
- An open search no longer pulls the reader back to the match, the keyboard no longer
  covers the newest messages, and the typing effect does not start over after scrolling.
- Finished background processes are labelled in the chat instead of leaving a gap.
- The model button stays visible on narrow phones, and code reads from the left in
  right-to-left languages.
- Read-aloud speaks text between < and >.
- Subagents of the previous chat no longer appear in a new chat; a Kanban board gets
  live changes after a quick switch; the restart notice for channels stays until the
  restart; "All" in Achievements shows everything; the server address can be changed
  after a successful check.
- Errors of another session no longer appear in the open chat or wipe its running
  reply, and the task list updates live.
- Password manager prompts scroll into view, sent files open from the chat, tool cards
  keep their name in the history, and long chats on older servers open at the newest
  message.
- Signing in again from the chat uses the server's own password provider, and
  /compress reports running and aborted compressions correctly.
- Spoken replies at 22.05 kHz play, the project picker scrolls, and slide to cancel
  works in right-to-left languages.
- Renaming or deleting the active profile takes the app to an existing profile.
- Auxiliary models come from the server and can all be saved; one-time cron jobs can
  be edited; running Kanban tasks can be reassigned; a board's description and folder
  can be cleared.
- Hub skills can be uninstalled, after a confirmation. One disconnected plugin no
  longer hides the settings of all plugins.
- MCP configurations with a command list can be pasted without a crash. Restore works
  after a failure or a rotation, update results with skipped steps are shown, and
  Retry works in group chats.
- After a switch to another server, a late answer of the old server no longer gets
  the new server's token, and a late sign-in no longer overwrites the connection
  selected meanwhile.
- Deleting the connection in use really disconnects from it, removes its login from
  memory and moves on to a remaining connection.
- The Credential Vault and the command list use the selected profile instead of the
  server's launch profile.
- Toolset and memory provider pages start over after a server or profile switch, so
  a revealed key is never shown for another server.
- Password and token are cleared from the sign-in form after signing in and out, and
  the password field in the chat's sign-in dialog is treated as a password.
- Hub skills are installed by their identifier, and Iris reports the real result of
  the installation. A security scan is only shown for the skill it belongs to.
- Billing: "Cancel" is now "Cancel subscription" and asks first. A cancelled plan
  shows when it ends and can be resumed.
- A reply from a notification that was sent but never acknowledged is shown as
  "Delivery unclear" with its text, instead of as failed, so it is not run twice.
- Group chats: writing from Iris keeps member details, unknown fields and all other
  groups, never overwrites a newer state, and does not take over a discussion that
  another phone is leading. A disbanded group no longer removes a later group of the
  same name.
- Saving a cron job keeps its links to other jobs, and a JSON field in the
  configuration saves the value it shows.
- A slow Kanban action no longer jumps back to the previous task, and the
  orchestration settings can only be saved after they were loaded.
- Two shell hooks with the same event and command no longer crash the System screen;
  deleting asks first and says how many hooks are removed.
- Content shared to Iris survives a cold start and rotation.
- Code blocks keep their indentation in replies that deliver a file.
- "Copy error" and the close button in the chat's error message are readable in
  light mode.
- A reply that finished while the connection was down no longer leaves the chat
  on "typing" with a half reply next to the complete one.
- A message or attachment is no longer lost when the chat is switched or the
  connection drops right after Send: it stays in its chat as "not sent". The first
  message of a chat that Hermes never stored returns to the input field or is
  offered again in the next new chat.
- Attachments staged in a new chat survive a reconnect, a return from another
  app and choosing a project.
- Approvals, answers and passwords given while offline are no longer dropped
  silently: the question stays open and Iris says that nothing was sent.
- Opening or saving a file that the agent has overwritten shows the new version
  instead of a copy that could be ten minutes old.
- The message field stays usable while Iris reconnects, so the keyboard no
  longer closes while typing.
- Rotating the device or returning from another screen keeps the reading
  position in a chat instead of jumping to the end.
- Dragging a chat that fits on the screen no longer stops it from following new
  replies.
- Logs: filters can be combined, the active filter is highlighted, and the search field and filters stay visible
  when nothing matches.
- Configuration: if the YAML cannot be loaded, the app shows an error with a retry instead of an empty editor that
  could overwrite the server's config, and switching the server or profile reloads it. The reset and clear buttons
  are easier to tap.
- Keys: saving an empty field no longer wipes the stored key, and a failed save keeps what you typed.
- Analytics and Billing: after switching the server or profile, the previous one's usage and costs are no longer
  shown or stored for the new one. Analytics also no longer mixes up day ranges.
- Webhooks: a secret generated by Hermes is shown once after creation, with a copy button.
- Creating a profile with your own choice of skills works again; before, the
  server rejected it and the choice was never sent.
- Rotating the device or switching dark mode or language no longer closes open
  editors, goes back to the top folder in Files or stops a provider sign-in.
- The profile wizard keeps its input when the device is rotated, and Back goes
  one step back instead of closing it.
- Kanban: a comment or a new task stays in place until the server has stored it,
  and pull-to-refresh on a task keeps drafts.
- Scheduled jobs: Back asks before it discards a new job, and no longer asks when
  nothing was changed.
- The SOUL.md editor stays open when saving fails and asks before it discards
  changes.
- Files: a folder that cannot be opened now shows the error, Back goes up one
  folder, and a slow older request no longer replaces the folder you opened last.
- Model picker: cancelling the prompt for an expensive model no longer leaves the
  other model settings blocked.
- Channels and Achievements show dates in the format of your language.
- A reply that arrives while Iris is in the background is announced again. Iris
  stopped its background service the moment the reply arrived, before the
  notification was posted.
- Several chats answering in the background: the first finished reply no longer
  cuts the connection for the others, so each one still gets its notification.
- A reply that finished during a long connection gap is announced, and Iris stops
  waiting for it.
- After a reconnect every chat updates as soon as its own missed messages are
  loaded, the open chat first.
- Tapping the notification of an approval, a question or a password prompt opens
  the chat that asks.
- Notifications no longer replace each other: every chat keeps its latest reply
  and every approval or question its own entry. An approval answered in the app
  and a "session finished" notice whose chat was read leave the shade.
- Tapping the notification of one chat no longer clears the unread one of the
  chat that was open last: a reply counts as read once it stayed on screen for a
  moment.
- The update check says when GitHub limits requests, reports an error or sends an
  unreadable answer instead of blaming the network connection.
- Signing in to a different server under the same connection no longer keeps the
  Hermes profile that was selected on the old server.

### Known issues

- With Hermes 1.0, compressing and branching a chat do not work in Iris yet (#222).
- The unsent text of a new, empty chat can be missing after an app start; it is
  still stored and comes back on a later start (#224).

## 0.2.0 — 2026-10-14

Improvement round across the whole app (PRs #42–#48 and #54).

### New

- Approve or deny tool approvals right from the notification (unlock required).
- Each chat keeps its own unsent draft, also after a restart.
- React to agent replies with an emoji.
- Share a conversation as text, export it as JSON and import exports again.
- Edit or forget a single memory or skill.
- Cron jobs show their recent runs.
- Launcher shortcuts (New chat, Voice, History), recent chats in the share
  sheet and a "New chat" Quick Settings tile.
- Optional app lock with fingerprint or screen lock (Settings > Behavior).
- Server notices ("still starting the agent", failed model switch) and
  mixture-of-agents progress appear in the chat.
- Open-source licenses in Settings > About; a setup help link on the first
  screen, whose button now reads "Sign in".

### Changed

- Photos are downscaled to 2048 px before upload; a per-image toggle sends the
  original.
- Messages on admin screens appear as snackbars; errors can be copied, and
  archiving or pinning a chat can be undone. Network errors are shown in
  German on German devices.
- Smaller download (about 12.8 MB instead of 16.5 MB): unused code and
  translations are no longer packaged, and 32-bit x86 devices are no longer
  supported.
- On tablets, screens other than the chat use a centered column.
- Release notes in the update dialog now come from this changelog; each
  release has a checksum file and a build attestation.

### Fixed

- Stopping or steering a subagent now reaches the subagent instead of sending
  "/stop" text to the main agent.
- Interim commentary of models such as Codex shows live in the chat.
- Android 17: Sign in asks for the local-network permission before connecting
  to a LAN or Tailscale address.
- Accessibility: switches, cards, headings and status changes are announced by
  TalkBack; larger touch targets; no clipped buttons at large font sizes; the
  keyboard no longer covers editors; better contrast for secondary text;
  confirmations before revoking pairings, resetting models and removing MCP
  variables.
- Ready for Hermes v0.22.0: connection suggestion cards no longer stall a turn
  for five minutes, and replaced connector accounts are marked.

## 0.1.6 — 2026-10-14

Fixes from the full code review of 2026-10-14 (PRs #22–#27).

### Security

- Prompts (approval, sudo, secret, vault) from a background session no longer
  appear in the open chat.
- Images from other hosts in replies are not loaded until you tap "Load image",
  and only http, https and mailto links are clickable.
- Other apps can no longer open a chat by session id; notification taps go
  through a private entry point.
- Copied API keys are marked as sensitive, and app data is excluded from cloud
  backup and device transfer.

### Fixed

- Chat: a background session no longer cuts off or resets the reply you are
  watching; replies are saved in order; no crash when rotating with the image
  viewer open; a cleared plan stays cleared; "~5 min, then ~10 min" is no longer
  rendered as subscript.
- Voice mode: after talking over a reply, the new answer is spoken; a phone call
  ends the conversation; broken speech output is reported; transcripts no longer
  take staged attachments along.
- Network: timed-out or failed POST requests are not resent (no duplicate tasks
  or comments); requests fail instead of hanging after a disconnect; the Kanban
  live view reconnects after network drops; settings and cookies are no longer
  lost when saved in quick succession.
- Kanban: the board returns after bulk actions; bulk archive and unassign ask
  first; Archive, Unassign and Delete are reachable in multi-select on phones.
- Screens no longer mix up results when you switch quickly (profiles, cron jobs,
  skills, memory providers, task logs, archived sessions).
- Uploads keep the real file name, stream large files and ask before replacing.
- Rotation, dark mode and language changes keep the current screen.
- Failed inline replies from a notification show "Reply not sent" instead of
  spinning forever.

## 0.1.5 — 2026-10-14

### Security

- The dashboard session cookie is no longer sent to other hosts. Every HTTP
  client shares one cookie jar, and host-agnostic session cookies were attached
  to any URL, including images from tool output and the GitHub update check.
  They now go only to the configured server, other hosts can no longer plant
  them, and Secure cookies are never sent over plain HTTP. The update check uses
  a client without cookies.
- Each approval card answers its own request. With several pending approvals,
  every card's buttons answered the newest one, so "Always" on an older card
  approved a command the user had not seen.
- Installing an MCP server from the catalog sends only the variables that entry
  declares. Values typed for other entries (for example a GitHub token) were
  sent along, and typed values are now cleared when the server or profile changes.

## 0.1.4 — 2026-10-14

### Added

- A Google Play build (`./gradlew bundlePlay`, issue #7): an App Bundle
  without the GitHub self-updater. It has no update checks, no update rows,
  banner or dialog, and no `REQUEST_INSTALL_PACKAGES` permission. The GitHub
  APK (`assembleRelease`) and all existing tasks are unchanged. BUILD.md
  describes Play App Signing.
- Hands-free voice conversation in the chat (#9, Mercury parity). The voice
  button in the chat's top bar asks for the microphone permission and replaces
  the composer with a voice panel: Apollo listens, ends your turn after a short
  pause (or on "Send now"), transcribes it with the server's speech-to-text
  (live `/api/audio/transcribe-stream`, falling back to an upload to
  `/api/audio/transcribe`), sends it as a normal message and speaks the reply
  over `/api/audio/speak-stream` while it streams (fallback:
  `/api/audio/speak`). Talking over the reply or tapping "Interrupt" stops the
  speech and listens again; a reply that was still generating is interrupted
  by the next spoken message. The mode ends when you leave the chat, switch
  session, put the app in the background, lose the connection, or nothing is
  heard for a minute. Servers with speech-to-text turned off are detected
  through `/api/audio/voice-config`; provider keys in that response are never
  read.

### Fixed

- Approvals, clarifications and other prompts that arrive while Apollo is in
  the background show a notification again. They come as server requests,
  which the notification service ignored (#3).
- The approval card shows its heading in bold instead of literal `**`.

## 0.1.3 — 2026-10-14

### Added

- Purple (#8D4BA3) engraving illustrations with the Apollo theme: on the
  landing screen, the About banner and the empty, empty-chat and offline
  states (when there is enough room). Other themes keep their icons.
- A static website for apollo.wutz.io in `website/` (English/German, light and
  dark). It is not published yet.

### Changed

- The app icon, emblem and store graphics get a finer sunburst and two wavy
  halo rings behind the crown.
- Apollo is now developed independently of Hermes Mobile: it no longer merges
  upstream changes. `UPSTREAM.md` became `ORIGIN.md`; the package-rename sync
  script and the upstream Weblate config are gone. Credit, `LICENSE` and
  `NOTICE` stay.
- CI and Dependabot target `main` only (upstream used a `dev` branch). The PR
  template recovery workflow works on `main` again.

### Removed

- The "Support Hermes Mobile (upstream)" Ko-fi card in Settings. The About
  screen still credits Hermes Mobile.

## 0.1.2 — 2026-10-13

### Fixed

- The remaining English messages (toasts, errors, snackbars, tool titles,
  cron descriptions, relative times, update and MCP import summaries, system
  rows such as "Stopped N background processes.") are now shown in German too
  (#10). Counts use proper singular/plural forms. The cleartext HTTP warning on
  the login and connect screens is localized.
- Disconnecting now cancels a WebSocket handshake that is still in flight, so
  a superseded connection attempt no longer touches auth state (#11).

## 0.1.1 — 2026-10-13

### Added

- `scripts/server/setup-hermes-for-apollo.sh`: one-command Hermes host setup
  for Apollo (login with scrypt hash in a private env file, `hermes serve`
  systemd user service on loopback, self-check, Tailscale Serve hint;
  rerunnable, `--no-service`, `--uninstall`). README explains quick and
  manual setup.

### Fixed

- Every turn of a chat started in Apollo appeared twice after the app was
  restarted (#5, also in upstream Hermes Mobile: Hy4ri/hermes-mobile#1568).
  The first sync of a new session now probes `order=latest` paging, so cached
  rows carry stable row ids instead of absolute positions; a failed probe falls
  back to the previous behavior. Sessions created before this fix keep their
  old cache entries until the app data is cleared.
- Share target hardening: a `0@`/user-id authority prefix can no longer bypass
  the own-FileProvider guard; styled shared text is kept; URIs the sender did
  not grant no longer crash the share trampoline; provider queries run off the
  main thread.
- Rotating or unfolding across the 840 dp sidebar threshold keeps drafts and
  scroll state.
- System bars use `enableEdgeToEdge` with the in-app theme, fixing invisible
  navigation-bar icons on Android 8–9 when app and system theme differ.
- Browser sign-in page names Apollo and is localized.
- Emblem on light surfaces no longer shows a dark outline.
- `setup-hermes-for-apollo.sh`: password from stdin without a trailing newline,
  stricter `--public-url`/`--user` validation, lingering hint.
  `apollo-package-rename.sh` no longer fails when nothing is left to rename.

## 0.1.0 — 2026-10-12

First Apollo version, forked from Hermes Mobile `dev` at `689a2d30`
(2026-10-12). It contains the complete upstream feature set (see
[ORIGIN.md](ORIGIN.md)) plus:

### Added

- Apollo identity: app name, application ID `io.wutz.apollo`, sun launcher
  icon (adaptive, with themed-icon layer) and notification icon.
- `Apollo` theme preset: true-black AMOLED dark mode with a sun-gold accent and
  a matching light mode. Apollo starts in dark mode; light, system and
  Material You remain selectable.
- German translation of the whole app, chosen automatically from the system
  language or manually in Settings → Language.
- About section credits the upstream project and states that Apollo is not
  affiliated with Nous Research.
- Android share-sheet target: text, links and files shared from any app open
  a new chat with the content staged in the composer (never sent
  automatically). Only `content://` URIs from other apps are accepted; Apollo's
  own FileProvider and `file://` URIs are rejected.
- Large screens: from 840 dp window width the navigation drawer becomes a
  persistent sidebar (the menu button shows/hides it), and the chat column is
  limited to a readable 840 dp.
- Hardware keyboards: Ctrl+Enter (or Meta+Enter) sends the message.

- Apollo design system and brand (docs/BRANDING.md): antique-gold/bronze
  palette on true black with marble light mode, Cinzel display type for brand
  surfaces, the "radiate crown over a Roman A" emblem as adaptive, themed and
  notification icon, APOLLO wordmark, splash screen with the
  "APOLLO / For Hermes Agent / by wutz.io" line, brand lockup on landing and
  About, README banner and store graphics. All assets come from
  `scripts/brand/generate_brand_assets.py`.
- Chat accents in the Apollo theme: bronze user bubbles with a gold hairline,
  gold edge on tool calls (brighter while running).
- About shows the developer (wutz.io) and the independence notice.

### Changed

- System bar icons follow the in-app light/dark choice instead of the system
  night mode, so they stay readable when both differ.
- In-app update checks and release assets point to
  `wutz-io/apollo-hermes-android` (`apollo-<tag>.apk`).
- The release workflow fails early with a clear message when signing secrets
  are missing.
- Own debug signing key; upstream's funding config and stale bot removed.
- Login button reads "Check server" before the first probe instead of the
  misleading "Probing dashboard…".
- The chat context meter ("… / … context") is localized.
- Landing and login screens show the Apollo mark instead of a bolt icon.
