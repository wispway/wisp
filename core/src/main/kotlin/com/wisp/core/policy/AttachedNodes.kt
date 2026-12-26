package com.wisp.core.policy

import com.wisp.core.model.Node
import com.wisp.core.model.WispConfig
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.MessageDigest

/**
 * What happens to rules/app policies targeting an attached node when its source profile or node disappears.
 * - [FALLBACK_DEFAULT]: safely falls back to the host profile's default proxy (never silent DIRECT).
 * - [REJECT]: fail-closed anti-leak mode — blocks matching connections until rebound or changed.
 */
@Serializable
enum class AttachedMissingPolicy {
    FALLBACK_DEFAULT,
    REJECT,
}

/**
 * Pure JVM cross-profile node reference (v1.6.0, lifecycle & fail-closed in v1.7.0).
 *
 * References one concrete node from another stored profile without copying credentials,
 * DNS, rules, or strategy groups into the host profile.
 */
@Serializable
data class AttachedNodeRef(
    /** Stable local reference ID inside the host profile; compiled outbound tag is `ext:<id>`. */
    val id: String,
    /** ID of the source profile owning the referenced node. */
    val sourceProfileId: String,
    /** Node ID inside the source profile. */
    val sourceNodeId: String,
    /** Canonical SHA-256 fingerprint of connection parameters so node renames auto-follow. */
    val paramHash: String = "",
    /** Cached display names for clear UI diagnostics if the source profile or node disappears. */
    val cachedNodeName: String = "",
    val cachedSourceName: String = "",
    /** Failure handling when the referenced source profile or node disappears (default: safe fallback to default proxy). */
    val onMissing: AttachedMissingPolicy = AttachedMissingPolicy.FALLBACK_DEFAULT,
) {
    val outboundTag: String get() = AttachedNodeResolver.outboundTag(id)
    val policyTarget: String get() = PolicyTargets.node(outboundTag)
}

data class ResolvedAttachedNode(
    val ref: AttachedNodeRef,
    val outboundTag: String,
    /** Isolated copy of the source node with `id = outboundTag` and display name `node · source`. */
    val node: Node,
    val sourceNodeName: String,
    val sourceProfileName: String,
) {
    val displayLabel: String get() = node.name
}

data class MissingAttachedNode(
    val ref: AttachedNodeRef,
    val reason: String,
) {
    val outboundTag: String get() = ref.outboundTag
    val label: String
        get() = buildString {
            append(ref.cachedNodeName.ifBlank { ref.sourceNodeId })
            if (ref.cachedSourceName.isNotBlank()) append(" · ").append(ref.cachedSourceName)
        }
}

data class AttachedNodeResolution(
    val resolved: List<ResolvedAttachedNode> = emptyList(),
    val missing: List<MissingAttachedNode> = emptyList(),
    /** Refs whose sourceNodeId or cached names updated via exact parameter-hash tracking. */
    val updatedRefs: Map<String, AttachedNodeRef> = emptyMap(),
) {
    val isEmpty: Boolean get() = resolved.isEmpty() && missing.isEmpty()
    val hasMissing: Boolean get() = missing.isNotEmpty()
    fun labelForOutboundTag(tag: String): String? =
        resolved.firstOrNull { it.outboundTag == tag }?.displayLabel
            ?: missing.firstOrNull { it.outboundTag == tag }?.label
}

/** Names and cached source IDs are not part of the compiled outbound. */
fun AttachedNodeResolution.sameRoutesAs(other: AttachedNodeResolution): Boolean =
    missing == other.missing && resolved.size == other.resolved.size && resolved.indices.all { i ->
        val a = resolved[i]
        val b = other.resolved[i]
        a.outboundTag == b.outboundTag && a.node.copy(name = b.node.name) == b.node
    }

object AttachedNodeResolver {
    const val OUTBOUND_PREFIX = "ext:"

    @OptIn(ExperimentalSerializationApi::class)
    private val canonicalNodeJson = Json {
        encodeDefaults = true
        explicitNulls = false
    }

    fun outboundTag(refId: String): String = "$OUTBOUND_PREFIX$refId"

    fun isAttachedOutboundTag(tag: String): Boolean = tag.startsWith(OUTBOUND_PREFIX)

    fun isAttachedTarget(target: String): Boolean = target.startsWith("NODE:$OUTBOUND_PREFIX")

    fun refIdOfOutboundTag(tag: String): String? =
        if (tag.startsWith(OUTBOUND_PREFIX)) tag.removePrefix(OUTBOUND_PREFIX).takeIf { it.isNotEmpty() } else null

