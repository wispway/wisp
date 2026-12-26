package com.wisp.core.policy

import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.WispConfig
import com.wisp.core.util.Hashing
import kotlinx.serialization.Serializable

/**
 * Reliable selection strategies for user-defined cross-subscription strategy groups (v1.10.0).
 * Deliberately excludes fake round-robin load-balancing (unsupported natively by sing-box 1.14).
 */
object CustomGroupStrategy {
    const val MANUAL = "manual"
    const val LATENCY = "latency"
    const val FALLBACK = "fallback"
    const val SMART = "smart"

    val ALL = listOf(SMART, LATENCY, FALLBACK, MANUAL)

    fun normalize(raw: String?): String = when (raw?.trim()?.lowercase()) {
        MANUAL, LATENCY, FALLBACK, SMART -> raw.trim().lowercase()
        else -> SMART
    }

    fun label(strategy: String): String = when (normalize(strategy)) {
        MANUAL -> "手动固定"
        LATENCY -> "延迟优选"
        FALLBACK -> "故障转移"
        else -> "智能优选"
    }
}

/** Honest weighting presets for SMART custom strategy groups (v1.11.0). */
object SmartPreference {
    const val BALANCED = "balanced"
    const val RELIABILITY = "reliability"
    const val LOW_LATENCY = "low_latency"
    const val THROUGHPUT = "throughput"

    val ALL = listOf(BALANCED, RELIABILITY, LOW_LATENCY, THROUGHPUT)

    fun normalize(raw: String?): String = when (raw?.trim()?.lowercase()) {
        BALANCED, RELIABILITY, LOW_LATENCY, THROUGHPUT -> raw.trim().lowercase()
        else -> BALANCED
    }

    fun label(pref: String): String = when (normalize(pref)) {
        RELIABILITY -> "稳定可用"
        LOW_LATENCY -> "低延迟"
        THROUGHPUT -> "带宽优先"
        else -> "均衡"
    }

    fun shortHint(pref: String): String = when (normalize(pref)) {
        RELIABILITY -> "侧重服务可达率与低丢包，适合 AI 与办公"
        LOW_LATENCY -> "侧重低延迟与低抖动，适合日常与通讯"
        THROUGHPUT -> "侧重已测得的下载带宽，适合影音与下载"
        else -> "综合延迟、稳定性与服务可用性"
    }
}

/** Curated monochrome vector icon IDs (no noisy emoji wall). */
object CustomGroupIcon {
    const val GLOBE = "globe"
    const val SPARK = "spark"
    const val PLAY = "play"
    const val CHAT = "chat"
    const val CODE = "code"
    const val SHIELD = "shield"
    const val BOLT = "bolt"
    const val BRIEFCASE = "briefcase"
    const val COMPASS = "compass"
    const val LAYERS = "layers"

    val ALL = listOf(GLOBE, SPARK, PLAY, CHAT, CODE, SHIELD, BOLT, BRIEFCASE, COMPASS, LAYERS)
}

@Serializable
enum class ServiceProbeStatus {
    REACHABLE,
    RESTRICTED,
    UNREACHABLE,
}

/**
 * Pure-JVM performance snapshot produced by Wisp's layered node testing engine (v1.10.0).
 * Consumed by [SmartNodeScorer] and [CustomGroupResolver] for smart selection and service filtering.
 */
