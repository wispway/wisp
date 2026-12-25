package com.wisp.app.feature.connections

import com.wisp.app.corebridge.CoreGroup
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.ConnectionUi
import com.wisp.core.compile.Compiler
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.PerAppMode
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Reserved
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.APP_FOLLOW
import com.wisp.core.policy.EffectivePolicy
import com.wisp.core.policy.PolicyCondition
import com.wisp.core.policy.PolicyEngine
import com.wisp.core.policy.PolicyLayer
import com.wisp.core.policy.PolicyTarget
import com.wisp.core.policy.PolicyTargetKind
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.Scheme

/**
 * Pure JVM domain helpers for v0.7.0 per-app connection aggregation, rule-hit translation,
 * and routing verification (PRD §3.9, CONTRACT §14). Zero Android dependencies.
 */

enum class HitLayer {
    AD,
    TEMPORARY,
    PERSONAL,
    APP_POLICY,
    SMART_APP,
    SCHEME_OR_ORIGINAL,
    GLOBAL,
    FINAL_FALLBACK,
    UNKNOWN,
}

data class RuleReason(
    val summary: String,
    val layer: HitLayer,
    val rawRule: String,
)

/** One event interpretation for both list filters and exit summaries. Unknown is kind 0. */
data class RecordedExit(val kind: Int, val label: String)

fun recordedExit(config: WispConfig?, conn: ConnectionUi): RecordedExit {
    val tags = listOf(conn.outbound) + conn.chain
    if (tags.any { it.equals("reject", ignoreCase = true) }) return RecordedExit(3, "拒绝")
    if (tags.any { it.equals("direct", ignoreCase = true) }) return RecordedExit(2, "直连")
    if (config != null) {
        for (tag in tags) {
            if (tag.isBlank()) continue
            val node = config.nodes.firstOrNull { it.id == tag } ?: continue
            return RecordedExit(1, node.name)
        }
    }
    return RecordedExit(0, "未知")
}

internal fun outboundKind(config: WispConfig?, conn: ConnectionUi): Int = recordedExit(config, conn).kind

/** Use this connection's event, never the current group selection: it may already have changed. */
internal fun resolveOutboundName(config: WispConfig?, conn: ConnectionUi): String = recordedExit(config, conn).label

internal fun displayRule(rule: String): String {
    val r = stripRuleAction(rule)
    val prefix = when {
        r.startsWith("package_name=") -> "应用 "
        r.startsWith("process_name=") -> "进程 "
        r.startsWith("ip_cidr=") -> "IP "
        r.startsWith("domain_suffix=") -> "域名后缀 "
        r.startsWith("domain_keyword=") -> "关键词 "
        r.startsWith("domain=") -> "域名 "
        else -> return r
    }
    return prefix + unwrapBrackets(r.substringAfter('='))
}

internal fun routeLine(config: WispConfig?, conn: ConnectionUi): String {
    val target = resolveOutboundName(config, conn)
    val rule = conn.rule.takeUnless { it.isBlank() || it == "未知" } ?: return target
    val label = when {
        rule.equals("match", ignoreCase = true) -> "MATCH"
        else -> displayRule(rule)
    }
    return "$label → $target"
}

private fun stripRuleAction(rule: String): String =
    rule.trim().substringBefore(" => ").trim()

private fun unwrapBrackets(raw: String): String {
    val t = raw.trim()
    return if (t.startsWith("[") && t.endsWith("]") && t.length >= 2) {
        t.substring(1, t.length - 1).trim()
    } else t
}

/**
 * Translates sing-box's raw matched rule string into a concise, human-readable reason using the
 * running [EffectivePolicy] and [WispConfig], so users can immediately see why a flow went where it did.
 */
