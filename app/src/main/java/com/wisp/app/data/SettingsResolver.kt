package com.wisp.app.data

import android.os.Build
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.PerAppMode
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.WispConfig

data class MissingNodeNotice(
    val profileId: String,
    val groupId: String,
    val groupName: String,
    val lostNodeName: String,
    val fallbackLabel: String,
)

data class SelectionResult(
    val selections: Map<String, String>,
    val warnings: List<String>,
    val changed: Boolean,
    val remappedNodeIds: Map<String, String> = emptyMap(),
    val missingNodeNotice: MissingNodeNotice? = null,
)

typealias FallbackPicker = (
    lostNode: Node?, candidates: List<String>, config: WispConfig, remappedNodeIds: Map<String, String>,
) -> String?

object SettingsResolver {
    /**
     * Maps removed node IDs in [previousConfig] to their unique parameter-identical successor in
     * [nextConfig] (matched strictly by [nodeParamHash]). Ambiguous duplicates are never guessed.
     */
    fun reconcileNodeIdMap(previousConfig: WispConfig?, nextConfig: WispConfig): Map<String, String> {
        if (previousConfig == null || previousConfig.id != nextConfig.id || previousConfig.nodes.isEmpty() || nextConfig.nodes.isEmpty()) return emptyMap()
        val nextIds = nextConfig.nodes.mapTo(HashSet()) { it.id }
        if (previousConfig.nodes.all { it.id in nextIds }) return emptyMap()
        val previousIds = previousConfig.nodes.mapTo(HashSet()) { it.id }
        val previousByHash = previousConfig.nodes.groupBy { nodeParamHash(it) }
        val nextByHash = nextConfig.nodes.groupBy { nodeParamHash(it) }
        val remap = LinkedHashMap<String, String>()
        for ((hash, oldNodes) in previousByHash) {
            val oldNode = oldNodes.singleOrNull() ?: continue
            if (oldNode.id in nextIds) continue
            val successor = nextByHash[hash]?.singleOrNull() ?: continue
            if (successor.id !in previousIds) remap[oldNode.id] = successor.id
        }
        return remap
    }

    /** Only exclude the confirmed app. ALL may retain dormant lists from a previous mode. */
    internal fun excludingApp(settings: AppSettings, pkg: String, eligible: (String) -> Boolean): AppSettings? {
        if (pkg.isBlank() || !eligible(pkg)) return null
        return when (settings.perAppMode) {
            PerAppMode.ALL -> settings.copy(perAppMode = PerAppMode.DISALLOW, disallowPackages = setOf(pkg))
            PerAppMode.DISALLOW -> settings.copy(disallowPackages = settings.disallowPackages + pkg)
            PerAppMode.ALLOW -> {
                val left = settings.allowPackages - pkg
                if (pkg !in settings.allowPackages || left.none(eligible)) null else settings.copy(allowPackages = left)
            }
        }
    }

    fun effectiveSettings(
        config: WispConfig,
        settings: AppSettings,
        packageFilter: ((String) -> Boolean)? = null,
        selfPackage: String? = null,
        dnsMappings: Map<String, String> = emptyMap(),
    ): EffectiveSettings {
        val allow = settings.allowPackages
            .filter { it.isNotBlank() && it != selfPackage && (packageFilter == null || packageFilter(it)) }
            .toList()
        val disallow = settings.disallowPackages
            .filter { it.isNotBlank() && it != selfPackage && (packageFilter == null || packageFilter(it)) }
            .toList()
        return EffectiveSettings(
            appRoutingSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q,
            fakeIp = settings.fakeIpOverride ?: config.dns.fakeIp,
            directDns = settings.dnsDirect ?: config.dns.directDns,
            remoteDoh = settings.dnsRemote ?: config.dns.remoteDoh,
            perAppMode = settings.perAppMode,
            allowPackages = if (settings.perAppMode == PerAppMode.ALLOW) allow else emptyList(),
            disallowPackages = if (settings.perAppMode == PerAppMode.DISALLOW) disallow else emptyList(),
            logLevel = settings.logLevel,
            probeSecret = settings.probeSecret.ifBlank { "wisp-local-probe" },
            allowLan = settings.allowLan,
            mixedPort = settings.mixedPort,
            customHosts = settings.customHosts,
            dnsMappings = dnsMappings,
            tunStack = settings.tunStack,
            tunMtu = settings.tunMtu,
            ipv6Enabled = settings.ipv6Enabled,
            fakeIpV6 = settings.fakeIpV6,
        )
    }

