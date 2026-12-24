# AdBlock Pro v0.15.6

## 本版本新增与加固

### 精准过滤、防绕过与引擎韧性（`core/abp-dns` + `tools/bootstrap`）
- **新增默认关闭的 `block_doh` 公共 DoH 快速降级（`#297` / `#298`）**：在「拦截与缓存策略」双端同步提供可选开关（按模块能力门控兼容旧 4/5 段配置）；开启后仅对主流公共 DoH 节点 TCP/UDP 443 执行毫秒级 `REJECT`（严禁 `DROP`），100% 豁免 `abp-dns` 自身出站（`adg_user:adg_group`）与排除 UID，并在 VPN 活跃时自动摘链，支持配置备份与诊断输出。
- **切网/弱网僵死连接自动自愈与跨订阅规则去重（`#301`）**：`abp-dns` 上游遇超时、`EOF`、`broken pipe`、`connection reset` 等传输故障时立即清理该节点空闲连接池并在 `load_balance` 中短期降权 10 秒（显式排除 `context.Canceled` 避免误伤竞速健康池）；连续 2 次连接失败且过 3 秒冷却后自动执行轻量 `healNetwork()`（清全部空闲池 + 刷新 `bootstrap.Resolver`，不清空 DNS 缓存）。规则引擎按优先级桶跳过语义重复规则，不虚增有效规则数，并在 `/control/status` 与 `/api/v1/status` 只读上报 `duplicate_rules`。
- **修复 ColorOS 17 / 464XLAT `v4-*` 误报 `paused-vpn`（`#289`）**：`vpn-compat.sh` 忽略系统/OEM 虚拟接口（`v4-*`、`clat*`、`dummy*` 等），对自定义名 L3 TUN 进一步校验是否具备默认/半空间路由，并在诊断包输出 `tun_sysfs`。
- **原生 `nftables` 代理冲突探测（`#290`）**：`adblock-bootstrap proxy-conflict` 新增纯 Go `nft list ruleset` 解析，识别 `sing-box` / `mihomo` / `box` 的原生 `nftables` TPROXY 与 53 端口 NAT 劫持冲突，无 `nft` 时保持原结论。
- **修复重写（rewrite）订阅全量/自动刷新遗漏（`#285`）**：全量与定时更新纳入 `rewrite_filters` 刷新，并拒绝目录路径作为本地规则文件。
- **统一默认订阅中文名与更新在线订阅源（`#303` + 清理失效镜像）**：默认订阅名统一对齐推荐目录（`10007 基础广告规则` / `秋风 AdGuard 全规则`，老用户升级仅平滑替换精确旧英文默认名，不动自定义改名）；`rules/catalog.json` 与 `rules/source-registry.tsv`（`revision: 2026122401`）移除失效 `ghfast.top`，切换 `GOODBYEADS` 主源至 `gcore.jsdelivr.net`（次选 `edgeone.gh-proxy.org`），`awa-full` 置首 `cdn.uura.cn`，并为 `anti-AD`、`AdGuard DNS`、`HaGeZi Light` 补齐 `gcore.jsdelivr.net` 优先回退；随包离线快照刷新至 2026-12 最新版。

### 10 秒排误杀闭环与可观测性
- **服务端 `?verdict=` 精确过滤与 App 一键排误杀向导（`#295` / `#296` / `#299`）**：`/control/querylog` 与 `/api/v1/querylog` 新增 `?verdict=blocked|allowed|whitelisted|rewritten` 精确过滤（非法值返回 400，客户端对旧核心自动 400 回退）；伴侣 App 实时查询流新增「App 异常一键排误杀」向导，自动聚合目标应用近期被拦域名并将非广告 SDK 域置顶、广告 SDK 折叠标注，支持父域白名单识别、一键放行、行内「清缓存」、问外部 AI 与复制。
- **本周拦截排行联动排查与观察页精修（`#284` / `#286` / `#291`）**：首页本周拦截排行新增「查记录」（跳转实时查询流自动筛选并清空旧应用过滤）与「问 AI」；观察结果隐藏已在黑白名单中的冗余操作按钮，补回外部 AI 分享/复制模板与行内单条域名复制。

