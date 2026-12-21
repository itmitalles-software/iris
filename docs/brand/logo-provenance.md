# Refined head and calligraphic rainbow — 2026-12-20

The owner requested a drawing between the detailed website hero and the first,
over-simplified logo: finer facial contours and engraving detail, with a
monochrome head. Seven separate bands run from inner red through orange,
yellow, green, turquoise and blue to outer violet. A subsequent review requested
more elaborate rainbow strokes. The final bands have calligraphic width,
needle-tapered ends and restrained tonal shading within each hue.

- Generation mode: built-in image generation, reference-image editing,
  transparent output. The original hero is identified as `01-web-hero` in
  `art/iris-art-provenance.md`
  (`exec-0241e59d-babf-49e6-ae5d-9cd522f72f62.png`).
- The finer head was established in `exec-cc1438aa-8cbc-4d24-ada4-11c4b2a0e324.png`.
  The seven uniform bands followed in `exec-c836e41e-c79e-4106-9291-20a8dcd3d99a.png`.
- The first ribbon edit, `exec-2fad966d-00f6-471a-88eb-28b4ed4a48c9.png`, did not
  separate red and orange clearly enough and was rejected. The corrected native
  output is `exec-52103e7c-8522-4f30-a87e-40ed31ee32f6.png`, preserved unchanged as
  `source/iris-head-rainbow.png` (1254 × 1254 RGBA).
- All exact prompts, including the correction, are in
  `source/logo-generation-prompts.json`.
- Production source: `iris-logo-master.svg`, 108 × 108 units. Only the rainbow
  paths come from the final native image. All 900 head/detail paths are retained
  byte-for-byte from `593bb1ae`; no regenerated facial or hair details are used.
- The seven visible crowns were identified in the native output. Colour masks
  exclude alpha below 128 and near-neutral matte fragments. Each hue uses five
  luminance-quantile tone levels, preserving the engraved shading in editable
  solid-filled paths. `data-band` identifies each of the seven hue families.
- Vector conversion: VTracer 1.0.0, binary spline mode, speckle filter 8,
  corner threshold 60, length threshold 1.5, splice threshold 45, 10 iterations.
  FontTools flattened transforms and rounded coordinates to two decimals.
- Representative middle tones, inner to outer: `#A23941`, `#BB6C3D`, `#BD9136`,
  `#708857`, `#457E7D`, `#526780`, `#825C7E`. The head retains six neutral ink levels.
- Derived outputs: `scripts/brand/generate_brand_assets.py`, FontTools 4.69.1
  and CairoSVG 2.9.1. SVG brand documents retain the master paths. Android and
  website PNGs preserve fine detail without large runtime vector paths; the
  original resource names and adaptive-icon safe area remain unchanged.
  These tools are generation dependencies only.

Earlier versions, native outputs and provenance remain in Git: the rejected
bold head at `264dcc5c`, and the fine head with uniform bands at `593bb1ae`.
