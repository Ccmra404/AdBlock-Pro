package com.ccmra.adblockpro.ui.screens

import com.ccmra.adblockpro.data.ActiveSubscription
import java.text.NumberFormat
import java.util.Locale

enum class RuleHealthKind {
    BROKEN,
    EXCESS_SUBSCRIPTIONS,
    HIGH_OVERLAP,
    ZERO_HIT,
}

data class RuleHealthFinding(
    val subscription: ActiveSubscription?,
    val kind: RuleHealthKind,
    val title: String,
    val detail: String,
    val canDisable: Boolean,
)

private const val EXCESS_BLOCK_SUBSCRIPTIONS_MIN = 5
private const val HIGH_OVERLAP_MIN_DUPLICATES = 500
private const val ZERO_HIT_MIN_WEEKLY_TOTAL = 50L

/**
 * Inspects active subscriptions using already-loaded duplicate counts and weekly
 * hit counts (zero extra `su`, zero `%` metrics) to surface broken, excessive,
 * heavily overlapping, or weekly zero-hit blocklists.
 */
fun auditRuleHealth(
    subscriptions: List<ActiveSubscription>,
    filterHits: Map<String, Long>,
): List<RuleHealthFinding> {
    if (subscriptions.isEmpty()) return emptyList()
    val fmt = NumberFormat.getIntegerInstance(Locale.CHINA)
    val totalWeeklyHits = filterHits.values.sum()
    val findings = ArrayList<RuleHealthFinding>()

    val enabledBlockSubs = subscriptions.filter { it.enabled && it.listType == "block" && it.status != "pending_remove" }
    if (enabledBlockSubs.size >= EXCESS_BLOCK_SUBSCRIPTIONS_MIN) {
        val totalDuplicates = enabledBlockSubs.sumOf { it.duplicateRules.coerceAtLeast(0) }
        val dupNote = if (totalDuplicates > 0) "（跨订阅已去重 ${fmt.format(totalDuplicates)} 条）" else ""
        findings += RuleHealthFinding(
            subscription = null,
            kind = RuleHealthKind.EXCESS_SUBSCRIPTIONS,
            title = "已启用 ${enabledBlockSubs.size} 个拦截订阅，误杀与内存风险偏高",
            detail = "建议保留 2–3 个主力规则并停用其余重叠订阅${dupNote}，避免常用应用图片或功能被叠加误伤",
            canDisable = false,
        )
    }

    for (sub in subscriptions) {
        if (!sub.enabled || sub.status == "pending_remove") continue

        if (sub.status == "cache_missing" || sub.status == "parse_error") {
            findings += RuleHealthFinding(
                subscription = sub,
                kind = RuleHealthKind.BROKEN,
                title = "${sub.name} 状态异常",
                detail = if (sub.status == "parse_error") {
                    "规则解析失败，建议点击上方「全部更新」重新拉取"
                } else {
                    "本地规则缓存缺失，建议点击上方「全部更新」补齐"
                },
                canDisable = false,
            )
            continue
        }

        if (sub.listType != "block") continue
        val effective = sub.rulesCount ?: 0

        if (sub.duplicateRules >= HIGH_OVERLAP_MIN_DUPLICATES && sub.duplicateRules >= effective) {
            findings += RuleHealthFinding(
                subscription = sub,
                kind = RuleHealthKind.HIGH_OVERLAP,
                title = "${sub.name} 重复规则偏多",
                detail = "有 ${fmt.format(sub.duplicateRules)} 条与其它订阅重复，净有效 ${fmt.format(effective)} 条，可按需停用以节省内存",
                canDisable = true,
            )
            continue
        }

        if (totalWeeklyHits >= ZERO_HIT_MIN_WEEKLY_TOTAL && effective > 0) {
            val hits = filterHits[sub.id.toString()] ?: 0L
            if (hits == 0L) {
                findings += RuleHealthFinding(
                    subscription = sub,
                    kind = RuleHealthKind.ZERO_HIT,
                    title = "${sub.name} 本周 0 次命中",
                    detail = "全机本周已有 ${fmt.format(totalWeeklyHits)} 次规则命中，若非定向补充订阅可按需精简",
                    canDisable = true,
                )
            }
        }
    }

    return findings.sortedBy { it.kind.ordinal }
}
