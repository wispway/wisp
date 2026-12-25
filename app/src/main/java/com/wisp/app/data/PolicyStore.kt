package com.wisp.app.data

import com.wisp.core.model.WispJson
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.PersonalRule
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
    val profiles: Map<String, ProfilePolicy> = emptyMap(),
    val adSettings: AdSettings = AdSettings(),
)

/**
 * Local policy overrides stored separately from imported profiles and the IR (CONTRACT §10 B):
 * personal rules and app exceptions are per profile; ad blocking is shared globally.
 */
class PolicyStore(filesDir: File) {
    private val dir = File(filesDir, "policy")
    private val file = File(dir, "policy.json")
    private val mutex = Mutex()
    private val _state = MutableStateFlow(PolicyState())
    val state: StateFlow<PolicyState> = _state.asStateFlow()

    fun policyFor(profileId: String): ProfilePolicy = _state.value.profiles[profileId] ?: ProfilePolicy()

    fun adSettings(): AdSettings = _state.value.adSettings

    suspend fun initialize() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val loaded = runCatching {
                if (file.isFile) WispJson.json.decodeFromString(PolicyState.serializer(), file.readText()) else PolicyState()
            }.getOrElse { PolicyState() }
            _state.value = loaded
        }
    }

    private suspend fun mutate(transform: (PolicyState) -> PolicyState?): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val next = transform(_state.value) ?: return@withLock false
            val ok = runCatching {
                writeTextAtomic(file, WispJson.json.encodeToString(PolicyState.serializer(), next))
            }.isSuccess
            if (ok) _state.value = next
            ok
        }
    }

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
            if (target.isNullOrBlank() || target == "FOLLOW") map.remove(packageName) else map[packageName] = target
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

    suspend fun clearProfile(profileId: String): Boolean =
        mutate { st ->
            if (profileId !in st.profiles) st else st.copy(profiles = st.profiles - profileId)
        }
}
