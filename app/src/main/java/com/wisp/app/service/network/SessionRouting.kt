package com.wisp.app.service.network

import com.wisp.app.data.AppSettings
import com.wisp.app.data.CachedResource
import com.wisp.app.data.DefaultProxyResolver
import com.wisp.app.data.DefaultProxyView
import com.wisp.app.data.FallbackPicker
import com.wisp.app.data.GroupStrategy
import com.wisp.app.data.MissingNodeNotice
import com.wisp.app.data.NetworkSceneResolver
import com.wisp.app.data.NetworkSceneState
import com.wisp.app.data.NodePref
import com.wisp.app.data.ProfileRepository
import com.wisp.app.data.remapNodeIds
import com.wisp.app.data.remapPrefs
import com.wisp.app.data.withNodePrefs
import com.wisp.app.data.ResolvedScenePlan
import com.wisp.app.data.RuntimeSlot
import com.wisp.app.data.SelectionResult
import com.wisp.app.data.SettingsResolver
import com.wisp.app.service.RunState
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.CustomRuleSet
import com.wisp.core.policy.ProfilePolicy
import com.wisp.core.policy.Scheme
import com.wisp.core.policy.TemporaryException

/**
 * Exact, single-source-of-truth prediction of what the next VPN connection will actually run (v1.5.0).
 * Incorporates pending subscription updates, reconciled node selections, and the currently matched network scene.
 */