@Serializable
data class NodePerformanceSnapshot(
    val profileId: String,
    val nodeId: String,
    val testedAtMs: Long = 0L,
    /** Average HTTP 204 latency across consecutive samples (ms). */
    val avgLatencyMs: Int? = null,
    val minLatencyMs: Int? = null,
    val maxLatencyMs: Int? = null,
    /** Mean absolute deviation across consecutive latency samples (ms). */
    val jitterMs: Int? = null,
    /** Percentage of failed attempts in the burst (0..100). */
    val lossPercent: Int = 0,
    /** Measured real download throughput (Mbps), populated only on explicit deep speed test. */
    val downloadMbps: Double? = null,
    /** True/false when explicitly checked via SOCKS5 UDP ASSOCIATE; null if untested. */
    val udpSupported: Boolean? = null,
    val ipv4Supported: Boolean? = null,
    val ipv6Supported: Boolean? = null,
    val exitIp: String? = null,
    val exitCountryCode: String? = null,
    val exitRegion: String? = null,
    val exitIsp: String? = null,
    val exitAsn: String? = null,
    /** serviceId (or custom host) -> honest reachability outcome. */
    val serviceResults: Map<String, ServiceProbeStatus> = emptyMap(),
    /** Independent sample times; older snapshots fall back to testedAtMs. */
    val serviceTestedAt: Map<String, Long> = emptyMap(),
    val latencyAt: Long? = null,
    val downloadAt: Long? = null,
    val udpAt: Long? = null,
    val exitAt: Long? = null,
    val stackAt: Long? = null,
)

/** Explicit manual node member reference (tracks renames via paramHash). */
@Serializable
data class CustomNodeRef(
    val sourceProfileId: String,
    val sourceNodeId: String,
    val paramHash: String = "",
    val cachedNodeName: String = "",
    val cachedSourceName: String = "",
)

/** Dynamic multi-subscription node filter rules. */
@Serializable
data class CustomNodeFilter(
    /** Empty = aggregate across ALL stored subscriptions/profiles. */
    val sourceProfileIds: List<String> = emptyList(),
    /** Canonical region labels from [NodeRegion.NAMED_REGIONS] (empty = all regions). */
    val regions: List<String> = emptyList(),
    /** Lowercase protocol types from [com.wisp.core.model.NodeTypes] (empty = all protocols). */
    val protocols: List<String> = emptyList(),
    /** Keep nodes matching ANY include keyword (empty = no include constraint). */
    val includeKeywords: List<String> = emptyList(),
    /** Drop nodes matching ANY exclude keyword. */
    val excludeKeywords: List<String> = emptyList(),
    /** Optional regex matched against node name (invalid regex is ignored safely). */
    val nameRegex: String? = null,
    /** Optional serviceId: when set, nodes proven UNREACHABLE/RESTRICTED for this service are excluded. */
    val requireServiceId: String? = null,
) {
    val isEmpty: Boolean
        get() = sourceProfileIds.isEmpty() && regions.isEmpty() && protocols.isEmpty() &&
            includeKeywords.isEmpty() && excludeKeywords.isEmpty() &&
            nameRegex.isNullOrBlank() && requireServiceId.isNullOrBlank()
}

/**
 * User-defined autonomous cross-subscription strategy group (v1.10.0).
 * Stored globally so subscriptions supply nodes while the user owns routing topology.
 */
@Serializable
data class CustomGroupDef(
    /** Stable ID prefixed with `cg_`. */
    val id: String,
    val name: String,
    val icon: String = CustomGroupIcon.GLOBE,
    val strategy: String = CustomGroupStrategy.SMART,
    val order: Int = 0,
    /** When true, applies [filter] dynamically across subscriptions; always merges [manualMembers]. */
    val dynamicEnabled: Boolean = true,
    val filter: CustomNodeFilter = CustomNodeFilter(),
    val manualMembers: List<CustomNodeRef> = emptyList(),
    /** Other `cg_*` group IDs nested inside this group (cycle-checked at resolve time). */
    val nestedGroupIds: List<String> = emptyList(),
    /** Optional `pc_*` proxy chain IDs included as members of this group (v1.11.0, cycle-checked). */
    val chainIds: List<String> = emptyList(),
    /** Explicit member outbound tag selected when [strategy] is MANUAL (or user override). */
    val selectedMemberTag: String? = null,
    /** Optional serviceId used to rank members by real reachability + latency + stability. */
    val probeServiceId: String? = null,
    /** Weighting preference when [strategy] == SMART (v1.11.0). */
    val smartPreference: String = SmartPreference.BALANCED,
    val enabled: Boolean = true,
    /** Node identity is independent of the current host. Tags are only stable for nested groups. */
    val selectedNode: CustomNodeRef? = null,
) {
    val policyTarget: String get() = PolicyTargets.group(id)
}

