package com.wisp.core.compile

import com.wisp.core.convert.RuleSetConverter
import com.wisp.core.model.Codes
import com.wisp.core.model.Diagnostic
import com.wisp.core.model.DnsConfig
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.Reserved
import com.wisp.core.model.Rule
import com.wisp.core.model.RuleSet
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.TlsConfig
import com.wisp.core.model.Transport
import com.wisp.core.model.WispConfig
import com.wisp.core.util.NetUtil
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Pure, deterministic WispConfig -> sing-box config compiler (CONTRACT §4).
 * No IO, no clock, no network. Same input bytes always yield the same output bytes.
 */
object Compiler {
    const val TUN_TAG = "tun-in"
    const val DNS_DIRECT = "dns-direct"
    const val DNS_REMOTE = "dns-remote"
    const val DNS_FAKEIP = "dns-fakeip"
    const val GEOSITE_CN_TAG = "geosite-cn"
    private const val FAKEIP_RANGE = "198.18.0.0/15"

    fun compile(
        config: WispConfig,
        mode: ProxyMode,
        settings: EffectiveSettings,
        selections: Map<String, String> = emptyMap(),
        resources: ResourceSnapshot = ResourceSnapshot(),
    ): CompileResult {
        require(mode != ProxyMode.DIRECT) { "direct mode does not compile a config" }
        val warnings = mutableListOf<Diagnostic>()
        val ruleMode = mode == ProxyMode.RULE
        val defaultProxyTag = outboundTag(config.defaultProxy)
        val ruleSetFiles = LinkedHashMap<String, ByteArray>()
        val ruleSetDirPrefix = resources.workDirRel.trimEnd('/') + "/rule_sets"

        // Resolve which geo/rule-set resources can be used.
        val availableGeoip = resources.geoipFiles.keys
        val availableGeosite = resources.geositeFiles.keys
        val convertedRuleSets = LinkedHashMap<String, String>()
        for (rs in config.ruleSets) {
            val content = resources.ruleSetContents[rs.id] ?: continue
            try {
                convertedRuleSets[rs.id] = RuleSetConverter.convert(rs.behavior, rs.format, content)
            } catch (_: Exception) {
                // Treated as missing during compilation; reported below if referenced.
            }
        }

        val declaredGeoip = LinkedHashSet<String>()
        val declaredGeosite = LinkedHashSet<String>()
        val declaredRuleSets = LinkedHashSet<String>()

        fun tagFor(target: String): String = when (target) {
            Targets.DIRECT -> Reserved.DIRECT_OUTBOUND
            else -> target
        }

        // Business rules (rule mode only).
        val businessRules = mutableListOf<JsonObject>()
        var finalTag = defaultProxyTag
        var matchIsReject = false
        if (ruleMode) {
            for (rule in config.rules) {
                if (rule.type == RuleTypes.MATCH) {
                    if (rule.target == Targets.REJECT) matchIsReject = true else finalTag = tagFor(rule.target)
                    continue
                }
                val compiled = compileRule(
                    rule, config, resources, availableGeoip, availableGeosite, convertedRuleSets,
                    declaredGeoip, declaredGeosite, declaredRuleSets, warnings,
                ) ?: continue
                businessRules += compiled
            }
        }

        // Route rule sets + files.
        val routeRuleSets = mutableListOf<JsonObject>()
        for (code in declaredGeoip.sorted()) {
            val bytes = resources.geoipFiles[code] ?: continue
            val rel = "$ruleSetDirPrefix/geoip-$code.srs"
            ruleSetFiles[rel] = bytes
            routeRuleSets += buildJsonObject {
                put("type", "local")
                put("tag", "geoip-$code")
                put("format", "binary")
                put("path", rel)
            }
        }
        for (code in declaredGeosite.sorted()) {
            val bytes = resources.geositeFiles[code] ?: continue
            val rel = "$ruleSetDirPrefix/geosite-$code.srs"
            ruleSetFiles[rel] = bytes
            routeRuleSets += buildJsonObject {
                put("type", "local")
                put("tag", "geosite-$code")
                put("format", "binary")
                put("path", rel)
            }
        }
        for (rsId in config.ruleSets.map { it.id }) {
            if (rsId !in declaredRuleSets) continue
            val json = convertedRuleSets[rsId] ?: continue
            val rel = "$ruleSetDirPrefix/$rsId.json"
            ruleSetFiles[rel] = json.toByteArray(Charsets.UTF_8)
            routeRuleSets += buildJsonObject {
                put("type", "local")
                put("tag", rsId)
                put("format", "source")
                put("path", rel)
            }
        }

        // DNS direct-exception for geosite-cn in rule mode.
        var dnsDirectException = false
        if (ruleMode) {
            if ("cn" in availableGeosite) {
                dnsDirectException = true
                if (declaredGeosite.add("cn")) {
                    val bytes = resources.geositeFiles.getValue("cn")
                    val rel = "$ruleSetDirPrefix/geosite-cn.srs"
                    ruleSetFiles[rel] = bytes
                    // routeRuleSets order is rebuilt below to stay deterministic
                }
            } else {
                warnings += Diagnostic(
                    Codes.W_COMPILE_GEOSITE_CN_MISSING, "dns",
                    "缺少 geosite-cn 资源，已取消国内域名直连解析例外",
                )
            }
        }
        // Rebuild rule set declarations including any DNS-only geosite-cn, sorted deterministically.
        routeRuleSets.clear()
        for (code in declaredGeoip.sorted()) {
            if (code !in resources.geoipFiles) continue
            routeRuleSets += localBinaryRuleSet("geoip-$code", "$ruleSetDirPrefix/geoip-$code.srs")
        }
        for (code in declaredGeosite.sorted()) {
            if (code !in resources.geositeFiles) continue
            routeRuleSets += localBinaryRuleSet("geosite-$code", "$ruleSetDirPrefix/geosite-$code.srs")
        }
        for (rs in config.ruleSets) {
            if (rs.id !in declaredRuleSets || rs.id !in convertedRuleSets) continue
            routeRuleSets += localSourceRuleSet(rs.id, "$ruleSetDirPrefix/${rs.id}.json")
        }

        // Outbounds.
        val outbounds = mutableListOf<JsonObject>()
        outbounds += buildJsonObject {
            put("type", "direct")
            put("tag", Reserved.DIRECT_OUTBOUND)
        }
        for (node in config.nodes) outbounds += compileNode(node)
        for (group in config.groups) outbounds += compileGroup(group, config, settings, selections)

        // DNS.
        val dns = compileDns(config, ruleMode, settings, dnsDirectException, defaultProxyTag)

        // Route actions.
        val routeRules = mutableListOf<JsonObject>()
        routeRules += buildJsonObject { put("action", "sniff") }
        routeRules += buildJsonObject {
            put("protocol", "dns")
            put("action", "hijack-dns")
        }
        routeRules += businessRules
        if (ruleMode && matchIsReject) {
            routeRules += buildJsonObject { put("action", "reject") }
        }

        val tun = compileTun(settings)

        val root = buildJsonObject {
            put("log", buildJsonObject {
                put("level", normalizeLogLevel(settings.logLevel))
                put("timestamp", true)
            })
            put("dns", dns)
            put("inbounds", buildJsonArray { add(tun) })
            put("outbounds", JsonArray(outbounds))
            put("route", buildJsonObject {
                put("rules", JsonArray(routeRules))
                if (routeRuleSets.isNotEmpty()) put("rule_set", JsonArray(routeRuleSets))
                put("final", finalTag)
                put("auto_detect_interface", true)
                put("default_domain_resolver", DNS_DIRECT)
            })
        }
        return CompileResult(WispJsonCompact.encodeToString(JsonObject.serializer(), root), ruleSetFiles, warnings)
    }