data class NextLaunchPreview(
    val profileId: String,
    val profileName: String,
    val config: WispConfig,
    val mode: ProxyMode,
    val scheme: String,
    val sceneId: String?,
    val sceneName: String?,
    val sceneAppOverrides: Map<String, String>,
    val sceneLanOverride: Boolean?,
    val selections: Map<String, String>,
    val effectiveSettings: EffectiveSettings,
    val proxyView: DefaultProxyView,
    val resolvedNodeId: String?,
    val resolvedNodeName: String?,
    val usesPendingUpdate: Boolean,
    val remappedNodeIds: Map<String, String> = emptyMap(),
    val missingNodeNotice: MissingNodeNotice? = null,
    val fallbackNotice: String? = null,
    val attachedNodes: com.wisp.core.policy.AttachedNodeResolution = com.wisp.core.policy.AttachedNodeResolution(),
) {
    /** Compact 1-line hero subtitle under "滑动连接", truthful to what sliding will launch. */
    val heroSubtitle: String
        get() = buildString {
            append(if (!sceneName.isNullOrBlank()) sceneName else profileName)
            append("  ")
            append(
                when {
                    mode == ProxyMode.DIRECT -> "直连模式"
                    else -> resolvedNodeName ?: proxyView.label
                },
            )
            if (usesPendingUpdate) append("  含待更新")
        }

    /** Short context label for Rule Query & Site Diagnosis when predicting offline. */
    val contextLabel: String
        get() = buildString {
            append("下次连接")
            val tags = buildList {
                if (!sceneName.isNullOrBlank()) add(sceneName)
                if (usesPendingUpdate) add("待更新订阅")
            }
            if (tags.isNotEmpty()) append("  ${tags.joinToString("  ")}")
        }
}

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

    // A fresh pick (even picking the same node again) invalidates probes of the old route.
    // Keep the token out of data-class equality used by scene reconciliation.
    val selectionToken = Any()

    fun pins(group: String) = group in plan.selectionPath || group in manualSelections

    fun allowsAutoFailover(group: String, strategy: GroupStrategy?, enabled: Boolean): Boolean =
        enabled && mode != ProxyMode.DIRECT && !pins(group) &&
            (strategy == null || strategy.mode == GroupStrategy.MODE_INHERIT)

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
        remappedNodeIds: Map<String, String> = emptyMap(),
        candidateState: com.wisp.app.data.PolicyState? = null,
    ) = repository.compileRuntime(
        config, manifest, mode, effectiveSettingsFor(settings), selections, slot, scheme = appliedScheme ?: scheme,
        policy = policy, temporaryRules = temporaryRules, adSettings = adSettings,
        globalPolicy = globalPolicy, customRuleSets = customRuleSets,
        sceneAppOverrides = plan.appOverrides, sceneName = plan.sceneName, remappedNodeIds = remappedNodeIds,
        candidateState = candidateState,
    )

    companion object {
        fun launchBaseMode(settings: AppSettings): ProxyMode {
            val raw = if (settings.mode == AppSettings.MODE_DIRECT) settings.lastProxyMode else settings.mode
            return when (raw) {
                AppSettings.MODE_GLOBAL -> ProxyMode.GLOBAL
                AppSettings.MODE_DIRECT -> ProxyMode.DIRECT
                else -> ProxyMode.RULE
            }
        }

        fun resolve(
            scenes: NetworkSceneState, network: NetworkSnapshot?, config: WispConfig, savedScheme: String,
            baseMode: ProxyMode, baseSelections: Map<String, String>, previous: SessionRouting? = null,
            previousConfig: WispConfig? = null,
            remappedNodeIds: Map<String, String> = emptyMap(),
        ): SessionRouting {
            val plan = NetworkSceneResolver.resolve(
                scenes.remapNodeIds(config.id, remappedNodeIds), network, config, savedScheme, baseMode,
            )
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

        /**
         * Pure deterministic next-launch preview mirroring `RunController.doConnect` 1:1.
         * When [pendingConfig] is supplied (a staged subscription update ready for next launch),
         * selections are reconciled against [currentConfig] and scenes evaluate against [pendingConfig].
         */
        fun resolveNextLaunch(
            profileId: String,
            profileName: String,
            currentConfig: WispConfig,
            savedScheme: String?,
            settings: AppSettings,
            scenes: NetworkSceneState,
            network: NetworkSnapshot?,
            pendingConfig: WispConfig? = null,
            packageFilter: ((String) -> Boolean)? = null,
            selfPackage: String? = null,
            preferredFallback: FallbackPicker? = null,
            nodePrefs: Map<String, NodePref> = emptyMap(),
            attachedNodes: com.wisp.core.policy.AttachedNodeResolution = com.wisp.core.policy.AttachedNodeResolution(),
        ): NextLaunchPreview {
            val source = pendingConfig ?: currentConfig
            val usesPending = pendingConfig != null
            val selRes: SelectionResult = SettingsResolver.cleanSelections(
                config = source,
                saved = settings.savedSelections[profileId].orEmpty(),
                previousConfig = if (usesPending) currentConfig else null,
                preferredFallback = preferredFallback,
            )
            val effectiveConfig = source.withNodePrefs(nodePrefs.remapPrefs(selRes.remappedNodeIds))
            val baseEff = SettingsResolver.effectiveSettings(effectiveConfig, settings, packageFilter, selfPackage)
            val baseMode = launchBaseMode(settings)
            val route = resolve(
                scenes = scenes,
                network = if (scenes.enabled) network else null,
                config = effectiveConfig,
                savedScheme = Scheme.normalize(savedScheme),
                baseMode = baseMode,
                baseSelections = selRes.selections,
                remappedNodeIds = selRes.remappedNodeIds,
            )
            val effectiveSettings = route.effectiveSettingsFor(baseEff)
            val proxyView = DefaultProxyResolver.view(effectiveConfig, emptyList(), route.selections)
            val resolvedNodeId = proxyView.selectedNodeId ?: DefaultProxyResolver.resolveNodeDown(
                effectiveConfig, emptyList(), route.selections, effectiveConfig.defaultProxy,
            )
            val resolvedNodeName = resolvedNodeId?.let { nid ->
                effectiveConfig.nodes.firstOrNull { it.id == nid }?.name
            }
            return NextLaunchPreview(
                profileId = profileId,
                profileName = profileName,
                config = effectiveConfig,
                mode = route.mode,
                scheme = route.scheme,
                sceneId = route.plan.sceneId,
                sceneName = route.plan.sceneName,
                sceneAppOverrides = route.plan.appOverrides,
                sceneLanOverride = route.plan.allowLan,
                selections = route.selections,
                effectiveSettings = effectiveSettings,
                proxyView = proxyView,
                resolvedNodeId = resolvedNodeId,
                resolvedNodeName = resolvedNodeName,
                usesPendingUpdate = usesPending,
                remappedNodeIds = selRes.remappedNodeIds,
                missingNodeNotice = selRes.missingNodeNotice,
                fallbackNotice = route.plan.fallbackNotice,
                attachedNodes = attachedNodes,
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
