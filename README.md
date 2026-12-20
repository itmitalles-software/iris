# Iris logo review evidence — 2026-12-20

Original browser and emulator screenshots for the head-and-rainbow logo PR.

- Website: 390 × 844, German, light mode, same page and local assets.
- Android login: API 37, 1080 × 2400 at 420 dpi, English, dark mode.
- Before: website from main `6a3cd50f`; Android build `2677b128` with the
  same branding as main (only the independent cron-editor refactor differs).
- After: `feat/iris-head-rainbow-logo`.
- Fresh isolated debug installation; no accounts or credentials entered.
- Android captures use the emulator host capture because API 37 guest
  screencap fails on this host. Images are unmodified. Android status-bar
  visibility varies after navigation; the logo change does not alter it.

This branch contains review assets only and is not intended for merging.

## Refined portrait and seven bands

`refined/after/` shows the previous refined head with seven thin individual-colour
bands, inner red to outer violet. The main before/after comparison uses the
original `before/` baseline above. `refined/before/` additionally preserves the
rejected first head/gradient draft (`264dcc5c`) for the owner's iteration review.
All captures are original browser/emulator images at matching viewports.

## Calligraphic rainbow ribbons

`calligraphic/after/` shows the same fine head with seven tapered ribbon bands,
shaded within each hue and ordered inner red to outer violet. Every head/detail
path is retained from the preceding fine-head master. `calligraphic/before/`
is the uniform-band version at `593bb1ae`; the PR comparison against main still
uses the original `before/` baseline above. All screenshots are unmodified
browser/emulator captures at the matching viewports described above.
