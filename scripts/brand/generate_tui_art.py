#!/usr/bin/env python3
"""Generate the Iris skin for the Hermes TUI from the emblem.

Output (path relative to the repository root):
  integrations/hermes-tui/iris.yaml

The winged head is sampled from docs/brand/iris-logo-master.svg into braille
dots (2 x 4 per cell). The rainbow is redrawn from its measured geometry as
seven solid half-block bands, one terminal colour per band, so every band
stays separate at sizes where a plain downscale would blend them. The
wordmark uses the same half blocks and the same seven colours, and the skin
palette is built from them as well. Requires Pillow and CairoSVG:

    python3 scripts/brand/generate_tui_art.py

Internally a picture is a list of rows; a row is a list of (char, fg, bg) cells.
"""

from __future__ import annotations

import argparse
import math
import re
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parents[2]
MASTER = ROOT / "docs/brand/iris-logo-master.svg"
SKIN = ROOT / "integrations/hermes-tui/iris.yaml"

# Highlight tone of each engraved band in the emblem, inner to outer.
BANDS = ["#C65A60", "#E5945F", "#EAC268", "#9EB682", "#84BCBD", "#869DB9", "#B68CB0"]
MARBLE = "#ECE8E1"
STONE = "#A8A49C"

BRAILLE_BITS = ((0x01, 0x08), (0x02, 0x10), (0x04, 0x20), (0x40, 0x80))


def render_layers(master: Path, size: int = 1080) -> tuple[Image.Image, Image.Image]:
    """Head and rainbow of the master SVG as separate RGBA images."""
    import io

    import cairosvg

    svg = master.read_text(encoding="utf-8")
    paths = re.findall(r"<path\b[^>]*?/>", svg, flags=re.S)
    layers = []
    for keep_rainbow in (False, True):
        doc = svg
        for path in paths:
            if ('data-layer="rainbow"' in path) != keep_rainbow:
                doc = doc.replace(path, "", 1)
        png = cairosvg.svg2png(bytestring=doc.encode(), output_width=size, output_height=size)
        layers.append(Image.open(io.BytesIO(png)).convert("RGBA"))
    return layers[0], layers[1]


def measure(head: Image.Image, rainbow: Image.Image) -> dict:
    """Bounding box of the emblem and the rainbow's centre, radius and feet."""
    hb = head.getchannel("A").point(lambda a: 255 if a > 128 else 0).getbbox()
    rb = rainbow.getchannel("A").point(lambda a: 255 if a > 128 else 0).getbbox()
    radius = (rb[2] - rb[0]) / 2
    return {
        "box": (min(hb[0], rb[0]), min(hb[1], rb[1]), max(hb[2], rb[2]), max(hb[3], rb[3])),
        "cx": (rb[0] + rb[2]) / 2,
        "cy": rb[1] + radius,
        "radius": radius,
        "feet": rb[3] - (rb[1] + radius),
    }


def head_layers(head: Image.Image) -> tuple[Image.Image, Image.Image]:
    """Premultiplied luminance and coverage of the head."""
    cov = head.getchannel("A")
    lum = Image.composite(head.convert("L"), Image.new("L", head.size, 0), cov)
    return lum, cov


def build(head: Image.Image, rainbow: Image.Image, width: int, threshold: float = 0.74,
          head_cover: float = 0.30) -> list[list[tuple[str, str, str]]]:
    """The emblem `width` cells wide.

    A dot is lit where the head is brighter than `threshold`; the high value
    keeps the engraved lines open instead of filling the head solid. A cell
    belongs to the head once it covers `head_cover` of it. Each rainbow band
    is one half-block pixel thick.
    """
    m = measure(head, rainbow)
    x0, y0, x1, y1 = m["box"]
    scale = width / (x1 - x0)                      # source px -> half-block px
    rows = math.ceil((y1 - y0) * scale / 2)

    lum, cov = head_layers(head)
    dots = (width * 2, rows * 4)
    box = (x0, y0, x0 + width / scale, y0 + rows * 2 / scale)
    lum_d = lum.resize(dots, Image.BOX, box=box).load()
    cov_d = cov.resize(dots, Image.BOX, box=box).load()

    cx, cy = (m["cx"] - x0) * scale, (m["cy"] - y0) * scale
    outer = m["radius"] * scale
    feet = m["feet"] * scale

    def band(px_x: int, px_y: int) -> str | None:
        dx, dy = px_x + 0.5 - cx, px_y + 0.5 - cy
        if dy > feet:
            return None
        depth = outer - math.hypot(dx, dy)
        if depth < 0:
            return None
        return BANDS[6 - int(depth)] if depth < 7 else None

    art = []
    for j in range(rows):
        row = []
        for i in range(width):
            cover = sum(cov_d[i * 2 + dx, j * 4 + dy] for dy in range(4) for dx in range(2)) / (8 * 255)
            if cover >= head_cover:
                bits, light = 0, 0.0
                for dy in range(4):
                    for dx in range(2):
                        c = cov_d[i * 2 + dx, j * 4 + dy] / 255
                        v = lum_d[i * 2 + dx, j * 4 + dy] / 255
                        light += v
                        if c > 0.5 and v >= threshold:
                            bits |= BRAILLE_BITS[dy][dx]
                tone = MARBLE if light / 8 >= 0.62 else STONE
                row.append((chr(0x2800 + bits), tone, "") if bits else (" ", "", ""))
                continue
            top, bottom = band(i, j * 2), band(i, j * 2 + 1)
            if cover > 0.04:       # keep a dark rim between head and rainbow
                top = bottom = None
            if top and bottom:
                row.append(("█", top, "") if top == bottom else ("▀", top, bottom))
            elif top:
                row.append(("▀", top, ""))
            elif bottom:
                row.append(("▄", bottom, ""))
            else:
                row.append((" ", "", ""))
        art.append(row)
    while art and all(c[0] == " " for c in art[-1]):
        art.pop()
    return art


