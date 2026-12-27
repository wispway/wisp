package com.wisp.app.data

import com.wisp.app.service.network.NetworkPolicyRules
import com.wisp.app.service.network.NetworkSnapshot
import com.wisp.app.service.network.NetworkTransport
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.GroupType
import com.wisp.core.model.WispConfig
import com.wisp.core.model.WispJson
import com.wisp.core.policy.Scheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.util.UUID

@Serializable
enum class SceneTrigger {
    /** Matches a specific Wi-Fi SSID (requires Android location permission to read SSID). */
    WIFI_SSID,
    /** Matches any Wi-Fi network (works with zero extra permissions; fallback when SSID unavailable). */
    ANY_WIFI,
    /** Matches mobile cellular data. */
    CELLULAR,
    /** Fallback for any other connected network (ethernet, unmatched Wi-Fi, etc.). */
    OTHER,
}

@Serializable
data class NetworkScene(
    val id: String = "",
    val name: String = "",
    val enabled: Boolean = true,
    val trigger: SceneTrigger = SceneTrigger.ANY_WIFI,
    val ssid: String? = null,
    /** "smart" | "original" | "proxy_only" | null (follow profile default). */
    val scheme: String? = null,
    /** "rule" | "global" | "direct" | null (keep current mode). */
    val mode: String? = null,
    /** "NODE:<id>" | "GROUP:<id>" | null (keep profile default proxy). */
    val targetOutbound: String? = null,
    /** Local node and group IDs are only meaningful within the profile they came from. */
    val targetProfileId: String? = null,
    /** v1.2.0 parameter fingerprint so node renames on subscription update preserve binding. */
    val targetNodeParamHash: String? = null,
    /** Friendly name shown when the bound node/group disappears. */
    val targetLabel: String? = null,
    /** Runtime-only app overrides while this scene is active (package -> DIRECT/PROXY/NODE:.../GROUP:...). */
    val appOverrides: Map<String, String> = emptyMap(),
    /** v1.4.0: optional LAN proxy sharing override (null = follow global setting, true = enable, false = disable). */
    val allowLan: Boolean? = null,
) {
    fun triggerSummary(): String = when (trigger) {
        SceneTrigger.WIFI_SSID -> ssid?.takeIf { it.isNotBlank() }?.let { "Wi-Fi  $it" } ?: "指定 Wi-Fi"
        SceneTrigger.ANY_WIFI -> "任意 Wi-Fi"
        SceneTrigger.CELLULAR -> "移动数据"
        SceneTrigger.OTHER -> "其他网络"
    }
}

@Serializable
data class NetworkSceneState(
    val enabled: Boolean = false,
    val scenes: List<NetworkScene> = emptyList(),
)

/** Resolved runtime outcome of applying network scene automation on a concrete network + config. */
data class ResolvedScenePlan(
    val sceneId: String?,
    val sceneName: String?,
    val effectiveScheme: String,
    val effectiveMode: ProxyMode,
    /** The full selector path from defaultProxy, not an unrelated group containing the node. */
    val selectionPath: Map<String, String> = emptyMap(),
    val appOverrides: Map<String, String> = emptyMap(),
    /** Optional runtime-only LAN sharing override while this scene is active. */
    val allowLan: Boolean? = null,
    /** Non-null only when a scene's bound node/group vanished and had to fall back safely. */
    val fallbackNotice: String? = null,
) {
    val selectionOverride: Pair<String, String>? get() = selectionPath.entries.firstOrNull()?.toPair()
    val hasScene: Boolean get() = sceneId != null
}

/** Pure JVM scene matching & safe outbound fallback engine (zero Android dependencies). */
object NetworkSceneResolver {
    fun match(state: NetworkSceneState, net: NetworkSnapshot?): NetworkScene? {
        if (!state.enabled) return null
        val current = net ?: return null
        if (!current.connected) return null
        val active = state.scenes.filter { it.enabled }
        if (active.isEmpty()) return null

        return when (current.transport) {
            NetworkTransport.WIFI -> {
                val ssid = current.ssid?.takeIf { it.isNotBlank() }
                if (ssid != null) {
                    active.firstOrNull {
                        it.trigger == SceneTrigger.WIFI_SSID &&
                            NetworkPolicyRules.cleanSsid(it.ssid) == ssid
                    } ?: active.firstOrNull { it.trigger == SceneTrigger.ANY_WIFI }
                        ?: active.firstOrNull { it.trigger == SceneTrigger.OTHER }
                } else {
                    // Location permission unavailable or SSID hidden: gracefully fall back to ANY_WIFI / OTHER.
                    active.firstOrNull { it.trigger == SceneTrigger.ANY_WIFI }
                        ?: active.firstOrNull { it.trigger == SceneTrigger.OTHER }
                }
            }
            NetworkTransport.CELLULAR -> {
                active.firstOrNull { it.trigger == SceneTrigger.CELLULAR }
                    ?: active.firstOrNull { it.trigger == SceneTrigger.OTHER }
            }
            else -> active.firstOrNull { it.trigger == SceneTrigger.OTHER }
        }
    }

