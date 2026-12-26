# AdBlock Pro v0.15.7

## 本版本新增与加固

### 分应用细粒度规则与核心 DNS 性能飞跃（`core/abp-dns`）
- **分应用 UID 细粒度放行/拦截规则全链路（`#345` / `#346`）**：`abp-dns` 新增懒加载 `uidEngines`（未配置时零内存/零开销），`MatchForUID` 同时覆盖直连查询与 CNAME / HTTPS / SVCB 别名链，优先级为「分应用专属规则 > 全局个人规则 > 订阅规则」；新增 `GET/POST /api/v1/filtering/app_rules|set_app_rules`、`check_host?uid=` 与 `"app_rules"` 能力位；伴侣 App 在排误杀向导、实时查询详情与个人名单页同步提供一键「仅此应用放行 / 仅此应用拦截」与管理视图（支持回环不可用时透明回退 UDS），终结“放行一个域影响全局”痛点。
- **热点域名主动预取、EWMA 延迟选路与弱网韧性组合拳（`#315` / `#320` / `#323` / `#329` / `#335` / `#341` / `#347`）**：
  - `load_balance` 启用 EWMA 延迟感知选路（健康上游差值 ≥15 ms 优先发快节点，每 16 次轮询探活慢节点防饿死，`ResetNetwork()` 清零旧网延迟）+ 400 ms Hedged Fast Failover 并发对冲探测；
  - 热点缓存域名（命中 ≥2 次、原 TTL ≥10 秒）在剩余 ≤10% TTL 时复用有界后台队列主动静默续期，保持零卡顿命中；
  - 新增缓存穿透并发去重（Singleflight）、`SERVFAIL`/`REFUSED` 跨节点与 `fallback_dns` 故障切换（绝不重试权威 `NXDOMAIN`）、RFC 8767 断网缓存兜底（关闭乐观缓存时上游异常仍以 5 秒短 TTL 兜底，严格遵循切网代际隔离）；
  - DoT 新增每节点最多 4 条空闲 TLS 连接池（25 秒 TTL、切网隔离）与 DoT/DoH 共享 TLS 会话票据复用；前后台双保险切网复位（App `NetworkCallback` + `service.sh` 5 秒看门狗路由签名变化发 `SIGUSR1`）。
- **订阅条件刷新、规则体检与 SDK 耗电死循环监测（`#309` / `#310` / `#317` / `#342` / `#343`）**：
  - 订阅下载支持 HTTP `ETag` / `If-Modified-Since` 条件拉取，全 `304 Not Modified` 时仅更新时间戳、跳过引擎重编译与双倍内存峰值；
  - 按订阅精准统计跨列表去重数 `duplicate_rules`、每周命中次数 `filter_hits` 与每周按应用拦截排行 `top_blocked_uids`；
  - 新增 60 秒滑窗被拦 SDK 高频重试监测（上限 64 键、约 2.5 KiB 内存、零 goroutine，每分钟 ≥100 次触发），通过 `/control/stats` 推送 `retry_storms` 并在伴侣 App 首页发出耗电预警。
- **智能 IPv6 兼容策略 `aaaa_policy = ipv4_preferred`（`#312`–`#314`）**：仅当域名存在 `A` 记录时抑制 `AAAA`，纯 IPv6 站点自动放行；WebUI 与伴侣 App 双端升级为 3 档选择器（`关闭` / `优先 IPv4` / `全部抑制`）。

### 防火墙原子提交与 TPROXY 排除热更新（`tools/bootstrap` + `scripts/`）
- **`net-reconcile` 外挂链收口与 `iptables-restore --noflush` 批量原子提交（`#307` / `#308` / `#344`）**：DoT 853、HTTPDNS、DoH 443、IPv6 四条链统一收口至 Go 期望态与失败回滚，对连续 ≥3 条同表规则自动合并为单次内核事务提交（保留透明串行回退），Android 17 实测 `httpdns-on --ipv6-filter` 建链耗时从 `421 ms` 压至 `54 ms`（提速 7.8 倍）；`tools/bootstrap` 新增原子 JSON 修补替换脆弱 `awk`/`sed`。
- **TPROXY 排除应用免重启热更新与 DoT 豁免（`#337` / `#338`）**：新增仅限 UDS 的 `POST /control/tproxy/exclude_uids` 差量原子热更新内核 `ip rule pref 9000`（免重启核心、零丢缓存），`vpn-compat.sh refresh` 自动同步；`ADGUARD_BLOCK_DOT` 补齐排除应用 UID 豁免，并修复 `diag-export.sh` 订阅计数重复统计。
- **底层真机 P1 修复（`#324` / `#328` + 本次收口）**：修复 Android 17 BusyBox `awk` 严格 POSIX ERE 兼容、修复 `customize.sh` 覆盖 `bin/curl` / `certs/cacert.pem` 时的 `ETXTBSY` 升级竞态（改为暂存后原子 `mv -f` 替换），并修正 `scripts/iptables.sh` `redirect_status` 对 `ADGUARD_SNI_OBS` 链的检查表名。

