# Evidence for PR #126 (security fixes)

This is a browser rendering of the real JUnit XML reports of one local Gradle run, not an app UI capture.

- Run: `ktlintFormat`, `:app:testDebugUnitTest` for 22 classes (AppLock, cookies, login, updater, notification reply, share target, markdown media, files), `ktlintCheck`, `checkColorLiterals`, `checkGermanStrings`. BUILD SUCCESSFUL; 199 tests, 0 failed, 0 skipped.
- New in this run: `LoginCookieAttemptTest`, `AuthLoginCookieScopeTest`, `ApkUpdateVerificationTest`; extended: `AppUpdateViewModelTest`, `AuthLoginViewModelTest`.
- No device, emulator or live server was used: the AppLock overlay, the Recents preview, lock-screen actions and the update installer are not verified here.
