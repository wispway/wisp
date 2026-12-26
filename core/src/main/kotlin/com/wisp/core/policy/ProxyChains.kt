package com.wisp.core.policy

import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.util.Hashing
import kotlinx.serialization.Serializable

/** Hop type inside a two-hop visual proxy chain (v1.11.0). */
object ChainHopKind {
    /** Concrete node from any subscription (tracks renames via paramHash). */
    const val NODE = "node"
    /** Autonomous cross-subscription custom strategy group (cg_*). */
    const val CUSTOM_GROUP = "custom_group"
    /** Native strategy group belonging to a specific subscription profile. */
    const val PROFILE_GROUP = "profile_group"
}

/** One hop (either front relay or final landing exit) in a [ProxyChainDef]. */
@Serializable
data class ChainHop(
    val kind: String = ChainHopKind.NODE,
    /** Present when kind == NODE. */
    val node: CustomNodeRef? = null,
    /** Present when kind == CUSTOM_GROUP (cg_*) or PROFILE_GROUP (g_*). */
    val groupId: String? = null,
    /** Owning profile ID when kind == PROFILE_GROUP. */
    val profileId: String? = null,
    /** Display-only cached label (never used for automatic node matching). */
    val cachedLabel: String = "",
    /** Display-only cached source subscription name. */
    val cachedSourceName: String = "",
)

/**
 * Two-hop user-authored proxy chain (v1.11.0):
 * Traffic flows: Local -> [front] (entry relay / group) -> [exit] (landing node / small group) -> Destination.
 * In sing-box terms, [exit] dials with `detour = <front>`.
 */
@Serializable
data class ProxyChainDef(
    val id: String,
    val name: String,
    val front: ChainHop,
    val exit: ChainHop,
    /** Behavior when a hop becomes unavailable: FALLBACK_DEFAULT (default) or REJECT (anti-leak). */
    val onMissing: AttachedMissingPolicy = AttachedMissingPolicy.FALLBACK_DEFAULT,
    val enabled: Boolean = true,
    val order: Int = 0,
) {
    val policyTarget: String get() = PolicyTargets.chain(id)
}

enum class ChainCompatSeverity { OK, WARN, BLOCK }

data class ChainCompatIssue(
    val severity: ChainCompatSeverity,
    val message: String,
)

/** Concrete protocol compatibility matrix for sing-box 1.14 detour chains. */
object ChainCompatibility {
    private val QUIC_TYPES = setOf(NodeTypes.HYSTERIA2, NodeTypes.TUIC)
    private val UDP_ONLY_TYPES = setOf(NodeTypes.HYSTERIA2, NodeTypes.TUIC, NodeTypes.WIREGUARD)

    fun evaluate(
        frontNodes: List<Node>,
        exitNodes: List<Node>,
        frontSingleKey: Pair<String, String>? = null,
        exitSingleKey: Pair<String, String>? = null,
        frontUdpSupport: Map<String, Boolean?> = emptyMap(),
    ): List<ChainCompatIssue> {
        val issues = mutableListOf<ChainCompatIssue>()
        if (frontSingleKey != null && frontSingleKey == exitSingleKey) {
            issues += ChainCompatIssue(ChainCompatSeverity.BLOCK, "前置入口与落地出口不能为同一节点")
            return issues
        }
        if (frontNodes.isEmpty() || exitNodes.isEmpty()) return issues

        val exitHasQuic = exitNodes.any { it.type in QUIC_TYPES }
        val exitHasUdpOnly = exitNodes.any { it.type in UDP_ONLY_TYPES }
        val exitAllUdpOnly = exitNodes.all { it.type in UDP_ONLY_TYPES }
        val frontHasHttp = frontNodes.any { it.type == NodeTypes.HTTP }
        val frontAllHttp = frontNodes.all { it.type == NodeTypes.HTTP }
        val frontHasQuic = frontNodes.any { it.type in QUIC_TYPES }

        if (exitHasUdpOnly && frontAllHttp) {
            issues += ChainCompatIssue(
                ChainCompatSeverity.BLOCK,
                "HTTP 前置仅支持 TCP，无法承载 Hysteria2、TUIC 或 WireGuard 落地节点",
            )
        } else if (exitHasUdpOnly && frontHasHttp) {
            issues += ChainCompatIssue(
                ChainCompatSeverity.WARN,
                "前置组包含 HTTP 节点，选中 HTTP 节点时 UDP 协议落地将无法连通",
            )
        }

        if (exitHasQuic && frontHasQuic) {
            issues += ChainCompatIssue(
                ChainCompatSeverity.WARN,
                "双层 QUIC 链容易受 MTU 分片影响，建议前置改用 VLESS、Trojan 或 Shadowsocks",
            )
        }

        if (exitHasUdpOnly && !frontAllHttp) {
            val confirmedNoUdp = frontUdpSupport.values.count { it == false }
            val confirmedUdp = frontUdpSupport.values.count { it == true }
            if (confirmedNoUdp > 0 && confirmedUdp == 0) {
                issues += ChainCompatIssue(
                    ChainCompatSeverity.WARN,
                    "前置节点实测不支持 UDP 转发，当前 UDP 协议落地可能无法连通",
                )
            } else if (confirmedUdp == 0 && exitAllUdpOnly) {
                issues += ChainCompatIssue(
                    ChainCompatSeverity.WARN,
                    "当前落地依赖前置节点支持 UDP 转发，建议先对前置节点做 UDP 实测",
                )
            }
        }

        if (!exitHasUdpOnly && frontAllHttp) {
            issues += ChainCompatIssue(
                ChainCompatSeverity.WARN,
                "HTTP 前置仅转发 TCP，经此链路的 UDP 流量将不可用",
            )
        }

        return issues
    }
}

