package com.wisp.core.policy

import com.wisp.core.model.GroupType
import com.wisp.core.model.Reserved
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig

/** Semantic role of one hop in a compact Surge-style route path trail (v1.11.0). */
enum class HopRole {
    ORIGIN,
    GROUP,
    CHAIN,
    RELAY_FRONT,
    EXIT_NODE,
    DIRECT,
    REJECT,
}

data class TopologyHop(
    val role: HopRole,
    val label: String,
    val subLabel: String? = null,
    val isLive: Boolean = false,
    val warning: Boolean = false,
)

data class RouteTopology(
    val hops: List<TopologyHop>,
    val isLive: Boolean,
    val leafNodeId: String? = null,
    val leafNodeName: String? = null,
    val isDirect: Boolean = false,
    val isReject: Boolean = false,
) {
    /** Compact single-line summary for subtitles and diagnostics. */
    fun compactSummary(): String = hops.joinToString(" → ") { hop ->
        when (hop.role) {
            HopRole.RELAY_FRONT -> "中转 ${hop.label}"
            HopRole.EXIT_NODE -> if (hops.any { it.role == HopRole.RELAY_FRONT }) "落地 ${hop.label}" else hop.label
            else -> hop.label
        }
    }
}

/**
 * Pure-JVM unified path topology expander (v1.11.0).
 * Expands any policy target (including nested custom groups and two-hop proxy chains)
 * into a clean, readable hop list, explicitly distinguishing live kernel picks from offline previews.
 */
