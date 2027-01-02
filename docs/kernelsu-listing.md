# AdBlock Pro

AdBlock Pro is a local DNS ad-blocking, per-app filtering, and domain-analysis module for rooted Android (`arm64-v8a`), built on the lightweight, self-developed **AdBlockPro DNS** core (`abp-dns`) and compatible with mainstream AdGuard DNS rule formats.

## Key Features

- **Lightweight AdBlockPro DNS Core**: A first-party Go DNS engine runs locally with independent filtering and system DNS takeover toggles, AdGuard-compatible rule syntax (`$denyallow=`, `$dnstype=`, `$important`, `$badfilter`, safe `$dnsrewrite`), persistent warm DNS cache (`warm-cache.bin`), optional `fastest_addr` TCP-443 RTT selection with DNS Rebind protection, and local Unix socket WebUI control. Advanced DNS settings live in `/data/adb/adblockpro/abp-dns.json`.
- **Per-App DNS Takeover (TPROXY) & Optional Zero-MitM SNI**: On Android 12+, kernel-level TPROXY attributes queries to the real client UID for per-app exclusion/inclusion and per-app domain rules (with automatic package-bound UID rebinding). An optional off-by-default NFQUEUE (`5595`) zero-MitM TLS + QUIC Initial SNI blocker assists against direct-IP/QUIC ad bypasses without root certificates.
- **Trusted Wi-Fi Auto-Pause**: Pause DNS takeover automatically while connected to selected Wi-Fi networks and restore it on disconnect. Only Wi-Fi names are stored; no location permission is requested.
- **AdBlock Pro Companion (v0.2.5)**: A native Jetpack Compose companion app (`AdBlock-Pro.apk`) with Material 3 / Miuix dual styles, tablet dual-column responsive layouts, authenticated loopback core control, launcher icon, Quick Settings tile, event-driven status notification, and one-tap install/upgrade alongside the bundled module WebUI.
- **In-App Redacted Feedback & Two-Way Tracking**: Submit redacted feedback directly from the App or WebUI without a GitHub login and track maintainer replies via stateless `FB-*` receipts in "My Records". Passwords, keys, query histories and personal lists are omitted.
- **VPN / TUN & Proxy Compatibility**: Automatically detects active L3 TUN (including custom interface names via `tun_flags`, excluding L2 TAP), `wg*` / `utun*` / `tailscale*` interfaces, and NetProxy `TUN` or non-`Direct` `eBPF` modes to pause DNS takeover without stopping the core; verified `NetProxy eBPF + Direct` mode can coexist when no tunnel interface is active.
- **Domain Observation & Multi-Type Check**: Observe recent DNS queries for a target app (with optional SNI observation), inspect rule matches across `A` / `AAAA` / `HTTPS` with subscription source names, and add domains to personal allow/block lists or prepare a user-confirmed GitHub Issue candidate for community shared rules.
- **Optional AI-Assisted Classification**: Configure an OpenAI-compatible endpoint (such as DeepSeek, OpenAI, OpenRouter, or local Ollama) to classify user-selected observed domains before manual confirmation. No domains are sent without explicit user action, and personal/shared lists are never modified automatically.
- **Modern WebUI & Backup**: Unified Miuix-style interface with a minimal-white default theme, light/dark/system modes, multi-level font scaling, unified subscription catalog, block/cache policy, operation logs, and verified configuration backup/restore.

## Requirements & Boundaries

- **Architecture**: `arm64-v8a` Android devices with Root (`KernelSU`, `Magisk`, or `APatch`).
- **Scope**: Intercepts plaintext system DNS (`UDP/TCP 53`) managed by the module; Private DNS (DoT) and in-app DoH/DoT or hardcoded IPs may bypass DNS-level filtering.
- **Upgrades**: v0.15.1+ automatically migrates supported legacy `AdGuardHome.yaml` fields (upstream DNS, subscriptions and personal rules) into `abp-dns.json`, and v0.15.2 adds safe legacy watchdog takeover on upgrades. The original file is kept; unsupported fields are skipped with warnings. Export a full backup before upgrading and avoid downgrading without one. If installation fails with `curl is required`, you flashed a legacy package (`<= v0.13.0`); download the latest official release (`v0.13.1+` bundles `bin/curl`).
- **Support & Feedback**: Report issues or feature requests at [GitHub Issues](https://github.com/Ccmra404/AdBlock-Pro/issues) or through the in-app redacted feedback form.
