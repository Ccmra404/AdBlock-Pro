<div align="center">

**简体中文** · [English](README_EN.md)

<picture><source media="(prefers-color-scheme: dark)" srcset="docs/assets/banner-dark.svg"><img src="docs/assets/banner-light.svg" alt="AdBlock Pro — Android DNS, under your control" width="100%"></picture>

# AdBlock Pro

**不止于广告拦截**

基于 [AdGuard Home](https://github.com/AdguardTeam/AdGuardHome) 的 Android Root DNS 广告过滤、应用级控制与域名分析模块。

[![Release](https://img.shields.io/github/v/release/Ccmra404/AdBlock-Pro?style=flat-square&color=202124&label=Release)](https://github.com/Ccmra404/AdBlock-Pro/releases/latest)
[![License](https://img.shields.io/badge/License-GPL--3.0-202124?style=flat-square)](LICENSE)
[![Core](https://img.shields.io/badge/Core-AdGuard%20Home-202124?style=flat-square)](https://github.com/AdguardTeam/AdGuardHome)

[![Platform: Android ARM64](https://img.shields.io/badge/Platform-Android%20ARM64-202124?style=flat-square&logo=android&logoColor=white)](#安装与校验)
[![Root: Required](https://img.shields.io/badge/Root-Required-202124?style=flat-square)](#安装与校验)
[![Root managers: KernelSU, Magisk, APatch](https://img.shields.io/badge/Managers-KernelSU%20%7C%20Magisk%20%7C%20APatch-202124?style=flat-square)](#安装与校验)

<a href="https://github.com/Ccmra404/AdBlock-Pro/releases/latest"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/assets/download-dark.svg"><img src="docs/assets/download-light.svg" alt="下载正式版 / Download latest stable release" width="260"></picture></a>

[项目官网](https://adblockpro.ccmra.top/) · [安装与校验](#安装与校验) · [使用指南](docs/guide.md) · [更新日志](https://github.com/Ccmra404/AdBlock-Pro/releases) · [问题反馈](https://github.com/Ccmra404/AdBlock-Pro/issues)

</div>

## 主要功能

- **本地 DNS 广告过滤**：基于 AdGuard Home，独立控制广告过滤与系统 DNS 接管。
- **[VPN / TUN 智能避让](docs/vpn-compatibility.md)**：按需暂停与恢复 DNS 接管，减少代理冲突。
- **[应用级过滤](docs/application-filtering.md)**：按应用选择参与或绕过模块 DNS 接管。
- **[应用域名观察](docs/shared-app-rules.md#短时应用观察)**：观察候选域名，搜索、筛选并追踪命中规则与来源。
- **[AI 辅助识别](docs/ai-domain-analysis.md)**（可选）：辅助判断域名用途，由用户确认是否拦截。
- **[社区共享规则](docs/shared-app-rules.md)**：浏览与同步经维护者审核的规则，也可主动提交候选。

此外支持统一规则订阅（内置推荐目录在线刷新与自定义 HTTPS 链接）、每日更新、个人黑白名单导入导出、上游 DNS 设置、配置备份与恢复、运行日志，以及 Material / Miuix 双界面风格、极简白等多主题与多档字号切换。

## 界面预览

新版 WebUI 默认采用极简白主题与 Material 风格，支持切换 Miuix 风格、浅色/深色/跟随系统、主题色与多档字号。下图为 KernelSU 真机实拍截图；点击可查看原图。

<table>
<tr>
<td width="50%" valign="top" align="center"><strong>VPN / TUN 智能避让</strong><br><sub>按需暂停接管，保留过滤核心</sub><br><br><a href="docs/assets/screenshots/settings-vpn-app-filter.png"><img src="docs/assets/screenshots/settings-vpn-app-filter.png" alt="VPN 自动旁路状态示例" width="280"></a></td>
<td width="50%" valign="top" align="center"><strong>应用级过滤</strong><br><sub>单独排除有兼容问题的应用</sub><br><br><a href="docs/assets/screenshots/app-filter-demo.png"><img src="docs/assets/screenshots/app-filter-demo.png" alt="按应用选择参与或排除 DNS 接管" width="280"></a></td>
</tr>
<tr>
<td width="50%" valign="top" align="center"><strong>域名观察</strong><br><sub>追踪候选域名及规则来源</sub><br><br><a href="docs/assets/screenshots/home-observation.png"><img src="docs/assets/screenshots/home-observation.png" alt="域名观察搜索、筛选及命中规则" width="280"></a></td>
<td width="50%" valign="top" align="center"><strong>AI 辅助识别</strong><br><sub>分类分析，人工决定是否拦截</sub><br><br><a href="docs/assets/screenshots/ai-analysis-demo.png"><img src="docs/assets/screenshots/ai-analysis-demo.png" alt="AI 域名分类与人工确认" width="280"></a></td>
</tr>
</table>

<details>
<summary>更多界面：总览与深色规则管理</summary>

<table><tr><td width="50%" valign="top" align="center"><strong>总览</strong><br><sub>运行状态与快捷操作</sub><br><br><a href="docs/assets/screenshots/home-overview.png"><img src="docs/assets/screenshots/home-overview.png" alt="总览页示例" width="280"></a></td><td width="50%" valign="top" align="center"><strong>深色主题</strong><br><sub>订阅与规则管理</sub><br><br><a href="docs/assets/screenshots/rules-dark.png"><img src="docs/assets/screenshots/rules-dark.png" alt="深色规则管理示例" width="280"></a></td></tr></table>

</details>

## 规则维护

发现广告或误拦截 → 短时域名观察 → 可选 AI 分析 → 人工确认 → 个人规则或社区候选。个人名单可单独应用，共享候选须经维护者审核。

<details>
<summary>查看完整规则维护流程图</summary>

<p align="center">
<picture><source media="(prefers-color-scheme: dark)" srcset="docs/assets/rule-workflow-dark.svg"><img src="docs/assets/rule-workflow-light.svg" alt="观察 DNS → 可选 AI 分析 → 人工确认 → 个人名单或社区审核" width="520"></picture>
</p>

</details>

<details>
<summary>功能边界与隐私说明</summary>

- **VPN / TUN 智能避让** — 周期检测活动 `tun*` / `wg*` 接口与 NetProxy 状态，需要时暂停本模块 DNS 接管、保持核心运行，代理稳定停止后按用户偏好恢复。不承诺所有代理模式无冲突；手动指定代理、Fake-IP 分流或应用内加密 DNS 仍可能重叠，详见 [VPN 与代理兼容](docs/vpn-compatibility.md)。
- **应用级过滤控制** — 在「设置 → 应用过滤」按应用选择参与或排除本模块 DNS 接管。排除后，**该应用的新明文 DNS 请求绕过本模块接管**，与全局域名白名单相互独立；受共享 UID、系统 DNS 缓存及系统解析器等边界限制，详见 [应用过滤范围](docs/application-filtering.md)。
- **应用域名观察** — 选择目标应用进行 5–30 秒短时观察，支持搜索、筛选拦截结果并查看命中规则与来源，辅助定位广告域名与误拦截。观察窗口可能混入后台请求，不等同于逐应用精确抓包，详见 [共享应用广告规则](docs/shared-app-rules.md#短时应用观察)。
- **AI 辅助识别（可选）** — 按需配置 DeepSeek、硅基流动、OpenRouter、OpenAI 或本地 Ollama 等兼容接口，人工勾选 1–50 个域名并二次确认发送，辅助区分疑似广告/跟踪、正常服务与无法判断。可能产生 API 费用且判断有误差，不会自动修改名单或上传完整 DNS 日志，详见 [可选 AI 域名分析](docs/ai-domain-analysis.md)。

- **个人名单**：应用失败可重试；过滤关闭时不会强制开启，DNS 缓存可能影响即时表现。
- **社区规则**：用户检查预填 Issue 后主动提交，未审核内容不会进入公共库。规则命中不等于广告必然消失。

</details>

> **版本与验证**：v0.15.0 已包含 AdGuard Home v1.0.2、统一规则订阅与 Material / Miuix 双风格 WebUI。近期真机验证在 KernelSU（Android 17 / ARM64）完成，Magisk / APatch 最新宿主尚未完成同轮独立实测。

<details>
<summary>规则来源、导入与备份说明</summary>

- 内置 [10007](https://github.com/lingeringsound/10007_auto) 与 [秋风 AdGuard 全规则](https://github.com/TG-Twilight/AWAvenue-Ads-Rule)，附共享规则快照；本机白名单可覆盖放行，支持离线加载随包规则。
- TXT/JSON 个人黑白名单导入上限为 64 KB / 5,000 条。完整备份导出到 `Download/AdBlock Pro`，可能含账号与 AI 密钥，请妥善保管。
- 支持[上游 DNS 设置](docs/dns-upstreams.md)，主题默认跟随系统，也可手动切换。

</details>

## 安装与校验

> **安装包说明**：请在 [GitHub Releases](https://github.com/Ccmra404/AdBlock-Pro/releases/latest) 下载 `AdBlock-Pro-<版本>-arm64.zip`（附 `.sha256` 校验文件），或使用维护者提供的 [OpenList 镜像](https://pan.112589.xyz/本地文件/AdBlock-Pro)。
> **不要**刷入 GitHub 自动生成的 `Source code.zip`（缺少运行配置与初始化工具）；旧版带 `debug` 标记的构建仅用于诊断；当前 Debug ZIP 自动发布已暂缓。

1. 确认设备为 **Android ARM64**，已安装 **KernelSU**、**Magisk** 或 **APatch**（具备完整 BusyBox 与 IPv4 `iptables`，未对所有机型与 ROM 完成全量适配）。
2. 在 Root 管理器刷入 `AdBlock-Pro-<版本>-arm64.zip` 并重启。
3. 打开模块 WebUI：KernelSU / APatch 可从管理器直接打开；Magisk 需使用兼容 `ksu.exec` 的 WebUI 宿主（如 [WebUI X](https://github.com/MMRLApp/WebUI-X-Portable)，详见 [管理器与工具兼容](docs/guide.md#管理器与工具兼容)）。


<details>
<summary>安装前如何校验 SHA-256</summary>

将正式 ZIP 和对应 `.sha256` 文件下载到同一目录。以下以 v0.15.0 为例，请将文件名替换为实际下载的版本：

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

将计算得到的 64 位十六进制字符串与官方 Release 的 `.sha256` 文件核对（不区分大小写）；不一致时不要安装。

</details>

**原生 AdGuard Home 后台与安全提示**：

- 本机地址：`http://127.0.0.1:3000/`（仅监听本机）。首次安装默认账号 `admin`、密码 `password`，覆盖安装保留现有配置与账密。
- **建议首次登录后立即修改默认密码**；切勿公开 `/data/adb/adblockpro/admin.auth`、AI API 密钥或完整配置备份。

## 工作原理及限制

<p align="center">
  <a href="docs/assets/architecture.svg"><img src="docs/assets/architecture.svg" alt="AdBlock Pro DNS 过滤架构：Android 应用 → Root 模块接管 IPv4 TCP/UDP 53 → 本地 AdGuard Home → 上游 DNS" width="680"></a>
</p>

- **工作路径**：模块在接管范围内将设备 **IPv4 明文 TCP/UDP 53** 查询重定向到本地 AdGuard Home，命中拦截、未命中放行至上游 DNS。
- **限制**：不是全流量代理，IPv6 DNS 默认不接管；**私人 DNS（DoT）、应用内 DoH/HTTPDNS、IP 直连、显式代理、已缓存内容及与正文同域的广告**可能绕过。

## 文档导航

| 主题 | 文档链接 |
| :--- | :--- |
| 安装、WebUI 与常见问题 | [完整使用指南](docs/guide.md) · [常见问题](docs/guide.md#常见问题) · [配置备份与恢复](docs/guide.md#导出与恢复默认设置) |
| 功能专项说明 | [VPN 与代理兼容](docs/vpn-compatibility.md) · [应用过滤范围](docs/application-filtering.md) · [共享规则与观察](docs/shared-app-rules.md) · [AI 域名分析](docs/ai-domain-analysis.md) |
| 进阶设置与故障排查 | [DNS 上游设置](docs/dns-upstreams.md) · [Debug 版诊断](docs/adb-debug.md) · [网络诊断说明](docs/network-diagnostics.md) |
| 版本记录与规则审核 | [Releases 更新日志](https://github.com/Ccmra404/AdBlock-Pro/releases) · [规则来源维护](docs/rule-source-maintenance.md) · [回退指南](docs/guide.md#从-adguard-home-10-回退) |

## 参与共建与支持

- **反馈与贡献**：提交 [GitHub Issue](https://github.com/Ccmra404/AdBlock-Pro/issues) 时请附模块版本、Root 管理器、设备/Android 版本、复现步骤与脱敏日志；规则贡献见[共享规则贡献说明](docs/shared-app-rules.md#社区贡献)，代码/文档 PR 请见 [贡献指南](CONTRIBUTING.md)。
- **支持项目**：如果 AdBlock Pro 对你有帮助，欢迎在仓库右上角点亮一颗 **Star**，或在下方自愿支持项目持续维护。

<a id="support"></a>

### 自愿支持项目维护

如果这个项目节省了你的时间，欢迎在完全自愿的前提下通过支付宝或微信支持持续维护：

<p align="center">
  <a href="docs/assets/support/alipay.jpg"><img src="docs/assets/support/alipay.jpg" width="190" alt="支付宝收款码"></a>
  <a href="docs/assets/support/wechat.png"><img src="docs/assets/support/wechat.png" width="190" alt="微信收款码"></a>
</p>

## 来源与许可

由 **Ccmra404** 维护，采用 [GPL-3.0](LICENSE) 开源许可。感谢 [AdGuard Home](https://github.com/AdguardTeam/AdGuardHome)、[10007](https://github.com/lingeringsound/10007_auto)、[AWAvenue Ads Rule](https://github.com/TG-Twilight/AWAvenue-Ads-Rule)、[KernelSU](https://github.com/tiann/KernelSU)、[AndroidTProxyShell](https://github.com/CHIZI-0618/AndroidTProxyShell) 与 [go-openai](https://github.com/sashabaranov/go-openai)。第三方声明见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
