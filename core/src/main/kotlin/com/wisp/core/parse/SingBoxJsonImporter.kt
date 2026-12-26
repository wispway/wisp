package com.wisp.core.parse

import com.wisp.core.convert.Normalizer
import com.wisp.core.model.Codes
import com.wisp.core.model.Diagnostic
import com.wisp.core.model.DnsConfig
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.Obfs
import com.wisp.core.model.ParseOutcome
import com.wisp.core.model.Reality
import com.wisp.core.model.Rule
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.TlsConfig
import com.wisp.core.model.Transport
import com.wisp.core.policy.CompositeRuleHelper
import com.wisp.core.policy.LogicalMode
import com.wisp.core.policy.RuleConditionGroup
import com.wisp.core.policy.RulePredicate
import com.wisp.core.policy.RulePredicateKind
import com.wisp.core.util.Hashing
import com.wisp.core.util.NetUtil
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Pure-JVM native sing-box JSON subscription importer (v1.9.0).
 * Converts standard sing-box profiles (`outbounds` + `route`) into normalized WispConfig IR v1.
 */
object SingBoxJsonImporter {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val destMatchFields = setOf("domain", "domain_suffix", "domain_keyword", "ip_cidr")
    private val extendedMatchFields = setOf("port", "port_range", "network", "protocol", "package_name")
    private val allMatchFields = destMatchFields + extendedMatchFields
    private val defaultRuleFields = allMatchFields + setOf("type", "action", "outbound", "invert")
    private val logicalRuleFields = setOf("type", "mode", "rules", "invert", "action", "outbound")

