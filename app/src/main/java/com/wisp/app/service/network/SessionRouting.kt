package com.wisp.app.service.network

import com.wisp.app.data.CachedResource
import com.wisp.app.data.NetworkSceneResolver
import com.wisp.app.data.NetworkSceneState
import com.wisp.app.data.ProfileRepository
import com.wisp.app.data.ResolvedScenePlan
import com.wisp.app.data.RuntimeSlot
import com.wisp.app.data.SettingsResolver
import com.wisp.app.service.RunState
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.CustomRuleSet
import com.wisp.core.policy.ProfilePolicy
import com.wisp.core.policy.TemporaryException

/** A candidate becomes visible only after the corresponding kernel transaction succeeds. */
internal data class SessionRouting(
    val baseSelections: Map<String, String>,
    val plan: ResolvedScenePlan,
    val networkKey: String?,
    private val manualMode: ProxyMode? = null,
    private val manualScheme: String? = null,
    private val manualSelections: Map<String, String> = emptyMap(),
) {
    val mode = manualMode ?: plan.effectiveMode
    val scheme = manualScheme ?: plan.effectiveScheme
    val selections = baseSelections + plan.selectionPath + manualSelections
    val overridden = manualMode != null || manualScheme != null || manualSelections.isNotEmpty()

    fun pins(group: String) = group in plan.selectionPath || group in manualSelections

    fun select(group: String, member: String, manual: Boolean): SessionRouting =
        if (manual && plan.hasScene) copy(manualSelections = manualSelections + (group to member))
        else copy(baseSelections = baseSelections + (group to member))

    fun withMode(value: ProxyMode) = if (plan.hasScene) copy(manualMode = value)
        else copy(plan = plan.copy(effectiveMode = value))

    fun withScheme(value: String) = if (plan.hasScene) copy(manualScheme = value)
        else copy(plan = plan.copy(effectiveScheme = value))

    fun effectiveSettingsFor(base: EffectiveSettings): EffectiveSettings =
        plan.allowLan?.let { base.copy(allowLan = it) } ?: base

    fun needsReload(next: SessionRouting, config: WispConfig): Boolean {
        if (mode != next.mode) return true
        if (plan.allowLan != next.plan.allowLan) return true
        if (mode == ProxyMode.RULE && (scheme != next.scheme || plan.appOverrides != next.plan.appOverrides)) return true
        if (selections == next.selections) return false
        return config.groups.any { group ->
            val first = group.members.firstOrNull()
            (selections[group.id] ?: first) != (next.selections[group.id] ?: first)
        }
    }

    suspend fun compile(
        repository: ProfileRepository, config: WispConfig, manifest: List<CachedResource>,
        settings: EffectiveSettings, slot: RuntimeSlot = RuntimeSlot.FIRST,
        appliedScheme: String? = scheme, policy: ProfilePolicy? = null,
        temporaryRules: List<TemporaryException>? = null, adSettings: AdSettings? = null,
        globalPolicy: ProfilePolicy? = null, customRuleSets: List<CustomRuleSet>? = null,
    ) = repository.compileRuntime(
        config, manifest, mode, effectiveSettingsFor(settings), selections, slot, scheme = appliedScheme ?: scheme,
        policy = policy, temporaryRules = temporaryRules, adSettings = adSettings,
        globalPolicy = globalPolicy, customRuleSets = customRuleSets,
        sceneAppOverrides = plan.appOverrides, sceneName = plan.sceneName,
    )

    companion object {
        fun resolve(
            scenes: NetworkSceneState, network: NetworkSnapshot?, config: WispConfig, savedScheme: String,
            baseMode: ProxyMode, baseSelections: Map<String, String>, previous: SessionRouting? = null,
            previousConfig: WispConfig? = null,
        ): SessionRouting {
            val plan = NetworkSceneResolver.resolve(scenes, network, config, savedScheme, baseMode)
            val next = SessionRouting(baseSelections, plan, network?.changeKey)
            if (previous == null || !previous.overridden || !plan.hasScene || previous.plan.sceneId != plan.sceneId ||
                previous.networkKey != next.networkKey || (previousConfig != null && previousConfig.id != config.id)
            ) return next
            return next.copy(
                manualMode = previous.manualMode,
                manualScheme = previous.manualScheme,
                manualSelections = if (previousConfig == null) previous.manualSelections
                    else SettingsResolver.cleanSelections(config, previous.manualSelections, previousConfig).selections,
            )
        }
    }
}

internal fun RunState.withRouting(route: SessionRouting, base: EffectiveSettings? = null) = copy(
    appliedEffective = base?.let(route::effectiveSettingsFor) ?: appliedEffective,
    activeSceneLanOverride = route.plan.allowLan,
    activeMode = route.mode,
    activeScheme = route.scheme,
    activeSceneId = route.plan.sceneId,
    activeSceneName = route.plan.sceneName,
    activeSceneOverridden = route.overridden,
    activeSceneNotice = route.plan.fallbackNotice,
)
