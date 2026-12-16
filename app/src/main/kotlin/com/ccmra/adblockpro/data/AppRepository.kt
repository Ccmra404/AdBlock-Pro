package com.ccmra.adblockpro.data

import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.Base64
import com.ccmra.adblockpro.web.RootShell
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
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
) {

    suspend fun loadSnapshot(): Snapshot = withContext(io) {
        val moduleResult = Shell.run(EXTENDED_MODULE_STATUS_CMD, 4_500L)
        val module = moduleResult.stdout.takeIf { moduleResult.ok }?.let(ModuleStatusParser::parse)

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

    suspend fun loadQueryLogEnabled(): Boolean? = withContext(io) {
        val res = Shell.run("$CURL $CURL_ARGS http://localhost/control/querylog_config", 2_500L)
        if (!res.ok) return@withContext null
        Regex("\"enabled\"\\s*:\\s*(true|false)").find(res.stdout)?.groupValues?.get(1)?.toBoolean()
    }

    suspend fun setQueryLogEnabled(enabled: Boolean): ActionResult = withContext(io) {
        val body = """{"enabled":$enabled}"""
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

    suspend fun loadQueryLog(uid: Int? = null, limit: Int = 200): QueryLogResult = withContext(io) {
        val res = appControl.fetchQueryLog(uid = uid, limit = limit)
        if (res.ok) return@withContext res
        if (res.transportUnavailable) {
            val query = buildString {
                if (uid != null) append("uid=").append(uid).append('&')
                append("limit=").append(limit)
            }
            val fallback = Shell.run("$CURL $CURL_ARGS '$API/querylog?$query'", 3_000L)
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
        if (!result.ok) return@withContext RuleSourcesSnapshot()
        AppDataParsers.parseRuleSources(result.stdout)
    }

    /** Loads the online rule catalog (`webui-job.sh config rule-catalog [refresh]`). */
    suspend fun loadRuleCatalog(refresh: Boolean = false): Pair<RuleCatalog?, String?> = withContext(io) {
        val cmd = if (refresh) "sh $WEBUI_JOB config rule-catalog refresh" else "sh $WEBUI_JOB config rule-catalog"
        val res = Shell.run(cmd, if (refresh) 20_000L else 6_000L)
        if (!res.ok) {
            return@withContext null to AppDataParsers.friendlyError(res.error.ifBlank { "读取推荐规则目录失败" })
        }
        val parsed = AppDataParsers.parseRuleCatalog(res.stdout)
        if (parsed == null) {
            null to "推荐目录格式无效，请稍后刷新重试"
        } else {
            parsed to null
        }
    }

    suspend fun toggleSubscription(sub: ActiveSubscription, enabled: Boolean): ActionResult = withContext(io) {
        val syncArg = if (sub.sourceUrl.startsWith("https://")) " ${RootShell.quote(sub.sourceUrl)}" else ""
        val cmd = "sh $WEBUI_JOB config subscription-set ${RootShell.quote(sub.url)} ${sub.listType} enabled $enabled$syncArg"
        val res = Shell.run(cmd, 10_000L)
        if (res.ok) ActionResult(true, if (enabled) "已启用「${sub.name}」" else "已停用「${sub.name}」")
        else ActionResult(false, AppDataParsers.friendlyError(res.error))
    }

    suspend fun renameSubscription(sub: ActiveSubscription, newName: String): ActionResult = withContext(io) {
        val clean = newName.trim()
        if (clean.isEmpty()) return@withContext ActionResult(false, "名称不能为空")
        val syncArg = if (sub.sourceUrl.startsWith("https://")) " ${RootShell.quote(sub.sourceUrl)}" else ""
        val cmd = "sh $WEBUI_JOB config subscription-set ${RootShell.quote(sub.url)} ${sub.listType} name ${RootShell.quote(clean)}$syncArg"
        val res = Shell.run(cmd, 10_000L)
        if (res.ok) ActionResult(true, "已改名为「$clean」")
        else ActionResult(false, AppDataParsers.friendlyError(res.error))
    }

    suspend fun removeSubscription(sub: ActiveSubscription): ActionResult = withContext(io) {
        val syncArg = if (sub.sourceUrl.startsWith("https://")) " ${RootShell.quote(sub.sourceUrl)}" else ""
        val cmd = "sh $WEBUI_JOB config subscription-remove ${RootShell.quote(sub.url)} ${sub.listType}$syncArg"
        val res = Shell.run(cmd, 10_000L)
        if (res.ok) ActionResult(true, "已移除「${sub.name}」")
        else ActionResult(false, AppDataParsers.friendlyError(res.error))
    }

    suspend fun addCustomSource(url: String, name: String): ActionResult = withContext(io) {
        val trimmedUrl = url.trim()
        val trimmedName = name.trim()
        if (!trimmedUrl.startsWith("https://")) {
            return@withContext ActionResult(false, "订阅地址需以 https:// 开头")
        }
        if (trimmedName.isEmpty()) {
            return@withContext ActionResult(false, "请填写订阅名称")
        }
        val eventId = System.currentTimeMillis().toString()
        val res = Shell.run(
            "sh $WEBUI_JOB config add-source ${RootShell.quote(trimmedUrl)} ${RootShell.quote(trimmedName)} $eventId",
            8_000L,
        )
        if (res.ok) ActionResult(true, "已加入「$trimmedName」，点击「全部更新」下载并生效")
        else ActionResult(false, AppDataParsers.friendlyError(res.error))
    }

    suspend fun checkDomain(rawDomain: String): DomainCheckResult = withContext(io) {
        val domain = AppDataParsers.normalizeDomain(rawDomain)
        if (!AppDataParsers.isValidDomain(domain)) {
            return@withContext DomainCheckResult(domain, false, "域名格式无效", "请输入完整域名，例如 ads.example.com")
        }
        val res = Shell.run("sh $BINDHOSTS_SCRIPT --check-domain ${RootShell.quote(domain)}", 6_000L)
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

    suspend fun runObservationJob(
        durationSec: Int,
        packageName: String,
        sniEnabled: Boolean,
        onStatus: (String) -> Unit,
    ): Pair<List<ObservationDomain>, String?> = withContext(io) {
        val jobId = System.currentTimeMillis().toString()
        if (sniEnabled) {
            appControl.request("POST", "/api/v1/sni-observe", """{"enabled":true}""")
        }
        val start = Shell.run(
            "sh $WEBUI_JOB start $jobId --observe $durationSec ${RootShell.quote(packageName)}",
            6_000L,
        )
        if (!start.ok) {
            return@withContext emptyList<ObservationDomain>() to AppDataParsers.friendlyError(start.error)
        }
        val deadline = System.currentTimeMillis() + (durationSec + 25) * 1000L
        while (System.currentTimeMillis() < deadline) {
            delay(800L)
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
            if (cleanLog.isNotEmpty()) onStatus(cleanLog.lineSequence().lastOrNull().orEmpty())
            if (doneIdx >= 0) {
                val code = text.substring(doneIdx + "\nJOB_DONE=".length).trim().toIntOrNull() ?: 1
                if (code != 0) {
                    return@withContext emptyList<ObservationDomain>() to "观察未完成（退出码 $code），请检查目标应用与 DNS 核心"
                }
                val result = Shell.run("sh $WEBUI_JOB observe-result $jobId", 5_000L)
                if (!result.ok) {
                    return@withContext emptyList<ObservationDomain>() to AppDataParsers.friendlyError(result.error)
                }
                val domains = AppDataParsers.parseObservationResult(result.stdout)
                return@withContext domains to null
            }
            if (invalidIdx >= 0) {
                return@withContext emptyList<ObservationDomain>() to "观察任务意外中断，请重试"
            }
        }
        emptyList<ObservationDomain>() to "等待观察结果超时，请重试"
    }

    suspend fun loadPersonalLists(): Pair<List<String>, List<String>> = withContext(io) {
        val black = Shell.run("sh $WEBUI_CONFIG list-blacklist", 3_000L)
        val white = Shell.run("sh $WEBUI_CONFIG list-whitelist", 3_000L)
        AppDataParsers.parseDomainList(black.stdout) to AppDataParsers.parseDomainList(white.stdout)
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
                runJobSync("--apply-personal", "", "已应用个人名单", 15_000L)
            }
            ActionResult(true, "已移除 $clean")
        }

    suspend fun importPersonalText(targetBlock: Boolean, rawText: String): ActionResult = withContext(io) {
        if (rawText.isBlank()) return@withContext ActionResult(false, "请先粘贴要导入的规则文本")
        val target = if (targetBlock) "block" else "allow"
        val encoded = Base64.encodeToString(rawText.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val eventId = System.currentTimeMillis().toString()
        val res = Shell.run("sh $WEBUI_JOB config import-personal $target $encoded $eventId", 15_000L)
        if (!res.ok) return@withContext ActionResult(false, AppDataParsers.friendlyError(res.error))
        runJobSync("--apply-personal", "", "已应用个人名单", 15_000L)
        val summaryLine = res.stdout.lineSequence().lastOrNull { it.isNotBlank() }?.trim() ?: "个人规则已导入并生效"
        ActionResult(true, summaryLine)
    }

    suspend fun exportPersonalRules(): ActionResult = withContext(io) {
        val eventId = System.currentTimeMillis().toString()
        val res = Shell.run("sh $WEBUI_JOB config export-rules local $eventId", 8_000L)
        if (res.ok) ActionResult(true, "已导出至 Download/AdBlock Pro")
        else ActionResult(false, AppDataParsers.friendlyError(res.error))
    }

    suspend fun loadSharedRules(): List<String> = withContext(io) {
        val res = Shell.run("sh $WEBUI_JOB config shared-rules", 4_000L)
        if (!res.ok) return@withContext emptyList()
        AppDataParsers.parseDomainList(res.stdout)
    }

    suspend fun syncSharedRules(): ActionResult = runJobSync(
        action = "--sync-shared",
        arg = "",
        successMsg = "共享抓包规则已同步并应用",
        timeoutMs = 30_000L,
    )

    // ---- DNS Policy, Diagnostics, Notices, Update & Logs ----

    suspend fun loadDnsPolicy(httpdnsBlocked: Boolean): DnsPolicyInfo = withContext(io) {
        val res = Shell.run("sh $BINDHOSTS_SCRIPT --dns-policy-info", 4_000L)
        if (!res.ok) return@withContext DnsPolicyInfo(available = false, blockHttpDns = httpdnsBlocked)
        AppDataParsers.parseDnsPolicy(res.stdout, httpdnsBlocked = httpdnsBlocked)
    }

    suspend fun saveDnsPolicy(policy: DnsPolicyInfo, previousHttpDns: Boolean): ActionResult = withContext(io) {
        val payload = "${policy.blockMode}:${if (policy.optimisticCache) "on" else "off"}:" +
            "${if (policy.blockDohCanary) "on" else "off"}:${if (policy.blockDot853) "on" else "off"}"
        val main = runJobSync("--dns-policy", payload, "拦截与缓存策略已保存", 20_000L)
        if (!main.ok) return@withContext main
        if (policy.blockHttpDns != previousHttpDns) {
            val h = setHttpDns(policy.blockHttpDns)
            if (!h.ok) return@withContext h
        }
        ActionResult(true, "拦截与缓存策略已保存并生效")
    }

    suspend fun runDiagnoseWithProgress(onLog: (String) -> Unit): ActionResult =
        runJobWithPolling("--diagnose", "", "环境诊断完成", 45_000L, onLog)

    suspend fun loadNotices(forceRefresh: Boolean = false): List<NoticeItem> = withContext(io) {
        val sub = if (forceRefresh) "refresh" else "list"
        val res = Shell.run("sh $NOTICE_SCRIPT $sub", if (forceRefresh) 10_000L else 4_000L)
        if (!res.ok) return@withContext emptyList()
        AppDataParsers.parseNotices(res.stdout)
    }

    suspend fun dismissNotice(id: String): List<NoticeItem> = withContext(io) {
        if (id.isBlank()) return@withContext emptyList()
        val res = Shell.run("sh $NOTICE_SCRIPT dismiss ${RootShell.quote(id)}", 4_000L)
        if (!res.ok) return@withContext emptyList()
        AppDataParsers.parseNotices(res.stdout)
    }

    suspend fun checkModuleUpdate(): UpdateCheckResult = withContext(io) {
        val res = Shell.run("sh $WEBUI_CONFIG check-update", 15_000L)
        val out = res.stdout.trim()
        if (!res.ok) {
            return@withContext UpdateCheckResult(
                ok = false,
                summary = AppDataParsers.friendlyError(res.error.ifBlank { out }),
                raw = out,
            )
        }
        val firstLine = out.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: "已完成更新检查"
        UpdateCheckResult(ok = true, summary = firstLine, raw = out)
    }

    suspend fun loadOperationLogs(): List<OperationLogEntry> = withContext(io) {
        val res = Shell.run("sh $WEBUI_JOB recent", 4_000L)
        if (!res.ok) return@withContext emptyList()
        AppDataParsers.parseOperationLogs(res.stdout)
    }

    suspend fun loadOperationLogDetail(id: String): String = withContext(io) {
        if (id.isEmpty() || !id.all { it.isDigit() }) return@withContext ""
        val res = Shell.run("sh $WEBUI_JOB detail $id", 4_000L)
        if (res.ok) res.stdout.trim() else AppDataParsers.friendlyError(res.error)
    }

    suspend fun loadRecentFullLogsText(): String = withContext(io) {
        val res = Shell.run("sh $WEBUI_JOB recent-full", 5_000L)
        if (res.ok) res.stdout.trim() else ""
    }

    suspend fun clearOperationLogs(): ActionResult = withContext(io) {
        val res = Shell.run("sh $WEBUI_JOB clear", 5_000L)
        if (res.ok) ActionResult(true, "已清空已完成日志")
        else ActionResult(false, AppDataParsers.friendlyError(res.error))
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
private const val NOTICE_SCRIPT = "$MODULE_DIR/scripts/notice.sh"
private const val CURL = "/data/adb/adblockpro/bin/curl"
private const val CURL_ARGS =
    "--unix-socket /data/adb/adblockpro/run/abp-dns.sock --max-time 2 -fsS"
private const val API = "http://localhost/api/v1"
private const val CORE_STATUS_FALLBACK_CMD = "$CURL $CURL_ARGS $API/status"
private const val EXTENDED_MODULE_STATUS_CMD =
    "sh $BINDHOSTS_SCRIPT --status 2>/dev/null; " +
        "grep -E '^(enable_ipv6_dns|block_ipv6_dns|block_httpdns|block_dot_853|notice_enabled|per_app_tproxy)=' " +
        "/data/adb/adblockpro/settings.conf 2>/dev/null"
