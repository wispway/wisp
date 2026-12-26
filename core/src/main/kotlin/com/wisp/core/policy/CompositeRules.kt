package com.wisp.core.policy

import kotlinx.serialization.Serializable

/** Logical combinator for composite routing rules (v1.11.0). */
@Serializable
enum class LogicalMode {
    AND,
    OR,
}

/** Supported kernel-reliable predicate kinds for composite rules (pure JVM, sing-box 1.14 compatible). */
object RulePredicateKind {
    const val DOMAIN = "DOMAIN"
    const val DOMAIN_SUFFIX = "DOMAIN_SUFFIX"
    const val DOMAIN_KEYWORD = "DOMAIN_KEYWORD"
    const val IP_CIDR = "IP_CIDR"
    const val PORT = "PORT"
    const val NETWORK = "NETWORK"
    const val PROTOCOL = "PROTOCOL"
    const val PACKAGE_NAME = "PACKAGE_NAME"
    const val RULE_SET = "RULE_SET"

    val ALL = setOf(
        DOMAIN, DOMAIN_SUFFIX, DOMAIN_KEYWORD, IP_CIDR,
        PORT, NETWORK, PROTOCOL, PACKAGE_NAME, RULE_SET,
    )

    val SUPPORTED_NETWORKS = setOf("tcp", "udp")
    val SUPPORTED_PROTOCOLS = setOf("http", "tls", "quic", "dns", "bittorrent", "ssh")

    fun label(kind: String): String = when (kind) {
        DOMAIN -> "精确域名"
        DOMAIN_SUFFIX -> "域名后缀"
        DOMAIN_KEYWORD -> "域名关键词"
        IP_CIDR -> "IP 网段"
        PORT -> "端口"
        NETWORK -> "传输协议"
        PROTOCOL -> "应用协议"
        PACKAGE_NAME -> "应用"
        RULE_SET -> "规则集"
        else -> kind
    }
}

/** Single atomic condition inside a [RuleConditionGroup]. */
@Serializable
data class RulePredicate(
    val kind: String,
    val value: String,
    val invert: Boolean = false,
)

/**
 * Composable boolean condition tree (AND / OR / NOT) capped at depth 2 for clarity & sing-box safety.
 * Compiles directly to sing-box default / logical route rules and evaluates with Kleene 3-valued logic.
 */
@Serializable
data class RuleConditionGroup(
    val mode: LogicalMode = LogicalMode.AND,
    val predicates: List<RulePredicate> = emptyList(),
    val subgroups: List<RuleConditionGroup> = emptyList(),
    val invert: Boolean = false,
) {
    val isEmpty: Boolean get() = predicates.isEmpty() && subgroups.isEmpty()
}

/** Kleene 3-valued logic result for offline/query evaluation when some request attributes are unknown. */
enum class TriState { TRUE, FALSE, UNKNOWN }

data class CompositeEvalContext(
    val isIp: Boolean,
    val domain: String,
    val ip: ByteArray?,
    val appPackage: String?,
    val port: Int?,
    val network: String?,
    val protocol: String?,
    val appRoutingSupported: Boolean = true,
    val ruleSetNames: Map<String, String> = emptyMap(),
)

object CompositeRuleHelper {
    const val MAX_DEPTH = 2
    private val DOMAIN_RE = Regex("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*$")

    /** Parses a single port ("443") or sing-box port_range ("8000:8080", ":3000", "4000:") into an inclusive IntRange. */
    fun parsePortRange(raw: String): IntRange? {
        val s = raw.trim()
        if (s.isEmpty()) return null
        if (':' !in s) {
            val p = s.toIntOrNull() ?: return null
            return if (p in 1..65535) p..p else null
        }
        val parts = s.split(':')
        if (parts.size != 2) return null
        val start = if (parts[0].isEmpty()) 0 else parts[0].toIntOrNull() ?: return null
        val end = if (parts[1].isEmpty()) 65535 else parts[1].toIntOrNull() ?: return null
        if (start !in 0..65535 || end !in 1..65535 || start > end) return null
        if (parts[0].isEmpty() && parts[1].isEmpty()) return null
        return start..end
    }

    /** Formats a normalized sing-box port or port_range value, returning null if invalid. */
    fun normalizePortSpec(raw: String): String? {
        val input = raw.trim()
        // A negative port must not become an open range (e.g. -80 -> :80).
        val s = if ('-' in input) {
            if (!input.matches(Regex("[0-9]+-[0-9]+"))) return null
            input.replace('-', ':')
        } else input
        val range = parsePortRange(s) ?: return null
        return if (range.first == range.last && ':' !in s) range.first.toString()
        else if (':' !in s) range.first.toString()
        else {
            val parts = s.split(':')
            val left = if (parts[0].isEmpty()) "" else parts[0].toInt().toString()
            val right = if (parts[1].isEmpty()) "" else parts[1].toInt().toString()
            "$left:$right"
        }
    }

    fun isPortRangeSpec(normalized: String): Boolean = ':' in normalized

