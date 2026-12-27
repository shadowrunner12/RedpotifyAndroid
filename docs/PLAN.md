# Redpotify for Android — Architecture & Engineering Plan

> Unofficial personal, non-commercial Android music player that reads your Spotify library & personalized feed via web-session authentication and plays matched audio streams from YouTube / YouTube Music via NewPipeExtractor. Licensed under **GPLv3**.

---

## 1. Verified Dependency & Toolchain Matrix (Dec 2026)

| Component | Version | Source / Rationale |
|---|---|---|
| Android Gradle Plugin (AGP) | `8.13.2` | Proven compatibility with Kotlin `2.5.0` & KSP `2.3.16` |
| Gradle Wrapper | `8.14.9` | Matches AGP `8.13.2` + JDK 21 |
| Kotlin | `2.5.0` | Matches `NewPipeExtractor v0.27.2` `kotlin-stdlib` |
| KSP | `2.3.16` | Room annotation processing on Kotlin `2.5.0` |
| Compile / Target / Min SDK | `36` / `35` / `26` | `minSdk 26` constraint; Android 15/16 edge-to-edge support |
| Jetpack Compose BOM | `2026.12.00` | Latest stable Compose Material 3 + shared element transitions |
| Navigation Compose | `2.10.2` | Type-safe & responsive bottom-nav routing |
| Media3 (ExoPlayer + Session + DASH/HLS + OkHttp) | `1.11.2` | Background audio, `MediaLibraryService` (Android Auto), cache, gapless |
| NewPipeExtractor | `v0.27.2` | Latest stable GPLv3 YouTube / YT Music stream extractor |
| Room | `2.8.5` | Offline cache, track matches, local history, stats, migrations |
| DataStore Preferences | `1.3.0` | Settings, proxy config, equalizer, audio quality, theme |
| OkHttp + MockWebServer | `4.12.0` | Unified networking + Media3/Coil compatibility + HTTP retry tests |
| Coil 3 (`coil-compose`, `coil-network-okhttp`) | `3.4.0` | Cover art loading through Redpotify's unified OkHttp client |
| WorkManager | `2.12.0` | Offline audio downloads & daily automatic update checks |
| Glance AppWidget | `1.2.0` | Native Material-styled home screen music widget |
| Palette KTX | `1.1.0` | Dynamic accent/gradient extraction from album art |
| AndroidX WebKit | `1.18.0` | Isolated Spotify login WebView + proxy override when needed |
| Core SplashScreen | `1.2.0` | Seamless branded splash using `logo.svg` |
| GitHub Actions | `checkout@v6`, `setup-java@v5`, `gradle/actions@v5`, `upload-artifact@v6`, `action-gh-release@v2`, `android-emulator-runner@v2` | Verified stable majors on `ubuntu-latest` |

---

## 2. High-Level Architecture

Single-module clean layered architecture inside `:app` (`io.redpotify.app`) keeping build times fast and APK size compact (< 25 MB for `arm64-v8a` with R8 + resource shrinking):

