# AdBlock Pro 配套 App（原生壳 + 内置 WebUI）

独立于 Magisk/KernelSU 模块的本地控制端：一个极简原生壳（桌面图标 + 快捷设置磁贴），把仓库 `webroot/` 的完整 WebUI 直接打包进 APK `assets/` 并内嵌显示。

- `applicationId`：`com.ccmra.adblockpro`，`minSdk 26` / `targetSdk 35` / `compileSdk 35`。
- 只通过 `su` 读写模块：`/data/adb/adblockpro`（Unix socket / 配置文件）与 `/data/adb/modules/bindhosts_personal`（模块脚本与状态）；WebUI 静态资源来自 App APK 内置 `assets/`。
- 组件只有两个：`MainActivity`（LAUNCHER，不处理外部 Intent）与 `TakeoverTileService`（受 `BIND_QUICK_SETTINGS_TILE` 保护的快捷设置磁贴）。
- 无 `INTERNET` 权限：页面资源全部来自 App 内置 `assets/`（构建时直接引用仓库 `webroot/`），不访问网络。

## 架构

| 位置 | 作用 |
| --- | --- |
| `MainActivity` | 全屏边到边 `WebView` 宿主，从虚拟源 `https://adblockpro.local/` 加载 APK 内置 `assets/index.html`；启动先跑 `StartupPreflight`（`runInterruptible`，重试/退出即中断并杀掉阻塞的 `su`），冷启动延迟 400 ms 仅在真正阻塞等待授权弹窗时显示进度卡片（避免已授权场景闪屏），四种失败态分别显示对应文案与重试按钮 |
| `web/StartupPreflight` | 启动预检：单次 `su -c`（65 s 超时覆盖 Magisk/KernelSU 授权弹窗）同步校验 `uid=0` 与模块目录存在且无 `disable`/`remove`，再从 APK `AssetManager` 读取内置 `assets/index.html`；返回 `Ready(html)`、`Cancelled` 或 `ROOT_TIMEOUT`/`ROOT_DENIED`/`MODULE_UNAVAILABLE`/`ASSET_LOAD_FAILED` |
| `web/WebAssetPath` | 虚拟源与路径白名单：仅 `https://adblockpro.local`，路径仅 `[A-Za-z0-9._/-]`，拒绝 `..`、空段、百分号编码；扩展名决定 MIME |
| `web/BundledWebAssets` | 从 APK `AssetManager` 读取 `assets/` 内置的 WebUI 原始字节；先过 `WebAssetPath` 白名单，不再逐个 `su -c cat` 模块 `webroot/` |
| `web/RootShell` | 一次 `su -c` 调用：stdout/stderr 分流、硬超时；`ShellOutput.timedOut` / `suUnavailable` / `cancelled` 区分超时、`su` 不可用与协程取消（取消时立即 `destroyForcibly()` 杀子进程）；外部链接走 `am start` |
| `web/KsuBridge` | `window.ksu.exec(command, optionsJson, callbackName)`，对齐 `webroot/kernelsu.js`；回调名仅允许 `^ksu_exec_[0-9_]+$`；另含 `openUrl`（仅 `https://`）与 `shareFile`（只看诊断包文件名，root 读取后复制到 `cacheDir/diag`） |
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

WebUI 通过 `window.ksu.exec` 执行全部命令，其余能力（状态、接管、过滤、缓存、重启）保持在模块脚本中：

| 能力 | 命令 |
| --- | --- |
| 状态 | `curl --unix-socket …/abp-dns.sock http://localhost/api/v1/status` |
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

- 无 `INTERNET` 权限；导出组件仅为 `MainActivity`、`ShortcutActionActivity` 与 `TakeoverTileService`；`FileProvider` 与小组件 Receiver 均为 `exported="false"`。桌面小组件只执行 `ACTION_REFRESH`/`WIDGET_TOGGLE_TAKEOVER`/`WIDGET_CLEAR_CACHE`，其 PendingIntent 全部为显式 + `FLAG_IMMUTABLE`。
- `FileProvider`（`com.ccmra.adblockpro.fileprovider`）`exported="false"`，只暴露 `cacheDir/diag`，且需一次性 `FLAG_GRANT_READ_URI_PERMISSION`；诊断包先由 Root shell 读取并校验 zip/gzip 魔数，页面无法借用它分享任意文件。
- `POST_NOTIFICATIONS` 只服务于默认关闭的可选状态卡片；未开启时不会创建通知渠道，也不会发起 Root 读取。
- WebView：`allowFileAccess = false`、`allowContentAccess = false`、仅允许虚拟源；静态资源仅从 APK 内置 `assets/` 读取且仍经 `WebAssetPath` 白名单校验，外链一律 `am start` 交给系统处理。
- JS 桥只暴露 `exec`、只读的包名/通知查询、`openUrl`（仅 `https://`）与 `shareFile`（仅诊断包文件名）；回调名严格校验后才拼进 `evaluateJavascript`，stdout/stderr 用 `JSONObject.quote` 转义。
