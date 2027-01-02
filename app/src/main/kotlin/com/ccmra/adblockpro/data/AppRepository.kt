package com.ccmra.adblockpro.data

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.util.Base64
import com.ccmra.adblockpro.web.RootShell
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Unified data repository for all five native tabs, 1:1 aligned with the
 * module's audited CLI scripts and loopback API.
 */
class AppRepository(
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val moduleClient: RootModuleClient = RootModuleClient(io = io),
    private val appControl: AppControlClient = AppControlClient.shared,
    private val httpFetcher: NativeHttpFetcher = NativeHttpFetcher.shared,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {

    private val catalogCacheLock = Any()
    private var cachedCatalog: RuleCatalog? = null
    private var cachedCatalogAtMs: Long = 0L

    private val moduleVersionLock = Any()
    private var cachedModuleVersion: Pair<String, Int>? = null

    private val noticeCacheLock = Any()
    private var cachedNoticeEnabled: Boolean? = null
    private var cachedNoticeDismissed: Set<String> = emptySet()
    private var cachedNoticeFeedJson: String? = null
    private var cachedNoticeFeedAtMs: Long = 0L

    internal fun seedNoticeState(enabled: Boolean, dismissedIds: Set<String>, moduleVersionCode: Int? = null) {
        synchronized(noticeCacheLock) {
            cachedNoticeEnabled = enabled
            cachedNoticeDismissed = dismissedIds
        }
        if (moduleVersionCode != null && moduleVersionCode > 0) {
            synchronized(moduleVersionLock) { cachedModuleVersion = "seeded" to moduleVersionCode }
        }
    }

    suspend fun loadSnapshot(): Snapshot = withContext(io) {
        val moduleResult = Shell.run(EXTENDED_MODULE_STATUS_CMD, 4_500L)
        if (moduleResult.ok) {
            parseModulePropVersion(moduleResult.stdout)?.let { versionPair ->
                synchronized(moduleVersionLock) { cachedModuleVersion = versionPair }
            }
        }
        val module = moduleResult.stdout.takeIf { moduleResult.ok }?.let(ModuleStatusParser::parse)
        if (module != null) {
            synchronized(noticeCacheLock) {
                cachedNoticeEnabled = module.noticeEnabled
                cachedNoticeDismissed = module.noticeDismissedIds
            }
        }

        val loopbackResp = appControl.request("GET", "/api/v1/status")
        val loopbackOk = loopbackResp.ok
        val core = if (loopbackOk) {
            CoreStatusParser.parse(loopbackResp.body)
        } else {
            val fallback = Shell.run(CORE_STATUS_FALLBACK_CMD, 3_000L)
            fallback.stdout.takeIf { fallback.ok }?.let(CoreStatusParser::parse)
        }

        val err = when {
            module == null && core == null -> AppDataParsers.friendlyError(
                moduleResult.error.ifBlank { loopbackResp.error },
            )
            else -> null
        }
        Snapshot(
            core = core,
            module = module,
            error = err,
            loopbackConnected = loopbackOk,
        )
    }

    suspend fun loadTopDomains(): TopDomainsSnapshot? = withContext(io) {
        val resp = appControl.request("GET", "/api/v1/stats")
        if (resp.ok && resp.body.trimStart().startsWith("{")) {
            return@withContext AppDataParsers.parseTopDomains(resp.body)
        }
        if (resp.transportUnavailable) {
            val fallback = Shell.run("$CURL $CURL_ARGS http://localhost/control/stats", 3_000L, maxOutput = 65_536)
            if (fallback.ok && fallback.stdout.trimStart().startsWith("{")) {
                return@withContext AppDataParsers.parseTopDomains(fallback.stdout)
            }
        }
        null
    }

    /** Zero-su read of per-app UID-scoped DNS rules (`GET /api/v1/filtering/app_rules`), with UDS fallback. Returns null on transport failure. */
    suspend fun loadAppRulesOrNull(): Map<Int, List<String>>? = withContext(io) {
        val resp = appControl.request("GET", "/api/v1/filtering/app_rules")
        if (resp.ok && resp.body.trimStart().startsWith("{")) {
            return@withContext AppScopedRules.parseAppRulesResponse(resp.body)
        }
        if (resp.transportUnavailable) {
            val fallback = Shell.run("$CURL $CURL_ARGS $API/filtering/app_rules", 3_000L, maxOutput = 65_536)
            if (fallback.ok && fallback.stdout.trimStart().startsWith("{")) {
                return@withContext AppScopedRules.parseAppRulesResponse(fallback.stdout)
            }
        }
        null
    }

    /** Zero-su read of per-app UID-scoped DNS rules (`GET /api/v1/filtering/app_rules`), with UDS fallback. */
    suspend fun loadAppRules(): Map<Int, List<String>> = loadAppRulesOrNull().orEmpty()

    /**
     * Updates one per-app UID-scoped DNS override via loopback `POST /api/v1/filtering/set_app_rules`
     * (zero `su`, with UDS fallback when loopback session is unavailable).
     * Always performs a fresh read-modify-write so a cold-start or stale UI map can never wipe
     * previously saved rules for the same UID.
     * `allow = true` -> per-app allow, `allow = false` -> per-app block, `allow = null` -> remove.
     */
    suspend fun setAppScopedDomainRule(
        uid: Int,
        appLabel: String,
        domain: String,
        allow: Boolean?,
        currentRules: Map<Int, List<String>>,
        packageBinding: String? = null,
    ): Pair<ActionResult, Map<Int, List<String>>?> = withContext(io) {
        val normalized = AppDataParsers.normalizeDomain(domain)
        if (uid <= 0 || normalized.isEmpty()) {
            return@withContext ActionResult(false, "应用 UID 或域名无效") to null
        }
        if (allow != null && !AppDataParsers.isValidDomain(normalized)) {
            return@withContext ActionResult(false, "域名格式无效，请输入完整域名（例如 api.example.com）") to null
        }
        val latestRules = loadAppRulesOrNull()
            ?: return@withContext ActionResult(false, "无法读取当前分应用规则，为防覆盖已取消保存") to null
        val existing = latestRules[uid].orEmpty()
        val nextForUid = when (allow) {
            null -> AppScopedRules.removeDomainRule(existing, normalized)
            else -> AppScopedRules.upsertDomainRule(existing, normalized, allow)
        }
        val payload = AppScopedRules.buildSetPayload(uid, nextForUid, packageBinding)
        val resp = appControl.request("POST", "/api/v1/filtering/set_app_rules", payload)
        val ok = if (resp.ok) {
            true
        } else if (resp.transportUnavailable) {
            val fallback = Shell.run(
                "$CURL $CURL_ARGS -X POST -H 'Content-Type: application/json' -d ${RootShell.quote(payload)} $API/filtering/set_app_rules",
                4_000L,
            )
            fallback.ok
        } else {
            false
        }
        if (!ok) {
            val detail = resp.error.ifBlank { "更新分应用规则失败（HTTP ${resp.statusCode}）" }
            return@withContext ActionResult(false, AppDataParsers.friendlyError(detail)) to null
        }
        val updated = LinkedHashMap<Int, List<String>>(latestRules)
        if (nextForUid.isEmpty()) {
            updated.remove(uid)
        } else {
            updated[uid] = nextForUid
        }
        val targetLabel = appLabel.ifBlank { "UID $uid" }
        val msg = when (allow) {
            true -> "已仅对「$targetLabel」放行 $normalized"
            false -> "已仅对「$targetLabel」拦截 $normalized"
            null -> "已撤销「$targetLabel」对 $normalized 的专属规则"
        }
        ActionResult(true, msg) to updated
    }

    /** Zero-su read of live 4-hop connectivity self-check (`POST /api/v1/self-check`), with UDS fallback. */
    suspend fun runSelfCheck(): Pair<SelfCheckResult?, String?> = withContext(io) {
        val resp = appControl.request(
            method = "POST",
            path = "/api/v1/self-check",
            body = "{}",
            readTimeoutOverrideMs = 10_000,
        )
        if (resp.ok) {
            val parsed = AppDataParsers.parseSelfCheckResult(resp.body)
            if (parsed != null) return@withContext parsed to null
            return@withContext null to "自检返回格式无效"
        }
        if (resp.transportUnavailable) {
            val fallback = Shell.run(
                "$CURL $CURL_ARGS --max-time 10 -X POST -H 'Content-Type: application/json' -d '{}' $API/self-check",
                12_000L,
                maxOutput = 32_768,
            )
            if (fallback.ok) {
                val parsed = AppDataParsers.parseSelfCheckResult(fallback.stdout)
                if (parsed != null) return@withContext parsed to null
                return@withContext null to "自检返回格式无效"
            }
            return@withContext null to AppDataParsers.friendlyError(fallback.error.ifBlank { "链路自检失败" })
        }
        val detail = resp.error.ifBlank { "链路自检失败（HTTP ${resp.statusCode}）" }
        null to AppDataParsers.friendlyError(detail)
    }

    /** Resolves whether the module snapshot bundles a newer companion APK without spawning `su`. */
    fun resolveBundledCompanionUpdate(context: Context, module: ModuleStatus?): BundledCompanionUpdate? {
        if (module == null) return null
        val installedCode = try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode
            else @Suppress("DEPRECATION") info.versionCode.toLong()
        } catch (_: Exception) {
            return null
        }
        if (installedCode <= 0L) return null
        return BundledCompanionUpdate(
            installedVersionCode = installedCode,
            bundledVersionCode = module.bundledCompanionVersion,
            scriptPath = module.bundledCompanionScript,
        )
    }

    /** Launches detached self-upgrade via the module's audited `install-companion.sh --detach`. */
    suspend fun installBundledCompanion(scriptPath: String): ActionResult = withContext(io) {
        if (scriptPath !in ModuleStatusParser.ALLOWED_COMPANION_SCRIPTS) {
            return@withContext ActionResult(false, "伴侣安装脚本路径无效")
        }
        val res = Shell.run("sh $scriptPath --detach", 8_000L)
        if (!res.ok) {
            return@withContext ActionResult(false, AppDataParsers.friendlyError(res.error.ifBlank { "启动伴侣更新失败" }))
        }
        val lastLine = res.stdout.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }.orEmpty()
        val ok = Regex("\"ok\"\\s*:\\s*true").containsMatchIn(lastLine)
        val msg = Regex("\"message\"\\s*:\\s*\"([^\"]+)\"").find(lastLine)?.groupValues?.get(1).orEmpty()
        if (ok) {
            ActionResult(true, msg.ifBlank { "正在后台更新伴侣 App，更新期间应用会自动关闭，几秒后重新打开即可" })
        } else {
            ActionResult(false, msg.ifBlank { "安装脚本返回异常，请手动安装" })
        }
    }

    suspend fun loadQueryLogEnabled(): Boolean? = withContext(io) {
        val loopback = appControl.request("GET", "/api/v1/status")
        if (loopback.ok) {
            CoreStatusParser.parse(loopback.body)?.queryLogEnabled?.let { return@withContext it }
        }
        val loopbackCfg = appControl.request("GET", "/api/v1/querylog_config")
        if (loopbackCfg.ok) {
            Regex("\"enabled\"\\s*:\\s*(true|false)").find(loopbackCfg.body)?.groupValues?.get(1)?.toBoolean()
                ?.let { return@withContext it }
        }
        val res = Shell.run("$CURL $CURL_ARGS http://localhost/control/querylog_config", 2_500L)
        if (!res.ok) return@withContext null
        Regex("\"enabled\"\\s*:\\s*(true|false)").find(res.stdout)?.groupValues?.get(1)?.toBoolean()
    }

    suspend fun setQueryLogEnabled(enabled: Boolean): ActionResult = withContext(io) {
        val body = """{"enabled":$enabled}"""
        val loopback = appControl.request("POST", "/api/v1/querylog_config", body)
        if (loopback.ok) {
            return@withContext ActionResult(true, if (enabled) "内存实时查询记录已开启" else "内存实时查询记录已暂停")
        }
        if (!loopback.transportUnavailable && loopback.statusCode != 404) {
            return@withContext ActionResult(false, AppDataParsers.friendlyError(loopback.error))
        }
        val res = Shell.run(
            "$CURL $CURL_ARGS -X POST -H 'Content-Type: application/json' -d '$body' http://localhost/control/querylog_config",
            3_000L,
        )
        if (res.ok) {
            ActionResult(true, if (enabled) "内存实时查询记录已开启" else "内存实时查询记录已暂停")
        } else {
            ActionResult(false, AppDataParsers.friendlyError(res.error))
        }
    }

    suspend fun clearQueryLog(): ActionResult = withContext(io) {
        val loopback = appControl.request("POST", "/api/v1/querylog/clear", "{}")
        if (loopback.ok) {
            return@withContext ActionResult(true, "已清空内存查询记录")
        }
        if (!loopback.transportUnavailable && loopback.statusCode != 404) {
            return@withContext ActionResult(false, AppDataParsers.friendlyError(loopback.error))
        }
        val res = Shell.run(
            "$CURL $CURL_ARGS -X POST http://localhost/control/querylog_clear",
            3_000L,
        )
        if (res.ok) {
            ActionResult(true, "已清空内存查询记录")
        } else {
            ActionResult(false, AppDataParsers.friendlyError(res.error))
        }
    }

    suspend fun loadQueryLog(
        uid: Int? = null,
        limit: Int = 200,
        verdict: String? = null,
        search: String? = null,
    ): QueryLogResult = withContext(io) {
        val res = appControl.fetchQueryLog(uid = uid, limit = limit, verdict = verdict, search = search)
        if (res.ok) return@withContext res
        if (res.transportUnavailable) {
            val safeVerdict = normalizeQueryLogVerdict(verdict)
            val safeSearch = normalizeQueryLogSearch(search)
            val baseQuery = buildString {
                if (uid != null) append("uid=").append(uid).append('&')
                append("limit=").append(limit)
                if (safeSearch != null) append("&search=").append(safeSearch)
            }
            val query = if (safeVerdict != null) "$baseQuery&verdict=$safeVerdict" else baseQuery
            var fallback = Shell.run("$CURL $CURL_ARGS '$API/querylog?$query'", 3_000L, maxOutput = 262_144)
            if (!fallback.ok && safeVerdict != null && fallback.error.contains("400")) {
                // Backward compatibility: older abp-dns cores may return 400 on ?verdict=.
                fallback = Shell.run("$CURL $CURL_ARGS '$API/querylog?$baseQuery'", 3_000L, maxOutput = 262_144)
            }
            if (fallback.ok) {
                val payload = QueryLogParser.parsePayload(fallback.stdout)
                if (payload != null) {
                    return@withContext QueryLogResult(ok = true, entries = payload.entries, oldest = payload.oldest)
                }
            }
            return@withContext QueryLogResult(
                ok = false,
                error = AppDataParsers.friendlyError(fallback.error.ifBlank { res.error }),
            )
        }
        res.copy(error = AppDataParsers.friendlyError(res.error))
    }

    suspend fun setFiltering(enabled: Boolean): ActionResult =
        moduleClient.setFiltering(enabled).let {
            if (it.ok) it else it.copy(message = AppDataParsers.friendlyError(it.message))
        }

    suspend fun setTakeover(enabled: Boolean): ActionResult =
        moduleClient.setTakeover(enabled).let {
            if (it.ok) it else it.copy(message = AppDataParsers.friendlyError(it.message))
        }

    suspend fun clearDnsCache(): ActionResult =
        moduleClient.clearDnsCache().let {
            if (it.ok) it else it.copy(message = AppDataParsers.friendlyError(it.message))
        }

    suspend fun restartCore(): ActionResult =
        moduleClient.restartCore().let {
            if (it.ok) it else it.copy(message = AppDataParsers.friendlyError(it.message))
        }

    suspend fun disablePrivateDns(): ActionResult =
        moduleClient.disablePrivateDns().let {
            if (it.ok) it else it.copy(message = AppDataParsers.friendlyError(it.message))
        }

    suspend fun setHttpDns(enabled: Boolean): ActionResult = runJobSync(
        action = "--set-httpdns",
        arg = if (enabled) "on" else "off",
        successMsg = if (enabled) "HTTPDNS 快速降级已开启" else "HTTPDNS 快速降级已关闭",
        timeoutMs = 15_000L,
    )

    suspend fun setSniBlock(enabled: Boolean): ActionResult = runJobSync(
        action = "--set-sni-block",
        arg = if (enabled) "on" else "off",
        successMsg = if (enabled) "零 MitM SNI/QUIC 防绕过已开启" else "零 MitM SNI/QUIC 防绕过已关闭",
        timeoutMs = 15_000L,
    )

    suspend fun setIpv6DnsMode(mode: String): ActionResult {
        val normalized = mode.takeIf { it in setOf("off", "redirect", "block") } ?: "off"
        val label = when (normalized) {
            "redirect" -> "IPv6 智能双栈重定向已开启"
            "block" -> "IPv6 DNS 阻断回退已开启"
            else -> "IPv6 DNS 接管已关闭"
        }
        return runJobSync(
            action = "--set-ipv6-dns",
            arg = normalized,
            successMsg = label,
            timeoutMs = 25_000L,
        )
    }

    suspend fun setSimpleConfig(key: String, enabled: Boolean, label: String): ActionResult =
        withContext(io) {
            val value = if (enabled) "on" else "off"
            val eventId = System.currentTimeMillis().toString()
            val result = Shell.run("sh $WEBUI_JOB config $key $value $eventId", 8_000L)
            if (result.ok) {
                ActionResult(true, "$label${if (enabled) "已开启" else "已关闭"}")
            } else {
                ActionResult(false, AppDataParsers.friendlyError(result.error))
            }
        }

    // ---- Rules & Online Rule Catalog (1:1 with WebUI) ----

    suspend fun loadRuleSources(): RuleSourcesSnapshot = withContext(io) {
        val result = Shell.run("sh $WEBUI_JOB config list-sources", 4_000L)
        if (!result.ok) {
            return@withContext RuleSourcesSnapshot(
                loadError = AppDataParsers.friendlyError(result.error.ifBlank { "读取规则来源失败" }),
            )
        }
        AppDataParsers.parseRuleSources(result.stdout)
    }

    /**
     * Loads the online rule catalog:
     * 1. Non-refresh hits the 10-minute in-memory cache (zero network, zero `su`).
     * 2. Native HTTPS fetch across the official catalog URL & mirrors (zero `su`).
     * 3. Full Shell fallback (`webui-job.sh config rule-catalog [refresh]`) on failure.
     */
    suspend fun loadRuleCatalog(refresh: Boolean = false): Pair<RuleCatalog?, String?> = withContext(io) {
        val now = clockMs()
        val cached = synchronized(catalogCacheLock) {
            val entry = cachedCatalog
            if (!refresh && entry != null && now - cachedCatalogAtMs in 0L until CATALOG_CACHE_TTL_MS) {
                entry
            } else {
                null
            }
        }
        if (cached != null) {
            return@withContext cached to null
        }

        val nativeParsed = httpFetcher.fetchRuleCatalogJson()?.let(AppDataParsers::parseRuleCatalog)
        if (nativeParsed != null) {
            val effective = synchronized(catalogCacheLock) {
                val prev = cachedCatalog
                val chosen = if (prev != null && nativeParsed.revision < prev.revision) prev else nativeParsed
                cachedCatalog = chosen
                cachedCatalogAtMs = clockMs()
                chosen
            }
            return@withContext effective to null
        }

        val cmd = if (refresh) "sh $WEBUI_JOB config rule-catalog refresh" else "sh $WEBUI_JOB config rule-catalog"
        val res = Shell.run(cmd, if (refresh) 20_000L else 6_000L)
        if (!res.ok) {
            return@withContext null to AppDataParsers.friendlyError(res.error.ifBlank { "读取推荐规则目录失败" })
        }
        val parsed = AppDataParsers.parseRuleCatalog(res.stdout)
        if (parsed == null) {
            null to "推荐目录格式无效，请稍后刷新重试"
        } else {
            synchronized(catalogCacheLock) {
                cachedCatalog = parsed
                cachedCatalogAtMs = clockMs()
            }
            parsed to null
        }
    }

    suspend fun toggleSubscription(sub: ActiveSubscription, enabled: Boolean): ActionResult = withContext(io) {
        val trailing = if (sub.sourceUrl.startsWith("https://")) RootShell.quote(sub.sourceUrl) else System.currentTimeMillis().toString()
        val cmd = "sh $WEBUI_JOB config subscription-set ${RootShell.quote(sub.url)} ${sub.listType} enabled $enabled $trailing"
        val res = Shell.run(cmd, 10_000L)
        if (res.ok) ActionResult(true, if (enabled) "已启用「${sub.name}」" else "已停用「${sub.name}」")
        else ActionResult(false, AppDataParsers.friendlyError(res.error))
    }

    suspend fun renameSubscription(sub: ActiveSubscription, newName: String): ActionResult = withContext(io) {
        val clean = newName.trim()
        if (clean.isEmpty()) return@withContext ActionResult(false, "名称不能为空")
        val trailing = if (sub.sourceUrl.startsWith("https://")) RootShell.quote(sub.sourceUrl) else System.currentTimeMillis().toString()
        val cmd = "sh $WEBUI_JOB config subscription-set ${RootShell.quote(sub.url)} ${sub.listType} name ${RootShell.quote(clean)} $trailing"
        val res = Shell.run(cmd, 10_000L)
        if (res.ok) ActionResult(true, "已改名为「$clean」")
        else ActionResult(false, AppDataParsers.friendlyError(res.error))
    }

    suspend fun editSubscriptionUrl(oldUrl: String, newUrl: String): ActionResult = withContext(io) {
        val cleanOld = oldUrl.trim()
        val cleanNew = newUrl.trim()
        if (!cleanOld.startsWith("https://")) {
            return@withContext ActionResult(false, "当前订阅不支持修改链接")
        }
        val authority = cleanNew.removePrefix("https://").substringBefore('/').substringBefore('?').substringBefore('#')
        val invalidNew = !cleanNew.startsWith("https://") ||
            cleanNew.length !in 12..2048 ||
            authority.isEmpty() ||
            authority.contains('@') ||
            cleanNew.any { it.isWhitespace() || it.code < 0x20 || it in "|\"'`" } ||
            cleanNew.contains("$(")
        if (invalidNew) {
            return@withContext ActionResult(false, "请输入有效的 HTTPS 订阅链接（不含空格或特殊符号）")
        }
        if (cleanNew == cleanOld) {
            return@withContext ActionResult(false, "新链接与原链接相同")
        }
        val eventId = System.currentTimeMillis().toString()
        val cmd = "sh $WEBUI_JOB config edit-source ${RootShell.quote(cleanOld)} ${RootShell.quote(cleanNew)} $eventId"
        val res = Shell.run(cmd, 10_000L)
        if (res.ok) ActionResult(true, "已修改订阅链接，点击「全部更新」后生效")
        else ActionResult(false, AppDataParsers.friendlyError(res.error))
    }

    suspend fun removeSubscription(sub: ActiveSubscription): ActionResult = withContext(io) {
        val trailing = if (sub.sourceUrl.startsWith("https://")) RootShell.quote(sub.sourceUrl) else System.currentTimeMillis().toString()
        val cmd = "sh $WEBUI_JOB config subscription-remove ${RootShell.quote(sub.url)} ${sub.listType} $trailing"
        val res = Shell.run(cmd, 10_000L)
        if (res.ok) ActionResult(true, "已移除「${sub.name}」")
        else ActionResult(false, AppDataParsers.friendlyError(res.error))
    }

    suspend fun cancelPendingAdd(sourceUrl: String): ActionResult = withContext(io) {
        val clean = sourceUrl.trim()
        if (!clean.startsWith("https://")) return@withContext ActionResult(false, "订阅地址无效")
        val eventId = System.currentTimeMillis().toString()
        val res = Shell.run("sh $WEBUI_JOB config remove-source ${RootShell.quote(clean)} $eventId", 8_000L)
        if (res.ok) ActionResult(true, "已取消待下载订阅")
        else ActionResult(false, AppDataParsers.friendlyError(res.error))
    }

    suspend fun cleanupPendingRemove(sourceUrl: String): ActionResult = withContext(io) {
        val clean = sourceUrl.trim()
        if (!clean.startsWith("https://")) return@withContext ActionResult(false, "订阅地址无效")
        val res = Shell.run("sh $WEBUI_JOB config subscription-cleanup ${RootShell.quote(clean)}", 10_000L)
        if (res.ok) ActionResult(true, "已完成残留订阅清理")
        else ActionResult(false, AppDataParsers.friendlyError(res.error))
    }

    suspend fun addCustomSource(url: String, name: String, listType: String = "block"): ActionResult = withContext(io) {
        val trimmedUrl = url.trim()
        val trimmedName = name.trim()
        val normalizedKind = if (listType == "rewrite") "rewrite" else "block"
        if (!trimmedUrl.startsWith("https://")) {
            return@withContext ActionResult(false, "订阅地址需以 https:// 开头")
        }
        if (trimmedName.isEmpty()) {
            return@withContext ActionResult(false, "请填写订阅名称")
        }
        val eventId = System.currentTimeMillis().toString()
        val res = Shell.run(
            "sh $WEBUI_JOB config add-source ${RootShell.quote(trimmedUrl)} ${RootShell.quote(trimmedName)} $normalizedKind $eventId",
            8_000L,
        )
        if (res.ok) ActionResult(true, "已加入「$trimmedName」，点击「全部更新」下载并生效")
        else ActionResult(false, AppDataParsers.friendlyError(res.error))
    }

    suspend fun checkDomain(rawDomain: String, uid: Int? = null): DomainCheckResult = withContext(io) {
        val domain = AppDataParsers.normalizeDomain(rawDomain)
        if (!AppDataParsers.isValidDomain(domain)) {
            return@withContext DomainCheckResult(domain, false, "域名格式无效", "请输入完整域名，例如 ads.example.com")
        }
        val uidQuery = if (uid != null && uid > 0) "&uid=$uid" else ""
        val loopback = appControl.request("GET", "/api/v1/filtering/check_host?name=$domain$uidQuery")
        if (loopback.ok) {
            return@withContext AppDataParsers.parseDomainCheck(domain, loopback.body)
        }
        if (!loopback.transportUnavailable && loopback.statusCode != 404) {
            return@withContext DomainCheckResult(domain, false, "检查失败", AppDataParsers.friendlyError(loopback.error))
        }
        if (uidQuery.isNotEmpty()) {
            val uds = Shell.run(
                "$CURL $CURL_ARGS ${RootShell.quote("$API/filtering/check_host?name=$domain$uidQuery")}",
                4_000L,
            )
            if (uds.ok && uds.stdout.isNotBlank()) {
                return@withContext AppDataParsers.parseDomainCheck(domain, uds.stdout)
            }
            // Never fall through to global `--check-domain` when the user explicitly
            // asked to simulate a specific app UID.
            return@withContext DomainCheckResult(
                domain,
                false,
                "检查失败",
                AppDataParsers.friendlyError(uds.error.ifBlank { loopback.error }),
            )
        }
        val res = Shell.run("sh $BINDHOSTS_SCRIPT --check-domain ${RootShell.quote(domain)}", 16_000L)
        if (!res.ok) {
            return@withContext DomainCheckResult(domain, false, "检查失败", AppDataParsers.friendlyError(res.error))
        }
        AppDataParsers.parseDomainCheck(domain, res.stdout)
    }

    suspend fun rollbackHistory(historyId: String): ActionResult = runJobSync(
        action = "--rollback-history",
        arg = historyId,
        successMsg = "已恢复历史规则快照",
        timeoutMs = 30_000L,
    )

    suspend fun updateRulesWithProgress(onLog: (String) -> Unit): ActionResult =
        runJobWithPolling("--update", "", "规则更新完成", 180_000L, onLog)

    // ---- Domain Observation (`--observe`) & Personal Lists ----

    suspend fun clearAppCache(packageName: String, appLabel: String): ActionResult {
        val pkg = packageName.trim()
        if (pkg.isEmpty() || pkg == "android" || pkg == "com.android.systemui") {
            return ActionResult(false, "系统核心包不支持清理缓存")
        }
        return runJobSync(
            action = "clear-app-cache",
            arg = pkg,
            successMsg = "已清理「$appLabel」缓存并停止其后台进程",
            timeoutMs = 20_000L,
        )
    }

    suspend fun runObservationJob(
        durationSec: Int,
        packageName: String,
        sniEnabled: Boolean,
        onStatus: (String) -> Unit,
    ): ObservationResult = withContext(io) {
        val jobId = System.currentTimeMillis().toString()
        var sniStarted = false
        var jobStarted = false
        try {
            if (sniEnabled) {
                onStatus("正在启用 HTTPS 首包 SNI 嗅探…")
                val sniRes = Shell.run("sh $BINDHOSTS_SCRIPT --sni-observe on", 8_000L)
                if (!sniRes.ok) {
                    return@withContext ObservationResult(
                        error = AppDataParsers.friendlyError(sniRes.error.ifBlank { "无法开启 SNI 观察" }),
                    )
                }
                sniStarted = true
            }
            val start = Shell.run(
                "sh $WEBUI_JOB start $jobId --observe $durationSec ${RootShell.quote(packageName)}",
                6_000L,
            )
            if (!start.ok) {
                return@withContext ObservationResult(error = AppDataParsers.friendlyError(start.error))
            }
            jobStarted = true
            var startedAtMs = 0L
            val deadline = System.currentTimeMillis() + (durationSec + 25) * 1000L
            while (System.currentTimeMillis() < deadline) {
                delay(800L)
                val poll = Shell.run("sh $WEBUI_JOB poll $jobId", 4_000L)
                if (!poll.ok) continue
                val text = poll.stdout
                if (startedAtMs == 0L) {
                    Regex("OBSERVE_START_EPOCH=(\\d+)").find(text)?.groupValues?.get(1)?.toLongOrNull()?.let { ep ->
                        startedAtMs = ep * 1000L
                    }
                }
                val doneIdx = text.lastIndexOf("\nJOB_DONE=")
                val invalidIdx = text.lastIndexOf("JOB_INVALID=")
                val cleanLog = when {
                    doneIdx >= 0 -> text.substring(0, doneIdx).trim()
                    invalidIdx >= 0 -> text.substring(0, invalidIdx).trim()
                    else -> text.trim()
                }
                if (cleanLog.isNotEmpty()) {
                    val lastVisible = cleanLog.lineSequence()
                        .map { it.trim() }
                        .lastOrNull { it.isNotEmpty() && !it.startsWith("OBSERVE_START_EPOCH=") }
                        .orEmpty()
                    if (lastVisible.isNotEmpty()) onStatus(lastVisible)
                }
                if (doneIdx >= 0) {
                    val code = text.substring(doneIdx + "\nJOB_DONE=".length).trim().toIntOrNull() ?: 1
                    if (code != 0) {
                        return@withContext ObservationResult(
                            error = "观察未完成（退出码 $code），请检查目标应用与 DNS 核心",
                        )
                    }
                    val result = Shell.run("sh $WEBUI_JOB observe-result $jobId", 8_000L, maxOutput = 524_288)
                    if (!result.ok) {
                        return@withContext ObservationResult(error = AppDataParsers.friendlyError(result.error))
                    }
                    return@withContext AppDataParsers.parseObservationSnapshot(result.stdout, startedAtMs)
                }
                if (invalidIdx >= 0) {
                    return@withContext ObservationResult(error = "观察任务意外中断，请重试")
                }
            }
            ObservationResult(error = "等待观察结果超时，请重试")
        } finally {
            withContext(NonCancellable) {
                if (sniStarted) {
                    Shell.run("sh $BINDHOSTS_SCRIPT --sni-observe off", 5_000L)
                }
                if (jobStarted) {
                    Shell.run("sh $WEBUI_JOB observe-clean $jobId", 3_000L)
                }
            }
        }
    }

    suspend fun loadPersonalLists(): Triple<List<String>, List<String>, String?> = withContext(io) {
        // Fetch both lists in one root shell invocation to halve su spawns on the Lists tab.
        val res = Shell.run(
            "[ -r $WEBUI_CONFIG ] || exit 1; sh $WEBUI_CONFIG list-blacklist; echo __ABP_LIST_SEP__; sh $WEBUI_CONFIG list-whitelist; true",
            4_500L,
            maxOutput = 524_288,
        )
        if (!res.ok) {
            return@withContext Triple(
                emptyList(),
                emptyList(),
                AppDataParsers.friendlyError(res.error.ifBlank { "读取个人名单失败" }),
            )
        }
        val sep = "\n__ABP_LIST_SEP__\n"
        val body = res.stdout
        val (rawBlack, rawWhite) = when {
            body.contains(sep) -> body.substringBefore(sep) to body.substringAfter(sep)
            body.startsWith("__ABP_LIST_SEP__") -> "" to body.removePrefix("__ABP_LIST_SEP__").trimStart('\r', '\n')
            body.endsWith("__ABP_LIST_SEP__") || body.endsWith("__ABP_LIST_SEP__\n") ->
                body.substringBefore("__ABP_LIST_SEP__") to ""
            else -> body to ""
        }
        Triple(
            AppDataParsers.parseDomainList(rawBlack),
            AppDataParsers.parseDomainList(rawWhite),
            null,
        )
    }

    suspend fun addPersonalDomain(isBlock: Boolean, rawDomain: String, applyNow: Boolean = true): ActionResult =
        withContext(io) {
            val domain = AppDataParsers.normalizeDomain(rawDomain)
            if (!AppDataParsers.isValidDomain(domain)) {
                return@withContext ActionResult(false, "域名格式无效，请输入如 ads.example.com")
            }
            val cmd = if (isBlock) "add-blacklist" else "add-whitelist"
            val eventId = System.currentTimeMillis().toString()
            val res = Shell.run("sh $WEBUI_JOB config $cmd ${RootShell.quote(domain)} $eventId", 8_000L)
            if (!res.ok) return@withContext ActionResult(false, AppDataParsers.friendlyError(res.error))
            if (applyNow) {
                val applied = runJobSync("--apply-personal", "", "已应用个人名单", 15_000L)
                if (!applied.ok) {
                    return@withContext ActionResult(true, "已保存 $domain（应用提示：${applied.message}）")
                }
            }
            val listName = if (isBlock) "拦截名单" else "放行名单"
            ActionResult(true, "已将 $domain 加入${listName}并生效")
        }

    suspend fun removePersonalDomain(isBlock: Boolean, domain: String, applyNow: Boolean = true): ActionResult =
        withContext(io) {
            val clean = AppDataParsers.normalizeDomain(domain)
            val cmd = if (isBlock) "remove-blacklist" else "remove-whitelist"
            val eventId = System.currentTimeMillis().toString()
            val res = Shell.run("sh $WEBUI_JOB config $cmd ${RootShell.quote(clean)} $eventId", 8_000L)
            if (!res.ok) return@withContext ActionResult(false, AppDataParsers.friendlyError(res.error))
            if (applyNow) {
                val applied = runJobSync("--apply-personal", "", "已应用个人名单", 15_000L)
                if (!applied.ok) {
                    return@withContext ActionResult(false, "已移除 $clean，但应用个人名单失败：${applied.message}")
                }
            }
            ActionResult(true, "已移除 $clean")
        }

    suspend fun importPersonalText(targetBlock: Boolean, rawText: String): ActionResult = withContext(io) {
        if (rawText.isBlank()) return@withContext ActionResult(false, "请先粘贴要导入的规则文本")
        val target = if (targetBlock) "block" else "allow"
        val encoded = Base64.encodeToString(rawText.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val eventId = System.currentTimeMillis().toString()
        val res = if (encoded.length <= 90_000) {
            Shell.run("sh $WEBUI_JOB config import-personal $target $encoded $eventId", 15_000L)
        } else {
            // Avoid Linux argv E2BIG for very large rule imports by piping raw text via stdin.
            Shell.run("sh $WEBUI_CONFIG import-personal $target", 20_000L, stdin = rawText)
        }
        if (!res.ok) return@withContext ActionResult(false, AppDataParsers.friendlyError(res.error))
        val applied = runJobSync("--apply-personal", "", "已应用个人名单", 15_000L)
        if (!applied.ok) {
            return@withContext ActionResult(false, "规则已写入，但应用未完成：${applied.message}")
        }
        val summaryLine = res.stdout.lineSequence().lastOrNull { it.isNotBlank() }?.trim() ?: "个人规则已导入并生效"
        ActionResult(true, summaryLine)
    }

    suspend fun exportPersonalRules(): ActionResult = withContext(io) {
        val eventId = System.currentTimeMillis().toString()
        val res = Shell.run("sh $WEBUI_JOB config export-rules local $eventId", 8_000L)
        if (res.ok) ActionResult(true, "已导出至 Download/AdBlock Pro")
        else ActionResult(false, AppDataParsers.friendlyError(res.error))
    }

    suspend fun loadSharedRules(): Pair<List<String>, String?> = withContext(io) {
        val res = Shell.run("sh $WEBUI_JOB config shared-rules", 4_000L, maxOutput = 262_144)
        if (!res.ok) {
            return@withContext emptyList<String>() to AppDataParsers.friendlyError(res.error.ifBlank { "读取共享规则失败" })
        }
        AppDataParsers.parseSharedRules(res.stdout) to null
    }

    suspend fun syncSharedRules(): ActionResult = runJobSync(
        action = "--sync-shared",
        arg = "",
        successMsg = "共享抓包规则已同步并应用",
        timeoutMs = 30_000L,
    )

    // ---- DNS Policy, Diagnostics, Notices, Update & Logs ----

    suspend fun loadDnsPolicy(
        httpdnsBlocked: Boolean,
        ipv6DnsMode: String = "off",
        sniBlock: Boolean = false,
        supportsSniBlock: Boolean = false,
    ): DnsPolicyInfo = withContext(io) {
        val res = Shell.run("sh $BINDHOSTS_SCRIPT --dns-policy-info", 4_000L)
        if (!res.ok) return@withContext DnsPolicyInfo(
            available = false,
            blockHttpDns = httpdnsBlocked,
            ipv6DnsMode = ipv6DnsMode,
            sniBlock = sniBlock,
            supportsSniBlock = supportsSniBlock,
        )
        AppDataParsers.parseDnsPolicy(
            res.stdout,
            httpdnsBlocked = httpdnsBlocked,
            ipv6DnsMode = ipv6DnsMode,
            sniBlock = sniBlock,
            supportsSniBlock = supportsSniBlock,
        )
    }

    suspend fun saveDnsPolicy(
        policy: DnsPolicyInfo,
        baseline: DnsPolicyInfo,
    ): ActionResult = withContext(io) {
        val coreChanged = AppDataParsers.dnsPolicyCoreFieldsChanged(policy, baseline)
        if (coreChanged) {
            val payload = AppDataParsers.buildDnsPolicyPayload(policy)
            val main = runJobSync("--dns-policy", payload, "拦截与缓存策略已保存", 20_000L)
            if (!main.ok) return@withContext main
        }
        if (policy.blockHttpDns != baseline.blockHttpDns) {
            val h = setHttpDns(policy.blockHttpDns)
            if (!h.ok) return@withContext h
        }
        if (policy.ipv6DnsMode != baseline.ipv6DnsMode) {
            val v6 = setIpv6DnsMode(policy.ipv6DnsMode)
            if (!v6.ok) return@withContext v6
        }
        if (policy.supportsSniBlock && policy.sniBlock != baseline.sniBlock) {
            val sni = setSniBlock(policy.sniBlock)
            if (!sni.ok) return@withContext sni
        }
        ActionResult(true, if (coreChanged) "拦截与缓存策略已保存并生效" else "策略切换已保存并生效")
    }

    suspend fun runDiagnoseWithProgress(onLog: (String) -> Unit): ActionResult =
        runJobWithPolling("--diagnose", "", "环境诊断完成", 45_000L, onLog)

    suspend fun loadNotices(forceRefresh: Boolean = false): Pair<List<NoticeItem>, String?> = withContext(io) {
        loadNoticesNativeFirst(includeDismissed = false, forceRefresh = forceRefresh)?.let { return@withContext it }
        val sub = if (forceRefresh) "refresh" else "list"
        val res = Shell.run("sh $BINDHOSTS_SCRIPT --notice $sub", if (forceRefresh) 15_000L else 12_000L)
        if (!res.ok) {
            return@withContext emptyList<NoticeItem>() to AppDataParsers.friendlyError(res.error.ifBlank { "读取维护公告失败" })
        }
        AppDataParsers.parseNotices(res.stdout) to null
    }

    suspend fun loadNoticeHistory(forceRefresh: Boolean = false): Pair<List<NoticeItem>, String?> = withContext(io) {
        loadNoticesNativeFirst(includeDismissed = true, forceRefresh = forceRefresh)?.let { return@withContext it }
        val sub = if (forceRefresh) "history-refresh" else "history"
        val res = Shell.run("sh $BINDHOSTS_SCRIPT --notice $sub", if (forceRefresh) 15_000L else 12_000L)
        if (!res.ok) {
            return@withContext emptyList<NoticeItem>() to AppDataParsers.friendlyError(res.error.ifBlank { "读取历史公告失败" })
        }
        AppDataParsers.parseNotices(res.stdout) to null
    }

    private fun loadNoticesNativeFirst(
        includeDismissed: Boolean,
        forceRefresh: Boolean,
    ): Pair<List<NoticeItem>, String?>? {
        val (enabled, dismissed, cachedRaw, cachedAt) = synchronized(noticeCacheLock) {
            NoticeCacheSnapshot(
                enabled = cachedNoticeEnabled,
                dismissed = cachedNoticeDismissed,
                feedJson = cachedNoticeFeedJson,
                fetchedAtMs = cachedNoticeFeedAtMs,
            )
        }
        // Only run native path once snapshot has reported notice_enabled / dismissed state.
        if (enabled == null) return null
        if (!enabled) return emptyList<NoticeItem>() to null

        val now = clockMs()
        val rawJson = if (!forceRefresh && cachedRaw != null && (now - cachedAt) in 0L until NOTICE_CACHE_TTL_MS) {
            cachedRaw
        } else {
            val fetched = httpFetcher.fetchNoticeJson() ?: return null
            synchronized(noticeCacheLock) {
                cachedNoticeFeedJson = fetched
                cachedNoticeFeedAtMs = now
            }
            fetched
        }
        val versionCode = synchronized(moduleVersionLock) { cachedModuleVersion?.second }
        val parsed = AppDataParsers.parseAndFilterNotices(
            rawJson = rawJson,
            moduleVersionCode = versionCode,
            dismissedIds = dismissed,
            includeDismissed = includeDismissed,
            nowEpochSec = now / 1_000L,
        ) ?: return null
        return parsed to null
    }

    suspend fun dismissNotice(id: String): Pair<List<NoticeItem>, String?> = withContext(io) {
        if (id.isBlank()) return@withContext emptyList<NoticeItem>() to null
        val res = Shell.run("sh $BINDHOSTS_SCRIPT --notice dismiss ${RootShell.quote(id)}", 4_000L)
        if (!res.ok) {
            return@withContext emptyList<NoticeItem>() to AppDataParsers.friendlyError(res.error.ifBlank { "关闭公告失败" })
        }
        synchronized(noticeCacheLock) {
            cachedNoticeDismissed = cachedNoticeDismissed + id.trim()
        }
        AppDataParsers.parseNotices(res.stdout) to null
    }

    suspend fun checkModuleUpdate(
        currentVersion: String? = null,
        currentCode: Int? = null,
    ): UpdateCheckResult = withContext(io) {
        val explicit = currentCode?.takeIf { it > 0 }?.let { code ->
            currentVersion?.trim().orEmpty().ifBlank { "unknown" } to code
        }
        val localVersion = explicit ?: synchronized(moduleVersionLock) { cachedModuleVersion }
        if (localVersion != null) {
            val nativeJson = httpFetcher.fetchUpdateJson()
            if (nativeJson != null) {
                val parsed = NativeHttpFetcher.compareModuleUpdate(
                    currentVersion = localVersion.first,
                    currentCode = localVersion.second,
                    updateJson = nativeJson,
                )
                if (parsed.ok) {
                    return@withContext parsed
                }
            }
        }

        val res = Shell.run("sh $WEBUI_CONFIG check-update", 15_000L)
        val out = res.stdout.trim()
        if (!res.ok) {
            return@withContext UpdateCheckResult(
                ok = false,
                summary = AppDataParsers.friendlyError(res.error.ifBlank { out }),
                raw = out,
            )
        }
        val parsed = AppDataParsers.parseUpdateCheck(out)
        if (parsed.ok && parsed.currentCode > 0) {
            synchronized(moduleVersionLock) {
                cachedModuleVersion = parsed.currentVersion to parsed.currentCode
            }
        }
        parsed
    }

    suspend fun loadOperationLogs(): Pair<List<OperationLogEntry>, String?> = withContext(io) {
        val res = Shell.run("sh $WEBUI_JOB recent", 4_000L)
        if (!res.ok) {
            return@withContext emptyList<OperationLogEntry>() to AppDataParsers.friendlyError(res.error.ifBlank { "读取运行日志失败" })
        }
        AppDataParsers.parseOperationLogs(res.stdout) to null
    }

    suspend fun loadOperationLogDetail(id: String): String = withContext(io) {
        if (id.isEmpty() || !id.all { it.isDigit() }) return@withContext ""
        val res = Shell.run("sh $WEBUI_JOB detail $id", 4_000L)
        if (res.ok) res.stdout.trim() else AppDataParsers.friendlyError(res.error)
    }

    suspend fun loadRecentFullLogsText(): String = withContext(io) {
        val res = Shell.run("sh $WEBUI_JOB recent-full", 6_000L, maxOutput = 262_144)
        if (res.ok) res.stdout.trim() else ""
    }

    suspend fun exportOperationLogs(): ActionResult = withContext(io) {
        val full = loadRecentFullLogsText()
        if (full.isBlank()) return@withContext ActionResult(false, "暂无可导出的运行日志")
        var bytes = full.toByteArray(Charsets.UTF_8)
        if (bytes.size > 64_000) {
            bytes = bytes.copyOfRange(bytes.size - 64_000, bytes.size)
        }
        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        val exportId = System.currentTimeMillis().toString()
        val res = Shell.run("sh $WEBUI_JOB config export-file operation-logs $exportId ${RootShell.quote(b64)}", 12_000L)
        if (!res.ok) return@withContext ActionResult(false, AppDataParsers.friendlyError(res.error.ifBlank { "导出日志失败" }))
        val path = Regex("exported_path=([^\\r\\n]+)").find(res.stdout)?.groupValues?.get(1)?.trim()
        ActionResult(true, if (!path.isNullOrBlank()) "已导出至 $path" else "已导出至 Download/AdBlock Pro")
    }

    suspend fun clearOperationLogs(): ActionResult = withContext(io) {
        val res = Shell.run("sh $WEBUI_JOB clear", 5_000L)
        if (res.ok) ActionResult(true, "已清空已完成日志")
        else ActionResult(false, AppDataParsers.friendlyError(res.error))
    }

    // ---- Native Deep Settings Subpages (Zero-WebView) ----

    suspend fun loadTrustedWifi(withCurrent: Boolean = true): TrustedWifiState = withContext(io) {
        val cmd = if (withCurrent) {
            "sh $BINDHOSTS_SCRIPT --get-trusted-wifi || exit \$?; echo __ABP_WIFI_SEP__; sh $BINDHOSTS_SCRIPT --current-wifi-ssid 2>/dev/null || true"
        } else {
            "sh $BINDHOSTS_SCRIPT --get-trusted-wifi"
        }
        val res = Shell.run(cmd, 5_000L)
        if (!res.ok) {
            return@withContext TrustedWifiState(
                loaded = false,
                error = AppDataParsers.friendlyError(res.error.ifBlank { "无法读取信任 Wi-Fi 列表" }),
            )
        }
        val rawList: String
        val rawCur: String
        if (withCurrent) {
            val out = res.stdout
            val idx = out.indexOf("__ABP_WIFI_SEP__")
            if (idx >= 0) {
                rawList = out.substring(0, idx)
                rawCur = out.substring(idx + "__ABP_WIFI_SEP__".length)
            } else {
                rawList = out
                rawCur = ""
            }
        } else {
            rawList = res.stdout
            rawCur = ""
        }
        TrustedWifiState(
            currentSsid = rawCur.trim().take(64),
            ssids = AppDataParsers.parseTrustedWifiList(rawList),
            loaded = true,
        )
    }

    suspend fun saveTrustedWifi(ssids: List<String>, successMsg: String): ActionResult = withContext(io) {
        val cleaned = AppDataParsers.parseTrustedWifiList(ssids.joinToString(","))
        val res = Shell.run(
            "sh $BINDHOSTS_SCRIPT --set-trusted-wifi ${RootShell.quote(cleaned.joinToString(","))}",
            6_000L,
        )
        if (res.ok) ActionResult(true, successMsg)
        else ActionResult(false, AppDataParsers.friendlyError(res.error.ifBlank { "保存信任 Wi-Fi 失败" }))
    }

    suspend fun loadAppFilterExcluded(): Pair<Set<String>, String?> = withContext(io) {
        val res = Shell.run("sh $WEBUI_JOB config app-filter-list", 4_000L)
        if (!res.ok) {
            return@withContext emptySet<String>() to AppDataParsers.friendlyError(res.error.ifBlank { "无法读取应用过滤列表" })
        }
        AppDataParsers.parseAppFilterExcluded(res.stdout) to null
    }

    suspend fun setAppFilter(appKeyOrPkg: String, filtered: Boolean): ActionResult = withContext(io) {
        val trimmed = appKeyOrPkg.trim()
        val key = if (':' in trimmed) trimmed else "0:$trimmed"
        if (!AppDataParsers.isValidAppFilterKey(key)) {
            return@withContext ActionResult(false, "应用标识格式无效")
        }
        val eventId = System.currentTimeMillis().toString()
        val mode = if (filtered) "on" else "off"
        val res = Shell.run(
            "sh $WEBUI_JOB config app-filter-set ${RootShell.quote(key)} $mode $eventId",
            8_000L,
        )
        if (res.ok) {
            ActionResult(true, if (filtered) "已纳入 DNS 过滤" else "已排除该应用")
        } else {
            ActionResult(false, AppDataParsers.friendlyError(res.error))
        }
    }

    suspend fun setPerAppTproxy(enabled: Boolean): ActionResult = runJobSync(
        action = "--set-per-app-tproxy",
        arg = if (enabled) "on" else "off",
        successMsg = if (enabled) "分应用 TPROXY 接管已开启" else "分应用 TPROXY 接管已关闭",
        timeoutMs = 40_000L,
    )

    suspend fun loadDnsUpstreamInfo(): Pair<DnsUpstreamInfo?, String?> = withContext(io) {
        val res = Shell.run("sh $WEBUI_JOB dns-info", 5_000L)
        if (!res.ok) {
            return@withContext null to AppDataParsers.friendlyError(res.error.ifBlank { "无法读取 DNS 上游设置" })
        }
        val parsed = AppDataParsers.parseDnsUpstreamInfo(res.stdout)
        if (parsed == null) null to "DNS 设置返回格式无效，请升级模块后重试" else parsed to null
    }

    suspend fun testDnsUpstream(config: DnsUpstreamConfig, revision: String): Pair<List<DnsTestRow>, String?> =
        withContext(io) {
            AppDataParsers.validateDnsDraft(config)?.let {
                return@withContext emptyList<DnsTestRow>() to it
            }
            val loopbackBody = AppDataParsers.encodeLoopbackDnsTestJson(config)
            if (loopbackBody.length <= 24_000) {
                val loopback = appControl.request(
                    method = "POST",
                    path = "/api/v1/test_upstream_dns",
                    body = loopbackBody,
                    readTimeoutOverrideMs = 15_000,
                )
                if (loopback.ok) {
                    val rows = AppDataParsers.parseLoopbackDnsTestResults(
                        loopback.body,
                        AppDataParsers.loopbackDnsTestTargets(config),
                    )
                    if (rows.isNotEmpty()) return@withContext rows to null
                } else if (!loopback.transportUnavailable && loopback.statusCode != 404) {
                    return@withContext emptyList<DnsTestRow>() to AppDataParsers.friendlyError(
                        loopback.error.ifBlank { "DNS 测试未完成" },
                    )
                }
            }
            val json = AppDataParsers.encodeDnsSaveJson(config, revision)
            val b64 = Base64.encodeToString(json.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            if (b64.length > 24_000) return@withContext emptyList<DnsTestRow>() to "DNS 设置过长，请精简地址"
            val res = Shell.run("sh $WEBUI_JOB dns-test ${RootShell.quote(b64)}", 25_000L)
            if (!res.ok) {
                return@withContext emptyList<DnsTestRow>() to AppDataParsers.friendlyError(res.error.ifBlank { "DNS 测试未完成" })
            }
            val rows = AppDataParsers.parseDnsTestResults(res.stdout)
            if (rows.isEmpty()) emptyList<DnsTestRow>() to "DNS 测试结果格式无效" else rows to null
        }

    suspend fun saveDnsUpstream(config: DnsUpstreamConfig, revision: String): ActionResult {
        if (config.upstreamDns.isEmpty()) return ActionResult(false, "至少填写一个上游 DNS")
        val json = AppDataParsers.encodeDnsSaveJson(config, revision)
        val b64 = Base64.encodeToString(json.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        if (b64.length > 24_000) return ActionResult(false, "DNS 设置过长，请精简地址")
        return runJobSync("--dns-save", b64, "上游 DNS 设置已测试并保存", 35_000L)
    }

    suspend fun restoreDnsUpstream(revision: String): ActionResult {
        val json = AppDataParsers.encodeDnsRestoreJson(revision)
        val b64 = Base64.encodeToString(json.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        return runJobSync("--dns-restore", b64, "已恢复上次 DNS 上游配置", 25_000L)
    }

    suspend fun listBackupFiles(): List<String> = withContext(io) {
        val res = Shell.run(
            "ls -1t '/sdcard/Download/AdBlock Pro'/AdBlock-Pro-config-*.tar.gz 2>/dev/null | head -n 20",
            3_000L,
        )
        if (!res.ok) return@withContext emptyList()
        res.stdout.lineSequence()
            .map { it.trim().substringAfterLast('/') }
            .filter { AppDataParsers.isValidBackupFilename(it) }
            .distinct()
            .toList()
    }

    suspend fun exportBackup(): ActionResult =
        runJobSync("--backup-export", "", "完整备份已导出至 Download/AdBlock Pro", 30_000L)

    suspend fun restoreBackup(filename: String): ActionResult {
        val clean = filename.trim()
        if (!AppDataParsers.isValidBackupFilename(clean)) {
            return ActionResult(false, "文件名格式无效，需为 AdBlock-Pro-config-YYYYMMDD-HHMMSS.tar.gz")
        }
        return runJobSync("--backup-restore", clean, "已恢复所选备份并重启核心", 40_000L)
    }

    suspend fun factoryReset(): ActionResult =
        runJobSync("--factory-reset", "", "已恢复默认设置", 40_000L)

    suspend fun loadAiConfig(): Pair<AiConfigState?, String?> = withContext(io) {
        val res = Shell.run("sh $WEBUI_JOB ai-status", 4_000L)
        if (!res.ok) return@withContext null to AppDataParsers.friendlyError(res.error.ifBlank { "无法读取 AI 接口配置" })
        val parsed = AppDataParsers.parseAiConfig(res.stdout)
        if (parsed == null) null to "AI 组件返回格式无效" else parsed to null
    }

    suspend fun saveAiConfig(rawEndpoint: String, rawModel: String, rawKey: String): Pair<AiConfigState?, String?> =
        withContext(io) {
            val (endpoint, err) = AppDataParsers.normalizeAiEndpoint(rawEndpoint)
            if (endpoint == null) return@withContext null to (err ?: "接口地址无效")
            val model = rawModel.trim()
            if (model.isEmpty()) return@withContext null to "请填写模型名称"
            val json = AppDataParsers.encodeAiConfigJson(endpoint, model, rawKey.trim())
            val b64 = Base64.encodeToString(json.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            val res = Shell.run("sh $WEBUI_JOB ai-config ${RootShell.quote(b64)}", 8_000L)
            if (!res.ok) return@withContext null to AppDataParsers.friendlyError(res.error.ifBlank { "保存 AI 配置失败" })
            val parsed = AppDataParsers.parseAiConfig(res.stdout)
            if (parsed == null) null to "保存成功但返回格式异常" else parsed to null
        }

    suspend fun clearAiConfig(): ActionResult = withContext(io) {
        val res = Shell.run("sh $WEBUI_JOB ai-clear", 6_000L)
        if (res.ok) ActionResult(true, "已删除本机 AI 密钥与配置")
        else ActionResult(false, AppDataParsers.friendlyError(res.error))
    }

    suspend fun startAndPollAiAnalysis(
        domains: List<String>,
        endpoint: String,
        model: String,
        falsePositive: Boolean,
        onStatus: (String) -> Unit = {},
    ): AiPollState = withContext(io) {
        val validDomains = domains.map(AppDataParsers::normalizeDomain)
            .filter(AppDataParsers::isValidDomain)
            .distinct()
        if (validDomains.isEmpty()) {
            return@withContext AiPollState(status = "failed", error = "请先选择要分析的有效域名")
        }
        if (validDomains.size > 50) {
            return@withContext AiPollState(status = "failed", error = "AI 一次最多分析 50 个域名，请减少选择")
        }
        val json = AppDataParsers.encodeAiStartJson(validDomains, endpoint, model, falsePositive)
        val b64 = Base64.encodeToString(json.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        if (b64.length > 24_000) {
            return@withContext AiPollState(status = "failed", error = "所选域名请求过大，请减少选择数量")
        }
        val jobId = System.currentTimeMillis().toString()
        onStatus(if (falsePositive) "正在提交误杀排查任务…" else "正在提交 AI 分析任务…")
        val startRes = Shell.run("sh $WEBUI_JOB ai-start $jobId ${RootShell.quote(b64)}", 10_000L)
        if (!startRes.ok) {
            return@withContext AiPollState(
                status = "failed",
                mode = if (falsePositive) "false_positive" else "analyze",
                error = AppDataParsers.friendlyError(startRes.error.ifBlank { "启动 AI 分析失败" }),
            )
        }
        onStatus(if (falsePositive) "AI 正在排查可能误杀的域名…" else "AI 正在分析所选域名…")
        for (attempt in 0 until 55) {
            delay(2_000L)
            val pollRes = Shell.run("sh $WEBUI_JOB ai-poll $jobId", 8_000L)
            if (!pollRes.ok) {
                if (attempt >= 4) {
                    return@withContext AiPollState(
                        status = "failed",
                        mode = if (falsePositive) "false_positive" else "analyze",
                        error = AppDataParsers.friendlyError(pollRes.error.ifBlank { "读取 AI 分析结果失败" }),
                    )
                }
                continue
            }
            val parsed = AppDataParsers.parseAiPoll(pollRes.stdout, validDomains, falsePositive)
            if (parsed.status == "success" || parsed.status == "failed") {
                return@withContext parsed
            }
        }
        AiPollState(
            status = "failed",
            mode = if (falsePositive) "false_positive" else "analyze",
            error = "AI 分析等待超时，请稍后重试",
        )
    }

    suspend fun previewFeedback(
        kind: String,
        description: String,
        contact: String,
        includeDiag: Boolean,
    ): Pair<String, String?> = withContext(io) {
        val cmd = buildFeedbackCmd("preview", kind, description, contact, includeDiag)
        val res = Shell.run(cmd, 15_000L, maxOutput = 262_144)
        val out = res.stdout.trim()
        if (!res.ok || out.isEmpty()) {
            val reply = AppDataParsers.parseFeedbackReply(out)
            return@withContext "" to (reply?.message?.ifBlank { null } ?: AppDataParsers.friendlyError(res.error.ifBlank { "脱敏预览生成失败" }))
        }
        out.take(65_536) to null
    }

    suspend fun submitFeedback(
        kind: String,
        description: String,
        contact: String,
        includeDiag: Boolean,
    ): FeedbackReply = withContext(io) {
        val cmd = buildFeedbackCmd("submit", kind, description, contact, includeDiag)
        val res = Shell.run(cmd, 25_000L)
        val reply = AppDataParsers.parseFeedbackReply(res.stdout)
        if (res.ok && reply != null && reply.ok && Regex("^FB-[A-Za-z0-9-]{1,40}$").matches(reply.id)) {
            reply
        } else {
            FeedbackReply(
                ok = false,
                message = reply?.message?.ifBlank { null }
                    ?: AppDataParsers.friendlyError(res.error.ifBlank { res.stdout.trim().take(240) }),
            )
        }
    }

    suspend fun exportFeedbackBundle(
        kind: String,
        description: String,
        contact: String,
        includeDiag: Boolean,
    ): FeedbackReply = withContext(io) {
        val cmd = buildFeedbackCmd("export", kind, description, contact, includeDiag)
        val res = Shell.run(cmd, 20_000L)
        val reply = AppDataParsers.parseFeedbackReply(res.stdout)
        if (res.ok && reply != null && reply.ok && reply.path.isNotBlank()) {
            reply
        } else {
            FeedbackReply(
                ok = false,
                message = reply?.message?.ifBlank { null } ?: AppDataParsers.friendlyError(res.error.ifBlank { "导出诊断包失败" }),
            )
        }
    }

    private fun buildFeedbackCmd(
        mode: String,
        kind: String,
        description: String,
        contact: String,
        includeDiag: Boolean,
    ): String {
        val descB64 = Base64.encodeToString(description.trim().toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val contactB64 = Base64.encodeToString(contact.trim().toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val diagFlag = if (includeDiag) "1" else "0"
        return "sh $BINDHOSTS_SCRIPT --feedback $mode --kind ${RootShell.quote(kind)} " +
            "--description ${RootShell.quote(descB64)} --contact ${RootShell.quote(contactB64)} --diag $diagFlag"
    }

    suspend fun fetchFeedbackStatus(id: String, replyToken: String): FeedbackThreadStatus = withContext(io) {
        if (id.isBlank() || replyToken.isBlank()) {
            return@withContext FeedbackThreadStatus(ok = false, message = "缺少回执编号或查询凭证")
        }
        val cmd = "sh $BINDHOSTS_SCRIPT --feedback status --id ${RootShell.quote(id)} --token ${RootShell.quote(replyToken)}"
        val res = Shell.run(cmd, 20_000L)
        val parsed = AppDataParsers.parseFeedbackThreadStatus(res.stdout)
        if (res.ok && parsed != null && parsed.ok) {
            parsed
        } else {
            FeedbackThreadStatus(
                ok = false,
                id = id,
                message = parsed?.message?.ifBlank { null }
                    ?: AppDataParsers.friendlyError(res.error.ifBlank { res.stdout.trim().take(240) }),
            )
        }
    }

    suspend fun sendFeedbackFollowup(id: String, replyToken: String, message: String): FeedbackThreadStatus =
        withContext(io) {
            val clean = message.trim()
            if (clean.length < 2) {
                return@withContext FeedbackThreadStatus(ok = false, id = id, message = "补充说明至少 2 个字")
            }
            val msgB64 = Base64.encodeToString(clean.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            val cmd = "sh $BINDHOSTS_SCRIPT --feedback reply --id ${RootShell.quote(id)} " +
                "--token ${RootShell.quote(replyToken)} --description ${RootShell.quote(msgB64)}"
            val res = Shell.run(cmd, 20_000L)
            val parsed = AppDataParsers.parseFeedbackThreadStatus(res.stdout)
            if (res.ok && parsed != null && parsed.ok) {
                parsed
            } else {
                FeedbackThreadStatus(
                    ok = false,
                    id = id,
                    message = parsed?.message?.ifBlank { null }
                        ?: AppDataParsers.friendlyError(res.error.ifBlank { res.stdout.trim().take(240) }),
                )
            }
        }

    suspend fun loadInstalledApps(context: Context): List<InstalledAppInfo> = withContext(io) {
        try {
            val pm = context.packageManager
            val byPkg = LinkedHashMap<String, InstalledAppInfo>()
            for (info in pm.getInstalledApplications(0)) {
                if (info.packageName == context.packageName) continue
                val isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                    (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                val label = try {
                    pm.getApplicationLabel(info).toString().trim().ifEmpty { info.packageName }
                } catch (_: Exception) {
                    info.packageName
                }
                byPkg[info.packageName] = InstalledAppInfo(
                    uid = info.uid,
                    packageName = info.packageName,
                    label = label,
                    isSystem = isSystem,
                )
            }
            byPkg.values.sortedWith(compareBy<InstalledAppInfo> { it.isSystem }.thenBy { it.label.lowercase() })
        } catch (_: Exception) {
            emptyList()
        }
    }

    private suspend fun runJobSync(
        action: String,
        arg: String,
        successMsg: String,
        timeoutMs: Long,
    ): ActionResult = runJobWithPolling(action, arg, successMsg, timeoutMs) {}

    private suspend fun runJobWithPolling(
        action: String,
        arg: String,
        successMsg: String,
        timeoutMs: Long,
        onLog: (String) -> Unit,
    ): ActionResult = withContext(io) {
        val jobId = System.currentTimeMillis().toString()
        val startCmd = if (arg.isEmpty()) {
            "sh $WEBUI_JOB start $jobId $action"
        } else {
            "sh $WEBUI_JOB start $jobId $action ${RootShell.quote(arg)}"
        }
        val start = Shell.run(startCmd, 5_000L)
        if (!start.ok) {
            return@withContext ActionResult(false, AppDataParsers.friendlyError(start.error))
        }

        val deadline = System.currentTimeMillis() + timeoutMs
        var lastLog = ""
        while (System.currentTimeMillis() < deadline) {
            delay(650L)
            val poll = Shell.run("sh $WEBUI_JOB poll $jobId", 4_000L)
            if (!poll.ok) continue
            val text = poll.stdout
            val doneIdx = text.lastIndexOf("\nJOB_DONE=")
            val invalidIdx = text.lastIndexOf("JOB_INVALID=")
            val cleanLog = when {
                doneIdx >= 0 -> text.substring(0, doneIdx).trim()
                invalidIdx >= 0 -> text.substring(0, invalidIdx).trim()
                else -> text.trim()
            }
            if (cleanLog.isNotEmpty() && cleanLog != lastLog) {
                lastLog = cleanLog
                onLog(cleanLog)
            }
            if (doneIdx >= 0) {
                val code = text.substring(doneIdx + "\nJOB_DONE=".length).trim().toIntOrNull() ?: 1
                return@withContext if (code == 0) {
                    ActionResult(true, successMsg)
                } else {
                    val lastLine = cleanLog.lineSequence().lastOrNull { it.isNotBlank() }.orEmpty()
                    ActionResult(false, AppDataParsers.friendlyError(lastLine.ifEmpty { "任务执行失败（退出码 $code）" }))
                }
            }
            if (invalidIdx >= 0) {
                return@withContext ActionResult(false, "后台任务意外中断，请重试")
            }
        }
        ActionResult(false, "任务等待超时，请在「运行日志」查看最新状态")
    }
}

private const val MODULE_DIR = "/data/adb/modules/bindhosts_personal"
private const val BINDHOSTS_SCRIPT = "$MODULE_DIR/bindhosts.sh"
private const val WEBUI_CONFIG = "$MODULE_DIR/webui-config.sh"
private const val WEBUI_JOB = "$MODULE_DIR/webui-job.sh"
private const val CURL = "/data/adb/adblockpro/bin/curl"
private const val CURL_ARGS =
    "--unix-socket /data/adb/adblockpro/run/abp-dns.sock --max-time 2 -fsS"
private const val API = "http://localhost/api/v1"
private fun parseModulePropVersion(raw: String): Pair<String, Int>? {
    var version = ""
    var code = 0
    for (line in raw.lineSequence()) {
        val trimmed = line.trim()
        when {
            trimmed.startsWith("version=") && version.isEmpty() -> {
                version = trimmed.removePrefix("version=").trim()
            }
            trimmed.startsWith("versionCode=") && code <= 0 -> {
                code = trimmed.removePrefix("versionCode=").trim().toIntOrNull()?.takeIf { it > 0 } ?: 0
            }
        }
    }
    return if (code > 0) version.ifBlank { "unknown" } to code else null
}

private data class NoticeCacheSnapshot(
    val enabled: Boolean?,
    val dismissed: Set<String>,
    val feedJson: String?,
    val fetchedAtMs: Long,
)

private const val CATALOG_CACHE_TTL_MS = 10 * 60 * 1_000L
private const val NOTICE_CACHE_TTL_MS = 10 * 60 * 1_000L
private const val CORE_STATUS_FALLBACK_CMD = "$CURL $CURL_ARGS $API/status"
private const val EXTENDED_MODULE_STATUS_CMD =
    "sh $BINDHOSTS_SCRIPT --status 2>/dev/null || exit 1; " +
        "grep -E '^(enable_ipv6_dns|block_ipv6_dns|block_httpdns|block_dot_853|sni_block|notice_enabled|per_app_tproxy)=' " +
        "/data/adb/adblockpro/settings.conf 2>/dev/null || true; " +
        "grep -E '^(version|versionCode)=' $MODULE_DIR/module.prop 2>/dev/null || true; " +
        "printf 'notice_dismissed='; tr '\\n' ',' < /data/adb/adblockpro/notice/dismissed 2>/dev/null || true; echo; " +
        "md=$MODULE_DIR; " +
        "if [ -d /data/adb/modules_update/bindhosts_personal ] && " +
        "[ ! -f /data/adb/modules_update/bindhosts_personal/remove ] && " +
        "[ ! -f /data/adb/modules_update/bindhosts_personal/disable ]; then " +
        "md=/data/adb/modules_update/bindhosts_personal; fi; " +
        "if [ -s \"\$md/scripts/install-companion.sh\" ] && " +
        "{ [ -s \"\$md/AdBlock-Pro.apk\" ] || [ -s \"\$md/bin/companion.apk\" ]; }; then " +
        "bv=\$(cat \"\$md/companion.version\" 2>/dev/null | tr -d ' \\r\\n'); " +
        "case \"\$bv\" in ''|*[!0-9]*) ;; *) " +
        "printf 'bundled_companion_version=%s\\nbundled_companion_script=%s\\n' \"\$bv\" \"\$md/scripts/install-companion.sh\" ;; esac; " +
        "fi; true"
