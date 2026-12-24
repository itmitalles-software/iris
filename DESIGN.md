# Iris Design System

## Scope and sources of truth

This document defines visual and interaction requirements for new or changed UI.
It is not an architecture manual or a claim that every existing screen already
meets every requirement. Flag existing deviations when touching the relevant UI;
do not silently redesign unrelated screens.

- [README.md](README.md): installation, connection, and product overview.
- [CONTRIBUTING.md](CONTRIBUTING.md): contribution workflow and verification.
- [AGENTS.md](AGENTS.md): rules for contributors and agents;
  [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md): architecture conventions.
- [docs/BRANDING.md](docs/BRANDING.md): the Iris brand (palette, Cinzel display type, emblem,
  illustrations) and the Iris-only component accents.
- [THEMES.md](app/src/main/java/io/wutz/apollo/theme/THEMES.md): theme implementation and extension guide.

Kotlin sources are authoritative for implemented token values and component APIs.
Use this document for intent; investigate and report conflicts rather than assuming
that either stale prose or an existing deviation grants permission to change behavior.

## Token source map

Use semantic Kotlin tokens, not copied hex values or a parallel web/CSS token set.
Android layout dimensions use `dp`; text sizes, line heights, and tracking use `sp`.

| Concern | Authoritative source |
| --- | --- |
| Presets and mode selection | [ThemeRegistry.kt](app/src/main/java/io/wutz/apollo/theme/ThemeRegistry.kt), [Theme.kt](app/src/main/java/io/wutz/apollo/theme/Theme.kt) |
| Material slot mapping | [PaletteTemplate.kt](app/src/main/java/io/wutz/apollo/theme/PaletteTemplate.kt) |
| Palette values | [presets/](app/src/main/java/io/wutz/apollo/theme/presets/) |
| Semantic status model | [HermesStatusColors.kt](app/src/main/java/io/wutz/apollo/theme/HermesStatusColors.kt) |
| Terminal, code, and diff colors | [Color.kt](app/src/main/java/io/wutz/apollo/theme/Color.kt) |
| Typography | [Type.kt](app/src/main/java/io/wutz/apollo/theme/Type.kt), [IrisType.kt](app/src/main/java/io/wutz/apollo/theme/IrisType.kt) (Cinzel display styles) |
| Spacing and shapes | [Spacing.kt](app/src/main/java/io/wutz/apollo/theme/Spacing.kt), [Shapes.kt](app/src/main/java/io/wutz/apollo/theme/Shapes.kt) |
| Motion | [Motion.kt](app/src/main/java/io/wutz/apollo/theme/Motion.kt) |

## Overview
Iris (`io.wutz.apollo`, started as a fork of Hermes Mobile, see [ORIGIN.md](ORIGIN.md)) is a native Android client for the Hermes Agent platform. Prioritize useful information density, clear touch interactions, and timely, honest feedback over decorative visual noise. Density must not compromise accessibility.

The visual language follows Material 3 guidelines strictly adapted for developer utilities:
- **Tone**: Technical, focused, utilitarian, crisp.
- **Form Factors**: Verify changed layouts at narrow phone widths and larger window sizes; Navigation 3 alone does not establish adaptive-layout support.
- **Core Principle**: Zero fluff. Fast render cycles, explicit states, flat surfaces, and zero visual ambiguity.

## Colors
The app supports 8 built-in presets: `Iris` (the default: true black in dark mode, pure white in light mode, with a neutral accent (white-grey in dark mode, granite in light mode) and a pastel purple menu highlight, colorful accents or a user-chosen one, see [docs/BRANDING.md](docs/BRANDING.md)), `Default/Slate`, `Monochrome`, `Gruvbox`, `Catppuccin`, `AMOLED`, `Nord` and `Garnet`, plus optional Android 12+ wallpaper theming. The app starts in dark mode. `Theme.kt` selects the preset; `PaletteTemplate.kt` maps its colors to Material slots. AMOLED is dark-only; light mode falls back to Default.

1. **Surfaces**:
   - `MaterialTheme.colorScheme.background`: Main canvas and full-bleed chat background.
   - `surface` and `surfaceContainer*`: Use the existing component's semantic surface tier for bars, panels, cards, and sheets.
   - Pair surfaces with their corresponding foreground tokens; do not assume Default Dark values apply to light or dynamic themes.