    fun normalizePredicate(predicate: RulePredicate): RulePredicate? {
        val raw = predicate.value.trim()
        if (raw.isEmpty()) return null
        val normalized = when (predicate.kind) {
            RulePredicateKind.DOMAIN, RulePredicateKind.DOMAIN_SUFFIX -> {
                if (raw.startsWith('.') && predicate.kind == RulePredicateKind.DOMAIN_SUFFIX) return null
                val d = raw.lowercase().removePrefix("*.").trimEnd('.')
                if (d.isEmpty() || d.length > 253 || '/' in d || d.any { it.isWhitespace() } || !DOMAIN_RE.matches(d)) {
                    return null
                }
                d
            }
            RulePredicateKind.DOMAIN_KEYWORD -> {
                val kw = raw.lowercase()
                if (kw.any { it.isWhitespace() } || '/' in kw) return null
                kw
            }
            RulePredicateKind.IP_CIDR -> {
                if ('/' in raw) IpPrefix.parse(raw)?.text ?: return null
                else {
                    val bytes = parseIpAddress(raw) ?: return null
                    val bits = if (bytes.size == 4) 32 else 128
                    IpPrefix.parse("$raw/$bits")?.text ?: return null
                }
            }
            RulePredicateKind.PORT -> normalizePortSpec(raw) ?: return null
            RulePredicateKind.NETWORK -> raw.lowercase().takeIf { it in RulePredicateKind.SUPPORTED_NETWORKS } ?: return null
            RulePredicateKind.PROTOCOL -> raw.lowercase().takeIf { it in RulePredicateKind.SUPPORTED_PROTOCOLS } ?: return null
            RulePredicateKind.PACKAGE_NAME -> raw.takeIf { it.isNotEmpty() && !it.any(Char::isWhitespace) } ?: return null
            RulePredicateKind.RULE_SET -> raw.takeIf { it.isNotEmpty() && !it.any(Char::isWhitespace) } ?: return null
            else -> return null
        }
        return predicate.copy(value = normalized)
    }

    /** Validates structure, nesting depth, and every predicate; returns human error or null when valid. */
    fun validate(group: RuleConditionGroup, depth: Int = 1, maxDepth: Int = MAX_DEPTH): String? {
        if (depth > maxDepth) return "组合规则最多支持 $maxDepth 层嵌套"
        if (group.isEmpty) return "请至少添加一个匹配条件"
        for (p in group.predicates) {
            if (p.kind !in RulePredicateKind.ALL) return "不支持的条件类型「${p.kind}」"
            if (normalizePredicate(p) == null) return "${RulePredicateKind.label(p.kind)}「${p.value}」格式无效"
        }
        for (sub in group.subgroups) {
            validate(sub, depth + 1, maxDepth)?.let { return it }
        }
        return null
    }

    fun normalize(group: RuleConditionGroup): RuleConditionGroup? {
        if (validate(group) != null) return null
        val normPreds = group.predicates.mapNotNull(::normalizePredicate)
        val normSubs = group.subgroups.mapNotNull(::normalize)
        if (normPreds.isEmpty() && normSubs.isEmpty()) return null
        return group.copy(predicates = normPreds, subgroups = normSubs)
    }

    fun containsIpPredicate(group: RuleConditionGroup): Boolean =
        group.predicates.any { it.kind == RulePredicateKind.IP_CIDR } ||
            group.subgroups.any(::containsIpPredicate)

    fun containsAppPredicate(group: RuleConditionGroup): Boolean =
        group.predicates.any { it.kind == RulePredicateKind.PACKAGE_NAME } ||
            group.subgroups.any(::containsAppPredicate)

    fun referencedRuleSetIds(group: RuleConditionGroup): Set<String> = buildSet {
        fun walk(g: RuleConditionGroup) {
            g.predicates.forEach { if (it.kind == RulePredicateKind.RULE_SET) add(it.value) }
            g.subgroups.forEach(::walk)
        }
        walk(group)
    }

    fun predicateCount(group: RuleConditionGroup): Int =
        group.predicates.size + group.subgroups.sumOf(::predicateCount)

    fun canonicalSignature(group: RuleConditionGroup): String {
        val parts = (
            group.predicates.map { "${if (it.invert) "!" else ""}${it.kind}=${it.value}" } +
                group.subgroups.map { "(${canonicalSignature(it)})" }
            ).sorted()
        val body = parts.joinToString(if (group.mode == LogicalMode.AND) "&" else "|")
        return if (group.invert) "!($body)" else body
    }

    fun summarize(
        group: RuleConditionGroup,
        ruleSetName: (String) -> String = { it },
        appName: (String) -> String = { it },
    ): String {
        val joiner = if (group.mode == LogicalMode.AND) " 且 " else " 或 "
        val parts = buildList {
            group.predicates.forEach { p ->
                val base = when (p.kind) {
                    RulePredicateKind.DOMAIN -> p.value
                    RulePredicateKind.DOMAIN_SUFFIX -> p.value
                    RulePredicateKind.DOMAIN_KEYWORD -> "含 ${p.value}"
                    RulePredicateKind.IP_CIDR -> p.value
                    RulePredicateKind.PORT -> "端口 ${p.value}"
                    RulePredicateKind.NETWORK -> p.value.uppercase()
                    RulePredicateKind.PROTOCOL -> p.value.uppercase()
                    RulePredicateKind.PACKAGE_NAME -> appName(p.value)
                    RulePredicateKind.RULE_SET -> "规则集 ${ruleSetName(p.value)}"
                    else -> p.value
                }
                add(if (p.invert) "非 $base" else base)
            }
            group.subgroups.forEach { sub ->
                val text = summarize(sub, ruleSetName, appName)
                add(if (sub.predicates.size + sub.subgroups.size > 1) "($text)" else text)
            }
        }
        val joined = parts.joinToString(joiner)
        return if (group.invert) "非 ($joined)" else joined
    }

