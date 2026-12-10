# AdBlock Pro

AdBlock Pro is a local DNS ad-blocking, per-app filtering, and domain-analysis module for rooted Android (`arm64-v8a`), powered by **AdGuard Home**.

## Key Features

- **Local AdGuard Home DNS Engine**: Runs AdGuard Home locally (`127.0.0.1:5591` redirect / native dashboard at `http://127.0.0.1:3000/`) with independent filtering and system DNS takeover toggles.
- **Per-App Filtering Control**: Include or exclude specific installed apps so excluded apps' new plaintext DNS queries bypass module takeover (subject to shared UIDs, DNS caching, and system-resolver behavior).
- **VPN / TUN & Proxy Compatibility**: Automatically detects active `tun*` / `wg*` interfaces and NetProxy `TUN` or non-`Direct` `eBPF` modes to pause DNS takeover without stopping the core; verified `NetProxy eBPF + Direct` mode can coexist when no tunnel interface is active.
- **Domain Observation & Rule Workflow**: Observe recent DNS queries for a target app, inspect rule matches, and add domains to personal allow/block lists (applied individually without re-downloading all subscriptions) or prepare a user-confirmed GitHub Issue candidate for community shared rules.
- **Optional AI-Assisted Classification**: Configure an OpenAI-compatible endpoint (such as DeepSeek, OpenAI, OpenRouter, or local Ollama) to classify user-selected observed domains before manual confirmation. No domains are sent without explicit user action, and personal/shared lists are never modified automatically.
- **Modern WebUI & Backup**: Material / Miuix interface styles, minimal-white default theme with light/dark/system modes and multi-level font scaling, unified subscription catalog, operation logs, and verified configuration backup/restore.

## Requirements & Boundaries

- **Architecture**: `arm64-v8a` Android devices with Root (`KernelSU`, `Magisk`, or `APatch`).
- **Scope**: Intercepts plaintext system DNS (`UDP/TCP 53`) managed by the module; Private DNS (DoT) and in-app DoH/DoT or hardcoded IPs may bypass DNS-level filtering.
- **Native Console**: `http://127.0.0.1:3000/` (default credentials `admin` / `password` — change on first use).
- **Support & Feedback**: Report issues or feature requests at [GitHub Issues](https://github.com/Ccmra404/AdBlock-Pro/issues).
