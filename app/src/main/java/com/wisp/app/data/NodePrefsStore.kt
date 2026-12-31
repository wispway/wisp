package com.wisp.app.data

import com.wisp.core.model.Node
import com.wisp.core.model.WispConfig
import com.wisp.core.model.WispJson
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/** Local connection-parameter override for a manually imported (non-subscription) node. */
@Serializable
data class LocalNodeEdit(
    val server: String? = null,
    val port: Int? = null,
    val uuid: String? = null,
    val password: String? = null,
    val method: String? = null,
    val sni: String? = null,
    val realityPublicKey: String? = null,
    val realityShortId: String? = null,
    val wsPath: String? = null,
    val wsHost: String? = null,
) {
    val isEmpty: Boolean
        get() = server == null && port == null && uuid == null && password == null && method == null &&
            sni == null && realityPublicKey == null && realityShortId == null && wsPath == null && wsHost == null
}

/** Device-local node markings; never written into subscription text or exported Wisp JSON. */
@Serializable
data class NodePref(
    val alias: String? = null,
    val favorite: Boolean = false,
    val pinned: Boolean = false,
    val edit: LocalNodeEdit? = null,
) {
    val isEmpty: Boolean get() = alias.isNullOrBlank() && !favorite && !pinned && (edit == null || edit.isEmpty)
}

@Serializable
data class NodePrefsState(
    val profiles: Map<String, Map<String, NodePref>> = emptyMap(),
)

data class NodeFavoriteSnapshot(
    val starred: Set<String> = emptySet(),
    val known: Set<String> = emptySet(),
)

/**
 * Node aliases, favorites, pins and local parameter edits, keyed by profile id + node id.
 * Node ids are content hashes, so overlays survive reorder and renames and never migrate by row.
 */
class NodePrefsStore(
    filesDir: File,
    private val onLocalFavoriteChange: () -> Unit = {},
) {
    private val dir = File(filesDir, "node_prefs")
    private val file = File(dir, "node_prefs.json")
    private val mutex = Mutex()
    private val _state = MutableStateFlow(NodePrefsState())
    val state: StateFlow<NodePrefsState> = _state.asStateFlow()

    fun prefsFor(profileId: String): Map<String, NodePref> = _state.value.profiles[profileId].orEmpty()

    fun pref(profileId: String, nodeId: String): NodePref = prefsFor(profileId)[nodeId] ?: NodePref()

    suspend fun initialize() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val loaded = runCatching {
                if (file.isFile) WispJson.json.decodeFromString(NodePrefsState.serializer(), file.readText()) else NodePrefsState()
            }.getOrElse { NodePrefsState() }
            _state.value = loaded
        }
    }

    private suspend fun mutate(transform: (NodePrefsState) -> NodePrefsState): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val next = transform(_state.value)
            val ok = runCatching {
                writeTextAtomic(file, WispJson.json.encodeToString(NodePrefsState.serializer(), next))
            }.isSuccess
            if (ok) _state.value = next
            ok
        }
    }

    private fun normalizeEdit(edit: LocalNodeEdit?): LocalNodeEdit? {
        if (edit == null) return null
        val cleaned = edit.copy(
            server = edit.server?.trim()?.takeIf { it.isNotEmpty() },
            port = edit.port?.takeIf { it in 1..65535 },
            uuid = edit.uuid?.trim()?.takeIf { it.isNotEmpty() },
            password = edit.password?.takeIf { it.isNotEmpty() },
            method = edit.method?.trim()?.takeIf { it.isNotEmpty() },
            sni = edit.sni?.trim()?.takeIf { it.isNotEmpty() },
            realityPublicKey = edit.realityPublicKey?.trim()?.takeIf { it.isNotEmpty() },
            realityShortId = edit.realityShortId?.trim()?.takeIf { it.isNotEmpty() },
            wsPath = edit.wsPath?.trim()?.takeIf { it.isNotEmpty() },
            wsHost = edit.wsHost?.trim()?.takeIf { it.isNotEmpty() },
        )
        return cleaned.takeIf { !it.isEmpty }
    }

    suspend fun setPref(profileId: String, nodeId: String, pref: NodePref): Boolean {
        var favoriteChanged = false
        val ok = mutate { st ->
            val current = st.profiles[profileId].orEmpty().toMutableMap()
            val prevFav = current[nodeId]?.favorite == true
            val cleaned = pref.copy(alias = pref.alias?.trim()?.takeIf { it.isNotEmpty() }, edit = normalizeEdit(pref.edit))
            favoriteChanged = prevFav != cleaned.favorite
            if (cleaned.isEmpty) current.remove(nodeId) else current[nodeId] = cleaned
            if (current.isEmpty()) st.copy(profiles = st.profiles - profileId)
            else st.copy(profiles = st.profiles + (profileId to current))
        }
        if (ok && favoriteChanged) onLocalFavoriteChange()
        return ok
    }

    /** Collects starred and known `NodeFavoriteKey`s across installed profiles so missing-profile nodes never emit false tombstones. */
    fun collectFavoriteSnapshot(profiles: List<Pair<String, List<Node>>>): NodeFavoriteSnapshot {
        if (profiles.isEmpty()) return NodeFavoriteSnapshot()
        val snap = _state.value.profiles
        val starred = LinkedHashSet<String>()
        val known = LinkedHashSet<String>()
        for ((profileId, nodes) in profiles) {
            val map = snap[profileId].orEmpty()
            for (node in nodes) {
                val key = com.wisp.core.sync.NodeFavoriteKey.forNode(node.type, node.server, node.port)
                if (!com.wisp.core.sync.NodeFavoriteKey.isValid(key)) continue
                known.add(key)
                if (map[node.id]?.favorite == true) starred.add(key)
            }
        }
        return NodeFavoriteSnapshot(starred = starred, known = known)
    }

    /** Applies cloud-synced favorite keys across profiles while preserving local alias/pin/edit. */
    suspend fun applySyncedFavorites(
        profiles: List<Pair<String, List<Node>>>,
        activeKeys: Set<String>,
    ): Boolean {
        if (profiles.isEmpty()) return true
        return mutate { st ->
            var changed = false
            val nextProfiles = st.profiles.toMutableMap()
            for ((profileId, nodes) in profiles) {
                val existing = nextProfiles[profileId].orEmpty()
                val updated = existing.toMutableMap()
                var profileChanged = false
                for (node in nodes) {
                    val key = com.wisp.core.sync.NodeFavoriteKey.forNode(node.type, node.server, node.port)
                    if (!com.wisp.core.sync.NodeFavoriteKey.isValid(key)) continue
                    val shouldFav = key in activeKeys
                    val cur = updated[node.id] ?: NodePref()
                    if (cur.favorite != shouldFav) {
                        val nextPref = cur.copy(favorite = shouldFav)
                        if (nextPref.isEmpty) updated.remove(node.id) else updated[node.id] = nextPref
                        profileChanged = true
                    }
                }
                if (profileChanged) {
                    changed = true
                    if (updated.isEmpty()) nextProfiles.remove(profileId) else nextProfiles[profileId] = updated
                }
            }
            if (changed) st.copy(profiles = nextProfiles) else st
        }
    }

    suspend fun migrateNodeIds(profileId: String, idRemap: Map<String, String>): Boolean {
        if (idRemap.isEmpty()) return true
        return mutate { st ->
            val existing = st.profiles[profileId] ?: return@mutate st
            val updated = existing.remapPrefs(idRemap)
            if (updated == existing) st else st.copy(profiles = st.profiles + (profileId to updated))
        }
    }

    suspend fun clearProfile(profileId: String): Boolean = mutate { st ->
        if (profileId in st.profiles) st.copy(profiles = st.profiles - profileId) else st
    }
}