    /** Pure JVM canonical connection fingerprint (excludes id and display name). */
    fun nodeParamHash(node: Node): String {
        val raw = canonicalNodeJson.encodeToString(Node.serializer(), node.copy(id = "", name = ""))
        return MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    /**
     * Resolves host [refs] against live [sourceConfigs].
     *
     * Rules:
     * - Self-references (`sourceProfileId == hostProfileId`) are ignored.
     * - Exact `sourceNodeId` matches directly when parameter fingerprint still matches (or no hash was stored).
     * - When a source subscription renames/re-IDs a node with identical parameters, follows the unique
     *   [nodeParamHash] match automatically (never guesses by display name).
     * - Missing sources or removed nodes are reported in [AttachedNodeResolution.missing] and NEVER
     *   substituted with DIRECT.
     */
    fun resolve(
        hostProfileId: String,
        refs: List<AttachedNodeRef>,
        sourceConfigs: Map<String, WispConfig>,
        sourceNames: Map<String, String> = emptyMap(),
    ): AttachedNodeResolution {
        if (refs.isEmpty()) return AttachedNodeResolution()
        val resolved = mutableListOf<ResolvedAttachedNode>()
        val missing = mutableListOf<MissingAttachedNode>()
        val updated = LinkedHashMap<String, AttachedNodeRef>()
        val seenRefIds = HashSet<String>()

        for (ref in refs) {
            if (ref.id.isBlank() || !seenRefIds.add(ref.id)) continue
            if (ref.sourceProfileId.isBlank() || ref.sourceProfileId == hostProfileId) {
                missing += MissingAttachedNode(ref, "引用来源无效")
                continue
            }
            val srcConfig = sourceConfigs[ref.sourceProfileId]
            if (srcConfig == null) {
                missing += MissingAttachedNode(ref, "来源配置已删除")
                continue
            }
            val srcName = sourceNames[ref.sourceProfileId]?.takeIf { it.isNotBlank() } ?: srcConfig.name
            val directMatch = srcConfig.nodes.firstOrNull { it.id == ref.sourceNodeId }
            val matchedNode: Node? = when {
                directMatch != null && (ref.paramHash.isBlank() || nodeParamHash(directMatch) == ref.paramHash) -> directMatch
                ref.paramHash.isNotBlank() -> srcConfig.nodes.filter { nodeParamHash(it) == ref.paramHash }.singleOrNull()
                    ?: directMatch
                else -> directMatch
            }
            if (matchedNode == null) {
                missing += MissingAttachedNode(ref, "节点已从来源下线")
                continue
            }
            val freshHash = nodeParamHash(matchedNode)
            val nextRef = ref.copy(
                sourceNodeId = matchedNode.id,
                paramHash = freshHash,
                cachedNodeName = matchedNode.name,
                cachedSourceName = srcName,
            )
            if (nextRef != ref) updated[ref.id] = nextRef

            val tag = outboundTag(ref.id)
            val displayName = if (srcName.isNotBlank()) "${matchedNode.name} · $srcName" else matchedNode.name
            resolved += ResolvedAttachedNode(
                ref = nextRef,
                outboundTag = tag,
                node = matchedNode.copy(id = tag, name = displayName),
                sourceNodeName = matchedNode.name,
                sourceProfileName = srcName,
            )
        }
        return AttachedNodeResolution(resolved, missing, updated)
    }

    /**
     * Returns an ephemeral compile/evaluation view of [hostConfig] containing isolated attached
     * outbounds (`ext:<refId>`). Never modifies groups, rules, DNS, or persisted host profiles.
     */
    fun injectOutbounds(hostConfig: WispConfig, resolution: AttachedNodeResolution): WispConfig {
        if (resolution.resolved.isEmpty()) return hostConfig
        val existingIds = HashSet<String>(hostConfig.nodes.size + hostConfig.groups.size).apply {
            hostConfig.nodes.forEach { add(it.id) }
            hostConfig.groups.forEach { add(it.id) }
        }
        val extraNodes = resolution.resolved
            .map { it.node }
            .filter { it.id !in existingIds }
        if (extraNodes.isEmpty()) return hostConfig
        return hostConfig.copy(nodes = hostConfig.nodes + extraNodes)
    }
}

/** Reverse usage summary of one attached node reference inside its host profile (v1.7.0). */
data class AttachedNodeUsage(
    val refId: String,
    val personalRules: List<PersonalRule> = emptyList(),
    val appPackages: List<String> = emptyList(),
    /** List of (sceneName, packageName) pairs in network scenes referencing this attached node. */
    val sceneApps: List<Pair<String, String>> = emptyList(),
) {
    val totalCount: Int get() = personalRules.size + appPackages.size + sceneApps.size
    val isEmpty: Boolean get() = totalCount == 0

    fun conciseSummary(): String? {
        if (isEmpty) return null
        val parts = buildList {
            if (personalRules.isNotEmpty()) add("${personalRules.size} 条规则")
            if (appPackages.isNotEmpty()) add("${appPackages.size} 个应用")
            if (sceneApps.isNotEmpty()) add("${sceneApps.size} 项场景")
        }
        return parts.joinToString("、")
    }
}

/** Impact on one host profile when a source profile is deleted or updated (v1.7.0). */
data class AttachedProfileImpact(
    val hostProfileId: String,
    val hostProfileName: String,
    val affectedRefs: List<AttachedNodeRef>,
    val ruleCount: Int,
    val appCount: Int,
    val sceneAppCount: Int,
) {
    val hasFailClosed: Boolean get() = affectedRefs.any { it.onMissing == AttachedMissingPolicy.REJECT }
}

data class AttachedImpactSummary(
    val profiles: List<AttachedProfileImpact> = emptyList(),
) {
    val isEmpty: Boolean get() = profiles.isEmpty()
    val totalNodes: Int get() = profiles.sumOf { it.affectedRefs.size }
    val totalRules: Int get() = profiles.sumOf { it.ruleCount }
    val totalApps: Int get() = profiles.sumOf { it.appCount }
    val totalSceneApps: Int get() = profiles.sumOf { it.sceneAppCount }
    val hasFailClosed: Boolean get() = profiles.any { it.hasFailClosed }

    fun formatWarning(actionVerb: String): String? {
        if (isEmpty) return null
        val detailParts = buildList {
            if (totalRules > 0) add("$totalRules 条规则")
            if (totalApps > 0) add("$totalApps 个应用")
            if (totalSceneApps > 0) add("$totalSceneApps 项场景")
        }
        val usageSuffix = if (detailParts.isEmpty()) "" else "，关联 ${detailParts.joinToString("、")}"
        val hostPart = if (profiles.size == 1) {
            "${profiles.first().hostProfileName} 的 $totalNodes 个附加节点"
        } else {
            "${profiles.size} 个配置中的 $totalNodes 个附加节点"
        }
        val tail = if (hasFailClosed) "，含防泄漏节点，失效后将拒绝连接" else ""
        return "${actionVerb}后 ${hostPart}将失效${usageSuffix}${tail}"
    }
}

/** Pure JVM lifecycle helpers for attached nodes: lossless rebind, reverse lookup, and impact preview. */
object AttachedNodeLifecycle {
    /**
     * Atomically repoints [ref] to [newNode] in [newSourceProfileId] while preserving its stable
     * `id` (`ext:<id>`) and [AttachedNodeRef.onMissing] policy — zero rules or app policies need rewriting.
     */
    fun rebind(
        ref: AttachedNodeRef,
        newSourceProfileId: String,
        newNode: Node,
        newSourceName: String,
    ): AttachedNodeRef = ref.copy(
        sourceProfileId = newSourceProfileId,
        sourceNodeId = newNode.id,
        paramHash = AttachedNodeResolver.nodeParamHash(newNode),
        cachedNodeName = newNode.name,
        cachedSourceName = newSourceName,
    )

