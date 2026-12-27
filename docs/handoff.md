# AdBlock Pro 跨会话开发交接基线（脱敏同步版）

> 更新时间：2026-12-27（UTC+8）
> 仓库真源：`origin/main`（开始任何开发前请先阅读 [AGENTS.md](../AGENTS.md) 与 [CONTRIBUTING.md](../CONTRIBUTING.md)）
> 说明：本文档为公开仓库可安全同步的脱敏交接基线，不包含本机路径、设备序列号、代理配置或私有服务器信息。

## 1. 当前代码基线（`v0.15.8` 候选封板就绪）

| 项 | 状态 |
|---|---|
| `origin/main` | **`deda25b`**（在已发布的不可变稳定版 **`v0.15.7` / `versionCode=72` (`ad46f6a`)** 之上已合入 **23 个全绿 PR `#350`–`#372`**，含双路预封板审计、全仓热路径池化/零拷贝优化与三端国内 SDK 指纹强一致） |
| 正式版 / `module.prop` | **`v0.15.7` / `versionCode=72`**；伴侣 App **`v0.2.3` / `versionCode=5`**（`v0.15.8` 尚未升版、未打新 Tag、未发新 Release） |
| 当前开放 PR | 0 个（开发一律基于 `origin/main` 独立分支 / worktree 开 PR） |
| 路线投票参考（2026-12，115 票） | 仅保留 WebUI 46（40%）、App 主体 + 轻量 WebUI 36（31%）、双轨并行 17（15%）、纯 App 16（14%）——保留 App 合计 60%，保留完整 WebUI 合计 55%，用户盘子稳定双轨 |

## 2. `v0.15.7` 之后已合入的 23 个 PR（`#350`–`#372`）

### 2.1 `abp-dns` 数据面协议合规、韧性与热路径加固
- **并发引导解析 + Singleflight + RFC 8305 Happy Eyeballs（`#361`、`#367`）**：`internal/bootstrap` 升级并发 `A+AAAA` 查询（300ms 异族宽限防丢包 AAAA 卡死 3s）、同主机 Singleflight（带 `Flush()` 代际隔离）、多引导节点故障切换总预算切分（防黑洞主引导饿死备用节点），以及 RFC 8305 250ms 交错双栈建连（互斥锁防取消 FD 泄漏）。
- **RFC 8484 DoH 合规与僵死连接自愈 + UDP 截断合规（`#362`）**：DoH 请求线格式固定 `ID=0` 并还原调用方 `origID`，经 `httptrace.GotConn` 识别僵死复用连接并透明重连 1 次（对齐 DoT）；UDP（直连 + TPROXY）按客户端 EDNS0 `UDPSize`（`[512, 4096]`，无 EDNS0 为 `512`）截断并置 `TC=1`（TCP 保持不截断）。
- **订阅拉取瞬态抖动重试（`#363`、`#367`）**：`DownloadConditional` 遇瞬态传输失败或镜像 `429`/`502`/`503`/`504` 自动退避 `350ms` 重试 1 次；永久 `4xx`、`context.Canceled`、环回 SSRF 拦截（包装 `ErrInvalidURL`）与超限错误立即失败。
- **包名绑定分应用规则 + 自适应重试风暴退避（`#355`、`#357`、`#367`）**：
  - 新增 `app_rule_packages`（`uid -> <userId>:<packageName>`，16 项 `capabilities` 含 `"app_rule_packages"`，强校验多用户 `uid/100000`）与 `adblock-bootstrap app-rules-rebind`（开机 `tool.sh` 与备份恢复 `config-backup.sh` 按 `/data/system/packages.list` 自动迁移重装/换机漂移 UID、清理已卸载应用，超 4 MiB 或不可读时 fail-safe 不删规则）；
  - 全局 `REDIRECT` 模式下对触发 ≥100 次/60s 重试风暴的被拦域名动态启用 `10s` `blocked_response_ttl` 退避（`PerAppMode` TPROXY 与分应用 UID 规则永不抬高 TTL，风暴消退自动回 `0`）。