    fun isSingBoxJson(text: String): Boolean {
        val trimmed = text.trimStart().removePrefix("\uFEFF").trimStart()
        if (!trimmed.startsWith("{")) return false
        val obj = runCatching { json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull() ?: return false
        if (obj["ir_version"] != null) return false
        return obj["outbounds"] is JsonArray
    }

    fun parse(text: String, ctx: ImportContext): ParseOutcome {
        val warnings = mutableListOf<Diagnostic>()
        val root = try {
            json.parseToJsonElement(text.trim().removePrefix("\uFEFF")) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return ParseOutcome.fail(
            listOf(Diagnostic(Codes.E_IMPORT_001, "input", "不是有效的 sing-box JSON 配置", Diagnostic.SEV_ERROR)),
        )

        val outbounds = root["outbounds"] as? JsonArray
            ?: return ParseOutcome.fail(
                listOf(Diagnostic(Codes.E_IMPORT_001, "outbounds", "缺少 outbounds 节点列表", Diagnostic.SEV_ERROR)),
            )

        val nodes = mutableListOf<Node>()
        val nodeByIdentity = HashMap<String, String>()
        val usedNodeIds = HashSet<String>()
        val declaredTags = HashSet<String>()
        val ambiguousTags = HashSet<String>()
        val targets = HashMap<String, String>()

        data class RawGroup(
            val tag: String,
            val type: String,
            val members: List<String>,
            val url: String?,
            val intervalSec: Int,
            val toleranceMs: Int,
        )
        val rawGroups = mutableListOf<RawGroup>()

        outbounds.forEachIndexed { idx, el ->
            val obj = el as? JsonObject ?: return@forEachIndexed
            val where = "outbounds[$idx]"
            val type = str(obj, "type")?.lowercase().orEmpty()
            val tag = str(obj, "tag")?.trim().orEmpty()
            if (tag.isNotEmpty() && !declaredTags.add(tag)) ambiguousTags += tag
            when (type) {
                "direct" -> if (tag.isNotEmpty()) targets[tag] = Targets.DIRECT
                "block", "reject" -> if (tag.isNotEmpty()) targets[tag] = Targets.REJECT
                "dns" -> Unit
                "selector", "urltest" -> {
                    if (tag.isEmpty()) return@forEachIndexed
                    val members = strList(obj["outbounds"])
                    val url = str(obj, "url")?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                    val interval = parseDurationSec(str(obj, "interval"))?.coerceIn(30, 3600) ?: 300
                    val tolerance = intLike(obj, "tolerance")?.coerceIn(0, 1000) ?: 50
                    rawGroups += RawGroup(
                        tag = tag,
                        type = if (type == "urltest") GroupType.URL_TEST else GroupType.SELECT,
                        members = members,
                        url = url,
                        intervalSec = interval,
                        toleranceMs = tolerance,
                    )
                }
                else -> {
                    val parsed = parseNodeOutbound(obj, type, tag, where, warnings) ?: return@forEachIndexed
                    val identity = ParseUtil.nodeIdentity(parsed)
                    val existing = nodeByIdentity[identity]
                    if (existing != null) {
                        if (tag.isNotEmpty()) targets[tag] = existing
                        warnings += Diagnostic(Codes.W_IMPORT_DUPLICATE, where, "重复节点「${parsed.name}」已跳过")
                        return@forEachIndexed
                    }
                    val id = ParseUtil.newNodeId(parsed, usedNodeIds, warnings, where)
                    nodeByIdentity[identity] = id
                    val withId = parsed.copy(id = id)
                    nodes += withId
                    if (tag.isNotEmpty()) targets[tag] = id
                }
            }
        }

        val usedGroupIds = HashSet<String>()
        for (rg in rawGroups) {
            val base = Hashing.shortId("g_", rg.tag)
            var id = base
            var suffix = 2
            while (!usedGroupIds.add(id)) id = "${base}_${suffix++}"
            targets[rg.tag] = id
        }

        // Explicit tags (even on unsupported outbounds) take precedence over conventional aliases.
        fun resolveTarget(tag: String): String? = when (tag) {
            in ambiguousTags -> null
            in declaredTags -> targets[tag]
            "direct", "DIRECT" -> Targets.DIRECT
            "block", "reject", "REJECT" -> Targets.REJECT
            else -> null
        }

        val groups = rawGroups.map { rg ->
            val members = rg.members.mapNotNull { m ->
                when (val member = resolveTarget(m)) {
                    Targets.DIRECT -> if (rg.type == GroupType.SELECT) member else null
                    Targets.REJECT -> null
                    else -> member
                }
            }.distinct()
            Group(
                id = targets.getValue(rg.tag),
                name = rg.tag,
                type = rg.type,
                members = members,
                url = rg.url,
                intervalSec = rg.intervalSec,
                toleranceMs = rg.toleranceMs,
            )
        }

        val rules = mutableListOf<Rule>()
        val error = parseRoute(root["route"], ::resolveTarget, rules)
        if (error != null) return ParseOutcome.fail(listOf(error), warnings)
        if (nodes.isEmpty()) {
            return ParseOutcome.fail(
                listOf(Diagnostic(Codes.E_SUB_EMPTY_NODES, "outbounds", "订阅未包含可用节点", Diagnostic.SEV_ERROR)),
                warnings,
                validFormatEmptyNodes = true,
            )
        }

        val outcome = Normalizer.complete(ctx, nodes, groups, rules, emptyList(), DnsConfig(), warnings)
        // Normalizer can drop a target during placeholder/keyword filtering and synthesize a new MATCH.
        if (outcome.warnings.any { it.code == Codes.W_IMPORT_TARGET_MISSING }) {
            val lostFinal = rules.lastOrNull()?.type == RuleTypes.MATCH && !outcome.explicitMatch
            val where = if (lostFinal) "route.final" else "route.rules"
            return ParseOutcome.fail(
                listOf(routeError(where, "目标在节点过滤或策略组清理后不可用，无法保留原路由")),
                outcome.warnings, notices = outcome.notices,
            )
        }
        return outcome
    }

    private fun routeError(where: String, reason: String) =
        Diagnostic(Codes.E_VALIDATE_004, where, "sing-box $where：$reason", Diagnostic.SEV_ERROR)

    private fun parseRoute(raw: JsonElement?, resolve: (String) -> String?, rules: MutableList<Rule>): Diagnostic? {
        if (raw == null) return null
        val route = raw as? JsonObject ?: return routeError("route", "应为对象")
        val entries = route["rules"]?.let { it as? JsonArray ?: return routeError("route.rules", "应为数组") }
        entries?.forEachIndexed { index, entry ->
            val where = "route.rules[$index]"
            val rule = entry as? JsonObject ?: return routeError(where, "规则应为对象")
            val target = when (rule["action"]) {
                null, JsonPrimitive("route") -> {
                    val tag = routeString(rule["outbound"]) ?: return routeError("$where.outbound", "缺少有效的出站目标")
                    resolve(tag) ?: return routeError("$where.outbound", "出站目标不存在、不受支持或重名")
                }
                JsonPrimitive("reject") -> {
                    if ("outbound" in rule) return routeError("$where.outbound", "reject 不能同时指定转发目标")
                    Targets.REJECT
                }
                else -> return routeError("$where.action", "仅支持 route 或 reject 动作")
            }

            val ruleType = rule["type"]
            val isLogical = ruleType == JsonPrimitive("logical")
            if (ruleType != null && ruleType != JsonPrimitive("default") && !isLogical) {
                return routeError("$where.type", "仅支持 default 或 logical 规则")
            }

            if (isLogical) {
                val (group, err) = parseLogicalCondition(rule, where, depth = 1, isTopLevel = true)
                if (err != null) return err
                val normalized = group?.let { CompositeRuleHelper.normalize(it) }
                    ?: return routeError(where, "组合条件无效")
                rules += Rule(
                    type = RuleTypes.COMPOSITE,
                    value = CompositeRuleHelper.summarize(normalized),
                    target = target,
                    composite = normalized,
                )
            } else {
                val unsupported = rule.keys.firstOrNull { it !in defaultRuleFields }
                if (unsupported != null) return routeError("$where.${unsupported.take(64)}", "不支持此路由字段，已停止导入以免改变匹配范围")
                val invertVal = parseInvert(rule, where) ?: return routeError("$where.invert", "invert 必须为布尔值")
                val hasExtended = extendedMatchFields.any { it in rule }
                if (!invertVal && !hasExtended) {
                    // Pure destination alternatives (domain / suffix / keyword / ip_cidr) preserve flat IR rules.
                    val previous = rules.size
                    for (key in destMatchFields) {
                        val condition = rule[key] ?: continue
                        val values = if (condition is JsonArray) condition else listOf(condition)
                        if (values.isEmpty()) return routeError("$where.$key", "匹配列表不能为空")
                        for (value in values) {
                            val converted = routeString(value)?.let { matchRule(key, it, target) }
                                ?: return routeError("$where.$key", "匹配值无效或无法无损转换")
                            rules += converted
                        }
                    }
                    if (rules.size == previous) return routeError(where, "缺少匹配条件，兜底目标请使用 route.final")
                } else {
                    val (group, err) = parseDefaultCondition(rule, where, isTopLevel = true)
                    if (err != null) return err
                    val normalized = group?.let { CompositeRuleHelper.normalize(it) }
                        ?: return routeError(where, "匹配条件无效")
                    rules += Rule(
                        type = RuleTypes.COMPOSITE,
                        value = CompositeRuleHelper.summarize(normalized),
                        target = target,
                        composite = normalized,
                    )
                }
            }
        }
        if ("final" in route) {
            val tag = routeString(route["final"]) ?: return routeError("route.final", "兜底目标应为非空标签")
            val target = resolve(tag) ?: return routeError("route.final", "兜底目标不存在、不受支持或重名")
            rules += Rule(type = RuleTypes.MATCH, target = target)
        }
        return null
    }

    private fun parseInvert(obj: JsonObject, where: String): Boolean? {
        val el = obj["invert"] ?: return false
        return (el as? JsonPrimitive)?.booleanOrNull
    }

    private fun parseLogicalCondition(
        obj: JsonObject,
        where: String,
        depth: Int,
        isTopLevel: Boolean,
    ): Pair<RuleConditionGroup?, Diagnostic?> {
        if (depth > CompositeRuleHelper.MAX_DEPTH) {
            return null to routeError("$where.rules", "组合规则嵌套超过最大层级（${CompositeRuleHelper.MAX_DEPTH} 层）")
        }
        val allowed = if (isTopLevel) logicalRuleFields else setOf("type", "mode", "rules", "invert")
        val unsupported = obj.keys.firstOrNull { it !in allowed }
        if (unsupported != null) return null to routeError("$where.${unsupported.take(64)}", "不支持此逻辑规则字段，已停止导入以免改变匹配范围")
        val mode = when (routeString(obj["mode"])?.lowercase()) {
            "and" -> LogicalMode.AND
            "or" -> LogicalMode.OR
            else -> return null to routeError("$where.mode", "逻辑模式必须为 and 或 or")
        }
        val invertVal = parseInvert(obj, where) ?: return null to routeError("$where.invert", "invert 必须为布尔值")
        val subArr = obj["rules"] as? JsonArray ?: return null to routeError("$where.rules", "rules 必须为非空数组")
        if (subArr.isEmpty()) return null to routeError("$where.rules", "逻辑规则不能为空")

        val predicates = mutableListOf<RulePredicate>()
        val subgroups = mutableListOf<RuleConditionGroup>()
        subArr.forEachIndexed { idx, el ->
            val subWhere = "$where.rules[$idx]"
            val subObj = el as? JsonObject ?: return null to routeError(subWhere, "子规则应为对象")
            val subType = subObj["type"]
            val subIsLogical = subType == JsonPrimitive("logical")
            if (subType != null && subType != JsonPrimitive("default") && !subIsLogical) {
                return null to routeError("$subWhere.type", "仅支持 default 或 logical 子规则")
            }
            val (subGroup, err) = if (subIsLogical) {
                parseLogicalCondition(subObj, subWhere, depth + 1, isTopLevel = false)
            } else {
                parseDefaultCondition(subObj, subWhere, isTopLevel = false)
            }
            if (err != null) return null to err
            if (subGroup == null) return null to routeError(subWhere, "子规则条件无效")
            if (subGroup.subgroups.isEmpty() && subGroup.predicates.size == 1 && !subGroup.invert) {
                predicates += subGroup.predicates.single()
            } else if (subGroup.subgroups.isEmpty() && subGroup.predicates.size == 1 && subGroup.invert) {
                val p = subGroup.predicates.single()
                predicates += p.copy(invert = !p.invert)
            } else {
                if (depth + 1 > CompositeRuleHelper.MAX_DEPTH) {
                    return null to routeError(subWhere, "组合规则嵌套超过最大层级（${CompositeRuleHelper.MAX_DEPTH} 层）")
                }
                subgroups += subGroup
            }
        }
        return RuleConditionGroup(mode = mode, predicates = predicates, subgroups = subgroups, invert = invertVal) to null
    }

    /**
     * Losslessly converts a sing-box default rule object into a [RuleConditionGroup].
     * In sing-box default rules:
     * - domain / domain_suffix / domain_keyword / ip_cidr act as destination alternatives (OR);
     * - values inside each field array act as OR;
     * - distinct narrowing dimensions (dest, port/port_range, network, protocol, package_name) are AND-ed;
     * - `invert: true` negates the entire default rule.
     */
    private fun parseDefaultCondition(
        obj: JsonObject,
        where: String,
        isTopLevel: Boolean,
    ): Pair<RuleConditionGroup?, Diagnostic?> {
        val allowed = if (isTopLevel) defaultRuleFields else (allMatchFields + setOf("type", "invert"))
        val unsupported = obj.keys.firstOrNull { it !in allowed }
        if (unsupported != null) return null to routeError("$where.${unsupported.take(64)}", "不支持此路由字段，已停止导入以免改变匹配范围")
        val invertVal = parseInvert(obj, where) ?: return null to routeError("$where.invert", "invert 必须为布尔值")

        // Group predicates by sing-box AND dimension (destination, port, network, protocol, package)
        val dimensions = mutableListOf<List<RulePredicate>>()

        // 1. Destination dimension (OR across domain/suffix/keyword/ip_cidr)
        val destPreds = mutableListOf<RulePredicate>()
        for (key in destMatchFields) {
            val condition = obj[key] ?: continue
            val values = if (condition is JsonArray) condition else listOf(condition)
            if (values.isEmpty()) return null to routeError("$where.$key", "匹配列表不能为空")
            for (v in values) {
                val strVal = routeString(v) ?: return null to routeError("$where.$key", "匹配值无效")
                val kind = when (key) {
                    "domain" -> RulePredicateKind.DOMAIN
                    "domain_suffix" -> RulePredicateKind.DOMAIN_SUFFIX
                    "domain_keyword" -> RulePredicateKind.DOMAIN_KEYWORD
                    "ip_cidr" -> RulePredicateKind.IP_CIDR
                    else -> return null to routeError("$where.$key", "不支持的字段")
                }
                val norm = CompositeRuleHelper.normalizePredicate(RulePredicate(kind, strVal))
                    ?: return null to routeError("$where.$key", "匹配值无效或无法无损转换")
                destPreds += norm
            }
        }
        if (destPreds.isNotEmpty()) dimensions += destPreds

        // 2. Port dimension (OR across port & port_range)
        val portPreds = mutableListOf<RulePredicate>()
        obj["port"]?.let { el ->
            val values = if (el is JsonArray) el else listOf(el)
            if (values.isEmpty()) return null to routeError("$where.port", "端口列表不能为空")
            for (v in values) {
                val p = (v as? JsonPrimitive)?.intOrNull ?: return null to routeError("$where.port", "端口必须为整数")
                val norm = CompositeRuleHelper.normalizePredicate(RulePredicate(RulePredicateKind.PORT, p.toString()))
                    ?: return null to routeError("$where.port", "端口超出有效范围")
                portPreds += norm
            }
        }
        obj["port_range"]?.let { el ->
            val values = if (el is JsonArray) el else listOf(el)
            if (values.isEmpty()) return null to routeError("$where.port_range", "端口范围列表不能为空")
            for (v in values) {
                val rawRange = routeString(v) ?: return null to routeError("$where.port_range", "端口范围应为字符串")
                val norm = CompositeRuleHelper.normalizePredicate(RulePredicate(RulePredicateKind.PORT, rawRange))
                    ?: return null to routeError("$where.port_range", "端口范围格式无效")
                portPreds += norm
            }
        }
        if (portPreds.isNotEmpty()) dimensions += portPreds

        // 3. Network, protocol, package_name (each is its own AND dimension, OR within array)
        for ((key, kind) in listOf(
            "network" to RulePredicateKind.NETWORK,
            "protocol" to RulePredicateKind.PROTOCOL,
            "package_name" to RulePredicateKind.PACKAGE_NAME,
        )) {
            val el = obj[key] ?: continue
            val values = if (el is JsonArray) el else listOf(el)
            if (values.isEmpty()) return null to routeError("$where.$key", "匹配列表不能为空")
            val preds = mutableListOf<RulePredicate>()
            for (v in values) {
                val s = routeString(v) ?: return null to routeError("$where.$key", "匹配值无效")
                val norm = CompositeRuleHelper.normalizePredicate(RulePredicate(kind, s))
                    ?: return null to routeError("$where.$key", "匹配值无效或不受支持")
                preds += norm
            }
            if (preds.isNotEmpty()) dimensions += preds
        }

        if (dimensions.isEmpty()) return null to routeError(where, "缺少匹配条件，兜底目标请使用 route.final")

        if (dimensions.size == 1) {
            val only = dimensions.single()
            return if (only.size == 1) {
                RuleConditionGroup(
                    mode = LogicalMode.AND,
                    predicates = listOf(only.single().copy(invert = invertVal)),
                    invert = false,
                ) to null
            } else {
                RuleConditionGroup(mode = LogicalMode.OR, predicates = only, invert = invertVal) to null
            }
        }

        val topPreds = mutableListOf<RulePredicate>()
        val topSubs = mutableListOf<RuleConditionGroup>()
        for (dim in dimensions) {
            if (dim.size == 1) topPreds += dim.single()
            else topSubs += RuleConditionGroup(mode = LogicalMode.OR, predicates = dim)
        }
        return RuleConditionGroup(mode = LogicalMode.AND, predicates = topPreds, subgroups = topSubs, invert = invertVal) to null
    }

    private fun routeString(value: JsonElement?): String? =
        (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() && it == it.trim() }

    private fun matchRule(key: String, value: String, target: String): Rule? {
        if (key == "ip_cidr") {
            val cidr = when {
                NetUtil.isIpv4(value) -> "$value/32"
                NetUtil.isIpv6(value) -> "$value/128"
                else -> value
            }
            val type = when {
                NetUtil.isCidr(cidr, false) -> RuleTypes.IP_CIDR
                NetUtil.isCidr(cidr, true) -> RuleTypes.IP_CIDR6
                else -> return null
            }
            return Rule(type = type, value = cidr, target = target)
        }
        if ('/' in value || value.any { it.isWhitespace() }) return null
        val type = when (key) {
            "domain" -> RuleTypes.DOMAIN
            // A leading dot excludes the apex in sing-box; stripping it would broaden the rule.
            "domain_suffix" -> if (value.startsWith('.')) return null else RuleTypes.DOMAIN_SUFFIX
            "domain_keyword" -> RuleTypes.DOMAIN_KEYWORD
            else -> return null
        }
        return Rule(type = type, value = value.lowercase(), target = target)
    }

    private fun parseNodeOutbound(
        obj: JsonObject,
        rawType: String,
        tag: String,
        where: String,
        warnings: MutableList<Diagnostic>,
    ): Node? {
        val type = when (rawType) {
            "shadowsocks", "ss" -> NodeTypes.SHADOWSOCKS
            "vmess" -> NodeTypes.VMESS
            "vless" -> NodeTypes.VLESS
            "trojan" -> NodeTypes.TROJAN
            "hysteria2", "hy2" -> NodeTypes.HYSTERIA2
            "tuic" -> NodeTypes.TUIC
            "socks", "socks5" -> NodeTypes.SOCKS
            "http" -> NodeTypes.HTTP
            else -> {
                warnings += Diagnostic(Codes.W_IMPORT_NODE_TYPE, where, "不支持的 sing-box 节点类型「$rawType」，已跳过")
                return null
            }
        }
        val server = str(obj, "server")?.trim()?.removeSurrounding("[", "]").orEmpty()
        val port = intLike(obj, "server_port") ?: intLike(obj, "port")
        if (server.isEmpty() || !NetUtil.isValidHost(server) || !ParseUtil.isValidPort(port)) {
            warnings += Diagnostic(Codes.W_IMPORT_NODE_INVALID, where, "节点服务器或端口无效，已跳过")
            return null
        }
        val name = ParseUtil.sanitizeName(tag.ifBlank { "$server:$port" })
        val tls = parseTls(obj["tls"] as? JsonObject, required = type in setOf(NodeTypes.TROJAN, NodeTypes.HYSTERIA2, NodeTypes.TUIC))
        val transport = if (type in setOf(NodeTypes.VMESS, NodeTypes.VLESS, NodeTypes.TROJAN)) {
            parseTransport(obj["transport"] as? JsonObject)
        } else null

        val params = when (type) {
            NodeTypes.SHADOWSOCKS -> {
                val method = str(obj, "method")?.trim().orEmpty()
                val password = str(obj, "password").orEmpty()
                if (method.isEmpty() || password.isEmpty()) return null
                NodeParams(
                    method = method,
                    password = password,
                    plugin = str(obj, "plugin")?.takeIf { it in setOf("obfs-local", "v2ray-plugin") },
                    pluginOpts = str(obj, "plugin_opts"),
                )
            }
            NodeTypes.VMESS -> {
                val uuid = str(obj, "uuid")?.trim().orEmpty()
                if (!NetUtil.isUuid(uuid)) return null
                val sec = str(obj, "security")?.lowercase()?.takeIf {
                    it in setOf("auto", "none", "zero", "aes-128-gcm", "chacha20-poly1305", "aes-128-ctr")
                } ?: "auto"
                NodeParams(uuid = uuid, alterId = (intLike(obj, "alter_id") ?: 0).coerceAtLeast(0), security = sec)
            }
            NodeTypes.VLESS -> {
                val uuid = str(obj, "uuid")?.trim().orEmpty()
                if (!NetUtil.isUuid(uuid)) return null
                NodeParams(uuid = uuid, flow = str(obj, "flow")?.takeIf { it.isNotBlank() })
            }
            NodeTypes.TROJAN -> {
                val password = str(obj, "password").orEmpty()
                if (password.isEmpty()) return null
                NodeParams(password = password)
            }
            NodeTypes.HYSTERIA2 -> {
                val password = str(obj, "password").orEmpty()
                if (password.isEmpty()) return null
                val obfsObj = obj["obfs"] as? JsonObject
                val obfs = if (obfsObj != null) {
                    val ot = str(obfsObj, "type")?.lowercase().orEmpty()
                    val op = str(obfsObj, "password").orEmpty()
                    if (ot == "salamander" && op.isNotEmpty()) Obfs(ot, op) else null
                } else null
                NodeParams(
                    password = password,
                    obfs = obfs,
                    upMbps = intLike(obj, "up_mbps")?.takeIf { it > 0 },
                    downMbps = intLike(obj, "down_mbps")?.takeIf { it > 0 },
                )
            }
            NodeTypes.TUIC -> {
                val uuid = str(obj, "uuid")?.trim().orEmpty()
                val password = str(obj, "password").orEmpty()
                if (!NetUtil.isUuid(uuid) || password.isEmpty()) return null
                NodeParams(
                    uuid = uuid,
                    password = password,
                    congestionControl = str(obj, "congestion_control")?.takeIf { it.isNotBlank() },
                    udpRelayMode = str(obj, "udp_relay_mode")?.takeIf { it.isNotBlank() },
                )
            }
            NodeTypes.SOCKS, NodeTypes.HTTP -> {
                NodeParams(
                    username = str(obj, "username")?.takeIf { it.isNotEmpty() },
                    password = str(obj, "password")?.takeIf { it.isNotEmpty() },
                )
            }
            else -> return null
        }

        val effectiveTls = if (type == NodeTypes.SOCKS) null else tls
        return Node(
            name = name,
            type = type,
            server = server,
            port = port!!,
            params = params,
            tls = effectiveTls,
            transport = transport,
        )
    }

    private fun parseTls(obj: JsonObject?, required: Boolean): TlsConfig? {
        if (obj == null) return if (required) TlsConfig(enabled = true) else null
        val enabled = boolLike(obj, "enabled") ?: required
        if (!enabled && !required) return null
        val utls = obj["utls"] as? JsonObject
        val fp = if (boolLike(utls, "enabled") != false) ParseUtil.normalizeFingerprint(str(utls, "fingerprint")) else null
        val realityObj = obj["reality"] as? JsonObject
        val reality = if (realityObj != null && boolLike(realityObj, "enabled") != false) {
            val pk = str(realityObj, "public_key")?.trim().orEmpty()
            if (pk.isNotEmpty()) Reality(publicKey = pk, shortId = str(realityObj, "short_id")?.trim()?.ifEmpty { null }) else null
        } else null
        val alpn = strList(obj["alpn"]).takeIf { it.isNotEmpty() }
        return TlsConfig(
            enabled = true,
            sni = str(obj, "server_name")?.trim()?.ifEmpty { null },
            insecure = if (boolLike(obj, "insecure") == true) true else null,
            alpn = alpn,
            fingerprint = fp,
            reality = reality,
        )
    }

    private fun parseTransport(obj: JsonObject?): Transport? {
        if (obj == null) return null
        val type = str(obj, "type")?.lowercase().orEmpty()
        return when (type) {
            "ws" -> {
                val headersObj = obj["headers"] as? JsonObject
                val host = str(headersObj, "Host") ?: str(headersObj, "host")
                Transport(type = "ws", path = str(obj, "path")?.ifBlank { "/" } ?: "/", host = host)
            }
            "grpc" -> {
                val svc = str(obj, "service_name")?.trim()?.ifEmpty { null } ?: return null
                Transport(type = "grpc", serviceName = svc)
            }
            "http" -> {
                val hosts = strList(obj["host"]).joinToString(",").ifEmpty { null }
                Transport(type = "http", path = str(obj, "path")?.ifBlank { null }, host = hosts)
            }
            else -> null
        }
    }

    private fun parseDurationSec(raw: String?): Int? {
        val s = raw?.trim()?.lowercase().orEmpty()
        if (s.isEmpty()) return null
        s.toIntOrNull()?.let { return it }
        val m = Regex("""^(\d+)([smh])$""").find(s) ?: return null
        val v = m.groupValues[1].toIntOrNull() ?: return null
        return when (m.groupValues[2]) {
            "h" -> v * 3600
            "m" -> v * 60
            else -> v
        }
    }

    private fun str(obj: JsonObject?, key: String): String? =
        (obj?.get(key) as? JsonPrimitive)?.content

    private fun intLike(obj: JsonObject?, key: String): Int? =
        (obj?.get(key) as? JsonPrimitive)?.let { it.intOrNull ?: it.content.trim().toIntOrNull() }

    private fun boolLike(obj: JsonObject?, key: String): Boolean? =
        (obj?.get(key) as? JsonPrimitive)?.booleanOrNull

    private fun strList(el: JsonElement?): List<String> = when (el) {
        is JsonArray -> el.mapNotNull { (it as? JsonPrimitive)?.content?.trim()?.takeIf { s -> s.isNotEmpty() } }
        is JsonPrimitive -> listOfNotNull(el.content.trim().takeIf { it.isNotEmpty() })
        else -> emptyList()
    }
}
