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
import com.wisp.core.model.Reserved
import com.wisp.core.model.Rule
import com.wisp.core.model.RuleSet
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.TlsConfig
import com.wisp.core.model.Transport
import com.wisp.core.util.Hashing
import com.wisp.core.util.NetUtil
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.nodes.Tag

object ClashImporter {

    data class ProviderRef(val name: String, val url: String)

    private val knownProxyKeys = setOf(
        "name", "type", "server", "port", "ports", "hop-interval", "cipher", "username", "password", "uuid", "alterId", "alterid", "flow",
        "tls", "sni", "servername", "skip-cert-verify", "alpn", "client-fingerprint", "fingerprint",
        "reality-opts", "network", "ws-opts", "grpc-opts", "h2-opts", "http-opts", "httpupgrade-opts",
        "plugin", "plugin-opts", "obfs", "obfs-password", "up", "down",
        "congestion-controller", "udp-relay-mode", "reduce-rtt", "heartbeat-interval",
        "udp-over-stream", "disable-sni", "udp", "tfo", "smux", "packet-encoding", "ip-version",
        "ipv6", "ip", "private-key", "public-key", "pre-shared-key", "preshared-key", "reserved", "mtu", "peers",
        "idle-session-check-interval", "idle-session-timeout", "min-idle-session",
        "short-id", "ech-opts", "dialer-proxy",
    )

    private fun safeLoadYaml(text: String): Any? {
        // YAML 1.1 会把 0012 当成八进制数；密码、Reality short-id 不能丢失前导零。
        // 端口、带宽等数值由各字段的解析器明确转换。
        val options = LoaderOptions().apply { codePointLimit = 10 * 1024 * 1024 }
        val yaml = Yaml(object : SafeConstructor(options) {
            init {
                for (tag in listOf(Tag.INT, Tag.FLOAT, Tag.TIMESTAMP)) {
                    yamlConstructors[tag] = yamlConstructors.getValue(Tag.STR)
                }
            }
        })
        return yaml.load<Any?>(text)
    }

    private fun warn(warnings: MutableList<Diagnostic>, code: String, where: String, message: String) {
        warnings += Diagnostic(code, where, message)
    }

    @Suppress("UNCHECKED_CAST")
    private fun asMap(value: Any?): Map<String, Any?>? {
        val m = value as? Map<*, *> ?: return null
        val out = LinkedHashMap<String, Any?>()
        for ((k, v) in m) out[k.toString()] = v
        return out
    }

    @Suppress("UNCHECKED_CAST")
    private fun asList(value: Any?): List<Any?>? = value as? List<Any?>

    private fun asString(value: Any?): String? = value?.toString()

    private fun asBool(value: Any?): Boolean = when (value) {
        is Boolean -> value
        is String -> value.equals("true", ignoreCase = true) || value == "1"
        is Number -> value.toInt() != 0
        else -> false
    }

    private fun asInt(value: Any?): Int? = when (value) {
        is Number -> value.toInt()
        is String -> value.trim().toIntOrNull()
        else -> null
    }

    /**
     * List HTTP(S) proxy providers actually referenced by proxy-groups[].use.
     * The app fetches these before calling [parse].
     */
    fun listProxyProviderRefs(yamlText: String): List<ProviderRef> {
        val root = asMap(try { safeLoadYaml(yamlText) } catch (_: Exception) { null }) ?: return emptyList()
        val providers = asMap(root["proxy-providers"]) ?: return emptyList()
        val referenced = LinkedHashSet<String>()
        asList(root["proxy-groups"])?.forEach { g ->
            val gm = asMap(g) ?: return@forEach
            asList(gm["use"])?.forEach { referenced += it.toString() }
        }
        val result = mutableListOf<ProviderRef>()
        for (name in referenced) {
            val p = asMap(providers[name]) ?: continue
            val url = asString(p["url"])?.trim().orEmpty()
            if (url.startsWith("http://") || url.startsWith("https://")) {
                result += ProviderRef(name, url)
            }
        }
        return result
    }

    fun parse(yamlText: String, ctx: ImportContext): ParseOutcome {
        val warnings = mutableListOf<Diagnostic>()
        val inlineMeta = SubscriptionIntelligence.parseInlineMeta(yamlText)
        val inlineNotices = SubscriptionIntelligence.noticesFromInlineMeta(inlineMeta)
        val root = asMap(try { safeLoadYaml(yamlText) } catch (_: Exception) { null })
        if (root == null) {
            return ParseOutcome.fail(
                listOf(Diagnostic(Codes.E_IMPORT_001, "input", "Clash YAML 解析失败", Diagnostic.SEV_ERROR)),
                warnings,
                notices = inlineNotices,
                inlineMeta = inlineMeta,
            )
        }
        val nodes = mutableListOf<Node>()
        val identities = HashSet<String>()
        val usedNodeIds = HashSet<String>()
        val nameToNode = LinkedHashMap<String, String>()
        val pendingDialerByNodeId = LinkedHashMap<String, String>()
        var proxyIndex = 0

        fun addNode(node: Node, where: String, dialerProxy: String? = null) {
            val identityNode = node.copy(detour = dialerProxy?.takeUnless { it.equals("DIRECT", ignoreCase = true) })
            val identity = ParseUtil.nodeIdentity(identityNode)
            if (!identities.add(identity)) {
                warn(warnings, Codes.W_IMPORT_DUPLICATE, where, "重复节点「${node.name}」已跳过")
                return
            }
            val id = ParseUtil.newNodeId(identityNode, usedNodeIds, warnings, where)
            val identified = node.copy(id = id)
            nodes += identified
            identityNode.detour?.let { pendingDialerByNodeId[id] = it }
            if (nameToNode.containsKey(identified.name)) {
                warn(warnings, Codes.W_IMPORT_DUPLICATE, where, "节点名称「${identified.name}」重复，同名引用将取首个")
            } else {
                nameToNode[identified.name] = id
            }
        }

        // Inline proxies.
        asList(root["proxies"])?.forEach { entry ->
            val where = "proxies[$proxyIndex]"
            proxyIndex++
            val map = asMap(entry)
            if (map == null) {
                warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "节点条目不是键值映射，已跳过")
                return@forEach
            }
            val dialer = asString(map["dialer-proxy"])?.trim()?.takeIf { it.isNotEmpty() }
            parseProxy(map, where, warnings)?.let { addNode(it, where, dialer) }
        }

