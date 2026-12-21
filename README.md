# Dependency update evidence

Browser rendering of the real JUnit XML of a local Gradle run (GroupChatViewModelTest, 11 tests), not an app capture. A before/after render of app components follows in the PR description once the render run has finished.

## Component renders, main vs. dependency branch

`deps-visual-compare.png` compares 16 Robolectric native-graphics renders of real app composables (same viewport, state and data): `renders-main/` from main with Compose BOM 2026.09.00, `renders-deps/` from the dependency branch (resolved: BOM 2026.12.00, Material3 1.5.0, Compose UI 1.13.1, Coil 3.7.0). Every pair is pixel-identical (0 differing pixels). These are test renders, not captures from a device.
