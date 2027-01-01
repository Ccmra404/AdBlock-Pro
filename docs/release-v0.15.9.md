# AdBlock Pro v0.15.9

面向 Android ARM64 Root 环境（KernelSU / Magisk / APatch）的本地 DNS 过滤模块与随包原生伴侣 App（**`v0.2.5` / `versionCode=7`**）。本次版本聚焦 **`abp-dns` 热缓存持久化、多 IP 测速择优与 `$badfilter`/`$dnsrewrite` 规则能力、可选零 MitM NFQUEUE SNI 拦截、免登录问题反馈双向回执跟踪、以及伴侣 App 与模块 WebUI 的三轮视觉与平板双栏交互打磨**。

## 主要变更

### `abp-dns` 核心能力与规则引擎升级（`core/abp-dns` + `scripts/`）
- **`warm-cache.bin` 热缓存持久化与无损启动（`#378` / `#382`）**：在模块工作目录保存有界 `warm-cache.bin` 热缓存快照并在 `start-redirect` 重启期间保留有效缓存条目，缩短重建接管后的冷启动解析延迟。
- **DoH HTTP/2 轮换保活与多上游容错（`#375` / `#381`）**：支持 DoH HTTP/2 客户端按周期健康探测与平滑轮换，遇到黑洞超时上游时为兜底 DNS 与第 3 个起备用上游保留独立上下文超时预算，避免主上游卡死耗尽整体解析时间。
- **SmartDNS 风格 `fastest_addr` 测速与 DNS Rebind 防护（`#385`）**：对返回多个公网 A/AAAA 地址的域名并发发起轻量 TCP 443 建连测速择优，并新增常见局域网/回环地址 DNS Rebind 安全防护。
- **AdGuard `$badfilter` / `$dnsrewrite` 与微修补层 v2（`#377` / `#379`）**：原生支持 `$badfilter` 与纯 DNS 安全 `$dnsrewrite` 规则语义；共享微修补层升级 v2，支持 `@allow` 与 `@badfilter` 下发修补且严格保持个人黑白名单最高优先级。
- **可选零 MitM QUIC + TLS SNI 阻断（`#383` / `#384`）**：新增 NFQUEUE `5595` 可选零 MitM SNI 拦截开关（`sni_block=off`，默认关闭，规则复用 `0x40000000` 标记并完整保留 Android `netd` 低 20 位 UID/路由标记位），面向不支持传统 DNS 拦截的 QUIC/TLS 客户端明文握手补充精准阻断。

### 反馈双向闭环、排错体验与安全加固（`core/` + `scripts/` + `app/` + `webroot/`）
- **免登录双向问题反馈与回执跟踪（`#389` / `#390`）**：用户提交脱敏问题反馈后生成唯一 `FB-*` 回执凭证，伴侣 App 与模块 WebUI「设置 → 我的记录」支持按需/后台被动拉取维护者回复与状态变更并在设置入口展示未读提醒角标，无需登录 GitHub 账号。
- **重叠订阅提醒、重试风暴调优与观察/名单增强（`#376` / `#380` / `#388` / `#390`）**：双端对同时启用 5 个及以上重合拦截订阅弹出精简提示以减少冗余内存占用；首页重试风暴预警阈值调优至 240 次/60 秒并补齐 SDK 指纹提示与「暂不提醒」持久化；WebUI 限时观察新增多选「批量放行」；个人黑白名单新增按来源应用筛选标签。
- **三轮全仓审计加固（`#386` / `#387` / `#388`）**：完成 Go 核心、Shell/防火墙脚本与 App/WebUI 三线代码审计，修复边界条件与异常恢复路径，覆盖全量 Go `-race`、Python 与 Node 回归测试。