object RouteTopologyResolver {
    fun resolve(
        config: WispConfig,
        target: PolicyTarget?,
        customGroups: CustomGroupResolution = CustomGroupResolution(),
        proxyChains: ProxyChainResolution = ProxyChainResolution(),
        kernelSelected: Map<String, String> = emptyMap(),
        savedSelections: Map<String, String> = emptyMap(),
        requireLive: Boolean = false,
        originLabel: String? = null,
    ): RouteTopology {
        val hops = mutableListOf<TopologyHop>()
        if (!originLabel.isNullOrBlank()) {
            hops += TopologyHop(HopRole.ORIGIN, originLabel, isLive = requireLive)
        }
        if (target == null) return RouteTopology(hops, isLive = requireLive)
        when (target.kind) {
            PolicyTargetKind.DIRECT -> {
                hops += TopologyHop(HopRole.DIRECT, "直连", isLive = requireLive)
                return RouteTopology(hops, isLive = requireLive, isDirect = true)
            }
            PolicyTargetKind.REJECT -> {
                hops += TopologyHop(HopRole.REJECT, "拒绝", isLive = requireLive)
                return RouteTopology(hops, isLive = requireLive, isReject = true)
            }
            else -> Unit
        }

        val fullConfig = ProxyChainResolver.injectOutbounds(
            CustomGroupResolver.injectOutbounds(config, customGroups),
            proxyChains,
        )
        val nodesById = fullConfig.nodes.associateBy { it.id }
        val groupsById = fullConfig.groups.associateBy { it.id }
        val startId = when (target.kind) {
            PolicyTargetKind.DEFAULT_PROXY -> fullConfig.defaultProxy
            PolicyTargetKind.GROUP, PolicyTargetKind.NODE, PolicyTargetKind.CHAIN -> target.tag
            else -> null
        } ?: return RouteTopology(hops, isLive = requireLive)

        fun pickMember(groupId: String, groupType: String, members: List<String>): Pair<String?, Boolean> {
            val rawKernel = kernelSelected[groupId]?.let {
                if (it == Reserved.DIRECT_OUTBOUND) Targets.DIRECT else it
            }?.takeIf { it in members }
            if (rawKernel != null) return rawKernel to true
            if (requireLive || groupType == GroupType.URL_TEST) return null to false
            val saved = savedSelections[groupId]?.takeIf { it in members }
                ?: customGroups.byId(groupId)?.recommendedTag?.takeIf { it in members }
                ?: members.firstOrNull()
            return saved to false
        }

        fun resolveLeafLabel(tag: String, seen: MutableSet<String>): Pair<String, Boolean> {
            var cur: String? = tag
            var live = false
            var steps = 0
            while (cur != null && steps < 12 && seen.add(cur)) {
                nodesById[cur]?.let { return it.name to live }
                val g = groupsById[cur] ?: break
                val (next, usedLive) = pickMember(g.id, g.type, g.members)
                if (next == null) return g.name to false
                if (next == Targets.DIRECT) return "直连" to usedLive
                live = usedLive
                cur = next
                steps++
            }
            return (nodesById[tag]?.name ?: groupsById[tag]?.name ?: tag) to live
        }

        val seen = HashSet<String>()
        var current: String? = startId
        var depth = 0
        var anyLive = false
        while (current != null && depth < 16 && seen.add(current)) {
            val chain = proxyChains.byId(current)
            if (chain != null) {
                if (!chain.available) {
                    hops += TopologyHop(
                        HopRole.CHAIN,
                        chain.def.name,
                        subLabel = chain.unavailableReason ?: "不可用",
                        isLive = false,
                        warning = true,
                    )
                    return RouteTopology(hops, isLive = anyLive)
                }
                hops += TopologyHop(HopRole.CHAIN, chain.def.name, isLive = requireLive)
                // Expand front relay hop
                val fTag = chain.frontTag
                if (fTag != null) {
                    val (frontLeafName, frontLive) = resolveLeafLabel(fTag, HashSet(seen))
                    val sub = if (chain.frontIsGroup && frontLeafName != chain.frontLabel) chain.frontLabel else null
                    if (frontLive) anyLive = true
                    hops += TopologyHop(HopRole.RELAY_FRONT, frontLeafName, subLabel = sub, isLive = frontLive)
                }
                // Expand landing exit hop
                if (chain.exitIsGroup && chain.exitGroup != null) {
                    val eg = chain.exitGroup
                    val (picked, exitLive) = pickMember(eg.id, eg.type, eg.members)
                    if (exitLive) anyLive = true
                    val pickedNode = picked?.let { tag -> chain.exitNodes.firstOrNull { it.outboundTag == tag } }
                    if (pickedNode != null) {
                        hops += TopologyHop(
                            HopRole.EXIT_NODE,
                            pickedNode.node.name,
                            subLabel = chain.def.exit.cachedLabel.takeIf { it.isNotBlank() && it != pickedNode.node.name },
                            isLive = exitLive,
                        )
                        return RouteTopology(hops, isLive = anyLive, leafNodeId = pickedNode.outboundTag, leafNodeName = pickedNode.node.name)
                    } else {
                        hops += TopologyHop(HopRole.EXIT_NODE, chain.def.exit.cachedLabel.ifBlank { chain.def.name }, isLive = false)
                        return RouteTopology(hops, isLive = anyLive, leafNodeId = null, leafNodeName = null)
                    }
                } else {
                    val exitNode = chain.exitNodes.singleOrNull()
                    if (exitNode != null) {
                        val exitName = chain.def.exit.cachedLabel.takeIf { it.isNotBlank() } ?: exitNode.node.name
                        hops += TopologyHop(HopRole.EXIT_NODE, exitName, isLive = anyLive || requireLive)
                        return RouteTopology(hops, isLive = anyLive || requireLive, leafNodeId = exitNode.outboundTag, leafNodeName = exitName)
                    }
                }
                return RouteTopology(hops, isLive = anyLive)
            }

            val node = nodesById[current]
            if (node != null) {
                hops += TopologyHop(HopRole.EXIT_NODE, node.name, isLive = anyLive || requireLive)
                return RouteTopology(hops, isLive = anyLive || requireLive, leafNodeId = node.id, leafNodeName = node.name)
            }
            val group = groupsById[current] ?: break
            hops += TopologyHop(HopRole.GROUP, group.name, isLive = requireLive)
            val (next, usedLive) = pickMember(group.id, group.type, group.members)
            if (usedLive) anyLive = true
            if (next == Targets.DIRECT) {
                hops += TopologyHop(HopRole.DIRECT, "直连", isLive = usedLive)
                return RouteTopology(hops, isLive = anyLive, isDirect = true)
            }
            current = next
            depth++
        }
        return RouteTopology(hops, isLive = anyLive)
    }
}
