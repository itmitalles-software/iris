# Iris skin for the Hermes TUI

`iris.yaml` gives the Hermes Agent terminal UI the Iris identity: the winged
head under the seven-band rainbow as the start screen, the `IRIS` wordmark in
the same seven stripes, and a palette built from those band colours on true
black.

The file is generated. Change `scripts/brand/generate_tui_art.py`, then run it
(needs Pillow and CairoSVG); do not edit the YAML by hand:

```sh
python3 scripts/brand/generate_tui_art.py            # writes integrations/hermes-tui/iris.yaml
python3 scripts/brand/generate_tui_art.py --preview /tmp/iris-sizes.png
```

## Install

```sh
cp integrations/hermes-tui/iris.yaml ~/.hermes/skins/iris.yaml
hermes config set display.skin iris
```

The start screen needs the TUI extensions below. Stock Hermes still takes the
palette, but shows its own banner layout and cannot draw the two-colour cells.

## TUI extensions

`hermes-agent-tui.patch` holds the local additions to a Hermes Agent checkout
(`ui-tui/src` and `apps/shared/src/skin.ts`). It was taken against the owner's
checkout, which carries the ASCII background commits on top of upstream, so
after a Hermes update it may need a three-way apply:

```sh
cd ~/.hermes/hermes-agent
git apply --3way /path/to/iris/integrations/hermes-tui/hermes-agent-tui.patch
cd ui-tui && npx vitest run src/__tests__/emblemBanner.test.tsx
```

Hermes rebuilds the TUI on the next start when its sources changed. Restart a
running TUI once to load new frontend code; later palette edits apply live.

The patch adds these optional skin fields. A skin that does not set them
renders as before.

| Field | Effect |
| --- | --- |
| `branding.banner_style: emblem` | No wordmark banner above the session panel. The panel shows the largest picture that fits next to the session info, `banner_logo` as wordmark on top of the info column. |
| `banner_hero`, `branding.hero_medium`, `branding.hero_compact` | The picture in three sizes (here 44×24, 36×20 and 28×15 cells). |
| `[#RRGGBB on #RRGGBB]…[/]` | A colour run with a background, several runs per row. Half-block pictures need both. The classic CLI renders the same markup through Rich. |
| `branding.accent_gradient` | 2–8 colour stops for the background dots and the text-only brand name. |
| `branding.background_animation` | `ascii-dots`, `static`, or omitted for none. |

## Which picture a terminal gets

Rows count as well as columns, because a picture that pushes the composer off
screen is worse than none. Beside the picture the TUI needs seven more rows
(panel border, top padding, the transcript's bottom spacer, status line and
composer) and 30 columns for the session info; the panel itself is four
columns narrower than the terminal.

| Terminal | Start screen |
| --- | --- |
| 31 rows or more, 86 columns or more | 44×24 picture beside the info; the tool list opens from 34 rows |
| 27–30 rows, 78 columns or more | 36×20 picture |
| 22–26 rows, 70 columns or more | 28×15 picture |
| too narrow for that, but tall | picture above the info |
| 18 rows or more | wordmark and info, no picture |
| smaller | info only, the name in the seven colours |

Measured in the real TUI at 80×23, 80×21, 100×32, 60×20 and 140×40.

## How the picture is made

The head is sampled from `docs/brand/iris-logo-master.svg` into braille dots,
2 × 4 per cell, in marble white with stone grey for the shaded cells. A plain
downscale would blend the rainbow into two or three colours, since a braille
cell has one colour. The script therefore measures the rainbow in the SVG
(centre, radius, where the feet end) and redraws it with half blocks, one
half-block pixel per band, so all seven bands stay apart even at 28 cells.

## Palette

The seven colours are the highlight tone of each engraved band in the emblem.

| Colour | Hex | Used for |
| --- | --- | --- |
| Red | `#C65A60` | errors, critical status |
| Orange | `#E5945F` | prompt, warnings, strings |
| Yellow | `#EAC268` | accent: model name, section headings, numbers |
| Green | `#9EB682` | tools, success |
| Teal | `#84BCBD` | labels, response border |
| Blue | `#869DB9` | borders, input rule, keywords |
| Violet | `#B68CB0` | session id |

Text is marble `#ECE8E1`, secondary text stone `#A8A49C`, selection a dark
blue `#1F2B3A`. Diff colours keep their meaning and are not taken from the
rainbow.
