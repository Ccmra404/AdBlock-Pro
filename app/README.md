# AdBlock Pro 配套 App（Compose 原生壳 + 内置 WebUI）

独立于 Magisk/KernelSU 模块的本地控制端：基于 Jetpack Compose + Material 3 的全尺寸自适应原生 App 骨架（支持手机、横屏、折叠屏与平板，含原生总览页、原生按应用实时查询流页、桌面图标、小组件与快捷设置磁贴），同时在「完整面板」标签页无缝内嵌打包进 APK `assets/` 的仓库 `webroot/` 完整 WebUI。

- `applicationId`：`com.ccmra.adblockpro`，`minSdk 26` / `targetSdk 35` / `compileSdk 35`。
- 核心控制优先走本机回环：`AppControlClient` 通过 `app-session.sh` 握手获取内存会话，直连 `abp-dns` 的 `127.0.0.1` Bearer 接口；旧版模块或握手失败时自动回退到 `su` + Unix socket。模块状态、接管、私人 DNS 与重启等特权操作仍通过 `su` 读写 `/data/adb/adblockpro` 与 `/data/adb/modules/bindhosts_personal`；WebUI 静态资源来自 App APK 内置 `assets/`。
- 组件只有两个：`MainActivity`（LAUNCHER，不处理外部 Intent）与 `TakeoverTileService`（受 `BIND_QUICK_SETTINGS_TILE` 保护的快捷设置磁贴）。
- `INTERNET` 权限仅用于连接本机 `127.0.0.1` 上的 `abp-dns` 控制接口（及后续应用内更新/通知能力）；页面资源全部来自 App 内置 `assets/`（构建时直接引用仓库 `webroot/`），WebView 仍锁定 `https://adblockpro.local` 且不直接联网。`network_security_config.xml` 默认禁止明文，仅对 `127.0.0.1` 放行。

## 架构