    /** Evaluates [group] using exact Kleene 3-valued logic so missing query attributes never cause false positives. */
    fun evaluate(group: RuleConditionGroup, ctx: CompositeEvalContext): Pair<TriState, List<String>> {
        val notes = mutableListOf<String>()
        val children = mutableListOf<TriState>()
        for (p in group.predicates) {
            val (raw, note) = evalPredicate(p, ctx)
            if (note != null) notes += note
            children += if (p.invert) negate(raw) else raw
        }
        for (sub in group.subgroups) {
            val (subState, subNotes) = evaluate(sub, ctx)
            notes += subNotes
            children += subState
        }
        val combined = when (group.mode) {
            LogicalMode.AND -> when {
                children.any { it == TriState.FALSE } -> TriState.FALSE
                children.all { it == TriState.TRUE } -> TriState.TRUE
                else -> TriState.UNKNOWN
            }
            LogicalMode.OR -> when {
                children.any { it == TriState.TRUE } -> TriState.TRUE
                children.all { it == TriState.FALSE } -> TriState.FALSE
                else -> TriState.UNKNOWN
            }
        }
        val finalState = if (group.invert) negate(combined) else combined
        return finalState to if (finalState == TriState.UNKNOWN) notes.distinct() else emptyList()
    }

    private fun negate(state: TriState): TriState = when (state) {
        TriState.TRUE -> TriState.FALSE
        TriState.FALSE -> TriState.TRUE
        TriState.UNKNOWN -> TriState.UNKNOWN
    }

    private fun evalPredicate(p: RulePredicate, ctx: CompositeEvalContext): Pair<TriState, String?> = when (p.kind) {
        RulePredicateKind.DOMAIN ->
            if (ctx.isIp) TriState.FALSE to null
            else (if (ctx.domain == p.value) TriState.TRUE else TriState.FALSE) to null
        RulePredicateKind.DOMAIN_SUFFIX ->
            if (ctx.isIp) TriState.FALSE to null
            else (if (ctx.domain == p.value || ctx.domain.endsWith(".${p.value}")) TriState.TRUE else TriState.FALSE) to null
        RulePredicateKind.DOMAIN_KEYWORD ->
            if (ctx.isIp) TriState.FALSE to null
            else (if (ctx.domain.contains(p.value)) TriState.TRUE else TriState.FALSE) to null
        RulePredicateKind.IP_CIDR -> {
            if (!ctx.isIp) {
                TriState.UNKNOWN to "条件含 IP 网段 ${p.value}，实际解析结果决定是否命中"
            } else {
                val hit = ctx.ip != null && IpPrefix.parse(p.value)?.contains(ctx.ip) == true
                (if (hit) TriState.TRUE else TriState.FALSE) to null
            }
        }
        RulePredicateKind.PORT -> {
            val port = ctx.port
            if (port == null) {
                TriState.UNKNOWN to "条件限端口 ${p.value}（查询未指定端口）"
            } else {
                val range = parsePortRange(p.value)
                (if (range != null && port in range) TriState.TRUE else TriState.FALSE) to null
            }
        }
        RulePredicateKind.NETWORK -> {
            val net = ctx.network?.lowercase()
            if (net.isNullOrBlank()) {
                TriState.UNKNOWN to "条件限 ${p.value.uppercase()} 协议（查询未指定传输协议）"
            } else {
                (if (net == p.value) TriState.TRUE else TriState.FALSE) to null
            }
        }
        RulePredicateKind.PROTOCOL -> {
            val proto = ctx.protocol?.lowercase()
            if (proto.isNullOrBlank()) {
                TriState.UNKNOWN to "条件限探测协议 ${p.value.uppercase()}（查询未指定协议）"
            } else {
                (if (proto == p.value) TriState.TRUE else TriState.FALSE) to null
            }
        }
        RulePredicateKind.PACKAGE_NAME -> {
            if (!ctx.appRoutingSupported) {
                TriState.FALSE to null
            } else if (ctx.appPackage.isNullOrBlank()) {
                TriState.UNKNOWN to "条件限应用 ${p.value}（查询未指定应用）"
            } else {
                (if (ctx.appPackage == p.value) TriState.TRUE else TriState.FALSE) to null
            }
        }
        RulePredicateKind.RULE_SET -> {
            val label = ctx.ruleSetNames[p.value] ?: p.value
            TriState.UNKNOWN to "条件依赖规则集「$label」，无法离线判定"
        }
        else -> TriState.UNKNOWN to null
    }
}
