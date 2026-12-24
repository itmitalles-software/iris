# Themes

How theming works in Iris, and how to add or edit a theme.

This is the implementation guide. [DESIGN.md](../../../../../../../../DESIGN.md)
defines visual and interaction requirements; the Kotlin sources define the actual
tokens. When changing tokens or behavior, update the relevant documentation too.

## Where themes live

All theme code is under:

```
app/src/main/java/io/wutz/apollo/theme/
├── Theme.kt                       # dispatcher — mode fallback + dynamic colors
├── ThemeRegistry.kt               # single preset/palette registry
├── PaletteTemplate.kt             # the template — the ONE shape every theme follows
├── Color.kt                       # shared tokens for non-theme code (status fallbacks, code blocks, …)
├── HermesStatusColors.kt          # semantic status color model (success/warning/error/info + on*)
├── Type.kt / Shapes.kt            # typography + shape tokens
├── IrisType.kt                  # Cinzel display styles + wordmark (Iris preset only)
├── IrisAccents.kt                 # Iris accent mode, colorful hues, AccentScope, rainbow fill
├── AccentPalette.kt               # hue -> contrast-checked accent families (OKLCH)
├── Spacing.kt / Motion.kt         # spacing + motion tokens
├── SystemBars.kt                  # system bar icons/scrims follow the in-app light/dark choice
└── presets/                       # one file per ThemePreset — same skeleton everywhere
    ├── IrisScheme.kt            # the default preset: neutrals + status; accent from a hue
    ├── DefaultScheme.kt
    ├── MonochromeScheme.kt
    ├── GruvboxScheme.kt
    ├── CatppuccinScheme.kt
    ├── AmoledScheme.kt            # dark-only (ThemeMode.DARK_ONLY)
    ├── NordScheme.kt
    └── GarnetScheme.kt
```

## The template — one shape for every theme

Every preset file is a **single `ThemePalette`** built from raw color specs via
the template in `PaletteTemplate.kt`. A theme is a pure color spec: fill in
`PaletteColors` (the Material slots) + the semantic status set
(`HermesStatusColors`) and the app does the rest. No per-preset behavior, no
aliases, no shared-token imports.

```kotlin
val MyTheme =
    buildTheme(
        dark =
            PaletteColors(
                primary = Color(0xFF…),
                // …every slot…
                status =
                    HermesStatusColors(
                        success = Color(0xFF…),
                        // …
                    ),
            ),
        light = PaletteColors(/* … */),
    )
```

The template maps `PaletteColors` into the Material 3 `ColorScheme` slots. The
Material `error` slots (`error`, `onError`, `errorContainer`, `onErrorContainer`)
are **derived** from the theme's status set — the theme author defines semantic
colors once. `surfaceTint` comes from `primary`. Every other Material color role
is required explicitly, including bright/dim surfaces and all fixed accent roles.
No role may inherit Material baseline colors. Fixed accent and foreground roles
stay identical across a preset’s shipped modes; Fixed/Dim may share an official
swatch when the source palette has no accessible tonal ladder.

Prefer upstream swatches. Document every derived color beside its declaration
with the official pairing’s measured contrast and why a derived role is needed.

## Preset conventions

