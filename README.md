<p align="center"><img src="screens/onionzpro-icon.svg" width="96" height="96" alt="Onionz Pro icon"></p>

<h1 align="center">Onionz Pro</h1>

<p align="center"><b>A private onion browser with Tor built in, an encrypted library and an offline archive.</b><br>A free Android app. No adverts, no tracking, no account.</p>

<p align="center"><a href="https://torusapps.com/onionzpro/"><b>Download Onionz Pro APK</b></a> &nbsp;·&nbsp; <a href="https://torusapps.com/apps/">All Torus apps</a> &nbsp;·&nbsp; <a href="https://torusapps.com/onionzpro/privacy/">Privacy policy</a></p>

## Open source

Onionz Pro is free and open source under the [GNU GPL version 3](LICENSE), with the additional terms in [NOTICE](NOTICE). Anyone can read the code, check what it does and build it themselves.

- **Source code:** the [`OnionzPro/`](OnionzPro/) folder.
- **How it is secured:** [SECURITY.md](SECURITY.md) explains what it protects against and how.
- **Every release is checked:** the [Verify release](../../actions/workflows/verify.yml) workflow builds Onionz Pro from this code and confirms the published APK matches it file for file (apart from its signature).
- **Forks are welcome,** but they must keep the credit "Based on Onionz Pro by Jonathan Jackson – torusapps.com" in their About screen, use their own name and icon, and stay under GPL-3.0.
- **Questions and ideas:** [Torus Apps community](https://github.com/CustomGPTer/torus-community/discussions).

### Build it yourself

JDK 21 and the Android SDK:

```
cd OnionzPro
echo "sdk.dir=/path/to/android-sdk" > local.properties
./gradlew assembleRelease
python3 ../.github/verify_apk.py OnionzPro.apk build/onionzpro/aarch64/OnionzPro_1.2.5_arm64-v8a_unsigned.apk
```

Without the signing files the build is left unsigned. The last line compares your build with an APK downloaded from torusapps.com or the Releases page.

The build downloads Tor Browser 16.0.4 for Android from torproject.org and checks its SHA-256 before using it (see `ENGINE.md`).

## Security and privacy at a glance

- **Tor built in, checked before anything loads.** Pages open only once Tor is connected and the route has been checked.
- **Each tab locked to its own site.** Pages and their parts come only from the onion site you opened, and scripts are blocked in Strict mode.
- **PIN or password hardened with Argon2id** and tied to a secret in your phone's secure hardware, so it can't be guessed off the phone.
- **Everything you keep is encrypted.** Favourites, notes, the offline archive and downloads stay encrypted on the phone.
- **Private keypad.** Type into websites with Onionz Pro's own keypad instead of your phone's keyboard, so it can't see what you type.
- **One tap to end a session.** Closes every tab and clears what the browser held. History is off unless you switch it on.
- **Checked, not claimed.** No adverts, no analytics, no crash reports, no account, and unencrypted traffic blocked. The [X-ray on torusapps.com](https://torusapps.com/onionzpro/) gives Onionz Pro a privacy score of 89.

## About Onionz Pro

Onionz Pro opens onion sites over Tor, on the engine Tor Browser uses. Pages load only once Tor is connected and the route has been checked, each tab is kept to the site it opened, and ending a session closes the tabs and clears what the browser held.

### Browsing

- **Tor built in:** No separate Tor app. Bridges for networks that block Tor.
- **Onion sites only:** Pages and their parts come only from the site you opened.
- **Strict or Standard protection:** Scripts are blocked in Strict. In Standard you can allow them for one site, for that session only.
- **Private keypad:** Type into website forms with Onionz Pro's own keypad instead of your phone's keyboard.
- **End session:** Closes every tab and clears temporary browsing data in one tap.

### Your private library

- **Favourites and notes:** Saved onion addresses with your own notes, encrypted on the phone.
- **Offline archive:** Save a page, or let the crawler follow onion links from sites you choose, keeping to each site's robots rules. Search the saved text and discovered links without going online.
- **Crawl controls:** Adjustable limits, a queue you can pause, reorder or clear, and optional background crawling while charging.
- **Private downloads:** Files stay encrypted inside the app, with a preview for text and pictures.
- **History only if you want it:** Off unless you switch it on, and cleared in one tap.

### Locking

- **PIN or password vault:** Hardened with Argon2id and tied to a secret in your phone's secure hardware, so it can't be guessed off the phone. Optional fingerprint unlock.
- **App lock:** Or use your fingerprint or screen lock. Without a PIN, your saved data is locked to your screen lock.
- **VPN guard:** Off, Polite notice or Strict, with pause when the VPN drops.

### For beginners

- **Start here:** A short guide to connecting, checking an onion address and ending a session, with the Tor Project's own onion site to try.
- **Eight languages:** English, French, Spanish, German, Portuguese (Brazil), Russian, Hindi and Simplified Chinese. It follows your phone, or pick one in Settings > Language.

## Requirements

Android 11 or later, 64-bit (ARM64) phones. Free, with no adverts.

## Privacy

No analytics, no crash reports, no account and no adverts. What you save stays on your phone, encrypted. See the [privacy policy](https://torusapps.com/onionzpro/privacy/).

## Downloads

The latest APK is on [torusapps.com/onionzpro](https://torusapps.com/onionzpro/) and in this repository's [Releases](https://github.com/CustomGPTer/onionzpro/releases). Every release lists the file's SHA-256 so you can check it. The Torus Apps app installs it and keeps it up to date.

Developed by Jonathan Jackson · [hello@torusapps.com](mailto:hello@torusapps.com)
