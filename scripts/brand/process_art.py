#!/usr/bin/env python3
"""Turn the owner-run Codex art batch into Iris web/app assets.

Input: the unchanged native outputs `<nn>-<id>.png` (see the art spec). Output:
derived WebP files; the originals are never modified.

Line art (01-13) becomes ink in one placeholder colour, #8D4BA3, on a
transparent background: the paper becomes alpha. App and website fill that
alpha with a rainbow per mode (owner decision 2026-12-24: IrisBrand.kt,
website/assets/style.css). Only the opaque social preview gets its rainbow here.
Gold items (14+) are only resized and converted.

Website items go to website/assets/img, app-* items to app/src/main/res/drawable-nodpi.

Usage: process_art.py <codex-out dir> [--out website/assets/img]
Requires Pillow.
"""

from __future__ import annotations

import argparse
import re
from pathlib import Path

from PIL import Image, ImageOps

ROOT = Path(__file__).resolve().parents[2]
INK = (0x8D, 0x4B, 0xA3)
MAX_WIDTH = {"web-hero": 1400, "web-og": 1200, "app-landing": 900, "app-about-banner": 1080}
DEFAULT_WIDTH = 1000
APP_WIDTH = 720  # square app illustrations
APP_RES = ROOT / "app/src/main/res/drawable-nodpi"
NAME = re.compile(r"^(\d{2})-([a-z0-9-]+)\.png$")
PAPER_FLOOR = 10
# Same stops as irisArtRainbow(dark = true) in theme/IrisAccents.kt.
RAINBOW = [(255, 75, 71), (254, 128, 0), (252, 252, 0), (73, 249, 66), (0, 253, 253), (61, 118, 255), (162, 80, 255)]
SKIP = {"logo-gold-trippy-wide"}  # dropped by the owner (2026-10-13)


def ink_coverage(img: Image.Image) -> Image.Image:
    """0 = paper, 255 = full ink, from luminance with a slight level stretch."""
    gray = ImageOps.grayscale(img)
    gray = ImageOps.autocontrast(gray, cutoff=0.5)
    coverage = ImageOps.invert(gray)
    # Paper grain below this level would show as a faint box on coloured surfaces.
    return coverage.point(lambda v: 0 if v <= PAPER_FLOOR else round((v - PAPER_FLOOR) * 255 / (255 - PAPER_FLOOR)))


def colorize(coverage: Image.Image) -> Image.Image:
    """Solid #8D4BA3 whose alpha is the ink coverage."""
    ink = Image.new("RGBA", coverage.size, INK + (255,))
    ink.putalpha(coverage)
    return ink


def rainbow(coverage: Image.Image) -> Image.Image:
    """The ink in a horizontal rainbow across the drawn area."""
    left, _, right, _ = coverage.point(lambda v: 255 if v > 40 else 0).getbbox()
    row = Image.new("RGB", (coverage.width, 1))
    for x in range(coverage.width):
        pos = min(max((x - left) / (right - left), 0.0), 1.0) * (len(RAINBOW) - 1)
        i = min(int(pos), len(RAINBOW) - 2)
        a, b = RAINBOW[i], RAINBOW[i + 1]
        row.putpixel((x, 0), tuple(round(m + (n - m) * (pos - i)) for m, n in zip(a, b)))
    ink = row.resize(coverage.size, Image.NEAREST).convert("RGBA")
    ink.putalpha(coverage)
    return ink


def resize(img: Image.Image, item_id: str) -> Image.Image:
    width = MAX_WIDTH.get(item_id, DEFAULT_WIDTH)
    if img.width <= width:
        return img
    return img.resize((width, round(img.height * width / img.width)), Image.LANCZOS)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("source", type=Path)
    parser.add_argument("--out", type=Path, default=ROOT / "website/assets/img")
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)

    for path in sorted(args.source.glob("*.png")):
        match = NAME.match(path.name)
        if not match:
            continue
        number, item_id = int(match.group(1)), match.group(2)
        if item_id in SKIP:
            continue
        stem = f"{match.group(1)}-{item_id}"
        is_app = item_id.startswith("app-")
        img = Image.open(path).convert("RGB")
        if is_app and item_id not in MAX_WIDTH:
            img = img.resize((APP_WIDTH, round(img.height * APP_WIDTH / img.width)), Image.LANCZOS)
        else:
            img = resize(img, item_id)
        if number >= 14:  # gold emblem art: keep colours
            img.save(args.out / f"{stem}.webp", "WEBP", quality=88, method=6)
            print(f"{stem}.webp")
            continue
        art = colorize(ink_coverage(img))
        if is_app:  # Android resource name: art_<id>
            APP_RES.mkdir(parents=True, exist_ok=True)
            base = "art_" + item_id.removeprefix("app-").replace("-", "_")
            art.save(APP_RES / f"{base}.webp", "WEBP", quality=80, method=6)
            print(f"{base}.webp")
            continue
        if item_id == "web-og":  # social previews need an opaque image
            art = rainbow(ink_coverage(img))
            art = Image.alpha_composite(Image.new("RGBA", art.size, (0, 0, 0, 255)), art).convert("RGB")
        art.save(args.out / f"{stem}.webp", "WEBP", quality=82, method=6)
        print(f"{stem}.webp")


if __name__ == "__main__":
    main()
