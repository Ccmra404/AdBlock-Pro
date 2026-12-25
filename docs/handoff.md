# AdBlock Pro 跨会话开发交接基线（脱敏同步版）

> 更新时间：2026-12-25（UTC+8）
> 仓库真源：`origin/main`（开始任何开发前请先阅读 [AGENTS.md](../AGENTS.md) 与 [CONTRIBUTING.md](../CONTRIBUTING.md)）
> 说明：本文档为公开仓库可安全同步的脱敏交接基线，不包含本机路径、设备序列号、代理配置或私有服务器信息。

## 1. 当前代码基线

| 项 | 状态 |
|---|---|
| `origin/main` | **`29b8b32`**（在稳定正式版 **`v0.15.6` (`0089f27`)** 之上已合入 **31 个 PR `#305`–`#335`**，全部 CI 全绿并 squash 合并） |
| 正式版 / `module.prop` | **`v0.15.6` / `versionCode=71`**（尚未升版、未打新 Tag、未发新 Release） |
| 当前开放 PR | 0 个（开发一律基于 `origin/main` 独立分支 / worktree 开 PR） |
| 路线投票参考（2026-12，115 票） | 仅保留 WebUI 46（40%）、App 主体 + 轻量 WebUI 36（31%）、双轨并行 17（15%）、纯 App 16（14%）——保留 App 合计 60%，保留完整 WebUI 合计 55%，用户盘子稳定双轨 |

## 2. `v0.15.6` 之后已合入的 31 个 PR（`#305`–`#335`）

### 2.1 `abp-dns` 数据面韧性、防绕过与规则体检
- **智能 IPv6 兼容**：`aaaa_policy = ipv4_preferred`（仅当存在 `A` 记录时抑制 `AAAA`），WebUI / App 三态同步，补齐启动参数透传（`#313`、`#314`）。
- **上游容错与弱网韧性**：
  - `load_balance` 400ms Hedged Fast Failover 并发对冲 + 实时上游 EWMA 健康度 `upstream_health`（`#315`）；
  - `SERVFAIL`/`REFUSED` 跨节点与 `fallback_dns` 自动故障切换，权威 `NXDOMAIN` 绝不重试（`#329`）；
  - RFC 8767 断网缓存兜底（Serve-Stale）：关闭乐观缓存时过期条目仍优先查上游，上游失败或返回 `SERVFAIL`/`REFUSED` 时自动用 5s TTL 兜底，严格遵守 `ResetNetwork` 切网代际隔离（`#335`）；
  - 缓存穿透并发去重 Singleflight（`#323`）；
  - DoT 空闲 TLS 连接池（4 连接/节点、25s TTL、切网隔离）+ DoT/DoH 共享 TLS 会话票据复用 + DoH 60s 连接回收（`#320`）；
  - 前后台双保险切网复位：App `NetworkCallback` 调 `/api/v1/network-reset` + `service.sh` 5s 看门狗路由签名变化发 `SIGUSR1`（零额外常驻进程，覆盖息屏与纯 WebUI 场景，`#306`、`#319`）。
- **规则体检底座**：引擎按订阅统计 `duplicate_rules` 去重数与每周命中 `filter_hits`（`#310`、`#311`、`#317`）。

### 2.2 系统网络接管与配置 Go 收口（稳定性底座）
- **`net-reconcile` 全链收口**：将 DoT 853、HTTPDNS、DoH 443、IPv6 四条外挂链并入 Go 期望态与失败回滚，保留 Shell 回退（`#309`）。
- **原子 JSON 配置修补**：在 `tools/bootstrap` 落地 `config_patch.go`，替换 `bindhosts.sh` 中脆弱的 `awk`/`sed` 改写（`#307`、`#308`）。
- **真机实测抓修 3 处底层 P1**：
  - `#314`：修复 `abp-dns` 启动时 `aaaa_policy` 传递遗漏；
  - `#324`：修复 `scripts/diag-export.sh` 在 Android 17 BusyBox `awk` 下的严格 POSIX ERE 兼容（`[^\]]*` → `[^]]*`）；
  - `#328`：修复 `customize.sh` 覆盖 `bin/curl` 与 `certs/cacert.pem` 时的 `Text file busy (ETXTBSY)` 升级竞态，改为暂存后原子 `mv -f` 替换。
- **看门狗架构结论**：实测现行 `service.sh` BusyBox 看门狗常驻仅 **`424 kB PSS`**，不替换为常驻 Go 进程以避免内存倒退。

