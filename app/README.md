# AdBlock Pro 配套 App（MVP）

独立于 Magisk/KernelSU 模块的本地控制端，Kotlin + Jetpack Compose（Material 3）。

- `applicationId`：`com.ccmra.adblockpro`，`minSdk 26` / `targetSdk 35` / `compileSdk 35`。
- 只通过 `su` + 模块 Unix socket（`/data/adb/adblockpro/run/abp-dns.sock`）读写状态，申请不到 Root 或模块未安装时返回结构化状态，不崩溃。
- 组件只有两个：`MainActivity`（LAUNCHER，不处理外部 Intent）与 `TakeoverTileService`（受 `BIND_QUICK_SETTINGS_TILE` 保护的快捷设置磁贴）。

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