```
io.redpotify.app
├── RedpotifyApp.kt             # Application + AppContainer DI + Coil/NewPipe init
├── MainActivity.kt             # Edge-to-edge Compose host, SplashScreen, locale/RTL
├── core/
│   ├── network/
│   │   ├── RedpotifyDns.kt     # FakeDNS preserve, poisoned-IP filter, DoH fallback, v4/v6 rotation
│   │   ├── NetworkFactory.kt   # Shared OkHttp pool, HTTP/SOCKS5 manual & split proxy, retry/backoff
│   │   ├── NetworkMonitor.kt   # ConnectivityManager callback for auto-resume on network switch
│   │   └── NetworkDiagnostics.kt # Service health checks + secret-redacted copyable report
│   ├── security/
│   │   └── EncryptedSessionStore.kt # Android Keystore AES-256-GCM sp_dc storage + full wipe
│   └── config/
│       └── SpotifyConfigRegistry.kt # Single updatable module: Pathfinder hashes, TOTP config, validation
├── data/
│   ├── spotify/
│   │   ├── SpotifyAuthClient.kt     # TOTP RFC-6238, server-time, /api/token, HTML session fallback
│   │   ├── SpotifyApiClient.kt      # Pathfinder v2 GraphQL + /v1/ writes (like, playlist CRUD/reorder)
│   │   └── SpotifyHomeBlender.kt    # Merges Spotify Home + local play history/top artists
│   ├── youtube/
│   │   ├── OkHttpDownloader.kt      # NewPipeExtractor Downloader backed by audio OkHttpClient
│   │   ├── YouTubeAudioExtractor.kt # NewPipeExtractor stream resolver + InnerTube WEB_REMIX search
│   │   ├── TrackMatcher.kt          # Scoring (title, artists, duration, ISRC, official vs live/remix/cover)
│   │   └── YouTubePlaybackHttp.kt   # googlevideo &range/&rn/POST-with-GET-fallback + UA alignment
│   ├── lyrics/
│   │   └── LrclibClient.kt          # LRCLIB synced LRC parser + plain fallback + Room cache
│   ├── sponsorblock/
│   │   └── SponsorBlockClient.kt    # SHA-256 4-hex privacy-preserving music_offtopic skipper
│   ├── local/
│   │   ├── RedpotifyDatabase.kt     # Room DB (exported schemas + explicit Migration tests)
│   │   ├── Entities.kt              # Tracks, HomeCache, TrackMatch, Lyrics, Downloads, PlayHistory, Stats
│   │   └── Daos.kt
│   ├── preferences/
│   │   └── SettingsRepository.kt    # DataStore: theme, language, proxy, quality (Wi-Fi/mobile), EQ, crossfade
│   ├── download/
│   │   ├── DownloadWorker.kt        # WorkManager foreground audio downloader
│   │   └── OfflineDownloadManager.kt
│   ├── export/
│   │   └── PlaylistTransferManager.kt # JSON / M3U playlist export & import
│   └── updater/
│       ├── UpdateChecker.kt         # GitHub Releases comparison, ABI asset selection, SHA-256 verify
│       └── DailyUpdateWorker.kt     # Optional once-daily WorkManager check
├── domain/
│   └── model/                       # Pure Kotlin immutable models (Track, Playlist, Album, Artist, Queue, etc.)
├── player/
│   ├── PlaybackService.kt           # Media3 MediaLibraryService (background, notification, BT, Android Auto)
│   ├── PlayerController.kt          # ExoPlayer, SimpleCache, gapless preload, crossfade, 403 re-resolve,
│   │                                # Equalizer/LoudnessEnhancer, sleep timer, SponsorBlock, autoplay radio
│   └── QueueManager.kt              # Pure Kotlin testable queue, shuffle, repeat, history, autoplay state
├── widget/
│   └── RedpotifyWidget.kt           # Glance AppWidget showing cover, title, artist, play/pause/skip
└── ui/
    ├── theme/                       # Brand #E50914 + black, Dark/AMOLED/Light themes, Vazirmatn, BidiUtils
    ├── components/                  # MiniPlayerBar, FullPlayerSheet, LyricsOverlay, TrackContextSheet,
    │                                # WrongSongPickerSheet, EqualizerSheet, QueueSheet, Skeletons
    └── screens/                     # LoginScreen, HomeScreen, SearchScreen, LibraryScreen,
                                     # PlaylistDetailScreen, AlbumScreen, ArtistScreen,
                                     # DownloadsScreen, StatsScreen, SettingsScreen, DiagnosticsScreen
```

---

## 3. Data Sources & No-Premium Guarantee