data class ResolvedChainExitNode(
    val outboundTag: String,
    val sourceProfileId: String,
    val sourceNodeId: String,
    val sourceProfileName: String,
    val node: Node,
    val detourTag: String,
)

data class ResolvedProxyChain(
    val def: ProxyChainDef,
    /** Top-level outbound tag in sing-box (always def.id). */
    val outboundTag: String,
    val frontTag: String?,
    val frontLabel: String,
    val frontIsGroup: Boolean,
    val exitIsGroup: Boolean,
    val exitNodes: List<ResolvedChainExitNode>,
    /** Present ONLY when exitIsGroup == true and exitNodes.isNotEmpty(). */
    val exitGroup: Group?,
    val frontInjectedNode: Node?,
    val available: Boolean,
    val unavailableReason: String? = null,
    val compatIssues: List<ChainCompatIssue> = emptyList(),
    val exitTruncatedCount: Int = 0,
    /** Group ID of the front hop when front is a group (used for anti-cascade health checks). */
    val frontGroupId: String? = null,
) {
    val hasBlockingCompat: Boolean get() = compatIssues.any { it.severity == ChainCompatSeverity.BLOCK }
}

data class ProxyChainResolution(
    val chains: List<ResolvedProxyChain> = emptyList(),
    val injectedFrontNodes: List<Node> = emptyList(),
    val detouredExitNodes: List<Node> = emptyList(),
    val exitGroups: List<Group> = emptyList(),
    val warnings: List<String> = emptyList(),
) {
    val isEmpty: Boolean get() = chains.isEmpty()
    fun byId(id: String): ResolvedProxyChain? = chains.firstOrNull { it.def.id == id }
    fun availableIds(): Set<String> = chains.filter { it.available }.mapTo(HashSet()) { it.def.id }
}

object ProxyChainResolver {
    const val CHAIN_ID_PREFIX = "pc_"
    const val CHAIN_FRONT_NODE_PREFIX = "pcf:"
    const val CHAIN_EXIT_NODE_PREFIX = "pcx:"
    /** Hard cap for landing group members to prevent outbound bloat and probe cascades. */
    const val MAX_EXIT_GROUP_MEMBERS = 12

    fun isChainId(id: String): Boolean = id.startsWith(CHAIN_ID_PREFIX)

    fun newChainId(name: String, existingIds: Set<String>): String {
        val base = CHAIN_ID_PREFIX + Hashing.shortId("", name.ifBlank { "chain" } + "|" + System.nanoTime())
        var id = base
        var n = 2
        while (id in existingIds) id = "${base}_${n++}"
        return id
    }

    fun frontNodeTag(sourceProfileId: String, sourceNodeId: String): String =
        CHAIN_FRONT_NODE_PREFIX + Hashing.shortId("", "$sourceProfileId|$sourceNodeId")

    fun exitNodeTag(chainId: String, sourceProfileId: String, sourceNodeId: String): String =
        CHAIN_EXIT_NODE_PREFIX + Hashing.shortId("", "$chainId|$sourceProfileId|$sourceNodeId")

