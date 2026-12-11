# AdBlock Pro 配套 App（原生壳 + 模块 WebUI）

独立于 Magisk/KernelSU 模块的本地控制端：一个极简原生壳（桌面图标 + 快捷设置磁贴），把模块 `webroot/` 的完整 WebUI 内嵌显示。

- `applicationId`：`com.ccmra.adblockpro`，`minSdk 26` / `targetSdk 35` / `compileSdk 35`。
- 只通过 `su` 读写模块：`/data/adb/adblockpro`（Unix socket / 配置文件）与 `/data/adb/modules/bindhosts_personal`（脚本与 `webroot/`）。
- 组件只有两个：`MainActivity`（LAUNCHER，不处理外部 Intent）与 `TakeoverTileService`（受 `BIND_QUICK_SETTINGS_TILE` 保护的快捷设置磁贴）。
- 无 `INTERNET` 权限：页面资源全部来自模块 `webroot/`，不访问网络。

## 架构

| 位置 | 作用 |
| --- | --- |
| `MainActivity` | 全屏边到边 `WebView` 宿主，从虚拟源 `https://adblockpro.local/` 加载 `webroot/index.html`；未获 Root 或模块未安装时显示原生空状态 + 重试 |
| `web/WebAssetPath` | 虚拟源与路径白名单：仅 `https://adblockpro.local`，路径仅 `[A-Za-z0-9._/-]`，拒绝 `..`、空段、百分号编码；扩展名决定 MIME |
| `web/ModuleWebAssets` | 通过 `su -c cat` 读 `webroot/` 原始字节 |
| `web/RootShell` | 一次 `su -c` 调用：stdout/stderr 分流、硬超时；外部链接走 `am start` |
| `web/KsuBridge` | `window.ksu.exec(command, optionsJson, callbackName)`，对齐 `webroot/kernelsu.js`；回调名仅允许 `^ksu_exec_[0-9_]+$` |
| `TakeoverTileService` | 状态栏磁贴，`bindhosts.sh --takeover on\|off`，`Dispatchers.IO` + 1.5 s 超时 |
| `widget/AdBlockWidgetProvider` | 2×1–4×1 桌面小组件，纯黑白 RemoteViews；`updatePeriodMillis=0`，仅在系统唤醒与自身广播时 `goAsync()` + 2 s 超时读一次状态 |
| `notify/StatusNotificationManager` | 可选静默状态卡片（默认关闭、`IMPORTANCE_LOW`、零前台服务/零定时器），随 App/磁贴/小组件/快捷方式事件刷新 |

`webroot/` 与 `module.prop` 由模块侧维护，本目录不改动它们；WebUI 依赖宿主提供 `window.ksu.exec`。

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

`--status` 不输出 `enable_ipv6_dns`，客户端在一次 `su` 调用里追加读取 `/data/adb/adblockpro/settings.conf` 的该键。

## 安全边界

- 无 `INTERNET` 权限；导出组件仅为 `MainActivity`、`ShortcutActionActivity` 与 `TakeoverTileService`。桌面小组件 Receiver 为 `exported="false"`，只执行 `ACTION_REFRESH`/`WIDGET_TOGGLE_TAKEOVER`/`WIDGET_CLEAR_CACHE`，其 PendingIntent 全部为显式 + `FLAG_IMMUTABLE`。
- `POST_NOTIFICATIONS` 只服务于默认关闭的可选状态卡片；未开启时不会创建通知渠道，也不会发起 Root 读取。
- WebView：`allowFileAccess = false`、`allowContentAccess = false`、仅允许虚拟源，外链一律 `am start` 交给系统处理。
- JS 桥只暴露 `exec`，回调名严格校验后才拼进 `evaluateJavascript`，stdout/stderr 用 `JSONObject.quote` 转义。
