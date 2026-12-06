<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/assets/banner-dark.svg">
  <source media="(prefers-color-scheme: light)" srcset="docs/assets/banner-light.svg">
  <img src="docs/assets/banner-light.svg" alt="AdBlock Pro — 不止于广告拦截" width="100%">
</picture>

# AdBlock Pro · 不止于广告拦截

为 Android Root 用户打造的 DNS 广告过滤、应用级控制与域名分析工具，基于 [AdGuard Home](https://github.com/AdguardTeam/AdGuardHome)。

**Android ARM64 · KernelSU / Magisk / APatch**

[![Release](https://img.shields.io/github/v/release/Ccmra404/AdBlock-Pro-next?style=flat-square&color=6750A4&label=Release)](https://github.com/Ccmra404/AdBlock-Pro-next/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/Ccmra404/AdBlock-Pro-next/total?style=flat-square&color=6750A4&label=Downloads)](https://github.com/Ccmra404/AdBlock-Pro-next/releases)
[![License](https://img.shields.io/badge/License-GPL--3.0-6750A4?style=flat-square)](LICENSE)
[![Core](https://img.shields.io/badge/Core-AdGuard%20Home-6750A4?style=flat-square)](https://github.com/AdguardTeam/AdGuardHome)
[![Stars](https://img.shields.io/github/stars/Ccmra404/AdBlock-Pro-next?style=flat-square&color=6750A4)](https://github.com/Ccmra404/AdBlock-Pro-next/stargazers)

[**下载正式版**](https://github.com/Ccmra404/AdBlock-Pro-next/releases/latest)　·　[安装与校验](#安装与校验)　·　[使用指南](docs/guide.md)　·　[更新日志](https://github.com/Ccmra404/AdBlock-Pro-next/releases)　·　[问题反馈](https://github.com/Ccmra404/AdBlock-Pro-next/issues)

</div>

> **版本与验证说明**：当前最新正式版为 **v0.14.8**。下文展示的 Material 3 五页新版 WebUI 已合并至 `main` 分支，待后续正式版发布（具体范围以正式 Release 为准）。近期 WebUI 真机验证在 **KernelSU** 完成，最新 **Magisk / APatch** 宿主尚未独立完成同轮实测。

## 四个核心差异化能力

- **VPN / TUN 智能避让** — 周期检测活动 `tun*` / `wg*` 接口与 NetProxy 状态，需要时暂停本模块 DNS 接管、保持核心运行，代理稳定停止后按用户偏好恢复。不承诺所有代理模式无冲突；手动指定代理、Fake-IP 分流或应用内加密 DNS 仍可能重叠，详见 [VPN 与代理兼容](docs/vpn-compatibility.md)。
- **应用级过滤控制** — 在「设置 → 应用过滤」按应用选择参与或排除本模块 DNS 接管。排除后，**该应用的新明文 DNS 请求绕过本模块接管**，与全局域名白名单相互独立；受共享 UID、系统 DNS 缓存及系统解析器等边界限制，详见 [应用过滤范围](docs/application-filtering.md)。
- **应用域名观察** — 选择目标应用进行 5–30 秒短时观察，支持搜索、筛选拦截结果并查看命中规则与来源（v0.14.8 已内置），辅助定位广告域名与误拦截。观察窗口可能混入后台请求，不等同于逐应用精确抓包，详见 [共享应用广告规则](docs/shared-app-rules.md#短时应用观察)。
- **AI 辅助识别（可选）** — 按需配置 DeepSeek、硅基流动、OpenRouter、OpenAI 或本地 Ollama 等兼容接口，人工勾选 1–50 个域名并二次确认发送，辅助区分疑似广告/跟踪、正常服务与无法判断。可能产生 API 费用且判断有误差，不会自动修改名单或上传完整 DNS 日志，详见 [可选 AI 域名分析](docs/ai-domain-analysis.md)。

## 规则维护工作流

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/rule-workflow-dark.svg">
    <source media="(prefers-color-scheme: light)" srcset="docs/assets/rule-workflow-light.svg">
    <img src="docs/assets/rule-workflow-light.svg" alt="规则维护工作流：发现广告 → 选应用短时观察 → 可选 AI 辅助分析（可跳过） → 人工确认 → 个人拦截名单或社区候选审核" width="680">
  </picture>
</p>

`发现广告 / 误拦截` → `选应用短时观察（5–30 秒）` → `可选 AI 辅助分析（可跳过）` → `人工勾选确认`：
- **个人路径**：合并到个人拦截名单，**自动单独应用，无需更新全部订阅**；应用失败可手动重试，过滤处于关闭状态时不会强制开启，系统与浏览器 DNS 缓存可能影响即时表现。
- **社区路径**：在共享规则库点击「提交候选」生成预填 GitHub Issue 草稿，用户检查并手动提交后，经维护者审核更新共享规则快照；未审核内容不会自动进入公共库。
- **边界**：规则命中仅表示域名被拦截，不等同于应用内所有广告必然消失。

## 功能与界面预览

以下截图来自新版 Material 3 WebUI（`main` 分支预览），均使用本地示例数据渲染，无真实设备隐私信息。

<table>
  <tr>
    <td width="50%" valign="top">
      <a href="docs/assets/screenshots/app-filter-demo.png"><img src="docs/assets/screenshots/app-filter-demo.png" width="100%" alt="应用过滤选择与排除界面（演示数据）"></a>
      <p><strong>应用级过滤控制</strong>（演示数据 · <code>main</code>）<br>按应用开关参与或排除模块 DNS 接管，排除列表与全局白名单独立。</p>
    </td>
    <td width="50%" valign="top">
      <a href="docs/assets/screenshots/ai-analysis-demo.png"><img src="docs/assets/screenshots/ai-analysis-demo.png" width="100%" alt="AI 域名分析结果界面（演示数据）"></a>
      <p><strong>可选 AI 域名分析结果</strong>（演示数据 · <code>main</code>）<br>分类展示疑似广告/跟踪、正常服务与无法判断，正常服务不可批量拦截。</p>
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <a href="docs/assets/screenshots/home-observation.png"><img src="docs/assets/screenshots/home-observation.png" width="100%" alt="域名观察结果：搜索、筛选与操作（演示数据）"></a>
      <p><strong>域名观察搜索与筛选</strong>（演示数据 · <code>main</code>）<br>筛选已拦截或全部域名，查看命中规则后导入个人名单或交由 AI 辅助。</p>
    </td>
    <td width="50%" valign="top">
      <a href="docs/assets/screenshots/settings-vpn-app-filter.png"><img src="docs/assets/screenshots/settings-vpn-app-filter.png" width="100%" alt="设置页：DNS 接管与 VPN/TUN 自动兼容（演示数据）"></a>
      <p><strong>VPN / TUN 自动兼容</strong>（演示数据 · <code>main</code>）<br>在设置页开启 DNS 接管与代理自动避让，并进入应用过滤管理。</p>
    </td>
  </tr>
</table>

<details>
<summary>查看更多界面：Material 3 总览与深色主题（演示数据）</summary>
<table>
  <tr>
    <td width="50%" valign="top">
      <a href="docs/assets/screenshots/home-overview.png"><img src="docs/assets/screenshots/home-overview.png" width="100%" alt="Material 3 总览页（演示数据）"></a>
      <p><sub>总览页展示 DNS 核心、接管状态与快捷入口（演示数据 · <code>main</code>）。</sub></p>
    </td>
    <td width="50%" valign="top">
      <a href="docs/assets/screenshots/rules-dark.png"><img src="docs/assets/screenshots/rules-dark.png" width="100%" alt="规则管理深色主题（演示数据）"></a>
      <p><sub>Material 3 深色模式与已启用订阅（演示数据 · <code>main</code>）。</sub></p>
    </td>
  </tr>
</table>
</details>

## 社区规则与基础功能

- **预置与共享规则**：内置 [10007](https://github.com/lingeringsound/10007_auto) 与 [秋风 AdGuard 全规则](https://github.com/TG-Twilight/AWAvenue-Ads-Rule)，并附带维护者审核的共享抓包规则库快照，支持在 WebUI 浏览与同步；本机白名单可覆盖放行。详见 [共享应用广告规则](docs/shared-app-rules.md)。
- **订阅、个人名单与备份**：支持离线加载随包规则、每日自动更新、TXT/JSON 个人黑白名单校验导入（最多 64 KB / 5,000 条），以及导出完整配置到 `Download/AdBlock Pro`（含账号与 AI 密钥，请妥善保管）。
- **上游 DNS 与主题**：支持在模块内查看和调整上游 DNS（[DNS 上游设置](docs/dns-upstreams.md)），Material 3 浅/深色默认跟随系统，也支持手动切换。

## 安装与校验

> **安装包说明**：请在 [GitHub Releases](https://github.com/Ccmra404/AdBlock-Pro-next/releases/latest) 下载 `AdBlock-Pro-<版本>-arm64.zip`（附 `.sha256` 校验文件），或使用维护者提供的 [OpenList 镜像](https://pan.112589.xyz/本地文件/AdBlock-Pro)。
> **不要**刷入 GitHub 自动生成的 `Source code.zip`（缺少运行配置与初始化工具）；带 `debug` 标记的构建仅用于诊断，不建议日常使用。

1. 确认设备为 **Android ARM64**，已安装 **KernelSU**、**Magisk** 或 **APatch**（具备完整 BusyBox 与 IPv4 `iptables`，未对所有机型与 ROM 完成全量适配）。
2. 在 Root 管理器刷入 `AdBlock-Pro-<版本>-arm64.zip` 并重启。
3. 打开模块 WebUI：KernelSU / APatch 可从管理器直接打开；Magisk 需使用兼容 `ksu.exec` 的 WebUI 宿主（如 [WebUI X](https://github.com/MMRLApp/WebUI-X-Portable)，详见 [管理器与工具兼容](docs/guide.md#管理器与工具兼容)）。

**原生 AdGuard Home 后台与安全提示**：

- 本机地址：`http://127.0.0.1:3000/`（仅监听本机）。首次安装默认账号 `admin`、密码 `password`，覆盖安装保留现有配置与账密。
- **建议首次登录后立即修改默认密码**；切勿公开 `/data/adb/adblockpro/admin.auth`、AI API 密钥或完整配置备份。

## 工作原理及限制

<p align="center">
  <a href="docs/assets/architecture.svg"><img src="docs/assets/architecture.svg" alt="AdBlock Pro DNS 过滤架构：Android 应用 → Root 模块接管 IPv4 TCP/UDP 53 → 本地 AdGuard Home → 上游 DNS" width="100%"></a>
</p>

- **工作路径**：模块在接管范围内将设备 **IPv4 明文 TCP/UDP 53** 查询重定向到本地 AdGuard Home，命中拦截、未命中放行至上游 DNS。
- **限制**：不是全流量代理，IPv6 DNS 默认不接管；**私人 DNS（DoT）、应用内 DoH/HTTPDNS、IP 直连、显式代理、已缓存内容及与正文同域的广告**可能绕过。开屏跳过可独立搭配 [GKD](https://github.com/gkd-kit/gkd)（非本模块内置引擎）。

## 文档导航

| 主题 | 文档链接 |
| :--- | :--- |
| 安装、WebUI 与常见问题 | [完整使用指南](docs/guide.md) · [常见问题](docs/guide.md#常见问题) · [配置备份与恢复](docs/guide.md#导出与恢复默认设置) |
| 四大特色专项说明 | [VPN 与代理兼容](docs/vpn-compatibility.md) · [应用过滤范围](docs/application-filtering.md) · [共享规则与观察](docs/shared-app-rules.md) · [AI 域名分析](docs/ai-domain-analysis.md) |
| 进阶设置与故障排查 | [DNS 上游设置](docs/dns-upstreams.md) · [Debug 版诊断](docs/adb-debug.md) · [网络诊断说明](docs/network-diagnostics.md) |
| 版本记录与规则审核 | [Releases 更新日志](https://github.com/Ccmra404/AdBlock-Pro-next/releases) · [规则来源维护](docs/rule-source-maintenance.md) · [回退指南](docs/guide.md#从-adguard-home-10-回退) |

## 参与共建与支持

- **反馈与贡献**：提交 [GitHub Issue](https://github.com/Ccmra404/AdBlock-Pro-next/issues) 时请附模块版本、Root 管理器、设备/Android 版本、复现步骤与脱敏日志；规则贡献见[共享规则贡献说明](docs/shared-app-rules.md#社区贡献)，代码/文档 PR 请见 [贡献指南](CONTRIBUTING.md)。
- **支持项目**：如果 AdBlock Pro 对你有帮助，欢迎在仓库右上角点亮一颗 **Star**。

<details>
<summary>自愿支持项目维护（支付宝 / 微信收款码）</summary>
<p align="center">
  <a href="docs/assets/support/alipay.jpg"><img src="docs/assets/support/alipay.jpg" width="220" alt="支付宝收款码"></a>
  <a href="docs/assets/support/wechat.png"><img src="docs/assets/support/wechat.png" width="220" alt="微信收款码"></a>
</p>
</details>

## 来源与许可

由 **Ccmra** 维护，采用 [GPL-3.0](LICENSE) 开源许可。感谢 [AdGuard Home](https://github.com/AdguardTeam/AdGuardHome)、[10007](https://github.com/lingeringsound/10007_auto)、[AWAvenue Ads Rule](https://github.com/TG-Twilight/AWAvenue-Ads-Rule)、[KernelSU](https://github.com/tiann/KernelSU)、[AndroidTProxyShell](https://github.com/CHIZI-0618/AndroidTProxyShell) 与 [go-openai](https://github.com/sashabaranov/go-openai)。第三方声明见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
