# Tor runtime provenance

Onionz Web dev7 was recovered from the original source and recovery archives. It embeds Tor Browser 16.0.2 and uses an APK composition step. Its own setup and test notes record that live phone rendering was still unverified after its resource packaging repair.

The official Tor Browser Android release catalogue listed 16.0.4 as current during this work.

| Verified upstream file | SHA-256 |
| --- | --- |
| tor-browser-android-aarch64-16.0.4.apk | 3d451868886e53a6443605b2cee6f782c61c84343b023f9ef0eb9220a1adc00a |
| src-firefox-tor-browser-153.9.0esr-16.0-1-build2.tar.xz | c4df9795664baac4956edadc48bf71929b7d37cf054da84ecbf0b019966f3502 |

The APK, source archive and signed checksum manifest all verified with a signing subkey bound to the Tor Browser Developers primary fingerprint `EF6E286DDA85EA2A4BA7DE684E2C6E8793298290`. The independently computed SHA-256 digests matched the signed manifest.

References

- https://download.torproject.org/tor-browser-for-android/
- https://support.torproject.org/tor-browser/getting-started/verifying-tor-browser/
- https://mirror.freedif.org/TorProject/dist/torbrowser/16.0.4/
- https://repo.or.cz/tor-browser-build.git/commit/0fc3d8502b8ca915ffb3315d880e889607132cff
- https://onion.torproject.org/

The existing Onionz Web browser adapter compiled against headers extracted from the verified 16.0.4 release. This checks the Java API calls only. The upstream source still extracts the Gecko resource archive to private no-backup storage and supplies its path to Gecko. The dev7 findings therefore require a source-level resource packaging review with Android process isolation enabled. The signed upstream APK and source are verification inputs and are not bundled in this checkpoint.

The Torus Apps view should use its own browsing context and validate requests for each navigation, redirect and resource against the dedicated origin policy, after Tor and protection checks have passed. It should open only on the user's direct action. The onion browser must use a separate context, remain onion-only, and cancel live traffic when the Tor or protection state drops.

## Composition

The pinned ARM64 and x86_64 APKs contain identical Java runtime bytecode and resource tables. Their Gecko archive differs at the architecture-specific global preferences path. Each ABI build keeps its corresponding engine archive and native components. The x86_64 input SHA-256 is `ba74e4847c8aafc4b5755b21295727d27496677bbb315409ddecdb1f7eaf70f2`. Its detached signature and signed checksum entry verified against the same Tor Browser Developers primary fingerprint.

The build links the Onionz Pro resources under package ID 0x80. It keeps the Gecko resource table package at 0x7f, remaps the app's global string indices and gives the app's resource ZIP paths a separate directory. It removes duplicate engine DEX classes and selected unused upstream application, Firebase and Google Play classes. The Gecko startup resource locator points to the ABI-matched, hash-checked archive packaged inside the APK, allowing Android's isolated content UID to read public Gecko resources without access to the private profile. The locator adaptation is the only modification to retained engine DEX instructions. A separate audited resource overlay adds Tor network suspend and resume commands to the Gecko Android integration and scopes one inventory entry to the actual packaged components. The default application component and manifest belong to Onionz Pro.

The included header JAR contains compile-only declarations. No classes from the header JAR run at runtime. The packaged native components are checked byte for byte against the corresponding pinned engine APK. The original Gecko resource archive is verified before applying the documented overlay. The final resource archive is checked against that overlay during signed-artifact validation.

Source and notices

- GeckoView and Tor Browser Firefox fork, MPL 2.0, plus the Gecko third-party notice inventory for the packaged components in `notices/Tor-Gecko-license.html` and the corresponding source archive listed above.
- Tor native client, BSD 3-Clause, source https://dist.torproject.org/tor-0.4.9.18.tar.gz. The Tor and pluggable-transport source configuration for the packaged ABI is recorded in the Tor Browser build tag linked above.
- The legacy Onionz Web adapter and resource locator were carried forward into this application. The application package, interface, local data and guards are maintained separately from upstream Tor Browser.

The original signed upstream APKs are verified build dependencies and are fetched automatically when absent. The app-owned source, APK composition tools, and ABI header declarations are included in the project. The packaged native engine and the bundled security extension retain upstream resource identifiers. Remaining clean-file and device gates are recorded in VALIDATION.md.
