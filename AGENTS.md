# AGENTS.md — AdBlock Pro 协作与提交规则

适用范围：整个仓库。面向 Codex、ChatGPT、本地 AI 编程会话及人类贡献者。开始写代码前必须阅读本文件及 [CONTRIBUTING.md](CONTRIBUTING.md)。本文件规定提交**流程**，不能替代真实测试。

## 1. 唯一事实来源与多会话协作

- **GitHub 远端仓库是代码事实来源**：每次工作前读取 `origin/main` 的最新 SHA、`module.prop`、现有 PR、最新构建状态及对应变更。不能根据旧聊天、旧截图、旧本地工作树声称代码已合并或已发布。
- 开始任何改动前执行或等效检查：`git fetch origin --prune`、`git status --short`、`git log -1 --oneline origin/main`、`gh pr list --state open`。**不得直接在 `main` 上开发或推送**。
- 一个主题一个分支一个 PR：`fix/<scope>-<topic>`、`feat/<scope>-<topic>`、`perf/<scope>-<topic>`、`docs/<topic>`、`chore/<topic>`。相互独立的修复分别开 PR；需要依赖另一 PR 时明确说明 base 及依赖。
- 修改前检查是否已有其他会话正在修改相同文件或维护同一 PR；**不要直接覆盖别人的分支、重置别人未完成的工作、擅自 force-push、改写历史或绕过 PR**。冲突时先比较差异并说明解决策略。
- **PR 未合并 ≠ 功能已进入 `main`，Actions artifact ≠ GitHub Release，CI 通过 ≠ 真机通过。** 汇报时必须区分这些状态。
- 同一个缺陷由其他会话修复后，先检查当前远端是否已包含修复，避免重复提交。

## 2. 安全与兼容边界（不得静默改变）

- 产品使用自研 Go 核心 **`abp-dns` ARM64** 做本地 DNS 过滤（通过 UDS `/data/adb/adblockpro/abp-dns.sock` 与按需开启的 `127.0.0.1` loopback App 控制端口通信，不再依赖外部 AdGuard Home）；默认仅接管 IPv4 明文 TCP/UDP 53，IPv6 DNS 接管提供可控三态 `off / redirect / block`（**默认 `off`**，其中 `redirect` 在缺少 `ip6table_nat` 的现代 Android GKI 内核上自动降级为阻断 IPv6 53 端口回退 IPv4）。**没有明确产品决策及兼容测试，不得擅自更改 IPv6 默认值、阻断全量 IPv6、切换核心架构或更改默认规则档位。**
- Root 环境包含 **KernelSU、Magisk、APatch** 及其标准接口衍生版，且须兼顾**临时 Root 与软重启（`modules_update`）**场景。优先按能力发现 BusyBox/接口，避免将 `/data/adb/ksu` 路径写死在通用业务代码中。各环境的安装、启动、日志、名单、后台任务必须保持功能一致。
- **DNS 接管与 VPN 兼容必须 fail-open**：在监听 UDP/TCP 和服务实际就绪前不得安装重定向；服务异常、卸载、禁用、代理活跃或防火墙清理失败时必须确保不把系统 DNS 指向不可用解析器；VPN 兼容守护进程须经 FD 安全的 `scripts/detach.sh` 拉起，避免 `resume_wait` 假死。
- **用户数据与凭据红线**：保留 `/data/adb/adblockpro`（核心配置、规则缓存、`app-signers.conf`）与 `/data/adb/bindhosts_personal`（个人黑白名单、订阅预设、历史与偏好），不得因升级或清理脚本静默清空。**严禁上传或打印 `admin.auth`、keystore 密码、API Key、真实设备日志敏感字段**；发布 ZIP 与脱敏反馈包不得包含设备私有凭据。
- **伴侣 App 权限与双轨规范（`v0.15.3` 方案 A）**：
  - `v0.15.3` 保持单模块 ZIP 内嵌原生伴侣 APK + 保留完整 `webroot/` WebUI 双轨共存；不走开机静默安装，只做 WebUI / App 内按 `companion.version`（`versionCode`）引导一键覆盖更新。
  - 权限遵循「功能刚需正常申请（`INTERNET`、`ACCESS_NETWORK_STATE`、`POST_NOTIFICATIONS`、`QUERY_ALL_PACKAGES` 等）、非必要敏感隐私权限（定位/通讯录/短信/相机/麦克风）不乱加」；明文 HTTP 仅限 `127.0.0.1` 回环（`network_security_config.xml`）。
  - **三类通知边界严禁混淆**：维护公告（顶栏铃铛 `notice.sh`）、静默状态卡片（`StatusNotificationManager`）、版本更新检测（`companion.version` / `update.json`）各自独立归口。
  - **Compose 双主题（Material 3 + 澎湃 MIUIX）实现红线**：
    - `LocalDensity` 字号缩放放在主题外层，并在所有会新建 Android 窗口的弹层（`Dialog`、`DropdownMenu`、`MiuixListPopup`、`MiuixSuperDialog`、`MiuixSuperBottomSheet`）内重新透传 `scaledDensity`；
    - 忙碌锁定（`dismissable = false`）时，MIUIX `MiuixSuperBottomSheet` 必须传 `allowDismiss = dismissable`，`MiuixSuperDialog` 必须配 `BackHandler(enabled = !dismissable) {}`，且退场动画期间禁止重复触发确认/取消回调；
    - 涉及 `webui-config.sh edit-source` 的连续修改必须基于 `pendingReplaces` 链式替换，且同步 `valid_custom_url` 校验；`clear-app-cache` 必须阻断 `android` / `com.android.systemui`；所有异步刷新不得在失败时清空已有缓存数据。