    /**
     * Resolves the effective runtime plan for [net] against [config].
     * Never mutates persisted profile selections; gracefully handles renamed nodes via [nodeParamHash]
     * and falls back cleanly when a bound outbound no longer exists.
     */
    fun resolve(
        state: NetworkSceneState,
        net: NetworkSnapshot?,
        config: WispConfig?,
        persistedScheme: String,
        baseMode: ProxyMode,
        manualOverrideActive: Boolean = false,
    ): ResolvedScenePlan {
        val cleanScheme = Scheme.normalize(persistedScheme)
        if (manualOverrideActive) {
            return ResolvedScenePlan(
                sceneId = null,
                sceneName = null,
                effectiveScheme = cleanScheme,
                effectiveMode = baseMode,
            )
        }
        val scene = match(state, net) ?: return ResolvedScenePlan(
            sceneId = null,
            sceneName = null,
            effectiveScheme = cleanScheme,
            effectiveMode = baseMode,
        )
        val effScheme = scene.scheme?.let { Scheme.normalize(it) } ?: cleanScheme
        val effMode = when (scene.mode) {
            AppSettings.MODE_GLOBAL -> ProxyMode.GLOBAL
            AppSettings.MODE_DIRECT -> ProxyMode.DIRECT
            AppSettings.MODE_RULE -> ProxyMode.RULE
            else -> baseMode
        }
        val target = scene.targetOutbound?.trim()?.takeIf { it.isNotEmpty() }
        val path = if (target != null && config != null && effMode != ProxyMode.DIRECT) {
            val member = if (scene.targetProfileId == null || scene.targetProfileId == config.id) {
                resolveTargetMemberId(config, target, scene.targetNodeParamHash)
            } else null
            member?.let { selectionPath(config, it) }
        } else emptyMap()
        val fallbackNotice = if (path == null) {
            val label = scene.targetLabel?.takeIf { it.isNotBlank() } ?: "指定线路"
            "场景「${scene.name}」的「$label」不可用于当前配置，已回退默认代理"
        } else null
        return ResolvedScenePlan(
            sceneId = scene.id,
            sceneName = scene.name,
            effectiveScheme = effScheme,
            effectiveMode = effMode,
            selectionPath = path.orEmpty(),
            appOverrides = scene.appOverrides.filter { it.key.isNotBlank() && it.value.isNotBlank() },
            allowLan = scene.allowLan,
            fallbackNotice = fallbackNotice,
        )
    }

    // A URL-test group may itself be selected but its children cannot be pinned manually.
    fun selectablePaths(config: WispConfig): Map<String, String> {
        val groups = config.groups.associateBy { it.id }
        val parents = mutableMapOf<String, String>()
        val queue = ArrayDeque<String>()
        queue.add(config.defaultProxy)
        while (queue.isNotEmpty()) {
            val group = groups[queue.removeFirst()] ?: continue
            if (group.type != GroupType.SELECT) continue
            for (member in group.members) {
                if (member == config.defaultProxy || member in parents) continue
                parents[member] = group.id
                if (member in groups) queue.add(member)
            }
        }
        return parents
    }

    private fun selectionPath(config: WispConfig, target: String): Map<String, String>? {
        val parents = selectablePaths(config)
        var child = target
        val path = mutableListOf<Pair<String, String>>()
        while (child != config.defaultProxy) {
            val parent = parents[child] ?: return null
            path += parent to child
            child = parent
        }
        return path.asReversed().toMap()
    }

    private fun resolveTargetMemberId(config: WispConfig, target: String, paramHash: String?): String? {
        return when {
            target.startsWith("NODE:") -> {
                val id = target.removePrefix("NODE:")
                if (config.nodes.any { it.id == id }) return id
                if (!paramHash.isNullOrBlank()) {
                    val matches = config.nodes.filter { nodeParamHash(it) == paramHash }
                    if (matches.size == 1) return matches.first().id
                }
                null
            }
            target.startsWith("GROUP:") -> {
                val id = target.removePrefix("GROUP:")
                if (config.groups.any { it.id == id }) id else null
            }
            else -> {
                if (config.nodes.any { it.id == target } || config.groups.any { it.id == target }) target else null
            }
        }
    }

    /** Migrates v0.4–v1.2 legacy networkAutoScheme / wifiSchemeMap / cellularScheme settings once. */
    fun migrateFromLegacy(settings: AppSettings): NetworkSceneState {
        val list = mutableListOf<NetworkScene>()
        settings.wifiSchemeMap.entries.sortedBy { it.key }.forEach { (ssid, scheme) ->
            val clean = NetworkPolicyRules.cleanSsid(ssid) ?: return@forEach
            list += NetworkScene(
                id = "scene_wifi_${UUID.randomUUID().toString().replace("-", "").take(10)}",
                name = clean,
                enabled = true,
                trigger = SceneTrigger.WIFI_SSID,
                ssid = clean,
                scheme = Scheme.normalize(scheme),
            )
        }
        settings.cellularScheme?.let { cell ->
            list += NetworkScene(
                id = "scene_cell_${UUID.randomUUID().toString().replace("-", "").take(10)}",
                name = "移动数据",
                enabled = true,
                trigger = SceneTrigger.CELLULAR,
                scheme = Scheme.normalize(cell),
            )
        }
        return NetworkSceneState(
            enabled = settings.networkAutoScheme && list.isNotEmpty(),
            scenes = list,
        )
    }
}

