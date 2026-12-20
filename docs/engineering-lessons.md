# AdBlock Pro 开发经验与工程规范

> 本文沉淀自 `v0.15.x` 演进、多轮全仓审计与真机排障实践，面向人类维护者与后续 AI 协作会话。协作流程红线以根目录 [AGENTS.md](../AGENTS.md) 为准。

---

## 1. 产品与需求治理（单人可持续）

### 1.1 需求准入三问
接到新功能或外部反馈时，先过三关，**有一条不满足即婉拒或暂缓**：
1. **是不是普遍性痛点或真 Bug？**（强制按**设备 / 提交者去重**，避免被单个高频用户的连发 Issue 带偏。）
2. **在不在纯本地 DNS 过滤边界内？**（不做 HTTPS MitM、不内置 `sing-box` / `mihomo` 代理内核、不改删/占位其他 App 的 `/data/data` 本地缓存文件。）
3. **会不会给单人维护增加长期负担？**（如「个人规则按应用分组」这类高复杂度低频功能直接拒绝。）

### 1.2 分析权与动工权分离
- AI 处理反馈池时，**默认只输出去重归类与「做 / 不做 / 暂缓 + 理由」**；未经用户明确批准，即使只有 10 行改动也不直接开 PR。
- 顺手改动红线：不要在修复 A 时顺手给 B 加未要求的 UI 提示（例如不要在用户主动放行的白名单里弹琥珀色广告警告）。
- 每次发版同步清理反馈池：测试噪声、旧版已修、信息不足无法复现、明确不做的 Issue 及时简短回复并关单。

### 1.3 纯 DNS 拦截能力预期管理
- 不做 MitM 时，纯 DNS 拦截国内开屏广告的天花板约 **70%–85%**。以下三类物理无解，应在文档与回复中坦诚说明：
  1. 业务主域 / 共享 CDN 同域复用；
  2. 客户端本地预缓存素材；
  3. App 私有 HTTPDNS 直连 IP 池。
- `block_mode=ip`（`0.0.0.0` / `::`）比 `NXDOMAIN` 更稳妥，后者更容易触发国内 SDK 立即切备用 HTTPDNS/DoH 重试。

### 1.4 发版节奏与 UI 边界
- **小步快跑**：每攒 **5–8 个核心改动**就做真机验收并封板发版，不要在 `main` 上连续堆叠十几二十个 PR 后才集中上机。
- **契约共享、交互分层**：
  - WebUI 保持**单一 Miuix 主题**，长期保留完整主干能力（开关、DNS 策略、订阅、名单、日志、脱敏诊断）；
  - 伴侣 App 保持 **Miuix + Material 3 双主题**（差异锁定在 `AppTheme.kt` / `DualComponents.kt` Token 与组件层，严禁写双份业务状态流），独享磁贴、小组件、通知栏卡片、实时查询详情弹窗、启动引导页与 AI 排错工作流；
  - 控制接口状态响应维护显式 `api_version` 字段；前端消费新增策略字段时必须做能力检测（如 `hasOwnProperty('aaaa_policy')`），避免新前端破坏旧模块保存。

---

## 2. 渐进演进与架构收敛

- **渐进收口，不推倒重写**：将最脆弱的 Shell 控制层逐步迁入 `tools/bootstrap` Go 二进制并保留 Shell 回退；一次性生命周期脚本（`customize.sh` / `uninstall.sh` / `post-fs-data.sh`）留在 Shell。
- **期望态协调器（`net-reconcile`）**：先切 IPv4 主干（`REDIRECT` / `TPROXY` / `off` + 失败原子回滚），DoT / HTTPDNS / IPv6 等独立外挂链等 ROM 兼容性充分验证后再收口。
- **看门狗与 fail-open 熔断**：滑动窗口 5 分钟内连续异常退出 3 次即严格 fail-open 摘除规则、持久化熔断 JSON（`watchdog-fuse.json`）并停止周期重试，绝不每几分钟自动重试造成周期性断网；仅在显式重启（`run:*`）、持续稳定运行或设备重启后清零。
- **回退必须留痕**：Shell 调用 Go helper 失败回退时，不要把 stderr 全量吞进 `/dev/null`，应截断记录退出码与关键错误，便于区分「旧二进制无此子命令」与「真实执行/锁超时失败」。

---

## 3. Android Root、网络与防火墙避坑

1. **禁止在能力探测中复用正式链名（`#268`）**：
   - `tproxy_capable()` 等探测函数必须使用**专用探针链**（如 `ADGUARD_TPROXY_PROBE`、`ADGUARD_SNI_PROBE`）并在探测后立即清理。复用正式链名 `ADGUARD_TPROXY_DNS` 会在 `ksud soft-reboot` 后撞上 `Chain already exists` 并误回退到 `REDIRECT`。
2. **`TPROXY_MARK` 与 `ip rule` 清理必须避开 Android `netd`**：
   - `0x1` 极易与第三方代理 / 厂商脚本冲突；`0x20000` 是 Android `netd` 的 `protectedFromVpn` 标志位（低 20 位 `0x000FFFFF` 内）。
   - 当前采用高位 **`0x10000000/0x10000000`**（bit 28），同时避开 `abp-dns` 的 `DefaultBypassMark = 0x20000000`。
   - Android 17 `netd` 自身也在 **priority `11000` / `12000`** 下放置系统策略路由（`iif lo oif dummy0/rmnet_data* uidrange 0-0 lookup <iface>`、`iif tun* lookup local_network`）；清理旧规则严禁只写 `ip rule del priority 11000/12000`，必须显式限定 `table main` / `table 236` / `table 100`。