data class ResolvedCustomMember(
    val sourceProfileId: String,
    val sourceProfileName: String,
    val sourceNodeId: String,
    val outboundTag: String,
    val node: Node,
    val fromHostProfile: Boolean,
    val score: Double = 50.0,
) {
    fun reference() = CustomNodeRef(sourceProfileId, sourceNodeId, AttachedNodeResolver.nodeParamHash(node))
}

data class ResolvedCustomGroup(
    val def: CustomGroupDef,
    val compiledGroup: Group,
    val members: List<ResolvedCustomMember>,
    val nestedGroupIds: List<String>,
    val recommendedTag: String?,
    val emptyFallback: Boolean = false,
    val chainMemberIds: List<String> = emptyList(),
) {
    val effectiveNodeCount: Int get() = members.size
}

data class CustomGroupResolution(
    val groups: List<ResolvedCustomGroup> = emptyList(),
    /** Cross-profile nodes to inject into the ephemeral compile/eval WispConfig (deduplicated by outboundTag). */
    val injectedNodes: List<Node> = emptyList(),
    val warnings: List<String> = emptyList(),
) {
    val isEmpty: Boolean get() = groups.isEmpty()
    fun byId(groupId: String): ResolvedCustomGroup? = groups.firstOrNull { it.def.id == groupId }
}

/** Deterministic node quality & performance scorer feeding SMART/LATENCY selection (0.0..100.0). */
object SmartNodeScorer {
    fun score(
        perf: NodePerformanceSnapshot?,
        historicalLatencyMs: Int?,
        historicalSuccessRate: Float?,
        preferredServiceId: String?,
        preference: String = SmartPreference.BALANCED,
    ): Double {
        val pref = SmartPreference.normalize(preference)
        var points = 50.0

        // 1. Latency score (weighted by preference)
        val latency = perf?.avgLatencyMs ?: historicalLatencyMs
        if (latency != null && latency > 0) {
            points += when (pref) {
                SmartPreference.LOW_LATENCY -> when {
                    latency <= 45 -> 36.0
                    latency <= 90 -> 28.0
                    latency <= 160 -> 18.0
                    latency <= 260 -> 6.0
                    latency <= 450 -> -6.0
                    else -> -20.0
                }
                SmartPreference.RELIABILITY -> when {
                    latency <= 80 -> 18.0
                    latency <= 180 -> 15.0
                    latency <= 320 -> 10.0
                    latency <= 550 -> 2.0
                    else -> -10.0
                }
                SmartPreference.THROUGHPUT -> when {
                    latency <= 80 -> 20.0
                    latency <= 180 -> 16.0
                    latency <= 320 -> 10.0
                    latency <= 600 -> 2.0
                    else -> -10.0
                }
                else -> when {
                    latency <= 60 -> 30.0
                    latency <= 120 -> 24.0
                    latency <= 220 -> 16.0
                    latency <= 350 -> 8.0
                    latency <= 600 -> 0.0
                    else -> -12.0
                }
            }
        }

        // 2. Jitter & loss penalty
        val jitter = perf?.jitterMs
        if (jitter != null) {
            val jitterMul = when (pref) {
                SmartPreference.LOW_LATENCY -> 1.35
                SmartPreference.RELIABILITY -> 1.25
                else -> 1.0
            }
            val basePen = when {
                jitter <= 15 -> 0.0
                jitter <= 40 -> 4.0
                jitter <= 90 -> 10.0
                else -> 18.0
            }
            points -= basePen * jitterMul
        }
        val loss = perf?.lossPercent ?: 0
        if (loss > 0) {
            val lossMul = if (pref == SmartPreference.RELIABILITY) 0.7 else 0.45
            points -= (loss * lossMul)
        }

        // 3. Historical success rate bonus/penalty
        if (historicalSuccessRate != null) {
            val rateWeight = if (pref == SmartPreference.RELIABILITY) 34.0 else 20.0
            points += ((historicalSuccessRate - 0.5f) * rateWeight)
        }

        // 4. Optional measured download speed bonus (only when genuinely measured)
        val mbps = perf?.downloadMbps
        if (mbps != null && mbps > 0.0) {
            points += when (pref) {
                SmartPreference.THROUGHPUT -> when {
                    mbps >= 100.0 -> 28.0
                    mbps >= 50.0 -> 22.0
                    mbps >= 20.0 -> 14.0
                    mbps >= 8.0 -> 7.0
                    else -> 2.0
                }
                SmartPreference.LOW_LATENCY -> when {
                    mbps >= 80.0 -> 6.0
                    mbps >= 25.0 -> 3.0
                    else -> 0.0
                }
                else -> when {
                    mbps >= 100.0 -> 10.0
                    mbps >= 40.0 -> 7.0
                    mbps >= 15.0 -> 4.0
                    else -> 1.0
                }
            }
        }

        // 5. Service reachability boost/penalty
        val svcId = preferredServiceId?.takeIf { it.isNotBlank() }
        if (svcId != null && perf != null) {
            val reachBonus = if (pref == SmartPreference.RELIABILITY) 26.0 else 18.0
            val restrictPen = if (pref == SmartPreference.RELIABILITY) 40.0 else 30.0
            val unreachPen = if (pref == SmartPreference.RELIABILITY) 52.0 else 45.0
            when (perf.serviceResults[svcId]) {
                ServiceProbeStatus.REACHABLE -> points += reachBonus
                ServiceProbeStatus.RESTRICTED -> points -= restrictPen
                ServiceProbeStatus.UNREACHABLE -> points -= unreachPen
                null -> Unit
            }
        }

        return points.coerceIn(0.0, 100.0)
    }

