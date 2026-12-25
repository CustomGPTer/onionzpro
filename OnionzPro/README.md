# Onionz Pro 1.2.5

Author: Jonathan Jackson

Onionz Pro is an Android application based on Onionz Web. It uses package `uk.jj.onionzpro`, version name `1.2.5`, version code `16`, minimum Android 11 (API 30), and target Android 16 (API 36). The main app is written in Kotlin. A small Java adapter connects the app to Tor-patched GeckoView.

## Build

Use a full JDK 21, Python 3.12 or later, Android SDK Platform 36, and Android SDK Build-Tools 36.0.0. Set `JAVA_HOME` and `ANDROID_HOME`. The wrapper pins Gradle 8.13. Build dependency resolution uses Google Maven, Maven Central and the Gradle Plugin Portal on first run. The build automatically retrieves the selected signed upstream engine input and verifies its pinned SHA-256 digest. The source package includes the compile-only engine declarations and the composition tooling.

```sh
./gradlew testDebugUnitTest assembleRelease lintDebug
node tests/check_guard.cjs
python3 tests/check_archive_queue.py
```

Without a signing directory, this assembles a private unsigned build. For a signed build, set `ONIONZ_RELEASE_SIGNING_DIR` to the directory containing the original `onionzpro-release.jks`, `store.pass` and `key.pass`. The build keeps credentials out of source and APKs. Before writing a signed APK to the final output path it verifies the original signing certificate and APK Signature Scheme v3. By default the root `assembleRelease` task creates the Samsung-compatible ARM64 build at `build/onionzpro/aarch64/`. Set `ONIONZ_ENGINE_ARCH=x86_64` for a separately packaged emulator build using the identical app code.

The output from the module's `:app:assembleRelease` step contains the app part only. Run the root `assembleRelease` task for the final engine composition.

## App boundaries

- Private onion tabs start web traffic only after startup checks, Tor bootstrap, the private Unix SOCKS route check, and a content guard that has committed and acknowledged the current policy. Route verification is refreshed while a browsing scope is open. The guard also rechecks native authorisation for intercepted requests. Browser subresources are restricted to the document origin. Switching tabs retires the previous document and reopens it on demand. Ending the session requests Tor suspension and Gecko data cleanup.
- A user-selected Website, Check for updates, More apps or Privacy policy action opens the dedicated Torus Apps view. Its allowed HTTPS origin is exactly torusapps.com. Switching modes clears the previous browsing context. A confirmation explains the effect when tabs or a transfer are active.
- Favourites, notes, optional browsing history, offline archive, selections, snapshots and downloads stay on the device. Archives display plain text inside the app. Downloads show their preview limits before approval and enforce the remaining private storage budget while transferring. If enabled, the downloads list lets you export an authenticated copy through Android’s document picker. Source JSON also uses the system picker.
- Site permission requests, file picker requests, pop-ups and outside app handoffs are blocked. The launcher and mandatory Torus discovery tag are separate.
- A PIN, password or passphrase protects the app's vault through Argon2id and an Android Keystore-sealed envelope. The app displays an advisory strength meter and applies durable retry delays. Optional fingerprint unlock uses a separate authenticated Keystore key. Android device authentication is also available as a screen-access control.
- Archive accepts several starting sources. The opt-in Browser setting also queues new onion destinations when the user types or pastes them and taps Open. A fresh install pre-fills the Tor Project's official onion address in Browser without opening it. Discovery follows eligible links across v3 onion services through Tor. It honours robots rules and stores the link index and readable page text in the encrypted archive. The opening guide describes how to run a crawl and search its results.
- Archive > Crawl limits offers sliders for the batch size, parallel sites, delay, pages per site, saved page text storage, and the archive cache and crawler memory preference. A fresh profile starts with 2,500 pages per batch, six parallel sites, 1,000 ms between requests to a site, 100 pages per site per batch, 250 MB of saved text and a 24 MB cache setting. The high-performance preset uses 12 sites, a 250 ms minimum delay and a 256 MB cache setting. Site robots rules can require a longer interval.
- The page and saved-text storage sliders each have an independent Unlimited setting. The per-site budget, crawler depth, response size and free-space reserve still apply. When a finite page budget is reached, the saved results and pending queue remain available. Start the next batch to resume. At the saved-text limit or free-space reserve, stored text can be cleared or the limit can be raised before resuming. Background crawling, remembered JavaScript and external download export are opt-in.
- VPN guarding uses Android's local network state. Settings include notice or strict mode, pause after a VPN drops, a VPN requirement, Wi-Fi only and a shortcut to Android's VPN controls. The app continues to use Tor for onion destinations.
- App-owned fields use the built-in keypad, including local Pinyin composition. In an onion web form, tap a text field, then select Private website keypad from the browsing controls. The device keyboard input connection is disabled for the browsing surface. Confirmed input requires the same editable field, tab, destination and route generation.
- Built-in English, Simplified Chinese, German, Spanish, French, Portuguese (Brazil), Russian and Hindi resources follow the Android language or the choice in Settings > Language, including the beginner guide and the Privacy by design launch tagline.

See [ENGINE.md](ENGINE.md) for build provenance and [VALIDATION.md](VALIDATION.md) for the exact test coverage and the release checks still pending.
