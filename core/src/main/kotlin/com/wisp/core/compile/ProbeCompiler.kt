package com.wisp.core.compile

import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.Reserved
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.util.NetUtil
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** One unique outbound in the isolated probe process (tag already namespaces equivalence hash). */
data class ProbeOutboundSpec(val tag: String, val node: Node, val source: ProbeSource? = null)

/** Shared within a profile snapshot. Only transitively referenced relays go into the probe process. */
class ProbeSource(config: WispConfig, val selections: Map<String, String>) {
    val nodes = config.nodes.associateBy { it.id }
    val groups = config.groups.associateBy { it.id }
}

/**
 * Compiles a standalone, non-TUN sing-box config used ONLY inside the dedicated `:probe` process
 * (CONTRACT §12.1). It binds loopback-only authenticated SOCKS listeners on dynamically chosen
 * ports, has no TUN inbound, no business rules and no shared selector cache, so testing nodes never
 * touches the main VPN service, system routes, group choices or `selector.db`.
 */
object ProbeCompiler {
    private val json = Json { prettyPrint = true }

    fun compile(
        outbounds: List<ProbeOutboundSpec>,
        slotPorts: List<Int>,
        secret: String,
        dnsServer: String = "223.5.5.5",
    ): String {
        require(slotPorts.size == ProbeSpec.SLOT_COUNT) { "需要 ${ProbeSpec.SLOT_COUNT} 个探测端口" }
        require(slotPorts.distinct().size == slotPorts.size) { "探测端口不能重复" }
        require(slotPorts.all { it in 1024..65535 }) { "探测端口超出范围" }
        require(secret.isNotBlank() && secret.none { it == '\r' || it == '\n' }) { "探测密钥无效" }
        require(NetUtil.isValidDirectDns(dnsServer)) { "直连 DNS 地址无效" }

        val memberTags = outbounds.map { it.tag }.distinct()
        val selectorMembers = memberTags.ifEmpty { listOf(Reserved.DIRECT_OUTBOUND) }
        val nodes = mutableListOf<Node>()
        val groups = mutableListOf<Group>()
        for ((index, batch) in outbounds.groupBy { it.source }.entries.withIndex()) {
            val (source, specs) = batch
            val pending = ArrayDeque<String>()
            val seen = mutableSetOf<String>()
            fun relayTag(id: String): String {
                if (id == Targets.DIRECT) return id
                if (seen.add(id)) pending.addLast(id)
                return "relay_${index}_$id"
            }
            for (spec in specs) {
                nodes += spec.node.copy(id = spec.tag, detour = spec.node.detour?.let(::relayTag))
            }
            while (pending.isNotEmpty()) {
                val id = pending.removeFirst()
                val relay = source?.nodes?.get(id)
                if (relay != null) {
                    nodes += relay.copy(id = relayTag(id), detour = relay.detour?.let(::relayTag))
                } else {
                    val group = requireNotNull(source?.groups?.get(id)) { "测速缺少前置代理" }
                    // A manual selector needs only its selected relay; URL tests need every candidate.
                    val members = if (group.type == GroupType.SELECT) {
                        val selected = source.selections[id]?.takeIf { it in group.members } ?: group.members.first()
                        listOf(selected)
                    } else group.members
                    groups += group.copy(id = relayTag(id), members = members.map(::relayTag))
                }
            }
        }
        val (wgEndpoints, regularOutbounds) = nodes.partition { it.type == NodeTypes.WIREGUARD }

        val root = buildJsonObject {
            put("log", buildJsonObject {
                put("level", "warn")
                put("timestamp", true)
            })
            // Explicitly disabled; the isolated working directory is also deleted on cleanup.
            putJsonObject("experimental") {
                putJsonObject("cache_file") { put("enabled", false) }
            }
            put("dns", buildJsonObject {
                putJsonArray("servers") {
                    Compiler.compileDirectDnsServers(dnsServer).forEach(::add)
                }
                put("final", Compiler.DNS_DIRECT)
            })
            putJsonArray("inbounds") {
                for (slot in 0 until ProbeSpec.SLOT_COUNT) {
                    add(buildJsonObject {
                        put("type", "socks")
                        put("tag", ProbeSpec.inboundTag(slot))
                        put("listen", "127.0.0.1")
                        put("listen_port", slotPorts[slot])
                        putJsonArray("users") {
                            add(buildJsonObject {
                                put("username", ProbeSpec.USERNAME)
                                put("password", secret)
                            })
                        }
                    })
                }
            }
            if (wgEndpoints.isNotEmpty()) {
                putJsonArray("endpoints") {
                    for (node in wgEndpoints) add(Compiler.compileWireGuardEndpoint(node))
                }
            }
            putJsonArray("outbounds") {
                add(buildJsonObject {
                    put("type", "direct")
                    put("tag", Reserved.DIRECT_OUTBOUND)
                })
                for (node in regularOutbounds) add(Compiler.compileNode(node))
                for (group in groups) add(Compiler.compileGroup(group, emptyMap()))
                for (slot in 0 until ProbeSpec.SLOT_COUNT) {
                    add(buildJsonObject {
                        put("type", "selector")
                        put("tag", ProbeSpec.selectorTag(slot))
                        putJsonArray("outbounds") { selectorMembers.forEach { add(JsonPrimitive(it)) } }
                        put("default", selectorMembers.first())
                    })
                }
            }
            put("route", buildJsonObject {
                putJsonArray("rules") {
                    for (slot in 0 until ProbeSpec.SLOT_COUNT) {
                        add(buildJsonObject {
                            putJsonArray("inbound") { add(JsonPrimitive(ProbeSpec.inboundTag(slot))) }
                            put("action", "route")
                            put("outbound", ProbeSpec.selectorTag(slot))
                        })
                    }
                    add(buildJsonObject { put("action", "sniff") })
                }
                put("final", selectorMembers.first())
                put("auto_detect_interface", true)
                put("default_domain_resolver", Compiler.DNS_DIRECT)
            })
        }
        return json.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), root)
    }

    /**
     * Compiles a minimal, loopback-authenticated HTTP proxy sing-box config targeting a single node
     * (used for on-demand desktop streaming/AI unlock checks without touching the main runtime).
     */
    fun compileSingleHttpProbe(
        node: Node,
        listenPort: Int,
        username: String,
        password: String,
        directDns: String = "223.5.5.5",
        ipv6Enabled: Boolean = false,
        autoDetectInterface: Boolean = false,
    ): String {
        require(listenPort in 1024..65535) { "探测端口超出范围" }
        require(username.isNotBlank() && ':' !in username && password.isNotBlank() &&
            username.none(Char::isISOControl) && password.none(Char::isISOControl)
        ) { "探测凭据无效" }
        require(NetUtil.isValidDirectDns(directDns)) { "直连 DNS 地址无效" }
        // A single-node config cannot resolve a relay. Never silently bypass it.
        require(node.detour == null) { "使用前置代理的节点不支持独立探测" }
        val probeTag = "probe_out"
        val cleanNode = node.copy(id = probeTag)
        val isWg = cleanNode.type == NodeTypes.WIREGUARD
        val root = buildJsonObject {
            put("log", buildJsonObject { put("level", "error") })
            put("dns", buildJsonObject {
                putJsonArray("servers") {
                    Compiler.compileDirectDnsServers(directDns).forEach(::add)
                }
                put("final", Compiler.DNS_DIRECT)
                if (!ipv6Enabled) put("strategy", "ipv4_only")
            })
            putJsonArray("inbounds") {
                add(buildJsonObject {
                    put("type", "http")
                    put("tag", "probe-http-in")
                    put("listen", "127.0.0.1")
                    put("listen_port", listenPort)
                    putJsonArray("users") {
                        add(buildJsonObject {
                            put("username", username)
                            put("password", password)
                        })
                    }
                })
            }
            if (isWg) {
                putJsonArray("endpoints") {
                    add(Compiler.compileWireGuardEndpoint(cleanNode, tag = probeTag, ipv6Enabled = ipv6Enabled))
                }
            }
            putJsonArray("outbounds") {
                add(buildJsonObject {
                    put("type", "direct")
                    put("tag", Reserved.DIRECT_OUTBOUND)
                })
                if (!isWg) {
                    add(Compiler.compileNode(cleanNode, tag = probeTag, ipv6Enabled = ipv6Enabled))
                }
            }
            put("route", buildJsonObject {
                put("final", probeTag)
                if (autoDetectInterface) put("auto_detect_interface", true)
                if (ipv6Enabled) {
                    put("default_domain_resolver", Compiler.DNS_DIRECT)
                } else {
                    putJsonObject("default_domain_resolver") {
                        put("server", Compiler.DNS_DIRECT)
                        put("strategy", "ipv4_only")
                    }
                }
            })
        }
        return json.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), root)
    }
}