    /** True if at least one member has an actual measured download throughput sample. */
    fun hasThroughputData(
        members: List<ResolvedCustomMember>,
        perfByKey: Map<String, NodePerformanceSnapshot>,
    ): Boolean = members.any { m ->
        val mbps = perfByKey["${m.sourceProfileId}|${m.sourceNodeId}"]?.downloadMbps
        mbps != null && mbps > 0.0
    }
}

object CustomGroupResolver {
    const val GROUP_ID_PREFIX = "cg_"
    const val NODE_TAG_PREFIX = "cgn:"

    fun isCustomGroupId(id: String): Boolean = id.startsWith(GROUP_ID_PREFIX)

    fun isCrossNodeTag(tag: String): Boolean = tag.startsWith(NODE_TAG_PREFIX)

    fun crossNodeTag(sourceProfileId: String, sourceNodeId: String): String =
        NODE_TAG_PREFIX + Hashing.shortId("", "$sourceProfileId|$sourceNodeId")

    fun newGroupId(name: String, existingIds: Set<String>): String {
        val base = GROUP_ID_PREFIX + Hashing.shortId("", name.ifBlank { "group" } + "|" + System.nanoTime())
        var id = base
        var n = 2
        while (id in existingIds) id = "${base}_${n++}"
        return id
    }