1. **Spotify Metadata & Account Writes (No Official Developer App / No Premium Required)**
   - **Auth**: Isolated `WebView` at `accounts.spotify.com/en/login` captures `sp_dc` cookie (with manual paste fallback). Stored AES-256-GCM encrypted in `noBackupFilesDir`; sign-out deletes file, Keystore key, and WebView cookies/storage.
   - **Token Exchange (3-tier resilience)**:
     1. Fetch latest TOTP secret dict (`xyloflake/spot-secrets-go`, fallback `git.gay/thereallo/totp-secrets`) + `open.spotify.com/api/server-time` → `GET /api/token` with RFC-6238 HMAC-SHA1 TOTP (`web-player` / `mobile-web-player`).
     2. User-configured / bundled fallback TOTP secret (`v61`) in `SpotifyConfigRegistry`.
     3. Direct `open.spotify.com` HTML `<script id="session">` extraction fallback (works even if Spotify rotates TOTP).
   - **Reads**: Pathfinder v2 GraphQL (`api-partner.spotify.com/pathfinder/v2/query`) with `client-token` from `clienttoken.spotify.com/v1/clienttoken` and dynamic JS-bundle SHA-256 hash auto-discovery (cached 6h, validated 64-hex, zero remote code execution). Covers `profileAttributes`, `home`/`homeV2`, `libraryV3`, `fetchLibraryTracks`, `fetchPlaylist`, `searchDesktop`, `getAlbum`, `queryArtistOverview`.
   - **Writes**: Real Spotify sync via Web Player session token (`PUT`/`DELETE /v1/me/tracks`, `POST /v1/users/{id}/playlists`, `POST`/`DELETE`/`PUT /v1/playlists/{id}/tracks`, plus Pathfinder `addToLibrary`/`removeFromLibrary`/`addToPlaylist`/`removeFromPlaylist` fallbacks). Every mutation verifies HTTP success and surfaces real errors; never fakes success.
   - **Home Blending**: Merges live Spotify Home sections + recently played + top artists with local Room play history (`recently_played` play counts & recency) and caches Home sections in Room for instant offline start.

2. **YouTube / YouTube Music Audio Resolution (Never Streams Spotify Audio)**
   - Fast candidate search via YouTube Music InnerTube `WEB_REMIX` + NewPipeExtractor fallback.
   - `TrackMatcher` scores candidates by normalized Unicode title/artist similarity (including Persian/Arabic character normalization `ي→ی`, `ك→ک`), duration delta, ISRC search bonus when available, official audio/Topic channel boost, and strong penalties for `live`, `remix`, `cover`, `karaoke`, `slowed`, `reverb`, `8d`, `instrumental` unless present in the Spotify title.
   - Permanent manual override ("Wrong song?" picker) stored in Room (`track_source_matches.is_manual_override = 1`) and never evicted by cache clear.
   - Audio stream extraction exclusively via `NewPipeExtractor v0.27.2` (zero `yt-dlp` binary). Streams played via Media3 `ExoPlayer` with `SimpleCache` (size-limited LRU) and `YouTubePlaybackHttp` (`&range`, `&rn`, POST-to-GET fallback, client-matched UA). Automatic re-resolution on HTTP 403 / expired stream URLs.

3. **Lyrics, SponsorBlock & Updates**
   - **LRCLIB**: `GET /api/get` exact match → `GET /api/search` fallback → Room cache. Supports timestamped `[mm:ss.xx]` synced lyrics with tap-to-seek and plain-text fallback.
   - **SponsorBlock**: Privacy-preserving 4-hex SHA-256 prefix lookup (`music_offtopic`, `intro`, `outro`, `selfpromo`).
   - **In-App Updater**: Queries `https://api.github.com/repos/shadowrunner12/RedpotifyAndroid/releases/latest` through the app's unified OkHttp client, selects matching device ABI (`arm64-v8a` or `universal`), downloads with progress, verifies SHA-256 against `SHA256SUMS.txt`, and launches Android's `ACTION_INSTALL_PACKAGE` / `FileProvider` installer (requesting `ACTION_MANAGE_UNKNOWN_APP_SOURCES` when needed).

---

## 4. Network Resilience (Iran / VPN-First Design)