### 伴侣 App（`v0.2.5` / `versionCode=7`）与 WebUI 三波 UI 打磨（`#391` / `#392` / `#393`）
- **视觉对比度与双风格一致性对齐（Wave 1）**：统一 App Material 3 输入控件/标签对比度与澎湃 Miuix 嵌套卡片 `--subtle` 表面层级；同步统一 WebUI `.observation-card` 瓷白令牌与深浅色语义色板。
- **去臃肿与流畅度优化（Wave 2）**：精简高频页面冗余层级、优化长列表渲染与向导弹窗保活状态，避免操作过程中状态意外重建丢失。
- **平板双栏布局与触控热区升级（Wave 3）**：针对大屏/平板断点为 App 与 WebUI 的首页、规则管理与设置页提供响应式双栏视图，全端交互按钮对齐 44px 以上舒适触控热区并完成视觉微交互打磨。

## 验证情况

- **已验证（CI）**：GitHub Actions 全量 `go-core`（含 `-race`）、`static-and-unit`、Android Gradle 编译 / JUnit4 单测 / Lint 与 ARM64 完整模块打包（Release 签名伴侣 APK）全部通过。
- **已验证（真机）**：已在小米平板 8 Pro（KernelSU / Android 17 / ARM64）完成完整 CI 安装包刷入、`ksud soft-reboot` 重启回归、核心 DNS 接管、可选 `sni_block` 切换、`diag-export.sh --summary` 脱敏自检、以及随包 Release 伴侣 App `v0.2.5` 冷启动与界面验证。
- **尚未全量覆盖**：APatch、Magisk 老版本、非小米 ROM 及更多代理/VPN 组合仍需社区实测反馈。

## 升级与回退提示

- **模块升级**：覆盖安装完整 ARM64 模块 ZIP 后建议重启（或临时 Root 下 `ksud soft-reboot`），原订阅、个人名单、分应用规则与偏好自动保留。
- **伴侣 App 同步升至 `v0.2.5`（`versionCode=7`）**：刷完模块并重启后，请在首页提示卡片或「设置 → 关于」一键覆盖升级随包伴侣 App，以获取反馈 `FB-*` 回复「我的记录」、5+ 重叠订阅提醒及 Material 3 / 澎湃 Miuix 三波 UI 与平板双栏优化。
- **旧包提示**：若安装时提示 `curl is required`，说明下载到了 ≤ `v0.13.0` 的过期搬运包（`v0.13.1+` 已内置 `bin/curl`），请从 GitHub Releases 或官网获取最新版本。
- **降级提醒**：不建议无备份直接降级回 `v0.15.0` 或更早版本。

---

## English Summary (`v0.15.9` / Companion App `v0.2.5`)

- **`abp-dns` Core & Rule Engine**: Added bounded persistent `warm-cache.bin` across `start-redirect` restarts, DoH HTTP/2 client rotation with health pings, reserved fallback/3rd+ upstream context budget on blackhole timeouts, SmartDNS-style `fastest_addr` multi-IP TCP-443 RTT ranking with DNS Rebind protection, AdGuard `$badfilter` / safe `$dnsrewrite`, shared micro-patch layer v2 (`@allow` / `@badfilter`), and optional zero-MitM NFQUEUE (`5595`, `sni_block=off` by default) QUIC + TLS SNI enforcement.
- **Feedback Tracking, Diagnostics & Hardening**: Added stateless two-way feedback `FB-*` receipts and "My Records" reply polling with unread badge across App & WebUI (no GitHub login required), 5+ overlapping blocklist warning, tuned 240/60s retry-storm alerts with dismiss persistence, WebUI timed-observation multi-select batch allow, personal rule source-app filter pills, and 3 cross-stack audit hardening PRs.
- **App (`v0.2.5` / `versionCode=7`) & WebUI 3-Wave UI Polish**: Fixed M3 contrast & Miuix subtle nested card elevation, aligned WebUI `.observation-card` porcelain tokens, improved list virtualization & wizard dialog state retention, and introduced responsive tablet dual-column layouts with ≥44px touch targets.
