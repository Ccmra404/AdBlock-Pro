# AdBlock Pro v0.15.8

面向 Android ARM64 Root 环境（KernelSU / Magisk / APatch）的本地 DNS 过滤模块与随包原生伴侣 App（**`v0.2.4` / `versionCode=6`**）。本次版本聚焦**防火墙全模式原子无断档切换、IPv4 接管漂移自愈、`abp-dns` 协议合规与热路径池化加速、包名绑定分应用规则自动重绑、以及三端国内广告/统计 SDK 识别升级**。

## 主要变更

### 防火墙全模式原子快路径与接管漂移自愈（`tools/bootstrap` + `scripts/`）
- **全模式 `ip*tables-save` + `ip*tables-restore --noflush -w 4` 原子快路径（`#358` / `#360` / `#365`）**：将 `outer-sync`（DoT 853 / HTTPDNS / DoH 443）、`redirect`、`tproxy`、`off`、`ipv6-block*`、`ipv6-redirect*` 全部纳入并行 table dump + 单次内核原子提交（干净表跳过 restore、失败透明回退）；`tproxy` 改用单一原子 `ip route replace` 消除旧 `ip route del` 断档，Android 17 真机实测切链耗时压至 `9–45 ms`（提速 10–23 倍）且实现零丢包窗口切换。
- **并行 `vpn-probe` + 零额外开销接管漂移自愈（`#350` / `#364` / `#367`）**：`proxy-conflict` 并行化并引入统一 `vpn-probe`（看门狗探测从 `56–77 ms` 压至 `15–24 ms`）；复用已抓回的 IPv4 `mangle`/`nat` 快照上报 `own_takeover`，当无代理活跃但本模块 IPv4 链被系统或第三方工具清空时自动执行 `apply_redirect heal` 恢复接管。
- **防绕过与诊断精度补齐（`#354` / `#359` / `#364` / `#367`）**：`block_doh` 补齐国内 5G 双栈 DNSPod IPv6 与 Quad9 备用节点；`diag-export.sh --summary` 修正 `private_dns_mode`（`null` 回退读 `private_dns_default_mode`）与 `companion_app_installed` 探测，并新增脱敏纯数字 `retry_storms_count` 与 `app_rules_uid_count`。

### `abp-dns` 协议合规、弱网韧性与热路径池化加速（`core/abp-dns`）
- **并发引导解析 + Singleflight + RFC 8305 Happy Eyeballs（`#361` / `#367`）**：`internal/bootstrap` 升级并发 `A+AAAA` 查询（300 ms 异族宽限防丢包 AAAA 卡死）、同主机 Singleflight（带代际隔离）、多引导节点故障切换总预算切分（防黑洞主引导饿死备用），以及 250 ms 交错双栈建连。
- **RFC 8484 DoH 合规 + DoT 响应 ID 校验 + EDNS0 截断（`#362` / `#371`）**：DoH 请求线格式原地清零 `ID=0`（免深拷贝 `dns.Msg`），经 `httptrace.GotConn` 识别僵死连接透明重连 1 次并排空非 200 响应体；DoT 新建连接严格校验响应 DNS ID；UDP（直连 + TPROXY）按客户端 EDNS0 `UDPSize`（`[512, 4096]`）截断并置 `TC=1`。
- **热路径池化、无锁拷贝与零分配匹配（`#368` / `#370` / `#371`）**：
  - `internal/sockdiag` 新增有界 `NETLINK_SOCK_DIAG` socket + 32 KiB 读缓冲 + 72 B 请求缓冲池（上限 8 个，附 `SO_RCVTIMEO=2s`、`EINTR` 重试与 `nlmsg_seq` 校验，异常立即关闭 FD），显著削减 TPROXY 每查询系统调用与堆分配；
  - `cache.go` 命中深拷贝移出全局互斥锁，`exchangeCoalesced` 无并发等待者跳过 `resp.Copy()`；
  - `upstream.go` 对快返回 `SERVFAIL`/`REFUSED` 上游惩罚记失败（修复 `load_balance` EWMA 倒挂），`server.go` 为 TPROXY UDP 增加 256 并发护栏，`querylog` 缓存 ISO 周边界并改为零分配域名后缀匹配（单测确认 `0 allocs`）。
