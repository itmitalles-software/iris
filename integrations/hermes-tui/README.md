# Iris skin for the Hermes TUI

`iris.yaml` gives the Hermes Agent terminal UI the Iris identity: the winged
head under the seven-band rainbow as the start screen, the `IRIS` wordmark in
the same seven colours, and a palette built from those band colours on true
black. The code highlighting uses the band colours as well: strings orange,
numbers yellow, keywords blue, comments green.

The file is generated. Change `scripts/brand/generate_tui_art.py`, then run it
(needs numpy, Pillow and CairoSVG); do not edit the YAML by hand:

```sh
python3 scripts/brand/generate_tui_art.py            # writes integrations/hermes-tui/iris.yaml
python3 scripts/brand/generate_tui_art.py --preview /tmp/iris-sizes.png
python3 scripts/brand/generate_tui_art.py --palette soft --out ~/.hermes/skins/iris-soft.yaml
```

## Install

```sh
cp integrations/hermes-tui/iris.yaml ~/.hermes/skins/iris.yaml
hermes config set display.skin iris
```

The start screen needs the TUI extensions below. Stock Hermes still takes the
palette, but shows its own banner layout and cannot draw the two-colour cells.

## Terminal requirements

Every cell of the picture is a block, sextant, octant or wedge character from
Unicode's "Symbols for Legacy Computing" (and its Supplement, Unicode 16).
kitty draws them itself, pixel-exact; a terminal that takes them from a font
needs one that has them and shows empty boxes otherwise. The pictures are made
for a cell of 8 × 20 pixels (Ubuntu Sans Mono 11 in kitty), so the arch is
round there and a little oval in a terminal with another cell shape.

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
| `branding.banner_style: emblem` | No wordmark banner above the session panel. The panel shows the largest picture that fits next to the session info, and `banner_logo` as wordmark, centred over the info column. |
| `banner_hero`, `branding.hero_medium`, `branding.hero_compact` | The picture in three sizes (here 44×19, 36×16 and 28×12 cells). |
| `[#RRGGBB on #RRGGBB]…[/]` | A colour run with a background, several runs per row. Cells with two colours need both. The classic CLI renders the same markup through Rich. |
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
| 26 rows or more, 86 columns or more | 44×19 picture beside the info; the tool list opens from 32 rows |
| 23–25 rows, 78 columns or more | 36×16 picture |
| 19–22 rows, 70 columns or more | 28×12 picture |
| too narrow for that, but tall | picture above the info (from 34, 31 or 27 rows) |
| 16 rows or more | wordmark and info, no picture |
| smaller | info only, the name in the seven colours |

Rendered from the real TUI at 140×40, 140×29, 100×30, 80×23 and 60×20.

## How the picture is made

The script draws the emblem on a grid of 2 × 4 sub-pixels per cell. The head is
sampled from `docs/brand/iris-logo-master.svg` and drawn solid in near-white
(`#F8F5EF`, `#DCD8CF` for the shaded cells); the dark engraving lines stay open.
Braille dots would never read as white, since a dot covers a fifth of its cell.

The rainbow is not sampled: the script measures it in the SVG (centre, radius,
where the feet end) and draws seven bands of the logo's proportions. Each cell
is then fitted pixel by pixel against the characters kitty draws (blocks,
sextants, octants and the diagonal wedges) with every colour taken from the
palette, so edges follow the arc instead of stepping in whole octants.
`scripts/brand/kitty_cells.json` holds kitty's own bitmaps of those characters
for an 8 × 20 cell. Regenerate it, for another kitty version or cell size, with
`scripts/brand/dump_kitty_cells.py` (run inside kitty's Python, see the file).

The wordmark is the same octant grid, two rows high and 15 cells wide, with the
colours running red to violet from left to right.

## Palette

The seven colours are saturated versions of the emblem's band hues, one palette
for the rainbow, the wordmark, the interface and the code highlighting.

| Colour | Hex | Used for |
| --- | --- | --- |
| Red | `#E5565B` | errors, critical status |
| Orange | `#F59A45` | prompt, warnings, strings |
| Yellow | `#F4CB4B` | accent: model name, section headings, numbers |
| Green | `#8CC665` | tools, success, comments |
| Teal | `#43C0B4` | labels, response border |
| Blue | `#5B9CF0` | borders, input rule, keywords |
| Violet | `#A47CE0` | session id |

Text is marble `#ECE8E1`, secondary text stone `#A8A49C`, selection a dark
blue `#1F2B3A`. Diff colours keep their meaning and are not taken from the
rainbow.

Other palettes are one flag away, each as a skin of its own name
(`iris-soft`, `iris-logo`, `iris-code`; switch at runtime with `/skin <name>`):

| `--palette` | Colours |
| --- | --- |
| `iris` (default) | the saturated hues above |
| `soft` | the highlight tone of each engraved band in the emblem |
| `logo` | the flat colours of the logo image |
| `code` | the colours of the code blocks in the Iris app (VS Code Dark+) |
