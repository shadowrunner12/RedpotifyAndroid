# Redpotify for Android

[مستندات فارسی](README.md)

> **Disclaimer:** This is an **unofficial**, personal, non-commercial open-source project and is not affiliated with Spotify or YouTube. Redpotify never streams or decrypts audio from Spotify — it reads your Spotify library & personalized feed via your web session and plays matched audio from YouTube / YouTube Music via NewPipeExtractor.

## Features
- **No Spotify Premium required:** Isolated WebView sign-in (or manual `sp_dc` paste), encrypted at rest with Android Keystore AES-256-GCM; sign-out wipes all credentials and WebView data.
- **Iran / VPN-first Networking:** FakeDNS preservation, poisoned-IP filtering (`10.10.34.x`), DoH fallback, IPv4/IPv6 rotation, manual HTTP/SOCKS5 proxy with split routing, automatic 403 stream re-resolution, and a built-in Network Diagnostics screen.
- **Media3 Audio Engine:** Background playback, notification & lock-screen controls, Bluetooth/headset commands, Android Auto (`MediaLibraryService`), gapless preload, optional crossfade, equalizer, loudness normalization, sleep timer, SponsorBlock, offline WorkManager downloads, and LRU streaming cache.
- **Synced Lyrics (LRCLIB):** Tap-to-seek synced LRC lyrics with plain-text fallback and offline cache.
- **In-App Updates:** Checks GitHub Releases (manually or daily), selects device ABI (`arm64-v8a` / `universal`), verifies SHA-256 against `SHA256SUMS.txt`, and installs in-place seamlessly.
- **Persian & English (RTL/BiDi):** Native Vazirmatn typography, automatic BiDi title alignment, and Dark / AMOLED / Light themes built on `#E50914` red and black.

## Setup & Build
1. Clone the repository and open in Android Studio (JDK 21, Android SDK 36).
2. Run unit tests and debug build:
   ```bash
   ./gradlew lintDebug testDebugUnitTest assembleDebug
   ```
3. To build signed release APKs locally, create an untracked `signing.properties` file or export `REDPOTIFY_KEYSTORE_PATH`, `REDPOTIFY_KEYSTORE_PASSWORD`, `REDPOTIFY_KEY_ALIAS`, `REDPOTIFY_KEY_PASSWORD` and run:
   ```bash
   ./gradlew assembleRelease -PenableAbiSplits=true
   ```
4. Version management:
   ```bash
   python3 scripts/version_manager.py show
   python3 scripts/version_manager.py bump patch --note "Your change"
   ```

## License
Licensed under the **GNU General Public License v3.0 (GPLv3)** — see [LICENSE](LICENSE).