    /**
     * Resolves all enabled [customGroups] against live [sourceConfigs] (including [hostProfileId]).
     * Never mutates source configs or copies credentials across profiles.
     */
    fun resolve(
        hostProfileId: String,
        hostConfig: WispConfig,
        customGroups: List<CustomGroupDef>,
        sourceConfigs: Map<String, WispConfig>,
        sourceNames: Map<String, String> = emptyMap(),
        perfByKey: Map<String, NodePerformanceSnapshot> = emptyMap(),
        historyLatencyByKey: Map<String, Int> = emptyMap(),
        historySuccessRateByKey: Map<String, Float> = emptyMap(),
    ): CustomGroupResolution {
        val activeDefs = customGroups.filter { it.enabled && it.id.startsWith(GROUP_ID_PREFIX) }
            .sortedWith(compareBy<CustomGroupDef> { it.order }.thenBy { it.name })
        if (activeDefs.isEmpty()) return CustomGroupResolution()

        val allSources = LinkedHashMap<String, WispConfig>()
        allSources[hostProfileId] = hostConfig
        for ((pid, cfg) in sourceConfigs) {
            if (pid !in allSources) allSources[pid] = cfg
        }
        val namesMap = allSources.mapValues { (pid, cfg) ->
            sourceNames[pid]?.takeIf { it.isNotBlank() } ?: cfg.name
        }

        val activeIds = activeDefs.mapTo(HashSet()) { it.id }
        val injectedByTag = LinkedHashMap<String, Node>()
        val warnings = mutableListOf<String>()

        // Pass 1: resolve direct concrete members for every group
        val membersByGroup = LinkedHashMap<String, List<ResolvedCustomMember>>()
        for (def in activeDefs) {
            val matched = resolveConcreteMembers(
                hostProfileId = hostProfileId,
                def = def,
                allSources = allSources,
                sourceNames = namesMap,
                perfByKey = perfByKey,
                historyLatencyByKey = historyLatencyByKey,
                historySuccessRateByKey = historySuccessRateByKey,
            )
            membersByGroup[def.id] = matched
            for (m in matched) {
                if (!m.fromHostProfile && m.outboundTag !in injectedByTag) {
                    injectedByTag[m.outboundTag] = m.node
                }
            }
        }

        // Pass 2: validate nested group links without cycles
        val nestedEdges = LinkedHashMap<String, List<String>>()
        for (def in activeDefs) {
            val validNested = mutableListOf<String>()
            for (targetId in def.nestedGroupIds.distinct()) {
                if (targetId == def.id || targetId !in activeIds) continue
                if (wouldCreateCycle(def.id, targetId, nestedEdges)) {
                    warnings += "策略组「${def.name}」存在循环嵌套，已跳过子组"
                    continue
                }
                validNested += targetId
            }
            nestedEdges[def.id] = validNested
        }

        // Pass 3: build compiled Groups
        val resolvedGroups = activeDefs.map { def ->
            val members = membersByGroup[def.id].orEmpty()
            val nested = nestedEdges[def.id].orEmpty()
            val strategy = CustomGroupStrategy.normalize(def.strategy)
            val allMemberTags = (nested + members.map { it.outboundTag }).distinct()

            if (allMemberTags.isEmpty()) {
                warnings += "自定义策略组「${def.name}」当前未匹配到节点，已安全回退默认代理"
                val fallbackGroup = Group(
                    id = def.id,
                    name = def.name,
                    type = GroupType.SELECT,
                    members = listOf(hostConfig.defaultProxy),
                )
                ResolvedCustomGroup(
                    def = def,
                    compiledGroup = fallbackGroup,
                    members = emptyList(),
                    nestedGroupIds = emptyList(),
                    recommendedTag = hostConfig.defaultProxy,
                    emptyFallback = true,
                )
            } else {
                val recommended = when (strategy) {
                    CustomGroupStrategy.FALLBACK -> allMemberTags.first()
                    CustomGroupStrategy.MANUAL -> manualTag(def, members, nested) ?: allMemberTags.first()
                    else -> members.firstOrNull()?.outboundTag ?: allMemberTags.first()
                }
                // Compile pure latency groups with >= 2 concrete nodes (and no nested groups) to native sing-box urltest;
                // SMART / FALLBACK / MANUAL compile to selector with our ranked default + coordinator management.
                val compiledType = if (strategy == CustomGroupStrategy.LATENCY && nested.isEmpty() && members.size >= 2) {
                    GroupType.URL_TEST
                } else {
                    GroupType.SELECT
                }
                val compiled = Group(
                    id = def.id,
                    name = def.name,
                    type = compiledType,
                    members = allMemberTags,
                    intervalSec = 300,
                    toleranceMs = 50,
                )
                ResolvedCustomGroup(
                    def = def,
                    compiledGroup = compiled,
                    members = members,
                    nestedGroupIds = nested,
                    recommendedTag = recommended,
                    emptyFallback = false,
                )
            }
        }

        return CustomGroupResolution(
            groups = resolvedGroups,
            injectedNodes = injectedByTag.values.toList(),
            warnings = warnings.distinct(),
        )
    }