    private val WispJsonCompact = kotlinx.serialization.json.Json { prettyPrint = true; prettyPrintIndent = "  " }

    private fun localBinaryRuleSet(tag: String, path: String) = buildJsonObject {
        put("type", "local")
        put("tag", tag)
        put("format", "binary")
        put("path", path)
    }

    private fun localSourceRuleSet(tag: String, path: String) = buildJsonObject {
        put("type", "local")
        put("tag", tag)
        put("format", "source")
        put("path", path)
    }

    private fun compileRule(
        rule: Rule, config: WispConfig, resources: ResourceSnapshot,
        availableGeoip: Set<String>, availableGeosite: Set<String>,
        convertedRuleSets: Map<String, String>,
        declaredGeoip: LinkedHashSet<String>, declaredGeosite: LinkedHashSet<String>,
        declaredRuleSets: LinkedHashSet<String>, warnings: MutableList<Diagnostic>,
    ): JsonObject? {
        fun skip(code: String, message: String): JsonObject? {
            warnings += Diagnostic(code, "rules.${rule.id}", message)
            return null
        }
        return when (rule.type) {
            RuleTypes.DOMAIN, RuleTypes.DOMAIN_SUFFIX, RuleTypes.DOMAIN_KEYWORD -> {
                val field = when (rule.type) {
                    RuleTypes.DOMAIN -> "domain"
                    RuleTypes.DOMAIN_SUFFIX -> "domain_suffix"
                    else -> "domain_keyword"
                }
                ruleWithTarget(rule, mapOf(field to listOf(rule.value ?: "")))
            }
            RuleTypes.IP_CIDR, RuleTypes.IP_CIDR6 -> ruleWithTarget(rule, mapOf("ip_cidr" to listOf(rule.value ?: "")))
            RuleTypes.GEOIP -> {
                val code = rule.value ?: ""
                if (code !in availableGeoip) {
                    skip(Codes.W_COMPILE_RESOURCE_MISSING, "缺少 geoip-$code 资源，已跳过该规则")
                } else {
                    declaredGeoip += code
                    ruleWithTarget(rule, mapOf("rule_set" to listOf("geoip-$code")))
                }
            }
            RuleTypes.GEOSITE -> {
                val code = rule.value ?: ""
                if (code !in availableGeosite) {
                    skip(Codes.W_COMPILE_RESOURCE_MISSING, "缺少 geosite-$code 资源，已跳过该规则")
                } else {
                    declaredGeosite += code
                    ruleWithTarget(rule, mapOf("rule_set" to listOf("geosite-$code")))
                }
            }
            RuleTypes.RULE_SET -> {
                val rsId = rule.value ?: ""
                if (rsId !in convertedRuleSets) {
                    skip(Codes.W_COMPILE_RESOURCE_MISSING, "规则集内容不可用，已跳过该规则")
                } else {
                    declaredRuleSets += rsId
                    ruleWithTarget(rule, mapOf("rule_set" to listOf(rsId)))
                }
            }
            else -> null
        }
    }