internal fun Map<String, NodePref>.remapPrefs(remap: Map<String, String>): Map<String, NodePref> {
    if (remap.isEmpty() || isEmpty()) return this
    val next = toMutableMap()
    for ((oldId, newId) in remap) {
        if (newId !in next) next.remove(oldId)?.let { next[newId] = it }
    }
    return next
}

/** Applies local alias + parameter overrides to a raw config without touching the stored source. */
fun WispConfig.withNodePrefs(prefs: Map<String, NodePref>): WispConfig {
    if (prefs.isEmpty() || nodes.isEmpty()) return this
    val changed = nodes.map { node ->
        val p = prefs[node.id] ?: return@map node
        applyNodePref(node, p)
    }
    return copy(nodes = changed)
}

fun applyNodePref(node: Node, pref: NodePref): Node {
    var n = node
    val e = pref.edit
    if (e != null) {
        if (n.params.uuid != null && !e.uuid.isNullOrBlank()) n = n.copy(params = n.params.copy(uuid = e.uuid.trim()))
        if (n.params.password != null && !e.password.isNullOrEmpty()) n = n.copy(params = n.params.copy(password = e.password))
        if (n.params.method != null && !e.method.isNullOrBlank()) n = n.copy(params = n.params.copy(method = e.method.trim()))
        val tls = n.tls
        if (tls != null) {
            val reality = tls.reality?.let { r ->
                r.copy(
                    publicKey = e.realityPublicKey?.trim()?.takeIf { it.isNotEmpty() } ?: r.publicKey,
                    shortId = if (e.realityShortId != null) e.realityShortId.trim().ifEmpty { null } else r.shortId,
                )
            }
            n = n.copy(tls = tls.copy(
                sni = if (e.sni != null) e.sni.trim().ifEmpty { null } else tls.sni,
                reality = reality,
            ))
        }
        val tr = n.transport
        if (tr != null) {
            n = n.copy(transport = tr.copy(
                path = if (e.wsPath != null) e.wsPath.trim().ifEmpty { null } else tr.path,
                host = if (e.wsHost != null) e.wsHost.trim().ifEmpty { null } else tr.host,
            ))
        }
        n = n.copy(
            server = e.server?.trim()?.takeIf { it.isNotEmpty() } ?: n.server,
            port = e.port?.takeIf { it in 1..65535 } ?: n.port,
        )
    }
    val alias = pref.alias?.trim()?.takeIf { it.isNotEmpty() }
    if (alias != null) n = n.copy(name = alias)
    return n
}