### 2.3 可观测性、排错双闭环与规则体检
- **上游健康与脱敏诊断**：`/api/v1/status` 透出 `upstream_health` 接入 App 设置页与上游弹窗，`diag-export.sh --summary` 输出零 URL / 零 IP 泄漏的聚合摘要（`#315`、`#318`、`#322`、`#324`）。
- **按应用周拦截排行**：引擎统计每周 `top_blocked_uids`（持久化与周轮转），App 首页「本周拦截排行」新增「按应用」页签与一键「查记录」联动，全程零 `%`（`#325`、`#326`）。
- **排误杀 + 查漏拦双闭环**：
  - 排误杀向导补齐一键「撤销放行」回退与实时查询流「清空」按钮（`#316`、`#321`）；
  - 新增「广告漏拦根因诊断（查漏拦）」向导，自动把漏拦定性为 4 类根因（流量未过引擎 / 广告 SDK 规则缺口 / HTTPDNS-DoT-DoH 绕过 / 本地缓存或同域上限），支持一键试加黑/撤销加黑与清缓存复测（`#333`）；
  - 规则页新增零 `su` 可折叠「规则体检」卡片，揪出缓存异常、高重复冗余与周零命中订阅并支持一键停用省内存（`#334`）。

### 2.4 伴侣 App 热路径去 `su` 与能力位解耦（已封顶停手）
- 回环 `/api/v1/*` 新增 `querylog_config`、`querylog/clear`、`filtering/status`、`check_host`、`dns_info`、`test_upstream_dns` 6 条接口（并修复探测忽略自定义 `bootstrap_dns`），上报 `api_version` + 13 项 `capabilities`（`#305`、`#310`、`#331`）。
- 维护公告迁原生 HTTPS（`#312`），高频查询流/域名检测/上游测试走零 `su` 回环（`#306`、`#321`、`#332`），黑白名单/可信 Wi-Fi 双 `su` 合并（`#327`），随模块伴侣更新检测折叠进总览 `su`（`#330`）。
- **已明确停手**：去 `su` 已吃完热路径前 85% 红利（App 冷启动由 `185 ms` 压至 `112 ms`），剩余低频设置/防火墙操作不再为了去 `su` 增加双端维护债。

## 3. 最近一轮真机验收基线（Android 17 / KernelSU ARM64，Run `51809656740`）

- **装包与升级**：`v0.15.6-dev.d113c31`（SHA-256 `EB12359C...6BC228`）`ksud module install` 返回 `INSTALL_RC=0`（零 `ETXTBSY`），随包 Release 签名 APK 覆盖安装 `Success`，`ksud soft-reboot` 后 `modules_update` 清空。
- **核心引擎**：`abp-dns` 常驻 **`Pss: 10,648 kB / SwapPss: 0 kB`**，平均耗时 **`0.23 ms`**，13 项 `capabilities` 全部在线，`FALLBACK_SHELL=0`，`ip rule` / `ip -6 rule` `priority 11000` 系统路由完好，外网连通 `HTTP/1.1 200 OK`。
- **诊断与伴侣 App**：`diag-export.sh --summary` 返回 `DIAG_RC=0`、`redaction_status=pass`、`duplicate_rules_count=21`、`upstream_health_summary` 聚合正常；伴侣 App 冷启动 **`TotalTime: 112 ms`**，零崩溃。
- **待人工 UI 目视复核项**：`#333`「查漏拦」弹窗交互与 `#334`「规则体检」展开态卡片布局（核心逻辑已由 CI JUnit4 单测覆盖）。

## 4. 下一阶段高感知优先项与产品红线

1. **官方轻量高精修补规则层**：基于真实漏拦样本沉淀几十 KB 精选规则，补齐国内高频 SDK 变体与常见误杀白名单。
2. **封板发版准备（仅在明确授权后执行）**：当前 `main` 已积累 31 个全绿 PR；正式发版前需完成双端真机人工 UI 点验、编写双口径更新日志，并严格遵守 `AGENTS.md` 不可变 Release 流程（未经授权不得改 `module.prop`、打 Tag 或触发 `release.yml`）。
3. **长期坚守红线**：
   - **零拦截率 `%`**：UI、通知栏与文档只展示计数，绝不展示拦截率百分比；
   - **纯 DNS 边界 + 双轨分层**：不做 HTTPS MitM、不内置代理内核、不卷 LSPosed Hook；WebUI 保持稳定基础控制面，复杂排错/体检/系统入口演进在伴侣 App；
   - **以用户可感知价值为门槛**：新 PR 必须直接改善拦截效果、排错体验或稳定性，不做无体感的工程洁癖重构。