def to_markup(art: list[list[tuple[str, str, str]]]) -> str:
    """Rich markup, one line per row, a tag per run of equally styled cells."""
    lines = []
    for row in art:
        out, run, style = [], "", None
        for ch, fg, bg in row:
            key = (fg, bg) if ch != " " else (None, None)
            if key != style:
                if run:
                    out.append(_tag(run, style))
                run, style = "", key
            run += "\u2800" if ch == " " else ch
        if run:
            out.append(_tag(run, style))
        lines.append("".join(out))
    return "\n".join(lines)


def _tag(run: str, style: tuple) -> str:
    fg, bg = style
    if not fg:
        return run
    return f"[{fg} on {bg}]{run}[/]" if bg else f"[{fg}]{run}[/]"


def preview(art: list[list[tuple[str, str, str]]], path: Path, cell: tuple[int, int] = (10, 22)) -> None:
    """Draw the cells the way a terminal does, for a quick look without a terminal."""
    from PIL import ImageDraw

    cw, ch = cell
    img = Image.new("RGB", (cw * len(art[0]) + 2 * cw, ch * len(art) + ch), "#000000")
    d = ImageDraw.Draw(img)
    for j, row in enumerate(art):
        for i, (c, fg, bg) in enumerate(row):
            x, y = cw + i * cw, ch // 2 + j * ch
            if c == "█":
                d.rectangle((x, y, x + cw - 1, y + ch - 1), fill=fg)
            elif c == "▀":
                if bg:
                    d.rectangle((x, y, x + cw - 1, y + ch - 1), fill=bg)
                d.rectangle((x, y, x + cw - 1, y + ch // 2 - 1), fill=fg)
            elif c == "▄":
                d.rectangle((x, y + ch // 2, x + cw - 1, y + ch - 1), fill=fg)
            elif c != " ":
                bits = ord(c) - 0x2800
                for dy in range(4):
                    for dx in range(2):
                        if bits & BRAILLE_BITS[dy][dx]:
                            px = x + cw * (dx * 2 + 1) / 4
                            py = y + ch * (dy * 2 + 1) / 8
                            r = cw * 0.17
                            d.ellipse((px - r, py - r, px + r, py + r), fill=fg)
    img.save(path)


# ── Wordmark ─────────────────────────────────────────────────────────

# Seven pixel rows per letter, one rainbow band per row: violet on top like the
# outer band of the arc, red at the foot. Drawn with the same half blocks.
LETTERS = {
    "I": ("######", "..##..", "..##..", "..##..", "..##..", "..##..", "######"),
    "R": ("#####.", "##..##", "##..##", "#####.", "##.##.", "##..##", "##..##"),
    "S": (".#####", "##....", "##....", ".####.", "....##", "....##", "#####."),
}


def wordmark(gap: int = 2) -> list[list[tuple[str, str, str]]]:
    """IRIS as striped pixel capitals, four cell rows high."""
    pixel_rows = [(" " * gap).join(LETTERS[letter][r].replace(".", " ") for letter in "IRIS") for r in range(7)]
    pixel_rows.append(" " * len(pixel_rows[0]))
    stripes = BANDS[::-1] + [""]
    rows = []
    for j in range(0, 8, 2):
        row = []
        for top, bottom in zip(pixel_rows[j], pixel_rows[j + 1]):
            if top != " " and bottom != " ":
                row.append(("▀", stripes[j], stripes[j + 1]))
            elif top != " ":
                row.append(("▀", stripes[j], ""))
            elif bottom != " ":
                row.append(("▄", stripes[j + 1], ""))
            else:
                row.append((" ", "", ""))
        rows.append(row)
    return rows


# ── Skin ─────────────────────────────────────────────────────────────

RED, ORANGE, YELLOW, GREEN, TEAL, BLUE, VIOLET = BANDS

COLORS = {
    "background": "#000000",
    "ui_accent": YELLOW,
    "banner_accent": YELLOW,
    "ui_primary": MARBLE,
    "banner_title": MARBLE,
    "ui_text": MARBLE,
    "banner_text": MARBLE,
    "ui_label": TEAL,
    "banner_dim": STONE,
    "banner_border": BLUE,
    "ui_border": BLUE,
    "ui_tool": GREEN,
    "ui_thinking": STONE,
    "ui_ok": GREEN,
    "ui_warn": ORANGE,
    "ui_error": RED,
    "prompt": ORANGE,
    "input_rule": BLUE,
    "response_border": TEAL,
    "status_bar_bg": "#0B0B0D",
    "status_bar_text": MARBLE,
    "status_bar_strong": TEAL,
    "status_bar_dim": STONE,
    "status_bar_good": GREEN,
    "status_bar_warn": YELLOW,
    "status_bar_bad": ORANGE,
    "status_bar_critical": RED,
    "session_label": TEAL,
    "session_border": VIOLET,
    "completion_menu_bg": "#17171B",
    "completion_menu_current_bg": "#1F2B3A",
    "completion_menu_meta_bg": "#0B0B0D",
    "completion_menu_meta_current_bg": "#1F2B3A",
    "selection_bg": "#1F2B3A",
    "shell_dollar": TEAL,
    "voice_status_bg": "#17171B",
    "syntax_string": ORANGE,
    "syntax_number": YELLOW,
    "syntax_keyword": BLUE,
    "syntax_comment": "#708857",
    "diff_added": "#092114",
    "diff_removed": "#260E0E",
    "diff_added_word": "#8FE3A2",
    "diff_removed_word": "#3D1414",
}

BRANDING = {
    "agent_name": "Hermes · Iris",
    "prompt_symbol": "❯",
    "help_header": "Iris · Commands",
    "welcome": "Hermes · Iris — ready.",
    "goodbye": "Session ended.",
    "response_label": "Hermes · Iris",
}

# Skin field -> width in cells. The TUI shows the largest one that fits.
SIZES = {"banner_hero": 44, "hero_medium": 36, "hero_compact": 28}


def _block(key: str, text: str, indent: str) -> str:
    body = "\n".join(f"{indent}  {line}" for line in text.split("\n"))
    return f"{indent}{key}: |-\n{body}\n"


def skin_yaml(master: Path) -> str:
    head, rainbow = render_layers(master)
    arts = {key: to_markup(build(head, rainbow, width)) for key, width in SIZES.items()}
    out = [
        "# Generated by scripts/brand/generate_tui_art.py from docs/brand/iris-logo-master.svg.",
        "# Do not edit by hand; change the script and regenerate.",
        "name: iris",
        "description: Iris — winged head under the seven-band rainbow, its colours on true black",
        "colors:",
    ]
    out += [f"  {key}: '{value}'" for key, value in COLORS.items()]
    text = "\n".join(out) + "\nbranding:\n"
    text += "  banner_style: emblem\n  background_animation: ascii-dots\n"
    text += f"  accent_gradient: \"{','.join(BANDS)}\"\n"
    text += _block("hero_medium", arts["hero_medium"], "  ")
    text += _block("hero_compact", arts["hero_compact"], "  ")
    text += "".join(f"  {key}: {value}\n" for key, value in BRANDING.items())
    text += "tool_prefix: │\n"
    text += _block("banner_logo", to_markup(wordmark()), "")
    text += _block("banner_hero", arts["banner_hero"], "")
    return text


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--master", type=Path, default=MASTER, help="emblem SVG with data-layer=\"rainbow\" paths")
    ap.add_argument("--out", type=Path, default=SKIN, help="skin YAML to write")
    ap.add_argument("--preview", type=Path, help="also draw the three sizes into this PNG")
    args = ap.parse_args()
    args.out.write_text(skin_yaml(args.master), encoding="utf-8")
    print(f"wrote {args.out}")
    if args.preview:
        head, rainbow = render_layers(args.master)
        sheets = []
        for width in SIZES.values():
            tmp = args.preview.with_suffix(f".{width}.png")
            preview(build(head, rainbow, width), tmp)
            sheets.append(Image.open(tmp).copy())
            tmp.unlink()
        sheet = Image.new("RGB", (sum(s.width for s in sheets), max(s.height for s in sheets)), "#000000")
        x = 0
        for s in sheets:
            sheet.paste(s, (x, 0))
            x += s.width
        sheet.save(args.preview)


if __name__ == "__main__":
    main()
