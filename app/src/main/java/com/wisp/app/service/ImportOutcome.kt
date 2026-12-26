package com.wisp.app.service

import com.wisp.core.model.Codes
import com.wisp.core.model.Diagnostic

/**
 * Grouped resource result for the simplified import report (PRD §3.3 C).
 * Failures are merged per source: [reusedCache] means old cache was kept, otherwise the
 * dependent rules were skipped and [impact] explains what changes at runtime.
 */
data class ResourceIssue(
    val key: String,
    val kind: String,
    /** Human-readable source label, e.g. "geosite-cn". */
    val label: String,
    val reusedCache: Boolean,
    val impact: String,
) {
    /** The geosite-cn rule-set is the domestic direct-DNS exception in rule mode. */
    val isDomesticDns: Boolean get() = kind == "geosite" && key == "cn"
}

/** Result of the commit/apply step, recorded separately from download and validation. */
data class ApplyResult(
    val applied: Boolean,
    val running: Boolean = false,
    val message: String? = null,
    val code: String? = null,
)

/**
 * Separate record of the three import stages (PRD §3.3 C "下载、校验、应用分开记录"):
 * [downloaded] = the source content was fetched/read, [validated] = parsing and kernel check passed,
 * [applied] = the revision was written to the index (and applied to a running session if any).
 */
data class ImportStages(
    val downloaded: Boolean,
    val validated: Boolean,
    val applied: Boolean,
)

/**
 * Everything the UI needs to render the import/update result sheet and the profile card
 * without re-parsing diagnostics. [report] keeps the original machine diagnostics.
 */
data class ImportOutcome(
    val report: com.wisp.core.model.ImportReport,
    /** Profile name after a successful commit, null when nothing was stored. */
    val profileName: String? = null,
    val isCurrent: Boolean = false,
    val isSubscription: Boolean = false,
    val autoAddedGroups: Boolean = false,
    val autoAddedMatch: Boolean = false,
    val resourceIssues: List<ResourceIssue> = emptyList(),
    val apply: ApplyResult? = null,
    /** True when the downloaded subscription content produced no change (no reload happened). */
    val unchanged: Boolean = false,
    /** Download / validate / apply breakdown for the result sheet; null for pure mapper output. */
    val stages: ImportStages? = null,
) {
    val ok: Boolean get() = report.ok
    val hasDomesticDnsIssue: Boolean get() = resourceIssues.any { it.isDomesticDns }
}

/** Maps import diagnostics to the grouped, user-facing view (PRD §3.3 C). */
object ImportOutcomeMapper {
    const val KIND_GEOSITE = "geosite"
    const val KIND_GEOIP = "geoip"
    const val KIND_RULESET = "ruleset"
    const val KIND_PROVIDER = "provider"

    private val resourceWhere = Regex("^resources\\.(geosite|geoip|ruleset)\\.(.+)$")
    private val providerWhere = Regex("^proxy-providers\\.(.+)$")

    private val downloadCodes = setOf(
        Codes.E_SUB_001, Codes.E_SUB_002, Codes.E_SUB_003, Codes.E_SUB_004, Codes.E_SUB_005, Codes.E_SUB_AUTH,
    )
    private val subValidationCodes = setOf(
        Codes.E_SUB_EXPIRED, Codes.E_SUB_EXHAUSTED, Codes.E_SUB_EMPTY_NODES, Codes.E_SUB_FILTERED, Codes.E_SUB_HTML, Codes.E_SUB_SERVER_MSG,
    )

