package com.wisp.app.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString

private val Context.groupStrategyStoreData by preferencesDataStore(name = "group_strategies")

/**
 * Per (profileId, groupId) group selection strategy (PRD §3.6 B, CONTRACT §11 B).
 * Only inheritance is implicit. Manual is a persisted opt-out, even when global failover is on.
 * Fallback priority order is stored by node ID,
 * so reordering or renaming subscriptions never silently remaps priority by display name.
 */
@Serializable
data class GroupStrategy(
    val mode: String = MODE_INHERIT,
    val priorityIds: List<String> = emptyList(),
    val toleranceMs: Int = DEFAULT_TOLERANCE_MS,
) {
    val isAutoManaged: Boolean get() = mode == MODE_FALLBACK || mode == MODE_AUTO

    companion object {
        const val MODE_INHERIT = "inherit"
        const val MODE_MANUAL = "manual"
        const val MODE_FALLBACK = "fallback"
        const val MODE_AUTO = "auto"
        const val DEFAULT_TOLERANCE_MS = 80

        fun manual(): GroupStrategy = GroupStrategy(MODE_MANUAL)

        fun label(mode: String): String = when (mode) {
            MODE_INHERIT -> "跟随全局设置"
            MODE_FALLBACK -> "优先级故障转移"
            MODE_AUTO -> "延迟自动优选"
            else -> "手动选择"
        }

        fun labelShort(mode: String): String = when (mode) {
            MODE_INHERIT -> "跟随全局"
            MODE_FALLBACK -> "优先级"
            MODE_AUTO -> "优选"
            else -> "手动"
        }

        /**
         * Keeps stored priority IDs that still exist in the group, in stored order, then appends
         * remaining members in their group order. Deleted nodes drop out cleanly; name reorder does not reorder priority.
         */
        fun sanitizedPriority(priorityIds: List<String>, groupMembers: List<String>): List<String> {
            val valid = groupMembers.toSet()
            val head = priorityIds.distinct().filter { it in valid }
            val tail = groupMembers.filter { it !in head }
            return head + tail
        }

        fun keyFor(profileId: String, groupId: String): String = "$profileId|$groupId"
    }
}

internal object GroupStrategyCodec {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val storedModes = setOf(GroupStrategy.MODE_MANUAL, GroupStrategy.MODE_FALLBACK, GroupStrategy.MODE_AUTO)

    fun decode(raw: String?): Map<String, GroupStrategy> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, GroupStrategy>>(raw).filterValues { it.mode in storedModes }
        }.getOrDefault(emptyMap())
    }

    fun encode(strategies: Map<String, GroupStrategy>): String? {
        val overrides = strategies.filterValues { it.mode in storedModes }
        return if (overrides.isEmpty()) null else json.encodeToString(overrides)
    }
}

class GroupStrategyStore(private val context: Context) {
    private val keyItems = stringPreferencesKey("group_strategies_json")

    val flow: Flow<Map<String, GroupStrategy>> = context.groupStrategyStoreData.data.map { prefs ->
        GroupStrategyCodec.decode(prefs[keyItems])
    }

    suspend fun current(): Map<String, GroupStrategy> = flow.first()

    private suspend fun update(transform: (Map<String, GroupStrategy>) -> Map<String, GroupStrategy>) {
        context.groupStrategyStoreData.edit { prefs ->
            val current = GroupStrategyCodec.decode(prefs[keyItems])
            val next = transform(current)
            if (next == current) return@edit
            val raw = GroupStrategyCodec.encode(next)
            if (raw == null) prefs.remove(keyItems) else prefs[keyItems] = raw
        }
    }

    suspend fun setStrategy(profileId: String, groupId: String, strategy: GroupStrategy) {
        val key = GroupStrategy.keyFor(profileId, groupId)
        update { it + (key to strategy) }
    }

    suspend fun migrateNodeIds(profileId: String, idRemap: Map<String, String>) {
        if (idRemap.isEmpty()) return
        update { current ->
            current.mapValues { (k, st) ->
                if (!k.startsWith("$profileId|") || st.priorityIds.isEmpty()) return@mapValues st
                val mapped = st.priorityIds.map { idRemap[it] ?: it }.distinct()
                if (mapped != st.priorityIds) st.copy(priorityIds = mapped) else st
            }
        }
    }

    suspend fun clearForProfile(profileId: String) {
        update { current -> current.filterKeys { !it.startsWith("$profileId|") } }
    }
}
