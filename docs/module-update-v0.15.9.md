# AdBlock Pro v0.15.9

- **`abp-dns` 引擎、测速与防绕过升级**：新增 `warm-cache.bin` 热缓存持久化（`start-redirect` 重启无损继承）、DoH HTTP/2 客户端轮换健康探测、黑洞备用节点预算预留、`fastest_addr` 多 IP TCP-443 测速择优与 DNS Rebind 防护；规则引擎支持 AdGuard `$badfilter` / `$dnsrewrite` 与微修补层 v2（`@allow` / `@badfilter`，严格保持个人规则最高优先级）；新增可选零 MitM NFQUEUE（5595）QUIC + TLS SNI 拦截（默认关闭，仅接管非加密 DNS 后按需手动启用）。
- **伴侣 App 同步升级至 `v0.2.5` & WebUI 全量打磨**：刷完模块重启后，请在首页或「设置 → 关于」一键覆盖升级（新增问题反馈 `FB-*` 回执与「我的记录」双向回复跟踪、WebUI 限时观察多选「批量放行」、个人名单按来源应用过滤、5 个以上重叠加黑订阅提醒、重试风暴阈值调优与「暂不提醒」、以及 App Material 3 / 澎湃 Miuix 双风格与平板双栏布局全面打磨）。
- **刷入注意**：原订阅、个人名单与偏好自动保留；若报错 `curl is required` 说明下载到了旧版搬运包，请走官方渠道获取最新版。升级前建议先导出备份，不建议无备份直接降级回 `v0.15.0` 及更早版本。

[完整更新日志](https://github.com/Ccmra404/AdBlock-Pro/releases/tag/v0.15.9)
