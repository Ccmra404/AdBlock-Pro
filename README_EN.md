<div align="center">

[简体中文](README.md) · **English**

<picture><source media="(prefers-color-scheme: dark)" srcset="docs/assets/banner-dark.svg"><img src="docs/assets/banner-light.svg" alt="AdBlock Pro — Android DNS, under your control" width="100%"></picture>

# AdBlock Pro

**More than ad blocking.**

An open-source DNS ad blocker, per-app filtering and domain analysis module for rooted Android, powered by [AdGuard Home](https://github.com/AdguardTeam/AdGuardHome).

[![Release](https://img.shields.io/github/v/release/Ccmra404/AdBlock-Pro?style=flat-square&color=202124&label=Release)](https://github.com/Ccmra404/AdBlock-Pro/releases/latest)
[![License](https://img.shields.io/badge/License-GPL--3.0-202124?style=flat-square)](LICENSE)
[![Core](https://img.shields.io/badge/Core-AdGuard%20Home-202124?style=flat-square)](https://github.com/AdguardTeam/AdGuardHome)

[![Platform: Android ARM64](https://img.shields.io/badge/Platform-Android%20ARM64-202124?style=flat-square&logo=android&logoColor=white)](#installation)
[![Root: Required](https://img.shields.io/badge/Root-Required-202124?style=flat-square)](#installation)
[![Root managers: KernelSU, Magisk, APatch](https://img.shields.io/badge/Managers-KernelSU%20%7C%20Magisk%20%7C%20APatch-202124?style=flat-square)](#installation)

<a href="https://github.com/Ccmra404/AdBlock-Pro/releases/latest"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/assets/download-dark.svg"><img src="docs/assets/download-light.svg" alt="下载正式版 / Download latest stable release" width="260"></picture></a>

[Website](https://adblockpro.ccmra.top/en/) · [Installation](#installation) · [User guide (Chinese)](docs/guide.md) · [Releases](https://github.com/Ccmra404/AdBlock-Pro/releases) · [Issues](https://github.com/Ccmra404/AdBlock-Pro/issues)

</div>

## Features

- **Local DNS ad blocking** — powered by AdGuard Home, with separate filtering and system DNS takeover controls.
- **[VPN / TUN automatic bypass](docs/vpn-compatibility.md)** — pause and restore DNS takeover as needed to reduce proxy conflicts.
- **[Per-app filtering](docs/application-filtering.md)** — choose which apps participate in module DNS takeover.
- **[Domain observation](docs/shared-app-rules.md)** — observe candidate domains, filter results and inspect matching rules and sources.
- **[Optional AI-assisted classification](docs/ai-domain-analysis.md)** — assess domain purposes and confirm rules manually.
- **[Community shared rules](docs/shared-app-rules.md)** — browse and sync maintainer-reviewed rules, or submit a candidate.

Also includes unified rule subscriptions (online-refreshable curated catalog and custom HTTPS sources), daily updates, personal allow/block list import and export, upstream DNS settings, configuration backup and restore, operation logs, and a WebUI with Material / Miuix styles, default minimal-white and color accents, and multi-tier font scaling.

## WebUI preview

Responsive WebUI with Material (default) and Miuix styles, light/dark/system themes, selectable accents (defaulting to minimal white), and multi-tier font scaling. Screenshots below are real-device captures on KernelSU (Chinese UI). Click an image to enlarge it.

<table><tr><td width="50%" valign="top" align="center"><strong>VPN / TUN compatibility</strong><br><sub>Manage automatic bypass</sub><br><br><a href="docs/assets/screenshots/settings-vpn-app-filter.png"><img src="docs/assets/screenshots/settings-vpn-app-filter.png" alt="VPN automatic bypass status demo" width="280"></a></td><td width="50%" valign="top" align="center"><strong>Per-app filtering</strong><br><sub>Choose apps to exclude</sub><br><br><a href="docs/assets/screenshots/app-filter-demo.png"><img src="docs/assets/screenshots/app-filter-demo.png" alt="Per-app filtering demo" width="280"></a></td></tr><tr><td width="50%" valign="top" align="center"><strong>Domain observation</strong><br><sub>Search and inspect matching rules</sub><br><br><a href="docs/assets/screenshots/home-observation.png"><img src="docs/assets/screenshots/home-observation.png" alt="Domain observation demo" width="280"></a></td><td width="50%" valign="top" align="center"><strong>Optional AI analysis</strong><br><sub>Review classifications manually</sub><br><br><a href="docs/assets/screenshots/ai-analysis-demo.png"><img src="docs/assets/screenshots/ai-analysis-demo.png" alt="AI classification demo" width="280"></a></td></tr></table>

<details><summary>More screenshots: overview and dark theme</summary>

<table><tr><td width="50%" valign="top" align="center"><strong>Overview</strong><br><sub>Status and shortcuts</sub><br><br><a href="docs/assets/screenshots/home-overview.png"><img src="docs/assets/screenshots/home-overview.png" alt="Overview demo" width="280"></a></td><td width="50%" valign="top" align="center"><strong>Dark theme</strong><br><sub>Subscription management</sub><br><br><a href="docs/assets/screenshots/rules-dark.png"><img src="docs/assets/screenshots/rules-dark.png" alt="Dark rules demo" width="280"></a></td></tr></table>

</details>

## Rule workflow

Observe DNS requests for 5–30 seconds → optionally analyze selected domains with AI → confirm manually → apply personal rules or submit a candidate for community review. Personal changes apply separately; shared candidates require maintainer review.

<details>
<summary>Rule workflow details</summary>

- Personal list changes are applied individually without re-downloading subscriptions. Failed application can be retried; filtering is not forced on if disabled. DNS caches can delay the visible effect.
- Shared candidates are submitted manually as GitHub Issues and reviewed by maintainers before inclusion in shared snapshots.
- Observation captures DNS requests during a time window and may include background traffic; it does not prove per-app attribution. A matched rule does not guarantee that all ads disappear.

</details>

<details><summary>Technical boundaries and privacy</summary>

- VPN compatibility monitors active tun*/wg* interfaces and NetProxy state. Verified NetProxy eBPF + Direct can coexist when no active tunnel is detected; TUN and non-Direct eBPF modes remain conservatively bypassed. Not all proxies or Fake-IP configurations are guaranteed compatible.
- App exclusion applies to new plaintext DNS requests within module takeover, subject to shared UIDs, resolver behavior and caching; it is separate from global allowlists.
- Optional AI supports compatible endpoints (DeepSeek, SiliconFlow, OpenRouter, OpenAI and local Ollama). Only 1–50 user-selected domains are sent after confirmation; no complete DNS log is uploaded and rules are not modified automatically. Results can be wrong and API fees may apply.

</details>

<details>
<summary>Bundled rules, imports and backups</summary>

- Bundled [10007](https://github.com/lingeringsound/10007_auto) and [AWAvenue Ads Rule](https://github.com/TG-Twilight/AWAvenue-Ads-Rule), shared rules and offline bundled rule loading.
- Personal TXT/JSON import limits: 64 KB / 5,000 entries. Complete configuration backups may contain credentials and API keys; keep them private.
- Includes diagnostics and optional manual update checks.

</details>

## Installation

**Requirements:** rooted Android ARM64, KernelSU / Magisk / APatch, suitable BusyBox and IPv4 iptables. The v0.15.0 WebUI and AdGuard Home v1.0.2 upgrade were recently tested on KernelSU (Android 17 / ARM64); equivalent current Magisk/APatch host testing remains outstanding.

1. Download the official ARM64 module ZIP and matching SHA-256 file from [Releases](https://github.com/Ccmra404/AdBlock-Pro/releases/latest). A maintainer-provided [OpenList mirror](https://pan.112589.xyz/本地文件/AdBlock-Pro) is also available; verify the checksum. Do not install GitHub's automatically generated source archive. Automated Debug ZIP publishing is currently paused.
2. Install with your root manager and reboot.
3. Open the module WebUI. KernelSU/APatch can use their manager; Magisk requires a compatible ksu.exec WebUI host such as [WebUI X](https://github.com/MMRLApp/WebUI-X-Portable).


<details>
<summary>Verify the SHA-256 checksum before installation</summary>

Download the ZIP and its matching `.sha256` file to the same directory. Calculate the SHA-256 of the ZIP (replace the filename with the downloaded version):

```bash
# Linux
sha256sum AdBlock-Pro-v0.15.0-arm64.zip
# macOS
shasum -a 256 AdBlock-Pro-v0.15.0-arm64.zip
```

```powershell
# Windows PowerShell
Get-FileHash -Algorithm SHA256 .\AdBlock-Pro-v0.15.0-arm64.zip
```

Compare the 64 hexadecimal characters with the `.sha256` file from the official Release (case insensitive). Do not install if they differ.

</details>

The native AdGuard Home dashboard is at http://127.0.0.1:3000/ (local listener). Initial credentials: admin / password. Change the default password on first login; upgrades preserve existing credentials and configuration. Never disclose admin.auth, AI keys or complete backups.

## How it works and limitations

The module redirects plaintext IPv4 TCP/UDP port 53 within its takeover scope to local AdGuard Home. Matching requests are blocked; others go to the configured upstream DNS. IPv6 DNS takeover is disabled by default. Private DNS (DoT), app-level DoH/HTTPDNS, direct IP access, explicit proxies, cached content and ads on the same domain as desired content may bypass DNS filtering. This is not a full-traffic proxy.

## Documentation

Most detailed guides are currently in Chinese; the [English module description](docs/kernelsu-listing.md) is also available.

| Topic | Guide |
| :--- | :--- |
| Installation, settings, FAQ and backup | [User guide](docs/guide.md) |
| VPN, app filtering and domain analysis | [VPN compatibility](docs/vpn-compatibility.md) · [App filtering](docs/application-filtering.md) · [Observation and shared rules](docs/shared-app-rules.md) · [AI analysis](docs/ai-domain-analysis.md) |
| Maintenance | [Upstream DNS](docs/dns-upstreams.md) · [Network diagnostics](docs/network-diagnostics.md) · [Debug diagnostics](docs/adb-debug.md) · [Rule sources](docs/rule-source-maintenance.md) |
| Release notes and rollback | [Releases](https://github.com/Ccmra404/AdBlock-Pro/releases) · [Rollback guide](docs/guide.md) |

## Contribute and support

Report bugs via [Issues](https://github.com/Ccmra404/AdBlock-Pro/issues), with module version, root manager, Android/device details, reproduction steps and sanitized logs. See [CONTRIBUTING](CONTRIBUTING.md) and [shared rules](docs/shared-app-rules.md) for contributions.

If AdBlock Pro helps you, consider giving this repository a Star so others can discover it. Optional donations are available in the [Chinese README](README.md#support).

## Credits and license

Maintained by **Ccmra404**, licensed under [GPL-3.0](LICENSE). Thanks to [AdGuard Home](https://github.com/AdguardTeam/AdGuardHome), [10007](https://github.com/lingeringsound/10007_auto), [AWAvenue Ads Rule](https://github.com/TG-Twilight/AWAvenue-Ads-Rule), [KernelSU](https://github.com/tiann/KernelSU), [AndroidTProxyShell](https://github.com/CHIZI-0618/AndroidTProxyShell) and [go-openai](https://github.com/sashabaranov/go-openai). See [third-party notices](THIRD_PARTY_NOTICES.md).
