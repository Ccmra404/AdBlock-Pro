# AdBlock Pro v0.15.5

> 本正式版与 `v0.15.4` 预发布代码一致（因 `v0.15.4` 不可变预发布未包含 `update.json`，故升版为 `v0.15.5 / versionCode=70` 发布正式版）。

## 本版本新增与加固

### 核心稳定性、网络接管与架构收敛
- **Go 声明式 IPv4 主干协调（`adblock-bootstrap net-reconcile`）**：`scripts/iptables.sh` 的 IPv4 `REDIRECT` / `TPROXY` / `off` 切换优先交由 Go 执行（含失败原子回滚与 160 字符错误日志），保留 Shell 回退兜底。
- **修复软重启 TPROXY 误回退（`#268`）**：`tproxy_capable()` 改用专用探针链 `ADGUARD_TPROXY_PROBE`，不再因 `ADGUARD_TPROXY_DNS` 已存在而误回退 `REDIRECT`。
- **修复 Android 17 系统策略路由误删（`#274`）**：`cleanup_legacy_tproxy_rules()` 按 `table 236 / 100 / main` 限定删除，避免误删 Android `netd` 在 `priority 11000/12000` 下的系统策略路由（`dummy0`、`rmnet_data*`、`tun*`）。
- **`TPROXY_MARK` 迁移至高位 `0x10000000`**：避开 Android `netd` 低 20 位（含 `protectedFromVpn=0x20000`）与常见代理冲突。
- **代理冲突探测 Go 化**：`scripts/vpn-compat.sh` 优先调用 `adblock-bootstrap proxy-conflict`（支持多后端 TPROXY 与第三方 53 端口 NAT 劫持检测）并保留 Shell 回退；`block_httpdns` 增补腾讯云企业版 HTTPDNS Anycast IP（`43.132.43.43` / `43.132.55.55`）。
- **熔断降级状态持久化与告警**：`service.sh` 连续恢复失败时原子写入 `watchdog-fuse.json`（`abp_mkdir_p` + `umask 077`、`stop:*` 不误清），`bindhosts.sh` 只读导出并在 App / WebUI 同步显示「已熔断 / 核心已熔断降级」。
- **控制接口契约版本号**：`/control/status` 与 `/api/v1/status` 新增 `api_version: 1`。

### 纯 DNS 策略、诊断隐私与排查闭环
- **可选纯 DNS `aaaa_policy`（`off` 默认 | `nodata_all`）**：可在不动 `ip6tables` 的前提下于 DNS 层抑制 `AAAA`（豁免 `ipv4only.arpa` 与拦截/重写域名）。默认关闭；仅建议 IPv6 与 `box` 等代理冲突时配合 `ipv6=off` 手动试用，开启后可能影响纯 IPv6 站点。
- **漏拦诊断方案 A + B 物理隔离**：
  - **方案 A（脱敏诊断包）**：通过本地 UDS `/control/stats` 读取零域名聚合计数 `unblocked_sdk_counts`（排除 `SERVFAIL`、白名单与命中规则，单行 ≤ 240 字符）；
  - **方案 B（仅伴侣 App 反馈页）**：`ad_leak` 反馈页新增默认不勾选的 1–10 条疑似漏拦域名挑选器，仅随在线反馈附带，绝不写入离线诊断压缩包。
- **修复 `diag-export.sh` IPv6 `block` 模式误报**：双 `true` 时正确输出 `dns_policy_ipv6_mode=block`（不再误报为 `redirect`），并区分未设置默认值（`off_default`）与 `unknown`、去重 `--summary` 重复行。
- **DNS 重写与白名单可视化**：支持订阅「域名 → IP 映射」hosts（DNS 重写），查询流准确区分 `Rewrite` 与 `NotFilteredWhiteList` 标签及命中规则。

