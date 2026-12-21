# Credential recovery evidence (#28)

Test output, not captures from a device.

- `init-failed-before-after.png` (`renders/`): Robolectric native-graphics renders of the real composables, EN and DE, light and dark: the plain error state of main (before), the new screen with the recovery hint and the "Reset Iris data" action (after), and the confirmation dialog.
- `credential-recovery-tests.png` (`xml/`): JUnit report of the local run, 49 tests in 2 classes (`CredentialRecoveryTest`, `AuthManagerTest`), 0 failed.
- Not tested: a real Keystore failure after a device transfer (it needs a device and a restored backup).
