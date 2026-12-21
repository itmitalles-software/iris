# Theme evidence: white light mode and accent colors

Robolectric native-graphics renders of the real app composables (same viewport, state and data); test renders, not captures from a device.

- `theme-light-before-after.png`, `theme-dark-before-after.png`: before (main) and after in the colorful default and with a custom hue (48) from the rainbow slider.
- `renders-before/`: full-size renders from main (plus the `AppDrawerItems` extraction that makes the drawer renderable, which changes nothing visible).
- `renders-after/`: full-size renders of this branch: `colorful`, `custom210` (the slider's default hue) and `custom48`, light and dark, for chat, drawer, skills list, settings (chat, appearance EN and DE), component gallery and dialogs.
