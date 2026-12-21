# Refactoring evidence (#65 steps 1 and 3)

Browser renderings of the real JUnit XML reports of local Gradle runs, not app UI captures.

- `dead-code-tests.png` (`dead/`): the unreferenced-code removal; 59 tests in 7 classes, 0 failed.
- `scope-guard-tests.png` (`scope/`): the shared `currentDataScopeOrNull()` helper; 163 tests in 11 classes, 0 failed.
- Both runs followed ktlintCheck and the compile tasks for main, unit tests and instrumented tests (all green). The full suite and the emulator tests run in CI; no device or live server was used.