- **全仓热路径审计加固（`#368`、`#370`、`#371`）**：
  - `upstream.go` 对快返回 `SERVFAIL`/`REFUSED` 上游改为惩罚记失败而非误记低延迟成功（修复 `load_balance` EWMA 倒挂）；`exchangeTLS` 强制校验响应 DNS ID 不匹配报错；`exchangeCoalesced` 无并发等待者跳过 `resp.Copy()`；`exchangeDoH` 原地清零报文头 ID（省去每次 DoH 请求深拷贝）并排空非 200 响应体；`cache.go` 命中深拷贝移出全局锁；
  - `internal/sockdiag` 有界池化复用最多 8 个 `AF_NETLINK` socket + 32 KiB 读缓冲 + 72 B 请求缓冲（加 `SO_RCVTIMEO=2s`、`EINTR` 重试与 `nlmsg_seq` 校验，仅 `NLMSG_DONE` 干净收尾后归还，异常即关 FD），Android 17 内核真机实测通过；
  - `server.go` TPROXY UDP 并发加 256 信号量护栏，防弱网重试风暴打爆内存；
  - `querylog.go` / `sdkcounts.go` 缓存当前 ISO 周时间边界，并改用零分配 `matchesDomainSuffix`（单测确认 `0 allocs`，每条放行查询消除 ~38 次堆分配）。

### 2.2 防火墙全链原子无断档与 VPN/代理自愈
- **全模式原子 `ip*tables-save` + `ip*tables-restore --noflush -w 4` 快路径（`#358`、`#360`、`#365`）**：
  - `outer-sync`（DoT 853 / HTTPDNS / DoH 443）、`redirect`、`tproxy`、`off`、`ipv6-block*` 与 `ipv6-redirect*` 全部走并行 table dump + 单次内核原子提交（干净表跳过 restore、失败透明回退逐条/Shell），`tproxy` 改用单一原子 `ip route replace` 消除旧 `ip route del` 断档；
  - Android 17 ARM64 实测：6 条外挂链重建 `210–239 ms → 16 ms`（13–15×）、摘链 `212 ms → 21 ms`（10×）、干净无操作 `9 ms`（23×）、`redirect` `36 ms`、`tproxy` `45 ms`，且实现零丢包窗口切换。
- **并行 `vpn-probe` + 零额外开销接管漂移自愈（`#350`、`#364`、`#367`）**：
  - `adblock-bootstrap proxy-conflict` 并行化并新增统一 `vpn-probe` 接入 `scripts/vpn-compat.sh`（5 秒看门狗探测从 `56–77 ms` 压至 `15–24 ms`）；
  - `vpn-probe --report-takeover` 复用已抓回的 IPv4 `mangle`/`nat` 快照上报 `own_takeover`（双 IPv4 后端任一报错不误报 `absent`），在无代理且 `vpn-compat-state=none` 但本模块 IPv4 链被外部清空时自动 `apply_redirect heal` 恢复。
- **防绕过与诊断补齐（`#354`、`#359`、`#364`、`#367`）**：`block_doh` 补齐国内 5G 双栈 DNSPod IPv6 与 Quad9 备用节点；`diag-export.sh --summary` 修正 `private_dns_mode`（`null` 回退读 `private_dns_default_mode`）与 `companion_app_installed`（区分 `no`/`unknown`），新增脱敏纯数字 `retry_storms_count` 与 `app_rules_uid_count`（平衡扫描 JSON 防正则 `}` 截断）。