3. **第三方代理共存与 IPv6**：
   - 不与 `box` / `sing-box` / `mihomo` 抢 `ip6tables` 或 53 端口；冲突探测维持保守 fail-open 暂停，不静默全局改写 `aaaa_policy`。
   - 需要零 `ip6tables` 干扰时，使用 `ipv6_dns_mode=off` + 可选纯 DNS 侧 `aaaa_policy=nodata_all`（明确提示可能影响纯 IPv6 站点，默认 `off`）。
4. **全链路快速失败（`REJECT`）**：
   - DNS / DoT / HTTPDNS 阻断链统一使用 `REJECT`（`tcp-reset` / `icmp-port-unreachable` / `icmp6-port-unreachable`），严禁 `DROP` 导致客户端卡死 3–5 秒。
5. **Android `mksh` / BusyBox / KernelSU 兼容**：
   - `mksh` 为有符号 32 位算术，比较无符号 UID 上限（`4294967294`）必须分段比较，避免溢出。
   - 创建目录统一使用 `abp_mkdir_p`，不要直接写 `mkdir -p`（部分 BusyBox/KernelSU 对绝对路径报错）。
   - 写敏感/状态文件优先 `( umask 077; printf ... > "$tmp" )` + `mv -f` 原子落盘；Go `*time.Time` 字段在 Shell 侧拿不到时间时必须**省略该字段**，不要输出 `"tripped_at":""`。
   - 临时 Root + 软重启场景下，涉及安装/状态探测须兼顾 `/data/adb/modules_update/` 与 `modules/`；守护进程通过 `scripts/detach.sh` 安全释放 FD（`9>&- 8>&-`）。
   - `bindhosts.sh --status` 属于只读查询，不能创建锁文件或改写状态；同时注意函数命名避免撞到测试切片关键字（例如 `status() {`）。
6. **真机红线**：
   - 禁止在测试机上跑 `adb shell monkey` 或修改系统旋转锁定（`accelerometer_rotation`）。

---

## 4. 隐私与诊断红线

- **诊断包零域名硬不变量**：`diag-export.sh` 严禁读取查询日志，严禁包含用户访问过的具体域名，单行长度保持 `<= 240` 字符。
- **方案 A + B 物理隔离**：
  - 方案 A（进 `diag-export.sh`）：仅通过 UDS `/control/stats` 读取固定枚举的**零域名 SDK 放行类别计数**（`unblocked_sdk_counts`），并对 `SERVFAIL`、已命中白名单/规则的记录排除计入；
  - 方案 B（仅在伴侣 App 反馈页）：**默认不勾选**，由用户逐条挑选 1–10 条明文域名，仅拼入在线反馈描述，绝不写入离线导出诊断压缩包。
- **区分「未配置默认值」与 `unknown`**：配置键缺失时输出 `off_default` / `default`，不要和读取失败混成 `unknown`。
- **防伪造解析**：Shell 解析含 `stderr_tail` 的 JSON 时，先剥离 `stderr_tail` 再匹配 `tripped` / `reason`，避免子进程日志内容伪造状态。

---

## 5. 测试、审查与发布避坑

- **本机 vs 云端分工**：Windows 本机无 Go/Android SDK 时，仅跑 `bash -n`、`node --check`、定向 `node --test <file>`（避开 `diag-log-redaction.test.mjs`）；完整 Go `-race`、Node 全矩阵、Gradle Lint/单测与打包全部交给 GitHub Actions CI。
- **Shell 字符串与工具路径**：Windows PowerShell 调 `bash`/`awk` 需前置 `C:\Program Files\Git\bin;C:\Program Files\Git\usr\bin`；`adb shell` 传脚本优先用单引号 here-string 管道给 `su -c sh`，避免双引号在宿主提前展开变量；`gh` 输出 JSON 时加 `2>$null` 防止 `hint:` 污染解析。
- **独立审查聚焦高风险点**：优先核查升级兼容性、回滚完整性、旧二进制回退、FD 泄漏、Compose 跨窗口 `LocalDensity`/忙碌锁防误关、状态解析失败不覆盖缓存。
- **证据分层汇报**：严格区分 `已查 / 已测（本机定向） / 已构（CI） / 已装（真机） / 已发（Release）`；`Actions artifact` 不等于 `GitHub Release`，CI 绿不等于真机通过。
- **接口核实**：`core/abp-dns` 正式状态路由为 `/control/status` 与 `/api/v1/status`（含 `api_version: 1`），无 `/control/health` 路由。
- **过期包快速止损**：报 `curl is required` 即为 ≤ `v0.13.0` 过期搬运包（`v0.13.1+` 已内置 `bin/curl`）。
- **正式发布必传 `-f channel=stable`**：`release.yml` 的 `workflow_dispatch` 默认 `channel: prerelease`，漏传会生成不可变预发布（缺 `update.json` 与 `changelog.md` 且无法覆盖 Tag）。触发正式版必须显式执行 `gh workflow run release.yml --ref main -f channel=stable`；发完立刻校验 `isPrerelease=false`、`isDraft=false`、`releases/latest` 指向该版本、且 `update.json` 与 `changelog.md` 均已上传。