fun translateRuleReason(
    conn: ConnectionUi,
    config: WispConfig?,
    appliedPolicy: EffectivePolicy?,
    activeMode: ProxyMode?,
    labels: Map<String, String> = emptyMap(),
): RuleReason {
    val raw = conn.rule.trim()
    val cleaned = stripRuleAction(raw)
    val lower = cleaned.lowercase()

    if (activeMode == ProxyMode.GLOBAL && (cleaned.isEmpty() || cleaned == "未知" || lower == "final" || lower == "match")) {
        return RuleReason("全局模式", HitLayer.GLOBAL, raw)
    }

    if (cleaned.contains(Compiler.POLICY_AD_BLOCK_TAG)) {
        return RuleReason("广告拦截", HitLayer.AD, raw)
    }
    if (cleaned.contains(Compiler.POLICY_DOMESTIC_DOMAINS_TAG)) {
        return RuleReason("智能分流 · 国内域名", HitLayer.SCHEME_OR_ORIGINAL, raw)
    }
    if (cleaned.contains(Compiler.POLICY_DOMESTIC_IPS_TAG)) {
        return RuleReason("智能分流 · 国内 IP", HitLayer.SCHEME_OR_ORIGINAL, raw)
    }

    if (lower.startsWith("package_name=")) {
        val pkg = unwrapBrackets(cleaned.substringAfter('=')).substringBefore(' ').trim()
        val entry = appliedPolicy?.entries?.firstOrNull { e ->
            val cond = e.condition
            cond is PolicyCondition.AppPackage && cond.packageName == pkg
        }
        return when (entry?.layer) {
            PolicyLayer.APP -> RuleReason("应用分流", HitLayer.APP_POLICY, raw)
            PolicyLayer.SCHEME -> RuleReason("智能分流 · 内置直连", HitLayer.SMART_APP, raw)
            else -> RuleReason("应用分流 · ${labels[pkg]?.takeIf { it.isNotBlank() } ?: pkg}", HitLayer.APP_POLICY, raw)
        }
    }

    if (lower.startsWith("rule_set=")) {
        val rsTag = unwrapBrackets(cleaned.substringAfter('=')).substringBefore(' ').trim()
        return when {
            rsTag == Compiler.POLICY_AD_BLOCK_TAG -> RuleReason("广告拦截", HitLayer.AD, raw)
            rsTag == Compiler.POLICY_DOMESTIC_DOMAINS_TAG -> RuleReason("智能分流 · 国内域名", HitLayer.SCHEME_OR_ORIGINAL, raw)
            rsTag == Compiler.POLICY_DOMESTIC_IPS_TAG -> RuleReason("智能分流 · 国内 IP", HitLayer.SCHEME_OR_ORIGINAL, raw)
            rsTag.startsWith("geosite-") -> RuleReason("GEOSITE ${rsTag.removePrefix("geosite-").uppercase()}", HitLayer.SCHEME_OR_ORIGINAL, raw)
            rsTag.startsWith("geoip-") -> RuleReason("GEOIP ${rsTag.removePrefix("geoip-").uppercase()}", HitLayer.SCHEME_OR_ORIGINAL, raw)
            else -> {
                val rsName = config?.ruleSets?.firstOrNull { it.id == rsTag }?.name?.takeIf { it.isNotBlank() } ?: rsTag
                RuleReason("规则集 · $rsName", HitLayer.SCHEME_OR_ORIGINAL, raw)
            }
        }
    }

    // Domain / IP rules: disambiguate temporary exception -> personal rule -> local network -> original.
    val keyValue = parseSimpleRuleField(cleaned)
    if (keyValue != null) {
        val (field, value) = keyValue
        val normalized = value.lowercase()
        val matchedEntry = appliedPolicy?.entries?.firstOrNull { entry ->
            when (val cond = entry.condition) {
                is PolicyCondition.DomainExact -> field == "domain" && cond.value.equals(normalized, ignoreCase = true)
                is PolicyCondition.DomainSuffix -> field == "domain_suffix" && cond.value.equals(normalized, ignoreCase = true)
                is PolicyCondition.DomainKeyword -> field == "domain_keyword" && cond.value.equals(normalized, ignoreCase = true)
                is PolicyCondition.IpCidr -> field == "ip_cidr" && cond.value.equals(normalized, ignoreCase = true)
                PolicyCondition.LocalNetwork -> field == "ip_cidr" && PolicyCondition.LocalNetwork.prefixes.any {
                    normalized.contains(it.text.lowercase())
                }
                else -> false
            }
        }
        if (matchedEntry != null) {
            return when (matchedEntry.layer) {
                PolicyLayer.TEMPORARY -> RuleReason("临时例外 · $value", HitLayer.TEMPORARY, raw)
                PolicyLayer.PERSONAL -> RuleReason("个人规则 · $value", HitLayer.PERSONAL, raw)
                PolicyLayer.SCHEME -> RuleReason(matchedEntry.source, HitLayer.SCHEME_OR_ORIGINAL, raw)
                else -> RuleReason(matchedEntry.source, HitLayer.SCHEME_OR_ORIGINAL, raw)
            }
        }
        if (field == "ip_cidr" && PolicyCondition.LocalNetwork.prefixes.any { normalized.contains(it.text.lowercase()) }) {
            return RuleReason("智能分流 · 本地网络", HitLayer.SCHEME_OR_ORIGINAL, raw)
        }
        return RuleReason(displayRule(cleaned), HitLayer.SCHEME_OR_ORIGINAL, raw)
    }

    if (cleaned.isEmpty() || cleaned == "未知" || lower == "final" || lower == "match") {
        if (activeMode == ProxyMode.RULE) {
            val summary = when (appliedPolicy?.scheme) {
                Scheme.SMART -> "智能分流 · 兜底"
                Scheme.PROXY_ONLY -> "仅指定代理 · 其余直连"
                Scheme.ORIGINAL -> "原配置 · 其他流量"
                else -> "默认兜底"
            }
            return RuleReason(summary, HitLayer.FINAL_FALLBACK, raw)
        }
        return RuleReason("未知", HitLayer.UNKNOWN, raw)
    }

    return RuleReason(displayRule(cleaned), HitLayer.SCHEME_OR_ORIGINAL, raw)
}

