<div align="center">

[简体中文](README.md) · **English**

<picture><source media="(prefers-color-scheme: dark)" srcset="docs/assets/banner-dark.svg"><img src="docs/assets/banner-light.svg" alt="AdBlock Pro — Android DNS, under your control" width="100%"></picture>

# AdBlock Pro

**More than ad blocking.**

An open-source DNS ad blocker, per-app filtering and domain analysis module for rooted Android, built on the lightweight, self-developed **AdBlockPro DNS** core and compatible with mainstream AdGuard DNS rule formats.

[![Release](https://img.shields.io/github/v/release/Ccmra404/AdBlock-Pro?style=flat-square&color=202124&label=Release)](https://github.com/Ccmra404/AdBlock-Pro/releases/latest)
[![License](https://img.shields.io/badge/License-GPL--3.0-202124?style=flat-square)](LICENSE)
[![Core](https://img.shields.io/badge/Core-AdBlockPro%20DNS-202124?style=flat-square)](docs/release-v0.15.2.md)

[![Platform: Android ARM64](https://img.shields.io/badge/Platform-Android%20ARM64-202124?style=flat-square&logo=android&logoColor=white)](#installation)
[![Root: Required](https://img.shields.io/badge/Root-Required-202124?style=flat-square)](#installation)
[![Root managers: KernelSU, Magisk, APatch](https://img.shields.io/badge/Managers-KernelSU%20%7C%20Magisk%20%7C%20APatch-202124?style=flat-square)](#installation)

<a href="https://github.com/Ccmra404/AdBlock-Pro/releases/latest"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/assets/download-dark.svg"><img src="docs/assets/download-light.svg" alt="下载正式版 / Download latest stable release" width="260"></picture></a>

[Website](https://adblockpro.ccmra.top/en/) · [Installation](#installation) · [User guide (Chinese)](docs/guide.md) · [Releases](https://github.com/Ccmra404/AdBlock-Pro/releases) · [Issues](https://github.com/Ccmra404/AdBlock-Pro/issues)

</div>

## Features

- **Local DNS ad blocking** — lightweight, self-developed **AdBlockPro DNS** core, compatible with mainstream AdGuard DNS rule formats (native `$denyallow=`, `$dnstype=`, `$important` with strict fail-closed handling for unsupported modifiers); filtering and system DNS takeover are controlled separately.
- **[Per-app DNS takeover (TPROXY)](docs/application-filtering.md)** — on Android 12+, include or exclude apps with precise client-UID attribution to reduce compatibility side effects.
- **Trusted Wi-Fi auto-pause** — automatically pause DNS takeover while connected to selected Wi-Fi networks and restore it on disconnect; only Wi-Fi names are stored, with no location permission.
- **AdBlock Pro Companion** — a standalone companion app with launcher icon, Quick Settings tile and status widget, with no internet permission; installable in one tap from the module.
- **In-app redacted feedback** — submit issues directly from the WebUI with a sanitized diagnostic summary, without a GitHub login.
- **[VPN / TUN automatic bypass](docs/vpn-compatibility.md)** — pause and restore DNS takeover as needed to reduce proxy conflicts.
- **[Domain observation](docs/shared-app-rules.md)** — observe candidate domains, filter results and inspect matching rules and sources, with optional SNI observation.
- **[Optional AI-assisted classification](docs/ai-domain-analysis.md)** — assess domain purposes and confirm rules manually.
- **[Community shared rules](docs/shared-app-rules.md)** — browse and sync maintainer-reviewed rules, or submit a candidate.

Also includes unified rule subscriptions (online-refreshable curated catalog and custom HTTPS sources), daily updates, personal allow/block list import and export, upstream DNS settings, block and cache policies, configuration backup and restore, operation logs, and a WebUI with Material / Miuix styles, default minimal-white and color accents, and multi-tier font scaling.

## WebUI preview

Responsive WebUI with Material (default) and Miuix styles, light/dark/system themes, selectable accents (defaulting to minimal white), and multi-tier font scaling. Screenshots below are real-device captures on KernelSU (Chinese UI). Click an image to enlarge it.

<table>
<tr>
<td width="50%" valign="top" align="center"><strong>Overview</strong><br><sub>Status and shortcuts</sub><br><br><a href="docs/assets/screenshots/overview.png"><img src="docs/assets/screenshots/overview.png" alt="Overview demo" width="280"></a></td>
<td width="50%" valign="top" align="center"><strong>Rules</strong><br><sub>Dark Miuix subscriptions</sub><br><br><a href="docs/assets/screenshots/rules-dark.png"><img src="docs/assets/screenshots/rules-dark.png" alt="Dark rules demo" width="280"></a></td>
</tr>
<tr>
<td width="50%" valign="top" align="center"><strong>Settings</strong><br><sub>Light Miuix interface</sub><br><br><a href="docs/assets/screenshots/settings-miuix-light.png"><img src="docs/assets/screenshots/settings-miuix-light.png" alt="Light Miuix settings demo" width="280"></a></td>
<td width="50%" valign="top" align="center"><strong>Per-app DNS takeover (TPROXY)</strong><br><sub>Precise per-app control</sub><br><br><a href="docs/assets/screenshots/app-filter-tproxy.png"><img src="docs/assets/screenshots/app-filter-tproxy.png" alt="Per-app DNS takeover demo" width="280"></a></td>
</tr>
<tr>
<td width="50%" valign="top" align="center"><strong>Block and cache policy</strong><br><sub>Response mode and optimistic cache</sub><br><br><a href="docs/assets/screenshots/dns-policy.png"><img src="docs/assets/screenshots/dns-policy.png" alt="Block and cache policy demo" width="280"></a></td>
<td width="50%" valign="top" align="center"><strong>In-app redacted feedback</strong><br><sub>Direct submit, sanitized summary</sub><br><br><a href="docs/assets/screenshots/feedback.png"><img src="docs/assets/screenshots/feedback.png" alt="In-app feedback demo" width="280"></a></td>
</tr>
</table>

<details>
<summary>More: trusted Wi-Fi and the companion app</summary>

- **Trusted Wi-Fi auto-pause**: Settings → Runtime and takeover → Trusted Wi-Fi. See the [user guide](docs/guide.md#信任-wi-fi-自动暂停).
- **AdBlock Pro Companion**: Settings → About → Get companion app, one-tap install from the bundled `AdBlock-Pro.apk`. See the [user guide](docs/guide.md#独立伴侣-app).

</details>

## Rule workflow

Observe DNS requests for 5–30 seconds → optionally analyze selected domains with AI → confirm manually → apply personal rules or submit a candidate for community review. Personal changes apply separately; shared candidates require maintainer review.

<details>
<summary>Rule workflow details</summary>

- Personal list changes are applied individually without re-downloading subscriptions. Failed application can be retried; filtering is not forced on if disabled. DNS caches can delay the visible effect.
- Shared candidates are submitted manually as GitHub Issues and reviewed by maintainers before inclusion in shared snapshots.
- Observation captures DNS requests during a time window and may include background traffic; it does not prove per-app attribution. Optional SNI observation is a supplement. A matched rule does not guarantee that all ads disappear.

</details>

<details><summary>Technical boundaries and privacy</summary>

- Per-app TPROXY uses Android 12+ client-UID attribution; turning it off falls back to UID-based exclusion. Shared UIDs, in-app encrypted DNS and system caches still affect results.
- VPN compatibility monitors active tun*/wg* interfaces and NetProxy state. Verified NetProxy eBPF + Direct can coexist when no active tunnel is detected; TUN and non-Direct eBPF modes remain conservatively bypassed. Not all proxies or Fake-IP configurations are guaranteed compatible.
- Optional AI supports compatible endpoints (DeepSeek, SiliconFlow, OpenRouter, OpenAI and local Ollama). Only 1–50 user-selected domains are sent after confirmation; no complete DNS log is uploaded and rules are not modified automatically. Results can be wrong and API fees may apply.
- In-app feedback sends only the form content plus a sanitized diagnostic summary; passwords, keys, query histories and personal lists are removed before submission.

</details>

<details>
<summary>Bundled rules, imports and backups</summary>

- Bundled [10007](https://github.com/lingeringsound/10007_auto) and [AWAvenue Ads Rule](https://github.com/TG-Twilight/AWAvenue-Ads-Rule), shared rules and offline bundled rule loading.
- Personal TXT/JSON import limits: 64 KB / 5,000 entries. Complete configuration backups may contain credentials and API keys; keep them private.
- Includes diagnostics, block/cache policy and optional manual update checks.

</details>

## Installation

**Requirements:** rooted Android ARM64, KernelSU / Magisk / APatch, suitable BusyBox and IPv4 iptables. The v0.15.2 AdBlockPro DNS core, WebUI and companion app were recently tested on KernelSU (Android 17 / ARM64) and Magisk (Android 10 / ARM64, companion/WebUI/stats paths); APatch and broader device/proxy combinations remain unverified.

1. Download the official ARM64 module ZIP and matching SHA-256 file from [Releases](https://github.com/Ccmra404/AdBlock-Pro/releases/latest). A maintainer-provided [OpenList mirror](https://pan.112589.xyz/本地文件/AdBlock-Pro) is also available; verify the checksum. Do not install GitHub's automatically generated source archive. Automated Debug ZIP publishing is currently paused.
2. Install with your root manager and reboot.
3. Open the module WebUI. KernelSU/APatch can use their manager; Magisk requires a compatible ksu.exec WebUI host such as [WebUI X](https://github.com/MMRLApp/WebUI-X-Portable).


<details>
<summary>Verify the SHA-256 checksum before installation</summary>

Download the ZIP and its matching `.sha256` file to the same directory. Calculate the SHA-256 of the ZIP (replace the filename with the downloaded version):

```bash
# Linux
sha256sum AdBlock-Pro-v0.15.2-arm64.zip
# macOS
shasum -a 256 AdBlock-Pro-v0.15.2-arm64.zip
```

```powershell
# Windows PowerShell
Get-FileHash -Algorithm SHA256 .\AdBlock-Pro-v0.15.2-arm64.zip
```

Compare the 64 hexadecimal characters with the `.sha256` file from the official Release (case insensitive). Do not install if they differ.

</details>

The module WebUI is the everyday control surface. Advanced DNS settings live in `/data/adb/adblockpro/abp-dns.json`; do not overwrite complex configuration while the core is running. Upgrades preserve subscriptions, personal lists and preferences; export a full backup first. Never disclose `admin.auth`, AI keys or complete backups.

## How it works and limitations

The module redirects plaintext IPv4 TCP/UDP port 53 within its takeover scope to the local **AdBlockPro DNS** core (`abp-dns`). Matching requests are blocked; others go to the configured upstream DNS. Optional per-app TPROXY uses client-UID attribution for precise scope control. The WebUI talks to the core over a local Unix socket instead of a legacy browser dashboard.

IPv6 DNS takeover is disabled by default. Private DNS (DoT), app-level DoH/HTTPDNS, direct IP access, explicit proxies, cached content and ads on the same domain as desired content may bypass DNS filtering. This is not a full-traffic proxy.

## Documentation

Most detailed guides are currently in Chinese; the [English module description](docs/kernelsu-listing.md) is also available.

| Topic | Guide |
| :--- | :--- |
| Installation, settings, FAQ and backup | [User guide](docs/guide.md) |
| VPN, app filtering and domain analysis | [VPN compatibility](docs/vpn-compatibility.md) · [App filtering](docs/application-filtering.md) · [Observation and shared rules](docs/shared-app-rules.md) · [AI analysis](docs/ai-domain-analysis.md) |
| Maintenance | [Upstream DNS](docs/dns-upstreams.md) · [Network diagnostics](docs/network-diagnostics.md) · [Debug diagnostics](docs/adb-debug.md) · [Rule sources](docs/rule-source-maintenance.md) |
| Release notes and rollback | [Releases](https://github.com/Ccmra404/AdBlock-Pro/releases) · [v0.15.2 notes](docs/release-v0.15.2.md) · [Upgrade and rollback](docs/guide.md#从旧版-adguard-home-核心升级或回退) |

## Contribute and support

Report bugs via [Issues](https://github.com/Ccmra404/AdBlock-Pro/issues) or the in-app redacted feedback form, with module version, root manager, Android/device details, reproduction steps and sanitized logs. See [CONTRIBUTING](CONTRIBUTING.md) and [shared rules](docs/shared-app-rules.md) for contributions.

If AdBlock Pro helps you, consider giving this repository a Star so others can discover it. Optional donations are available in the [Chinese README](README.md#support).

## Credits and license

Maintained by **Ccmra404**, licensed under [GPL-3.0](LICENSE). Thanks to [AdGuard Home](https://github.com/AdguardTeam/AdGuardHome) (legacy core and rule-format reference), [10007](https://github.com/lingeringsound/10007_auto), [AWAvenue Ads Rule](https://github.com/TG-Twilight/AWAvenue-Ads-Rule), [KernelSU](https://github.com/tiann/KernelSU), [AndroidTProxyShell](https://github.com/CHIZI-0618/AndroidTProxyShell) and [go-openai](https://github.com/sashabaranov/go-openai). See [third-party notices](THIRD_PARTY_NOTICES.md).
