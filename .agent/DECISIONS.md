# Iris — owner decisions

Durable decisions by the owner, with date and source. Verified state lives in
`STATE.md`; open work lives in GitHub Issues. Add new decisions here instead of
burying them in dated log entries.

## Product and project

- **Renamed from Apollo to Iris** (2026-10-17, owner: "es heisst nicht mehr
  apollo"; scope confirmed 2026-11-17): everything user-visible, the code
  identifiers and the brand art become Iris; the application ID and Kotlin
  package `io.wutz.apollo` stay so installed apps keep updating, and persisted
  keys keep their names. Repository `itmitalles-software/iris` (was
  `wutz-io/apollo-hermes-android`). The emblem is a capital I over a gold
  rainbow; the Apollo illustrations are replaced by an Iris batch
  (`docs/brand/art/iris-art-spec.md`).
- **Independent of Hermes Mobile** (2026-10-13). Apollo no longer merges
  upstream changes and has no `upstream` remote. Fixes from Hermes Mobile may be
  ported by hand with credit (`Ported from Hy4ri/hermes-mobile@<sha>`).
  Credit, `LICENSE` and `NOTICE` stay. See `ORIGIN.md`.
- **Posting to the upstream tracker needs the owner's OK** (2026-10-12). The #5
  report was posted with that OK (Hy4ri/hermes-mobile#1568).
- **No tailnet host names or credentials in the repository** (2026-10-13). History
  was rewritten with the owner's OK to remove the tailnet host name; docs use
  `<machine>.<tailnet>.ts.net`.
- **Release key stays offline with the owner** (2026-10-12); CI gets it only through
  the repository secrets. Signer SHA-256
  `f6ff6e51356e8aa37eb23a518dee62691fad0a1eebb9c68298a0d0bc9880fb3e` (public).
- **Google Play as a `play` build type, not a product flavor** (2026-10-14, #7,
  PR #19): existing task names and outputs stay unchanged; the Play build has no
  self-updater and no `REQUEST_INSTALL_PACKAGES`. Play publishing is manual.

## Look and feel

- **Head-and-rainbow logo** (2026-12-20, explicit owner request): simplify the
  head from the website hero, with finer facial contours and restrained
  engraving detail. Keep the portrait monochrome. The owner's refinement
  specifies seven separate bands: inner red, orange, yellow, green, turquoise,
  blue, outer violet. The subsequent review requested more elaborate rainbow
  strokes: calligraphic width, tapered ends and restrained shading within each
  hue. The existing finely drawn head remains unchanged. This replaces the
  capital-I/gold emblem and the
  painted website logo. The existing gold UI theme, typography, layouts and
  purple illustrations stay. The canonical source is
  `docs/brand/iris-logo-master.svg`; generation provenance is in
  `docs/brand/logo-provenance.md`.
- **Hermes TUI skin** (2026-12-21, owner's confirmation of the round-2 review
  page): the start screen is the head under the rainbow as block-character
  art with a solid near-white head, the `IRIS` wordmark at half the first size
  and centred over the info column, and one saturated palette (`iris`) for
  rainbow, wordmark, interface and code highlighting (strings orange, numbers
  yellow, keywords blue, comments green). Files: `integrations/hermes-tui/`.
- **Go for v0.3.2** (2027-01-01, owner, in the session): the draft fix (#224) and the Hermes 1.0
  compatibility (#222).
- **Go for v0.3.1** (2026-12-31, owner, in the session): only the start screen fix (#228).
- **One Iris per screen** (2026-12-31, owner on the start screen: "nie 2 logos/ iris auf einem
  screen"): never two logos, or the logo next to an illustration of Iris, on one screen. The start
  screen drops the small emblem, the website header shows only the wordmark above the hero.
- **Rainbow illustrations, grey menu selection, website accent** (2026-12-24, owner note on the corners
  review page): the illustrations are ink masks filled with a rainbow per mode in app and website, the
  selected drawer destination uses the neutral `primaryContainer`, and the website takes the app's
  white-grey/granite accent. This replaces the purple illustrations and pastel menu below. The corners
  were confirmed.
- **Nearly square corners and a pastel menu selection** (2026-12-24, owner note on the accent review
  page: "alle border radi viel kleiner"): 2 to 6 dp from `HermesShapes`, app buttons instead of
  Material pills (`ui/common/HermesButtons.kt`); dots, avatars, switches and thumbs stay round. The
  selected drawer destination is pastel purple, 48 dp high and inset by 12 dp instead of the
  full-width rainbow. The illustrations stay purple. v0.3.0 is not released for now.
- **Neutral base accent** (2026-12-24, owner note on the daily-use review page: "änder die
  akzentfarbe im darkmode auf weissgrau und im light mode auf granit"): the base accent of
  Rainbow and Colorful is white-grey `#DADADE` in dark and granite `#4B4F54` in light mode
  (`theme/presets/IrisScheme.kt`). The five colorful accents, a custom hue and the
  purple illustrations stay. This replaces the purple base accent below.
- **Failed voice notes are kept** (2026-12-24, same page): with a retry, until the server has
  transcribed them, the user discards them or logs out (`VoiceNoteStore`).
- **Go for v0.3.0 with #150, #158 and #161** (2026-12-31, owner, review page
  `iris-held-back-prs-20261226`): merge all three, then release. This replaces the next entry.
- **v0.3.0 and the held-back PRs** (2026-12-24, same page): #150, #158 and #161 follow after
  v0.3.0. The page did not give a go for the v0.3.0 tag itself.
- **White light mode and a free accent** (2026-12-21, owner request: "der helle
  modus der app soll ganz weiss sein, die akzentfarbe soll frei wählbar sein mit
  einem regenbogen regler und als default sollen cyan gelb lila grün orange
  gleichmäßig verteilt werden"). Only the Iris preset changes; the other presets
  and dark mode's true-black base stay. Light Iris page, bars, panels, sheets and
  dialogs are `#FFFFFF`, separated by neutral hairlines; only the highest
  container tier and `surfaceVariant` keep `#F0F0F0` so default cards, filled
  fields and switch tracks stay visible (pending owner confirmation). The accent mode is `RAINBOW` by default
  (owner, same day, after the first review: "default akzentfarbe soll lila sein" /
  "oder default akzentfarbe ist regebogenverlauf"): purple everywhere, the IRIS
  wordmark purple, drawer icons dark grey again, and the selected drawer
  destination filled with a seven-stop rainbow gradient. `COLORFUL` stays
  selectable: cyan, yellow, purple, green and orange go round-robin over the drawer
  destinations, with Chat grey but still counted in the rotation, drill-downs take
  their owner's accent, other screens keep the purple base. `CUSTOM` uses one hue
  from the rainbow slider in Settings → Appearance everywhere; the hue is
  remembered while another mode is active. Vivid yellow, neon green or light
  orange cannot be icon or text colors on white at 4.5:1, so they live in fills
  with dark content only. Palettes are generated in OKLCH with WCAG correction
  (`theme/AccentPalette.kt`). This supersedes the gold palette of "Keep the gold
  Apollo theme" below; typography, emblem and illustrations stay.
- **Dark theme by default** (2026-10-13, explicit owner requirement; kept
  deliberately in the code review of that day).
- **Keep the gold Apollo theme** (2026-10-14, art review
  `~/reviews/apollo-art-2026-10-13/review-decision.json`): the black-and-white-only
  UI was dropped; `ApolloScheme` (now `IrisScheme`, the Iris theme) stays unchanged.
- **Art direction** (same review): purple (#8D4BA3) engraving illustrations, drawn
  as lines on black in dark mode; the new vector emblem is the app icon; the
  painted gold logo is used on the website. Style references for the art are
  third-party screenshots and are never committed.

## Website

- **Live at iris.wutz.io** (2026-11-17, owner: "schalt sie live unter
  iris.wutz.io", after the rebrand and before the Iris art batch; the Apollo
  illustrations are swapped once the batch is ingested). Imprint and privacy policy: the footer links
  https://itmitalles.de/impressum and https://itmitalles.de/datenschutz; the
  page's own privacy section covers the app (#33). The earlier hold
  (2026-10-14, "merge only, website not live") ends with that go-live.
  Setup: Pages build type workflow, custom domain iris.wutz.io, Cloudflare
  CNAME iris → itmitalles-software.github.io (DNS only, account
  tim@itmitalles.de); `website.yml` deploys on pushes to `website/**` on main.

## Code review 2026-10-14

- **Fix every finding, hotfix S1-S3 first** (owner confirmed in
  `~/reviews/apollo-code-review-2026-10-14/`): v0.1.5 shipped the hotfix, PRs
  #22-#27 the rest, v0.1.6 the release.
- **Third-party Markdown images load only after a tap**; only http, https and
  mailto links are clickable (security fix, shipped in v0.1.6).

## Earlier code review (2026-10-13)

Deliberately left as they were: the default dark theme (see above), a shared
URI-metadata helper and an auth-eligibility helper, the variant system rows and
the notice-kind design. The reason then was a small upstream diff, which no
longer applies since Apollo is independent; revisit only with a concrete need.

## Localization (2026-10-13, #10)

- User-visible ViewModel messages are `UiText` (EN/DE). Still English by design:
  data-layer fallbacks passed through as raw arguments (`NetworkError` HTTP texts,
  `ConnectorError` messages, Projects "Request failed"), TUI-style slash-command
  output, wire values, and parameterized system rows stored in Room (they are
  parsed back by `SystemNotice.displayUiText`).
- Only English and German are maintained; the other locales from Hermes Mobile
  fall back to English for new strings.