private fun parseSimpleRuleField(cleaned: String): Pair<String, String>? {
    // Handles forms like "domain=example.com" or "domain=[example.com] port=[443]"
    val firstToken = cleaned.substringBefore(' ').trim()
    val eq = firstToken.indexOf('=')
    if (eq <= 0) return null
    val key = firstToken.substring(0, eq).lowercase()
    if (key !in setOf("domain", "domain_suffix", "domain_keyword", "ip_cidr")) return null
    val value = unwrapBrackets(firstToken.substring(eq + 1))
    return if (value.isNotEmpty()) key to value else null
}

// --------------------------------------------------------------------------- Exit summary & aggregation

data class ExitSummary(
    val label: String,
    val isMixed: Boolean,
    val distinctExits: List<RecordedExit>,
    val hasUnknown: Boolean,
    val fromRecentOnly: Boolean = false,
) {
    val isEmpty: Boolean get() = distinctExits.isEmpty()
}

/**
 * Summarizes the recorded exits of a group of connections without guessing.
 * Single exit -> exact label; two distinct exits -> "混合 · A / B" so mixed anomalies are visible at a glance;
 * three or more -> "混合 · N 个出口". Unknown exits are never flattened into proxy or direct.
 */
fun summarizeExits(
    conns: List<ConnectionUi>,
    config: WispConfig?,
    fromRecentOnly: Boolean = false,
): ExitSummary {
    if (conns.isEmpty()) {
        return ExitSummary(
            label = "暂无连接",
            isMixed = false,
            distinctExits = emptyList(),
            hasUnknown = false,
            fromRecentOnly = fromRecentOnly,
        )
    }
    val counts = LinkedHashMap<RecordedExit, Int>()
    for (c in conns) {
        val exit = recordedExit(config, c)
        counts[exit] = (counts[exit] ?: 0) + 1
    }
    val ordered = counts.entries
        .sortedWith(compareByDescending<Map.Entry<RecordedExit, Int>> { it.value }.thenBy { it.key.kind }.thenBy { it.key.label })
        .map { it.key }
    val hasUnknown = ordered.any { it.kind == 0 }
    return when (ordered.size) {
        1 -> ExitSummary(ordered[0].label, isMixed = false, distinctExits = ordered, hasUnknown = hasUnknown, fromRecentOnly = fromRecentOnly)
        2 -> ExitSummary(
            label = "混合 · ${ordered[0].label} / ${ordered[1].label}",
            isMixed = true,
            distinctExits = ordered,
            hasUnknown = hasUnknown,
            fromRecentOnly = fromRecentOnly,
        )
        else -> ExitSummary(
            label = "混合 · ${ordered.size} 个出口",
            isMixed = true,
            distinctExits = ordered,
            hasUnknown = hasUnknown,
            fromRecentOnly = fromRecentOnly,
        )
    }
}

