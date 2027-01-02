<div align="center">

**简体中文** · [English](README_EN.md)

<picture><source media="(prefers-color-scheme: dark)" srcset="docs/assets/banner-dark.svg"><img src="docs/assets/banner-light.svg" alt="AdBlock Pro — Android DNS, under your control" width="100%"></picture>

# AdBlock Pro

**不止于广告拦截**

面向 Android Root 的开源本地 DNS 过滤模块。基于轻量化自研 **AdBlockPro DNS** 核心，将「过滤、兼容、排错、管理」收敛为一套本地可控的工作流，并持续演进。

[![Release](https://img.shields.io/github/v/release/Ccmra404/AdBlock-Pro?style=flat-square&color=202124&label=Release)](https://github.com/Ccmra404/AdBlock-Pro/releases/latest)
[![License](https://img.shields.io/badge/License-GPL--3.0-202124?style=flat-square)](LICENSE)
[![Core](https://img.shields.io/badge/Core-AdBlockPro%20DNS-202124?style=flat-square)](docs/release-v0.15.9.md)

[![Platform: Android ARM64](https://img.shields.io/badge/Platform-Android%20ARM64-202124?style=flat-square&logo=android&logoColor=white)](#安装与校验)
[![Root: Required](https://img.shields.io/badge/Root-Required-202124?style=flat-square)](#安装与校验)
[![Root managers: KernelSU, Magisk, APatch](https://img.shields.io/badge/Managers-KernelSU%20%7C%20Magisk%20%7C%20APatch-202124?style=flat-square)](#安装与校验)

<a href="https://github.com/Ccmra404/AdBlock-Pro/releases/latest"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/assets/download-dark.svg"><img src="docs/assets/download-light.svg" alt="下载正式版 / Download latest stable release" width="260"></picture></a>

[项目官网](https://adblockpro.ccmra.top/) · [安装与校验](#安装与校验) · [使用指南](docs/guide.md) · [更新日志](https://github.com/Ccmra404/AdBlock-Pro/releases) · [问题反馈](https://github.com/Ccmra404/AdBlock-Pro/issues)

</div>

## 主要功能

- **本地 DNS 广告过滤**：轻量化自研 **AdBlockPro DNS** 核心（紧凑 Arena 规则引擎），兼容主流 AdGuard DNS 规则格式（原生支持 `$denyallow=`、`$dnstype=`、`$important`、`$badfilter`、安全 `$dnsrewrite`、HTTPS/SVCB 阻断与 DDR Canary 拦截）；支持 **Split-DNS 域名分流路由**（`[/域名/]上游` / `[//]上游`）、可选 **HTTPDNS 快速回退**、**GKI 原生 IPv6 TPROXY / 智能双栈**、可选 **零 MitM SNI/QUIC 防绕过** 与 **端到端链路自检**，广告过滤与系统 DNS 接管可独立控制。
- **[分应用 DNS 接管（TPROXY）](docs/application-filtering.md)**：Android 12+ 可按应用精确接管或排除，减少误拦截对正常应用的影响。
- **[VPN / TUN 智能避让](docs/vpn-compatibility.md)**：按需暂停与恢复 DNS 接管，支持看门狗自愈与临时 Root / 软重启兼容，减少代理冲突。
- **[应用域名观察、实时查询流与拦截排行](docs/shared-app-rules.md#短时应用观察)**：观察候选域名与实时 DNS 查询流，提供本周拦截排行与本地 SDK 预标注，支持按 `A` / `AAAA` / `HTTPS` 等记录类型追踪命中规则与真实订阅来源（可选 SNI 观察）。
- **[AI 辅助识别](docs/ai-domain-analysis.md)**（可选）：辅助判断域名用途与误杀排查，由用户确认是否拦截或放行。
- **[社区共享规则](docs/shared-app-rules.md)**：浏览与同步经维护者审核的规则，也可主动提交候选。

此外配套提供 **Jetpack Compose 纯原生伴侣 App（v0.2.5）**（澎湃 OS 4 超椭圆 `SquircleShape` 与液态玻璃底栏、Material 3 / 澎湃 Miuix 双风格、Loopback 认证直连、可视化域名分流向导、一键安装/升级，同时保持模块 WebUI 为轻量基础控制面）、统一规则订阅（内置推荐目录在线刷新、自定义 HTTPS 链接与链接编辑）、每日更新、个人黑白名单导入导出（支持 hosts / AdAway 格式）、`FB-*` 双向跟踪脱敏问题反馈、信任 Wi-Fi 自动暂停、上游 DNS 设置、端到端链路自检、配置备份与恢复以及运行日志。

## 界面预览

配套 **原生伴侣 App（v0.2.5）** 已采用澎湃 OS 4 超椭圆与液态玻璃设计语言，支持一键切换 **澎湃 Miuix** / Material 3、浅色/深色/跟随系统、多套主题色（含莫奈取色）与全局多档字号，模块同时保留轻量化 WebUI 控制面可用。下列配图待新一轮真机实拍更新，目前暂为稍早版本原生 App 截图（点击可查看原图）。

<table>
<tr>
<td width="50%" valign="top" align="center"><strong>总览</strong><br><sub>运行状态、本周拦截排行与快捷操作</sub><br><br><a href="docs/assets/screenshots/overview.png"><img src="docs/assets/screenshots/overview.png" alt="总览页示例" width="280"></a></td>
<td width="50%" valign="top" align="center"><strong>规则管理</strong><br><sub>深色 Miuix 与订阅列表</sub><br><br><a href="docs/assets/screenshots/rules-dark.png"><img src="docs/assets/screenshots/rules-dark.png" alt="深色规则管理示例" width="280"></a></td>
</tr>
<tr>
<td width="50%" valign="top" align="center"><strong>设置</strong><br><sub>浅色 Miuix 界面</sub><br><br><a href="docs/assets/screenshots/settings-miuix-light.png"><img src="docs/assets/screenshots/settings-miuix-light.png" alt="浅色 Miuix 设置页示例" width="280"></a></td>
<td width="50%" valign="top" align="center"><strong>分应用 DNS 接管（TPROXY）</strong><br><sub>按应用精确接管或排除</sub><br><br><a href="docs/assets/screenshots/app-filter-tproxy.png"><img src="docs/assets/screenshots/app-filter-tproxy.png" alt="分应用 DNS 接管（TPROXY）示例" width="280"></a></td>
</tr>
<tr>
<td width="50%" valign="top" align="center"><strong>拦截与缓存策略</strong><br><sub>响应模式、IPv6 智能双栈与防绕过策略</sub><br><br><a href="docs/assets/screenshots/dns-policy.png"><img src="docs/assets/screenshots/dns-policy.png" alt="拦截与缓存策略弹窗示例" width="280"></a></td>
<td width="50%" valign="top" align="center"><strong>应用内脱敏问题反馈</strong><br><sub>直接提交，自动脱敏</sub><br><br><a href="docs/assets/screenshots/feedback.png"><img src="docs/assets/screenshots/feedback.png" alt="应用内脱敏问题反馈弹窗示例" width="280"></a></td>
</tr>
</table>

<details>
<summary>更多功能：信任 Wi-Fi 与独立伴侣 App</summary>

- **信任 Wi-Fi 自动暂停**：设置 → 运行与接管 → 信任 Wi-Fi，可添加当前或手动输入 Wi-Fi 名称。详见[使用指南](docs/guide.md#信任-wi-fi-自动暂停)。
- **独立伴侣 App**：设置 → 关于 → 获取独立伴侣 App，可一键安装随包 APK（`AdBlock-Pro.apk`）。详见[使用指南](docs/guide.md#独立伴侣-app)。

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

- **分应用 DNS 接管（TPROXY）** — 在「设置 → DNS 与分流 → 选择应用」中按应用控制接管范围。关闭 TPROXY 时回退到基于 UID 的排除方式；启用后 Android 12+ 可按真实客户端 UID 精确归属，仍受共享 UID、应用内加密 DNS 与系统缓存影响。详见[应用过滤范围](docs/application-filtering.md)。
- **VPN / TUN 智能避让** — 周期检测活动 `tun*` / `wg*` / 自定义名称 L3 TUN（经 `tun_flags` 识别并排除 L2 TAP）接口与 NetProxy 状态，需要时暂停本模块 DNS 接管、保持核心运行，代理稳定停止后按用户偏好恢复。不承诺所有代理模式无冲突；手动指定代理、Fake-IP 分流或应用内加密 DNS 仍可能重叠，详见 [VPN 与代理兼容](docs/vpn-compatibility.md)。
- **应用域名观察与检查** — 选择目标应用进行 5–30 秒短时观察，支持按 `A` / `AAAA` / `HTTPS` 等多记录类型检查命中规则与真实订阅来源并一键加入个人拦截名单，辅助定位广告域名与误拦截。观察窗口可能混入后台请求，不等同于逐应用精确抓包；可选 SNI 观察仅作补充，详见 [共享应用广告规则](docs/shared-app-rules.md#短时应用观察)。
- **AI 辅助识别（可选）** — 按需配置 DeepSeek、硅基流动、OpenRouter、OpenAI 或本地 Ollama 等兼容接口，人工勾选 1–50 个域名并二次确认发送，辅助区分疑似广告/跟踪、正常服务与无法判断。可能产生 API 费用且判断有误差，不会自动修改名单或上传完整 DNS 日志，详见 [可选 AI 域名分析](docs/ai-domain-analysis.md)。

- **个人名单**：应用失败可重试；过滤关闭时不会强制开启，DNS 缓存可能影响即时表现。
- **社区规则**：用户检查预填 Issue 后主动提交，未审核内容不会进入公共库。规则命中不等于广告必然消失。

</details>

> **版本与验证**：v0.15.1 起使用自研 AdBlockPro DNS 核心并自动迁移旧版受支持字段；v0.15.9（伴侣 App v0.2.5）上线了 DoH HTTP/2 连接轮换、热缓存持久化（`warm-cache.bin`）、`fastest_addr` + DNS Rebind 防护、`$badfilter`/`$dnsrewrite`、可选零 MitM NFQUEUE QUIC+TLS SNI 防绕过、`FB-*` 双向问题反馈回执及平板双栏布局；此后 `main` 主线继续落地了 **GKI 原生 IPv6 TPROXY**、**AdGuard 风格 Split-DNS 域名分流（含伴侣 App 向导）**、**端到端链路自检**、**澎湃 OS 4 视觉与双栈/未绑定 UDP `sockdiag` 增强**。近期真机验证已在 KernelSU（Android 17 / ARM64）手机与平板完成，Magisk / APatch 及更多机型与代理组合仍需进一步实测反馈。

<details>
<summary>规则来源、导入与备份说明</summary>

- 内置 [10007](https://github.com/lingeringsound/10007_auto) 与 [秋风 AdGuard 全规则](https://github.com/TG-Twilight/AWAvenue-Ads-Rule)，附共享规则快照；本机白名单可覆盖放行，支持离线加载随包规则。
- TXT/JSON 个人黑白名单导入上限为 64 KB / 5,000 条。完整备份导出到 `Download/AdBlock Pro`，可能含账号与 AI 密钥，请妥善保管。
- 支持[上游 DNS 设置](docs/dns-upstreams.md)，主题默认跟随系统，也可手动切换。

</details>

## 安装与校验

> **安装包说明**：请在 [GitHub Releases](https://github.com/Ccmra404/AdBlock-Pro/releases/latest) 下载 `AdBlock-Pro-<版本>-arm64.zip`（附 `.sha256` 校验文件），或使用维护者提供的 [OpenList 镜像](https://pan.112589.xyz/本地文件/AdBlock-Pro)。
> **不要**刷入 GitHub 自动生成的 `Source code.zip`（缺少运行配置与初始化工具）；旧版带 `debug` 标记的构建仅用于诊断；当前 Debug ZIP 自动发布已暂缓。若安装时报错 **`curl is required for the local DNS management API.`**，说明下载了 **≤ `v0.13.0` 过期旧包**（`v0.13.1` 起已内置 `bin/curl`），请改从官方 Releases 或官网重新下载最新版。

1. 确认设备为 **Android ARM64**，已安装 **KernelSU**、**Magisk** 或 **APatch**（具备完整 BusyBox 与 IPv4 `iptables`，未对所有机型与 ROM 完成全量适配）。
2. 在 Root 管理器刷入 `AdBlock-Pro-<版本>-arm64.zip` 并重启。
3. 打开管理界面：可在 KernelSU / APatch 管理器直接打开模块 WebUI（Magisk 需兼容 `ksu.exec` 的宿主如 [WebUI X](https://github.com/MMRLApp/WebUI-X-Portable)），并在「设置 → 关于」一键安装随包内置的 **原生伴侣 App**（`AdBlock-Pro.apk`，也可从安装包解压手动安装）。详见 [管理器与工具兼容](docs/guide.md#管理器与工具兼容)。


<details>
<summary>安装前如何校验 SHA-256</summary>

将正式 ZIP 和对应 `.sha256` 文件下载到同一目录。以下以 v0.15.9 为例，请将文件名替换为实际下载的版本：

```bash
# Linux
sha256sum AdBlock-Pro-v0.15.9-arm64.zip
# macOS
shasum -a 256 AdBlock-Pro-v0.15.9-arm64.zip
```

```powershell
# Windows PowerShell
Get-FileHash -Algorithm SHA256 .\AdBlock-Pro-v0.15.9-arm64.zip
```

将计算得到的 64 位十六进制字符串与官方 Release 的 `.sha256` 文件核对（不区分大小写）；不一致时不要安装。

</details>

**配置与安全提示**：

- 模块 WebUI 是日常管理入口；高级 DNS 配置保存在 `/data/adb/adblockpro/abp-dns.json`，请勿在核心运行或远程编辑时覆盖复杂配置。
- 覆盖升级会保留现有订阅、个人名单与偏好；升级前建议在「设置 → 备份与恢复」导出完整备份。
- 备份可能包含账号、AI 密钥与个人名单，请勿公开 `/data/adb/adblockpro/admin.auth`、AI API 密钥或完整配置备份。

## 工作原理及限制

<p align="center">
  <a href="docs/assets/architecture.svg"><img src="docs/assets/architecture.svg" alt="AdBlock Pro DNS 过滤架构：Android 应用 → Root 模块接管 IPv4 TCP/UDP 53 → AdBlockPro DNS → 上游 DNS" width="680"></a>
</p>

- **工作路径**：模块在接管范围内将设备 **IPv4 明文 TCP/UDP 53** 查询重定向到本地 **AdBlockPro DNS**（`abp-dns`），命中拦截、未命中放行至上游 DNS；可选分应用 DNS 接管（TPROXY）按真实客户端 UID 精确控制范围。
- **控制面**：原生伴侣 App 优先通过本机 Loopback 认证接口直连核心（自动回退 `su`），WebUI 通过本机 Unix Socket 控制 `abp-dns`；核心配置与规则缓存在模块私有目录。
- **限制**：不是全流量代理，IPv6 DNS 默认关闭（可在「拦截与缓存策略」按需切换智能双栈/GKI IPv6 TPROXY 或强制阻断）；**私人 DNS（DoT）、应用内 DoH/HTTPDNS、IP 直连、显式代理、已缓存内容及与正文同域的广告**可能绕过（可选零 MitM SNI 阻断与基于 `abp-dns` 的明文+SNI 防护已在边界内尽量降低加密直连绕过）。

## 文档导航

| 主题 | 文档链接 |
| :--- | :--- |
| 安装、WebUI 与常见问题 | [完整使用指南](docs/guide.md) · [常见问题](docs/guide.md#常见问题) · [配置备份与恢复](docs/guide.md#导出与恢复默认设置) |
| 功能专项说明 | [VPN 与代理兼容](docs/vpn-compatibility.md) · [分应用 DNS 接管](docs/application-filtering.md) · [共享规则与观察](docs/shared-app-rules.md) · [AI 域名分析](docs/ai-domain-analysis.md) |
| 进阶设置与故障排查 | [DNS 上游设置](docs/dns-upstreams.md) · [Debug 版诊断](docs/adb-debug.md) · [网络诊断说明](docs/network-diagnostics.md) |
| 版本记录与规则审核 | [Releases 更新日志](https://github.com/Ccmra404/AdBlock-Pro/releases) · [v0.15.9 更新说明](docs/release-v0.15.9.md) · [规则来源维护](docs/rule-source-maintenance.md) · [升级与回退](docs/guide.md#从旧版-adguard-home-核心升级或回退) |

## 参与共建与支持

- **反馈与贡献**：提交 [GitHub Issue](https://github.com/Ccmra404/AdBlock-Pro/issues) 或在模块内使用「应用内脱敏问题反馈」；请附模块版本、Root 管理器、设备/Android 版本、复现步骤与脱敏日志；规则贡献见[共享规则贡献说明](docs/shared-app-rules.md#社区贡献)，代码/文档 PR 请见 [贡献指南](CONTRIBUTING.md)。
- **支持项目**：如果 AdBlock Pro 对你有帮助，欢迎在仓库右上角点亮一颗 **Star**，或在下方自愿支持项目持续维护。

<a id="support"></a>

### 自愿支持项目维护

如果这个项目节省了你的时间，欢迎在完全自愿的前提下通过支付宝或微信支持持续维护：

<p align="center">
  <a href="docs/assets/support/alipay.jpg"><img src="docs/assets/support/alipay.jpg" width="190" alt="支付宝收款码"></a>
  <a href="docs/assets/support/wechat.png"><img src="docs/assets/support/wechat.png" width="190" alt="微信收款码"></a>
</p>

## 来源与许可

由 **Ccmra404** 维护，采用 [GPL-3.0](LICENSE) 开源许可。感谢 [AdGuard Home](https://github.com/AdguardTeam/AdGuardHome)（旧版核心与规则格式参考）、[10007](https://github.com/lingeringsound/10007_auto)、[AWAvenue Ads Rule](https://github.com/TG-Twilight/AWAvenue-Ads-Rule)、[KernelSU](https://github.com/tiann/KernelSU)、[AndroidTProxyShell](https://github.com/CHIZI-0618/AndroidTProxyShell) 与 [go-openai](https://github.com/sashabaranov/go-openai)。第三方声明见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
