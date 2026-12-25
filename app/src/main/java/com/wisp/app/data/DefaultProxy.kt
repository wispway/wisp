package com.wisp.app.data

import com.wisp.app.corebridge.CoreGroup
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.WispConfig

/** One selectable entry in the home "default proxy" sheet. */
data class DefaultChoice(
    val id: String,
    val name: String,
    val isAuto: Boolean,
)

/**
 * Presentation model for the default proxy row and its quick sheet (PRD §3.3 A).
 * Restates only what the compiler and kernel will actually do:
 * the effective member is the saved manual selection when it is still a valid member,
 * otherwise the first member of the group (CONTRACT §4.1).
 * A default group that references nested select groups is "complex" and is edited on the proxy page.
 */
data class DefaultProxyView(
    val groupId: String,
    val groupName: String,
    val complex: Boolean,
    val choices: List<DefaultChoice>,
    val selectedId: String?,
    val isAuto: Boolean,
    /** Node the default proxy resolves to: manual member, or the kernel's automatic pick. */
    val selectedNodeId: String?,
    /** Manual member's display name, or "自动 · 节点" / "自动优选" when automatic. */
    val label: String,
    /** Non-null when this is a single direct node: open its details when there are no other favorites. */
    val singleNodeId: String?,
) {
    val canQuickPick: Boolean get() = !complex && choices.size > 1
}

object DefaultProxyResolver {
    fun view(config: WispConfig, groups: List<CoreGroup> = emptyList(), saved: Map<String, String> = emptyMap()): DefaultProxyView {
        val group = config.groups.firstOrNull { it.id == config.defaultProxy }
            ?: return DefaultProxyView(
                groupId = config.defaultProxy, groupName = "", complex = true, choices = emptyList(),
                selectedId = null, isAuto = false, selectedNodeId = null, label = "未知", singleNodeId = null,
            )
        val nodes = config.nodes.associateBy { it.id }
        val autoGroups = group.members.mapNotNull { id ->
            config.groups.firstOrNull { it.id == id && it.type == GroupType.URL_TEST }
        }
        val autoIds = autoGroups.map { it.id }.toSet()
        val nodeMembers = group.members.filter { it in nodes }
        val complex = group.members.any { it !in nodes && it !in autoIds } || nodeMembers.isEmpty()
        if (complex) {
            return DefaultProxyView(
                groupId = group.id, groupName = group.name, complex = true, choices = emptyList(),
                selectedId = null, isAuto = false, selectedNodeId = null, label = group.name, singleNodeId = null,
            )
        }
        val choices = buildList {
            autoGroups.forEach { add(DefaultChoice(it.id, "自动优选", true)) }
            nodeMembers.forEach { add(DefaultChoice(it, nodes.getValue(it).name, false)) }
        }
        val validSaved = saved[group.id]?.takeIf { it in group.members }
        // Kernel-reported selection reflects runtime failover/auto switches as well as manual picks.
        val kernelSelected = groups.firstOrNull { it.tag == group.id }?.selected?.takeIf { it in group.members }
        val effectiveId = kernelSelected ?: validSaved ?: group.members.firstOrNull()
        val isAuto = effectiveId != null && effectiveId in autoIds
        val manualNodeId = effectiveId?.takeIf { it in nodes }
        val resolvedNodeId = when {
            isAuto -> resolveFromGroup(config, groups, effectiveId!!)?.takeIf { it in nodes }
            else -> manualNodeId
        }
        val nodeName = resolvedNodeId?.let { nodes[it]?.name }
        val label = when {
            isAuto -> if (nodeName != null) "自动 · $nodeName" else "自动优选"
            else -> nodeName ?: group.name
        }
        val singleNodeId = if (!complex && autoIds.isEmpty() && nodeMembers.size == 1) nodeMembers[0] else null
        return DefaultProxyView(
            groupId = group.id,
            groupName = group.name,
            complex = complex,
            choices = choices,
            selectedId = effectiveId,
            isAuto = isAuto,
            selectedNodeId = resolvedNodeId,
            label = label,
            singleNodeId = singleNodeId,
        )
    }

    /** Resolves any node/group ID down to a concrete node using kernel reported selection then saved. */
    fun resolveNodeDown(
        config: WispConfig,
        kernelGroups: List<CoreGroup>,
        saved: Map<String, String>,
        startId: String?,
    ): String? {
        var current: String? = startId ?: return null
        val seen = mutableSetOf<String>()
        var depth = 0
        while (current != null && depth < 16) {
            if (!seen.add(current)) return null
            if (config.nodes.any { it.id == current }) return current
            val group = config.groups.firstOrNull { it.id == current } ?: return null
            val kg = kernelGroups.firstOrNull { it.tag == group.id }
            // An automatic group has no meaningful saved or first choice before its live selection arrives.
            val selected = kg?.selected?.takeIf { it in group.members }
            if (group.type == GroupType.URL_TEST && selected == null) return null
            current = selected ?: saved[group.id]?.takeIf { it in group.members } ?: group.members.firstOrNull()
            depth++
        }
        return null
    }

    /** Follows a group's selected members down to the node id the kernel reports. */
    private fun resolveFromGroup(config: WispConfig, groups: List<CoreGroup>, startId: String): String? {
        var current: String? = startId
        val seen = mutableSetOf<String>()
        var depth = 0
        while (current != null && depth < 12) {
            if (!seen.add(current)) return null
            val group = config.groups.firstOrNull { it.id == current }
            if (group == null) return current
            val kernelGroup = groups.firstOrNull { it.tag == group.id }
            current = kernelGroup?.selected?.takeIf { it.isNotBlank() } ?: return null
            depth++
        }
        return null
    }
}