enum class AppBucketKind { SINGLE_APP, SHARED, UNKNOWN }

data class AppGroupSummary(
    val key: String,
    val kind: AppBucketKind,
    val packageName: String?,
    val label: String,
    val showPackageDisambiguator: Boolean,
    val activeCount: Int,
    val recentCount: Int,
    val exitSummary: ExitSummary,
    val configuredPolicyRaw: String?,
    val latestActivityMs: Long,
    val activeConnections: List<ConnectionUi>,
    val recentConnections: List<ConnectionUi>,
) {
    val editable: Boolean get() = kind == AppBucketKind.SINGLE_APP && !packageName.isNullOrBlank()
    val totalObserved: Int get() = activeCount + recentCount
}

/**
 * Aggregates current-session active and recent closed connections by unambiguous package identity
 * (CONTRACT §14.1):
 * - Single unique package -> first-class editable app bucket, keyed by packageName (distinguishes same-name apps).
 * - Multi-package shared UID -> separate SHARED bucket, never attributed to one app.
 * - Missing package evidence -> separate UNKNOWN bucket, never guessed.
 */
fun aggregateConnectionsByApp(
    active: List<ConnectionUi>,
    recentClosed: List<ConnectionUi>,
    config: WispConfig?,
    labels: Map<String, String>,
    appPolicies: Map<String, String>,
    appPolicyAppliedGen: Map<String, Int> = emptyMap(),
): List<AppGroupSummary> {
    data class Acc(
        val key: String,
        val kind: AppBucketKind,
        val packageName: String?,
        val activeList: MutableList<ConnectionUi> = mutableListOf(),
        val recentList: MutableList<ConnectionUi> = mutableListOf(),
    )

    val buckets = LinkedHashMap<String, Acc>()
    fun bucketFor(conn: ConnectionUi): Acc {
        val pkgs = conn.packageNames.filter { it.isNotBlank() }.distinct()
        return when (pkgs.size) {
            1 -> {
                val pkg = pkgs[0]
                buckets.getOrPut("app:$pkg") { Acc("app:$pkg", AppBucketKind.SINGLE_APP, pkg) }
            }
            0 -> buckets.getOrPut("unknown") { Acc("unknown", AppBucketKind.UNKNOWN, null) }
            else -> buckets.getOrPut("shared") { Acc("shared", AppBucketKind.SHARED, null) }
        }
    }

    for (c in active) bucketFor(c).activeList += c
    for (c in recentClosed) bucketFor(c).recentList += c

    // Detect duplicate display labels across distinct single-package apps so UI can disambiguate them.
    val labelCounts = HashMap<String, Int>()
    for (acc in buckets.values) {
        if (acc.kind == AppBucketKind.SINGLE_APP && acc.packageName != null) {
            val resolved = labels[acc.packageName]?.takeIf { it.isNotBlank() } ?: acc.packageName
            labelCounts[resolved] = (labelCounts[resolved] ?: 0) + 1
        }
    }

    return buckets.values.map { acc ->
        val label = when (acc.kind) {
            AppBucketKind.SINGLE_APP -> labels[acc.packageName]?.takeIf { it.isNotBlank() } ?: acc.packageName!!
            AppBucketKind.SHARED -> "系统与共享进程"
            AppBucketKind.UNKNOWN -> "未知来源"
        }
        val disambiguate = acc.kind == AppBucketKind.SINGLE_APP && (labelCounts[label] ?: 0) > 1
        val appliedGen = acc.packageName?.let { appPolicyAppliedGen[it] }
        val relevantActive = if (appliedGen != null) acc.activeList.filter { it.sessionGeneration >= appliedGen } else acc.activeList
        val relevantRecent = if (appliedGen != null) acc.recentList.filter { it.sessionGeneration >= appliedGen } else acc.recentList
        val summary = when {
            relevantActive.isNotEmpty() -> summarizeExits(relevantActive, config, fromRecentOnly = false)
            relevantRecent.isNotEmpty() -> summarizeExits(relevantRecent, config, fromRecentOnly = true)
            appliedGen != null -> ExitSummary("等待新连接", isMixed = false, distinctExits = emptyList(), hasUnknown = false, fromRecentOnly = true)
            else -> summarizeExits(emptyList(), config, fromRecentOnly = false)
        }
        val latest = (acc.activeList.maxOfOrNull { it.createdAtMs } ?: 0L)
            .coerceAtLeast(acc.recentList.maxOfOrNull { maxOf(it.closedAtMs, it.createdAtMs) } ?: 0L)
        AppGroupSummary(
            key = acc.key,
            kind = acc.kind,
            packageName = acc.packageName,
            label = label,
            showPackageDisambiguator = disambiguate,
            activeCount = relevantActive.size,
            recentCount = relevantRecent.size,
            exitSummary = summary,
            configuredPolicyRaw = acc.packageName?.let { appPolicies[it] },
            latestActivityMs = latest,
            activeConnections = acc.activeList,
            recentConnections = acc.recentList,
        )
    }
}

