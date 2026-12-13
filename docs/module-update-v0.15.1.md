# AdBlock Pro v0.15.1

- **全新自研 AdBlockPro DNS 核心**替代旧版 AdGuard Home，兼容主流 AdGuard DNS 规则格式；升级会自动迁移上游 DNS、订阅与个人规则，原配置保留。
- **新增拦截与缓存策略**：默认返回 `0.0.0.0`，可选 `NXDOMAIN` / `REFUSED`；乐观缓存让过期结果先返回、后台静默刷新；可选阻断 DoT 853、拦截 DoH Canary（可能影响 Firefox DoH、iCloud 私人中继）。
- **新增分应用 DNS 接管（TPROXY）、信任 Wi-Fi 自动暂停、可选 SNI 域名观察（实验）**；SNI 只做被动观察，不解密 HTTPS，且需要设备内核支持。
- **规则源按机型品牌推荐厂商规则**；新增独立伴侣 App（一键安装、不申请 INTERNET 权限）与应用内脱敏问题反馈。
- **升级提示**：覆盖安装后重启即可，订阅、个人名单与偏好会保留。升级前建议先导出完整备份；**不建议在无备份的情况下直接降级**。

[完整更新日志](https://github.com/Ccmra404/AdBlock-Pro/releases/tag/v0.15.1)