    /** Resolves concrete node reference across profiles with exact-ID + unique paramHash rename tracking. */
    fun resolveNodeRef(
        ref: CustomNodeRef,
        sourceConfigs: Map<String, WispConfig>,
    ): Node? {
        val cfg = sourceConfigs[ref.sourceProfileId] ?: return null
        val exact = cfg.nodes.firstOrNull { it.id == ref.sourceNodeId }
        if (ref.paramHash.isBlank()) return exact
        if (exact != null && AttachedNodeResolver.nodeParamHash(exact) == ref.paramHash) return exact
        return cfg.nodes.singleOrNull { AttachedNodeResolver.nodeParamHash(it) == ref.paramHash }
    }

    /**
     * Resolves all enabled two-hop proxy chains against live source subscriptions and resolved custom groups.
     * Note: custom groups must be resolved BEFORE chains for group-as-hop; groups referencing chains
     * are attached in a second pass with strict DFS cycle blocking.
     */
    fun resolve(
        hostProfileId: String,
        hostConfig: WispConfig,
        chains: List<ProxyChainDef>,
        customGroups: CustomGroupResolution,
        sourceConfigs: Map<String, WispConfig>,
        sourceNames: Map<String, String> = emptyMap(),
        testSnapshots: Map<String, NodePerformanceSnapshot> = emptyMap(),
    ): ProxyChainResolution {
        val activeChains = chains.filter { it.enabled && isChainId(it.id) }
            .sortedWith(compareBy<ProxyChainDef> { it.order }.thenBy { it.name })
        if (activeChains.isEmpty()) return ProxyChainResolution()

        val allSources = LinkedHashMap<String, WispConfig>().apply {
            put(hostProfileId, hostConfig)
            sourceConfigs.forEach { (k, v) -> if (k !in this) put(k, v) }
        }
        val names = LinkedHashMap<String, String>().apply {
            put(hostProfileId, hostConfig.name)
            sourceNames.forEach { (k, v) -> put(k, v) }
            allSources.forEach { (k, v) -> if (k !in this) put(k, v.name) }
        }
        val existingNodeTags = hostConfig.nodes.mapTo(HashSet()) { it.id } +
            customGroups.injectedNodes.map { it.id }

        val hostNodes = hostConfig.nodes.associateBy { it.id }
        val hostGroups = hostConfig.groups.associateBy { it.id }
        val injectedFrontByTag = LinkedHashMap<String, Node>()
        val detouredExitNodes = mutableListOf<Node>()
        val exitGroups = mutableListOf<Group>()
        val resolvedList = mutableListOf<ResolvedProxyChain>()
        val warnings = mutableListOf<String>()

        for (def in activeChains) {
            // 1. Resolve Front Hop (never allow DIRECT/REJECT or self-empty custom group)
            var frontTag: String? = null
            var frontLabel = def.front.cachedLabel.ifBlank { "前置线路" }
            var frontIsGroup = false
            var frontGroupId: String? = null
            var frontInjected: Node? = null
            var frontNodes = emptyList<Node>()
            var frontSingleKey: Pair<String, String>? = null
            val frontUdp = LinkedHashMap<String, Boolean?>()
            var frontError: String? = null

            when (def.front.kind) {
                ChainHopKind.NODE -> {
                    val ref = def.front.node
                    val node = ref?.let { resolveNodeRef(it, allSources) }
                    if (ref == null || node == null) {
                        frontError = "前置节点已不存在"
                    } else {
                        val isHost = ref.sourceProfileId == hostProfileId
                        val crossTag = CustomGroupResolver.crossNodeTag(ref.sourceProfileId, node.id)
                        val tag = when {
                            isHost -> node.id
                            crossTag in existingNodeTags -> crossTag
                            else -> frontNodeTag(ref.sourceProfileId, node.id).also { t ->
                                if (t !in injectedFrontByTag) {
                                    injectedFrontByTag[t] = node.copy(id = t, detour = null)
                                }
                                frontInjected = injectedFrontByTag[t]
                            }
                        }
                        frontTag = tag
                        frontLabel = node.name
                        frontNodes = listOf(node)
                        frontSingleKey = ref.sourceProfileId to node.id
                        frontUdp["${ref.sourceProfileId}|${node.id}"] =
                            testSnapshots["${ref.sourceProfileId}|${node.id}"]?.udpSupported
                    }
                }
                ChainHopKind.CUSTOM_GROUP -> {
                    val gid = def.front.groupId.orEmpty()
                    val cg = customGroups.byId(gid)
                    if (cg == null || cg.emptyFallback) {
                        frontError = "前置策略组未匹配到可用节点或已停用"
                    } else {
                        frontTag = cg.def.id
                        frontLabel = cg.def.name
                        frontIsGroup = true
                        frontGroupId = cg.def.id
                        frontNodes = cg.members.map { it.node }
                        cg.members.forEach { m ->
                            frontUdp["${m.sourceProfileId}|${m.sourceNodeId}"] =
                                testSnapshots["${m.sourceProfileId}|${m.sourceNodeId}"]?.udpSupported
                        }
                    }
                }
                ChainHopKind.PROFILE_GROUP -> {
                    val pid = def.front.profileId.orEmpty()
                    val gid = def.front.groupId.orEmpty()
                    val pg = if (pid == hostProfileId) hostGroups[gid] else null
                    if (pg == null) {
                        frontError = if (pid != hostProfileId) "前置为其他配置的原生策略组，当前配置不可用"
                        else "前置策略组已不存在"
                    } else {
                        // A selector may switch after compilation. Every reachable path must be a relay.
                        val pending = ArrayDeque(pg.members)
                        val visited = HashSet<String>()
                        val concrete = mutableListOf<Node>()
                        while (pending.isNotEmpty()) {
                            val tag = pending.removeLast()
                            if (!visited.add(tag)) continue
                            val node = hostNodes[tag]
                            val nested = hostGroups[tag]
                            when {
                                tag == Targets.DIRECT || tag == Targets.REJECT -> {
                                    frontError = "前置策略组不能包含直连或拒绝连接"
                                    break
                                }
                                node != null -> concrete += node
                                nested != null -> pending.addAll(nested.members)
                                else -> {
                                    frontError = "前置策略组包含不可用的成员"
                                    break
                                }
                            }
                        }
                        if (frontError != null || concrete.isEmpty()) {
                            frontError = frontError ?: "前置策略组无可用代理节点"
                        } else {
                            frontTag = pg.id
                            frontLabel = pg.name
                            frontIsGroup = true
                            frontGroupId = pg.id
                            frontNodes = concrete
                            concrete.forEach { n ->
                                frontUdp["$hostProfileId|${n.id}"] = testSnapshots["$hostProfileId|${n.id}"]?.udpSupported
                            }
                        }
                    }
                }
                else -> frontError = "前置配置类型无效"
            }

            // 2. Resolve Exit Hop (single node OR controlled small custom group <= MAX_EXIT_GROUP_MEMBERS)
            var exitIsGroup = false
            var exitNodes = emptyList<ResolvedChainExitNode>()
            var exitGroup: Group? = null
            var exitTruncated = 0
            var exitRawNodes = emptyList<Node>()
            var exitSingleKey: Pair<String, String>? = null
            var exitError: String? = null

            if (frontError == null && frontTag != null) {
                when (def.exit.kind) {
                    ChainHopKind.NODE -> {
                        val ref = def.exit.node
                        val node = ref?.let { resolveNodeRef(it, allSources) }
                        if (ref == null || node == null) {
                            exitError = "落地节点已不存在"
                        } else {
                            exitRawNodes = listOf(node)
                            exitSingleKey = ref.sourceProfileId to node.id
                            val detoured = node.copy(id = def.id, detour = frontTag)
                            exitNodes = listOf(
                                ResolvedChainExitNode(
                                    outboundTag = def.id,
                                    sourceProfileId = ref.sourceProfileId,
                                    sourceNodeId = node.id,
                                    sourceProfileName = names[ref.sourceProfileId].orEmpty(),
                                    node = detoured,
                                    detourTag = frontTag,
                                ),
                            )
                        }
                    }
                    ChainHopKind.CUSTOM_GROUP -> {
                        val gid = def.exit.groupId.orEmpty()
                        if (def.front.kind == ChainHopKind.CUSTOM_GROUP && def.front.groupId == gid) {
                            exitError = "前置与落地不能指向同一个策略组"
                        } else {
                            val cg = customGroups.byId(gid)
                            if (cg == null || cg.emptyFallback || cg.members.isEmpty()) {
                                exitError = "落地策略组未匹配到可用节点或已停用"
                            } else {
                                exitIsGroup = true
                                val capped = cg.members.take(MAX_EXIT_GROUP_MEMBERS)
                                exitTruncated = (cg.members.size - capped.size).coerceAtLeast(0)
                                exitRawNodes = capped.map { it.node }
                                val cloned = capped.map { m ->
                                    val cTag = exitNodeTag(def.id, m.sourceProfileId, m.sourceNodeId)
                                    val detoured = m.node.copy(id = cTag, detour = frontTag)
                                    ResolvedChainExitNode(
                                        outboundTag = cTag,
                                        sourceProfileId = m.sourceProfileId,
                                        sourceNodeId = m.sourceNodeId,
                                        sourceProfileName = m.sourceProfileName,
                                        node = detoured,
                                        detourTag = frontTag,
                                    )
                                }
                                exitNodes = cloned
                                val useUrlTest = CustomGroupStrategy.normalize(cg.def.strategy) == CustomGroupStrategy.LATENCY &&
                                    cloned.size >= 2
                                exitGroup = Group(
                                    id = def.id,
                                    name = def.name,
                                    type = if (useUrlTest) GroupType.URL_TEST else GroupType.SELECT,
                                    members = cloned.map { it.outboundTag },
                                    url = if (useUrlTest) "https://www.gstatic.com/generate_204" else null,
                                    intervalSec = 300,
                                    toleranceMs = 50,
                                )
                            }
                        }
                    }
                    else -> exitError = "落地仅支持单个节点或自定义策略组"
                }
            }

            val compatIssues = if (frontError == null && exitError == null) {
                ChainCompatibility.evaluate(frontNodes, exitRawNodes, frontSingleKey, exitSingleKey, frontUdp)
            } else emptyList()
            val blockedMsg = compatIssues.firstOrNull { it.severity == ChainCompatSeverity.BLOCK }?.message
            val unavail = frontError ?: exitError ?: blockedMsg

            if (unavail != null) {
                warnings += "链式代理「${def.name}」不可用：$unavail"
                resolvedList += ResolvedProxyChain(
                    def = def,
                    outboundTag = def.id,
                    frontTag = frontTag,
                    frontLabel = frontLabel,
                    frontIsGroup = frontIsGroup,
                    exitIsGroup = exitIsGroup,
                    exitNodes = emptyList(),
                    exitGroup = null,
                    frontInjectedNode = null,
                    available = false,
                    unavailableReason = unavail,
                    compatIssues = compatIssues,
                )
            } else {
                exitNodes.forEach { detouredExitNodes += it.node }
                exitGroup?.let { exitGroups += it }
                if (exitTruncated > 0) {
                    warnings += "链式代理「${def.name}」落地组已限制为前 $MAX_EXIT_GROUP_MEMBERS 个节点（省略 $exitTruncated 个）"
                }
                resolvedList += ResolvedProxyChain(
                    def = def,
                    outboundTag = def.id,
                    frontTag = frontTag,
                    frontLabel = frontLabel,
                    frontIsGroup = frontIsGroup,
                    exitIsGroup = exitIsGroup,
                    exitNodes = exitNodes,
                    exitGroup = exitGroup,
                    frontInjectedNode = frontInjected,
                    available = true,
                    unavailableReason = null,
                    compatIssues = compatIssues,
                    exitTruncatedCount = exitTruncated,
                    frontGroupId = frontGroupId,
                )
            }
        }

        // Only keep injected front nodes actually referenced by an available chain.
        val usedFrontTags = resolvedList.filter { it.available }.mapNotNull { it.frontInjectedNode?.id }.toSet()
        return ProxyChainResolution(
            chains = resolvedList,
            injectedFrontNodes = injectedFrontByTag.values.filter { it.id in usedFrontTags },
            detouredExitNodes = detouredExitNodes,
            exitGroups = exitGroups,
            warnings = warnings.distinct(),
        )
    }

