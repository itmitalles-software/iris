#!/usr/bin/env python3
"""Generate the Iris skin for the Hermes TUI from the emblem.

Output (path relative to the repository root):
  integrations/hermes-tui/iris.yaml

The winged head is sampled from docs/brand/iris-logo-master.svg onto a grid of
2 x 4 sub-pixels per cell and drawn solid in near-white. The rainbow is redrawn
from its measured geometry as seven bands and fitted, cell by cell, to the
block, sextant, octant and wedge characters that kitty draws itself
(kitty_cells.json), with every colour taken from the palette. The wordmark uses
the octants and the same seven colours, and the skin palette is built from them
as well, so the code highlighting shows exactly the band colours.

These characters (Unicode "Symbols for Legacy Computing" and its Supplement)
need a terminal that draws them itself, such as kitty. Requires numpy, Pillow
and CairoSVG:

    python3 scripts/brand/generate_tui_art.py

Internally a picture is a list of rows; a row is a list of (char, fg, bg) cells.
"""

from __future__ import annotations

import argparse
import base64
import io
import json
import math
import re
import zlib
from pathlib import Path

import numpy as np
from PIL import Image

ROOT = Path(__file__).resolve().parents[2]
MASTER = ROOT / "docs/brand/iris-logo-master.svg"
SKIN = ROOT / "integrations/hermes-tui/iris.yaml"

# A terminal cell is 8 x 20 px in the owner's kitty (Ubuntu Sans Mono 11). The
# pictures are drawn for it, so the arch stays round on that screen.
CELL_W, CELL_H = 8, 20
CELL_ASPECT = CELL_W / CELL_H
# kitty's own bitmaps of the characters below, made by dump_kitty_cells.py.
KITTY_CELLS = Path(__file__).with_name("kitty_cells.json")