    private fun ruleWithTarget(rule: Rule, match: Map<String, List<String>>): JsonObject = buildJsonObject {
        for ((k, v) in match) putJsonArray(k) { v.forEach { add(JsonPrimitive(it)) } }
        if (rule.target == Targets.REJECT) {
            put("action", "reject")
        } else {
            put("action", "route")
            put("outbound", if (rule.target == Targets.DIRECT) Reserved.DIRECT_OUTBOUND else rule.target)
        }
    }

    private fun compileNode(node: Node): JsonObject = buildJsonObject {
        put("type", node.type)
        put("tag", node.id)
        put("server", node.server)
        put("server_port", node.port)
        put("domain_resolver", DNS_DIRECT)
        val p = node.params
        when (node.type) {
            NodeTypes.SHADOWSOCKS -> {
                put("method", p.method)
                put("password", p.password)
                p.plugin?.let { put("plugin", it) }
                p.pluginOpts?.let { put("plugin_opts", it) }
            }
            NodeTypes.VMESS -> {
                put("uuid", p.uuid)
                put("alter_id", p.alterId ?: 0)
                put("security", p.security ?: "auto")
            }
            NodeTypes.VLESS -> {
                put("uuid", p.uuid)
                if (!p.flow.isNullOrBlank()) put("flow", p.flow)
            }
            NodeTypes.TROJAN -> put("password", p.password)
            NodeTypes.HYSTERIA2 -> {
                put("password", p.password)
                p.obfs?.let { obfs ->
                    putJsonObject("obfs") {
                        put("type", obfs.type)
                        put("password", obfs.password)
                    }
                }
                p.upMbps?.let { put("up_mbps", it) }
                p.downMbps?.let { put("down_mbps", it) }
            }
            NodeTypes.TUIC -> {
                put("uuid", p.uuid)
                put("password", p.password)
                p.congestionControl?.let { put("congestion_control", it) }
                p.udpRelayMode?.let { put("udp_relay_mode", it) }
            }
        }
        val tlsRequired = node.type in setOf(NodeTypes.TROJAN, NodeTypes.HYSTERIA2, NodeTypes.TUIC)
        node.tls?.let { tls ->
            if (tls.enabled || tlsRequired) put("tls", compileTls(tls))
        }
        if (node.tls == null && tlsRequired) {
            put("tls", buildJsonObject { put("enabled", true) })
        }
        node.transport?.let { tr ->
            if (tr.type != "tcp") put("transport", compileTransport(tr))
        }
    }

