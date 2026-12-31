# Iris branding and design system

**IRIS** — For Hermes Agent — by wutz.io

Iris (named Apollo until 2026-10-17; the application ID `io.wutz.apollo` stays so
installed apps keep updating) is an independent open-source Android client for Hermes Agent, developed by wutz.io. Not affiliated with or endorsed by Nous Research.

## Name usage

| Where | What is shown |
| --- | --- |
| Launcher label | `Iris` only (`app_name`) |
| Splash (Android 12+) | Emblem plus "IRIS" (white) and "for hermes agent" (`splash_branding`) |
| Landing | Illustration of Iris, then the lockup `IrisBrandLockup` without its emblem; other theme presets show the emblem instead of the illustration |
| About | Lockup `IrisBrandLockup`: emblem, IRIS wordmark in white (`onSurface`), "for hermes agent" |
| About details | Developer wutz.io (https://wutz.io) and the independence notice |
| Navigation header | Mark + IRIS wordmark, subtitle "For Hermes Agent" |
| Store / releases | "Iris", developer "wutz.io", releases named "Iris vX.Y.Z — by wutz.io" |

**One Iris per screen:** never show two logos, or the logo next to an illustration of Iris, on one
screen. This also holds for the website, whose header shows only the wordmark above the hero.

"Hermes Agent" is used only as a factual compatibility reference. Do not use
Nous Research or Hermes Agent logos, the "Nous girl" illustrations, their
proprietary typefaces (e.g. the Rules/Collapse families from the Hermes web
UI) or any wording that suggests an official product. The Apache-2.0 and MIT
licenses of Hermes Mobile and Hermes Agent cover code, not trademarks.

## Visual direction

Classical meets technical: dark monumental surfaces (pure white in light
mode), a neutral accent (white-grey, granite), Roman capitals, and fine technical linework
(dial ticks, grid, Greek-key band) used sparingly. No fantasy chrome, no heavy textures, no
decorative animation; readability and speed come first.

The Hermes Agent / Nous Research references informed the mood only: dark
near-black canvases and gold/amber accents (Hermes banner), stark monochrome
typographic layouts (nousresearch.com). Iris's own motif is the goddess of the
rainbow and messenger of the gods: the website illustration's winged head,
simplified into a finely drawn monochrome portrait, looking upward to the right
in front of seven calligraphic semicircular ribbons. From the innermost band nearest
the head outward: red, orange, yellow, green, turquoise, blue and violet. Each
band has a distinct muted hue with restrained tonal shading, a gently varying
width and tapered ends. Transparent gaps separate the seven bands. The rainbow is the
only coloured part of the emblem. Since 2026-12-21 the UI takes its accent
from the same rainbow (see Colour); the earlier gold palette is superseded.

## Emblem and icon

Source: `docs/brand/iris-logo-master.svg` (editable paths and solid fills).
`scripts/brand/generate_brand_assets.py` derives all platform variants from it.
Do not edit the generated files by hand. The native generated image and exact
prompt are preserved in `docs/brand/source/` and `docs/brand/logo-provenance.md`.

| Asset | File |
| --- | --- |
| Adaptive icon background / foreground | `res/drawable/ic_launcher_background.xml`, `res/drawable-nodpi/ic_launcher_foreground.png` (1080²) |
| Themed (monochrome) icon | `res/drawable-nodpi/ic_launcher_monochrome.png` (1080²) |
| Notification icon | `res/drawable-nodpi/ic_notification.png` (256²) |
| Full-colour mark (in-app, never tint) | `res/drawable-nodpi/ic_iris_mark.png` (256²) |
| Full-colour emblem (in-app) | `res/drawable-nodpi/ic_iris_emblem.png`, `ic_iris_emblem_light.png` (512², same artwork for both themes) |
| Website emblem / favicon | `website/assets/iris-emblem-{dark,light}.png` (512²) |
| Wordmark (in app) | Cinzel text via `IrisWordmarkStyle` (`theme/IrisType.kt`) |
| Splash brand line | `res/drawable/splash_branding.xml` |
| SVG source / exports | `docs/brand/iris-logo-master.svg` / `iris-icon.svg`, `iris-mark.svg`, `iris-wordmark.svg` |
| README banner | `docs/brand/iris-banner.svg` |
| Store assets | `fastlane/metadata/android/*/images/icon.png` (512²), `featureGraphic.png` (1024×500) |

Construction: a 108-unit master with ordered layers (seven rainbow hues,
black head silhouette, neutral grayscale facial/hair details). Exports scale it to 62% around (54, 54) to fit the
adaptive icon safe area. In-app marks crop to the existing 74-unit viewport.
Each rainbow band uses five solid tone levels; `data-band` identifies its hue
in the master. The head paths are retained exactly from the preceding fine-head
version; only the rainbow geometry and shading changed in the ribbon refinement.
The head uses six neutral ink levels to preserve the fine contours and sparse
hatching; transparent space surrounds the symbol. The illustrated head has
paths beyond Android's practical vector string limits, so Android and website
assets are PNG exports from the SVG master. Resource names and crop geometry
stay the same; the PNG exports also avoid parsing the large master for small
on-screen marks. The themed launcher and notification variants retain the
rainbow and light detail shapes (brightness >= 128) as white, with transparent
cut-outs. Full-colour app
marks use `Image` so Compose does not replace the rainbow with a theme tint.

Regenerate after a geometry change:

```bash
uv run --with fonttools --with cairosvg python scripts/brand/generate_brand_assets.py
```

The generator renders Android/website/store PNGs and the 180 px Apple touch icon with
CairoSVG. FontTools and CairoSVG are asset-generation dependencies only.

## Colour

Owner requests 2026-12-21 and 2026-12-24: light mode is white, the accent is white-grey in dark
mode and granite in light mode by default, colorful per screen or freely chosen on a rainbow slider. Neutrals and status colors are
fixed in `theme/presets/IrisScheme.kt`; the accent families are generated per
hue in `theme/AccentPalette.kt` (OKLCH with WCAG correction, see
`theme/THEMES.md`). All text pairs are >= 4.5:1, graphics >= 3:1
(`ThemePaletteTest`, `ThemeAccentPaletteTest`). The gold/bronze/marble palette
used until then is superseded.

| Neutral role | Dark (default, AMOLED) | Light |
| --- | --- | --- |
| Background / surface / bars / sheets | `#000000` (true black) | `#FFFFFF` |
| Surface container low / default | `#0B0B0D` / `#17171B` | `#FFFFFF` / `#FFFFFF` |
| Container high / highest, surface variant | `#1E1E23` / `#25252B` / `#25252B` | `#FFFFFF` / `#F0F0F0` / `#F0F0F0` |
| Text / secondary text | `#ECE8E1` / `#A8A49C` | `#1B1B1B` / `#5E5E5E` |
| Outline / outline variant (hairline) | `#7D7972` / `#34343B` | `#737373` / `#E3E3E3` |
| Success / warning / error / info | `#93C493` / `#DDAA5E` / `#E5857A` / `#94B9DE` | `#2D6A39` / `#805300` / `#B3261E` / `#2B5C8C` |

Accents. "Neutral" (the default) uses the neutral base accent everywhere, also
for the selected drawer destination, which is inset from the screen edge. "Colorful"
assigns the five accents below round-robin to the drawer destinations, with Chat in
grey (the green palette turned into the greys of equal luminance) but still counted in
the rotation; "Custom" generates the same roles from any hue (slider start 275, purple).

| Accent (HSV hue) | Light ink (`primary`) | Light fill (`primaryContainer`) | Dark ink (`primary`) | Dark container |
| --- | --- | --- | --- | --- |
| Base: white-grey (dark), granite (light) | `#4B4F54` | `#D3D6DA` | `#DADADE` | `#36363B` |
| Cyan (180) | `#008282` | `#00FDFD` | `#00D8D8` | `#003B3B` |
| Yellow (60) | `#787800` | `#FCFC00` | `#C5C631` | `#353500` |
| Purple (275) | `#9C39FF` | `#A05CF5` | `#CAACFF` | `#3A2855` |
| Green (120) | `#008700` | `#6CF464` | `#7CD775` | `#163D14` |
| Orange (30) | `#B95B00` | `#FE8000` | `#FFA56A` | `#512501` |
| Grey (Chat in Colorful) | `#747474` | `#D8D8D8` | `#C2C2C2` | `#353535` |

Light fills carry near-black content (`onPrimaryContainer`), light inks white
content. The brief's near-black `#0B0B0D` is the first dark container step; the
floor is true black because AMOLED dark is the default. Material You (dynamic
colour) and the other presets remain selectable in Settings → Appearance.

## Typography

- Display / wordmark: **Cinzel** SemiBold, tracked 0.16 em
  (`theme/IrisType.kt`, `res/font/cinzel.ttf`, SIL OFL 1.1 —
  `docs/licenses/Cinzel-OFL.txt`). Used only for display styles and brand
  surfaces when the Iris theme is active.
- Everything else: system sans (Roboto) and system monospace for code, as in
  upstream, for readability and performance.

## Shape, spacing, motion

Unchanged upstream tokens (`theme/Shapes.kt` 4/8/12/16/28 dp, `Spacing.kt`
8 dp rhythm, `Motion.kt`). Iris adds no animation.

## Iris-specific component accents

Only when `ThemePreset.APOLLO` is active, so upstream presets look as before:

- User chat bubble: the screen accent's `primaryContainer` with a 1 dp accent
  hairline instead of a solid `primary` fill (`ui/chat/UserBubble.kt`).
- Tool calls: 2 dp accent edge, brighter while the tool runs
  (`ui/chat/ToolBubble.kt`).
- Drawer: icons and labels stay grey (`onSurfaceVariant`); the selected item is
  filled with the neutral `primaryContainer`, or its screen accent in the colorful mode.
  The IRIS wordmark follows the base accent (white-grey or granite by default).

## Illustrations

Engraving-style illustrations, their lines in a rainbow from red to violet, complement the
head-and-rainbow emblem: classical motifs (Iris with feathered wings and rainbow halo, her
pitcher, the rainbow bridge, laurel, temple, columns) drawn with fine op-art
linework. The Iris motifs replace the Apollo ones (bust, lyre, sun chariot) from
the 2026-11-17 Codex batch (`docs/brand/art/iris-art-spec.md`, provenance in
`docs/brand/art/iris-art-provenance.md`). They are original artwork from an
owner-run image batch, used only as decoration.

- Pipeline: `scripts/brand/process_art.py <batch folder>` turns the
  paper of every native output into transparency and the ink into one placeholder
  colour (needs Pillow). The files are masks: `IrisIllustration` and the website's
  `.ink` fill them with the horizontal rainbow of the current mode
  (`irisArtRainbow`, `--rainbow`), vivid on black and darker on white. Only the
  opaque social preview (`08-web-og.webp`) contains its rainbow.
- App (`res/drawable-nodpi/art_*.webp`, `IrisArt` in
  `ui/common/IrisBrand.kt`): Landing, About banner, and the empty, empty-chat
  and offline states (`ui/common/StateViews.kt`). Only with the Iris theme
  and when the state has at least 360 dp of height; other presets and short
  layouts keep the icon.
- Website: `website/assets/img/*.webp`; its accent is the app's neutral one.

Native outputs are never edited; regenerate the derived files from them.

## Terminal (Hermes TUI)

`integrations/hermes-tui/iris.yaml` carries the identity into the Hermes Agent
terminal UI: the emblem as the start screen in three sizes, the `IRIS` wordmark
in the seven band colours, and a palette of saturated band hues (`#E5565B`,
`#F59A45`, `#F4CB4B`, `#8CC665`, `#43C0B4`, `#5B9CF0`, `#A47CE0`) with marble
text on true black. The same colours highlight code: strings orange, numbers
yellow, keywords blue, comments green. `scripts/brand/generate_tui_art.py`
generates the file from `docs/brand/iris-logo-master.svg`; the head is drawn
solid in near-white, the rainbow is fitted cell by cell to kitty's block,
octant and wedge characters. Sizes, palettes, terminal requirements and the
required TUI patch are in `integrations/hermes-tui/README.md`.

## Website

`website/` is the static site for iris.wutz.io (English, German via a
persisted toggle, system-aware light/dark with a persisted toggle). Its CSS
tokens mirror the colour table above; the header and footer use the same
full-colour emblem in both themes. The `Website` workflow publishes
changes under `website/` on main to GitHub Pages at iris.wutz.io. The footer
links the imprint and privacy policy of itmitalles.de; the page's own privacy
section covers the app.
