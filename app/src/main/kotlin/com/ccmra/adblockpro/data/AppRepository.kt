package com.ccmra.adblockpro.data

import android.content.Context
import android.content.pm.ApplicationInfo
import com.ccmra.adblockpro.web.RootShell
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Unified data repository for all five native tabs.
 *
 * Read-heavy core endpoints (`/api/v1/status`, `/api/v1/querylog`, filtering,
 * cache clear) go over the in-memory loopback Bearer client first (zero `su`
 * once warm) and fall back to `su` seamlessly. Module configuration, rule
 * sources, personal lists, notices and background jobs reuse the exact audited
 * shell scripts already shipped with the module.
 */
class AppRepository(
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val moduleClient: RootModuleClient = RootModuleClient(io = io),
    private val appControl: AppControlClient = AppControlClient.shared,
) {

    suspend fun loadSnapshot(): Snapshot = withContext(io) {
        val moduleResult = Shell.run(EXTENDED_MODULE_STATUS_CMD, 4_000L)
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
        val match = Regex("\"enabled\"\\s*:\\s*(true|false)").find(res.stdout)
        match?.groupValues?.get(1)?.toBoolean()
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
            val fallback = Shell.run(
                "$CURL $CURL_ARGS '$API/querylog?$query'",
                3_000L,
            )
            if (fallback.ok) {
                val payload = QueryLogParser.parsePayload(fallback.stdout)
                if (payload != null) {
                    return@withContext QueryLogResult(
                        ok = true,
                        entries = payload.entries,
                        oldest = payload.oldest,
                    )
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

    suspend fun setPerAppTproxy(enabled: Boolean): ActionResult = runJobSync(
        action = "--set-per-app-tproxy",
        arg = if (enabled) "on" else "off",
        successMsg = if (enabled) "分应用 TPROXY 已开启" else "分应用 TPROXY 已关闭",
        timeoutMs = 15_000L,
    )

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

    suspend fun loadRuleSources(): RuleSourcesSnapshot = withContext(io) {
        val result = Shell.run("sh $WEBUI_CONFIG list-sources", 4_000L)
        if (!result.ok) return@withContext RuleSourcesSnapshot()
        AppDataParsers.parseRuleSources(result.stdout)
    }

    suspend fun setBlockingMode(mode: String): ActionResult = withContext(io) {
        if (mode !in setOf("light", "balanced", "strict")) {
            return@withContext ActionResult(false, "无效的拦截模式")
        }
        val eventId = System.currentTimeMillis().toString()
        val res = Shell.run("sh $WEBUI_JOB config set-mode $mode $eventId", 8_000L)
        if (res.ok) ActionResult(true, "已切换模式，点击「立即更新规则」后生效")
        else ActionResult(false, AppDataParsers.friendlyError(res.error))
    }

    suspend fun setSourceEnabled(url: String, enabled: Boolean): ActionResult = withContext(io) {
        val state = if (enabled) "on" else "off"
        val eventId = System.currentTimeMillis().toString()
        val res = Shell.run(
            "sh $WEBUI_JOB config set-source ${RootShell.quote(url)} $state $eventId",
            8_000L,
        )
        if (res.ok) ActionResult(true, if (enabled) "已启用规则源" else "已停用规则源")
        else ActionResult(false, AppDataParsers.friendlyError(res.error))
    }

    suspend fun addCustomSource(url: String, name: String): ActionResult = withContext(io) {
        val trimmedUrl = url.trim()
        val trimmedName = name.trim()
        if (!trimmedUrl.startsWith("https://")) {
            return@withContext ActionResult(false, "规则源地址需以 https:// 开头")
        }
        if (trimmedName.isEmpty()) {
            return@withContext ActionResult(false, "请填写规则源名称")
        }
        val eventId = System.currentTimeMillis().toString()
        val res = Shell.run(
            "sh $WEBUI_JOB config add-source ${RootShell.quote(trimmedUrl)} ${RootShell.quote(trimmedName)} $eventId",
            8_000L,
        )
        if (res.ok) ActionResult(true, "已添加规则源「$trimmedName」")
        else ActionResult(false, AppDataParsers.friendlyError(res.error))
    }

    suspend fun removeSource(url: String): ActionResult = withContext(io) {
        val eventId = System.currentTimeMillis().toString()
        val res = Shell.run(
            "sh $WEBUI_JOB config remove-source ${RootShell.quote(url)} $eventId",
            8_000L,
        )
        if (res.ok) ActionResult(true, "已移除规则源")
        else ActionResult(false, AppDataParsers.friendlyError(res.error))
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
                return@withContext ActionResult(false, "域名格式无效，请输入如 ad.example.com")
            }
            val cmd = if (isBlock) "add-blacklist" else "add-whitelist"
            val eventId = System.currentTimeMillis().toString()
            val res = Shell.run("sh $WEBUI_JOB config $cmd ${RootShell.quote(domain)} $eventId", 8_000L)
            if (!res.ok) return@withContext ActionResult(false, AppDataParsers.friendlyError(res.error))
            if (applyNow) {
                val applied = runJobSync("--apply-personal", "", "已应用个人名单", 15_000L)
                if (!applied.ok) {
                    return@withContext ActionResult(true, "已保存 $domain（生效中：${applied.message}）")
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

    suspend fun updateRulesWithProgress(onLog: (String) -> Unit): ActionResult =
        runJobWithPolling("--update", "", "规则更新完成", 180_000L, onLog)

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

    suspend fun clearOperationLogs(): ActionResult = withContext(io) {
        val res = Shell.run("sh $WEBUI_JOB clear", 5_000L)
        if (res.ok) ActionResult(true, "已完成日志清理")
        else ActionResult(false, AppDataParsers.friendlyError(res.error))
    }

    suspend fun loadInstalledApps(context: Context): List<InstalledAppInfo> = withContext(io) {
        try {
            val pm = context.packageManager
            val byUid = LinkedHashMap<Int, InstalledAppInfo>()
            val apps = pm.getInstalledApplications(0)
            for (info in apps) {
                if (info.packageName == context.packageName) continue
                val isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                    (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                val label = try {
                    pm.getApplicationLabel(info).toString().trim().ifEmpty { info.packageName }
                } catch (_: Exception) {
                    info.packageName
                }
                val existing = byUid[info.uid]
                if (existing == null || (existing.isSystem && !isSystem)) {
                    byUid[info.uid] = InstalledAppInfo(
                        uid = info.uid,
                        packageName = info.packageName,
                        label = label,
                        isSystem = isSystem,
                    )
                }
            }
            byUid.values.sortedWith(compareBy<InstalledAppInfo> { it.isSystem }.thenBy { it.label.lowercase() })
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