        // Expand proxy-providers referenced by groups.
        val providers = asMap(root["proxy-providers"]) ?: emptyMap()
        val providerNodes = mutableMapOf<String, List<String>>() // provider name -> node names
        val groupList = asList(root["proxy-groups"]) ?: emptyList()
        val usedProviderNames = LinkedHashSet<String>()
        groupList.forEach { g -> asMap(g)?.let { gm -> asList(gm["use"])?.forEach { usedProviderNames += it.toString() } } }
        for (pname in usedProviderNames) {
            val pdef = asMap(providers[pname])
            if (pdef == null) {
                warn(warnings, Codes.W_IMPORT_RULE_SOURCE_MISSING, "proxy-providers.$pname", "节点来源「$pname」不存在，已跳过")
                continue
            }
            val url = asString(pdef["url"])?.trim().orEmpty()
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                warn(warnings, Codes.W_IMPORT_PROVIDER_UNSUPPORTED, "proxy-providers.$pname", "不支持的节点来源（仅支持 HTTP/HTTPS），已跳过")
                continue
            }
            val content = ctx.externalProviders[pname]
            if (content == null) {
                warn(warnings, Codes.W_IMPORT_RESOURCE_SKIPPED, "proxy-providers.$pname", "节点来源「$pname」下载失败，已跳过")
                continue
            }
            val pRoot = asMap(try { safeLoadYaml(content) } catch (_: Exception) { null })
            val pProxies = asList(pRoot?.get("proxies"))
            if (pProxies == null) {
                warn(warnings, Codes.W_IMPORT_RESOURCE_SKIPPED, "proxy-providers.$pname", "节点来源「$pname」内容无效，已跳过")
                continue
            }
            val names = mutableListOf<String>()
            var pidx = 0
            for (entry in pProxies) {
                val where = "proxy-providers.$pname.proxies[$pidx]"
                pidx++
                val map = asMap(entry) ?: continue
                val node = parseProxy(map, where, warnings) ?: continue
                val before = nameToNode.size
                addNode(node, where, asString(map["dialer-proxy"])?.trim()?.ifBlank { null })
                if (nameToNode.size > before) names += node.name
            }
            providerNodes[pname] = names
        }

        // Groups: descriptors, then resolve references.
        data class GroupDesc(
            val index: Int, val name: String, val type: String,
            val rawMembers: List<String>, val url: String?,
            val intervalSec: Int, val toleranceMs: Int,
        )
        val descs = mutableListOf<GroupDesc>()
        var gidx = 0
        for (g in groupList) {
            val idx = gidx++
            val gm = asMap(g)
            if (gm == null) {
                warn(warnings, Codes.W_IMPORT_GROUP_DEGRADED, "proxy-groups[$idx]", "策略组条目无效，已跳过")
                continue
            }
            val name = asString(gm["name"])?.trim().orEmpty()
            if (name.isEmpty()) {
                warn(warnings, Codes.W_IMPORT_GROUP_DEGRADED, "proxy-groups[$idx]", "策略组缺少名称，已跳过")
                continue
            }
            val rawMembers = mutableListOf<String>()
            asList(gm["proxies"])?.forEach { m -> asString(m)?.trim()?.takeIf { it.isNotEmpty() }?.let { rawMembers += it } }
            asList(gm["use"])?.forEach { u ->
                val pname = u.toString()
                providerNodes[pname]?.let { rawMembers += it }
            }
            val rawType = asString(gm["type"])?.trim()?.lowercase().orEmpty()
            val mappedType = when (rawType) {
                "select" -> GroupType.SELECT
                "url-test" -> GroupType.URL_TEST
                "fallback" -> {
                    warn(warnings, Codes.W_IMPORT_GROUP_DEGRADED, "proxy-groups[$idx]", "策略组「$name」类型 fallback 已降级为手选")
                    GroupType.SELECT
                }
                "load-balance" -> {
                    warn(warnings, Codes.W_IMPORT_GROUP_DEGRADED, "proxy-groups[$idx]", "策略组「$name」类型 load-balance 已降级为自动优选")
                    GroupType.URL_TEST
                }
                else -> {
                    warn(warnings, Codes.W_IMPORT_GROUP_DEGRADED, "proxy-groups[$idx]", "策略组「$name」类型 $rawType 无法表达，已跳过")
                    continue
                }
            }
            val url = asString(gm["url"])?.trim()?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            val interval = (asInt(gm["interval"]) ?: 300).let { if (it in 30..3600) it else 300 }
            val tolerance = (asInt(gm["tolerance"]) ?: 50).let { if (it in 0..1000) it else 50 }
            descs += GroupDesc(idx, name, mappedType, rawMembers.distinct(), url, interval, tolerance)
        }

        val usedGroupIds = HashSet<String>()
        val groupIds = LinkedHashMap<String, String>()
        val descByName = LinkedHashMap<String, GroupDesc>()
        for (d in descs) {
            descByName[d.name] = d
            val base = Hashing.shortId("g_", d.name)
            var id = base
            var suffix = 2
            while (!usedGroupIds.add(id)) id = "${base}_${suffix++}"
            groupIds[d.name] = id
        }
        val isDirect = { s: String -> s.equals("DIRECT", ignoreCase = true) }
        val isReject = { s: String -> s.equals("REJECT", ignoreCase = true) }

        val groups = mutableListOf<Group>()
        for (d in descs) {
            val id = groupIds.getValue(d.name)
            val members = mutableListOf<String>()
            for (m in d.rawMembers) {
                when {
                    isDirect(m) -> {
                        if (d.type == GroupType.SELECT) members += Targets.DIRECT
                        else warn(warnings, Codes.W_IMPORT_MEMBER_INCOMPATIBLE, "groups.${d.name}", "成员「$m」不适用于自动优选组，已跳过")
                    }
                    isReject(m) -> warn(warnings, Codes.W_IMPORT_MEMBER_INCOMPATIBLE, "groups.${d.name}", "成员「$m」无法表达，已跳过")
                    m in nameToNode -> members += nameToNode.getValue(m)
                    m in groupIds -> members += groupIds.getValue(m)
                    else -> warn(warnings, Codes.W_IMPORT_MEMBER_MISSING, "groups.${d.name}", "成员「$m」不存在，已跳过")
                }
            }
            groups += Group(
                id = id, name = d.name, type = d.type, members = members.distinct(),
                url = d.url, intervalSec = d.intervalSec, toleranceMs = d.toleranceMs,
            )
        }
        // url-test only accepts pure proxy members.
        val nodeIds = nodes.map { it.id }.toSet()
        for (i in groups.indices) {
            val g = groups[i]
            if (g.type != GroupType.URL_TEST) continue
            val kept = g.members.filter { m ->
                val pure = when {
                    m == Targets.DIRECT || m == Targets.REJECT -> false
                    m in nodeIds -> true
                    else -> Normalizer.pureProxy(m, groups, nodeIds, mutableSetOf()) && !Normalizer.hasCycle(m, groups, mutableSetOf())
                }
                if (!pure) {
                    val display = if (m == Targets.DIRECT) "DIRECT" else groups.firstOrNull { it.id == m }?.name ?: m
                    warn(warnings, Codes.W_IMPORT_MEMBER_INCOMPATIBLE, "groups.${g.name}", "自动优选组不能包含「$display」，已跳过")
                }
                pure
            }
            groups[i] = g.copy(members = kept)
        }

        // Resolve Clash dialer-proxy into sing-box Node.detour after nodes & groups are mapped.
        if (pendingDialerByNodeId.isNotEmpty()) {
            for (i in nodes.indices) {
                val n = nodes[i]
                val rawDialer = pendingDialerByNodeId[n.id] ?: continue
                val targetId = nameToNode[rawDialer] ?: groupIds[rawDialer]
                if (targetId == null || targetId == n.id) {
                    return ParseOutcome.fail(
                        listOf(Diagnostic(Codes.E_VALIDATE_002, "proxies.${n.name}.dialer-proxy", "前置代理不存在或指向自身", Diagnostic.SEV_ERROR)),
                        warnings,
                    )
                } else {
                    nodes[i] = n.copy(detour = targetId)
                }
            }
        }

        // Rule providers.
        val ruleSets = mutableListOf<RuleSet>()
        val ruleSetByName = LinkedHashMap<String, String>()
        val rp = asMap(root["rule-providers"]) ?: emptyMap()
        val usedRuleSetIds = HashSet<String>()
        for ((name, value) in rp) {
            val where = "rule-providers.$name"
            val map = asMap(value)
            if (map == null) {
                warn(warnings, Codes.W_IMPORT_PROVIDER_UNSUPPORTED, where, "规则源定义无效，已跳过")
                continue
            }
            val type = asString(map["type"])?.trim()?.lowercase().orEmpty()
            val url = asString(map["url"])?.trim().orEmpty()
            if (type != "http" || (!url.startsWith("http://") && !url.startsWith("https://"))) {
                warn(warnings, Codes.W_IMPORT_PROVIDER_UNSUPPORTED, where, "仅支持 HTTP(S) 规则源，已跳过")
                continue
            }
            val behavior = asString(map["behavior"])?.trim()?.lowercase().orEmpty()
            if (behavior !in setOf(RuleSet.BEHAVIOR_DOMAIN, RuleSet.BEHAVIOR_IPCIDR, RuleSet.BEHAVIOR_CLASSICAL)) {
                warn(warnings, Codes.W_IMPORT_PROVIDER_UNSUPPORTED, where, "不支持的规则源行为 $behavior，已跳过")
                continue
            }
            val format = (asString(map["format"])?.trim()?.lowercase().orEmpty()).ifEmpty { RuleSet.FORMAT_YAML }
            if (format !in setOf(RuleSet.FORMAT_YAML, RuleSet.FORMAT_TEXT)) {
                warn(warnings, Codes.W_IMPORT_PROVIDER_UNSUPPORTED, where, "不支持的规则源格式 $format，已跳过")
                continue
            }
            if (name in ruleSetByName) continue
            val base = Hashing.shortId("rs_", name)
            var id = base
            var suffix = 2
            while (!usedRuleSetIds.add(id)) id = "${base}_${suffix++}"
            ruleSetByName[name] = id
            ruleSets += RuleSet(id = id, name = name, behavior = behavior, format = format, url = url)
        }

        // Rules.
        val rules = mutableListOf<Rule>()
        var sawMatch = false
        val rulesRaw = asList(root["rules"]) ?: emptyList()
        var ridx = 0
        for (entry in rulesRaw) {
            val where = "rules[$ridx]"
            ridx++
            val line = asString(entry)?.trim().orEmpty()
            if (line.isEmpty()) continue
            if (sawMatch) {
                warn(warnings, Codes.W_IMPORT_AFTER_MATCH, where, "MATCH 之后的规则已忽略")
                continue
            }
            val parts = line.split(',').map { it.trim() }
            val rawType = parts.getOrNull(0)?.uppercase()?.replace('-', '_') ?: continue
            if (rawType == "MATCH") {
                if (parts.size < 2) {
                    warn(warnings, Codes.W_IMPORT_RULE_TYPE, where, "MATCH 缺少目标，已跳过")
                    continue
                }
                val target = resolveTarget(parts[1], nameToNode, groupIds)
                if (target == null) {
                    warn(warnings, Codes.W_IMPORT_TARGET_MISSING, where, "MATCH 目标「${parts[1]}」不存在")
                    continue
                }
                rules += Rule(type = RuleTypes.MATCH, value = null, target = target)
                sawMatch = true
                continue
            }
            val type = when (rawType) {
                "DOMAIN" -> RuleTypes.DOMAIN
                "DOMAIN_SUFFIX" -> RuleTypes.DOMAIN_SUFFIX
                "DOMAIN_KEYWORD" -> RuleTypes.DOMAIN_KEYWORD
                "IP_CIDR" -> RuleTypes.IP_CIDR
                "IP_CIDR6" -> RuleTypes.IP_CIDR6
                "GEOIP" -> RuleTypes.GEOIP
                "GEOSITE" -> RuleTypes.GEOSITE
                "RULE_SET" -> RuleTypes.RULE_SET
                else -> null
            }
            if (type == null) {
                warn(warnings, Codes.W_IMPORT_RULE_TYPE, where, "不支持的规则类型 $rawType，已跳过")
                continue
            }
            if (parts.size < 3) {
                warn(warnings, Codes.W_IMPORT_RULE_TYPE, where, "规则格式不完整，已跳过")
                continue
            }
            var value = parts[1]
            val target = resolveTarget(parts[2], nameToNode, groupIds)
            if (target == null) {
                warn(warnings, Codes.W_IMPORT_TARGET_MISSING, where, "规则目标「${parts[2]}」不存在，已跳过")
                continue
            }
            var noResolve: Boolean? = null
            for (opt in parts.drop(3)) {
                when (opt.lowercase()) {
                    "no-resolve" -> noResolve = true
                    else -> warn(warnings, Codes.W_IMPORT_RULE_OPTION, where, "规则选项「$opt」无法保留，已忽略")
                }
            }
            when (type) {
                RuleTypes.DOMAIN, RuleTypes.DOMAIN_SUFFIX, RuleTypes.DOMAIN_KEYWORD -> {
                    value = value.lowercase()
                    if (value.isBlank()) {
                        warn(warnings, Codes.W_IMPORT_RULE_TYPE, where, "域名规则值为空，已跳过")
                        continue
                    }
                }
                RuleTypes.IP_CIDR -> if (!NetUtil.isCidr(value, false)) {
                    warn(warnings, Codes.W_IMPORT_RULE_TYPE, where, "IPv4 CIDR 无效，已跳过")
                    continue
                }
                RuleTypes.IP_CIDR6 -> if (!NetUtil.isCidr(value, true)) {
                    warn(warnings, Codes.W_IMPORT_RULE_TYPE, where, "IPv6 CIDR 无效，已跳过")
                    continue
                }
                RuleTypes.GEOIP, RuleTypes.GEOSITE -> {
                    value = value.lowercase()
                    if (!Regex("^[a-z0-9-]+$").matches(value)) {
                        warn(warnings, Codes.W_IMPORT_RULE_TYPE, where, "GEO 代码无效，已跳过")
                        continue
                    }
                }
                RuleTypes.RULE_SET -> {
                    val id = ruleSetByName[parts[1]]
                    if (id == null) {
                        warn(warnings, Codes.W_IMPORT_RULE_SOURCE_MISSING, where, "规则源「$value」不存在或不受支持，已跳过")
                        continue
                    }
                    value = id
                }
                else -> Unit
            }
            if (noResolve != null && type !in RuleTypes.IP_TYPES && type != RuleTypes.RULE_SET) {
                warn(warnings, Codes.W_IMPORT_RULE_OPTION, where, "非 IP 规则忽略 no-resolve")
                noResolve = null
            }
            rules += Rule(type = type, value = value, target = target, noResolve = noResolve)
        }

        val dns = parseDns(asMap(root["dns"]), warnings)

        if (nodes.isEmpty()) {
            return ParseOutcome.fail(
                listOf(Diagnostic(Codes.E_SUB_EMPTY_NODES, "proxies", "订阅未包含可用节点", Diagnostic.SEV_ERROR)),
                warnings,
                notices = inlineNotices,
                inlineMeta = inlineMeta,
                validFormatEmptyNodes = true,
            )
        }
        return Normalizer.complete(ctx, nodes, groups, rules, ruleSets, dns, warnings, inlineMeta = inlineMeta)
    }

    private fun resolveTarget(name: String, nameToNode: Map<String, String>, groupIds: Map<String, String>): String? {
        return when {
            name.equals("DIRECT", ignoreCase = true) -> Targets.DIRECT
            name.equals("REJECT", ignoreCase = true) -> Targets.REJECT
            name in nameToNode -> nameToNode[name]
            name in groupIds -> groupIds[name]
            else -> null
        }
    }

    private fun parseDns(dnsMap: Map<String, Any?>?, warnings: MutableList<Diagnostic>): DnsConfig {
        val defaults = DnsConfig()
        if (dnsMap == null) return defaults
        var fakeIp = defaults.fakeIp
        val mode = asString(dnsMap["enhanced-mode"])?.trim()?.lowercase()
        if (!mode.isNullOrEmpty()) {
            when (mode) {
                "fake-ip" -> fakeIp = true
                "redir-host" -> fakeIp = false
                else -> warn(warnings, Codes.W_IMPORT_DNS_DEGRADED, "dns.enhanced-mode", "不支持的 DNS 模式「$mode」，保留默认 Fake-IP")
            }
        }
        var direct = defaults.directDns
        var foundDirect = false
        var remote = defaults.remoteDoh
        var foundRemote = false
        val nameserver = asList(dnsMap["nameserver"])?.mapNotNull { asString(it)?.trim() } ?: emptyList()
        val fallback = asList(dnsMap["fallback"])?.mapNotNull { asString(it)?.trim() } ?: emptyList()
        for (entry in nameserver + fallback) {
            val plain = entry.substringBefore('#').trim()
            if (!foundDirect && NetUtil.isIpv4(plain)) {
                direct = plain
                foundDirect = true
            } else if (!foundRemote && plain.startsWith("https://", ignoreCase = true) && NetUtil.isValidHttpsUrl(plain)) {
                remote = plain
                foundRemote = true
            } else if (!foundDirect && (plain.startsWith("tls://", ignoreCase = true) && NetUtil.parseTlsDns(plain) != null)) {
                direct = plain
                foundDirect = true
            } else if (plain.startsWith("tls://") || plain.startsWith("quic://") || plain.startsWith("dhcp://") || plain == "system" || plain.contains(':')) {
                warn(warnings, Codes.W_IMPORT_DNS_DEGRADED, "dns.nameserver", "无法无损转换的 DNS 设置「${sanitizeDnsEntry(entry)}」已忽略")
            }
        }
        val unsupportedKeys = dnsMap.keys.filter { it !in setOf("enhanced-mode", "nameserver", "fallback", "enable", "ipv6", "listen", "default-nameserver") }
        if (unsupportedKeys.isNotEmpty()) {
            warn(warnings, Codes.W_IMPORT_DNS_DEGRADED, "dns", "部分 DNS 设置无法无损转换，已保留默认值：${unsupportedKeys.joinToString("、")}")
        }
        return DnsConfig(fakeIp = fakeIp, directDns = direct, remoteDoh = remote)
    }

    private fun sanitizeDnsEntry(entry: String): String {
        // Avoid echoing URLs with embedded credentials or tokens.
        val scheme = entry.substringBefore("://", "")
        return if (scheme.isNotEmpty()) "$scheme://…" else entry.take(32)
    }

    private fun parseProxy(map: Map<String, Any?>, where: String, warnings: MutableList<Diagnostic>): Node? {
        val rawType = asString(map["type"])?.trim()?.lowercase().orEmpty()
        val type = when (rawType) {
            "ss", "shadowsocks" -> NodeTypes.SHADOWSOCKS
            "vmess" -> NodeTypes.VMESS
            "vless" -> NodeTypes.VLESS
            "trojan" -> NodeTypes.TROJAN
            "hysteria2", "hy2" -> NodeTypes.HYSTERIA2
            "tuic" -> NodeTypes.TUIC
            "wireguard", "wg" -> NodeTypes.WIREGUARD
            "anytls" -> NodeTypes.ANYTLS
            "socks5", "socks" -> NodeTypes.SOCKS
            "http" -> NodeTypes.HTTP
            else -> {
                warn(warnings, Codes.W_IMPORT_NODE_TYPE, where, "不支持的节点类型「$rawType」，已跳过")
                return null
            }
        }
        val server = asString(map["server"])?.trim()?.removePrefix("[")?.removeSuffix("]")?.removeSuffix("]")?.trim().orEmpty()
        val port = asInt(map["port"])
        if (server.isEmpty() || !NetUtil.isValidHost(server) || !ParseUtil.isValidPort(port)) {
            warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "服务器地址或端口无效，已跳过")
            return null
        }
        val name = ParseUtil.sanitizeName(asString(map["name"])?.trim()?.ifEmpty { null } ?: "$server:$port")
        // Non-critical unknown fields.
        for (key in map.keys) {
            if (key !in knownProxyKeys) {
                warn(warnings, Codes.W_IMPORT_FIELD_IGNORED, where, "字段「$key」不受支持，已忽略")
            }
        }

        var tls: TlsConfig? = null
        val params: NodeParams
        when (type) {
            NodeTypes.SHADOWSOCKS -> {
                var method = asString(map["cipher"])?.trim().orEmpty()
                if (method.isEmpty()) method = asString(map["method"])?.trim().orEmpty()
                if (com.wisp.core.model.Shadowsocks2022.is2022Method(method)) method = method.lowercase()
                val password = asString(map["password"]) ?: ""
                if (method.isEmpty() || password.isEmpty()) {
                    warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "Shadowsocks 缺少加密方式或密码，已跳过")
                    return null
                }
                if (com.wisp.core.model.Shadowsocks2022.is2022Method(method)) {
                    val expected = com.wisp.core.model.Shadowsocks2022.requiredKeyBytes(method)
                    if (expected == null) {
                        warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "不支持的 Shadowsocks 2022 加密方式「$method」，已跳过")
                        return null
                    }
                    if (!com.wisp.core.model.Shadowsocks2022.isValidPassword(method, password)) {
                        warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "Shadowsocks 2022 密钥格式无效（需 $expected 字节 Base64），已跳过")
                        return null
                    }
                }
                val pluginRes = parseSsPlugin(map, where, warnings)
                if (pluginRes === SKIP) return null
                val pluginOptsText = pluginRes as? String
                val plugin = asString(map["plugin"])?.trim()?.lowercase()
                var pluginName: String? = null
                var pluginOpts: String? = null
                when (plugin) {
                    null, "" -> Unit
                    "obfs", "simple-obfs", "obfs-local" -> {
                        pluginName = "obfs-local"
                        pluginOpts = pluginOptsText
                    }
                    "v2ray-plugin" -> {
                        pluginName = "v2ray-plugin"
                        pluginOpts = pluginOptsText
                    }
                    else -> {
                        warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "不支持的 Shadowsocks 插件「$plugin」，已跳过")
                        return null
                    }
                }
                params = NodeParams(method = method, password = password, plugin = pluginName, pluginOpts = pluginOpts)
                tls = null
            }
            NodeTypes.VMESS -> {
                val uuid = asString(map["uuid"])?.trim().orEmpty()
                if (!NetUtil.isUuid(uuid)) {
                    warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "VMess UUID 无效，已跳过")
                    return null
                }
                val alterId = (asInt(map["alterId"]) ?: asInt(map["alterid"]) ?: 0).coerceAtLeast(0)
                val cipher = asString(map["cipher"])?.trim()?.lowercase()
                val security = when {
                    cipher.isNullOrEmpty() || cipher == "auto" -> "auto"
                    cipher in setOf("none", "zero", "aes-128-gcm", "chacha20-poly1305", "aes-128-ctr") -> cipher
                    else -> {
                        warn(warnings, Codes.W_IMPORT_FIELD_IGNORED, where, "未知 VMess 加密方式「$cipher」，已使用 auto")
                        "auto"
                    }
                }
                params = NodeParams(uuid = uuid, alterId = alterId, security = security)
                run {
                    val r = parseClashTls(map, type, where, warnings)
                    if (r === SKIP) return null
                    tls = r as? TlsConfig
                }
            }
            NodeTypes.VLESS -> {
                val uuid = asString(map["uuid"])?.trim().orEmpty()
                if (!NetUtil.isUuid(uuid)) {
                    warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "VLESS UUID 无效，已跳过")
                    return null
                }
                params = NodeParams(uuid = uuid, flow = asString(map["flow"])?.trim()?.ifEmpty { null })
                run {
                    val r = parseClashTls(map, type, where, warnings)
                    if (r === SKIP) return null
                    tls = r as? TlsConfig
                }
            }
            NodeTypes.TROJAN -> {
                val password = asString(map["password"]) ?: ""
                if (password.isEmpty()) {
                    warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "Trojan 缺少密码，已跳过")
                    return null
                }
                params = NodeParams(password = password)
                run {
                    val r = parseClashTls(map, type, where, warnings)
                    if (r === SKIP) return null
                    tls = r as? TlsConfig
                }
            }
            NodeTypes.HYSTERIA2 -> {
                val password = asString(map["password"]) ?: ""
                if (password.isEmpty()) {
                    warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "Hysteria2 缺少密码，已跳过")
                    return null
                }
                var obfs: Obfs? = null
                val obfsType = asString(map["obfs"])?.trim()?.lowercase().orEmpty()
                if (obfsType.isNotEmpty()) {
                    val obfsPassword = asString(map["obfs-password"]) ?: ""
                    if (obfsType != "salamander" || obfsPassword.isEmpty()) {
                        warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "不支持的 Hysteria2 混淆配置，已跳过")
                        return null
                    }
                    obfs = Obfs(obfsType, obfsPassword)
                }
                val hopPorts = ParseUtil.parsePortHoppingRanges(asString(map["ports"]))
                val hopInterval = asString(map["hop-interval"])?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                    if (raw.all(Char::isDigit)) "${raw}s" else raw
                }
                params = NodeParams(
                    password = password, obfs = obfs,
                    upMbps = ParseUtil.parseBandwidthMbps(map["up"]),
                    downMbps = ParseUtil.parseBandwidthMbps(map["down"]),
                    serverPorts = hopPorts,
                    hopInterval = if (hopPorts != null) hopInterval else null,
                )
                run {
                    val r = parseClashTls(map, type, where, warnings)
                    if (r === SKIP) return null
                    tls = r as? TlsConfig
                }
            }
            NodeTypes.WIREGUARD -> {
                val peer0 = asList(map["peers"])?.firstOrNull()?.let(::asMap)
                val privateKey = asString(map["private-key"])?.trim().orEmpty()
                val publicKey = (asString(map["public-key"]) ?: asString(peer0?.get("public-key")))?.trim().orEmpty()
                val psk = (asString(map["pre-shared-key"]) ?: asString(map["preshared-key"]) ?: asString(peer0?.get("pre-shared-key")))
                    ?.trim()?.ifEmpty { null }
                val addrs = buildList {
                    asString(map["ip"])?.split(',')?.mapNotNull { ParseUtil.normalizeLocalAddress(it) }?.let(::addAll)
                    asString(map["ipv6"])?.split(',')?.mapNotNull { ParseUtil.normalizeLocalAddress(it) }?.let(::addAll)
                }.distinct()
                if (privateKey.isEmpty() || publicKey.isEmpty() || addrs.isEmpty()) {
                    warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "WireGuard 缺少私钥、公钥或本地 IP，已跳过")
                    return null
                }
                val reserved = ParseUtil.parseWireGuardReserved(map["reserved"] ?: peer0?.get("reserved"))
                val mtu = asInt(map["mtu"])?.takeIf { it in 1280..9000 }
                params = NodeParams(
                    privateKey = privateKey,
                    peerPublicKey = publicKey,
                    preSharedKey = psk,
                    localAddress = addrs,
                    reserved = reserved,
                    mtu = mtu,
                )
                tls = null
            }
            NodeTypes.ANYTLS -> {
                val password = asString(map["password"]) ?: ""
                if (password.isEmpty()) {
                    warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "AnyTLS 缺少密码，已跳过")
                    return null
                }
                val checkInt = asString(map["idle-session-check-interval"])?.trim()?.takeIf { it.isNotEmpty() }
                    ?.let { if (it.all(Char::isDigit)) "${it}s" else it }
                val timeout = asString(map["idle-session-timeout"])?.trim()?.takeIf { it.isNotEmpty() }
                    ?.let { if (it.all(Char::isDigit)) "${it}s" else it }
                val minIdle = asInt(map["min-idle-session"])?.takeIf { it >= 0 }
                params = NodeParams(
                    password = password,
                    idleSessionCheckInterval = checkInt,
                    idleSessionTimeout = timeout,
                    minIdleSession = minIdle,
                )
                run {
                    val r = parseClashTls(map, type, where, warnings)
                    if (r === SKIP) return null
                    tls = r as? TlsConfig
                }
            }
            NodeTypes.TUIC -> {
                val uuid = asString(map["uuid"])?.trim().orEmpty()
                val password = asString(map["password"]) ?: ""
                if (!NetUtil.isUuid(uuid) || password.isEmpty()) {
                    warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "TUIC 缺少有效 UUID 或密码，已跳过")
                    return null
                }
                params = NodeParams(
                    uuid = uuid, password = password,
                    congestionControl = asString(map["congestion-controller"])?.trim()?.ifEmpty { null },
                    udpRelayMode = asString(map["udp-relay-mode"])?.trim()?.ifEmpty { null },
                )
                run {
                    val r = parseClashTls(map, type, where, warnings)
                    if (r === SKIP) return null
                    tls = r as? TlsConfig
                }
            }
            NodeTypes.SOCKS -> {
                params = NodeParams(
                    username = asString(map["username"])?.takeIf { it.isNotEmpty() },
                    password = asString(map["password"])?.takeIf { it.isNotEmpty() },
                )
                tls = null
            }
            NodeTypes.HTTP -> {
                params = NodeParams(
                    username = asString(map["username"])?.takeIf { it.isNotEmpty() },
                    password = asString(map["password"])?.takeIf { it.isNotEmpty() },
                )
                run {
                    val r = parseClashTls(map, type, where, warnings)
                    if (r === SKIP) return null
                    tls = r as? TlsConfig
                }
            }
            else -> return null
        }

        val transportRes = parseClashTransport(map, type, where, warnings)
        if (transportRes === SKIP) return null
        val transport = transportRes as? Transport

        return Node(
            name = name, type = type, server = server, port = port!!,
            params = params, tls = tls, transport = transport,
        )
    }

    private val SKIP = Any()

    private fun parseSsPlugin(map: Map<String, Any?>, where: String, warnings: MutableList<Diagnostic>): Any? {
        // Returns option string, or SKIP when the plugin options are invalid.
        val plugin = asString(map["plugin"])?.trim()?.lowercase() ?: return ""
        val opts = asMap(map["plugin-opts"]) ?: emptyMap()
        return when (plugin) {
            "obfs", "simple-obfs", "obfs-local" -> {
                val mode = asString(opts["mode"])?.trim()?.lowercase().orEmpty()
                if (mode != "http" && mode != "tls") {
                    warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "simple-obfs 缺少有效的 mode，已跳过")
                    return SKIP
                }
                val sb = StringBuilder("obfs=$mode")
                asString(opts["host"])?.trim()?.ifEmpty { null }?.let { sb.append(";obfs-host=$it") }
                sb.toString()
            }
            "v2ray-plugin" -> {
                val sb = StringBuilder()
                val mode = asString(opts["mode"])?.trim()?.ifEmpty { null } ?: "websocket"
                sb.append("mode=$mode")
                asString(opts["host"])?.trim()?.ifEmpty { null }?.let { sb.append(";host=$it") }
                asString(opts["path"])?.trim()?.ifEmpty { null }?.let { sb.append(";path=$it") }
                if (asBool(opts["tls"])) sb.append(";tls")
                if (opts["mux"] != null && asBool(opts["mux"])) {
                    warn(warnings, Codes.W_IMPORT_LINK_DEGRADED, where, "v2ray-plugin mux 选项无法保留，已忽略")
                }
                sb.toString()
            }
            else -> plugin // handled by caller as unsupported
        }
    }

    private fun parseClashTls(map: Map<String, Any?>, type: String, where: String, warnings: MutableList<Diagnostic>): Any? {
        val requiresTls = type in setOf(NodeTypes.TROJAN, NodeTypes.HYSTERIA2, NodeTypes.TUIC, NodeTypes.ANYTLS)
        val tlsField = map["tls"]
        val enabled = when {
            requiresTls -> {
                if (tlsField != null && !asBool(tlsField)) {
                    warn(warnings, Codes.W_IMPORT_FIELD_IGNORED, where, "该协议始终启用 TLS，已忽略 tls=false")
                }
                true
            }
            tlsField is Map<*, *> -> true
            tlsField != null -> asBool(tlsField)
            else -> false
        }
        val realityMap = asMap(map["reality-opts"])
        val tlsMap = asMap(tlsField)
        val sni = ParseUtil.firstNonBlank(
            asString(map["servername"]),
            asString(map["sni"]),
            asString(tlsMap?.get("servername")),
            asString(tlsMap?.get("sni")),
        )?.trim()
        val insecure = asBool(map["skip-cert-verify"]) || asBool(tlsMap?.get("skip-cert-verify"))
        val alpnRaw = map["alpn"] ?: tlsMap?.get("alpn")
        val alpn = when (alpnRaw) {
            is List<*> -> alpnRaw.mapNotNull { it?.toString()?.trim() }.filter { it.isNotEmpty() }.ifEmpty { null }
            is String -> ParseUtil.normalizeAlpn(alpnRaw)
            else -> null
        }
        val fpRaw = ParseUtil.firstNonBlank(
            asString(map["client-fingerprint"]),
            asString(map["fingerprint"]),
            asString(tlsMap?.get("client-fingerprint")),
        )?.trim()
        val fp = ParseUtil.normalizeFingerprint(fpRaw)
        if (!fpRaw.isNullOrBlank() && fp == null) {
            warn(warnings, Codes.W_IMPORT_FIELD_IGNORED, where, "无法识别的 TLS 指纹「$fpRaw」已忽略")
        }
        var reality: Reality? = null
        if (realityMap != null) {
            if (type != NodeTypes.VLESS) {
                warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "Reality 仅支持 VLESS，已跳过")
                return SKIP
            }
            val publicKey = asString(realityMap["public-key"])?.trim().orEmpty()
            if (publicKey.isEmpty()) {
                warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "Reality 缺少公钥，已跳过")
                return SKIP
            }
            reality = Reality(publicKey, asString(realityMap["short-id"])?.trim()?.ifEmpty { null })
        }
        if (reality != null) {
            return TlsConfig(enabled = true, sni = sni, insecure = if (insecure) true else null, alpn = alpn, fingerprint = fp, reality = reality)
        }
        if (!enabled) return null
        // Represent "explicitly disabled" for VMess/VLESS as null (no TLS field in IR means no TLS).
        return TlsConfig(enabled = true, sni = sni?.ifEmpty { null }, insecure = if (insecure) true else null, alpn = alpn, fingerprint = fp)
    }

    private fun parseClashTransport(map: Map<String, Any?>, type: String, where: String, warnings: MutableList<Diagnostic>): Any? {
        if (type !in setOf(NodeTypes.VMESS, NodeTypes.VLESS, NodeTypes.TROJAN)) {
            // ss/hysteria2/tuic do not carry a transport layer.
            val net = asString(map["network"])?.trim()?.lowercase()
            if (!net.isNullOrEmpty() && net != "tcp") {
                warn(warnings, Codes.W_IMPORT_FIELD_IGNORED, where, "该协议不支持自定义传输，已忽略 network=$net")
            }
            return null
        }
        val network = asString(map["network"])?.trim()?.lowercase().orEmpty().ifEmpty { "tcp" }
        return when (network) {
            "tcp" -> null
            "ws" -> {
                val opts = asMap(map["ws-opts"]) ?: emptyMap()
                val headersRaw = asMap(opts["headers"]) ?: emptyMap()
                val headers = LinkedHashMap<String, String>()
                var host: String? = null
                for ((k, v) in headersRaw) {
                    val sv = v?.toString() ?: continue
                    if (k.equals("Host", ignoreCase = true)) host = sv else headers[k] = sv
                }
                // Clash also accepts top-level ws-opts? Keep only documented ws-opts.
                val path = asString(opts["path"])?.trim()?.ifEmpty { null } ?: "/"
                Transport(type = "ws", path = path, host = host, headers = headers.ifEmpty { null })
            }
            "grpc" -> {
                val opts = asMap(map["grpc-opts"]) ?: emptyMap()
                val service = asString(opts["grpc-service-name"])?.trim().orEmpty()
                if (service.isEmpty()) {
                    warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "gRPC 缺少服务名，已跳过")
                    return SKIP
                }
                Transport(type = "grpc", serviceName = service)
            }
            "h2" -> {
                val opts = asMap(map["h2-opts"]) ?: emptyMap()
                val path = asString(opts["path"])?.trim()?.ifEmpty { null }
                val hosts = (opts["host"] as? List<*>)?.mapNotNull { it?.toString()?.trim() }?.filter { it.isNotEmpty() }
                Transport(type = "http", path = path, host = hosts?.joinToString(",")?.ifEmpty { null })
            }
            "httpupgrade" -> {
                val opts = asMap(map["httpupgrade-opts"]) ?: asMap(map["ws-opts"]) ?: emptyMap()
                val headersRaw = asMap(opts["headers"]) ?: emptyMap()
                val headers = LinkedHashMap<String, String>()
                var host: String? = asString(opts["host"])?.trim()?.ifEmpty { null }
                for ((k, v) in headersRaw) {
                    val sv = v?.toString() ?: continue
                    if (k.equals("Host", ignoreCase = true) && host == null) host = sv else headers[k] = sv
                }
                val path = asString(opts["path"])?.trim()?.ifEmpty { null } ?: "/"
                Transport(type = "httpupgrade", path = path, host = host, headers = headers.ifEmpty { null })
            }
            else -> {
                warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "不支持的传输类型「$network」，已跳过")
                SKIP
            }
        }
    }
}