### 伴侣 App（v0.2.1 / versionCode=3）与 WebUI
- **WebUI 收敛单一 Miuix 主题**：锁定瓷白单主题并与伴侣 App 对齐页面层级与胶囊底栏；App 维持 **Miuix + Material 3** 双主题。
- **三端状态对齐与原生 6 态通知栏（`#278`）**：补齐 `wifi_paused` / `wifi_resume_wait` / `wifi_compat_error`、熔断与过滤暂停的管理器描述联动及 WebUI 侧栏状态；重构通知栏为 Android 原生 6 态静默卡片（仅展示拦截与查询计数，不展示拦截率）。
- **全新启动与权限引导页（`StartupGuideScreen v2`）与平板修复（`#279`）**：支持自动探测并一键拉起常见 Root 管理器，移除「打开应用信息」冗余入口，补充 `curl is required` 过期搬运包指引；修复 KernelSU + `magic_mount_rs` 占位目录误跳过 `MODULE_PENDING_REBOOT` 及横屏平板引导页居中/连接线比例。
- **App 深色 Miuix 卡片质感与宽屏居中（`#280`）**：`DualSheenCard` 升级双层光源（径向 + 对角高光，含零尺寸保护），输入框/分段槽改为暗底凹槽并提升深色禁用主按钮辨识度；修复横屏平板内容列宽 `960.dp` 居中约束。
- **排错与交互精修**：新增实时查询详情弹窗与订阅来源解析、观察页白名单误判修复并置顶疑似漏拦域名、输入法弹出时隐藏底栏（反馈 `#11`）、个人拦截名单展示淡色 `疑似 <SDK>` 提示（不干扰放行名单）。
- **官网文案与文档治理**：官网中英文主介绍对齐仓库主页；新增 `docs/engineering-lessons.md` 与 `AGENTS.md` 反馈准入规范；补充 `curl is required`（≤ `v0.13.0` 过期包）说明。

## 验证与适用范围

- **自动化检查**：GitHub Actions 全链路（Go `-race` 单测、Node 全矩阵与静态安全测试、Gradle 单测/Lint/打包及 APK `webroot/` 一致性校验）已通过。
- **双真机实测（Android 17 / KernelSU / ARM64）**：
  - **REDMI K90 Pro Max（`ee2f9198`）**：完成覆盖安装 + `ksud soft-reboot`、`#268` TPROXY 软重启不回退、`#270` `net-reconcile` 零回退、`#271` 熔断字段、`api_version: 1`、`unblocked_sdk_counts`、`#274` 软重启后 `dummy0`/`rmnet_data*` 路由完整保留、`#278` `--filtering` 管理器描述联动与原生通知栏（`防护中` / `已拦截 44,871 次`）。
  - **Xiaomi Pad 8 Pro（`b29b7dd9` / `3200×2136`）**：完成全新安装 + 软重启、`#274` `dummy0`/`wlan0` 路由保留、`#279` 占位目录待重启检测、`#280` 宽屏 `960.dp` 居中与实时 VPN 旁路态展示。
- **尚未全量覆盖**：Magisk / APatch 真机、更多厂商 ROM 与 `box` 等第三方代理共存实机，以及 App 深色模式/全部子页的人工抽检；欢迎携带新版脱敏诊断反馈。

## 升级与回退提示

- **模块升级**：覆盖安装完整 ARM64 模块 ZIP 后建议重启（或临时 Root 下 `ksud soft-reboot`），原订阅、个人名单与偏好自动保留。
- **伴侣 App 同步升至 `v0.2.1`（`versionCode=3`）**：刷完模块并重启后，请在首页提示卡片或「设置 → 关于」一键覆盖升级随包伴侣 App，以获取启动引导、排错弹窗、方案 B 反馈、`aaaa_policy` 开关与熔断告警等全部更新。
- **旧包提示**：若安装时提示 `curl is required`，说明下载到了 ≤ `v0.13.0` 的过期搬运包（`v0.13.1+` 已内置 `bin/curl`），请从 GitHub Releases 或官网获取最新版本。
- **降级提醒**：不建议无备份直接降级回 `v0.15.0` 或更早版本。