2. **Accents & Tints**:
   - Primary accent is reserved for interactive controls, user bubbles, selected drawer icons, and active tabs. In the Iris preset, user bubbles use the accent `primaryContainer` with an accent hairline instead (see Components).
   - Iris accent (`theme/IrisAccents.kt`, `theme/THEMES.md`): by default ("Neutral") one neutral accent everywhere, white-grey in dark mode and granite in light mode, and the selected drawer destination in pastel purple, inset by 12dp. "Colorful" assigns cyan, yellow, purple, green and orange round-robin to the drawer destinations (Chat is grey) through `AccentScope`; "Custom" uses one hue from the rainbow slider in Settings → Appearance. Drawer icons stay grey in every mode. Use `MaterialTheme.colorScheme` roles only; never hardcode an accent or assume the primary is the same on every screen.
   - Iris light mode is pure white on every surface tier except `surfaceContainerHighest`/`surfaceVariant` (`#F0F0F0`, default cards, filled fields, switch tracks). Separate cards, fields and panels with `outlineVariant` hairlines or `outline` borders, not tinted fills. A `Card`/`Surface` filled with a white tier takes `border = flatCardBorder(<fill>)` (`theme/FlatCardBorder.kt`), which draws the 1 dp `outlineVariant` hairline in light Iris only. Content on an Iris `primaryContainer` (a vivid fill in light mode) uses `onPrimaryContainer`.
   - A selected navigation drawer item shows its icon and label in the content color of its fill (`onPrimaryContainer`, or the dark content color of the pastel purple); unselected icons are `onSurfaceVariant` grey, never tinted.
3. **Semantic Status Colors (`HermesStatusColors`)**:
   - Access semantic status colors through `LocalHermesStatusColors.current`, including when dynamic Material colors are active. Do not substitute Material accent colors for success/warning/error/info.
   - Pair status colors with icons or labels; color alone is insufficient, especially in Monochrome and AMOLED.
   - Every preset must explicitly define `onErrorContainer`. Apply the accessibility contrast requirements below to the actual foreground/background pair.

## Typography
- **UI Fonts**: `FontFamily.Default`, using Material typography roles. Do not assume a particular system font on every device.
- **Display face (Iris preset only)**: the bundled Cinzel (`theme/IrisType.kt`, SIL OFL 1.1) replaces the `display*` styles and the wordmark. Use it only for brand surfaces (wordmark, hero titles), never for body, chat or code.
- **Code & Logs**: `FontFamily.Monospace`; do not promise JetBrains Mono or another named face without a bundled font and explicit wiring.
- **Scale Discipline (`Type.kt`)**:
  - Screen titles: `20sp` (`title-large`) with 0.1sp tracking.
  - Card headings: `16sp` (`title-medium`) with 0.15sp tracking.
  - Chat content: `16sp` (`body-large`) with 24sp line-height for readability.
  - Metadata & Subtitles: `14sp` (`body-medium`) or `12sp` (`body-small` / `label-medium`).
  - Hero stats & Display numbers: `44sp` (`display-large`) down to `30sp` (`display-small`).

