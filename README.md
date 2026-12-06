<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/assets/banner-dark.svg">
  <source media="(prefers-color-scheme: light)" srcset="docs/assets/banner-light.svg">
  <img src="docs/assets/banner-light.svg" alt="AdBlock Pro — 不止于广告拦截" width="100%">
</picture>

# AdBlock Pro · 不止于广告拦截

为 Android Root 用户打造的 DNS 广告过滤、应用级控制与域名分析工具，基于 [AdGuard Home](https://github.com/AdguardTeam/AdGuardHome)。

**Android ARM64 · KernelSU / Magisk / APatch**

[![Release](https://img.shields.io/github/v/release/Ccmra404/AdBlock-Pro-next?style=flat-square&color=65558F&label=Release)](https://github.com/Ccmra404/AdBlock-Pro-next/releases/latest)
[![License](https://img.shields.io/github/license/Ccmra404/AdBlock-Pro-next?style=flat-square&color=65558F)](LICENSE)
![Platform](https://img.shields.io/badge/Android-ARM64-65558F?style=flat-square)
[![Stars](https://img.shields.io/github/stars/Ccmra404/AdBlock-Pro-next?style=flat-square&color=65558F)](https://github.com/Ccmra404/AdBlock-Pro-next/stargazers)

[**下载正式版**](https://github.com/Ccmra404/AdBlock-Pro-next/releases/latest)　·　[安装与校验](#安装与校验)　·　[使用指南](docs/guide.md)　·　[更新日志](docs/release-v0.14.8.md)　·　[问题反馈](https://github.com/Ccmra404/AdBlock-Pro-next/issues)

</div>

> **版本说明**：当前最新正式版为 **v0.14.8**。本文中展示的 **Material 3 五页新版 WebUI** 已合并至 `main` 分支，将在下一版本正式发布；未合并的实验性 PR（如 `#98`、`#104`）不作为当前正式版功能。

---

## 四个核心差异化能力

AdBlock Pro 不只是把规则表塞进手机，而是围绕 Android Root 实际使用中的代理兼容、应用控制和规则维护问题设计：

- **VPN / TUN 智能避让** — 周期检测活动 `tun*` / `wg*` 接口与 NetProxy 运行状态，在需要时暂停本模块 DNS 接管、保持核心运行，代理稳定停止并满足恢复条件后按用户偏好自动恢复。不承诺所有代理模式无冲突，[查看兼容范围与边界](docs/vpn-compatibility.md)。
- **应用级过滤控制** — 在「设置 → 应用过滤」按应用选择参与或排除本模块 DNS 接管，应用排除名单与全局域名白名单相互独立。仅作用于模块接管的明文 DNS，受共享 UID 与系统缓存等边界限制，[查看应用过滤边界](docs/application-filtering.md)。
- **应用域名观察** — 选择目标应用进行 5–30 秒短时域名观察，支持搜索、筛选拦截结果与查看命中规则及来源（v0.14.8 已内置），辅助定位广告域名与误拦截。观察窗口可能混入后台应用请求，不等同于逐应用精确抓包，[查看观察与规则说明](docs/shared-app-rules.md#短时应用观察)。
- **AI 辅助识别（可选）** — 按需配置 DeepSeek、硅基流动、OpenRouter、OpenAI 或本地 Ollama 等兼容接口，人工勾选 1–50 个候选域名并二次确认发送，辅助区分疑似广告/跟踪、正常服务与无法判断。可能产生服务商 API 费用且判断存在误差，不会自动修改名单或上传完整 DNS 日志，[查看 AI 接口与隐私说明](docs/ai-domain-analysis.md)。

---

## 规则维护工作流

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/rule-workflow-dark.svg">
    <source media="(prefers-color-scheme: light)" srcset="docs/assets/rule-workflow-light.svg">
    <img src="docs/assets/rule-workflow-light.svg" alt="AdBlock Pro 规则维护工作流：发现广告 → 选择应用并短时域名观察 → 可选 AI 辅助分析 → 人工确认 → 个人拦截名单或 GitHub 社区候选审核" width="100%">
  </picture>
</p>

1. **个人路径**：确认域名后合并到本机个人拦截名单，系统仅重载本地个人过滤器并立即生效，不必重新下载全部规则订阅。
2. **社区路径**：在共享规则库点击「提交候选」生成预填 GitHub Issue 草稿，用户检查并手动提交后，由维护者审核查重再更新共享规则快照；未审核内容不会自动进入公共规则。
3. **边界原则**：AI 并非必经步骤，可直接人工确认；DNS 规则命中仅表示域名被拦截，不能等同于应用内所有广告必然消失。

---

## 功能与界面预览

以下截图均来自新版 Material 3 WebUI（`main` 分支，待发布）。真实设备截图已做基础信息确认，演示截图已明确标注。

<table>
  <tr>
    <td width="50%" valign="top">
      <a href="docs/assets/screenshots/settings-vpn-app-filter.png"><img src="docs/assets/screenshots/settings-vpn-app-filter.png" width="100%" alt="设置页：VPN/TUN 自动兼容与应用过滤入口"></a>
      <p><strong>VPN 自动兼容与应用过滤</strong>（KernelSU 真机实拍 · <code>main</code>）<br>开启 VPN/TUN 自动避让并按应用控制是否参与模块 DNS 接管。</p>
    </td>
    <td width="50%" valign="top">
      <a href="docs/assets/screenshots/lists-observation-entry.png"><img src="docs/assets/screenshots/lists-observation-entry.png" width="100%" alt="名单页：选择应用进行短时域名观察"></a>
      <p><strong>选择应用并短时观察</strong>（KernelSU 真机实拍 · <code>main</code>）<br>按应用名称或包名选择目标，设置 5–30 秒观察窗口排查新请求。</p>
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <a href="docs/assets/screenshots/home-observation.png"><img src="docs/assets/screenshots/home-observation.png" width="100%" alt="域名观察结果：搜索、筛选与 AI 分析所选"></a>
      <p><strong>观察筛选、AI 辅助与导入</strong>（演示数据 · <code>main</code>）<br>搜索和筛选已拦截/放行域名，按需发送勾选域名给 AI 或直接导入个人名单。</p>
    </td>
    <td width="50%" valign="top">
      <a href="docs/assets/screenshots/rules-dark.png"><img src="docs/assets/screenshots/rules-dark.png" width="100%" alt="规则管理深色主题"></a>
      <p><strong>Material 3 深色模式与订阅管理</strong>（KernelSU 真机实拍 · <code>main</code>）<br>跟随系统深浅色切换，查看规则加载总量、当前订阅与镜像源状态。</p>
    </td>
  </tr>
</table>

<details>
<summary>查看更多界面：Material 3 总览页（演示数据）</summary>
<p align="center">
  <a href="docs/assets/screenshots/home-overview.png"><img src="docs/assets/screenshots/home-overview.png" width="360" alt="总览显示本地 DNS 核心、接管状态与快捷操作"></a>
</p>
<p align="center"><sub>总览页展示 DNS 核心、系统接管状态、内存占用及快捷入口（演示数据 · <code>main</code> 分支预览）。</sub></p>
</details>

---

## 兼容控制与社区共享规则

- **代理与系统兼容**：自动兼容会监听 `tun*`、`wg*` 与 NetProxy 状态，在检测到活动代理时暂停模块接管并同步管理器状态描述；手动指定 HTTP/SOCKS 代理、Fake-IP 分流或应用内加密 DNS 仍可能与过滤路径重叠。详见 [VPN 与代理兼容](docs/vpn-compatibility.md)。
- **应用范围独立性**：在「应用过滤」排除应用后，只放行该应用通过模块明文端口的新查询，不会把对应域名加入全局白名单。详见 [应用过滤范围](docs/application-filtering.md)。
- **社区共享规则**：预置 [10007](https://github.com/lingeringsound/10007_auto) 与 [秋风 AdGuard 全规则](https://github.com/TG-Twilight/AWAvenue-Ads-Rule)，并附带维护者审核的共享抓包规则库快照。可在「个人规则 → 共享抓包规则库」浏览或同步，本机白名单可覆盖放行共享库命中域名。详见 [共享应用广告规则](docs/shared-app-rules.md)。

## 基础功能

- **规则订阅与镜像**：在 WebUI 管理拦截/放行订阅与模块内置目录，首次安装支持离线加载随包规则，支持每日自动更新与失败重试。
- **本机个人黑白名单**：支持 TXT / JSON（最多 64 KB、5,000 条）校验预览与合并导入，与共享库及原生后台 `user_rules` 分开维护。
- **配置备份与恢复**：手动导出完整配置（含订阅、个人名单、账号与 AI 配置）到 `Download/AdBlock Pro`；恢复前执行校验，恢复默认设置前保留提醒。
- **DNS 上游与原生后台**：支持在模块内查看和调整上游 DNS（[DNS 上游设置](docs/dns-upstreams.md)），并可随时跳转原生 AdGuard Home 后台。

---

## 安装与校验

> **请下载完整安装包**：在 [GitHub Releases](https://github.com/Ccmra404/AdBlock-Pro-next/releases/latest) 下载 `AdBlock-Pro-<版本>-arm64.zip`（提供 `.sha256` 校验文件），或使用维护者提供的 [OpenList 镜像分流](https://pan.112589.xyz/本地文件/AdBlock-Pro)。
> **不要**直接刷入 GitHub 自动生成的 `Source code.zip`（缺少运行配置与编译初始化工具）；带 `debug` 标记的构建仅用于日志诊断，不建议作为日常正式版使用。

1. 确认设备为 **Android ARM64**，已安装 **KernelSU**、**Magisk** 或 **APatch**（提供完整 BusyBox 与 IPv4 `iptables`，未对所有机型与 ROM 完成全量适配）。
2. 在 Root 管理器中刷入 `AdBlock-Pro-<版本>-arm64.zip` 并重启手机。
3. 打开模块 WebUI：KernelSU 与 APatch 可直接从管理器打开；Magisk 用户需使用兼容 `ksu.exec` 的 WebUI 宿主（如 [WebUI X](https://github.com/MMRLApp/WebUI-X-Portable)，详见 [管理器与工具兼容](docs/guide.md#管理器与工具兼容)）。

**原生 AdGuard Home 后台与安全提示**：

- 本机访问地址：`http://127.0.0.1:3000/`（仅监听本机，用于高级 DNS 与查询日志管理）。
- 首次安装默认账号为 `admin`，密码为 `password`；覆盖安装会保留现有配置与账密。
- 如自行开放远程访问，请先修改默认密码；**切勿公开** `/data/adb/adblockpro/admin.auth`、AI API 密钥或完整配置备份。

---

## 工作原理及限制

<p align="center">
  <a href="docs/assets/architecture.svg"><img src="docs/assets/architecture.svg" alt="AdBlock Pro DNS 过滤架构：Android 应用 → Root 模块接管 IPv4 TCP/UDP 53 → 本地 AdGuard Home → 上游 DNS" width="100%"></a>
</p>

- **工作路径**：模块在接管范围内将设备 **IPv4 明文 TCP/UDP 53** 查询重定向到本地 AdGuard Home，命中规则则拦截，未命中则转发至配置的上游 DNS。
- **已知限制**：AdBlock Pro **不是全流量代理**，IPv6 DNS 默认不接管；**私人 DNS（DoT）、应用内 DoH/HTTPDNS、IP 直连、显式代理、已缓存内容及与正文同域的广告**可能绕过 DNS 过滤。
- **开屏跳过**：DNS 过滤无法删除已渲染的界面组件或自动点击「跳过」，需要开屏跳过可独立搭配 [GKD](https://github.com/gkd-kit/gkd)（GKD 不是本模块内置引擎）。

---

## 文档导航

| 主题 | 文档链接 |
| :--- | :--- |
| 安装、WebUI 与常见问题 | [完整使用指南](docs/guide.md) · [常见问题](docs/guide.md#常见问题) · [配置备份与恢复](docs/guide.md#导出与恢复默认设置) |
| 四大特色专项说明 | [VPN 与代理兼容](docs/vpn-compatibility.md) · [应用过滤范围](docs/application-filtering.md) · [共享规则与观察](docs/shared-app-rules.md) · [AI 域名分析](docs/ai-domain-analysis.md) |
| 进阶设置与故障排查 | [DNS 上游设置](docs/dns-upstreams.md) · [Debug 版诊断](docs/adb-debug.md) · [网络诊断说明](docs/network-diagnostics.md) |
| 版本记录与规则审核 | [v0.14.8 更新日志](docs/release-v0.14.8.md) · [规则来源维护](docs/rule-source-maintenance.md) · [回退指南](docs/guide.md#从-adguard-home-10-回退) |

## 参与共建与支持

- **反馈问题**：请附上模块版本、Root 管理器、设备/Android 版本、复现步骤与脱敏日志，前往 [GitHub Issues](https://github.com/Ccmra404/AdBlock-Pro-next/issues) 提交。
- **贡献规则与代码**：验证过的广告域名欢迎按[共享规则贡献说明](docs/shared-app-rules.md#社区贡献)提交候选；代码与文档改进请先阅读 [贡献指南](CONTRIBUTING.md)。
- **支持项目**：如果 AdBlock Pro 对你有帮助，欢迎在仓库右上角点亮一颗 **Star**。

<details>
<summary>自愿支持项目维护（支付宝 / 微信收款码）</summary>
<p align="center">
  <a href="docs/assets/support/alipay.jpg"><img src="docs/assets/support/alipay.jpg" width="220" alt="支付宝收款码"></a>
  <a href="docs/assets/support/wechat.png"><img src="docs/assets/support/wechat.png" width="220" alt="微信收款码"></a>
</p>
</details>

## 来源与许可

由 **Ccmra** 维护，项目代码采用 [GPL-3.0](LICENSE) 开源许可。感谢以下上游与参考项目：

- [AdGuard Home](https://github.com/AdguardTeam/AdGuardHome)（本地 DNS 过滤核心）
- [10007](https://github.com/lingeringsound/10007_auto) · [AWAvenue Ads Rule](https://github.com/TG-Twilight/AWAvenue-Ads-Rule)（内置基础规则来源）
- [KernelSU](https://github.com/tiann/KernelSU) · [AndroidTProxyShell](https://github.com/CHIZI-0618/AndroidTProxyShell) · [go-openai](https://github.com/sashabaranov/go-openai)

第三方二进制、规则与依赖组件的许可详情见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
