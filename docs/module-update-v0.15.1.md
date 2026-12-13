# AdBlock Pro v0.15.1

- **全新自研 DNS 核心 AdBlockPro DNS（`abp-dns`）** 替代旧版 AdGuard Home 核心，轻量化运行，兼容主流 AdGuard DNS 规则格式；升级时自动迁移受支持的上游 DNS、订阅与个人规则，原 `AdGuardHome.yaml` 保留。
- **新增独立伴侣 App**：`AdBlock Pro Companion`（`AdBlock-Pro.apk`）提供桌面图标、快捷磁贴与状态小组件，不申请 INTERNET 权限，可从模块一键安装。
- **新增分应用 DNS 接管（TPROXY）**：Android 12+ 可按真实客户端 UID 精确接管或排除应用；新增**信任 Wi-Fi 自动暂停**与**应用内脱敏问题反馈**。
- **WebUI 与核心改进**：设置项分组折叠、主题化下拉箭头与选中态；新增拦截与缓存策略、SNI 观察、周统计重置；修复 DNS 面板重开、缓存清理锁与过期读取等状态问题。
- **升级提示**：覆盖安装后重启即可，订阅、个人名单与偏好会保留。升级前建议先导出完整配置备份；**不建议在无备份的情况下直接降级**，旧版配置兼容范围有限。

[完整更新日志](https://github.com/Ccmra404/AdBlock-Pro/releases/tag/v0.15.1)
