package com.wisp.app.data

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

@Serializable
data class AutoUpdatePrefs(
    /** Default off (PRD §3.5 C). Only subscription profiles expose these settings. */
    val enabled: Boolean = false,
    /** 6 / 12 / 24 hours; any other value normalizes to 12. */
    val intervalHours: Int = 12,
    val wifiOnly: Boolean = true,
    val expiryReminder: Boolean = true,
    val lowQuotaReminder: Boolean = true,
    /** Allocated JobScheduler id; 0 until first scheduled. */
    val jobId: Int = 0,
) {
    companion object {
        val INTERVALS = listOf(6, 12, 24)
        fun normalizeHours(hours: Int): Int = if (hours in INTERVALS) hours else 12
        fun normalize(hours: Int = 12, enabled: Boolean = false, wifiOnly: Boolean = true,
                      expiryReminder: Boolean = true, lowQuotaReminder: Boolean = true): AutoUpdatePrefs =
            AutoUpdatePrefs(
                enabled = enabled,
                intervalHours = normalizeHours(hours),
                wifiOnly = wifiOnly,
                expiryReminder = expiryReminder,
                lowQuotaReminder = lowQuotaReminder,
            )
    }
}

/** Reminder de-duplication cursor: a cycle id is remembered until recovery or a new cycle. */
@Serializable
data class ReminderState(
    /** expireEpochSec already reminded, or null. */
    val expiryCycle: Long? = null,
    /** "expireEpochSec|total" already reminded for low quota, or null. */
    val lowQuotaCycle: String? = null,
) {
    val isEmpty: Boolean get() = expiryCycle == null && lowQuotaCycle == null
}

@Serializable
data class MaintenanceData(
    val auto: Map<String, AutoUpdatePrefs> = emptyMap(),
    val reminders: Map<String, ReminderState> = emptyMap(),
    /** Incremented whenever a profile's auto setting is disabled/changed or the profile is deleted. */
    val generations: Map<String, Long> = emptyMap(),
)

/**
 * Device-level maintenance preferences, kept outside profile revisions (CONTRACT §10 C).
 * Only one auto-update plan per profile; deleted/disabled profiles lose their schedule state.
 */
class MaintenanceStore(filesDir: File) {
    private val dir = File(filesDir, "maintenance")
    private val file = File(dir, "maintenance.json")
    private val mutex = Mutex()
    private val _state = MutableStateFlow(MaintenanceData())
    val state: StateFlow<MaintenanceData> = _state.asStateFlow()

    fun get(profileId: String): AutoUpdatePrefs = _state.value.auto[profileId] ?: AutoUpdatePrefs()
    fun reminder(profileId: String): ReminderState = _state.value.reminders[profileId] ?: ReminderState()
    fun generation(profileId: String): Long = _state.value.generations[profileId] ?: 0L
    fun profileForJob(jobId: Int): String? = _state.value.auto.entries.firstOrNull { it.value.enabled && it.value.jobId == jobId }?.key