    private fun manualTag(def: CustomGroupDef, members: List<ResolvedCustomMember>, nested: List<String>): String? {
        val ref = def.selectedNode
        if (ref != null) {
            val source = members.filter { it.sourceProfileId == ref.sourceProfileId }
            val exact = source.firstOrNull { it.sourceNodeId == ref.sourceNodeId }
            if (ref.paramHash.isBlank()) return exact?.outboundTag
            if (exact != null && AttachedNodeResolver.nodeParamHash(exact.node) == ref.paramHash) return exact.outboundTag
            return source.singleOrNull { AttachedNodeResolver.nodeParamHash(it.node) == ref.paramHash }?.outboundTag
        }
        val old = def.selectedMemberTag ?: return null
        if (old in nested) return old
        // Pre-release records stored a host-relative ID or a cross-profile tag.
        return members.singleOrNull {
            if (isCrossNodeTag(old)) crossNodeTag(it.sourceProfileId, it.sourceNodeId) == old else it.sourceNodeId == old
        }?.outboundTag
    }

    /** Lightweight live preview of matched nodes for the Group Editor UI. */
    fun previewMatches(
        hostProfileId: String,
        def: CustomGroupDef,
        allSources: Map<String, WispConfig>,
        sourceNames: Map<String, String> = emptyMap(),
        perfByKey: Map<String, NodePerformanceSnapshot> = emptyMap(),
    ): List<ResolvedCustomMember> = resolveConcreteMembers(
        hostProfileId = hostProfileId,
        def = def,
        allSources = allSources,
        sourceNames = sourceNames,
        perfByKey = perfByKey,
        historyLatencyByKey = emptyMap(),
        historySuccessRateByKey = emptyMap(),
    )