### 伴侣 App（`v0.2.2` / `versionCode=4`）与 WebUI 全尺寸加固
- **高频只读路径原生 HTTPS 去 `su` 化（`#300`）**：新增 `NativeHttpFetcher`（仅 HTTPS、跟随系统代理、最多 5 跳 HTTPS 重定向、64 KiB 上限），「推荐规则目录」（带 10 分钟内存缓存）与「检查更新」优先原生 HTTPS 拉取并保留 Shell 回退，显著减少 Root 授权记录与切页延迟。
- **桌面小组件 6 态对齐（`#287`）**：复用通知栏 6 态优先级与千分位计数展示（零拦截率百分比），熔断/旁路/过滤暂停/不可用状态点击改跳 App 排查。
- **双端弹窗输入法防顶起底栏与全尺寸流式适配（`#288` / `#292` / `#293` / `#294` / `#302`）**：
  - 伴侣 App 全部 7 页适配 320–360dp 窄屏 / 1.15–1.3x 大字号 / 短横屏；修复公告弹窗关闭失败永久遮罩死锁、`MainActivity` `configChanges` 保态、Miuix `LocalDensity` 包裹标题栏、Sheet `BackHandler` 与 3 键导航动态留白；
  - WebUI 修复 320px 底栏溢出、Top-Layer Toast 挂载、`keyboard-open` 卡死、「修改订阅链接 / 重命名订阅」弹窗输入框缩窄居中与光环裁切、「导入规则」升级为 Miuix 卡片行、补齐全部折叠箭头并清理 5 个未定义 CSS 变量。

## 验证情况

- **已验证（CI）**：GitHub Actions 全量 `go-core`（含 `-race`）、`static-and-unit`、Android Gradle 编译 / JUnit4 单测 / Lint、`Check built-in rule sources` 与 ARM64 完整模块打包全部通过。
- **已验证（真机）**：已在 KernelSU（Android 17 / ARM64 / `ee2f9198`）完成覆盖安装与软重启实测：`abp-dns` 运行内存 `Pss: 9,696 kB`，跨订阅去重精确生效（`rules=15580 / duplicate_rules=32`），`block_doh=on` 非豁免 UID `2000` 15 ms 快速 `REJECT` 且 `abp-dns` 自身 DoH 上游实测返回 `"OK"`（`20 pkts RETURN` / `0 REJECT`，零自锁），`?verdict=` 返回 `200/400`，`diag-export.sh` 正常输出 `tun_sysfs`，伴侣 App 冷启动 `107 ms` 零崩溃。
- **尚未全量覆盖**：APatch、Magisk 老版本、ColorOS 17 真机实网、原生 `nftables` 代理共存实机及更多第三方 ROM 仍需社区实测反馈。

## 升级与回退提示

- **模块升级**：覆盖安装完整 ARM64 模块 ZIP 后建议重启（或临时 Root 下 `ksud soft-reboot`），原订阅、个人名单与偏好自动保留。
- **伴侣 App 同步升至 `v0.2.2`（`versionCode=4`）**：刷完模块并重启后，请在首页提示卡片或「设置 → 关于」一键覆盖升级随包伴侣 App，以获取一键排误杀向导、排行联动、原生去 `su` 目录/更新检查、`block_doh` 开关、6 态小组件与全尺寸 UI 加固。
- **旧包提示**：若安装时提示 `curl is required`，说明下载到了 ≤ `v0.13.0` 的过期搬运包（`v0.13.1+` 已内置 `bin/curl`），请从 GitHub Releases 或官网获取最新版本。
- **降级提醒**：不建议无备份直接降级回 `v0.15.0` 或更早版本。
