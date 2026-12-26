# AdBlock Pro 跨会话开发交接基线（脱敏同步版）

> 更新时间：2026-12-26（UTC+8）
> 仓库真源：`origin/main`（开始任何开发前请先阅读 [AGENTS.md](../AGENTS.md) 与 [CONTRIBUTING.md](../CONTRIBUTING.md)）
> 说明：本文档为公开仓库可安全同步的脱敏交接基线，不包含本机路径、设备序列号、代理配置或私有服务器信息。

## 1. 当前代码基线（封板待发状态）

| 项 | 状态 |
|---|---|
| `origin/main` | **`0157b2f`**（在稳定正式版 **`v0.15.6` (`0089f27`)** 之上已合入 **43 个 PR `#305`–`#347`**，全部 CI 全绿并 squash 合并） |
| 正式版 / `module.prop` | **`v0.15.6` / `versionCode=71`**；伴侣 App **`v0.2.2` / `versionCode=4`**（尚未升版、未打新 Tag、未发新 Release） |
| 当前开放 PR | 0 个（开发一律基于 `origin/main` 独立分支 / worktree 开 PR） |
| 路线投票参考（2026-12，115 票） | 仅保留 WebUI 46（40%）、App 主体 + 轻量 WebUI 36（31%）、双轨并行 17（15%）、纯 App 16（14%）——保留 App 合计 60%，保留完整 WebUI 合计 55%，用户盘子稳定双轨 |

## 2. `v0.15.6` 之后已合入的 43 个 PR（`#305`–`#347`）

### 2.1 `abp-dns` 数据面性能、韧性与防绕过突破
- **分应用 UID 细粒度 DNS 规则引擎（`#345`）**：懒加载 `uidEngines map[uint32]*Engine`（未配置零内存开销），`MatchForUID` 同时覆盖直连查询与 CNAME / HTTPS / SVCB 别名链（优先级：`分应用 UID 规则 > 全局个人规则 > 订阅规则`），新增 `GET/POST /api/v1/filtering/app_rules|set_app_rules`、`check_host?uid=` 与 `"app_rules"` 能力位（共 15 项 `capabilities`）。
- **上游选路、预取与弱网韧性组合拳**：
  - EWMA 延迟感知选路（`load_balance` 差值 ≥15ms 优先快节点 + 1/16 周期探活 + `ResetNetwork()` 清零旧网延迟，`#341`）；
  - 热点域名 TTL 临期主动预取（命中 ≥2 次且原 TTL ≥10s 在剩余 ≤10% TTL 时经有界 `refreshQ` 静默续期，`#347`）；
  - `load_balance` 400ms Hedged Fast Failover 并发对冲 + 实时上游 EWMA 健康度 `upstream_health`（`#315`）；
  - `SERVFAIL`/`REFUSED` 跨节点与 `fallback_dns` 自动故障切换，权威 `NXDOMAIN` 绝不重试（`#329`）；
  - RFC 8767 断网缓存兜底（Serve-Stale）：关闭乐观缓存时过期条目仍优先查上游，上游失败或返回 `SERVFAIL`/`REFUSED` 时自动以 5s TTL 兜底并严格遵守 `ResetNetwork` 切网代际隔离（`#335`）；
  - 缓存穿透并发去重 Singleflight（`#323`）+ DoT 空闲 TLS 连接池（4 连接/节点、25s TTL、切网隔离）& DoT/DoH 共享 TLS 会话票据复用（`#320`）；
  - 前后台双保险切网复位：App `NetworkCallback` 调 `/api/v1/network-reset` + `service.sh` 5s 看门狗路由签名变化发 `SIGUSR1`（`#306`、`#319`）。
- **订阅条件刷新与低内存保护**：
  - HTTP `ETag` / `If-Modified-Since` 条件拉取，全 `304 Not Modified` 时走 `updateMetadataOnly` 跳过规则重编译与 2x 重载内存峰值（`#342`）；
  - 逐订阅 `duplicate_rules` 去重数与每周命中 `filter_hits`（`#310`、`#311`、`#317`）；
  - 智能 IPv6 兼容 `aaaa_policy = ipv4_preferred`（仅当存在 `A` 记录时抑制 `AAAA`，WebUI / App 三态同步，`#312`–`#314`）。
- **被拦 SDK 耗电死循环重试预警（`#343`）**：60 秒滑窗（6×10s，上限 64 key，~2.5 KiB RAM，零 goroutine）检测 ≥100 次/60s 高频重试，经 `/control/stats` 透出 `retry_storms` 并在 App 首页提示耗电风险（零 `%`）。

### 2.2 系统网络接管与防火墙 Go 收口
- **`iptables-restore --noflush -w 4` 原子批量提交（`#344`）**：`adblock-bootstrap net-reconcile` 将连续 ≥3 条同表规则合并为单次内核事务（保留透明串行回退），Android 17 实测 `httpdns-on --ipv6-filter`（~60 条规则）从 **`421 ms` 降至 `54 ms`（提速 7.8 倍）**。
- **TPROXY 排除应用热更新 + DoT 豁免（`#337`、`#338`）**：新增仅限 UDS 的 `POST /control/tproxy/exclude_uids` 差量原子更新内核 `ip rule pref 9000`（免重启/零丢缓存），`vpn-compat.sh refresh` 自动同步；`ADGUARD_BLOCK_DOT` 补齐排除应用 UID 豁免并去重 `diag-export.sh` 订阅计数。
- **`net-reconcile` 外挂链收口与原子 JSON 修补（`#307`、`#308`）**：DoT 853、HTTPDNS、DoH 443、IPv6 四条链并入 Go 期望态与原子回滚；`tools/bootstrap` 落地 `config_patch.go` 替代脆弱 `awk`/`sed`。
- **真机实测抓修 3 处底层 P1**：`#314`（`aaaa_policy` 透传）、`#324`（Android 17 BusyBox `awk` 严格 POSIX ERE）、`#328`（`customize.sh` 原子暂存替换 `curl`/`cacert.pem` 根治升级 `ETXTBSY`）。
- **看门狗架构结论**：现行 `service.sh` BusyBox 看门狗常驻仅 **`424 kB PSS`**，不替换为常驻 Go 进程以避免内存倒退。