    private fun resolveConcreteMembers(
        hostProfileId: String,
        def: CustomGroupDef,
        allSources: Map<String, WispConfig>,
        sourceNames: Map<String, String>,
        perfByKey: Map<String, NodePerformanceSnapshot>,
        historyLatencyByKey: Map<String, Int>,
        historySuccessRateByKey: Map<String, Float>,
    ): List<ResolvedCustomMember> {
        val seenTag = HashSet<String>()
        val results = mutableListOf<ResolvedCustomMember>()
        val strategy = CustomGroupStrategy.normalize(def.strategy)
        val serviceKey = def.probeServiceId?.takeIf { it.isNotBlank() } ?: def.filter.requireServiceId?.takeIf { it.isNotBlank() }

        fun addMatched(pid: String, cfg: WispConfig, node: Node) {
            val fromHost = pid == hostProfileId
            val tag = if (fromHost) node.id else crossNodeTag(pid, node.id)
            if (!seenTag.add(tag)) return
            val srcName = sourceNames[pid]?.takeIf { it.isNotBlank() } ?: cfg.name
            val displayName = node.name
            val perfKey = "$pid|${node.id}"
            val perf = perfByKey[perfKey]
            val sc = SmartNodeScorer.score(
                perf = perf,
                historicalLatencyMs = historyLatencyByKey[perfKey],
                historicalSuccessRate = historySuccessRateByKey[perfKey],
                preferredServiceId = serviceKey,
                preference = def.smartPreference,
            )
            results += ResolvedCustomMember(
                sourceProfileId = pid,
                sourceProfileName = srcName,
                sourceNodeId = node.id,
                outboundTag = tag,
                node = if (fromHost) node else node.copy(id = tag, name = displayName),
                fromHostProfile = fromHost,
                score = sc,
            )
        }

        // 1. Explicit manual members (preserve user priority order, follow renames via paramHash)
        for (ref in def.manualMembers) {
            val cfg = allSources[ref.sourceProfileId] ?: continue
            val direct = cfg.nodes.firstOrNull { it.id == ref.sourceNodeId }
            val node = when {
                direct != null && (ref.paramHash.isBlank() || AttachedNodeResolver.nodeParamHash(direct) == ref.paramHash) -> direct
                ref.paramHash.isNotBlank() -> cfg.nodes.filter { AttachedNodeResolver.nodeParamHash(it) == ref.paramHash }.singleOrNull() ?: direct
                else -> direct
            } ?: continue
            addMatched(ref.sourceProfileId, cfg, node)
        }

        // 2. Dynamic cross-subscription filter
        if (def.dynamicEnabled) {
            val f = def.filter
            val allowedProfiles = f.sourceProfileIds.toSet()
            val allowedRegions = f.regions.toSet()
            val allowedProtocols = f.protocols.mapTo(HashSet()) { it.lowercase() }
            val inc = f.includeKeywords.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
            val exc = f.excludeKeywords.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
            val regex = f.nameRegex?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                runCatching { Regex(raw, RegexOption.IGNORE_CASE) }.getOrNull()
            }
            val reqService = f.requireServiceId?.trim()?.takeIf { it.isNotEmpty() }

            for ((pid, cfg) in allSources) {
                if (allowedProfiles.isNotEmpty() && pid !in allowedProfiles) continue
                for (node in cfg.nodes) {
                    if (allowedRegions.isNotEmpty() && NodeRegion.classify(node.name) !in allowedRegions) continue
                    if (allowedProtocols.isNotEmpty() && node.type.lowercase() !in allowedProtocols) continue
                    val lower = node.name.lowercase()
                    if (inc.isNotEmpty() && inc.none { lower.contains(it) }) continue
                    if (exc.isNotEmpty() && exc.any { lower.contains(it) }) continue
                    if (regex != null && !regex.containsMatchIn(node.name)) continue
                    if (reqService != null) {
                        val status = perfByKey["$pid|${node.id}"]?.serviceResults?.get(reqService)
                        if (status == ServiceProbeStatus.UNREACHABLE || status == ServiceProbeStatus.RESTRICTED) continue
                    }
                    addMatched(pid, cfg, node)
                }
            }
        }