- **Named swatches** for any hex reused across slots (Gruvbox bg ladder,
  Catppuccin's official names, Nord's nord0–nord15, Monochrome's mono ramp).
  A theme with repeated hexes should define them once at the top of the file.
- **Bright/faded accent split** (Gruvbox, Slate): bright variants against dark
  surfaces, muted "faded" variants against light surfaces so contrast holds
  without neon saturation. Single-accent-set themes (Nord) instead keep dark
  "on" text in both modes — pastel accents stay light, so Snow-Storm-style
  light text would fail contrast.
- **Grayscale status colors** (Monochrome, AMOLED) separate success/warning/
  error/info by lightness only — consumers must pair with icons or labels.
- Normal-text foreground/background pairs, including accent containers, fixed
  accents, semantic status fills, errors, and the surface ladder, are enforced at **>= 4.5:1 contrast**
  by `ThemePaletteTest`. The separate full-bleed header guard remains >= 3:1.

Reusable `StatusBadge` and `SessionLiveStatusIndicator` use a shared
`statusBadgeColors` mapping: status fills (`success`, `warning`, `error`, `info`)
with their matching `on*` text/icons. `onSuccess` is not a foreground token for
`successContainer`. Palette tests exercise this exact renderer mapping in every
resolved mode, including fallback modes; neutral badges use Material tokens.

Enabled Material components also have a component-state contract:
- Graphics/boundaries target >= 3:1: switch thumbs/tracks and borders, radio and
  checkbox states, slider active/inactive tracks, text-field borders, and segmented borders.
- Primary/error text and field labels on surface/background target >= 4.5:1.
- Segmented content uses the corresponding container foreground at >= 4.5:1.

`ThemeComponentContrastTest` checks the pinned Material role combinations in every
resolved preset/mode. `ThemeComponentGalleryTest` reads the installed Compose
public color defaults and verifies rendered pixels for all sixteen preset/mode
combinations, including focused/error fields. Disabled controls are deliberately
excluded from the enabled contrast contract; Material uses opacity to mute them.
Settings switches use Material defaults (`primary` track / `onPrimary` thumb),
not the reversed `primaryContainer` track / `primary` thumb combination.

Outlines must contrast against both surface and the unchecked switch track
(`surfaceContainerHighest`). Named palettes may need documented derived primary
or error tones for direct text; fixed roles still preserve their upstream accents.

## Iris

Iris is the default preset (`ThemePreset.APOLLO`) and the app's brand
identity. Unlike the other presets it fixes only its neutrals and status colors
(`presets/IrisScheme.kt`); the accent families are generated from a hue
(`AccentPalette.kt`, owner request 2026-12-21):

- **Dark**: true-black floor with anthracite/graphite containers and
  marble-white text (unchanged).
- **Light**: `background`, `surface*` and `surfaceContainerLowest` through
  `surfaceContainerHigh` (page, bars, panels, sheets, menus, dialogs) are pure
  `#FFFFFF`; text is neutral near-black and separation comes from neutral
  hairlines (`outlineVariant`) and `outline` borders, not tinted fills. The one
  exception is `surfaceContainerHighest` and `surfaceVariant` (`#F0F0F0`): Material
  uses them as the only boundary of default cards, filled text fields and the
  unchecked switch track. `ThemeAccentPaletteTest` pins both rules. Cards and
  panels filled with a white tier (they would stand white on white) get a
  1 dp `outlineVariant` hairline through `flatCardBorder(fill)`
  (`theme/FlatCardBorder.kt`): only in light Iris, never in dark mode, other
  presets or Material You; the tool row uses the same helper.

Only while Iris is active, the app also uses the Cinzel display styles
(`IrisTypography`) and the Iris component accents (user bubbles in the accent
container with an accent hairline, an accent edge on tool rows). Branding is
documented in [docs/BRANDING.md](../../../../../../../../docs/BRANDING.md).

### Accent system (Iris only)

`AccentMode` + `accentHue` live in `ServerStoreState` (defaults:
`DEFAULT_ACCENT_MODE` = `RAINBOW`, `DEFAULT_ACCENT_HUE` = 275, where the slider starts) and
reach `HermesControlTheme(accentMode, accentHue)` through `AuthManager` flows.
Settings → Appearance shows "Rainbow (default)" and "Colorful" chips and a
rainbow hue slider while Iris is the preset and Material You is off.

- `RAINBOW` (default): one neutral base accent (`IrisTheme`: white-grey in dark mode,
  granite in light mode) for the whole app (also the IRIS
  wordmark); the selected drawer destination is filled with the Iris rainbow
  (`irisRainbowFill()`: a horizontal gradient of seven vivid stops, red, orange,
  yellow, green, cyan, blue, violet, with one dark content color that holds AA
  on every stop; `AccentPalette.kt`, `rainbowAccent()`). The same stops serve both modes.
- `COLORFUL`: `ColorfulAccentHues` = cyan 180, yellow 60, purple 275,
  green 120, orange 30 (HSV hues, the rainbow's own colors). `ScreenRegistry.accentSlotFor` assigns them
  round-robin in drawer order, so every accent is used equally often (±1).
  Chat is grey (`NEUTRAL_ACCENT_SLOT`, the palette of one hue turned into the
  greys of equal luminance, `greyed()`), but still counts in the rotation, so
  History is yellow and Cron cyan. Drill-downs take their owner's slot; screens
  outside the drawer (landing, sign-in) keep the base accent (`BASE_ACCENT_SLOT`).
  `Navigation.kt` wraps each entry in `AccentScope(slot)`, which re-provides
  `MaterialTheme` with that accent's primary/secondary/tertiary families.
- `CUSTOM`: one palette from the user's hue for the whole app.
- In every mode the drawer icons stay grey (`onSurfaceVariant`); only the selected
  destination is colored (rainbow fill or its accent container).

The generator converts the HSV hue to the OKLCH hue of the saturated sRGB
color, builds every role in OKLCH at that hue (chroma reduced to the sRGB gamut)
and walks the lightness until the WCAG contract holds. Light: `primary` is the
"ink" (AA on white, white `onPrimary`), `primaryContainer` the vivid fill with a
near-black `onPrimaryContainer`. Dark: `primary` around OKLCH L 0.8 with a dark
`onPrimary`, dark containers. `secondary` is the same hue with less chroma,
`tertiary` the hue +60°. Fixed roles are mode-independent. Because a vivid fill
and its ink can be close in luminance, draw content on `primaryContainer` with
`onPrimaryContainer`, not `primary`.

`ThemeAccentPaletteTest` sweeps hues 0..355 (step 5), the five colorful
accents and the grey accent in both modes with the same pair lists as the preset
tests (`ThemeContrastContracts.kt`) and checks the rainbow stops against their
content color; `ScreenAccentTest` checks the even, stable assignment.

## Garnet

Garnet preserves Default's slate surface ladder, typography, and semantic status
colors. Its seed is `#990000`, used as the light primary and dark primary
container. Dark primary/text/icons use a lighter `#FFB4AB` for contrast; rose
secondary and copper tertiary roles, their containers, fixed accents, inverse
primary, and surface tint follow the new accent family. Both modes are shipped.

## Theme modes

A theme declares which modes it ships via the factory you build it with:

| Factory | Mode | Meaning |
|---------|------|---------|
| `buildTheme(...)` | `FULL` | bespoke dark + light palettes |
| `buildThemeDarkOnly(...)` | `DARK_ONLY` | dark only; light mode falls back to the `Default` palette (AMOLED) |
| `buildThemeLightOnly(...)` | `LIGHT_ONLY` | light only; dark mode falls back to the `Default` palette |

The dispatcher falls back to the `Default` (Slate) palette for any mode a preset
doesn't ship — never to a sibling preset.

## The dispatcher

`ThemeRegistry.kt` maps every `ThemePreset` to one `ThemePalette`. Resolution,
UI selection, and palette tests use this registry. An exact enum/registry coverage
test rejects missing, duplicate, or reordered entries. Android string resources
stay in the UI’s exhaustive label mapping, outside the palette model.

`Theme.kt` reads `preset.palette()` and applies the mode fallback above.

Dynamic (Material You) color on API 31+ can optionally override the preset scheme when
`useDynamicColors = true` (defaults to `false`). Semantic status colors are always resolved from the
active preset via `LocalHermesStatusColors`. The preset selector stays enabled
and explains that it controls status colors while Material You supplies app colors.

## Adding a new theme

1. **Create** `presets/<Name>Scheme.kt` as a template fill (see above) —
   `buildTheme` for a full theme, `buildThemeDarkOnly` / `buildThemeLightOnly`
   for single-mode themes. Every status color must be bespoke — no aliasing.
2. **Register** the new palette in `ThemeRegistry.kt`.
3. **Add the enum entry** `MY_THEME` to `ThemePreset` in `Theme.kt`.
4. **Wire the UI**: add the exhaustive label mapping in
   `ui/settings/components/AppearanceSection.kt` (and any string resource).
5. **Verify**:
   ```bash
   ./gradlew ktlintCheck testDebugUnitTest
   ```
   `ThemePaletteTest` checks text contrast, complete Material slot mapping,
   mode-independent fixed roles, registry coverage, and mode/fallback invariants.

## Conventions

- ktlint 1.8.0 is enforced in CI. `./gradlew ktlintCheck` runs the `ktlint`
  binary, so it must be on `PATH`; `./gradlew gate` runs it together with the
  rest of the local gate (see [BUILD.md](../../../../../../../../BUILD.md)).
- Import order is ASCII-lexicographic (uppercase before lowercase).
- Every change goes through a PR targeting `main`.
