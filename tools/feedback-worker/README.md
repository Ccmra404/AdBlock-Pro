# AdBlock Pro 反馈中继 Worker（零成本）

接收 `bin/curl` 以 `abp-feedback/1` 协议提交的**已脱敏** JSON，转成 Issue 写入私有仓库
`Ccmra404/AdBlock-Pro-Feedback`。客户端只会拿到回执号 `FB-YYYYMMDD-NNNN`，永远看不到私有仓库地址。

- 运行时：Cloudflare Workers（免费额度足够），零依赖。
- 入口：仅 `POST /submit`；`/` 与 `/health` 返回健康信息；其余路径 `404`。
- 校验：`Content-Type: application/json` + `X-ABP-Client: abp-feedback/1`；请求体上限 **64 KB**（超出直接 `413`，不解析 JSON）。
- 字段：`category`（`ad_leak` / `false_positive` / `network_conflict` / `other`）、`description`（trim 后 6..2000）、可选 `contact`（0..120）、可选 `diag_summary`（0..49152）。
- 二次脱敏：`Authorization: Basic/Bearer …`、`admin:<16+ hex>`、`sk-…`、`AIza…`、`ghp_…`、`github_pat_…` 统一替换为 `[REDACTED]`。
- 防滥用：每日全局熔断 `DAILY_LIMIT`（默认 80，超出 `429`）；同一 `IP + sha256(category + description前200字)` 10 分钟内幂等去重，重复请求直接返回原回执，不再新建 Issue。

## 部署步骤

1. **建私有仓库**：在 GitHub 新建 **private** 仓库 `Ccmra404/AdBlock-Pro-Feedback`，并在 `Issues` 里建一个 `feedback` 标签（可选，缺失时 GitHub 会自动忽略标签）。
2. **建 Fine-grained PAT**：Settings → Developer settings → Fine-grained tokens：
   - Repository access：仅选择 `AdBlock-Pro-Feedback`。
   - Permissions：**Issues → Read and write**（其余全部 No access）。
   - 复制 token，**不要**写进任何文件。
3. **写入密钥**（在 `tools/feedback-worker/` 下执行）：
   ```bash
   npm i -g wrangler            # 或 npx wrangler
   wrangler login
   wrangler secret put GITHUB_TOKEN   # 粘贴上一步的 PAT
   ```
4. **部署**：
   ```bash
   wrangler deploy
   ```
   `wrangler.toml` 已声明 `GITHUB_REPO` 与 `DAILY_LIMIT`；如需跨 isolate 的持久去重/计数，按注释创建 `FEEDBACK_KV` 并绑定。
5. **自定义域名**：`wrangler.toml` 末尾的 `routes` 注释里给出 `feedback.adblockpro.ccmra.top/*`。
   先为 `feedback.adblockpro` 添加 **代理（橙色云）** DNS 记录，再启用路由并重新部署。

## Cloudflare WAF 限流

在 Cloudflare 面板 → Security → WAF → **Rate limiting rules** 新增：

- 匹配：`http.request.uri.path eq "/submit"`（或 host 为 `feedback.adblockpro.ccmra.top`）
- 阈值：**3 requests / 10 minutes**，按 IP 计数
- 动作：Block（或 Managed Challenge）

Worker 内部还有每日总量熔断与 10 分钟幂等去重，二者叠加可挡住大部分刷量。

## 本地验证（WSL Debian）

```bash
node --check tools/feedback-worker/worker.js
node --test tests/feedback-worker.test.mjs
```

## 安全提示

- 仓库必须是 **private**，否则反馈中的描述会公开。
- PAT 只授予 Issues 读写；泄露时立即在 GitHub 撤销并 `wrangler secret put GITHUB_TOKEN` 轮换。
- 回执中不包含 Issue 编号或私有仓库 URL。
