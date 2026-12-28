package com.wisp.app.data

import com.wisp.core.model.WispJson
import com.wisp.core.policy.APP_FOLLOW
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.ChainHop
import com.wisp.core.policy.ChainHopKind
import com.wisp.core.policy.CustomGroupDef
import com.wisp.core.policy.CustomRuleSet
import com.wisp.core.policy.ProxyChainDef
import com.wisp.core.policy.ServicePolicy
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyImportApplication
import com.wisp.core.policy.PolicyScope
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.ProfilePolicy
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Serializable
data class PolicyState(
    /** Cross-profile shared personal rules & app policies (abstract targets + autonomous custom groups). */
    val global: ProfilePolicy = ProfilePolicy(),
    /** Profile-specific overrides (take precedence over [global]; may bind to profile nodes/groups). */
    val profiles: Map<String, ProfilePolicy> = emptyMap(),
    val adSettings: AdSettings = AdSettings(),
    /** Independently managed remote rule-sets (v1.0.0). */
    val customRuleSets: List<CustomRuleSet> = emptyList(),
    /** v1.10.0: user-defined autonomous cross-subscription strategy groups (`cg_*`). */
    val customGroups: List<CustomGroupDef> = emptyList(),
    /** v1.10.0: global service-level routing decisions & underlying rule overrides (`serviceId -> ServicePolicy`). */
    val servicePolicies: Map<String, ServicePolicy> = emptyMap(),
    /** Local node/group IDs are meaningful only inside the owning profile. */
    val profileServices: Map<String, Map<String, ServicePolicy>> = emptyMap(),
    /** v1.11.0: user-authored two-hop visual proxy chains (`pc_*`). */
    val proxyChains: List<ProxyChainDef> = emptyList(),
    /** v2.9.0: cross-device synced per-domain upstream DNS mappings (`domain suffix -> DNS`). */
    val dnsMappings: Map<String, String> = emptyMap(),
) {
    fun policyFor(profileId: String): ProfilePolicy = profiles[profileId] ?: ProfilePolicy()

    fun servicePoliciesFor(profileId: String): Map<String, ServicePolicy> =
        servicePolicies.filterValues { !it.isActive || PolicyTargets.isGlobalAllowed(it.target) } + profileServices[profileId].orEmpty()

    fun activeServicePolicies(profileId: String): List<ServicePolicy> =
        servicePoliciesFor(profileId).values.filter { it.isActive }.sortedBy { it.serviceId }

    /** The restore preview and the transaction must compare exactly the same candidate. */
    internal fun withImport(applied: PolicyImportApplication, profileId: String?): PolicyState {
        val profile = applied.nextProfile
        return copy(
            global = applied.nextGlobal,
            profiles = if (profile != null && profileId != null && profile != policyFor(profileId)) {
                profiles + (profileId to profile)
            } else profiles,
            adSettings = applied.nextAdSettings,
            customGroups = applied.nextCustomGroups ?: customGroups,
            servicePolicies = applied.nextServicePolicies ?: servicePolicies,
            proxyChains = applied.nextProxyChains ?: proxyChains,
        )
    }

    internal fun withService(profileId: String, policy: ServicePolicy): PolicyState {
        val key = policy.serviceId
        val local = profileServices[profileId].orEmpty()
        if (policy.isActive && !PolicyTargets.isGlobalAllowed(policy.target)) {
            require(profileId.isNotBlank())
            return copy(profileServices = profileServices + (profileId to (local + (key to policy))))
        }
        val keep = policy.isActive || policy.customAddDomains.isNotEmpty() || policy.disabledDefaultDomains.isNotEmpty() ||
            !policy.includeApps || policy.pinnedOnHome
        return copy(
            servicePolicies = if (keep) servicePolicies + (key to policy) else servicePolicies - key,
            profileServices = withoutOverride(profileId, key),
        )
    }

    internal fun resetService(profileId: String, key: String): PolicyState =
        if (key in profileServices[profileId].orEmpty()) copy(profileServices = withoutOverride(profileId, key))
        else copy(servicePolicies = servicePolicies - key)

    private fun withoutOverride(profileId: String, key: String): Map<String, Map<String, ServicePolicy>> {
        val rest = profileServices[profileId].orEmpty() - key
        return if (rest.isEmpty()) profileServices - profileId else profileServices + (profileId to rest)
    }

    internal fun withGroup(def: CustomGroupDef): PolicyState {
        val list = customGroups.toMutableList()
        val idx = list.indexOfFirst { it.id == def.id }
        if (idx >= 0) list[idx] = def else list += def.copy(order = list.size)
        return copy(customGroups = list)
    }

    internal fun withoutGroup(groupId: String): PolicyState {
        if (customGroups.none { it.id == groupId }) return this
        val targetRef = PolicyTargets.group(groupId)
        val remaining = customGroups
            .filterNot { it.id == groupId }
            .mapIndexed { idx, g ->
                g.copy(
                    order = idx, nestedGroupIds = g.nestedGroupIds.filterNot { it == groupId },
                    selectedMemberTag = g.selectedMemberTag?.takeUnless { it == groupId },
                )
            }
        // Reset service policies targeting the deleted group back to FOLLOW so no dangling target remains.
        val nextServices = servicePolicies.mapValues { (_, sp) ->
            if (sp.target == targetRef || sp.target == groupId) sp.copy(target = com.wisp.core.policy.SERVICE_FOLLOW) else sp
        }
        val nextProfileServices = profileServices.mapValues { (_, map) ->
            map.mapValues { (_, sp) ->
                if (sp.target == targetRef || sp.target == groupId) sp.copy(target = com.wisp.core.policy.SERVICE_FOLLOW) else sp
            }
        }
        // Disable proxy chains whose front or exit hop depended on the deleted custom group.
        val nextChains = proxyChains.map { chain ->
            val refsGroup = (chain.front.kind == ChainHopKind.CUSTOM_GROUP && chain.front.groupId == groupId) ||
                (chain.exit.kind == ChainHopKind.CUSTOM_GROUP && chain.exit.groupId == groupId)
            if (refsGroup) chain.copy(enabled = false) else chain
        }
        return copy(
            customGroups = remaining,
            servicePolicies = nextServices,
            profileServices = nextProfileServices,
            proxyChains = nextChains,
        )
    }

    internal fun withChain(def: ProxyChainDef): PolicyState {
        val list = proxyChains.toMutableList()
        val idx = list.indexOfFirst { it.id == def.id }
        if (idx >= 0) list[idx] = def else list += def.copy(order = list.size)
        return copy(proxyChains = list)
    }

    internal fun withoutChain(chainId: String): PolicyState {
        if (proxyChains.none { it.id == chainId }) return this
        val targetRef = PolicyTargets.chain(chainId)
        val remaining = proxyChains
            .filterNot { it.id == chainId }
            .mapIndexed { idx, c -> c.copy(order = idx) }
        val nextGroups = customGroups.map { g ->
            if (chainId !in g.chainIds && g.selectedMemberTag != chainId) g
            else g.copy(
                chainIds = g.chainIds.filterNot { it == chainId },
                selectedMemberTag = g.selectedMemberTag?.takeUnless { it == chainId },
            )
        }
        val nextServices = servicePolicies.mapValues { (_, sp) ->
            if (sp.target == targetRef || sp.target == chainId) sp.copy(target = com.wisp.core.policy.SERVICE_FOLLOW) else sp
        }
        return copy(proxyChains = remaining, customGroups = nextGroups, servicePolicies = nextServices)
    }

    fun customRuleSetsFor(profileId: String): List<CustomRuleSet> =
        customRuleSets.filter { it.profileId == null || it.profileId == profileId }

    /** Preview, candidate compilation and post-commit persistence must see the same bindings. */
    fun remapNodeIds(profileId: String, remap: Map<String, String>): PolicyState {
        if (remap.isEmpty()) return this
        fun target(value: String): String = if (value.startsWith("NODE:")) {
            remap[value.removePrefix("NODE:")]?.let(PolicyTargets::node) ?: value
        } else remap[value] ?: value
        val updated = profiles[profileId]?.let { policy ->
            policy.copy(
                personalRules = policy.personalRules.map { it.copy(target = target(it.target)) },
                appPolicies = policy.appPolicies.mapValues { target(it.value) },
            )
        }
        return copy(
            profiles = if (updated == null) profiles else profiles + (profileId to updated),
            profileServices = profileServices.mapValues { (id, services) ->
                if (id != profileId) services else services.mapValues { (_, sp) -> sp.copy(target = target(sp.target)) }
            },
            customGroups = customGroups.map { group ->
                val ref = group.selectedNode
                if (ref?.sourceProfileId != profileId) group else group.copy(
                    selectedNode = ref.copy(sourceNodeId = remap[ref.sourceNodeId] ?: ref.sourceNodeId),
                )
            },
            proxyChains = proxyChains.map { chain ->
                fun remapHop(hop: ChainHop): ChainHop {
                    val ref = hop.node
                    return if (hop.kind == ChainHopKind.NODE && ref?.sourceProfileId == profileId) {
                        hop.copy(node = ref.copy(sourceNodeId = remap[ref.sourceNodeId] ?: ref.sourceNodeId))
                    } else hop
                }
                chain.copy(front = remapHop(chain.front), exit = remapHop(chain.exit))
            },
            customRuleSets = customRuleSets.map {
                if (it.profileId == profileId) it.copy(target = target(it.target)) else it
            },
        )
    }

    /** Effective app target for [packageName] under [profileId], plus which tier supplied it. */
    fun effectiveAppPolicy(profileId: String, packageName: String): Pair<String?, PolicyScope?> {
        val prof = profiles[profileId]?.appPolicies
        if (prof != null && packageName in prof) {
            val raw = prof[packageName]?.trim().orEmpty()
            return if (raw.isEmpty() || raw == APP_FOLLOW) null to PolicyScope.PROFILE
            else raw to PolicyScope.PROFILE
        }
        val glob = global.appPolicies[packageName]?.trim().orEmpty()
        if (glob.isNotEmpty() && glob != APP_FOLLOW && PolicyTargets.isGlobalAllowed(glob)) {
            return glob to PolicyScope.GLOBAL
        }
        return null to null
    }

    /** An explicit profile FOLLOW is an editable exception, not a route to install in the kernel. */
    fun managedAppPolicies(profileId: String): Map<String, String> =
        global.appPolicies.filterValues { PolicyTargets.isGlobalAllowed(it) } + policyFor(profileId).appPolicies

    /** Merged app-policy map effective for [profileId] (used for list display & verification). */
    fun effectiveAppPolicies(profileId: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for ((pkg, tgt) in global.appPolicies) {
            if (tgt.isNotBlank() && tgt != APP_FOLLOW && PolicyTargets.isGlobalAllowed(tgt)) {
                out[pkg] = tgt
            }
        }
        for ((pkg, tgt) in policyFor(profileId).appPolicies) {
            if (tgt.isBlank() || tgt == APP_FOLLOW) out.remove(pkg) else out[pkg] = tgt
        }
        return out
    }
}