- 不能用未验证的“大改重构”取代稳定的启停链；优先小而可回滚的补丁，并为失败分支补测试。

## 3. 必须遵守的开发—审查—构建流程

1. **确认基线**：记录 `main` SHA、相关 PR 和现有 Release。判断修复属于哪个分支，避免旧 PR 与新 `main` 混用；新开发一律从 `origin/main` 建独立 `git worktree`，不污染主工作区既有未提交文件。
2. **最小化修改（默认启用 Ponytail）**：清楚说明要修复的真实故障和预期行为；坚持最小完整改动，避免顺手重构无关代码或改版本号。
   - **反馈准入与“分析权 / 动工权”分离**（详见 [docs/engineering-lessons.md](docs/engineering-lessons.md)）：处理外部反馈时，AI 只做**按设备/用户去重归类 + 给“做 / 不做 / 暂缓”建议**；未经用户明确批准，即使 10 行改动也不准直接开 PR。需求须同时满足：① 普遍性痛点或真 Bug；② 位于纯本地 DNS 过滤边界内（不做 MitM、不内置代理内核、不改删/占位其他 App 本地缓存）；③ 不增加单人长期维护负担。
   - **小步发版节奏**：每攒 **5–8 个核心改动**即做真机验收并封板发版，同步清理测试噪声、旧版已修、信息不足与明确不做的 Issue，不在 `main` 上连续堆叠十几个核心 PR。
3. **添加回归测试**：对 Shell、Go、Kotlin App、WebUI、GitHub Actions 的关键故障均补最少一个失败/成功场景。对防火墙、升级、Root 路径等设计**负面用例和可恢复性测试**；不可用的工具用模拟注入，不要求 CI 真 Root。
4. **验证分工（本机轻测 + 云端 CI 全量）**：
   - **本机仅跑轻量定向检查**：`sh -n`、1–3 个定向 `node --test <file>`、以及改 Go 时的 `go test -race ./...`；**严禁本地全量跑 `node --test tests/*.test.mjs`**，常规 APK/ZIP 重编译优先交由 GitHub Actions 云端 CI（除非用户明确要求本地热装调试）。
   - **独立审查分工**：代码修改推 PR 后，由独立审查角色（WorkBuddy 国际版或轻量只读子代理）对照 `origin/main..HEAD` 与后端脚本/字节码做 P0/P1/P2 审查，不能拿旧 commit 的绿灯代替新 commit 验证。
