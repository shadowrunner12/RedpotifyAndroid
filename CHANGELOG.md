# Changelog

All notable changes to Redpotify for Android are documented here.

## [0.1.1] - 2026-12-27
- Milestone 2: Spotify WebView/sp_dc login, Room DB, library, search, and detail screens; fix apksigner digest parsing in release workflow.

## [0.1.0] - 2026-12-27
- Initial native Android skeleton (Kotlin, Jetpack Compose Material 3, Vazirmatn + BiDi/RTL, red/black brand identity).
- Iran/VPN-resilient network layer: `RedpotifyDns` (FakeDNS preservation, poisoned-IP filtering, DoH fallback, IPv4/IPv6 rotation), manual/split HTTP & SOCKS5 proxy support, and network diagnostics.
- Updatable `SpotifyConfigRegistry` module with SHA-256 hash validation and no remote code execution.
- Android Keystore AES-256-GCM encrypted session store.
- In-app GitHub Releases updater with ABI selection, SHA-256 verification, and system installer flow.
- CI, signed release workflow with certificate SHA-256 pinning, and weekly NewPipeExtractor update workflow.