# Character for every pattern of a 2 x 4 cell. Bit (row * 2 + column) of the
# index is lit; entry 0 is blank. Block Elements where one exists, otherwise
# the octants, exactly as kitty 0.49 draws them.
CELLS = (
    0x0020, 0x1CEA8, 0x1CEAB, 0x1FB82, 0x1CD00, 0x2598, 0x1CD01, 0x1CD02,
    0x1CD03, 0x1CD04, 0x259D, 0x1CD05, 0x1CD06, 0x1CD07, 0x1CD08, 0x2580,
    0x1CD09, 0x1CD0A, 0x1CD0B, 0x1CD0C, 0x1FBE6, 0x1CD0D, 0x1CD0E, 0x1CD0F,
    0x1CD10, 0x1CD11, 0x1CD12, 0x1CD13, 0x1CD14, 0x1CD15, 0x1CD16, 0x1CD17,
    0x1CD18, 0x1CD19, 0x1CD1A, 0x1CD1B, 0x1CD1C, 0x1CD1D, 0x1CD1E, 0x1CD1F,
    0x1FBE7, 0x1CD20, 0x1CD21, 0x1CD22, 0x1CD23, 0x1CD24, 0x1CD25, 0x1CD26,
    0x1CD27, 0x1CD28, 0x1CD29, 0x1CD2A, 0x1CD2B, 0x1CD2C, 0x1CD2D, 0x1CD2E,
    0x1CD2F, 0x1CD30, 0x1CD31, 0x1CD32, 0x1CD33, 0x1CD34, 0x1CD35, 0x1FB85,
    0x1CEA3, 0x1CD36, 0x1CD37, 0x1CD38, 0x1CD39, 0x1CD3A, 0x1CD3B, 0x1CD3C,
    0x1CD3D, 0x1CD3E, 0x1CD3F, 0x1CD40, 0x1CD41, 0x1CD42, 0x1CD43, 0x1CD44,
    0x2596, 0x1CD45, 0x1CD46, 0x1CD47, 0x1CD48, 0x258C, 0x1CD49, 0x1CD4A,
    0x1CD4B, 0x1CD4C, 0x259E, 0x1CD4D, 0x1CD4E, 0x1CD4F, 0x1CD50, 0x259B,
    0x1CD51, 0x1CD52, 0x1CD53, 0x1CD54, 0x1CD55, 0x1CD56, 0x1CD57, 0x1CD58,
    0x1CD59, 0x1CD5A, 0x1CD5B, 0x1CD5C, 0x1CD5D, 0x1CD5E, 0x1CD5F, 0x1CD60,
    0x1CD61, 0x1CD62, 0x1CD63, 0x1CD64, 0x1CD65, 0x1CD66, 0x1CD67, 0x1CD68,
    0x1CD69, 0x1CD6A, 0x1CD6B, 0x1CD6C, 0x1CD6D, 0x1CD6E, 0x1CD6F, 0x1CD70,
    0x1CEA0, 0x1CD71, 0x1CD72, 0x1CD73, 0x1CD74, 0x1CD75, 0x1CD76, 0x1CD77,
    0x1CD78, 0x1CD79, 0x1CD7A, 0x1CD7B, 0x1CD7C, 0x1CD7D, 0x1CD7E, 0x1CD7F,
    0x1CD80, 0x1CD81, 0x1CD82, 0x1CD83, 0x1CD84, 0x1CD85, 0x1CD86, 0x1CD87,
    0x1CD88, 0x1CD89, 0x1CD8A, 0x1CD8B, 0x1CD8C, 0x1CD8D, 0x1CD8E, 0x1CD8F,
    0x2597, 0x1CD90, 0x1CD91, 0x1CD92, 0x1CD93, 0x259A, 0x1CD94, 0x1CD95,
    0x1CD96, 0x1CD97, 0x2590, 0x1CD98, 0x1CD99, 0x1CD9A, 0x1CD9B, 0x259C,
    0x1CD9C, 0x1CD9D, 0x1CD9E, 0x1CD9F, 0x1CDA0, 0x1CDA1, 0x1CDA2, 0x1CDA3,
    0x1CDA4, 0x1CDA5, 0x1CDA6, 0x1CDA7, 0x1CDA8, 0x1CDA9, 0x1CDAA, 0x1CDAB,
    0x2582, 0x1CDAC, 0x1CDAD, 0x1CDAE, 0x1CDAF, 0x1CDB0, 0x1CDB1, 0x1CDB2,
    0x1CDB3, 0x1CDB4, 0x1CDB5, 0x1CDB6, 0x1CDB7, 0x1CDB8, 0x1CDB9, 0x1CDBA,
    0x1CDBB, 0x1CDBC, 0x1CDBD, 0x1CDBE, 0x1CDBF, 0x1CDC0, 0x1CDC1, 0x1CDC2,
    0x1CDC3, 0x1CDC4, 0x1CDC5, 0x1CDC6, 0x1CDC7, 0x1CDC8, 0x1CDC9, 0x1CDCA,
    0x1CDCB, 0x1CDCC, 0x1CDCD, 0x1CDCE, 0x1CDCF, 0x1CDD0, 0x1CDD1, 0x1CDD2,
    0x1CDD3, 0x1CDD4, 0x1CDD5, 0x1CDD6, 0x1CDD7, 0x1CDD8, 0x1CDD9, 0x1CDDA,
    0x2584, 0x1CDDB, 0x1CDDC, 0x1CDDD, 0x1CDDE, 0x2599, 0x1CDDF, 0x1CDE0,
    0x1CDE1, 0x1CDE2, 0x259F, 0x1CDE3, 0x2586, 0x1CDE4, 0x1CDE5, 0x2588,
)
CELL_CHAR = [chr(cp) for cp in CELLS]

# Share of the rainbow's outer radius that the seven bands cover (the logo's own ribbons: 0.52,
# with gaps between them; solid bands look heavy at that width) and the narrowest band in cells.
RING_SHARE = 0.40
MIN_BAND = 1.0

# Palettes, red (inner band) to violet (outer band). One palette colours the
# rainbow, the wordmark and the TUI, so the code highlighting (strings orange,
# numbers yellow, keywords blue, comments green) shows exactly the band colours.
PALETTES = {
    # Saturated hues of the emblem's seven bands.
    "iris": {
        "bands": ["#E5565B", "#F59A45", "#F4CB4B", "#8CC665", "#43C0B4", "#5B9CF0", "#A47CE0"],
    },
    # The softer highlight tone of each engraved band.
    "soft": {
        "bands": ["#C65A60", "#E5945F", "#EAC268", "#9EB682", "#84BCBD", "#869DB9", "#B68CB0"],
    },
    # The flat colours of the logo image itself.
    "logo": {
        "bands": ["#B94C4C", "#C98243", "#C4AC50", "#719557", "#5E9DA3", "#557BA4", "#8969A2"],
    },
    # The colours of the code blocks in the Iris app (VS Code Dark+).
    "code": {
        "bands": ["#D16969", "#CE9178", "#DCDCAA", "#6A9955", "#4EC9B0", "#569CD6", "#C586C0"],
    },
}
DEFAULT_PALETTE = "iris"
MARBLE = "#ECE8E1"
STONE = "#A8A49C"
# The head is nearly white; the shaded cells only a step darker.
HEAD_LIGHT = "#F8F5EF"
HEAD_SHADE = "#DCD8CF"