### 伴侣 App（`v0.2.3` / `versionCode=5`）排错闭环、批量操作与去 `su` 收口
- **定时观察多选批量操作与域名来源 App 追踪（`#340`）**：定时观察多选新增「批量拦截 (N)」/「批量放行 (N)」；独立侧车存储记录域名与来源 App 对应关系（不污染 `blacklist.txt`/`whitelist.txt`），个人名单行展示可点击的 `来源：<应用>` 标签并支持按域名、应用名或包名搜索。
- **排误杀 + 查漏拦 + 规则体检 + 按应用排行（`#316` / `#318` / `#321` / `#325` / `#326` / `#333` / `#334` / `#339`）**：
  - 排误杀向导补齐一键「撤销放行」、一键「排除应用」、个人放行名单输入包名时自动拦截引导排除应用，以及实时查询流零 `su`「清空」；
  - 新增「广告漏拦根因诊断（查漏拦）」4 类自动定性向导（支持一键试加黑/撤销与清缓存复测）与规则页可折叠「规则体检」卡片（揪出异常/冗余/周零命中订阅一键停用）；
  - 首页「本周拦截排行」新增「按应用」页签与一键「查记录」联动，设置页与上游弹窗零 `su` 实时展示各上游延迟与健康态（仅展示真实拦截次数与延迟计数）。
- **热路径去 `su` 封顶加速（`#305` / `#306` / `#311` / `#327` / `#330`–`#332`）**：回环 `/api/v1/*` 补齐 8 条只读/控制路由（15 项 `capabilities`），维护公告迁原生 HTTPS，高频双 `su` 合并与随模块伴侣更新检测折叠，冷启动耗时压至约 `112 ms`。

## 验证情况

- **已验证（CI）**：GitHub Actions 全量 `go-core`（含 `-race`）、`static-and-unit`（1,292 项）、Android Gradle 编译 / JUnit4 单测 / Lint 与 ARM64 完整模块打包全部通过。
- **已验证（真机）**：已在 KernelSU（Android 17 / ARM64，手机与平板双端）完成实机验证：`abp-dns` 常驻 `Pss 8.5–10.6 MB / SwapPss 0 kB`，平均响应 `0.081–0.23 ms`，15 项 `capabilities` 全在线，`httpdns-on --ipv6-filter` 建链耗时由 `421 ms` 降至 `54 ms`，`diag-export.sh --summary` 返回 `redaction_status=pass`，伴侣 App 名单页分应用专属规则卡片实机截屏正常、零崩溃。
- **尚未全量覆盖**：APatch、Magisk 老版本及更多第三方 ROM / 代理组合仍需社区实测反馈。

## 升级与回退提示

- **模块升级**：覆盖安装完整 ARM64 模块 ZIP 后建议重启（或临时 Root 下 `ksud soft-reboot`），原订阅、个人名单与偏好自动保留。
- **伴侣 App 同步升至 `v0.2.3`（`versionCode=5`）**：刷完模块并重启后，请在首页提示卡片或「设置 → 关于」一键覆盖升级随包伴侣 App，以获取分应用专属规则管理、定时观察批量操作与域名来源追踪、查漏拦向导、规则体检、按应用拦截排行与耗电重试预警。
- **旧包提示**：若安装时提示 `curl is required`，说明下载到了 ≤ `v0.13.0` 的过期搬运包（`v0.13.1+` 已内置 `bin/curl`），请从 GitHub Releases 或官网获取最新版本。
- **降级提醒**：不建议无备份直接降级回 `v0.15.0` 或更早版本。
