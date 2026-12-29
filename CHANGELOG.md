# Changelog

All notable changes to Redpotify for Android are documented here.

## [1.1.11] - 2026-12-29
- Fix TypeError: Illegal invocation on Chromium globalThis.trustedTypes by executing yt-dlp/ejs directly on Window with only setup.ts location assignments neutralized, and add real Chromium WebView instrumented regression test.

## [1.1.10] - 2026-12-29
- Sandbox yt-dlp/ejs Function(_result, code) with Object.defineProperty so setup.ts location assignment cannot reload EJS WebView and wipe warm cache, add cache_miss auto-recovery, unwrap nested FamilyOverrideDns, and skip opposite-family retry on cipher failure.

## [1.1.9] - 2026-12-29
- Fix false sign-in prompts from anonymous/NewPipe bot checks, replace hand-written cipher parser with yt-dlp/ejs 0.9.0 in isolated WebView, prioritize web_safari with 10s HLS probe timeout and TIMEOUT labels, match stream/HLS IPv4/IPv6 family with opposite-family player retry, and add structured failure verdicts + Test playback button in Diagnostics.

## [1.1.8] - 2026-12-28
- Solve /n/ challenge in HLS manifest URLs, avoid TCL cipher re-fetch loop with MAIN fallback, log zero-stream InnerTube responses (tv_downgraded visibility), and move OkHttp resetConnections off main thread.

## [1.1.7] - 2026-12-28
- Append streaming PO token as /pot/<token> path segment on HLS manifest URLs.

## [1.1.6] - 2026-12-28
- Align YouTube extraction with latest yt-dlp and NewPipe BotGuard PO Token: add ytcfg extraction (visitorData, dataSyncId, delegatedSessionId, userSessionId, sessionIndex, STS, playerId, loggedIn), sign SAPISIDHASH with userSessionId (_u), support 8-digit TCL STS (001 suffix) for tv_downgraded, add hidden WebView BotGuard PoTokenProvider (bound to dataSyncId when signed in and registered with NewPipeExtractor v0.27.2), align anonymous clients to tv_samsung & visionos, forward identical cookies/UA/visitorData across player, HLS probe & ExoPlayer, check logged_in=0 before blaming cookies, and destroy/clear login WebView after cookie capture.

## [1.1.5] - 2026-12-28
- Fix false YouTube cookie rejection after re-login: try cookie-authenticated clients (tv_auth, web_safari_auth) first when signed in, only blame saved cookies when a cookie-authenticated client actually returns LOGIN_REQUIRED, include full per-client attempt summary in playback errors, sync WEB/VISIONOS versions & SAPISID3PHASH with RedTube, prevent WebView login from immediately re-capturing stale cookies, and add Clear button in YouTube WebView login.

## [1.1.4] - 2026-12-28
- Fix HTTP 403 c=null timeout: preserve real client User-Agent on NewPipe fallback (prevent Firefox 140.0 override), parse path-based /c/ and /ip/ params on /videoplayback URLs, probe full HLS chain (master -> variant -> chunk) before accepting HLS or recording lastWorkingClient, probe NewPipe streams before playback, fail fast on HTTP 403/404/410/415/451 in ExoPlayer, and clear stale NetDiag.lastFailure on track load.

## [1.1.3] - 2026-12-28
- Fix playback hanging on loading and post-load crashes: add redacted crash handler & playback diagnostics log (viewable/shareable in Diagnostics), guard all PlayerController coroutines & PlaybackService startup, port RedTube stream probing (GET Range + DASH/POST fallback), add strict 20s budget with cancellable OkHttp header+body reads and guaranteed NewPipe fallback, remove per-stream fallback DASH manifest loop, remember lastWorkingClient, and add BufferingWatchdog.

## [1.1.2] - 2026-12-28
- Fix playback stuck on loading (stop swallowing ExoPlayer prepare errors, fast client ordering, bounded timeouts, HLS fallback) and fix missing Media3 background playback notification bar (addSession, MediaController binding, Next/Previous ForwardingPlayer, Android 13+ POST_NOTIFICATIONS permission)

## [1.1.1] - 2026-12-28
- Fix Home pull-to-refresh crash, remove duplicate Discover tab (keep all 18 genres inside Search), fix Netscape cookies.txt parser (BOM/CRLF/spaces + direct file import), and remove gap below MiniPlayer bar

## [1.1.0] - 2026-12-27
- YouTube WebView/cookie sign-in & multi-client playback fix, Room v3 library/playlist caching, 10-14 Home shelves, Discover genres tab, Spotify-grade UI redesign (modern bottom bar, persistent MiniPlayer, 100% opaque FullPlayer, fixed Settings layout)

## [1.0.0] - 2026-12-27
- Full v1.0.0 release: Spotify web-session login, blended Home feed, library & synced writes, track matching & Media3 playback, LRCLIB synced lyrics, SponsorBlock, offline WorkManager downloads, Glance widget, Android Auto, listening stats, playlist export/import, Iran/VPN DNS & split proxy, diagnostics, and SHA-256 verified in-app updates.

## [0.1.1] - 2026-12-27
- Milestone 2: Spotify WebView/sp_dc login, Room DB, library, search, and detail screens; fix apksigner digest parsing in release workflow.

## [0.1.0] - 2026-12-27
- Initial native Android skeleton (Kotlin, Jetpack Compose Material 3, Vazirmatn + BiDi/RTL, red/black brand identity).
- Iran/VPN-resilient network layer: `RedpotifyDns` (FakeDNS preservation, poisoned-IP filtering, DoH fallback, IPv4/IPv6 rotation), manual/split HTTP & SOCKS5 proxy support, and network diagnostics.
- Updatable `SpotifyConfigRegistry` module with SHA-256 hash validation and no remote code execution.
- Android Keystore AES-256-GCM encrypted session store.
- In-app GitHub Releases updater with ABI selection, SHA-256 verification, and system installer flow.
- CI, signed release workflow with certificate SHA-256 pinning, and weekly NewPipeExtractor update workflow.