def render_layers(master: Path, size: int = 1080) -> tuple[Image.Image, Image.Image]:
    """Head and rainbow of the master SVG as separate RGBA images."""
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


def _cell_of(array: np.ndarray, j: int, i: int) -> np.ndarray:
    """The CELL_H x CELL_W pixels of the cell in row j, column i (a view)."""
    return array[j * CELL_H : (j + 1) * CELL_H, i * CELL_W : (i + 1) * CELL_W]


def _blocks(a: np.ndarray, bh: int, bw: int) -> np.ndarray:
    """Mean of every bh x bw block of a 2-D array."""
    h, w = a.shape
    return a.reshape(h // bh, bh, w // bw, bw).mean(axis=(1, 3))


class CellFitter:
    """Pick, for a target of CELL_W x CELL_H pixels, the character and the two colours that show it best.

    The characters are the ones kitty draws itself (blocks, sextants, octants
    and the diagonal wedges); the colours are the seven bands for the
    foreground and the bands or black for the background. Every candidate is
    scored by the squared colour error against what kitty draws, so diagonal
    edges get the wedge that follows them instead of a staircase of octants.
    """

    def __init__(self, bands: list[str]):
        data = json.loads(KITTY_CELLS.read_text(encoding="utf-8"))
        assert data["cell"] == [CELL_W, CELL_H], "kitty_cells.json is for another cell size"
        raw = np.frombuffer(zlib.decompress(base64.b64decode(data["coverage"])), np.uint8)
        codepoints = [int(cp, 16) for cp in data["codepoints"].split()]
        planes = raw.reshape(len(codepoints), CELL_W * CELL_H).astype(np.float32) / 255
        self.coverage = dict(zip(codepoints, planes))
        # Only fills: anything half transparent (the shade characters) would mix colours.
        fills = sorted(cp for cp, a in self.coverage.items() if ((a > 0.08) & (a < 0.92)).mean() <= 0.14)
        self.chars = [chr(cp) for cp in fills]
        cover = np.stack([self.coverage[cp] for cp in fills])
        self.cover = cover
        self.sa2, self.sab, self.sb2 = (cover**2).sum(1), (cover * (1 - cover)).sum(1), ((1 - cover) ** 2).sum(1)
        self.names = list(bands)
        self.colors = np.array([_rgb(c) for c in bands] + [(0, 0, 0)], np.float32)  # black is last
        self.norm = (self.colors**2).sum(1)
        self.pair = self.colors @ self.colors.T

    def cell(self, target: np.ndarray) -> tuple[str, str, str]:
        """`target` is (CELL_W * CELL_H, 3) RGB; returns (character, foreground, background)."""
        if not target.any():
            return " ", "", ""
        ta = self.cover @ target                      # per character: sum of coverage * target
        tb = target.sum(0)[None, :] - ta              # ... and of the rest
        black = len(self.names)
        err = (
            -2 * (ta @ self.colors.T)[:, :, None]
            - 2 * (tb @ self.colors.T)[:, None, :]
            + self.norm[None, :, None] * self.sa2[:, None, None]
            + self.norm[None, None, :] * self.sb2[:, None, None]
            + 2 * self.pair[None] * self.sab[:, None, None]
        )
        err[:, black, :] += 1e12                       # the foreground is never black
        err[:, np.arange(black + 1), np.arange(black + 1)] += 1e12
        err[:, :, :black] += 4000.0                    # a black background is the plain case
        g, fg, bg = np.unravel_index(np.argmin(err), err.shape)
        if err[g, fg, bg] >= 0:                        # `err` is relative to an empty cell, which can be the best
            return " ", "", ""
        return self.chars[g], self.names[fg], self.names[bg] if bg < black else ""


def _rgb(color: str) -> tuple[int, int, int]:
    return tuple(int(color[i : i + 2], 16) for i in (1, 3, 5))


def rainbow_target(m: dict, cov: np.ndarray, bands: list[str], width: int, rows: int, rim: float,
                   supersample: int = 3) -> np.ndarray:
    """The rainbow as it should look, at one pixel per cell pixel: seven bands on black, the head cut out."""
    x0, y0, x1, _ = m["box"]
    sx = (x1 - x0) / width
    sy = sx / CELL_ASPECT
    cx, cy, radius, feet = m["cx"], m["cy"], m["radius"], m["feet"]
    thick = max(RING_SHARE * radius / 7, MIN_BAND * sx)
    colors = np.array([_rgb(c) for c in bands], np.float32)
    h, w = rows * CELL_H, width * CELL_W
    out = np.zeros((h, w, 3), np.float32)
    for oy in range(supersample):
        for ox in range(supersample):
            x = x0 + (np.arange(w)[None, :] + (ox + 0.5) / supersample) * (sx / CELL_W)
            y = y0 + (np.arange(h)[:, None] + (oy + 0.5) / supersample) * (sy / CELL_H)
            depth = radius - np.hypot(x - cx, y - cy)
            k = np.floor(depth / thick).astype(int)
            on = (depth >= 0) & (k < 7) & (y - cy <= feet)
            out += np.where(on[..., None], colors[np.clip(6 - k, 0, 6)], 0.0)
    out /= supersample**2
    return out * (cov <= rim)[..., None]


def build(head: Image.Image, rainbow: Image.Image, width: int, palette: dict, threshold: float = 0.70,
          head_cover: float = 0.30, rim: float = 0.04) -> list[list[tuple[str, str, str]]]:
    """The emblem `width` cells wide, as tall as the cell shape makes it.

    The head is drawn on a grid of 2 x 4 sub-pixels per cell: a sub-pixel is lit
    where the head is brighter than `threshold`, which keeps the engraved lines
    dark, and a cell belongs to the head once it covers `head_cover` of it. The
    other cells show the rainbow, fitted pixel by pixel against the characters
    kitty draws; where the head reaches within `rim` of a pixel the rainbow
    stays dark, which leaves a thin outline around it.
    """
    m = measure(head, rainbow)
    x0, y0, x1, y1 = m["box"]
    sx = (x1 - x0) / width               # source pixels per cell column
    sy = sx / CELL_ASPECT                # ... per cell row
    rows = math.ceil((y1 - y0) / sy)
    box = (x0, y0, x0 + width * sx, y0 + rows * sy)
    size = (width * CELL_W, rows * CELL_H)

    lum, cov = head_layers(head)
    lum_px = np.asarray(lum.resize(size, Image.BOX, box=box), np.float32) / 255
    cov_px = np.asarray(cov.resize(size, Image.BOX, box=box), np.float32) / 255
    sub_lum = _blocks(lum_px, CELL_H // 4, CELL_W // 2)  # (rows * 4, width * 2)
    sub_cov = _blocks(cov_px, CELL_H // 4, CELL_W // 2)
    cell_cov = _blocks(cov_px, CELL_H, CELL_W)

    fitter = CellFitter(palette["bands"])
    target = rainbow_target(m, cov_px, palette["bands"], width, rows, rim)

    art = []
    for j in range(rows):
        row = []
        for i in range(width):
            if cell_cov[j, i] >= head_cover:
                mask, light = 0, 0.0
                for dy in range(4):
                    for dx in range(2):
                        v = sub_lum[j * 4 + dy, i * 2 + dx]
                        light += v
                        if sub_cov[j * 4 + dy, i * 2 + dx] > 0.5 and v >= threshold:
                            mask |= 1 << (dy * 2 + dx)
                tone = HEAD_LIGHT if light / 8 >= 0.62 else HEAD_SHADE
                row.append((CELL_CHAR[mask], tone, "") if mask else (" ", "", ""))
            else:
                row.append(fitter.cell(_cell_of(target, j, i).reshape(-1, 3)))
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


def preview(art: list[list[tuple[str, str, str]]], path: Path, zoom: int = 2) -> None:
    """Draw the cells with kitty's own bitmaps, for a quick look without a terminal."""
    coverage = CellFitter(["#000000"] * 7).coverage
    img = np.zeros((len(art) * CELL_H, len(art[0]) * CELL_W, 3), np.float32)
    for j, row in enumerate(art):
        for i, (ch, fg, bg) in enumerate(row):
            if ch == " ":
                continue
            a = coverage[ord(ch)].reshape(CELL_H, CELL_W, 1)
            back = np.array(_rgb(bg) if bg else (0, 0, 0), np.float32)
            _cell_of(img, j, i)[:] = back * (1 - a) + np.array(_rgb(fg), np.float32) * a
    Image.fromarray(img.round().astype(np.uint8)).resize(
        (img.shape[1] * zoom, img.shape[0] * zoom), Image.NEAREST
    ).save(path)


# ── Wordmark ─────────────────────────────────────────────────────────

# Six by seven sub-pixels per letter: two sub-pixels are one cell wide, so the
# word is 15 cells wide and two rows high.
LETTERS = {
    "I": ("######", "..##..", "..##..", "..##..", "..##..", "..##..", "######"),
    "R": ("#####.", "##..##", "##..##", "#####.", "##.##.", "##..##", "##..##"),
    "S": (".#####", "##....", "##....", ".####.", "....##", "....##", "#####."),
}


def wordmark(bands: list[str], gap: int = 2) -> list[list[tuple[str, str, str]]]:
    """IRIS in octants, coloured red to violet from left to right."""
    sub = [(" " * gap).join(LETTERS[letter][r].replace(".", " ") for letter in "IRIS") for r in range(7)]
    sub.append(" " * len(sub[0]))
    cells = len(sub[0]) // 2
    rows = []
    for j in range(2):
        row = []
        for i in range(cells):
            mask = sum(1 << n for n in range(8) if sub[j * 4 + n // 2][i * 2 + n % 2] != " ")
            color = bands[min(6, i * 7 // cells)]
            row.append((CELL_CHAR[mask], color, "") if mask else (" ", "", ""))
        rows.append(row)
    return rows


# ── Skin ─────────────────────────────────────────────────────────────

def colors(palette: dict) -> dict:
    red, orange, yellow, green, teal, blue, violet = palette["bands"]
    return {
        "background": "#000000",
        "ui_accent": yellow,
        "banner_accent": yellow,
        "ui_primary": MARBLE,
        "banner_title": MARBLE,
        "ui_text": MARBLE,
        "banner_text": MARBLE,
        "ui_label": teal,
        "banner_dim": STONE,
        "banner_border": blue,
        "ui_border": blue,
        "ui_tool": green,
        "ui_thinking": STONE,
        "ui_ok": green,
        "ui_warn": orange,
        "ui_error": red,
        "prompt": orange,
        "input_rule": blue,
        "response_border": teal,
        "status_bar_bg": "#0B0B0D",
        "status_bar_text": MARBLE,
        "status_bar_strong": teal,
        "status_bar_dim": STONE,
        "status_bar_good": green,
        "status_bar_warn": yellow,
        "status_bar_bad": orange,
        "status_bar_critical": red,
        "session_label": teal,
        "session_border": violet,
        "completion_menu_bg": "#17171B",
        "completion_menu_current_bg": "#1F2B3A",
        "completion_menu_meta_bg": "#0B0B0D",
        "completion_menu_meta_current_bg": "#1F2B3A",
        "selection_bg": "#1F2B3A",
        "shell_dollar": teal,
        "voice_status_bg": "#17171B",
        "syntax_string": orange,
        "syntax_number": yellow,
        "syntax_keyword": blue,
        "syntax_comment": green,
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


def skin_name(palette_name: str) -> str:
    return "iris" if palette_name == DEFAULT_PALETTE else f"iris-{palette_name}"


def skin_yaml(master: Path, palette_name: str = DEFAULT_PALETTE) -> str:
    palette = PALETTES[palette_name]
    head, rainbow = render_layers(master)
    arts = {key: to_markup(build(head, rainbow, width, palette)) for key, width in SIZES.items()}
    out = [
        "# Generated by scripts/brand/generate_tui_art.py from docs/brand/iris-logo-master.svg.",
        "# Do not edit by hand; change the script and regenerate.",
        f"name: {skin_name(palette_name)}",
        "description: Iris — winged head under the seven-band rainbow, its colours on true black",
        "colors:",
    ]
    out += [f"  {key}: '{value}'" for key, value in colors(palette).items()]
    text = "\n".join(out) + "\nbranding:\n"
    text += "  banner_style: emblem\n  background_animation: ascii-dots\n"
    text += f"  accent_gradient: \"{','.join(palette['bands'])}\"\n"
    text += _block("hero_medium", arts["hero_medium"], "  ")
    text += _block("hero_compact", arts["hero_compact"], "  ")
    text += "".join(f"  {key}: {value}\n" for key, value in BRANDING.items())
    text += "tool_prefix: │\n"
    text += _block("banner_logo", to_markup(wordmark(palette["bands"])), "")
    text += _block("banner_hero", arts["banner_hero"], "")
    return text


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--master", type=Path, default=MASTER, help="emblem SVG with data-layer=\"rainbow\" paths")
    ap.add_argument("--out", type=Path, default=SKIN, help="skin YAML to write")
    ap.add_argument("--palette", choices=sorted(PALETTES), default=DEFAULT_PALETTE)
    ap.add_argument("--preview", type=Path, help="also draw the three sizes into this PNG")
    args = ap.parse_args()
    args.out.write_text(skin_yaml(args.master, args.palette), encoding="utf-8")
    print(f"wrote {args.out}")
    if args.preview:
        head, rainbow = render_layers(args.master)
        sheets = []
        for width in SIZES.values():
            tmp = args.preview.with_suffix(f".{width}.png")
            preview(build(head, rainbow, width, PALETTES[args.palette]), tmp)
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
