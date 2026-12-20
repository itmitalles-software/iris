# Iris Hermes TUI skin evidence — 2026-12-21

Captures of the new Iris skin for the Hermes terminal UI, taken from the real
`hermes --tui` in a real kitty 0.49.2.

- `after/kitty-140x40.png`: start screen at 140 × 40 cells.
- `after/kitty-80x23.png`: the same at 80 × 23 cells (the medium picture).
- kitty ran on a private virtual X server (Xvfb) with the Ubuntu Sans Mono 11
  font of the owner's setup and a cell of 8 × 20 pixels (`modify_font cell_height
  2px` stands in for the owner's DPI). The PNGs are unmodified framebuffer
  captures, cropped to the kitty window. The working directory shown is a
  scratch directory.
- There is no baseline: the skin is new, main has no Hermes TUI integration.

This branch contains review assets only and is not intended for merging.