/**
 * Keeps row order stable across 1-second connection ticks so rows do not jump under the user's thumb.
 * Single-package apps come first (preserving previously seen keys in place, appending newcomers by
 * active count desc -> latest activity desc -> label), followed by SHARED and UNKNOWN buckets.
 */
fun stabilizeAppGroups(
    groups: List<AppGroupSummary>,
    seenOrder: List<String>,
): Pair<List<AppGroupSummary>, List<String>> {
    val rank = HashMap<String, Int>(seenOrder.size)
    seenOrder.forEachIndexed { idx, key -> rank[key] = idx }

    val apps = groups.filter { it.kind == AppBucketKind.SINGLE_APP }
    val orderedApps = apps.sortedWith(
        compareBy<AppGroupSummary> { if (it.activeCount > 0) 0 else 1 }
            .thenBy { rank[it.key] ?: Int.MAX_VALUE }
            .thenByDescending { it.activeCount }
            .thenByDescending { it.latestActivityMs }
            .thenBy { it.label.lowercase() }
            .thenBy { it.packageName.orEmpty() },
    )
    val others = groups.filter { it.kind != AppBucketKind.SINGLE_APP }
        .sortedBy { if (it.kind == AppBucketKind.SHARED) 0 else 1 }

    val nextSeen = LinkedHashSet<String>(seenOrder)
    orderedApps.forEach { nextSeen.add(it.key) }
    return (orderedApps + others) to nextSeen.toList()
}

/** Display filter for the aggregated app view (matches query and exit-kind without mutating state). */
fun filterAppGroups(
    groups: List<AppGroupSummary>,
    query: String,
    kindFilter: Int,
    config: WispConfig?,
): List<AppGroupSummary> {
    val q = query.trim()
    if (q.isEmpty() && kindFilter == 0) return groups
    return groups.filter { group ->
        val allConns = group.activeConnections + group.recentConnections
        val matchesKind = kindFilter == 0 || allConns.any { outboundKind(config, it) == kindFilter }
        val matchesQuery = q.isEmpty() ||
            group.label.contains(q, ignoreCase = true) ||
            (group.packageName?.contains(q, ignoreCase = true) == true) ||
            group.exitSummary.label.contains(q, ignoreCase = true) ||
            allConns.any { conn ->
                conn.destination.contains(q, ignoreCase = true) ||
                    conn.domain.contains(q, ignoreCase = true) ||
                    resolveOutboundName(config, conn).contains(q, ignoreCase = true)
            }
        matchesKind && matchesQuery
    }
}

// --------------------------------------------------------------------------- Routing verification

enum class RoutingIssueAction {
    RELOAD_POLICY,
    SWITCH_TO_RULE_MODE,
    OPEN_VPN_SCOPE,
    REPICK_TARGET,
}

data class RoutingIssue(
    val reason: String,
    val action: RoutingIssueAction? = null,
)

