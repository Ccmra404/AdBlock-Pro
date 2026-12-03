<div align="center">

# AdBlock Pro · Android Root 去广告模块

在本机用 AdGuard Home 拦截广告和跟踪域名，集中管理订阅、个人名单与域名观察。

**Android ARM64 · KernelSU / Magisk / APatch**

[**下载正式版**](https://github.com/Ccmra404/AdBlock-Pro-next/releases/latest)　·　[安装指南](#安装与开始使用)　·　[问题反馈](https://github.com/Ccmra404/AdBlock-Pro-next/issues)

</div>

<p align="center">
  <a href="docs/assets/screenshots/overview.jpg"><img src="docs/assets/screenshots/overview.jpg" width="360" alt="总览可查看 DNS 核心、接管状态和查询统计"></a>
  <a href="docs/assets/screenshots/domain-observation.jpg"><img src="docs/assets/screenshots/domain-observation.jpg" width="360" alt="域名观察可查看拦截结果和规则来源"></a>
</p>

<p align="center"><sub>左为总览，右为域名观察。截图使用演示数据。</sub></p>

## 主要功能

- **DNS 过滤与规则订阅**。首次安装可加载随包规则。在 WebUI 管理拦截、放行订阅和应用过滤范围，也能单独应用个人名单。
- **域名观察与误拦截排查**。搜索和筛选观察结果，查看命中的规则及来源。确认后可将域名加入个人名单，或提交给共享规则库。AI 分析按需启用。
- **网络兼容与诊断**。查看 DNS 接管状态、配置上游 DNS。VPN/TUN 自动兼容可识别活动的 TUN、WireGuard 及 NetProxy 代理，并暂时旁路模块接管。
- **配置备份与恢复**。可手动将完整配置导出到 `Download/AdBlock Pro`，换机或重装时恢复。备份包含账号和密钥，请私下保管。

## 安装与开始使用

1. 在 [GitHub Releases](https://github.com/Ccmra404/AdBlock-Pro-next/releases/latest) 或 [OpenList 镜像](https://pan.112589.xyz/本地文件/AdBlock-Pro) 下载对应版本的 ARM64 模块 ZIP。
2. 通过 Root 管理器安装并重启。KernelSU 和 APatch 用户可从管理器打开 WebUI，Magisk 用户需使用[兼容的 WebUI 宿主](docs/guide.md#管理器与工具兼容)。
3. 在「总览」确认 DNS 核心和接管状态，再到「规则管理」选择并更新订阅。

原生 AdGuard Home 后台位于本机 `http://127.0.0.1:3000/`，首次安装默认账号 `admin`、密码 `password`（覆盖安装保留现有配置和账密）。升级回退和运行维护步骤见[完整使用指南](docs/guide.md)。

## 常用指南

- [规则管理与个人名单](docs/guide.md#webui-使用指南) · [域名观察与共享规则](docs/shared-app-rules.md) · [AI 接口配置](docs/ai-domain-analysis.md)
- [应用过滤范围](docs/application-filtering.md) · [DNS 上游设置](docs/dns-upstreams.md) · [VPN 与代理兼容](docs/vpn-compatibility.md)
- [配置备份与恢复](docs/guide.md#导出与恢复默认设置) · [常见问题](docs/guide.md#常见问题) · [Debug 版诊断](docs/adb-debug.md)

## 参与共建

反馈问题时，请附上模块版本、Root 管理器、复现步骤和脱敏日志。[提交 Issue](https://github.com/Ccmra404/AdBlock-Pro-next/issues)

经过验证的广告域名欢迎[提交共享规则候选](docs/shared-app-rules.md#社区贡献)。代码和文档改进可按[贡献指南](CONTRIBUTING.md)提交 PR。

## 为爱发电

<details>
<summary>自愿支持项目维护</summary>
<p align="center">
  <a href="docs/assets/support/alipay.jpg"><img src="docs/assets/support/alipay.jpg" width="240" alt="支付宝收款码"></a>
  <a href="docs/assets/support/wechat.png"><img src="docs/assets/support/wechat.png" width="240" alt="微信收款码"></a>
</p>
</details>

## 来源与许可

由 **Ccmra** 维护，采用 [GPL-3.0](LICENSE)。感谢 [AdGuard Home](https://github.com/AdguardTeam/AdGuardHome)、[10007](https://github.com/lingeringsound/10007_auto) 和 [AWAvenue Ads Rule](https://github.com/TG-Twilight/AWAvenue-Ads-Rule) 等上游项目。组件和规则的许可见[第三方声明](THIRD_PARTY_NOTICES.md)。
