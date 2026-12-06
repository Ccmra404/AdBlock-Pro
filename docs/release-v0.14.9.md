# AdBlock Pro v0.14.9

## 更新内容

- 全新 Material 3 风格五页 WebUI（总览、规则管理、名单、设置、运行日志），支持浅色、深色与跟随系统主题及多款主题色，适配移动端底部手势安全区。
- 优化状态刷新与交互体验：总览精简为 DNS 查询统计与核心内存双列卡片；30 秒定时刷新保留顶部连接状态圆点、规则订阅展开菜单与改名草稿；优化运行日志按日期分组与个人名单列表排版。
- 新增「设置 → 关于」分组：提供项目主页跳转（拉起失败自动复制链接）、轻量 GitHub Star 引导，以及基于官方 `update.json` 的按需版本检查与 GitHub Releases 手动下载引导（不自动下载或安装）。
- 优化 NetProxy 兼容策略：在无活动 `tun*`/`wg*` 接口时，已验证的 `NetProxy eBPF + Direct` 模式可与模块 DNS 接管同时生效；`TUN` 及非 `Direct` 的 `eBPF` 模式（如 `Rule`/`Proxy`）仍保守自动旁路并在切回 `Direct` 后自动恢复。
- 补充 KernelSU 官方模块目录清单（`module.yaml` 与英文目录说明），正式 Release 仅包含正式 ARM64 模块包、SHA256 校验文件与正式更新元数据，暂缓 Debug 自动发布；统一模块作者标识为 `Ccmra404`。

## 升级与回退

通过 Root 管理器覆盖安装并重启，保留现有配置、个人黑白名单与订阅偏好。若需从 AdGuard Home 1.0 回退到 v0.14.7 或更早版本，请先按[使用指南](https://github.com/Ccmra404/AdBlock-Pro/blob/v0.14.9/docs/guide.md#从-adguard-home-10-回退)恢复旧版 DNS 配置。