data class AppRoutingVerification(
    val configuredLabel: String,
    val effectiveLabel: String,
    val newExitSummary: ExitSummary,
    val postChangeConnections: List<ConnectionUi>,
    val preChangeConnections: List<ConnectionUi>,
    val awaitingNewConnections: Boolean,
    val inVpnScope: Boolean,
    val issue: RoutingIssue?,
) {
    val hasAnomaly: Boolean get() = issue != null
}

fun appPolicyDisplayLabel(
    config: WispConfig?,
    raw: String?,
    scheme: String? = null,
    packageName: String? = null,
): String {
    val norm = raw?.trim().orEmpty()
    if (norm.isEmpty() || norm == APP_FOLLOW) {
        if (Scheme.normalize(scheme) == Scheme.SMART && packageName != null && packageName in PolicyEngine.smartDirectApps) {
            return "跟随规则（智能直连）"
        }
        return "跟随规则"
    }
    return when {
        norm == Targets.DIRECT -> "直连"
        norm == Targets.REJECT -> "拒绝"
        norm == PolicyTargets.PROXY -> "默认代理"
        norm.startsWith("NODE:") -> config?.nodes?.firstOrNull { it.id == norm.removePrefix("NODE:") }?.name ?: "已失效节点"
        norm.startsWith("GROUP:") -> config?.groups?.firstOrNull { it.id == norm.removePrefix("GROUP:") }?.name ?: "已失效策略组"
        else -> PolicyEngine.targetLabel(config, PolicyEngine.targetForRaw(config ?: WispConfig(), norm))
    }
}

/**
 * Evaluates configured policy vs actual running kernel policy vs observed post-change connections
 * for a single app (PRD §3.9, CONTRACT §14).
 *
 * Normal, consistent states yield `issue = null` so the UI stays quiet; anomalies always carry a
 * single evidenced reason and, when possible, one actionable next step.
 */