/**
 * Local policy overrides stored separately from imported profiles and the IR (CONTRACT §10 B, v0.8.0):
 * - [PolicyState.global] shares abstract personal rules and app exceptions across all profiles.
 * - [PolicyState.profiles] holds profile-specific overrides and node/group bindings.
 * - [PolicyState.adSettings] is shared globally.
 */
class PolicyStore(filesDir: File, private val onLocalEdit: () -> Unit = {}) {
    private val dir = File(filesDir, "policy")
    private val file = File(dir, "policy.json")
    private val mutex = Mutex()
    private val _state = MutableStateFlow(PolicyState())
    val state: StateFlow<PolicyState> = _state.asStateFlow()

    fun current(): PolicyState = _state.value

    fun globalPolicy(): ProfilePolicy = _state.value.global

    fun policyFor(profileId: String): ProfilePolicy = _state.value.profiles[profileId] ?: ProfilePolicy()

    fun adSettings(): AdSettings = _state.value.adSettings

    fun customRuleSets(): List<CustomRuleSet> = _state.value.customRuleSets

    fun customGroups(): List<CustomGroupDef> = _state.value.customGroups

    fun proxyChains(): List<ProxyChainDef> = _state.value.proxyChains

    fun servicePolicies(): Map<String, ServicePolicy> = _state.value.servicePolicies

