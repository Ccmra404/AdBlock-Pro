package com.ccmra.adblockpro.ui.screens

import com.ccmra.adblockpro.data.ActiveSubscription
import java.text.NumberFormat
import java.util.Locale

enum class RuleHealthKind {
    BROKEN,
    HIGH_OVERLAP,
    ZERO_HIT,
}

data class RuleHealthFinding(
    val subscription: ActiveSubscription,
    val kind: RuleHealthKind,
    val title: String,
    val detail: String,
    val canDisable: Boolean,
)

private const val HIGH_OVERLAP_MIN_DUPLICATES = 500
private const val ZERO_HIT_MIN_WEEKLY_TOTAL = 50L

/**
 * Inspects active subscriptions using already-loaded duplicate counts and weekly
 * hit counts (zero extra `su`, zero `%` metrics) to surface broken, heavily
 * overlapping, or weekly zero-hit blocklists.
 */
fun auditRuleHealth(
    subscriptions: List<ActiveSubscription>,
    filterHits: Map<String, Long>,
): List<RuleHealthFinding> {
    if (subscriptions.isEmpty()) return emptyList()
    val fmt = NumberFormat.getIntegerInstance(Locale.CHINA)
    val totalWeeklyHits = filterHits.values.sum()
    val findings = ArrayList<RuleHealthFinding>()

    for (sub in subscriptions) {
        if (!sub.enabled) continue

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
