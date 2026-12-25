# Onionz Pro 1.2.6 verification

25 December 2026. Package `uk.jj.onionzpro`, version code 17.

## Changes checked in this release

- 1.2.6: the same app as 1.2.5, built from a clean copy of the published source so the release check matches file for file.
- 1.2.5: adds German, Spanish, French, Portuguese (Brazil), Russian and Hindi, and a Language setting. No other change.
- 1.2.4: adds the Open source (GPL-3.0) button and credit line to About. No other change.
- 1.2.3: fixes the crash when the browser starts. The APK composition stripped R8 helper stubs that the kept engine code calls (for example Process.isIsolated and Application.getProcessName via ProcessUtils$$ExternalSyntheticApiModelOutline0). Those stubs now stay, and tests/check_helpers.py fails the build if any referenced helper is missing.

- 1.2.2: a crash log kept only on the phone. The app saves its own last error, or Android's record of a native crash, and shows it after unlock with Copy and Delete.

- Device lock without a PIN seals the data key with an Android Keystore key that needs a strong fingerprint or the screen lock for each use. A 1.2.0 device lock is sealed on its first unlock.
- PIN and password wrapping version 2 mixes a non-exportable Keystore HMAC secret (StrongBox where the phone has it) into the Argon2id result. A 1.2.0 PIN record is re-sealed on the next correct entry.
- The archive crawler sends the engine's standard User-Agent instead of a named one.
- Copied onion links and crawl diagnostics are marked sensitive and removed from the clipboard after 60 seconds if still there.
- Downloaded pictures are decoded in a separate isolated process that holds no app data or vault key.
- Network changes reach the Tor guard ahead of other queued work, a separate callback watches the VPN itself, and the protection watchdog runs every 250 ms.

## Build and host checks

- JDK 21 and Gradle 8.13 completed `testDebugUnitTest lintDebug assembleRelease`.
- All 33 JVM tests passed.
- tests/check_helpers.py passed: every R8 helper class the APK refers to is packaged.
- The host SQLite queue test, the request guard simulation and the packaged Tor overlay test passed.
- The ARM64 APK verified with the original release certificate and APK Signature Scheme v3. The package test checked the SDK, permissions, backup exclusions, exported components, scheduled service access, isolated process declarations, app classes, and the vendor engine and overlay against their pinned inputs.
- Lint reported zero errors.

## Android runtime

Physical Samsung installation, upgrade from 1.2.0 with existing data, device lock and PIN migration, biometric unlock, picture preview, VPN transition testing and live Tor crawling remain to be checked on the phone.

## Checksums

- ARM64 APK SHA-256 `09a360de2008d8620dbdd33ecb9a59570715894b4092a5026742870278da37f8`
- Original signing certificate SHA-256 `547c1ae842ecae5008e2c4068199cf9291421dff8b574d5a12945c1c26856a13`
