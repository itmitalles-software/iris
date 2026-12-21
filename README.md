# Refactoring evidence (#65 steps 8 and 12)

Browser renderings of the real JUnit XML reports of local Gradle runs, not app UI captures.

- `handle-rpc-result-tests.png`: `ChatViewModel.handleRpcResult` split by RPC method; 403 tests in 16 classes, 0 failed.
- `shared-json-tests.png`: the shared `Json` configurations; 145 tests in 13 classes, 0 failed.
- Both runs followed ktlintCheck, checkColorLiterals, checkGermanStrings and the compile tasks for main, unit tests and instrumented tests (all green) on base c139b41f. The full suite and the emulator tests run in CI; no device or live server was used.