    suspend fun initialize() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val loaded = runCatching {
                if (file.isFile) WispJson.json.decodeFromString(MaintenanceData.serializer(), file.readText()) else MaintenanceData()
            }.getOrElse { MaintenanceData() }
            _state.value = loaded
        }
    }

    private suspend fun mutate(transform: (MaintenanceData) -> MaintenanceData): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val next = transform(_state.value)
            val ok = runCatching {
                if (!dir.isDirectory) dir.mkdirs()
                val tmp = File(dir, "maintenance.json.tmp")
                tmp.writeText(WispJson.json.encodeToString(MaintenanceData.serializer(), next))
                if (file.exists()) file.delete()
                if (!tmp.renameTo(file)) {
                    tmp.copyTo(file, overwrite = true)
                    tmp.delete()
                }
            }.isSuccess
            if (ok) _state.value = next
            ok
        }
    }

    /** Saves prefs, allocates a stable job id on first use and bumps the generation. */
    suspend fun setAutoUpdate(profileId: String, prefs: AutoUpdatePrefs): AutoUpdatePrefs? {
        var saved: AutoUpdatePrefs? = null
        val ok = mutate { st ->
            val existing = st.auto[profileId]
            val jobId = existing?.jobId?.takeIf { it != 0 } ?: allocateJobId(st)
            val used = st.auto.filterKeys { it != profileId }.values.map { it.jobId }.toSet()
            val uniqueId = if (jobId in used) allocateJobId(st) else jobId
            val normalized = prefs.copy(
                intervalHours = AutoUpdatePrefs.normalizeHours(prefs.intervalHours),
                jobId = uniqueId,
            )
            saved = normalized
            st.copy(
                auto = st.auto + (profileId to normalized),
                generations = st.generations + (profileId to (st.generations[profileId] ?: 0L) + 1L),
            )
        }
        return if (ok) saved else null
    }

    suspend fun bumpGeneration(profileId: String): Boolean = mutate { st ->
        st.copy(generations = st.generations + (profileId to (st.generations[profileId] ?: 0L) + 1L))
    }

    suspend fun setReminderState(profileId: String, state: ReminderState): Boolean = mutate { st ->
        val reminders = if (state.isEmpty) st.reminders - profileId else st.reminders + (profileId to state)
        st.copy(reminders = reminders)
    }

    suspend fun clearReminder(profileId: String): Boolean = mutate { st -> st.copy(reminders = st.reminders - profileId) }

    suspend fun removeProfile(profileId: String): Boolean = mutate { st ->
        st.copy(
            auto = st.auto - profileId,
            reminders = st.reminders - profileId,
            generations = st.generations - profileId,
        )
    }

    private fun allocateJobId(st: MaintenanceData): Int {
        val used = st.auto.values.map { it.jobId }.toSet()
        var candidate = JOB_BASE
        while (candidate in used) candidate++
        return candidate
    }

    companion object {
        const val JOB_BASE = 8100
    }
}

sealed class ReminderTrigger(val kind: String, val message: String) {
    class Expiry(expireEpochSec: Long, message: String) : ReminderTrigger("expiry", message)
    class LowQuota(message: String) : ReminderTrigger("low_quota", message)
}

/** Pure threshold + de-dup policy for expiry / low quota reminders (CONTRACT §10 C). */
object ReminderPolicy {
    const val EXPIRY_LEAD_MS = 3L * 24 * 60 * 60 * 1000

    fun evaluate(
        nowMs: Long,
        info: SubscriptionUserinfo?,
        prefs: AutoUpdatePrefs,
        previous: ReminderState,
    ): Pair<ReminderState, List<ReminderTrigger>> {
        var next = previous
        val triggers = mutableListOf<ReminderTrigger>()
        val expireSec = info?.expireEpochSec?.takeIf { info.hasExpire }
        if (prefs.expiryReminder && expireSec != null) {
            val remainingMs = expireSec * 1000L - nowMs
            if (remainingMs <= EXPIRY_LEAD_MS) {
                if (previous.expiryCycle != expireSec) {
                    next = next.copy(expiryCycle = expireSec)
                    triggers += ReminderTrigger.Expiry(
                        expireSec,
                        if (remainingMs <= 0L) "订阅已到期" else "订阅即将在 ${((remainingMs + 86_399_999L) / 86_400_000L)} 天内到期",
                    )
                }
            } else {
                next = next.copy(expiryCycle = null)
            }
        } else {
            next = next.copy(expiryCycle = null)
        }
        val total = info?.total
        val remaining = info?.remainingBytes
        val cycleKey = if (info != null && info.hasQuota && total != null && total > 0L) {
            "${expireSec ?: 0L}|$total"
        } else null
        if (prefs.lowQuotaReminder && cycleKey != null && remaining != null && total != null) {
            val low = remaining <= total / 10L
            if (low) {
                if (previous.lowQuotaCycle != cycleKey) {
                    next = next.copy(lowQuotaCycle = cycleKey)
                    triggers += ReminderTrigger.LowQuota(
                        if (remaining <= 0L) "订阅流量已用尽" else "订阅流量剩余不足 10%",
                    )
                }
            } else {
                next = next.copy(lowQuotaCycle = null)
            }
        } else {
            next = next.copy(lowQuotaCycle = null)
        }
        return next to triggers
    }
}
