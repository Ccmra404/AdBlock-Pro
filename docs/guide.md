# AdBlock Pro 使用指南

[返回项目主页](../README.md) · [GitHub 下载](https://github.com/Ccmra404/AdBlock-Pro/releases/latest) · [OpenList 下载](https://pan.112589.xyz/本地文件/AdBlock-Pro)

AdBlock Pro 在手机本地运行轻量化自研的 **AdBlockPro DNS** 核心（`abp-dns`），通过模块管理的 DNS 接管、订阅规则和个人黑白名单，过滤广告及部分跟踪域名。核心兼容主流 AdGuard DNS 规则格式，项目提供适配手机与平板的 Root WebUI，让规则、开关、日志和诊断尽量集中在一个界面完成。

> [!IMPORTANT]
> 从 [最新稳定版](https://github.com/Ccmra404/AdBlock-Pro/releases/latest) 下载完整 ARM64 模块 ZIP。GitHub 自动生成的 `Source code` 压缩包不是可安装模块；兼容性与验证范围以对应版本说明为准。

**项目定位：** 优先兼顾国内 Android 应用的日常兼容性、可维护的过滤规则，以及异常情况下的 DNS 可用性。不追求“规则条数越多越好”，也不承诺拦截所有应用广告。

## 主要功能

| 功能 | 说明 |
| --- | --- |
| 本地 DNS 过滤 | 使用轻量化自研 **AdBlockPro DNS**（`abp-dns`）作为过滤核心，不依赖庞大的系统 `hosts` 文件 |
| 规则来源管理 | 一个列表管理内置源、共享规则和 HTTPS 自定义来源；支持启停、移除与重命名 |
| 个人黑白名单 | 将自定义拦截、放行域名与第三方订阅分开管理 |
| 分应用 DNS 接管（TPROXY） | Android 12+ 按真实客户端 UID 精确接管或排除应用；关闭后回退到 UID 排除方式 |
| 信任 Wi-Fi 自动暂停 | 连接指定 Wi-Fi 时自动暂停 DNS 接管，断开后恢复；仅保存 Wi-Fi 名称 |
| 独立伴侣 App | `AdBlock Pro Companion` 提供桌面图标、快捷磁贴与状态小组件，不申请 INTERNET 权限 |
| 应用内脱敏问题反馈 | 在模块内直接提交问题，自动附带脱敏诊断摘要，无需登录 GitHub |
| Root WebUI | 总览、规则管理、名单、运行设置、日志及诊断 |
| 更新与回滚 | 更新前保存规则快照，更新失败时尝试恢复上一套配置 |
| DNS 接管控制 | 可单独关闭 DNS 重定向，不必同时卸载模块 |
| 可选 VPN/TUN 兼容 | 开启后检测到 TUN/WireGuard 接口时自动旁路本模块的 DNS 接管 |
| 故障保护 | 检查 DNS 核心运行及监听状态；异常时尝试解除本模块的 DNS 接管 |
| 域名观察与 AI 分析 | 观察设备 DNS 请求（可选 SNI 观察）；AI 可分析用户选中的域名，结果需人工确认 |

安装包内置 **10007** 和 **秋风 AdGuard 全规则**（广告、隐私与不受欢迎内容）快照，首次安装也会启用共享抓包规则。默认启用的公开订阅仍为这两个；你可以在规则管理中自行导入、停用、移除、重命名或修改订阅链接。移除内置来源只会从当前订阅列表移除，之后仍可重新导入。

规则目录还提供默认不启用的 **GOODBYEADS DNS（含配套放行）**，按需导入后才下载。它与秋风等上游有重叠，不建议为增加条数而全部叠加。配套放行、优先级和更新失败处理见[可选规则与参考项目改进方案](reference-improvements.md)。

规则来源变更后，在「规则管理」执行更新。个人名单编辑、导入或 AI 导入会单独应用，不重新下载订阅，也不重启 DNS。订阅下载和校验失败时会保留上一版有效规则。增加来源可能提高内存占用和误拦截风险，不等于一定提高拦截效果。

### 每日自动更新

启用后，模块按每日周期下载已启用的规则来源；包含共享来源时也会尝试同步公共快照。失败后间隔重试，保留可用规则。关闭开机自启、停止核心或禁用模块时，不会为了更新而自动启动核心。

### 核心异常恢复

DNS 核心意外退出后，守护会先尝试解除本模块的 DNS 重定向；确认清理成功后，再按至少 **30、60、120 秒**的间隔尝试恢复，最多三次。启动仍会检查 UDP/TCP 监听，准备好后才恢复接管；后台维护正在运行或防火墙状态未知时不会强行启动。

主动暂停、禁用或待卸载的模块不会被自动拉起。连续异常达到上限后，运行日志会提示检查原因并手动恢复；手动启动或连续稳定运行五分钟会重置本轮次数。关闭 DNS 接管但保留核心运行时，恢复也保持接管关闭。此功能不会切换网络、修改上游 DNS、打开 IPv6 接管或调整代理应用。

### 域名观察与 AI

应用名称优先从 WebUI 宿主读取。旧版 KsuWebUI 等宿主缺少名称接口时，模块通过本机 Android 框架补充名称，支持搜索“酷安”等中文名称；应用列表只在设备内处理。若系统无法读取名称，仍可用完整包名（如 `com.coolapk.market`）搜索。

域名观察位于「名单」页顶部，记录观察窗口内经过 AdBlockPro DNS 的请求，不限于此前没出现过的域名。结果可搜索域名或筛选已拦截项；筛选不会清除已有选择，复制和导入仍处理全部已选域名。结果可能包含后台应用流量，不能仅凭一次记录认定归属或广告性质。详细流程见[共享规则与短时观察](shared-app-rules.md)；可选接口和发送范围见[AI 域名分析](ai-domain-analysis.md)。

**可选 SNI 观察（实验）**：在「名单 → 域名观察」开始观察前，可勾选「同时嗅探 HTTPS 首包 SNI（实验）」。该功能仅在本次观察期间按需启用，观察结束、页面关闭或点击停止后自动关闭；需要设备内核支持 NFQUEUE，不支持时选项会禁用。观察到的 SNI 域名以 `SNI` 来源写入本次查询记录，并尽量附带真实客户端 UID 作为应用归属参考。它只被动读取 TLS ClientHello 中的 SNI，数据包原样放行，**不解密 HTTPS 内容**，也不等同于完整 HTTPS 流量审计；IPv6 路径为尽力而为，部分内核或网络可能无法观察。

### DNS 上游与策略

在模块的「设置 → DNS 与分流 → DNS 上游设置」中，可管理上游、引导和备用 DNS，测试后保存，或恢复上次配置。高级配置保存在 `/data/adb/adblockpro/abp-dns.json`；修改前请先备份，并避免在核心运行或远程编辑时覆盖复杂配置。[DNS 上游说明](dns-upstreams.md)

同一分组下的「拦截与缓存策略」打开即读取当前配置，切换后立即应用：

- **拦截响应模式**：默认 `0.0.0.0`，也可选 `NXDOMAIN` 或 `REFUSED`。后两者更严格，个别应用可能提示网络错误。
- **乐观缓存（默认开启）**：缓存过期后会先在宽限窗口内返回旧结果（TTL 临时降为 5 秒），再由单个后台任务静默刷新；离线或上游持续失败时不会无限重放过期数据。
- **阻断 DoT（853，默认关闭）**：通过防火墙拒绝 TCP/UDP 853；VPN 运行时自动暂停，避免影响代理的加密 DNS。防火墙规则会先放行 AdBlockPro DNS 核心自身的上游连接，避免模块配置的 DoT 上游被本模块拦截。
- **拦截 DoH Canary（默认关闭）**：对 `use-application-dns.net`、`mask.icloud.com`、`mask-h2.icloud.com` 返回 `NXDOMAIN`，用于抑制部分浏览器 / 系统的加密 DNS 自动升级；可能影响 Firefox DoH、iCloud 私人中继。该选项不能彻底阻断所有加密 DNS，应用内 DoH、IP 直连等仍可能绕过。

### 信任 Wi-Fi 自动暂停

在「设置 → 运行与接管 → 信任 Wi-Fi」中添加当前 Wi-Fi 或手动输入名称。连接匹配的 Wi-Fi 时，模块自动暂停 DNS 接管；断开后按已保存的 DNS 接管偏好恢复。模块只保存 Wi-Fi 名称，不申请定位权限；SSID 通过 root 只读查询，配置写入本机 `settings.conf`。

### 独立伴侣 App

在「设置 → 关于 → 获取独立伴侣 App」中，可一键安装安装包内附带的 `AdBlock-Pro.apk`。伴侣 App 提供原生应用名与图标、快捷磁贴、状态小组件和快捷操作，不申请 INTERNET 权限；它通过 root 与模块 Unix Socket 控制面访问状态。未安装时首页与关于页会显示入口；已安装后入口按设计隐藏。

伴侣 App 的快捷操作包括切换 DNS 接管与清理缓存；状态小组件默认不轮询。若安装失败，可先确认系统允许安装未知来源应用，再重试。

### 应用内脱敏问题反馈

在「设置 → 诊断与反馈 → 问题反馈」中，选择反馈类型、填写问题描述和可选联系方式，并可附带脱敏诊断摘要。提交前可预览将发送的内容；密码、密钥、查询记录、个人名单和 Wi-Fi 名称会被移除。反馈通过维护者提供的转发服务创建 GitHub Issue，无需登录 GitHub。

### 维护公告

顶栏铃铛显示未读公告数量，点击可查看维护公告或版本提示；高优先级公告可能自动弹出。点「我知道了」或「下一条」会在本机记录已读状态（最多保留最近 32 条已读 ID），已读公告不再计入未读数。公告请求失败或设备离线时，模块继续使用上一份有效缓存；损坏的下载会被丢弃，不会覆盖已有缓存。公告通道不会上传设备信息。

## 工作原理

```text
Android 应用 / 系统 DNS 请求
             │
             ▼
   本模块管理的 IPv4 DNS 接管
   （可选分应用 TPROXY）
             │
             ▼
    本地 AdBlockPro DNS（abp-dns）
             │
     ┌───────┴────────┐
     │                │
  订阅过滤规则     个人黑 / 白名单
     │                │
     └───────┬────────┘
             ▼
      放行解析 / 拦截域名
```

AdBlockPro DNS 由模块随包提供，配置保存在 `/data/adb/adblockpro/abp-dns.json`，规则缓存保存在 `dns-cache/` 与 `bin/userfilters/`。WebUI 通过本机 Unix Socket（`run/abp-dns.sock`）读取状态、应用配置和清理缓存；核心同时提供仅限本机的控制接口，但**不再提供旧版浏览器管理后台**，请勿再按旧教程访问本机控制端口。

AdBlock Pro 的默认设计**只接管 IPv4 明文 DNS**，并不尝试强制覆盖 Android 私人 DNS、VPN、应用内 DoH/DoT 或所有 IPv6 查询。这些流量可能绕过模块过滤，属于目前明确的功能边界。

「设置 → 运行与接管 → VPN/TUN 自动兼容」默认开启。模块每 5 秒检查 `/sys/class/net`：看到 `tun*` 或 `wg*` 接口时，会暂停本模块的 DNS 接管规则，AdBlockPro DNS 核心继续运行；接口状态无法读取时也会暂时旁路。VPN 接口连续约 15 秒不可见，且 DNS 核心与 TCP/UDP 监听正常时，模块才按用户保存的 DNS 接管偏好恢复规则。用户手动关闭 DNS 接管后，自动恢复不会覆盖该选择；如需 VPN 活动时仍由模块接管 DNS，可在设置中关闭此兼容选项。

此模式会旁路**整台设备的模块 DNS 接管**，即使 VPN 只代理部分应用也是如此；由 VPN 自己处理的 DNS 仍取决于 VPN 客户端。若已启用模块的 IPv6 DNS 接管或阻断，暂停时相应规则也会移除，恢复时再按原配置重建。它按接口是否存在判断 VPN，不探测接口是否仍有流量；若客户端断开后保留 TUN/WireGuard 接口，模块会继续旁路，直到接口消失或用户关闭兼容开关。关闭兼容开关会立即按 DNS 接管开关恢复规则，即使 VPN 还连接着，因此仅应在确认此行为符合预期时关闭。此开关无法检测所有厂商自定义 VPN；私人 DNS 和应用内 DoH/DoT 仍可能绕过模块。可在设置页和诊断输出中查看兼容开关及暂停状态。

与 FlClash 同时使用时，VPN 和额外的系统 HTTP 代理可能采用不同的解析路径。已验证用法、恢复步骤与未覆盖范围见 [FlClash VPN 共存排查](vpn-compatibility.md)。

域名过滤无法直接删除应用已经渲染出来的广告占位、贴片组件，也无法自动点击「跳过广告」。

## 安装前须知

**必要条件：**

- Android **ARM64** 设备；
- 已正确安装并运行 KernelSU、Magisk 或 APatch，具备模块所需的 root 权限与模块运行环境；
- 管理器提供包含 `flock`、`setuidgid`、`inotifyd` 等命令的完整 BusyBox，以及 IPv4 `iptables`；安装包自带 ARM64 组件与 CA 证书；
- 使用针对该项目制作的**完整安装 ZIP**，而不是 GitHub 自动生成的 Source code ZIP；
- 确保没有另一个启用中的 DNS 过滤模块与本模块争用服务或 DNS 端口。

**为什么不能直接下载仓库 ZIP 安装？**

完整安装包会在设备上生成首份 `abp-dns.json` 与私有凭据，并准备规则缓存和运行环境。直接压缩仓库不会包括打包时编译的初始化工具，因此不可直接安装。覆盖升级会保留现有 `abp-dns.json`、账号、个人名单和订阅偏好，不会被安装包覆盖。

安装时通过对应 Root 管理器选择完整模块 ZIP，完成后按要求重启。KernelSU 与 APatch 可以从管理器打开模块 WebUI；Magisk 用户需使用兼容 `ksu.exec` 的 WebUI 宿主。本项目尚未针对所有机型与 Android 版本完成兼容性测试；先保留可恢复的旧版本或备份更稳妥。

### 管理器与工具兼容

模块统一寻找 KernelSU 的 `/data/adb/ksu/bin/busybox`、Magisk 的 `/data/adb/magisk/busybox` 或 APatch 的 `/data/adb/ap/bin/busybox`。安装时记录 Root 类型，普通 WebUI shell 没有管理器变量时也能选择相同的工具，避免迁移 Root 方案后误用残留目录。诊断输出包含 `diag_root_family` 与 `diag_busybox`。

模块优先使用安装包自带的 ARM64 组件与 CA 证书。安装前会检查完整 BusyBox 与 IPv4 `iptables`；缺少依赖时会停止安装。本模块不修改系统文件，DNS 模式不需要额外挂载元模块。

APatch 的 WebUI 按 [官方 FAQ](https://apatch.dev/faq.html#webui-of-apm-kpm) 兼容 KernelSU 接口。Magisk 本体不提供相同的内置 WebUI 入口，可以使用 [WebUI X](https://github.com/MMRLApp/WebUI-X-Portable) 等兼容宿主，授予所需 Root 权限后打开模块。普通浏览器无法执行模块的 Root 管理命令。

模块管理器中的**操作**按钮会切换 DNS 核心启停，并非打开 WebUI 的按钮。KernelSU 衍生版只按标准模块和 WebUI 接口进行适配，不按项目名称保证所有版本均可用。

## 开机启动与网络就绪

模块开机自启时采用**有限等待、离线可用**的策略：

1. 等待 Android 报告启动完成（兼容未提供开机动画状态的 ROM，等待设有上限）。
2. 再缓冲 **8 秒**，降低系统服务密集初始化期间的启动冲突。
3. 检查 IPv4 或 IPv6 默认路由，最多等 **20 秒**。此操作**不请求公网地址，也不做 DNS 解析**；有路由不代表一定可以访问互联网。
4. 如果没有网络或检查超时，仍会尝试启动本地 AdBlockPro DNS；只有 UDP/TCP DNS 监听准备好后才启用重定向。离线开机不会一直卡住。

高级用户可在运行设置文件 `/data/adb/adblockpro/settings.conf` 中调整：

```ini
boot_start_delay=8
boot_network_wait=20
```

数字单位为秒；设置成 `0` 可以关闭相应等待，分别最多允许 60 秒和 90 秒。修改后重启手机才会应用到开机启动流程；WebUI 里的手动启动操作不会额外等待这些时间。

## WebUI 使用指南

1. **总览**：查看 DNS 核心、接管状态、规则条目、查询统计与快捷操作。
2. **规则管理**：分为「模块规则源目录」和「当前订阅」。目录管理模块可下载、校验的来源；加入或修改来源后执行「立即检查并更新」才会应用。移出目录不会删除已注册的订阅。
3. **名单**：添加、删除或导入放行与拦截域名；域名观察与社区共享规则入口位于此页。模块会单独应用个人名单，不下载其他订阅，也不重启 DNS。
4. **设置**：控制 DNS 接管、分应用接管（TPROXY）、信任 Wi-Fi、开机自启、每日自动更新、DNS 上游与拦截 / 缓存策略，配置 VPN/TUN 兼容、AI 接口、伴侣 App、问题反馈、配置备份与恢复。
5. **运行日志**：查看、搜索、复制或导出操作记录和诊断信息。

「当前订阅」直接展示 AdBlockPro DNS 正在使用的拦截与放行订阅。模块 WebUI 与核心读取、修改同一份订阅状态；在任一侧启停、改名或移除后，另一侧会看到相同结果。若只想移除模块下载来源记录、继续保留现有订阅，请在目录中移出来源；若要停止过滤或卸载订阅，请在「当前订阅」中停用或移除。

> [!NOTE]
> v0.15.1 起不再提供旧版 AdGuard Home 浏览器后台。DNS 上游、拦截策略与高级配置请在模块 WebUI 中管理；手动编辑 `abp-dns.json` 前先导出备份，并避免在核心运行时覆盖复杂配置。

### 导出与恢复默认设置

个人名单、观察结果和操作日志等导出文件统一保存到 `Download/AdBlock Pro`。

「设置 → 备份与恢复」可手动导出完整配置到 `Download/AdBlock Pro`。备份包含 `abp-dns.json`、账号、AI 密钥、个人名单及离线规则，请妥善保管。DNS 查询历史、域名观察记录和登录会话留在本机。

「设置 → 恢复默认设置」会清除自定义订阅、个人名单、AI 配置、账号设置和历史，恢复当前安装包的默认状态。需要保留配置时，请先手动导出完整备份。

### 常用排查命令

以下命令需要在有 root 权限的终端中执行：

```sh
# 查询服务、过滤和 DNS 接管状态
su -c 'sh /data/adb/modules/bindhosts_personal/bindhosts.sh --status'

# 运行模块诊断
su -c 'sh /data/adb/modules/bindhosts_personal/bindhosts.sh --diagnose'

# 网络异常时，尝试撤销本模块的 DNS 接管
su -c 'sh /data/adb/modules/bindhosts_personal/bindhosts.sh --takeover off'
```

> [!WARNING]
> 环境诊断会分别报告 IPv6 配置、实际跳转、表是否可读取，以及私人 DNS、全局 HTTP 代理和系统当前 VPN 网络记录。查询失败保留未知状态；详细含义及边界见[网络诊断说明](network-diagnostics.md)。

> 修改 DNS 重定向、防火墙规则或 AdBlockPro DNS 服务，可能暂时影响全机域名解析。遇到断网应优先撤销 DNS 接管，不要在网络异常时反复强制重启。私人 DNS、VPN、双栈/IPv6 网络等场景需要单独排查。

## 项目结构

```text
AdBlock-Pro/
├── module.prop            # KernelSU 模块元信息
├── customize.sh           # 安装、迁移与首次配置
├── service.sh             # 开机启动和故障监控
├── bindhosts.sh           # DNS 操作、规则更新、回滚与诊断
├── webui-config.sh        # 来源和个人配置管理
├── webui-job.sh           # WebUI 后台任务与日志接口
├── webroot/               # WebUI HTML / CSS / JavaScript
├── core/abp-dns/          # AdBlockPro DNS 自研核心源码
├── bin/
│   ├── abp-dns            # ARM64 过滤核心
│   └── userfilters/       # 随包规则快照与个人名单渲染
├── app/                   # 独立伴侣 App（Android）
├── scripts/               # 生命周期、防火墙、诊断与备份脚本
├── tests/                 # WebUI、任务、核心与防火墙测试
└── .github/workflows/     # GitHub Actions 自动检查与构建
```

运行时的个人设置保存在 `/data/adb/adblockpro/state/`，DNS 核心配置保存在 `/data/adb/adblockpro/abp-dns.json`，规则缓存位于 `dns-cache/` 与 `bin/userfilters/`，控制面套接字位于 `run/abp-dns.sock`。新版启用后的重启过程中会尝试将旧目录 `/data/adb/bindhosts_personal/` 原子迁入新位置；迁移成功后，旧路径保留为指向新目录的兼容符号链接，实际数据只有一份。如果设备不支持迁移所需的原子操作，模块会保留旧目录布局并继续运行，不代表所有设备都已迁移。公开源码不预置设备个人黑白名单；安装后可通过 WebUI 添加和管理自己的域名。

## 从旧版 AdGuard Home 核心升级或回退

v0.15.1 首次启动 `abp-dns` 时，如果检测到旧版 `/data/adb/adblockpro/bin/AdGuardHome.yaml`，会自动创建首份 `abp-dns.json` 并迁移以下受支持内容：

- 上游 DNS、引导 DNS、备用 DNS 与上游查询模式；
- 拦截订阅（`filters`）与放行订阅（`whitelist_filters`），包括启用状态、名称、URL 与规则缓存；
- 个人 `user_rules` 与过滤启用状态。

原 `AdGuardHome.yaml` 会保留在磁盘，不会被删除；不支持的字段（如 `rewrites`、旧 `blocking_mode`）会安全跳过，并在迁移输出与 `migration-status.json` 中记录提示。迁移不会覆盖已存在的 `abp-dns.json`。

**升级建议**：升级前在「设置 → 备份与恢复」导出完整备份，并保留可用的旧版安装包。覆盖安装最新版并重启后，检查总览的 DNS 状态、规则条目、个人名单与上游设置是否符合预期；如果覆盖升级后未重启且总览提示「需重启手机以恢复接管」，请直接重启完成新版守护进程切换。

**降级说明**：v0.15.1 及以后版本与旧版本使用不同的核心配置。**不建议在无备份的情况下直接降级**；旧版本无法读取 `abp-dns.json`，需要可用的旧版 `AdGuardHome.yaml` 或升级前备份。若要回到 v0.15.0 或更早版本，请先关闭 DNS 接管、停止核心、导出当前配置，再安装对应旧版 ZIP 并按旧版说明恢复；配置和账号文件包含敏感信息，请勿公开。找不到兼容备份时，请保留当前版本并先排查问题。

## 版本与验证

版本号、更新日志和下载文件以 [最新稳定版](https://github.com/Ccmra404/AdBlock-Pro/releases/latest) 为准。自动化检查和设备验证范围以该版本的 Release 说明为准；CI 通过不代表所有 Root 管理器和设备都已实测。

## 常见问题

**为什么开了过滤还是会看到广告？**

DNS 只能依据域名决策。与正常内容共用域名的广告、应用内 DoH/DoT、私人 DNS 或 VPN 流量，可能无法由本模块处理。先通过诊断确认 DNS 是否被模块接管，再谨慎调整规则。

**为什么更换规则来源后效果没变化？**

来源选择只保存设置，必须再执行一次「规则更新」。个人名单则会单独应用。如果规则更新失败，应查看运行日志，而不是假定新来源已经生效。

**是否需要装很多广告源？**

不需要。建议从安装包默认来源开始，遇到明确漏拦截后再单独导入来源。来源重叠、规则过多或误拦截，可能带来额外的内存和维护成本。

**它与旧版 AdGuard Home 核心有什么区别？**

AdBlockPro DNS 是随本项目发布的轻量化自研核心，兼容主流 AdGuard DNS 规则格式，但不是 AdGuard Home。v0.15.1 起模块不再随包运行 AdGuard Home 二进制；旧版配置会在首次升级时按受支持字段迁移。AdBlock Pro 仍负责 Android Root 模块环境的规则管理、个人名单、故障保护、WebUI 工作流和模块级维护。

**伴侣 App 需要联网吗？**

不需要。`AdBlock Pro Companion` 不申请 INTERNET 权限，只通过 root 与 Unix Socket 访问模块控制面；桌面小组件默认不轮询。首次打开带独立 18 秒 Root 授权预检；如果在管理器刚授予 Root 权限后仍提示无权限（尤其启用了 Zygisk Next 等隐藏模块时），请先强行停止伴侣 App 再重新打开。

**应用内反馈会上传完整日志吗？**

不会。只发送你填写的内容与脱敏诊断摘要；提交前可预览，密码、密钥、查询记录、个人名单和 Wi-Fi 名称会被移除。

## 上游项目与声明

- [AdGuard Home](https://github.com/AdguardTeam/AdGuardHome)：旧版核心与 AdGuard DNS 规则格式参考；v0.15.1 起不再随包运行。
- [10007](https://github.com/lingeringsound/10007_auto)：默认基础规则。
- [AWAvenue Ads Rule](https://github.com/TG-Twilight/AWAvenue-Ads-Rule)：内置 AdGuard 全规则来源，使用[广告、隐私、不受欢迎内容均拦截的订阅选项](https://awavenue.top/Sub.html?tool=adguard&privacy=block&unwelcome=block)。相关许可证副本见 [GPL-3.0 许可证副本](../licenses/AWAvenue-GPL-3.0.txt)。
- [KernelSU](https://github.com/tiann/KernelSU)：Android Root 与模块平台。

第三方二进制、规则和其他组件分别受其上游许可证及使用条款约束；请勿默认仓库所有内容都具有相同的再分发授权。

**隐私提醒：** 本机个人名单、账号、AI 密钥和查询记录不属于公共共享规则。反馈问题前检查日志内容，不要公开设备配置和认证文件。