5. **提交与 PR**：使用 Conventional Commits（如 `fix(dns): ...`、`feat(app): ...`、`test(root): ...`、`ci(release): ...`），提交不包含密码、密钥或生成的本地配置。PR 按仓库模板填写影响范围、测试证据、风险、回退方式、真机状态。
6. **等待确认**：除非用户明确授权合并或发布，否则保持 PR 为 Draft；不要自动合并到 `main`，不要默默创建 GitHub Release。功能已在自己的分支验证 ≠ 获得发布授权。

## 4. 版本、构建与发布不可变性

- 模块版本以 **`module.prop` 中的 `version` 和 `versionCode`** 为准。准备新的发布版本时同步检查构建工作流、更新说明；版本号应与升级路径一致，`versionCode` 递增。
- **更新日志分层口径**：GitHub Release 详细日志（`docs/release-<版本>.md`）保留完整技术改动与验证清单；Root 管理器 / 模块内更新日志（`docs/module-update-<版本>.md`）及其他非 GitHub 渠道采用极简幽默风格（「修复了一些已知 Bug，更新了一些新功能，提高了一些稳定性。」），同时**刷入/升级注意事项照常写全**，底部附 GitHub 完整日志链接。
- PR 与开发分支只允许生成标有 `-dev.<sha>` 或等效明显标记的**测试 artifact**；绝不把未经人工确认的预览包发布到官方 Releases，也不要让测试包覆盖正式版本。
- **只有明确的主分支手动 `workflow_dispatch` 可以创建 GitHub Release**。严禁 push 自动发布；同一个 tag 与资产不可覆盖（不能用 `--clobber`、删除重建或直接替换旧版）。要修复已发布版本，必须提高版本号并发布新 tag。
- Release 前确保相关 PR 已合并且必要验证对应**将要发布的确切 SHA**；CI 包含 APK/ZIP 结构、SHA256、ARM64 架构、凭据排除、安装器和基础配置的检查。
- **真机验收必须用户实际执行并反馈**：至少覆盖安装升级、重启后 DNS、Wi‑Fi/移动网络、暂停恢复、规则管理、日志/诊断；宣称兼容 Magisk/APatch 须分别有对应真机证据。不能声称 AI 或云 CI 已完成真机刷机。
- 发布完成后提供 tag、具体提交 SHA、可安装 ZIP 和测试结论；明确“未测试项目”，并保留上一可用版本以便回滚。

## 5. 特别说明：工作流与 GitHub 设置

- **文档规则不会自动限制 GitHub API 操作。** 如 GitHub 计划允许，仓库管理员可在 Settings 为 `main` 配置 PR 与状态检查保护、限制直接 push/force push。**当前新仓库为公开仓库，但服务器端分支保护仍需在 GitHub Settings 中实际核验；不能因为仓库公开就假定保护已启用。** 若尚未启用，应严格执行人工 PR 流程和 CI 证据核对。
- 修改 `.github/workflows/release.yml` 时尤其检查：发布条件、测试 ZIP 与正式 ZIP 隔离、不能覆盖已有 Release、所有打包文件变动会触发 PR 测试。
- 如果当前 `main` 工作流尚未符合上述门禁，**先修复工作流并通过 PR 合并，再做下一次发布**。不允许因为“以前一直这样”就跳过规则。
- 与其他会话交接时，每次提供：`main` SHA、当前工作分支和 PR、最新测试 run、未合并改动、仍待真机验证事项。不得只报告“已经完成”。

本文件为协作约束，修改本文件本身也应通过独立 PR 审核，不应将它与不相关的功能开发混在同一个提交。