fun verifyAppRouting(
    packageName: String,
    config: WispConfig?,
    configuredRaw: String?,
    scheme: String?,
    targetProfileId: String?,
    runningProfileId: String?,
    phase: ConnPhase,
    activeMode: ProxyMode?,
    selectedMode: ProxyMode,
    appliedPolicy: EffectivePolicy?,
    appliedEffective: EffectiveSettings?,
    desiredEffective: EffectiveSettings?,
    policyDirty: Boolean,
    appRoutingSupported: Boolean,
    appConnections: List<ConnectionUi>,
    appliedGen: Int?,
    kernelGroups: List<CoreGroup> = emptyList(),
    labels: Map<String, String> = emptyMap(),
): AppRoutingVerification {
    val normalizedRaw = configuredRaw?.trim()?.takeIf { it.isNotEmpty() && it != APP_FOLLOW }
    val effectiveScheme = appliedPolicy?.scheme ?: scheme
    val configuredLabel = appPolicyDisplayLabel(config, normalizedRaw, effectiveScheme, packageName)
    val isLive = phase == ConnPhase.CONNECTED && runningProfileId != null && runningProfileId == targetProfileId
    val mode = if (isLive) (activeMode ?: selectedMode) else selectedMode
    val effSettings = if (isLive) appliedEffective else desiredEffective
    val inVpnScope = when (effSettings?.perAppMode) {
        PerAppMode.ALLOW -> packageName in effSettings.allowPackages
        PerAppMode.DISALLOW -> packageName !in effSettings.disallowPackages
        else -> true
    }

    // Partition observed connections around the in-session reload generation so old flows never masquerade as new verification.
    val sortedConns = appConnections.sortedWith(
        compareByDescending<ConnectionUi> { it.isActive }
            .thenByDescending { it.createdAtMs },
    )
    val postChange = if (appliedGen != null) {
        sortedConns.filter { it.sessionGeneration >= appliedGen }
    } else sortedConns
    val preChange = if (appliedGen != null) {
        sortedConns.filter { it.sessionGeneration < appliedGen }
    } else emptyList()

    val postActive = postChange.filter { it.isActive }
    val newExitSummary = if (postActive.isNotEmpty()) {
        summarizeExits(postActive, config, fromRecentOnly = false)
    } else {
        summarizeExits(postChange, config, fromRecentOnly = postChange.isNotEmpty())
    }

    val appliedAppEntry = appliedPolicy?.entries?.firstOrNull { e ->
        val cond = e.condition
        e.layer == PolicyLayer.APP && cond is PolicyCondition.AppPackage && cond.packageName == packageName
    }
    val appliedSmartEntry = appliedPolicy?.entries?.firstOrNull { e ->
        val cond = e.condition
        e.layer == PolicyLayer.SCHEME && cond is PolicyCondition.AppPackage && cond.packageName == packageName
    }

    val expectedTarget: PolicyTarget? = when {
        normalizedRaw != null && config != null -> PolicyEngine.targetForRaw(config, normalizedRaw)
        normalizedRaw == Targets.DIRECT -> PolicyTarget.DIRECT
        normalizedRaw == Targets.REJECT -> PolicyTarget.REJECT
        normalizedRaw == PolicyTargets.PROXY -> PolicyTarget.PROXY
        normalizedRaw == null && appliedSmartEntry != null -> appliedSmartEntry.target
        else -> null
    }
    val configuredTargetMissing = normalizedRaw != null && config != null && when {
        normalizedRaw.startsWith("NODE:") -> config.nodes.none { it.id == normalizedRaw.removePrefix("NODE:") }
        normalizedRaw.startsWith("GROUP:") -> config.groups.none { it.id == normalizedRaw.removePrefix("GROUP:") }
        else -> false
    }

    val appliedMatchesConfigured: Boolean = when {
        !isLive || mode != ProxyMode.RULE || appliedPolicy == null -> false
        normalizedRaw == null -> appliedAppEntry == null
        configuredTargetMissing -> appliedAppEntry?.fallback == true
        else -> appliedAppEntry != null && appliedAppEntry.target == expectedTarget && !appliedAppEntry.fallback
    }

    val effectiveLabel: String = when {
        !appRoutingSupported -> "不支持（需 Android 10+）"
        phase != ConnPhase.CONNECTED -> "未连接"
        runningProfileId != targetProfileId -> "非当前运行配置"
        mode == ProxyMode.DIRECT -> "直连模式（未接管）"
        !inVpnScope -> "不经 VPN（始终直连）"
        mode == ProxyMode.GLOBAL -> "默认代理（全局模式）"
        appliedAppEntry != null -> {
            if (appliedAppEntry.fallback) "默认代理（原目标失效）"
            else PolicyEngine.targetLabel(config, appliedAppEntry.target)
        }
        appliedSmartEntry != null -> "跟随规则（智能直连）"
        else -> "跟随规则"
    }

    // Determine whether an evidenced anomaly exists. Keep healthy states completely silent (issue = null).
    val issue: RoutingIssue? = when {
        !appRoutingSupported && normalizedRaw != null ->
            RoutingIssue("Android 10 以下不支持应用分流", null)

        phase != ConnPhase.CONNECTED && normalizedRaw != null ->
            RoutingIssue("未连接，策略将在下次以规则模式连接后生效", null)

        isLive && mode == ProxyMode.DIRECT && normalizedRaw != null ->
            RoutingIssue("当前为直连模式，应用分流未生效", null)

        isLive && !inVpnScope && normalizedRaw != null && normalizedRaw != Targets.DIRECT ->
            RoutingIssue("该应用不在代理范围内，流量不经 Wisp", RoutingIssueAction.OPEN_VPN_SCOPE)

        isLive && mode == ProxyMode.GLOBAL && normalizedRaw != null ->
            RoutingIssue("当前为全局模式，应用分流未生效", RoutingIssueAction.SWITCH_TO_RULE_MODE)

        phase == ConnPhase.CONNECTED && runningProfileId != targetProfileId && normalizedRaw != null ->
            RoutingIssue("仅修改了非当前运行配置，切换后生效", null)

        isLive && mode == ProxyMode.RULE && inVpnScope && !appliedMatchesConfigured ->
            RoutingIssue("更改尚未应用到内核", RoutingIssueAction.RELOAD_POLICY)

        isLive && mode == ProxyMode.RULE && inVpnScope && (configuredTargetMissing || appliedAppEntry?.fallback == true) ->
            RoutingIssue("原指定出口已不存在，已回退到默认代理", RoutingIssueAction.REPICK_TARGET)

        isLive && mode == ProxyMode.RULE && inVpnScope && expectedTarget != null && postChange.isNotEmpty() ->
            detectPostChangeMismatch(
                expected = expectedTarget,
                postChange = postChange,
                config = config,
                appliedPolicy = appliedPolicy,
                activeMode = mode,
                kernelGroups = kernelGroups,
                labels = labels,
            )

        else -> null
    }

    val awaitingNew = isLive && mode == ProxyMode.RULE && inVpnScope && appliedMatchesConfigured &&
        appliedGen != null && postChange.isEmpty() && issue == null

    return AppRoutingVerification(
        configuredLabel = configuredLabel,
        effectiveLabel = effectiveLabel,
        newExitSummary = newExitSummary,
        postChangeConnections = postChange,
        preChangeConnections = preChange,
        awaitingNewConnections = awaitingNew,
        inVpnScope = inVpnScope,
        issue = issue,
    )
}