    suspend fun upsertCustomGroup(def: CustomGroupDef): Boolean = mutate { it.withGroup(def) }

    suspend fun deleteCustomGroup(groupId: String): Boolean = mutate { it.withoutGroup(groupId) }

    suspend fun upsertProxyChain(def: ProxyChainDef): Boolean = mutate { it.withChain(def) }

    suspend fun deleteProxyChain(chainId: String): Boolean = mutate { it.withoutChain(chainId) }

    suspend fun reorderCustomGroups(orderedIds: List<String>): Boolean = mutate { st ->
        val byId = st.customGroups.associateBy { it.id }
        val reordered = orderedIds.mapNotNull { byId[it] } + st.customGroups.filter { it.id !in orderedIds }
        st.copy(customGroups = reordered.mapIndexed { i, g -> g.copy(order = i) })
    }

    suspend fun upsertServicePolicy(policy: ServicePolicy, profileId: String = ""): Boolean = mutate {
        if (profileId.isBlank() && policy.isActive && !PolicyTargets.isGlobalAllowed(policy.target)) null
        else it.withService(profileId, policy)
    }

    suspend fun resetServicePolicy(serviceId: String, profileId: String = ""): Boolean =
        mutate { it.resetService(profileId, serviceId) }

    suspend fun scopeLegacyServices(profileId: String) {
        if (current().servicePolicies.values.none { it.isActive && !PolicyTargets.isGlobalAllowed(it.target) }) return
        mutate { st ->
            val local = st.servicePolicies.filterValues { it.isActive && !PolicyTargets.isGlobalAllowed(it.target) }
            st.copy(
                servicePolicies = st.servicePolicies - local.keys,
                profileServices = st.profileServices + (profileId to (local + st.profileServices[profileId].orEmpty())),
            )
        }
    }