- **重试风暴自适应退避 + 订阅下载瞬断重试 + 包名绑定规则（`#355` / `#357` / `#363` / `#367`）**：
  - 全局 `REDIRECT` 模式下对触发 ≥100 次/60s 重试风暴的被拦域名动态启用 `10s` `blocked_response_ttl` 退避（TPROXY 与分应用 UID 规则永不抬高 TTL，风暴消退自动回 `0`）；
  - 订阅下载遇瞬态传输失败或镜像 `429`/`502`/`503`/`504` 自动退避 `350 ms` 重试 1 次；
  - 新增 `app_rule_packages`（16 项 `capabilities`）与 `adblock-bootstrap app-rules-rebind`，开机及备份恢复自动按 `/data/system/packages.list` 迁移重装/换机漂移 UID。

### 伴侣 App（`v0.2.4` / `versionCode=6`）与 WebUI 排错及三端 SDK 升级
- **国内广告/统计 SDK 指纹扩至 26 类 / 75 精确后缀（`#372`）**：新增腾讯灯塔/Bugly/MDT、小米/华为/OPPO/vivo 广告、Mintegral 汇量、京东广告/埋点及穿山甲/快手补全，Go 核心 / 伴侣 App / WebUI 三端强一致并新增永久防漂移单测；App「查漏拦」与候选筛选同步剔除 `SERVFAIL`、`sni` 与 `aaaa_policy`，不再把网络故障误报为规则漏拦。
- **分应用排错闭环与预封板审计清零（`#351` / `#352` / `#353` / `#356` / `#359` / `#366`）**：
  - 实时查询流搜索框与「查记录」接入服务端 `?search=`（300 ms 防抖、保留中英文应用名本地过滤）；
  - 名单页支持「`+ 添加`」直接新建分应用专属规则，首页重试风暴卡新增「仅此应用放行」，规则页「域名检查」支持按应用 `check_host?uid=` 模拟，保存分应用规则自动附带包名绑定；
  - WebUI 零额外 Shell 复用状态 JSON 展示逐订阅去重数 `duplicate_rules`、每周 `filter_hits` 与 `retry_storms` 预警（全界面零 `%`）；
  - 修复冷启动重试风暴一键放行覆盖既有分应用规则、排误杀/查漏拦隐藏搜索词残留等 6 项审计问题。

## 验证情况

- **已验证（CI）**：GitHub Actions 全量 `go-core`（含 `-race`）、`static-and-unit`、Android Gradle 编译 / JUnit4 单测 / Lint 与 ARM64 完整模块打包（Release 签名伴侣 APK）全部通过。
- **已验证（真机）**：已在小米平板 8 Pro（KernelSU / Android 17 / ARM64）完成多轮真机实测与完整 CI 包软重启回归：`sockdiag` 池化内核实测 `0.00s` 通过；`abp-dns` 常驻 `Pss 8.1–10.3 MB / SwapPss 0 kB`，平均响应 `0.075 ms`，16 项 `capabilities` 全在线，`vpn-probe --report-takeover` 返回 `own_takeover:present`，`diag-export.sh --summary` 返回 `DIAG_RC=0 / redaction_status=pass`，Release 伴侣 App 冷启动 `174–200 ms` 零崩溃。
- **尚未全量覆盖**：APatch、Magisk 老版本及更多第三方 ROM / 代理组合仍需社区实测反馈。

## 升级与回退提示

- **模块升级**：覆盖安装完整 ARM64 模块 ZIP 后建议重启（或临时 Root 下 `ksud soft-reboot`），原订阅、个人名单、分应用规则与偏好自动保留。
- **伴侣 App 同步升至 `v0.2.4`（`versionCode=6`）**：刷完模块并重启后，请在首页提示卡片或「设置 → 关于」一键覆盖升级随包伴侣 App，以获取 26 类国内 SDK 识别、分应用规则直建与包名自动重绑、首页重试风暴一键放行、服务端查询搜索及单应用域名检查。
- **旧包提示**：若安装时提示 `curl is required`，说明下载到了 ≤ `v0.13.0` 的过期搬运包（`v0.13.1+` 已内置 `bin/curl`），请从 GitHub Releases 或官网获取最新版本。
- **降级提醒**：不建议无备份直接降级回 `v0.15.0` 或更早版本。