- `RedpotifyDns` wraps `Dns.SYSTEM`:
  1. Preserves v2rayNG / sing-box FakeDNS (`198.18.0.0/15`, `fc00::/18`).
  2. Filters poisoned/private/bogon IPs (`10.10.34.x`, `10.0.0.0/8`, `100.64.0.0/10`, loopback, link-local).
  3. Routes `*.googlevideo.com` via domain-based DoH (`dns.google`, `cloudflare-dns.com`) first when FakeDNS is inactive so split-routing never hits domestic ISP IPs.
  4. Falls back to DoH for ANY host (Spotify, YouTube, LRCLIB, GitHub) when system DNS is poisoned or fails.
  5. Supports IPv4-only / IPv6-only / Auto family rotation on repeated playback transport errors.
- Separate OkHttp clients for **Spotify** vs **Audio/YouTube** supporting Direct, System/VPN, Manual HTTP/SOCKS5 proxy, and Split Proxy modes.
- Applied uniformly across Spotify, NewPipeExtractor, ExoPlayer, LRCLIB, SponsorBlock, Coil images, and GitHub updater.

---

## 5. Signing, Release & Testing Strategy

- **Persistent Release Keystore**: Generated once (RSA 4096 / PKCS12) after repo wipe, stored in GitHub Secrets (`REDPOTIFY_KEYSTORE_BASE64`, `REDPOTIFY_KEYSTORE_PASSWORD`, `REDPOTIFY_KEY_ALIAS`, `REDPOTIFY_KEY_PASSWORD`) and backed up locally.
- **Certificate Pinning**: Public SHA-256 certificate digest committed in `signing/release-cert-sha256.txt`. `release.yml` fails hard if keystore is missing or if `apksigner verify --print-certs` mismatches.
- **ABI Splits & Version Codes**: `applicationId = "io.redpotify.app"`. Each release increments `VERSION_CODE` in `version.properties`; ABI split outputs assign `versionCode = base * 10 + abiOffset` (`universal = +1`, `arm64-v8a = +2`), guaranteeing monotonic upgrades across every ABI.
- **Automated Verification**:
  - Unit tests: `TrackMatcher`, `SpotifyAuthClient` (RFC-6238 TOTP & cipher transform), `SpotifyConfigRegistry` validation & bundle hash extractor, `SpotifyApiClient` parsers, `RedpotifyDns` FakeDNS/poisoned-IP filtering, `QueueManager`, `LrclibClient` LRC parser, `SponsorBlockHandler`, `BidiUtils`, `UpdateChecker`.
  - `MockWebServer` tests: retry/backoff, 403 re-resolve, Spotify Pathfinder & write sync, LRCLIB, GitHub updater SHA-256 check.
  - Room migration tests (`MigrationTestHelper` with exported schemas).
  - Compose UI smoke tests & real in-place upgrade verification (`v0.x.y` → `v1.0.0` preserving local data) on Android Emulator in GitHub Actions.

---

## 6. Key Risks & Mitigations

| Risk | Mitigation |
|---|---|
| Spotify rotates TOTP secret or Pathfinder persisted-query hashes | Auto-fetch latest secret dict + live JS-bundle hash discovery + HTML `<script id="session">` fallback + user-editable `SpotifyConfigRegistry` settings screen |
| YouTube changes cipher/stream rules or returns HTTP 403 mid-song | `NewPipeExtractor v0.27.2` + weekly `update-extractor.yml` PR workflow + automatic 403 re-resolve & stream fallback + `YouTubePlaybackHttp` |
| Iranian ISP DNS poisoning (`10.10.34.x`) or VPN IPv6 stalls | `RedpotifyDns` poisoned-IP filter + DoH fallback + FakeDNS preservation + IPv4/IPv6 rotation + manual/split SOCKS5 proxy |
| R8 shrinking breaks `kotlinx.serialization`, NewPipeExtractor, or Media3 | Explicit keep rules in `app/proguard-rules.pro` + release APK verification in CI & emulator smoke test |
| APK size > 25 MB on `arm64-v8a` | `isMinifyEnabled = true`, `isShrinkResources = true`, ABI splits (`arm64-v8a` + universal), `localeFilters = ["en", "fa"]`, no bundled native binaries (`yt-dlp`/FFmpeg) |
| Accidental keystore loss breaking in-place upgrades | One keystore created once, backed up locally, stored in GitHub Secrets, SHA-256 pinned and enforced in `release.yml` |