    private fun compileTls(tls: TlsConfig): JsonObject = buildJsonObject {
        put("enabled", true)
        tls.sni?.takeIf { it.isNotBlank() }?.let { put("server_name", it) }
        if (tls.insecure == true) put("insecure", true)
        tls.alpn?.takeIf { it.isNotEmpty() }?.let { alpn ->
            putJsonArray("alpn") { alpn.forEach { add(JsonPrimitive(it)) } }
        }
        tls.fingerprint?.takeIf { it in Reserved.UTLS_FINGERPRINTS }?.let { fp ->
            putJsonObject("utls") {
                put("enabled", true)
                put("fingerprint", fp)
            }
        }
        tls.reality?.let { r ->
            putJsonObject("reality") {
                put("enabled", true)
                put("public_key", r.publicKey)
                r.shortId?.let { put("short_id", it) }
            }
        }
    }

    private fun compileTransport(tr: Transport): JsonObject = buildJsonObject {
        put("type", tr.type)
        when (tr.type) {
            "ws" -> {
                put("path", tr.path?.takeIf { it.isNotBlank() } ?: "/")
                val headers = LinkedHashMap<String, String>()
                if (!tr.host.isNullOrBlank()) headers["Host"] = tr.host
                tr.headers?.forEach { (k, v) -> headers[k] = v }
                if (headers.isNotEmpty()) putJsonObject("headers") { headers.forEach { (k, v) -> put(k, v) } }
            }
            "grpc" -> {
                tr.serviceName?.takeIf { it.isNotBlank() }?.let { put("service_name", it) }
            }
            "http" -> {
                tr.path?.takeIf { it.isNotBlank() }?.let { put("path", it) }
                if (!tr.host.isNullOrBlank()) {
                    val hosts = tr.host.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    putJsonArray("host") { hosts.forEach { add(JsonPrimitive(it)) } }
                }
            }
        }
    }