    /**
     * Splits the report into the three PRD stages so a failure tells the user where it stopped:
     * fetch/read (下载) → parse, normalize and kernel check (校验) → write revision / apply to the
     * running session (应用). Pure function so the classification is unit-tested.
     */
    fun stagesOf(report: com.wisp.core.model.ImportReport): ImportStages {
        val errors = report.errors
        val downloaded = errors.none { it.code in downloadCodes || (it.code == Codes.E_IMPORT_001 && it.where == "file") }
        if (!downloaded) return ImportStages(downloaded = false, validated = false, applied = false)
        val validateFailed = errors.any {
            it.code == Codes.E_CORE_002 || it.code.startsWith("E-VALIDATE") ||
                it.code in subValidationCodes ||
                (it.code == Codes.E_IMPORT_001 && it.where != "file") ||
                (it.code == Codes.E_IMPORT_002)
        }
        val validated = report.ok || !validateFailed
        return ImportStages(downloaded = true, validated = validated, applied = report.ok && !report.pendingConfirmation)
    }

    fun map(report: com.wisp.core.model.ImportReport): ImportOutcome {
        val groups = report.warnings.any { it.code == Codes.W_IMPORT_GROUP_ADDED }
        val match = report.warnings.any { it.code == Codes.W_IMPORT_MATCH_ADDED }
        val issues = mutableListOf<ResourceIssue>()
        val seen = mutableSetOf<String>()
        for (d in (report.errors + report.warnings)) {
            val resource = parseResource(d)
            if (resource != null) {
                if (seen.add("${resource.kind}|${resource.key}")) issues += resource
                continue
            }
            val provider = providerWhere.matchEntire(d.where)
            if (provider != null) {
                val key = provider.groupValues[1]
                if (seen.add("$KIND_PROVIDER|$key")) {
                    issues += ResourceIssue(
                        key = key,
                        kind = KIND_PROVIDER,
                        label = key,
                        reusedCache = false,
                        impact = "依赖该节点来源的策略组可能为空，相关规则会跳过。",
                    )
                }
            }
        }
        return ImportOutcome(
            report = report,
            autoAddedGroups = groups,
            autoAddedMatch = match,
            resourceIssues = issues,
            stages = stagesOf(report),
        )
    }

    private fun parseResource(d: Diagnostic): ResourceIssue? {
        if (d.code != Codes.W_IMPORT_RESOURCE_SKIPPED &&
            d.code != Codes.W_IMPORT_RESOURCE_CACHED &&
            d.code != Codes.W_COMPILE_RESOURCE_MISSING &&
            d.code != Codes.W_COMPILE_GEOSITE_CN_MISSING
        ) return null
        val m = resourceWhere.matchEntire(d.where)
        val kind: String
        val key: String
        if (m != null) {
            kind = m.groupValues[1]
            key = m.groupValues[2]
        } else if (d.code == Codes.W_COMPILE_GEOSITE_CN_MISSING) {
            kind = KIND_GEOSITE
            key = "cn"
        } else {
            return null
        }
        val reused = d.code == Codes.W_IMPORT_RESOURCE_CACHED
        return ResourceIssue(
            key = key,
            kind = kind,
            label = resourceLabel(kind, key),
            reusedCache = reused,
            impact = impactFor(kind, key, reused),
        )
    }

    fun resourceLabel(kind: String, key: String): String = when (kind) {
        KIND_GEOSITE -> "geosite-$key"
        KIND_GEOIP -> "geoip-$key"
        KIND_RULESET -> "规则集 $key"
        else -> key
    }

    fun impactFor(kind: String, key: String, reusedCache: Boolean): String {
        if (reusedCache) return "本次更新失败，已沿用本机缓存；相关规则继续按缓存内容生效。"
        return when {
            kind == KIND_GEOSITE && key == "cn" ->
                "规则模式下，国内域名暂按默认方式解析（不再享受直连解析例外）。"
            kind == KIND_GEOSITE -> "使用 geosite-$key 的规则已跳过，相关域名不再按该列表匹配。"
            kind == KIND_GEOIP -> "使用 geoip-$key 的规则已跳过，相关 IP 不再按该列表匹配。"
            kind == KIND_RULESET -> "引用该规则集的分流规则已跳过，相关流量按后续规则处理。"
            else -> "依赖它的规则在编译时跳过，实际走向可能改变。"
        }
    }
}
