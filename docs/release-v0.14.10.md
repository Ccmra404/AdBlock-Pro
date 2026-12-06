## AdBlock Pro v0.14.10

### 核心变更
- **模块 ID 正式统一为 `adblock_pro`**：同步更新 `module.prop`、`module.yaml`、WebUI 与运行时脚本的模块目录路径至 `/data/adb/modules/adblock_pro`，使模块标识与项目名称完全一致并满足 KernelSU 官方模块库收录要求。
- **旧版平滑迁移保护**：
  - 安装脚本检测已启用的旧版 `bindhosts_personal` 模块，避免新旧两份模块同时拉起服务冲突；
  - 既有 `/data/adb/adblockpro/settings.conf` 与旧版配置备份中的 `MOD_PATH` 会自动更新到 `/data/adb/modules/adblock_pro`，个人黑白名单、订阅配置与 AI 密钥等用户数据完整保留。

### 旧版（`bindhosts_personal`）升级提示
1. 先在 Root 管理器中**禁用**旧版模块（**不要**直接点击卸载，以免触发旧版清理脚本删除个人配置与规则）；
2. 刷入 `AdBlock-Pro-v0.14.10-arm64.zip` 并重启生效；
3. 确认新版 `adblock_pro` 正常运行后，即可保持旧版禁用状态或手工移除 `/data/adb/modules/bindhosts_personal`。

### 安装产物
- `AdBlock-Pro-v0.14.10-arm64.zip`：正式 ARM64 Root 模块安装包（KernelSU / Magisk / APatch）
- `AdBlock-Pro-v0.14.10-arm64.zip.sha256`：安装包 SHA256 校验文件
