# Onionz Pro security

This page explains how Onionz Pro keeps your browsing and archive private, in plain terms, with pointers to the code so anyone can check it.

## The browser engine

Onionz Pro uses the Tor-patched GeckoView engine from **Tor Browser 16.0.4 for Android**. The build downloads that exact release from torproject.org and refuses it unless its SHA-256 matches the pinned value (`scripts/assemble.py`). See `ENGINE.md` for how the engine is put together.

## What Onionz Pro protects against

- **Leaving Tor.** Private onion tabs start only after Tor has connected, the private route has been checked and the content guard has loaded its rules (`app/src/main/assets/onion-guard/`, `DestinationPolicy.kt`).
- **Outside pages.** The About pages can open only torusapps.com, in a separate view. Pop-ups, outside app links, site permission requests and file pickers are blocked.
- **Keyboards that learn what you type.** Web forms use Onionz Pro's own keypad, not the phone's keyboard.
- **Someone copying the app's files.** The vault is protected by Argon2id from your PIN, password or passphrase, sealed by a key in Android Keystore. Optional fingerprint unlock uses a separate Keystore key.
- **VPN mistakes.** Optional VPN guarding can pause or warn when a VPN drops.

Onionz Pro has not had an independent security audit and cannot promise complete anonymity.

## Permissions

Internet (Tor browsing, crawling and downloads), starting after a restart for scheduled crawling, and fingerprint (optional). No adverts, trackers or analytics.

## Check the APK matches this code

Every release is checked automatically: the **Verify release** workflow builds Onionz Pro from this source and compares every file inside the published APK with its own build. The only files allowed to differ are the signature files, which only the original signing key can make, and Android's start-up speed hints in `assets/dexopt/`, which the build tools write slightly differently on each machine. You can run the same check yourself with `.github/verify_apk.py`.

## Reporting a problem

If you find a security problem, please email **hello@torusapps.com** with "Onionz Pro security" in the subject, rather than opening a public issue. Reports are read by the developer, and confirmed issues are fixed and credited (with your permission) on torusapps.com.