### 2.3 伴侣 App 与 WebUI 双端能力及预封板审计修复
- **WebUI 零额外 Shell 遥测（`#352`、`#366`）**：复用既有状态 JSON 呈现总览/逐订阅 `duplicate_rules`、每周 `filter_hits` 与实时 `retry_storms` 预警（零 `%`），补齐空槽位 `:empty{display:none}`。
- **伴侣 App 排错与分应用规则闭环（`#351`、`#353`、`#356`、`#359`、`#366`、`#368`）**：
  - 实时查询流搜索框与「查记录」全链路接入服务端 `?search=`（300ms 防抖、英文/中文应用名保留本地过滤、保留旧核 `?verdict=` 400 回退）；
  - 名单页新增「`+ 添加`」直接创建分应用专属规则弹窗（含域名合法性校验与包名防误填），首页重试风暴卡新增「仅此应用放行」，规则页「域名检查」接入 `check_host?uid=` 按应用模拟（失败不静默回退全局），保存规则按 `app_rule_packages` 能力位自动附带 `<userId>:<packageName>`；
  - 预封板审计清零 6 项问题：`setAppScopedDomainRule` 新增 `loadAppRulesOrNull()` 写前实时重读（防冷启动覆盖旧规则）、排误杀/查漏拦向导自动清/还原隐藏服务端 `?search=`、`onInspectUidInQueryLog` 同步重置本地搜索/筛选，以及清理 3 处冗余 Kotlin 编译告警；
  - **国内广告/统计 SDK 指纹三端强一致 + 漏拦精准对齐（`#372`）**：扩展至 26 类 / 75 个精确域名后缀（新增腾讯灯塔/Bugly、小米/华为/OPPO/vivo 广告、Mintegral、京东广告及穿山甲/快手补全），新增永久三端一致性单测防漂移；App `AdLeakDiagnosis` 与 `selectSuspectUnblockedDomains` 对齐 Go 引擎剔除 `SERVFAIL` / `sni` / `aaaa_policy`。

## 3. 最近一轮真机验收基线（Android 17 / KernelSU ARM64）

- **统一 CI 完整包软重启回归（`#350`–`#367`，Run `52077417283`）**：
  - Release 签名伴侣 APK（`2,082,921 B`）+ 统一模块 ZIP（`11,324,530 B`，SHA-256 校验一致，`MOD_INSTALL_RC=0`）+ `ksud soft-reboot` → `MODULES_UPDATE=CLEARED`；
  - `abp-dns` 常驻 **`Pss: 10,288 kB / SwapPss: 0 kB`**，平均查询 **`0.075 ms`**，16 项 `capabilities` 全在线，`rules=15,237 / duplicate_rules=26`，双上游 `77 ms / 143 ms`（0 失败）；
  - `adblock-bootstrap vpn-probe --report-takeover --json` → `{"status":"absent","conflict":"none","netproxy":"not_installed","own_takeover":"present"}`（`24 ms`）；`app-rules-rebind` 对 429 个已装应用实测 `13 ms`；
  - `diag-export.sh --summary` 返回 `DIAG_RC=0`、`redaction_status=pass`、`private_dns_mode=off`、`companion_app_installed=yes`（`0.2.3`）、`tproxy_mode=tproxy`、`retry_storms_count=0`、`app_rules_uid_count=0`；
  - `ADGUARD_TPROXY_DNS` + `table 236` + `ip rule` / `ip -6 rule` `11000` 完整，`FALLBACK_SHELL=0`，外网 `HTTP/1.1 200 OK`；
  - Release 伴侣 App 冷启动 **`174 ms`**，`CRASH_LINES=0`。

## 4. 下一阶段高感知优先项与产品红线

1. **封板发版准备（仅在明确授权后执行）**：当前 `main` 已积累 23 个全绿 PR 且 `v0.15.7` 线上零公开 Bug，已进入真机日常浸泡阶段，具备发 **`v0.15.8` / `versionCode=73`** + 伴侣 App **`v0.2.4` / `versionCode=6`** 条件；正式发版前需完成真机浸泡与双机完整包升级复验、编写双口径更新日志，并严格遵守 `AGENTS.md` 不可变 Release 流程（显式 `-f channel=stable`，未经授权不得改 `module.prop`、打 Tag 或触发 `release.yml`）。
2. **发版后中长期方向**：官方轻量高精微修补规则层（<50 KB，消化高频国内 SDK 漏拦与误杀）→ 持续按需打磨双端排错与国内订阅源可用性；原生 `nftables` 防火墙后端暂缓（主流 Android 17 真机仍多为 `iptables legacy` 无 `nft` 二进制）。
3. **长期坚守红线**：
   - **零拦截率 `%`**：UI、通知栏与文档只展示计数，绝不展示拦截率百分比；
   - **纯 DNS 边界 + 双轨分层**：不做 HTTPS MitM、不内置代理内核、不卷 LSPosed Hook；WebUI 保持稳定基础控制面，复杂排错/体检/系统入口演进在伴侣 App；
   - **以用户可感知价值为门槛**：新 PR 必须直接改善拦截效果、排错体验或稳定性，不做无体感的工程洁癖重构。
