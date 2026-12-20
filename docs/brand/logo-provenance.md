# Refined head-and-rainbow logo — 2026-12-20

The owner requested a drawing between the detailed website hero and the first,
over-simplified logo: finer facial contours and engraving detail, with a
monochrome head. The final rainbow instruction is seven separate thin bands,
solid colours from inner red through orange, yellow, green, turquoise and blue
to outer violet. The first bold silhouette/continuous gradient was rejected.

- Generation mode: built-in image generation, reference-image editing,
  transparent output. The original hero is identified as `01-web-hero` in
  `art/iris-art-provenance.md`
  (`exec-0241e59d-babf-49e6-ae5d-9cd522f72f62.png`).
- First refinement: `exec-cc1438aa-8cbc-4d24-ada4-11c4b2a0e324.png` established
  the finer head. The subsequent owner correction changed the rainbow to seven
  individual colours in the specified order.
- Final native output: `source/iris-head-rainbow.png`, 1254 × 1254 RGBA, preserved
  unchanged (`exec-c836e41e-c79e-4106-9291-20a8dcd3d99a.png`). Both exact prompts
  are in `source/logo-generation-prompts.json`.
- Production source: `iris-logo-master.svg`, 108 × 108 units. The seven colour
  masks were traced independently; near-transparent matte fragments were
  excluded. The head silhouette and five neutral detail thresholds retain six
  grayscale ink levels, preserving finer contours and hatching than a binary
  silhouette. The head remains monochrome.
- Vector conversion: VTracer 1.0.0, binary spline mode, speckle filter 4,
  corner threshold 60, length threshold 1.5, splice threshold 45, 10 iterations.
  FontTools flattened transforms and rounded coordinates to two decimals.
- Solid arc palette, inner to outer: `#B94C4C`, `#C98243`, `#C4AC50`, `#719557`,
  `#5E9DA3`, `#557BA4`, `#8969A2`. The colours are deliberately restrained.
- Derived outputs: `scripts/brand/generate_brand_assets.py`, FontTools 4.69.1
  and CairoSVG 2.9.1. SVG brand documents retain the master paths. Android and
  website PNGs preserve fine detail without large runtime vector paths; the
  original resource names and adaptive-icon safe area remain unchanged.
  These tools are generation dependencies only.

The rejected first logo remains available in Git at `264dcc5c`; its original
native output and prompt were recorded there before this revision.