| 位置 | 作用 |
| --- | --- |
| `MainActivity` | 边到边 Compose 宿主，托管启动预检态与 `AppShell`；持有一个保活的单例 `WebView` 从虚拟源 `https://adblockpro.local/` 加载 APK 内置 `assets/index.html`；启动先跑 `StartupPreflight`（`runInterruptible`，重试/退出即中断并杀掉阻塞的 `su`），冷启动延迟 400 ms 仅在真正阻塞等待授权弹窗时显示进度卡片（避免已授权场景闪屏），五种失败态分别显示对应文案与重试按钮；前台同步系统私人 DNS 状态给 Compose 总览页与 WebView |
| `ui/theme/Theme` | Material 3 主题（Android 12+ 支持动态取色，低版本提供深/浅色回退方案） |
| `ui/AppShell` | 全尺寸自适应导航壳（`BoxWithConstraints`）：窄竖屏使用底部 `NavigationBar`，宽屏/横屏/折叠屏（`width >= 600dp || height < 480dp`）切换左侧 `NavigationRail`；管理总览、实时查询与完整面板三个标签页，切换标签页时保持唯一 `WebView` 实例不销毁重建 |
| `ui/OverviewScreen` | 原生总览页：展示运行状态 Hero 卡片、DNS 接管与广告过滤开关、响应式指标卡片网格（1/2/3 列自适应）、清理缓存/重启核心/前往完整面板快捷操作，以及系统私人 DNS 冲突提示与一键关闭 |
| `ui/LiveQueryLogScreen` | 原生按应用实时查询流页：异步读取 `PackageManager` 应用列表，直连 Loopback `GET /api/v1/querylog?uid=<uid>&limit=200`，支持应用筛选、拦截状态筛选、域名搜索、手动刷新与前台可选 3 s 自动轮询（离页/退后台即停） |
| `ui/StartupViews` | 原生 Compose 启动等待卡片与五种预检失败态卡片 |
| `data/QueryLogParser` | 纯 Kotlin 的 `/api/v1/querylog` JSON 解析器（不依赖 `org.json`，可直接运行纯 JVM 单测） |
| `web/StartupPreflight` | 启动预检：单次 `su -c`（65 s 超时覆盖 Magisk/KernelSU 授权弹窗）同步校验 `uid=0` 与模块目录存在且无 `disable`/`remove`，再从 APK `AssetManager` 读取内置 `assets/index.html`；返回 `Ready(html)`、`Cancelled` 或 `ROOT_TIMEOUT`/`ROOT_DENIED`/`MODULE_UNAVAILABLE`/`ASSET_LOAD_FAILED` |
| `web/WebAssetPath` | 虚拟源与路径白名单：仅 `https://adblockpro.local`，路径仅 `[A-Za-z0-9._/-]`，拒绝 `..`、空段、百分号编码；扩展名决定 MIME |
| `web/BundledWebAssets` | 从 APK `AssetManager` 读取 `assets/` 内置的 WebUI 原始字节；先过 `WebAssetPath` 白名单，不再逐个 `su -c cat` 模块 `webroot/` |
| `web/RootShell` | 一次 `su -c` 调用：stdout/stderr 分流、硬超时；`ShellOutput.timedOut` / `suUnavailable` / `cancelled` 区分超时、`su` 不可用与协程取消（取消时立即 `destroyForcibly()` 杀子进程）；外部链接走 `am start` |
| `web/KsuBridge` | `window.ksu.exec(command, optionsJson, callbackName)`，对齐 `webroot/kernelsu.js`；回调名仅允许 `^ksu_exec_[0-9_]+$`；新增 `KsuBridge.abpRequest(method, path, bodyJson, callbackName)` 调用共享 `AppControlClient` 并回调 `{ok,status,body,error,fallback}`；另含 `openUrl`（仅 `https://`）与 `shareFile`（只看诊断包文件名，root 读取后复制到 `cacheDir/diag`） |
| `data/AppControlClient` | 内存级 Loopback Bearer 客户端：`sh /data/adb/adblockpro/scripts/app-session.sh $uid` 握手（3 s 超时），解析 `port`/`token` 且不落盘；严格路由白名单（与 `core/abp-dns/internal/api/app_control.go` 一致，其中 `GET /api/v1/querylog` 仅允许严格的 `uid`/`limit` 正整数查询参数）；`HttpURLConnection` + `Proxy.NO_PROXY`、2 s 超时、Bearer 头、256 KB 响应上限；401/403/IO 时清缓存重握手并最多重试 1 次；握手失败返回 `transportUnavailable` |
| `data/RootModuleClient` | 状态、过滤开关与清缓存优先走 `AppControlClient`，仅 `transportUnavailable` 时自动回退 `su`；接管、私人 DNS、重启核心、小组件状态与快捷方式保持原 `su` 链路 |
| `web/DiagnosticShare` | 诊断包文件名白名单（`adblock-pro-diag-<时间戳>[-n].zip\|tar.gz`）、MIME 与 zip/gzip 魔数校验 |
| `TakeoverTileService` | 状态栏磁贴，`bindhosts.sh --takeover on\|off`，`Dispatchers.IO` + 1.5 s 超时 |
| `widget/AdBlockWidgetProvider` | 2×1–4×1 桌面小组件，纯黑白 RemoteViews；`updatePeriodMillis=0`，仅在系统唤醒与自身广播时 `goAsync()` + 2 s 超时读一次状态 |
| `notify/StatusNotificationManager` | 可选静默状态卡片（默认关闭、`IMPORTANCE_LOW`、零前台服务/零定时器），随 App/磁贴/小组件/快捷方式事件刷新 |

`webroot/` 与 `module.prop` 仍由模块侧维护，是唯一真源：`app/build.gradle.kts` 通过 `sourceSets.getByName("main") { assets.srcDir(rootProject.file("../webroot")) }` 直接打包仓库 `webroot/`，不复制副本、不生成时间戳文件，保持 F-Droid 可复现构建；CI 用 `tools/verify_apk_webroot.py` 校验 APK `assets/` 与仓库 `webroot/` 文件集合及 SHA-256 完全一致。WebUI 依赖宿主提供 `window.ksu.exec`。

## 构建

Gradle 根工程就是本目录（`app/`），APK 名为 `app-debug.apk` / `app-release-unsigned.apk`。