    /** Lists all personal rules, app policies, and scene app overrides referencing [refId]. */
    fun usageOf(
        refId: String,
        profilePolicy: ProfilePolicy,
        sceneAppOverridesBySceneName: Map<String, Map<String, String>> = emptyMap(),
    ): AttachedNodeUsage {
        val target = PolicyTargets.node(AttachedNodeResolver.outboundTag(refId))
        val rules = profilePolicy.personalRules.filter { it.target == target }
        val apps = profilePolicy.appPolicies.entries
            .filter { it.value == target }
            .map { it.key }
            .sorted()
        val sceneApps = buildList {
            for ((sceneName, overrides) in sceneAppOverridesBySceneName) {
                for ((pkg, rawTarget) in overrides) {
                    if (rawTarget == target) add(sceneName to pkg)
                }
            }
        }
        return AttachedNodeUsage(refId = refId, personalRules = rules, appPackages = apps, sceneApps = sceneApps)
    }

    /** Computes which other host profiles (and how many rules/apps/scenes) break if [sourceProfileId] is deleted. */
    fun profileDeletionImpact(
        sourceProfileId: String,
        allProfilePolicies: Map<String, ProfilePolicy>,
        profileNames: Map<String, String>,
        sceneOverridesByProfile: Map<String, Map<String, Map<String, String>>> = emptyMap(),
    ): AttachedImpactSummary {
        val impacts = mutableListOf<AttachedProfileImpact>()
        for ((hostId, policy) in allProfilePolicies) {
            if (hostId == sourceProfileId) continue
            val refs = policy.attachedNodes.filter { it.sourceProfileId == sourceProfileId }
            if (refs.isEmpty()) continue
            val scenes = sceneOverridesByProfile[hostId].orEmpty()
            var rCount = 0
            var aCount = 0
            var sCount = 0
            for (ref in refs) {
                val u = usageOf(ref.id, policy, scenes)
                rCount += u.personalRules.size
                aCount += u.appPackages.size
                sCount += u.sceneApps.size
            }
            impacts += AttachedProfileImpact(
                hostProfileId = hostId,
                hostProfileName = profileNames[hostId]?.takeIf { it.isNotBlank() } ?: hostId,
                affectedRefs = refs,
                ruleCount = rCount,
                appCount = aCount,
                sceneAppCount = sCount,
            )
        }
        return AttachedImpactSummary(impacts.sortedBy { it.hostProfileName })
    }

