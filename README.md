# Clipboard API migration evidence

This is a browser rendering of the real JUnit XML reports of a local Gradle run, not an app UI capture.

- Run: `ktlintCheck :app:compileDebugKotlin :app:compileDebugAndroidTestKotlin :app:testDebugUnitTest` limited to `ChatCompressRpcTest`, `ChatViewModelSessionTest`, `ChatViewModelHistoryTest` and `ShareIntentParserTest`, the classes that use the migrated `ResponseBody` helpers and the share parser. BUILD SUCCESSFUL; 114 tests, 0 failed, 0 skipped.
- The Compose clipboard code (`LocalClipboard`, suspend `setClipEntry`/`getClipEntry`) and the Compose test rule v2 migration of the 52 instrumented tests are verified by the instrumented-test job of CI. No device or live-server test is claimed here.