```bash
# CI：Gradle 由 gradle/actions/setup-gradle 提供
gradle testDebugUnitTest lintDebug assembleDebug assembleRelease

# 本地：仓库不提交 gradle-wrapper.jar（避免二进制），首次可生成
gradle wrapper --gradle-version 8.11.1
./gradlew assembleDebug
```

`gradlew` / `gradlew.bat` 在缺少 wrapper jar 时会回退到 PATH 上的 `gradle`，两者都没有时给出明确提示后退出。

## 与模块的契约

WebUI 通过 `window.ksu.exec` 执行命令，并通过 `window.ksu.abpRequest` 走本机回环控制；模块侧能力（状态、接管、过滤、缓存、重启）仍由模块脚本与 `abp-dns` 提供：

| 能力 | 命令 |
| --- | --- |
| 回环控制 | `window.ksu.abpRequest(method, path, bodyJson, callbackName)`，仅 `GET/POST` 白名单路由；回调 `{ok,status,body,error,fallback}` |
| 状态（回环优先） | `GET /api/v1/status`；回退 `curl --unix-socket …/abp-dns.sock http://localhost/api/v1/status` |
| 模块状态 | `sh /data/adb/modules/bindhosts_personal/bindhosts.sh --status` |
| DNS 接管 | `bindhosts.sh --takeover on\|off` |
| 广告过滤 | `curl -X POST /api/v1/filtering -d '{"enabled":true\|false}'` |
| 清理缓存 | `curl -X POST /api/v1/cache/clear` |
| 关闭私人 DNS | `bindhosts.sh --disable-private-dns` |
| 重启核心 | `bindhosts.sh --restart` |
| 维护公告 | `bindhosts.sh --notice list\|dismiss <id>`（抓取由 `scripts/notice.sh` 在 Root shell 内完成） |
| 公告开关 | `bindhosts.sh --set-notice on\|off`（写入 `settings.conf` 的 `notice_enabled`） |
| 诊断包 | `sh scripts/diag-export.sh`，末行输出 zip/tar.gz 路径 |

`--status` 不输出 `enable_ipv6_dns`，客户端在一次 `su` 调用里追加读取 `/data/adb/adblockpro/settings.conf` 的该键。

## 安全边界

- `INTERNET` 权限由 `android:networkSecurityConfig="@xml/network_security_config"` 约束：全局 `cleartextTrafficPermitted="false"`，仅允许 `127.0.0.1` 明文回环；`AppControlClient` 只接受 `app_control.go` 白名单路由、强制 `Proxy.NO_PROXY` 与 256 KB 响应上限。WebView 仍锁定虚拟源 `https://adblockpro.local`，页面不从 `webroot/` 直接发起网络请求。导出组件仅为 `MainActivity`、`ShortcutActionActivity` 与 `TakeoverTileService`；`FileProvider` 与小组件 Receiver 均为 `exported="false"`。桌面小组件只执行 `ACTION_REFRESH`/`WIDGET_TOGGLE_TAKEOVER`/`WIDGET_CLEAR_CACHE`，其 PendingIntent 全部为显式 + `FLAG_IMMUTABLE`。
- `FileProvider`（`com.ccmra.adblockpro.fileprovider`）`exported="false"`，只暴露 `cacheDir/diag`，且需一次性 `FLAG_GRANT_READ_URI_PERMISSION`；诊断包先由 Root shell 读取并校验 zip/gzip 魔数，页面无法借用它分享任意文件。
- `POST_NOTIFICATIONS` 只服务于默认关闭的可选状态卡片；未开启时不会创建通知渠道，也不会发起 Root 读取。
- WebView：`allowFileAccess = false`、`allowContentAccess = false`、仅允许虚拟源；静态资源仅从 APK 内置 `assets/` 读取且仍经 `WebAssetPath` 白名单校验，外链一律 `am start` 交给系统处理。
- JS 桥只暴露 `exec`、`abpRequest`（Loopback 白名单桥）、只读的包名/通知查询、`openUrl`（仅 `https://`）与 `shareFile`（仅诊断包文件名）；回调名严格校验后才拼进 `evaluateJavascript`，stdout/stderr 与 `abpRequest` 载荷用 `JSONObject.quote` 转义。
