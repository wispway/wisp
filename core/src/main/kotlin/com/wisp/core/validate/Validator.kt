package com.wisp.core.validate

import com.wisp.core.model.Codes
import com.wisp.core.model.Diagnostic
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.Reserved
import com.wisp.core.model.RuleSet
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.SourceKind
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.util.NetUtil

/**
 * Structural validation for normalized IR v1 (CONTRACT §1.3, §9 codes E-VALIDATE-001..007).
 */
object Validator {

    fun validate(config: WispConfig): List<Diagnostic> {
        val errors = mutableListOf<Diagnostic>()
        fun err(code: String, where: String, message: String) {
            errors += Diagnostic(code, where, message, Diagnostic.SEV_ERROR)
        }

        // E-VALIDATE-001: top level.
        if (config.irVersion != 1) err(Codes.E_VALIDATE_001, "ir_version", "仅支持 IR 版本 1")
        if (!Regex("^p_[A-Za-z0-9_-]+$").matches(config.id)) err(Codes.E_VALIDATE_001, "id", "配置 ID 必须为 p_ 前缀")
        if (config.name.isBlank() || config.name.length > 64) err(Codes.E_VALIDATE_001, "name", "配置名需为 1～64 个字符")
        if (config.updatedAt.isBlank()) err(Codes.E_VALIDATE_001, "updated_at", "缺少更新时间")
        if (config.source.kind !in SourceKind.ALL) err(Codes.E_VALIDATE_001, "source.kind", "未知来源类型")
        config.source.url?.let { if (!it.startsWith("http://") && !it.startsWith("https://")) err(Codes.E_VALIDATE_001, "source.url", "来源地址无效") }
        if (config.nodes.isEmpty()) err(Codes.E_VALIDATE_001, "nodes", "至少需要一个节点")
        if (config.groups.isEmpty()) err(Codes.E_VALIDATE_001, "groups", "至少需要一个策略组")
        if (config.rules.isEmpty()) err(Codes.E_VALIDATE_001, "rules", "至少需要一条规则")
        if (config.nodes.size > 5000) err(Codes.E_VALIDATE_001, "nodes", "节点数量过多")

        // E-VALIDATE-002: nodes.
        val nodeIds = mutableSetOf<String>()
        config.nodes.forEachIndexed { i, node ->
            val where = "nodes[$i]"
            if (!node.id.startsWith("n_") || !nodeIds.add(node.id)) {
                err(Codes.E_VALIDATE_002, where, "节点 ID 重复或前缀无效")
            }
            if (node.type !in NodeTypes.ALL) err(Codes.E_VALIDATE_002, where, "不支持的节点类型：${node.type}")
            if (node.name.isBlank() || node.name.length > 128) err(Codes.E_VALIDATE_002, where, "节点名称无效")
            if (!NetUtil.isValidHost(node.server)) err(Codes.E_VALIDATE_002, where, "服务器地址无效")
            if (node.port !in 1..65535) err(Codes.E_VALIDATE_002, where, "端口需在 1～65535")
            val p = node.params
            when (node.type) {
                NodeTypes.SHADOWSOCKS -> {
                    if (p.method.isNullOrBlank()) err(Codes.E_VALIDATE_002, where, "缺少加密方式")
                    if (p.password.isNullOrBlank()) err(Codes.E_VALIDATE_002, where, "缺少密码")
                    if (com.wisp.core.model.Shadowsocks2022.is2022Method(p.method)) {
                        val expected = com.wisp.core.model.Shadowsocks2022.requiredKeyBytes(p.method)
                        if (expected == null) {
                            err(Codes.E_VALIDATE_002, where, "不支持的 Shadowsocks 2022 加密方式：${p.method}")
                        } else if (!com.wisp.core.model.Shadowsocks2022.isValidPassword(p.method, p.password)) {
                            err(Codes.E_VALIDATE_002, where, "Shadowsocks 2022 密钥需为 $expected 字节 Base64（支持多用户冒号分隔）")
                        }
                    }
                }
                NodeTypes.VMESS -> {
                    if (p.uuid.isNullOrBlank() || !NetUtil.isUuid(p.uuid)) err(Codes.E_VALIDATE_002, where, "UUID 无效")
                    if ((p.alterId ?: 0) < 0) err(Codes.E_VALIDATE_002, where, "alter_id 无效")
                    if (p.security != null && p.security !in setOf("auto", "none", "zero", "aes-128-gcm", "chacha20-poly1305", "aes-128-ctr")) {
                        err(Codes.E_VALIDATE_002, where, "加密方式无效")
                    }
                }
                NodeTypes.VLESS -> {
                    if (p.uuid.isNullOrBlank() || !NetUtil.isUuid(p.uuid)) err(Codes.E_VALIDATE_002, where, "UUID 无效")
                    if (node.tls?.reality != null && node.tls.enabled != true) err(Codes.E_VALIDATE_002, where, "Reality 需要启用 TLS")
                }
                NodeTypes.TROJAN -> {
                    if (p.password.isNullOrBlank()) err(Codes.E_VALIDATE_002, where, "缺少密码")
                    if (node.tls?.reality != null) err(Codes.E_VALIDATE_002, where, "Reality 仅支持 VLESS")
                }
                NodeTypes.HYSTERIA2 -> {
                    if (p.password.isNullOrBlank()) err(Codes.E_VALIDATE_002, where, "缺少密码")
                    p.obfs?.let { if (it.type.isBlank() || it.password.isBlank()) err(Codes.E_VALIDATE_002, where, "混淆参数不完整") }
                    if ((p.upMbps ?: 0) < 0 || (p.downMbps ?: 0) < 0) err(Codes.E_VALIDATE_002, where, "带宽值无效")
                    p.serverPorts?.forEach { spec ->
                        if (com.wisp.core.policy.CompositeRuleHelper.parsePortRange(spec) == null) {
                            err(Codes.E_VALIDATE_002, where, "Hysteria2 端口范围无效：$spec")
                        }
                    }
                    if (node.tls?.reality != null) err(Codes.E_VALIDATE_002, where, "Reality 仅支持 VLESS")
                }
                NodeTypes.TUIC -> {
                    if (p.uuid.isNullOrBlank() || !NetUtil.isUuid(p.uuid)) err(Codes.E_VALIDATE_002, where, "UUID 无效")
                    if (p.password.isNullOrBlank()) err(Codes.E_VALIDATE_002, where, "缺少密码")
                    if (node.tls?.reality != null) err(Codes.E_VALIDATE_002, where, "Reality 仅支持 VLESS")
                }
                NodeTypes.WIREGUARD -> {
                    if (p.privateKey.isNullOrBlank()) err(Codes.E_VALIDATE_002, where, "WireGuard 缺少私钥")
                    if (p.peerPublicKey.isNullOrBlank()) err(Codes.E_VALIDATE_002, where, "WireGuard 缺少对端公钥")
                    val addrs = p.localAddress.orEmpty()
                    if (addrs.isEmpty() || addrs.any { !NetUtil.isCidr(it, false) && !NetUtil.isCidr(it, true) }) {
                        err(Codes.E_VALIDATE_002, where, "WireGuard 本地接口地址无效")
                    }
                    p.reserved?.let { r ->
                        if (r.size != 3 || r.any { it !in 0..255 }) err(Codes.E_VALIDATE_002, where, "WireGuard reserved 需为 3 个 0～255 字节")
                    }
                    p.mtu?.let { m -> if (m !in 1280..9000) err(Codes.E_VALIDATE_002, where, "WireGuard MTU 需在 1280～9000") }
                    if (node.tls?.enabled == true) err(Codes.E_VALIDATE_002, where, "WireGuard 不使用 TLS")
                }
                NodeTypes.ANYTLS -> {
                    if (p.password.isNullOrBlank()) err(Codes.E_VALIDATE_002, where, "AnyTLS 缺少密码")
                    if (node.tls?.reality != null) err(Codes.E_VALIDATE_002, where, "Reality 仅支持 VLESS")
                    if ((p.minIdleSession ?: 0) < 0) err(Codes.E_VALIDATE_002, where, "min_idle_session 无效")
                }
                NodeTypes.SOCKS -> {
                    if (node.tls?.enabled == true) err(Codes.E_VALIDATE_002, where, "SOCKS 不支持 TLS")
                }
                NodeTypes.HTTP -> {
                    if (node.tls?.reality != null) err(Codes.E_VALIDATE_002, where, "Reality 仅支持 VLESS")
                }
            }
            node.tls?.let { tls ->
                if (node.type in setOf(NodeTypes.TROJAN, NodeTypes.HYSTERIA2, NodeTypes.TUIC, NodeTypes.ANYTLS) && !tls.enabled) {
                    err(Codes.E_VALIDATE_002, where, "该协议必须启用 TLS")
                }
                tls.sni?.let { if (it.isBlank() || it.any { c -> c.isWhitespace() }) err(Codes.E_VALIDATE_002, where, "SNI 无效") }
                tls.reality?.let { r ->
                    if (r.publicKey.isBlank()) err(Codes.E_VALIDATE_002, where, "Reality 缺少公钥")
                }
            }
            node.transport?.let { tr ->
                if (node.type !in setOf(NodeTypes.VMESS, NodeTypes.VLESS, NodeTypes.TROJAN)) {
                    err(Codes.E_VALIDATE_002, where, "该协议不支持自定义传输")
                }
                if (tr.type !in setOf("tcp", "ws", "grpc", "http", "httpupgrade")) err(Codes.E_VALIDATE_002, where, "不支持的传输类型")
            }
        }

        // E-VALIDATE-003: groups.
        val allGroupIds = config.groups.map { it.id }.toSet()
        val groupIds = mutableSetOf<String>()
        val groupMap = config.groups.associateBy { it.id }
        config.groups.forEachIndexed { i, g ->
            val where = "groups[$i]"
            if (!g.id.startsWith("g_") || !groupIds.add(g.id)) err(Codes.E_VALIDATE_003, where, "组 ID 重复或前缀无效")
            if (g.name.isBlank()) err(Codes.E_VALIDATE_003, where, "组名称不能为空")
            if (g.type !in setOf(GroupType.SELECT, GroupType.URL_TEST)) err(Codes.E_VALIDATE_003, where, "不支持的组类型")
            if (g.members.isEmpty()) err(Codes.E_VALIDATE_003, where, "组成员不能为空")
            if (g.members.distinct().size != g.members.size) err(Codes.E_VALIDATE_003, where, "组成员重复")
            if (g.intervalSec !in 30..3600) err(Codes.E_VALIDATE_003, where, "测速间隔需在 30～3600 秒")
            if (g.toleranceMs !in 0..1000) err(Codes.E_VALIDATE_003, where, "容差需在 0～1000 毫秒")
            g.url?.let { if (!it.startsWith("http://") && !it.startsWith("https://")) err(Codes.E_VALIDATE_003, where, "测速地址无效") }
            g.members.forEach { m ->
                when (m) {
                    Targets.DIRECT -> if (g.type == GroupType.URL_TEST) err(Codes.E_VALIDATE_003, where, "自动优选组不能包含直连")
                    Targets.REJECT -> err(Codes.E_VALIDATE_003, where, "策略组不能包含拒绝动作")
                    else -> if (m !in nodeIds && m !in allGroupIds) {
                        err(Codes.E_VALIDATE_003, where, "成员不存在：$m")
                    }
                }
            }
        }
        // Selectors and detours share one dependency graph. Use an iterative pass even for long chains.
        val edges = mutableMapOf<String, List<String>>()
        config.groups.forEach { group -> edges[group.id] = group.members.filter { it != Targets.DIRECT } }
        config.nodes.forEachIndexed { index, node ->
            val relay = node.detour ?: return@forEachIndexed
            if (relay !in nodeIds && relay !in groupIds) {
                err(Codes.E_VALIDATE_002, "nodes[$index].detour", "前置代理不存在")
            } else edges[node.id] = listOf(relay)
        }
        val incoming = edges.keys.associateWith { 0 }.toMutableMap()
        for (targets in edges.values) for (target in targets) {
            if (target in edges) incoming[target] = incoming.getValue(target) + 1
        }
        val ready = ArrayDeque(incoming.filterValues { it == 0 }.keys)
        while (ready.isNotEmpty()) {
            for (target in edges.getValue(ready.removeFirst())) {
                val count = incoming[target] ?: continue
                incoming[target] = count - 1
                if (count == 1) ready.addLast(target)
            }
        }
        if (incoming.values.any { it > 0 }) err(Codes.E_VALIDATE_003, "groups", "策略组或前置代理存在循环引用")
        // default_proxy validation.
        val dp = config.defaultProxy
        val dpGroup = groupMap[dp]
        if (dpGroup == null) {
            err(Codes.E_VALIDATE_003, "default_proxy", "默认代理不存在")
        } else {
            if (dpGroup.type != GroupType.SELECT) err(Codes.E_VALIDATE_003, "default_proxy", "默认代理必须是手选组")
            if (!isPureProxyGroup(dp, config.groups, nodeIds, mutableSetOf())) {
                err(Codes.E_VALIDATE_003, "default_proxy", "默认代理只能最终指向代理节点")
            }
        }

        // E-VALIDATE-006: rule sets (before rules so RULE_SET references can be checked).
        val ruleSetIds = mutableSetOf<String>()
        config.ruleSets.forEachIndexed { i, rs ->
            val where = "rule_sets[$i]"
            if (!Regex("rs_[A-Za-z0-9_-]+").matches(rs.id) || !ruleSetIds.add(rs.id)) err(Codes.E_VALIDATE_006, where, "规则集 ID 重复或前缀无效")
            if (rs.name.isBlank()) err(Codes.E_VALIDATE_006, where, "规则集名称不能为空")
            if (rs.behavior !in setOf(RuleSet.BEHAVIOR_DOMAIN, RuleSet.BEHAVIOR_IPCIDR, RuleSet.BEHAVIOR_CLASSICAL)) {
                err(Codes.E_VALIDATE_006, where, "不支持的规则集行为")
            }
            if (rs.format !in setOf(RuleSet.FORMAT_YAML, RuleSet.FORMAT_TEXT, RuleSet.FORMAT_SRS, RuleSet.FORMAT_JSON)) err(Codes.E_VALIDATE_006, where, "不支持的规则集格式")
            if (!rs.url.startsWith("http://") && !rs.url.startsWith("https://")) err(Codes.E_VALIDATE_006, where, "规则集地址无效")
        }

        // E-VALIDATE-004: rules.
        val allTargets = nodeIds + groupIds + Targets.DIRECT + Targets.REJECT
        val ruleIds = mutableSetOf<String>()
        config.rules.forEachIndexed { i, r ->
            val where = "rules[$i]"
            if (!r.id.startsWith("r_") || !ruleIds.add(r.id)) err(Codes.E_VALIDATE_004, where, "规则 ID 重复或前缀无效")
            if (r.type !in RuleTypes.ALL) {
                err(Codes.E_VALIDATE_004, where, "不支持的规则类型：${r.type}")
                return@forEachIndexed
            }
            if (r.target !in allTargets) err(Codes.E_VALIDATE_004, where, "规则目标不存在")
            if (r.type == RuleTypes.MATCH) {
                if (!r.value.isNullOrEmpty()) err(Codes.E_VALIDATE_004, where, "MATCH 不应有值")
            } else if (r.type == RuleTypes.COMPOSITE) {
                val group = r.composite
                if (group == null) {
                    err(Codes.E_VALIDATE_004, where, "组合规则缺少条件定义")
                } else {
                    com.wisp.core.policy.CompositeRuleHelper.validate(group)?.let { msg ->
                        err(Codes.E_VALIDATE_004, where, msg)
                    }
                    for (rsId in com.wisp.core.policy.CompositeRuleHelper.referencedRuleSetIds(group)) {
                        if (rsId !in ruleSetIds) err(Codes.E_VALIDATE_004, where, "组合规则引用的规则集不存在：$rsId")
                    }
                }
            } else {
                val v = r.value
                if (v.isNullOrBlank()) {
                    err(Codes.E_VALIDATE_004, where, "规则缺少匹配值")
                } else when (r.type) {
                    RuleTypes.DOMAIN, RuleTypes.DOMAIN_SUFFIX, RuleTypes.DOMAIN_KEYWORD -> {
                        if (v.any { it.isWhitespace() } || v.contains("/")) err(Codes.E_VALIDATE_004, where, "域名规则值无效")
                    }
                    RuleTypes.IP_CIDR -> if (!NetUtil.isCidr(v, false)) err(Codes.E_VALIDATE_004, where, "IPv4 CIDR 无效")
                    RuleTypes.IP_CIDR6 -> if (!NetUtil.isCidr(v, true)) err(Codes.E_VALIDATE_004, where, "IPv6 CIDR 无效")
                    RuleTypes.GEOIP, RuleTypes.GEOSITE -> {
                        if (!Regex("^[a-z0-9-]+$").matches(v)) err(Codes.E_VALIDATE_004, where, "GEO 代码需为小写")
                    }
                    RuleTypes.RULE_SET -> if (v !in ruleSetIds) err(Codes.E_VALIDATE_004, where, "规则集引用不存在")
                }
                if (r.noResolve == true && r.type !in RuleTypes.IP_TYPES && r.type != RuleTypes.RULE_SET) {
                    err(Codes.E_VALIDATE_004, where, "no_resolve 仅适用于 IP 规则")
                }
            }
        }

        // E-VALIDATE-005: MATCH uniqueness and last position.
        val matchIdx = config.rules.withIndex().filter { it.value.type == RuleTypes.MATCH }.map { it.index }
        if (matchIdx.isEmpty()) {
            err(Codes.E_VALIDATE_005, "rules", "缺少兜底 MATCH 规则")
        } else if (matchIdx.size > 1) {
            err(Codes.E_VALIDATE_005, "rules", "MATCH 规则只能出现一次")
        } else if (matchIdx.first() != config.rules.lastIndex) {
            err(Codes.E_VALIDATE_005, "rules", "MATCH 必须位于规则末尾")
        }

        // E-VALIDATE-007: DNS.
        if (!NetUtil.isValidDirectDns(config.dns.directDns)) err(Codes.E_VALIDATE_007, "dns.direct_dns", "直连 DNS 需为 IPv4、DoH 或 DoT 地址")
        if (!NetUtil.isValidHttpsUrl(config.dns.remoteDoh)) err(Codes.E_VALIDATE_007, "dns.remote_doh", "远程 DoH 需为 HTTPS 地址")

        return errors
    }

    /** A group is pure-proxy when every path ends at a proxy node (no DIRECT/REJECT). */
    fun isPureProxyGroup(start: String, groups: List<Group>, nodeIds: Set<String>, seen: MutableSet<String>): Boolean {
        val g = groups.firstOrNull { it.id == start } ?: return false
        if (!seen.add(start)) return false
        if (g.members.isEmpty()) return false
        for (m in g.members) {
            when {
                m == Targets.DIRECT || m == Targets.REJECT -> return false
                m in nodeIds -> continue
                else -> if (!isPureProxyGroup(m, groups, nodeIds, seen)) return false
            }
        }
        return true
    }
}
