# Head-and-rainbow logo — 2026-12-20

The owner requested a simplified version of the head and rainbow in the
website hero, with a black-and-white head and a rainbow colour gradient.

- Generation: built-in image generation, reference-image mode, transparent
  background. One native result; no raster repainting.
- Reference: the native black-and-white artwork behind
  `website/assets/img/01-web-hero.webp`, identified in
  `art/iris-art-provenance.md` as `01-web-hero`
  (`exec-0241e59d-babf-49e6-ae5d-9cd522f72f62.png`).
- Native output: `source/iris-head-rainbow.png`, 1254 × 1254 RGBA, preserved
  unchanged (`exec-d1b86885-a5b0-480c-86b8-d631712bfa03.png`).
- Production source: `iris-logo-master.svg`, 108 × 108 units. The opaque
  rainbow, head silhouette and white details were traced separately with
  VTracer 1.0.0 (binary spline mode, speckle filter 64, corner threshold 60,
  length threshold 4, splice threshold 45, 10 iterations). Tiny details were
  omitted to improve small-size readability. FontTools flattened transforms
  and rounded coordinates to two decimals. The 13 gradient stops were sampled
  from the native rainbow. Only the rainbow carries colour.
- Derived outputs: `scripts/brand/generate_brand_assets.py`, verified with
  FontTools 4.69.1 and CairoSVG 2.9.1. Consecutive runs produce identical files.
  These tools are not application dependencies.

## Exact generation prompt

```text
Use case: logo-brand. Create a single finished logo symbol for Iris, a mobile app. The input is the exact subject reference, not a style to reproduce in detail. Extract and simplify ONLY this classical figure's head and short neck, keeping the same face identity, upward-right three-quarter gaze, curly hair and small winged head ornaments. Place a clean semicircular rainbow arch behind the head, reminiscent of the arch in the reference. The head, hair and tiny head wings must be strictly black and white: bold black shapes and crisp solid white negative-detail areas, restrained broad curves, no grey shading, no engraving, no stippling, no tiny hair texture. Preserve the recognizable profile, expressive eye, nose and lips with very few confident lines. Make a refined, elegant, vector-friendly emblem that remains legible at app-icon size, neither a cartoon nor a detailed portrait. The rainbow is the ONLY colored part: a thick smooth semicircular spectral gradient, red through orange, yellow, green, cyan, blue and violet, with no black outline on the rainbow. Limit the rainbow to a clean arch, no rays or decorative dots. Head sits in front of the arch; a compact balanced square composition with generous transparent padding and the whole symbol fully visible. No torso, shoulders, hands, large body wings, drapery, strings, jewelry details, lettering, letter I, wordmark, border, tile, badge background, shadow or watermark. True transparent background; opaque white inside the head where intended, not transparent face holes. Output one logo only, not a mockup or sheet.
```