### 2.3 伴侣 App 旗舰排错体验、批量操作与去 `su` 收口
- **分应用专属规则全链路 UI（`#346`）**：排误杀向导一键「仅此应用放行 / 撤销本应用放行」、实时查询详情一键「仅此应用放行 / 拦截」、个人名单页「分应用专属规则 (N)」管理卡片，并补齐回环不可用时（如 Debug/第三方签名包）透明回退 UDS `su` 通道。
- **定时观察批量操作 + 域名来源 App 追踪（`#340`）**：定时观察多选新增「批量拦截 (N)」/「批量放行 (N)」；独立侧车存储 `DomainOriginStore`（`SharedPreferences`，不污染 `blacklist.txt`/`whitelist.txt`），个人名单展示可点击的 `来源：<应用>` 标签并支持按域名/应用名/包名搜索。
- **排误杀 + 查漏拦 + 规则体检闭环**：
  - 排误杀向导补齐一键「撤销放行」、一键「排除应用」、放行名单包名防误用弹窗拦截与实时查询流零 `su`「清空」（`#316`、`#321`、`#339`）；
  - 新增「广告漏拦根因诊断（查漏拦）」4 类根因自动定性向导（`#333`）与规则页零 `su` 可折叠「规则体检」卡片（`#334`）；
  - 「本周拦截排行」新增「按应用」页签与一键「查记录」联动，全程零 `%`（`#325`、`#326`）；
  - 上游实时健康度 `upstream_health` 接入设置页、上游弹窗及脱敏诊断摘要（`#315`、`#318`、`#322`、`#324`）。
- **热路径去 `su` 封顶停手**：回环 `/api/v1/*` 补齐 8 条只读/控制路由（15 项 `capabilities`），公告/目录/更新检查迁原生 HTTPS，高频双 `su` 合并与更新检测折叠，App 冷启动由 `185 ms` 压至 `112 ms`（`#305`、`#306`、`#311`、`#327`、`#330`–`#332`）；低频系统配置保留 `su`，不继续无体感去 `su` 重构。

## 3. 最近一轮真机验收基线（Android 17 / KernelSU ARM64）

- **全量整包回归（`#305`–`#335`，Run `51809656740`）**：`v0.15.6-dev.d113c31` `ksud module install` 返回 `INSTALL_RC=0`（零 `ETXTBSY`），签名 APK 覆盖 `Success`，冷启动 `112 ms`，`CRASH_LINES=0`。
- **增量真机热调试实测（`#341`–`#347`）**：
  - `abp-dns` 常驻 **`Pss: 8,468–10,140 kB / SwapPss: 0 kB`**，平均响应 **`0.081–0.23 ms`**，15 项 `capabilities` 全在线，`retry_storms=none`，`app_rules={}`；
  - `adblock-bootstrap net-reconcile httpdns-on --ipv6-filter` 实测从 `421 ms` 降至 **`54 ms`（7.8× 提速）**；
  - `diag-export.sh --summary` 返回 `redaction_status=pass`、`diag_third_party_proxy=none`、`tproxy_mode=tproxy`、`subscriptions_enabled=2 / total=3`、`duplicate_rules_count=21`、`upstream_health_summary` 聚合正常，`ip rule` `9000`/`11000` 完好，外网 `200 OK`；
  - 伴侣 App 真机截屏验证名单页 `分应用专属规则 (1)` 渲染正常、`CRASH_LINES=0`，并实机抓修回环 403 时 UDS 回退路径（`#346`）。

## 4. 下一阶段高感知优先项与产品红线

1. **封板发版准备（仅在明确授权后执行）**：当前 `main` 已积累 43 个全绿 PR（建议升版 **`v0.16.0` / `versionCode=72`** + 伴侣 App **`v0.2.3` / `versionCode=5`**）；正式发版前需基于最终 CI 产物完成手机 + 平板 Release 装机验收、编写双口径更新日志，并严格遵守 `AGENTS.md` 不可变 Release 流程（未经授权不得改 `module.prop`、打 Tag 或触发 `release.yml`）。
2. **发版后下一阶段路线**：官方轻量高精微修补规则层（<50 KB，消化高频国内 SDK 漏拦与误杀）→ `vpn-compat.sh` 状态机下沉 `adblock-bootstrap` → 原生 `nftables`（netlink + IP/UID set）后端与 Android 17+ `eBPF cgroup` 预研。
3. **长期坚守红线**：
   - **零拦截率 `%`**：UI、通知栏与文档只展示计数，绝不展示拦截率百分比；
   - **纯 DNS 边界 + 双轨分层**：不做 HTTPS MitM、不内置代理内核、不卷 LSPosed Hook；WebUI 保持稳定基础控制面，复杂排错/体检/系统入口演进在伴侣 App；
   - **以用户可感知价值为门槛**：新 PR 必须直接改善拦截效果、排错体验或稳定性，不做无体感的工程洁癖重构。
