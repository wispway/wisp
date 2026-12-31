package com.wisp.app.ui

import com.wisp.app.corebridge.CoreGroup
import com.wisp.app.data.SpeedState
import com.wisp.app.corebridge.CoreGroupItem
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig

fun kernelTargetName(config: WispConfig, id: String?, en: Boolean = AppLang.isEnglish): String {
    if (id.isNullOrBlank()) return if (en) "Unknown" else "未知"
    if (id == "direct" || id == Targets.DIRECT) return if (en) "Direct" else "直连"
    if (id == "reject" || id == Targets.REJECT) return if (en) "Reject" else "拒绝"
    config.groups.firstOrNull { it.id == id }?.let { return it.name }
    config.nodes.firstOrNull { it.id == id }?.let { return it.name }
    return id
}

fun resolveActualNodeId(config: WispConfig, groups: List<CoreGroup>): String? =
    resolveFromGroup(config, groups, config.defaultProxy)

fun delayForNode(
    tag: String?,
    outbounds: List<CoreGroupItem>,
    groups: List<CoreGroup>,
    manual: SpeedState? = null,
): Int? {
    when (manual) {
        is SpeedState.Success -> return manual.delayMs
        SpeedState.Testing, SpeedState.Failed -> return null
        else -> Unit
    }
    if (tag.isNullOrBlank()) return null
    outbounds.firstOrNull { it.tag == tag }?.let { if (it.urlTestDelay > 0) return it.urlTestDelay }
    for (g in groups) {
        g.items.firstOrNull { it.tag == tag }?.let { if (it.urlTestDelay > 0) return it.urlTestDelay }
    }
    return null
}

fun resolveFromGroup(config: WispConfig, groups: List<CoreGroup>, startId: String): String? {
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