class NetworkSceneStore(private val filesDir: File) {
    private val file = File(filesDir, "scenes/network_scenes.json")
    private val mutex = Mutex()
    private val _state = MutableStateFlow(NetworkSceneState())
    val state: StateFlow<NetworkSceneState> = _state.asStateFlow()

    suspend fun initialize(legacySettings: AppSettings? = null) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val loaded = if (file.isFile) {
                runCatching {
                    WispJson.json.decodeFromString(NetworkSceneState.serializer(), file.readText(Charsets.UTF_8))
                }.getOrElse { NetworkSceneState() }
            } else if (legacySettings != null && (legacySettings.networkAutoScheme || legacySettings.wifiSchemeMap.isNotEmpty() || legacySettings.cellularScheme != null)) {
                val migrated = NetworkSceneResolver.migrateFromLegacy(legacySettings)
                writeLocked(migrated)
                migrated
            } else {
                NetworkSceneState()
            }
            _state.value = loaded
        }
    }

    fun current(): NetworkSceneState = _state.value

    suspend fun setEnabled(enabled: Boolean): Boolean = update { it.copy(enabled = enabled) }

    suspend fun upsert(scene: NetworkScene, enableOnSave: Boolean = false): Boolean = update { cur ->
        val id = scene.id.ifBlank { "sc_${UUID.randomUUID().toString().replace("-", "").take(12)}" }
        val cleanSsid = if (scene.trigger == SceneTrigger.WIFI_SSID) NetworkPolicyRules.cleanSsid(scene.ssid) else null
        val normalized = scene.copy(
            id = id,
            name = scene.name.trim().ifBlank { scene.triggerSummary() },
            ssid = cleanSsid,
            scheme = scene.scheme?.takeIf { it.isNotBlank() }?.let { Scheme.normalize(it) },
            mode = scene.mode?.takeIf { it in setOf(AppSettings.MODE_RULE, AppSettings.MODE_GLOBAL, AppSettings.MODE_DIRECT) },
            appOverrides = scene.appOverrides.filter { it.key.isNotBlank() && it.value.isNotBlank() },
        )
        val idx = cur.scenes.indexOfFirst { it.id == id }
        val nextList = if (idx >= 0) cur.scenes.toMutableList().apply { this[idx] = normalized } else cur.scenes + normalized
        cur.copy(enabled = cur.enabled || enableOnSave, scenes = nextList)
    }

    suspend fun delete(id: String): Boolean = update { cur ->
        cur.copy(scenes = cur.scenes.filterNot { it.id == id })
    }

    suspend fun toggleScene(id: String, enabled: Boolean): Boolean = update { cur ->
        cur.copy(scenes = cur.scenes.map { if (it.id == id) it.copy(enabled = enabled) else it })
    }

    /** Atomically replaces scene state after cloud sync merge. */
    internal suspend fun replaceState(expected: NetworkSceneState, next: NetworkSceneState): Boolean =
        update { if (it == expected) next else null }

    /** Updates node IDs inside scenes when subscription updates rename nodes cleanly. */
    suspend fun migrateNodeIds(profileId: String, idMap: Map<String, String>): Boolean =
        if (idMap.isEmpty()) true else update { it.remapNodeIds(profileId, idMap) }

    private suspend fun update(transform: (NetworkSceneState) -> NetworkSceneState?): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val next = transform(_state.value) ?: return@withLock false
            if (next == _state.value) return@withLock true
            writeLocked(next)
        }
    }

    private fun writeLocked(next: NetworkSceneState): Boolean {
        val ok = runCatching {
            writeTextAtomic(file, WispJson.json.encodeToString(NetworkSceneState.serializer(), next))
        }.isSuccess
        if (ok) _state.value = next
        return ok
    }
}

internal fun NetworkSceneState.remapNodeIds(profileId: String, remap: Map<String, String>): NetworkSceneState {
    if (remap.isEmpty()) return this
    fun target(value: String): String {
        if (!value.startsWith("NODE:")) return value
        val id = remap[value.removePrefix("NODE:")] ?: return value
        return "NODE:$id"
    }
    return copy(scenes = scenes.map { scene ->
        // Older unscoped targets resolve by fingerprint, never by another subscription's ID map.
        if (scene.targetProfileId != profileId) scene else scene.copy(
            targetOutbound = scene.targetOutbound?.let(::target),
            appOverrides = scene.appOverrides.mapValues { target(it.value) },
        )
    })
}
