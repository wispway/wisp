package com.wisp.core.policy

import com.wisp.core.model.WispConfig

/** Imported names are not necessarily labels: unnamed links fall back to server:port. */
internal class PolicyExportHints(
    config: WispConfig?,
    extraConfigs: Collection<WispConfig> = emptyList(),
    customGroups: List<CustomGroupDef> = emptyList(),
    proxyChains: List<ProxyChainDef> = emptyList(),
) {
    private val names = buildMap {
        config?.nodes?.forEach { put(PolicyTargets.node(it.id), it.name) }
        config?.groups?.forEach { put(PolicyTargets.group(it.id), it.name) }
        customGroups.forEach { put(PolicyTargets.group(it.id), it.name) }
        proxyChains.forEach { put(PolicyTargets.chain(it.id), it.name) }
    }
    private val privateValues = buildSet {
        (listOfNotNull(config) + extraConfigs).forEach { cfg ->
            cfg.nodes.forEach { node ->
                add(node.server)
                node.params.password?.let(::add)
                node.params.uuid?.let(::add)
                node.params.obfs?.password?.let(::add)
            }
            cfg.source.url?.let(::add)
        }
    }.filter(String::isNotBlank)
    private val generated = Regex("(?:NODE:n|GROUP:g)_[0-9a-f]{16}(?:_[0-9]+)?")
    private val safeBinding = Regex("(?:NODE:n|GROUP:g)_[a-zA-Z0-9_-]+")
    private val checked = mutableMapOf<String, Boolean>()

    fun displayName(value: String?): String? = value?.takeIf { text ->
        checked.getOrPut(text) {
            text.isNotBlank() && !text.contains("://") &&
                privateValues.none { text.contains(it, ignoreCase = true) }
        }
    }

    fun targetName(binding: String): String? = displayName(names[binding])

    fun target(binding: String): String {
        if (PolicyTargets.isGlobalAllowed(binding) || binding == APP_FOLLOW) return binding
        if (generated.matches(binding) || (safeBinding.matches(binding) && displayName(binding) != null)) return binding
        // Leave a non-match for manual reassignment rather than exporting an unsafe identifier.
        return if (binding.startsWith("GROUP:")) "GROUP:" else "NODE:"
    }
}