        return when (strategy) {
            CustomGroupStrategy.SMART -> results.sortedByDescending { it.score }
            CustomGroupStrategy.LATENCY -> results.sortedWith(
                compareBy<ResolvedCustomMember> {
                    val key = "${it.sourceProfileId}|${it.sourceNodeId}"
                    perfByKey[key]?.avgLatencyMs ?: historyLatencyByKey[key] ?: Int.MAX_VALUE
                }.thenByDescending { it.score },
            )
            // MANUAL and FALLBACK preserve explicit member/source order!
            else -> results
        }
    }

    private fun wouldCreateCycle(
        fromId: String,
        toId: String,
        existingEdges: Map<String, List<String>>,
    ): Boolean {
        val stack = ArrayDeque<String>()
        val visited = HashSet<String>()
        stack.addLast(toId)
        while (stack.isNotEmpty()) {
            val cur = stack.removeLast()
            if (cur == fromId) return true
            if (!visited.add(cur)) continue
            existingEdges[cur]?.forEach { stack.addLast(it) }
        }
        return false
    }

    /**
     * Phase-2 chain attachment (v1.11.0): attaches available `pc_*` proxy chains listed in
     * [CustomGroupDef.chainIds] into resolved custom groups while strictly blocking any transitive
     * `group -> chain -> group` cycle.
     */
    fun attachChains(
        resolution: CustomGroupResolution,
        chains: ProxyChainResolution,
        hostDefaultProxy: String,
    ): CustomGroupResolution {
        if (resolution.isEmpty || chains.isEmpty) return resolution
        if (resolution.groups.none { it.def.chainIds.isNotEmpty() }) return resolution

        val availableChains = chains.chains.filter { it.available }.associateBy { it.def.id }
        // Build directed dependency graph: group -> nested groups, chain -> groups it uses
        val groupToGroups = resolution.groups.associate { it.def.id to it.nestedGroupIds }
        fun chainReachesGroup(chainId: String, targetGroupId: String): Boolean {
            val def = availableChains[chainId]?.def ?: return false
            val stack = ArrayDeque<String>()
            val seen = HashSet<String>()
            ProxyChainResolver.referencedGroupIds(def).forEach { stack.addLast(it) }
            while (stack.isNotEmpty()) {
                val cur = stack.removeLast()
                if (cur == targetGroupId) return true
                if (!seen.add(cur)) continue
                groupToGroups[cur]?.forEach { stack.addLast(it) }
            }
            return false
        }

        val warnings = resolution.warnings.toMutableList()
        val updated = resolution.groups.map { rg ->
            val wanted = rg.def.chainIds.distinct()
            if (wanted.isEmpty()) return@map rg
            val attached = mutableListOf<String>()
            for (cid in wanted) {
                if (cid !in availableChains) continue
                if (chainReachesGroup(cid, rg.def.id)) {
                    warnings += "策略组「${rg.def.name}」与链式代理存在循环引用，已跳过该链路"
                    continue
                }
                attached += cid
            }
            if (attached.isEmpty()) return@map rg

            val baseTags = if (rg.emptyFallback) emptyList() else rg.compiledGroup.members
            val combined = (attached + baseTags).distinct()
            val strategy = CustomGroupStrategy.normalize(rg.def.strategy)
            val recommended = when (strategy) {
                CustomGroupStrategy.MANUAL -> {
                    val saved = rg.def.selectedMemberTag
                    if (saved != null && saved in attached) saved
                    else rg.recommendedTag?.takeIf { it in combined && !rg.emptyFallback } ?: combined.first()
                }
                CustomGroupStrategy.FALLBACK -> combined.first()
                else -> combined.first()
            }
            // Groups containing chains compile as SELECT so Runtime/User can choose cleanly.
            val compiled = rg.compiledGroup.copy(
                type = GroupType.SELECT,
                members = combined,
            )
            // Remove stale empty-fallback warning if chains made the group non-empty.
            if (rg.emptyFallback) {
                warnings.removeAll { it.contains("自定义策略组「${rg.def.name}」当前未匹配到节点") }
            }
            rg.copy(
                compiledGroup = compiled,
                recommendedTag = recommended,
                emptyFallback = false,
                chainMemberIds = attached,
            )
        }
        return resolution.copy(groups = updated, warnings = warnings.distinct())
    }

    /**
     * Ephemerally appends injected cross-profile nodes and compiled `cg_*` custom groups onto
     * [hostConfig] for compilation and policy evaluation without mutating stored host configs.
     */
    fun injectOutbounds(hostConfig: WispConfig, resolution: CustomGroupResolution): WispConfig {
        if (resolution.isEmpty) return hostConfig
        val existingNodeIds = hostConfig.nodes.mapTo(HashSet()) { it.id }
        val existingGroupIds = hostConfig.groups.mapTo(HashSet()) { it.id }
        val extraNodes = resolution.injectedNodes.filter { it.id !in existingNodeIds && it.id !in existingGroupIds }
        val extraGroups = resolution.groups.map { it.compiledGroup }.filter { it.id !in existingGroupIds && it.id !in existingNodeIds }
        if (extraNodes.isEmpty() && extraGroups.isEmpty()) return hostConfig
        return hostConfig.copy(
            nodes = hostConfig.nodes + extraNodes,
            groups = extraGroups + hostConfig.groups,
        )
    }

    /** Computes recommended default selections for all resolved custom groups. */
    fun defaultSelections(resolution: CustomGroupResolution): Map<String, String> {
        if (resolution.isEmpty) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (rg in resolution.groups) {
            val tag = rg.recommendedTag
            if (!tag.isNullOrBlank() && rg.compiledGroup.type == GroupType.SELECT) {
                out[rg.def.id] = tag
            }
        }
        return out
    }
}
