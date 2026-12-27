# AdBlock Pro v0.15.8

- 防火墙全模式（`outer-sync` / `redirect` / `tproxy` / `off` / `ipv6-*`）切换升级为原子 `iptables-save/restore` 快路径（提速 10–23 倍、零丢包断档），新增 IPv4 接管漂移自动自愈与并行 `vpn-probe` 加速；`abp-dns` 落地并发引导 + Happy Eyeballs、RFC 8484 DoH 零拷贝与僵死自愈、DoT 响应 ID 校验、`sockdiag` netlink 池化与锁外缓存拷贝、重试风暴自适应 10 秒退避、以及包名绑定分应用规则自动重绑。
- **伴侣 App 同步升级至 `v0.2.4`**：刷完模块重启后，请在首页或「设置 → 关于」一键覆盖升级（新增国内 26 类 / 75 精确后缀广告与统计 SDK 识别、分应用专属规则直建、首页重试风暴一键放行、服务端 `?search=` 查询搜索、单应用域名检查，并修复冷启动放行覆盖旧规则等 6 项问题）。
- **刷入注意**：原订阅、个人名单与偏好自动保留；若报错 `curl is required` 说明下载到了旧版搬运包，请走官方渠道获取最新版。升级前建议先导出备份，不建议无备份直接降级回 `v0.15.0` 及更早版本。

[完整更新日志](https://github.com/Ccmra404/AdBlock-Pro/releases/tag/v0.15.8)