## Layout
- **Scaffolding (`HermesScaffold`)**:
  - Use the shared scaffold's top bar and supported action slots; do not duplicate its insets or hardcode a parallel top-bar height.
  - **No Floating Action Buttons (FABs)**: Primary triggers live in the top-bar actions or fixed bottom composer docks.
  - **Content width**: the scaffold centers its content in a column of at most 840dp (`maxContentWidth`), like the chat, so cards and lists keep a readable line length on tablets and unfolded foldables. Opt out with `Dp.Unspecified` only for layouts that need the full width (the Kanban board's side-by-side columns, Logs) or that cap themselves (Chat).
  - **Scaffold Padding Rule**: Do not reapply the supplied `paddingValues` inside the content lambda — the scaffold already handles insets. This includes loading, error, and empty branches. Content-specific spacing is separate from scaffold insets.
- **Spacing Scale (`Spacing.kt`)**:
  - `xs: 2dp`: Hairline gaps, micro dividers.
  - `sm: 6dp`: Default inner padding, icon-to-text gap.
  - `md: 12dp`: Card content, screen edge, section gaps.
  - `lg: 18dp`: Hero spacing, between major sections.
  - `xl: 24dp`: Full-feature spacing, large section break.
  - `xxl: 36dp`: Maximum outer margin.
- **Controls & Navigation**:
  - Horizontal chip bars must be single-row with `horizontalScroll()`. Never stack chips vertically into multi-row wraps.
  - Dropdown pickers take precedence over cycle buttons to ensure all options are discoverable in one tap.

## Elevation & Depth
- **Elevation Language**: Surface luminance layering (`surfaceContainer` tiers) and restrained `dp` borders (`outline` / `outlineVariant`) replace heavy drop shadows.
- **Flat Surface Rule**:
  - Chat background is flat `colorScheme.background`.
  - User message bubbles use solid `colorScheme.primary` (no multi-color gradients). The Iris preset uses the accent `primaryContainer` with a 1dp accent hairline instead.
  - Shimmer effects (`StateViews.kt`) are used strictly as animated loading states, never as static background decorations.

## Shapes
- **Corner Radii Hierarchy (`Shapes.kt`)**:
  - Corners are nearly square (owner request 2026-12-24): `extraSmall` `2dp`, `small` `3dp`, `medium` and `large` `4dp`, `extraLarge` `6dp`.
  - Use the tokens, not literal radii, and import `Button`, `FilledTonalButton`, `OutlinedButton` and `TextButton` from `ui/common/HermesButtons.kt`: Material draws its own as pills. `SmallCornersTest` checks both.
  - Only status dots, avatars, color swatches, switches, radio buttons and slider thumbs are round.

## Components
- **Top App Bar**: Flat surface; reuse `HermesScaffold` and its supported slots instead of duplicating dimensions or controls.
- **Chat Timeline**:
  - **User Bubbles**: Right-aligned, solid primary fill, high-contrast text (`onPrimary`). Iris preset: accent `primaryContainer` fill, `onPrimaryContainer` text and a 1dp accent hairline (`ui/chat/UserBubble.kt`).
  - **Assistant Content**: Preserve the active renderer's layout. Full-bleed prose renders on the chat background; do not force every assistant message into a filled card. Reuse the existing Markdown renderer.
  - **Tool Bubbles**: Expandable rows with tool vector icon, execution state indicator, parameter summary, and full payload bottom sheet. Iris preset: a 2dp accent edge that brightens while the tool runs (`ui/chat/ToolBubble.kt`).
- **Action & Filter Chips**:
  - Must represent real system state (e.g., active model, selected profile, filter criteria).
  - Active chips: `primaryContainer` fill with `onPrimaryContainer` text/icon.
  - Inactive chips: Use the component's Material surface and foreground tokens.
  - Disabled controls: Use the component's disabled styling and semantics; do not treat a single alpha as a universal contract.
- **Dialogs & Bottom Sheets**:
  - Standard CRUD flows must provide all 4 operations (Create, Read, Update, Delete) with confirmation gates for destructive actions.
  - Every managed resource must have a discoverable navigation surface in the UI.

## Do's and Don'ts

### Do's
- **DO** use vector icons for app-owned controls and status indicators, reusing existing Material icons or project vector assets.
- **DO** use `Icons.AutoMirrored.Filled.*` for directional icons (`ArrowBack`, `Send`, `VolumeUp`, `MenuBook`).
- **DO** verify contrast for the actual foreground/background pairs under the accessibility requirements below.
- **DO** use Android string `<plurals>` for count labels (`1 agent` vs `2 agents`).
- **DO** grey out disabled controls (`enabled = false`) visibly.
- **DO** ensure every created resource has a discoverable UI list or navigation tab.

### Don'ts
- **DON'T** use emoji glyphs as app-owned status icons or controls; use vectors. This does not prohibit emoji in user/assistant messages or other user-authored content.
- **DON'T** use Floating Action Buttons (FABs); anchor actions in top bars or fixed docks.
- **DON'T** apply `Modifier.padding(paddingValues)` inside `HermesScaffold` content lambdas.
- **DON'T** use gradient backgrounds on chat surfaces or message bubbles.
- **DON'T** create multi-layer nested cards or unnecessary decorative borders.
- **DON'T** use cycle buttons where a dropdown menu provides immediate option visibility.

## Accessibility and verification requirements

These are requirements for UI work, not a declaration that the entire app has
passed an accessibility audit.

- **Touch targets**: Interactive targets must be at least `48dp` in each dimension. A smaller visible icon is fine when its actual hit target meets this requirement.
- **Text scaling**: Use `sp` and semantic typography. Exercise larger system font/display sizes; essential labels, values, and actions must remain readable and reachable rather than clipped into fixed-height containers.
- **TalkBack**: Give meaningful images and icon-only actions localized labels. Decorative icons use `contentDescription = null`; avoid announcing the same label twice. Verify focus order and state announcements in the changed flow.
- **RTL**: Use start/end spacing and auto-mirrored directional icons where appropriate. Check Arabic layout, mixed-direction text, and action order; do not mirror non-directional icons arbitrarily.
- **Contrast**: Target at least `4.5:1` for normal text, `3:1` for large text, and `3:1` for meaningful non-text indicators/control boundaries against adjacent colors. This is not a blanket requirement that every decorative container contrast with every other container by `3:1`.
- **Themes**: Check relevant light/dark presets and dynamic colors. Do not rely on color alone to convey selection, failure, or success.
- **Narrow layouts**: Check long localized labels, keyboard-open states, and scrolling at small widths; density must not hide essential actions.

[ThemePaletteTest.kt](app/src/test/java/io/wutz/apollo/theme/ThemePaletteTest.kt)
guards normal-text slot pairs, full-bleed prose/header contrast, complete Material
role mapping, registry coverage, fixed-role mode invariance, and theme-mode invariants.
[ThemeComponentContrastTest.kt](app/src/test/java/io/wutz/apollo/theme/ThemeComponentContrastTest.kt)
and the instrumented component gallery also guard enabled Material control states.
Those tests are useful but do not establish contrast or accessibility
compliance for every rendered component, alpha blend, or dynamic palette.
Record device/emulator steps and observed results for changed UI; explicitly name
any gate that could not be verified.