    suspend fun initialize() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val loaded = runCatching {
                if (file.isFile) WispJson.json.decodeFromString(PolicyState.serializer(), file.readText()) else PolicyState()
            }.getOrElse { PolicyState() }
            _state.value = loaded
        }
    }

    private suspend fun mutate(local: Boolean = true, transform: (PolicyState) -> PolicyState?): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val next = transform(_state.value) ?: return@withLock false
            val ok = runCatching {
                writeTextAtomic(file, WispJson.json.encodeToString(PolicyState.serializer(), next))
            }.isSuccess
            if (ok && next != _state.value) {
                _state.value = next
                if (local) onLocalEdit()
            }
            ok
        }
    }

    /** Compare-and-swap full state update so stale commits or rollbacks never clobber newer edits. */
    internal suspend fun replaceState(expected: PolicyState, replacement: PolicyState, local: Boolean = true): Boolean =
        mutate(local) { st -> if (st == expected) replacement else null }

    suspend fun setPersonalRules(profileId: String, rules: List<PersonalRule>): Boolean =
        mutate { st ->
            val current = st.profiles[profileId] ?: ProfilePolicy()
            st.copy(profiles = st.profiles + (profileId to current.copy(personalRules = rules)))
        }

    suspend fun upsertPersonalRule(profileId: String, rule: PersonalRule, first: Boolean = false): Boolean =
        mutate { st ->
            val current = st.profiles[profileId] ?: ProfilePolicy()
            val list = current.personalRules.toMutableList()
            val idx = list.indexOfFirst { it.id == rule.id }
            if (idx >= 0) list[idx] = rule else if (first) list.add(0, rule) else list += rule
            st.copy(profiles = st.profiles + (profileId to current.copy(personalRules = list)))
        }

    suspend fun deletePersonalRule(profileId: String, ruleId: String): Boolean =
        mutate { st ->
            val current = st.profiles[profileId] ?: return@mutate st
            st.copy(
                profiles = st.profiles + (profileId to current.copy(
                    personalRules = current.personalRules.filterNot { it.id == ruleId },
                )),
            )
        }

    suspend fun movePersonalRule(profileId: String, ruleId: String, delta: Int): Boolean =
        mutate { st ->
            val current = st.profiles[profileId] ?: return@mutate st
            val list = current.personalRules.toMutableList()
            val idx = list.indexOfFirst { it.id == ruleId }
            if (idx < 0) return@mutate st
            val to = idx + delta
            if (to !in list.indices) return@mutate st
            val item = list.removeAt(idx)
            list.add(to, item)
            st.copy(profiles = st.profiles + (profileId to current.copy(personalRules = list)))
        }

    /** A stale kernel commit or rollback must never overwrite edits made while it was in flight. */
    internal suspend fun replaceAppPolicies(
        profileId: String,
        expected: Map<String, String>,
        replacement: Map<String, String>,
    ): Boolean = mutate { st ->
        val current = st.profiles[profileId] ?: ProfilePolicy()
        if (current.appPolicies != expected) return@mutate null
        st.copy(profiles = st.profiles + (profileId to current.copy(appPolicies = replacement)))
    }

    suspend fun setAppPolicy(profileId: String, packageName: String, target: String?): Boolean =
        mutate { st ->
            val current = st.profiles[profileId] ?: ProfilePolicy()
            val map = current.appPolicies.toMutableMap()
            if (target.isNullOrBlank() || target == APP_FOLLOW) map.remove(packageName) else map[packageName] = target
            st.copy(profiles = st.profiles + (profileId to current.copy(appPolicies = map)))
        }

    suspend fun resetAppPolicies(profileId: String): Boolean =
        mutate { st ->
            val current = st.profiles[profileId] ?: return@mutate st
            st.copy(profiles = st.profiles + (profileId to current.copy(appPolicies = emptyMap())))
        }

    suspend fun setAdEnabled(enabled: Boolean): Boolean =
        mutate { st -> st.copy(adSettings = st.adSettings.copy(enabled = enabled)) }

    suspend fun setAdLists(allowDomains: List<String>, blockDomains: List<String>): Boolean =
        mutate { st ->
            st.copy(
                adSettings = st.adSettings.copy(
                    allowDomains = allowDomains.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct(),
                    blockDomains = blockDomains.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct(),
                ),
            )
        }

    suspend fun migrateNodeIds(profileId: String, remap: Map<String, String>): Boolean =
        if (remap.isEmpty()) true else mutate { it.remapNodeIds(profileId, remap) }

    fun attachedNodesFor(profileId: String): List<com.wisp.core.policy.AttachedNodeRef> =
        policyFor(profileId).attachedNodes

    suspend fun setAttachedNodes(
        profileId: String,
        refs: List<com.wisp.core.policy.AttachedNodeRef>,
    ): Boolean = mutate { st ->
        val current = st.profiles[profileId] ?: ProfilePolicy()
        if (current.attachedNodes == refs) st
        else st.copy(profiles = st.profiles + (profileId to current.copy(attachedNodes = refs)))
    }

    /** Persists silently updated sourceNodeId / cached display names after a source profile renames a node. */
    suspend fun syncUpdatedAttachedRefs(
        hostProfileId: String,
        updated: Map<String, com.wisp.core.policy.AttachedNodeRef>,
    ): Boolean {
        if (updated.isEmpty()) return true
        return mutate { st ->
            val current = st.profiles[hostProfileId] ?: return@mutate st
            var changed = false
            val next = current.attachedNodes.map { ref ->
                val repl = updated[ref.id]
                if (repl != null && repl != ref) {
                    changed = true
                    repl
                } else ref
            }
            if (!changed) st
            else st.copy(profiles = st.profiles + (hostProfileId to current.copy(attachedNodes = next)))
        }
    }

    suspend fun clearProfile(profileId: String): Boolean =
        mutate { st ->
            val nextSets = st.customRuleSets.filterNot { it.profileId == profileId }
            val nextGroups = st.customGroups.map { g ->
                val nextManual = g.manualMembers.filterNot { it.sourceProfileId == profileId }
                val nextSources = g.filter.sourceProfileIds.filterNot { it == profileId }
                val lastSourceRemoved = g.filter.sourceProfileIds.isNotEmpty() && nextSources.isEmpty()
                g.copy(
                    manualMembers = nextManual, filter = g.filter.copy(sourceProfileIds = nextSources),
                    dynamicEnabled = g.dynamicEnabled && !lastSourceRemoved,
                    selectedNode = g.selectedNode?.takeUnless { it.sourceProfileId == profileId },
                )
            }
            st.copy(profiles = st.profiles - profileId, customRuleSets = nextSets, customGroups = nextGroups,
                profileServices = st.profileServices - profileId)
        }
}