    /**
     * Keep valid manual selections; if a node was renamed or re-ID'd with identical parameters,
     * seamlessly migrate to the unique successor; if truly gone, optionally choose a quality/region
     * fallback and report an actionable notice.
     */
    fun cleanSelections(
        config: WispConfig,
        saved: Map<String, String>,
        previousConfig: WispConfig? = null,
        preferredFallback: FallbackPicker? = null,
    ): SelectionResult {
        val nodeRemap = reconcileNodeIdMap(previousConfig, config)
        val previousDefault = previousConfig?.takeIf { it.id == config.id && it.defaultProxy == config.defaultProxy }
            ?.groups?.firstOrNull { it.id == config.defaultProxy && it.type == GroupType.SELECT }?.members?.firstOrNull()
        if (saved.isEmpty() && previousDefault == null) return SelectionResult(emptyMap(), emptyList(), false, nodeRemap, null)
        val cleaned = LinkedHashMap<String, String>()
        val warnings = mutableListOf<String>()
        var missingNotice: MissingNodeNotice? = null
        val prevNodesById = previousConfig?.nodes?.associateBy { it.id }.orEmpty()
        val nextNodesById = config.nodes.associateBy { it.id }
        val nextGroupsById = config.groups.associateBy { it.id }

        for (group in config.groups) {
            // Leave the implicit default unpinned unless the chosen fallback differs from the new first member.
            val chosen = saved[group.id] ?: previousDefault?.takeIf {
                group.id == config.defaultProxy && group.type == GroupType.SELECT && it in prevNodesById &&
                    it !in group.members && nodeRemap[it] !in group.members
            } ?: continue
            if (group.type != GroupType.SELECT) {
                warnings += "策略组「${group.name}」不是手选组，已忽略其手选记录"
                continue
            }
            if (chosen in group.members) {
                cleaned[group.id] = chosen
                continue
            }
            val remapped = nodeRemap[chosen]
            if (remapped != null && remapped in group.members) {
                cleaned[group.id] = remapped
                continue
            }
            val lostNode = prevNodesById[chosen]
            val lostName = lostNode?.name ?: chosen
            val smartFallback = preferredFallback?.invoke(lostNode, group.members, config, nodeRemap)
                ?.takeIf { it in group.members }
            val fallbackId = smartFallback ?: group.members.firstOrNull()
            if (smartFallback != null && smartFallback != group.members.firstOrNull()) {
                cleaned[group.id] = smartFallback
            }
            val fallbackLabel = fallbackId?.let { id ->
                nextNodesById[id]?.name ?: nextGroupsById[id]?.name ?: if (id == com.wisp.core.model.Targets.DIRECT) "直连" else id
            } ?: "默认节点"
            warnings += "策略组「${group.name}」的原成员「$lostName」已失效，已回退为「$fallbackLabel」"
            if (missingNotice == null || group.id == config.defaultProxy) {
                missingNotice = MissingNodeNotice(
                    profileId = config.id,
                    groupId = group.id,
                    groupName = group.name,
                    lostNodeName = lostName,
                    fallbackLabel = fallbackLabel,
                )
            }
        }
        if (saved.keys.any { id -> config.groups.none { it.id == id } }) {
            warnings += "部分策略组已移除，对应手选记录已清理"
        }
        return SelectionResult(cleaned, warnings, cleaned != saved, nodeRemap, missingNotice)
    }
}