private fun detectPostChangeMismatch(
    expected: PolicyTarget,
    postChange: List<ConnectionUi>,
    config: WispConfig?,
    appliedPolicy: EffectivePolicy?,
    activeMode: ProxyMode,
    kernelGroups: List<CoreGroup>,
    labels: Map<String, String>,
): RoutingIssue? {
    val mismatched = postChange.filterNot { connMatchesExpectedTarget(it, expected, config, kernelGroups) }
    if (mismatched.isEmpty()) return null

    // Check whether a higher-priority rule layer explicitly captured the connection.
    for (conn in mismatched) {
        val reason = translateRuleReason(conn, config, appliedPolicy, activeMode, labels)
        if (reason.layer == HitLayer.AD || reason.layer == HitLayer.TEMPORARY || reason.layer == HitLayer.PERSONAL) {
            return RoutingIssue("部分新连接被「${reason.summary}」优先命中", null)
        }
    }
    return if (mismatched.all { outboundKind(config, it) == 0 }) {
        RoutingIssue("新连接出口尚未确认", null)
    } else {
        RoutingIssue("部分新连接实际出口与预期不一致", null)
    }
}

private fun connMatchesExpectedTarget(
    conn: ConnectionUi,
    expected: PolicyTarget,
    config: WispConfig?,
    kernelGroups: List<CoreGroup>,
): Boolean {
    val exit = recordedExit(config, conn)
    if (exit.kind == 0) return false
    val tags = listOf(conn.outbound) + conn.chain
    return when (expected.kind) {
        PolicyTargetKind.DIRECT -> exit.kind == 2
        PolicyTargetKind.REJECT -> exit.kind == 3
        PolicyTargetKind.DEFAULT_PROXY -> {
            val dp = config?.defaultProxy
            exit.kind == 1 && (dp == null || dp in tags || conn.outbound == dp || isUnderGroup(config, kernelGroups, dp, tags))
        }
        PolicyTargetKind.NODE -> {
            val id = expected.tag ?: return false
            id in tags
        }
        PolicyTargetKind.GROUP -> {
            val gid = expected.tag ?: return false
            if (gid in tags) return true
            isUnderGroup(config, kernelGroups, gid, tags)
        }
    }
}

private fun isUnderGroup(
    config: WispConfig?,
    kernelGroups: List<CoreGroup>,
    groupId: String,
    tags: List<String>,
): Boolean {
    if (config == null) return false
    val visited = HashSet<String>()
    val queue = ArrayDeque<String>()
    queue.add(groupId)
    while (queue.isNotEmpty()) {
        val cur = queue.removeFirst()
        if (!visited.add(cur)) continue
        if (cur in tags) return true
        val g = config.groups.firstOrNull { it.id == cur } ?: continue
        val selected = kernelGroups.firstOrNull { it.tag == cur }?.selected
        if (!selected.isNullOrBlank()) {
            if ((selected == Reserved.DIRECT_OUTBOUND || selected == Targets.DIRECT) &&
                tags.any { it.equals("direct", ignoreCase = true) }
            ) return true
            if (selected in tags) return true
        }
        for (m in g.members) {
            if (m == Targets.DIRECT && tags.any { it.equals("direct", ignoreCase = true) }) return true
            if (m in tags) return true
            if (config.groups.any { it.id == m }) queue.add(m)
        }
    }
    return false
}
