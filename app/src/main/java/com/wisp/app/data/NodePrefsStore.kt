package com.wisp.app.data

import com.wisp.core.model.Node
import com.wisp.core.model.WispConfig
import com.wisp.core.model.WispJson
import com.wisp.core.sync.NodeFavoriteKey
import kotlinx.coroutines.NonCancellable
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
    // A synced overlay can outlive the subscription entry that supplied its endpoint.
    val syncedFavoriteKey: String? = null,
) {
    val isEmpty: Boolean get() = alias.isNullOrBlank() && !favorite && !pinned && (edit == null || edit.isEmpty)
}

@Serializable
data class NodePrefsState(
    val profiles: Map<String, Map<String, NodePref>> = emptyMap(),
    // Retain synced keys even when their subscription is not installed on this device.
    val portableFavorites: Set<String> = emptySet(),
    // Only an explicit local action can delete a remote favorite, not an absent overlay.
    val pendingUnstars: Map<String, Set<String>> = emptyMap(),
)

data class NodeFavoriteSnapshot(
    val starred: Set<String> = emptySet(),
    val known: Set<String> = emptySet(),
    val unstarred: Set<String> = known - starred,
    internal val source: NodePrefsState? = null,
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

    private fun persist(next: NodePrefsState): Boolean = runCatching {
        writeTextAtomic(file, WispJson.json.encodeToString(NodePrefsState.serializer(), next))
    }.isSuccess

    private suspend fun mutate(transform: (NodePrefsState) -> NodePrefsState): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val next = transform(_state.value)
            val ok = persist(next)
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

    suspend fun setPref(profileId: String, nodeId: String, pref: NodePref): Boolean =
        updatePref(profileId, nodeId) { pref }

    suspend fun updatePref(profileId: String, nodeId: String, change: (NodePref) -> NodePref): Boolean =
        withContext(Dispatchers.IO) {
            var favoriteChanged = false
            val ok = mutate { st ->
                val current = st.profiles[profileId].orEmpty().toMutableMap()
                val old = current[nodeId] ?: NodePref()
                val pref = change(old)
                val cleaned = pref.copy(
                    alias = pref.alias?.trim()?.takeIf { it.isNotEmpty() },
                    edit = normalizeEdit(pref.edit),
                    syncedFavoriteKey = old.syncedFavoriteKey.takeIf { pref.favorite },
                )
                favoriteChanged = old.favorite != cleaned.favorite
                if (cleaned.isEmpty) current.remove(nodeId) else current[nodeId] = cleaned
                val pending = st.pendingUnstars[profileId].orEmpty()
                val removed = when {
                    !favoriteChanged -> pending
                    cleaned.favorite -> pending - nodeId
                    else -> pending + nodeId
                }
                st.copy(
                    profiles = if (current.isEmpty()) st.profiles - profileId else st.profiles + (profileId to current),
                    pendingUnstars = if (removed.isEmpty()) st.pendingUnstars - profileId else st.pendingUnstars + (profileId to removed),
                )
            }
            if (ok && favoriteChanged) onLocalFavoriteChange()
            ok
        }

    private fun Node.favoriteKey() = NodeFavoriteKey.forNode(type, server, port).takeIf(NodeFavoriteKey::isValid)

    /** Collects starred and known `NodeFavoriteKey`s across installed profiles so missing-profile nodes never emit false tombstones. */
    fun collectFavoriteSnapshot(profiles: List<Pair<String, List<Node>>>): NodeFavoriteSnapshot {
        val snap = _state.value
        val starred = snap.portableFavorites.toMutableSet()
        val unstarred = LinkedHashSet<String>()
        val known = LinkedHashSet<String>()
        for ((profileId, nodes) in profiles) {
            val map = snap.profiles[profileId].orEmpty()
            for (node in nodes) {
                val key = node.favoriteKey() ?: continue
                if (node.id in snap.pendingUnstars[profileId].orEmpty()) unstarred.add(key)
                known.add(key)
                if (map[node.id]?.favorite == true) starred.add(key)
            }
        }
        return NodeFavoriteSnapshot(starred - unstarred, known, unstarred, snap)
    }

    /** Admit the account checkpoint only if no newer local edit superseded this push. */
    suspend fun applySyncedFavorites(
        profiles: List<Pair<String, List<Node>>>,
        activeKeys: Set<String>,
        expected: NodeFavoriteSnapshot? = null,
        cloudCheckpoint: Boolean = true,
        commit: () -> Boolean = { true },
    ): Boolean = withContext(Dispatchers.IO + NonCancellable) {
        mutex.withLock {
            val st = _state.value
            if (expected?.source != null && expected.source !== st) return@withLock false
            val nextProfiles = st.profiles.toMutableMap()
            // A subscription can temporarily drop a node. A remote deletion must also
            // retire its old synced overlay, or the next refresh re-exports it as new.
            for ((profileId, prefs) in st.profiles) {
                val stale = prefs.filterValues { it.syncedFavoriteKey != null && it.syncedFavoriteKey !in activeKeys }
                if (stale.isEmpty()) continue
                val updated = prefs.toMutableMap()
                for ((id, pref) in stale) {
                    val cleared = pref.copy(favorite = false, syncedFavoriteKey = null)
                    if (cleared.isEmpty) updated.remove(id) else updated[id] = cleared
                }
                if (updated.isEmpty()) nextProfiles.remove(profileId) else nextProfiles[profileId] = updated
            }
            // A backup restore is not a cloud acknowledgement. Nor can a sync
            // acknowledge pending edits whose endpoints were unavailable at capture.
            val pending = st.pendingUnstars.toMutableMap()
            for ((profileId, nodes) in profiles) {
                val updated = nextProfiles[profileId].orEmpty().toMutableMap()
                val removed = pending[profileId].orEmpty().toMutableSet()
                for (node in nodes) {
                    val key = node.favoriteKey() ?: continue
                    if (node.id in removed) {
                        if (cloudCheckpoint && expected != null && key !in expected.unstarred) return@withLock false
                        if (cloudCheckpoint || key in activeKeys) removed.remove(node.id)
                    }
                    val pref = (updated[node.id] ?: NodePref()).copy(
                        favorite = key in activeKeys, syncedFavoriteKey = key.takeIf { it in activeKeys },
                    )
                    if (pref.isEmpty) updated.remove(node.id) else updated[node.id] = pref
                }
                if (updated.isEmpty()) nextProfiles.remove(profileId) else nextProfiles[profileId] = updated
                if (removed.isEmpty()) pending.remove(profileId) else pending[profileId] = removed
            }
            val next = NodePrefsState(nextProfiles, activeKeys, pending)
            if (next == st) return@withLock commit()
            if (!persist(next)) return@withLock false
            var committed = false
            try {
                committed = commit()
                if (committed) _state.value = next
                committed
            } finally {
                if (!committed && !persist(st)) _state.value = next
            }
        }
    }

    /** A later manual or vault import may supply an endpoint previously seen only on desktop. */
    suspend fun restorePortableFavorites(profileId: String, nodes: List<Node>): Boolean {
        if (_state.value.portableFavorites.isEmpty()) return true
        return mutate { st ->
            val updated = st.profiles[profileId].orEmpty().toMutableMap()
            for (node in nodes) {
                val key = node.favoriteKey() ?: continue
                if (node.id in st.pendingUnstars[profileId].orEmpty() || key !in st.portableFavorites) continue
                updated[node.id] = (updated[node.id] ?: NodePref()).copy(favorite = true, syncedFavoriteKey = key)
            }
            if (updated.isEmpty()) st else st.copy(profiles = st.profiles + (profileId to updated))
        }
    }

    suspend fun migrateNodeIds(profileId: String, idRemap: Map<String, String>): Boolean {
        if (idRemap.isEmpty()) return true
        return mutate { st ->
            val updated = st.profiles[profileId]?.remapPrefs(idRemap)
            val removed = st.pendingUnstars[profileId]?.mapTo(mutableSetOf()) { idRemap[it] ?: it }
            st.copy(
                profiles = if (updated == null) st.profiles else st.profiles + (profileId to updated),
                pendingUnstars = if (removed == null) st.pendingUnstars else st.pendingUnstars + (profileId to removed),
            )
        }
    }

    suspend fun clearProfile(profileId: String): Boolean = mutate { st ->
        st.copy(profiles = st.profiles - profileId, pendingUnstars = st.pendingUnstars - profileId)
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