    /**
     * Predicts which attached references in OTHER host profiles would become missing if [sourceProfileId]
     * is updated to [candidateConfig] (nodes whose parameters still match via paramHash survive cleanly).
     */
    fun sourceUpdateImpact(
        sourceProfileId: String,
        candidateConfig: WispConfig,
        allProfilePolicies: Map<String, ProfilePolicy>,
        profileNames: Map<String, String>,
        sceneOverridesByProfile: Map<String, Map<String, Map<String, String>>> = emptyMap(),
        previousConfig: WispConfig? = null,
    ): AttachedImpactSummary {
        val impacts = mutableListOf<AttachedProfileImpact>()
        val sourceMap = mapOf(sourceProfileId to candidateConfig)
        val nameMap = mapOf(sourceProfileId to (profileNames[sourceProfileId] ?: candidateConfig.name))
        for ((hostId, policy) in allProfilePolicies) {
            if (hostId == sourceProfileId) continue
            val refsFromSource = policy.attachedNodes.filter { it.sourceProfileId == sourceProfileId }
            if (refsFromSource.isEmpty()) continue
            val res = AttachedNodeResolver.resolve(hostId, refsFromSource, sourceMap, nameMap)
            if (res.missing.isEmpty()) continue
            // A missing reference already acknowledged in a prior refresh must not block every future one.
            val alreadyMissing = if (previousConfig == null) emptySet() else AttachedNodeResolver.resolve(
                hostId, res.missing.map { it.ref }, mapOf(sourceProfileId to previousConfig), nameMap,
            ).missing.mapTo(hashSetOf()) { it.ref.id }
            val brokenRefs = res.missing.map { it.ref }.filterNot { it.id in alreadyMissing }
            if (brokenRefs.isEmpty()) continue
            val scenes = sceneOverridesByProfile[hostId].orEmpty()
            var rCount = 0
            var aCount = 0
            var sCount = 0
            for (ref in brokenRefs) {
                val u = usageOf(ref.id, policy, scenes)
                rCount += u.personalRules.size
                aCount += u.appPackages.size
                sCount += u.sceneApps.size
            }
            impacts += AttachedProfileImpact(
                hostProfileId = hostId,
                hostProfileName = profileNames[hostId]?.takeIf { it.isNotBlank() } ?: hostId,
                affectedRefs = brokenRefs,
                ruleCount = rCount,
                appCount = aCount,
                sceneAppCount = sCount,
            )
        }
        return AttachedImpactSummary(impacts.sortedBy { it.hostProfileName })
    }

    /** Returns host profile names that currently attach [sourceNode] from [sourceProfileId]. */
    fun referencingHostsOfNode(
        sourceProfileId: String,
        sourceNode: Node,
        allProfilePolicies: Map<String, ProfilePolicy>,
        profileNames: Map<String, String>,
    ): List<String> {
        val hash = AttachedNodeResolver.nodeParamHash(sourceNode)
        val hosts = mutableListOf<String>()
        for ((hostId, policy) in allProfilePolicies) {
            if (hostId == sourceProfileId) continue
            val matched = policy.attachedNodes.any { ref ->
                ref.sourceProfileId == sourceProfileId &&
                    (ref.sourceNodeId == sourceNode.id || (ref.paramHash.isNotBlank() && ref.paramHash == hash))
            }
            if (matched) hosts += profileNames[hostId]?.takeIf { it.isNotBlank() } ?: hostId
        }
        return hosts.distinct().sorted()
    }
}
