package com.wisp.core.policy

import com.wisp.core.model.Node
import com.wisp.core.model.WispConfig
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.MessageDigest

/**
 * Pure JVM cross-profile node reference (v1.6.0).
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
