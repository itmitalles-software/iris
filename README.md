# Iris Hermes TUI skin evidence — 2026-12-21

Render of the new Iris skin for the Hermes terminal UI.

- `after/hermes-tui-start-140x40-crops.png`: the picture and the `IRIS` wordmark,
  cropped from one render of the real `hermes --tui` start screen at 140 × 40 cells
  and joined side by side (the wordmark is enlarged 2×). The info text of the
  screen is left out.
- The render replays the real TUI output (run in a pseudo-terminal) with kitty's
  own glyph bitmaps for an 8 × 20 pixel cell, so steps, wedges and colours look
  as they do in kitty. It is not a screenshot of a kitty window; fonts and
  anti-aliasing of text may differ slightly.
- There is no baseline: the skin is new, main has no Hermes TUI integration.

This branch contains review assets only and is not intended for merging.