    private fun compileGroup(
        group: Group, config: WispConfig, settings: EffectiveSettings,
        selections: Map<String, String>,
    ): JsonObject = buildJsonObject {
        val type = if (group.type == GroupType.URL_TEST) "urltest" else "selector"
        put("type", type)
        put("tag", group.id)
        val memberTags = group.members.map { if (it == Targets.DIRECT) Reserved.DIRECT_OUTBOUND else it }
        putJsonArray("outbounds") { memberTags.forEach { add(JsonPrimitive(it)) } }
        if (type == "selector") {
            val saved = selections[group.id]
            val chosen = if (saved != null && saved in group.members) {
                if (saved == Targets.DIRECT) Reserved.DIRECT_OUTBOUND else saved
            } else {
                memberTags.first()
            }
            put("default", chosen)
        } else {
            put("url", group.url?.takeIf { it.isNotBlank() } ?: settings.speedtestUrl)
            put("interval", "${group.intervalSec}s")
            put("tolerance", group.toleranceMs)
        }
    }

    private fun compileDns(
        config: WispConfig, ruleMode: Boolean, settings: EffectiveSettings,
        dnsDirectException: Boolean, defaultProxyTag: String,
    ): JsonObject {
        val dnsSettings = DnsConfig(
            fakeIp = settings.fakeIp,
            directDns = settings.directDns,
            remoteDoh = settings.remoteDoh,
        )
        val parsedDoh = NetUtil.parseHttps(dnsSettings.remoteDoh)
        val servers = mutableListOf<JsonObject>()
        servers += buildJsonObject {
            put("type", "udp")
            put("tag", DNS_DIRECT)
            put("server", dnsSettings.directDns)
        }
        servers += buildJsonObject {
            put("type", "https")
            put("tag", DNS_REMOTE)
            put("server", parsedDoh?.host ?: "1.1.1.1")
            if (parsedDoh != null && parsedDoh.port != 443) put("server_port", parsedDoh.port)
            put("path", parsedDoh?.path ?: "/dns-query")
            put("detour", defaultProxyTag)
            put("domain_resolver", DNS_DIRECT)
            putJsonObject("tls") { put("enabled", true) }
        }
        if (dnsSettings.fakeIp) {
            servers += buildJsonObject {
                put("type", "fakeip")
                put("tag", DNS_FAKEIP)
                put("inet4_range", FAKEIP_RANGE)
            }
        }
        val rules = mutableListOf<JsonObject>()
        if (ruleMode && dnsDirectException) {
            rules += buildJsonObject {
                put("rule_set", GEOSITE_CN_TAG)
                put("server", DNS_DIRECT)
            }
        }
        if (dnsSettings.fakeIp) {
            rules += buildJsonObject {
                putJsonArray("query_type") { add(JsonPrimitive("A")) }
                put("server", DNS_FAKEIP)
            }
        }
        return buildJsonObject {
            put("servers", JsonArray(servers))
            if (rules.isNotEmpty()) put("rules", JsonArray(rules))
            put("final", DNS_REMOTE)
            put("reverse_mapping", true)
        }
    }

    private fun compileTun(settings: EffectiveSettings): JsonObject = buildJsonObject {
        put("type", "tun")
        put("tag", TUN_TAG)
        putJsonArray("address") {
            add(JsonPrimitive("172.19.0.1/30"))
            add(JsonPrimitive("fdfe:dcba:9876::1/126"))
        }
        put("mtu", 1500)
        put("auto_route", true)
        put("strict_route", true)
        when (settings.perAppMode) {
            PerAppMode.ALLOW -> if (settings.allowPackages.isNotEmpty()) {
                putJsonArray("include_package") { settings.allowPackages.distinct().sorted().forEach { add(JsonPrimitive(it)) } }
            }
            PerAppMode.DISALLOW -> if (settings.disallowPackages.isNotEmpty()) {
                putJsonArray("exclude_package") { settings.disallowPackages.distinct().sorted().forEach { add(JsonPrimitive(it)) } }
            }
            PerAppMode.ALL -> Unit
        }
    }

    private fun normalizeLogLevel(level: String): String {
        val l = level.lowercase()
        return if (l in setOf("trace", "debug", "info", "warn", "error", "fatal", "panic")) l else "info"
    }

    private fun outboundTag(target: String): String = when (target) {
        Targets.DIRECT -> Reserved.DIRECT_OUTBOUND
        else -> target
    }
}