    /** Injects ephemeral chain front nodes, detoured exit nodes, and exit group wrappers into [config]. */
    fun injectOutbounds(config: WispConfig, resolution: ProxyChainResolution): WispConfig {
        if (resolution.injectedFrontNodes.isEmpty() && resolution.detouredExitNodes.isEmpty() && resolution.exitGroups.isEmpty()) {
            return config
        }
        val existingNodeIds = config.nodes.mapTo(HashSet()) { it.id }
        val extraNodes = (resolution.injectedFrontNodes + resolution.detouredExitNodes).filter { existingNodeIds.add(it.id) }
        val existingGroupIds = config.groups.mapTo(HashSet()) { it.id }
        val extraGroups = resolution.exitGroups.filter { existingGroupIds.add(it.id) }
        return config.copy(
            nodes = config.nodes + extraNodes,
            groups = config.groups + extraGroups,
        )
    }

    /** Computes which custom groups a chain depends on (for cycle prevention when groups include chains). */
    fun referencedGroupIds(def: ProxyChainDef): Set<String> = buildSet {
        if (def.front.kind == ChainHopKind.CUSTOM_GROUP) def.front.groupId?.takeIf { it.isNotBlank() }?.let(::add)
        if (def.exit.kind == ChainHopKind.CUSTOM_GROUP) def.exit.groupId?.takeIf { it.isNotBlank() }?.let(::add)
    }
}
