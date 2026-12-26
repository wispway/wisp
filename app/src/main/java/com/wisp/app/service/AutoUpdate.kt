package com.wisp.app.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.PersistableBundle
import androidx.core.app.NotificationCompat
import com.wisp.app.R
import com.wisp.app.WispApplication
import com.wisp.app.data.AutoUpdatePrefs
import com.wisp.app.data.MaintenanceStore
import com.wisp.app.data.ReminderTrigger
import com.wisp.app.data.PolicyDataUpdateResult
import com.wisp.app.service.health.PolicyDataAutoCheckPolicy
import com.wisp.app.ui.MainActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Scheduling boundary so maintenance logic stays testable without JobScheduler. */
interface AutoUpdateScheduler {
    fun schedule(profileId: String, prefs: AutoUpdatePrefs)
    fun cancel(jobId: Int)
}

/** Caller serializes the short save/schedule transaction against profile deletion and publication. */
internal suspend fun AutoUpdateScheduler.savePlan(
    store: MaintenanceStore,
    profileId: String,
    change: (AutoUpdatePrefs) -> AutoUpdatePrefs,
): AutoUpdatePrefs? {
    val previous = store.get(profileId)
    val saved = store.setAutoUpdate(profileId, change(previous)) ?: return null
    try {
        schedule(profileId, saved)
    } catch (_: Exception) {
        val restored = store.setAutoUpdate(profileId, previous) ?: return null
        runCatching { schedule(profileId, restored) }
        return null
    }
    return saved
}

class AndroidAutoUpdateScheduler(private val context: Context) : AutoUpdateScheduler {
    private val jobs = context.getSystemService(JobScheduler::class.java)

    override fun schedule(profileId: String, prefs: AutoUpdatePrefs) {
        if (prefs.jobId == 0) return
        val scheduler = checkNotNull(jobs)
        if (!prefs.enabled) {
            scheduler.cancel(prefs.jobId)
            return
        }
        val service = ComponentName(context, AutoUpdateJobService::class.java)
        // Replacing a persisted periodic job restarts its interval and stops an active run.
        val existing = scheduler.getPendingJob(prefs.jobId)
        if (existing?.service == service && existing.extras.getString("profile") == profileId &&
            existing.extras.getInt("hours") == prefs.intervalHours && existing.extras.getBoolean("wifi") == prefs.wifiOnly
        ) return
        val builder = JobInfo.Builder(prefs.jobId, service)
            .setPeriodic(prefs.intervalHours * 3_600_000L)
            .setPersisted(true)
            .setExtras(PersistableBundle().apply {
                putString("profile", profileId)
                putInt("hours", prefs.intervalHours)
                putBoolean("wifi", prefs.wifiOnly)
            })
        if (prefs.wifiOnly && Build.VERSION.SDK_INT >= 28) {
            builder.setRequiredNetwork(NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build())
        } else {
            builder.setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
        }
        check(scheduler.schedule(builder.build()) == JobScheduler.RESULT_SUCCESS)
    }

    override fun cancel(jobId: Int) {
        if (jobId != 0) runCatching { jobs?.cancel(jobId) }
    }
}

/** Wisp is excluded from its own VPN. Only the network used by Wisp counts. */
internal fun isOnWifi(context: Context): Boolean {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
    return runCatching {
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    }.getOrDefault(false)
}

/** JobService callbacks and completions are serialized on the main thread, one job per plan. */
internal class UpdateJobs {
    private val running = mutableMapOf<Int, Job>()

    fun start(scope: CoroutineScope, id: Int, finish: () -> Unit, action: suspend () -> Unit) {
        stop(id)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                action()
            } finally {
                if (running[id] === coroutineContext[Job]) {
                    running.remove(id)
                    finish()
                }
            }
        }
        running[id] = job
        job.start()
    }

    fun stop(id: Int) { running.remove(id)?.cancel() }
}

// Separate from per-profile jobs (8100+) and the pause deadline. One wake-up per successful week.
private const val POLICY_CHECK_JOB = 8050

internal fun policyCheckDelay(now: Long, lastSuccess: Long): Long =
    PolicyDataAutoCheckPolicy.delayUntilNextCheck(now, lastSuccess)

internal fun schedulePolicyCheck(context: Context, lastSuccess: Long, replace: Boolean = false) {
    val scheduler = checkNotNull(context.getSystemService(JobScheduler::class.java))
    if (!replace && scheduler.getPendingJob(POLICY_CHECK_JOB) != null) return
    val builder = JobInfo.Builder(POLICY_CHECK_JOB, ComponentName(context, AutoUpdateJobService::class.java))
        .setPersisted(true)
        .setMinimumLatency(policyCheckDelay(System.currentTimeMillis(), lastSuccess))
        .setBackoffCriteria(3_600_000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
    if (Build.VERSION.SDK_INT >= 28) {
        builder.setRequiredNetwork(NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build())
    } else {
        builder.setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
    }
    check(scheduler.schedule(builder.build()) == JobScheduler.RESULT_SUCCESS)
}

class AutoUpdateJobService : JobService() {
    private val jobs = UpdateJobs()

    override fun onStartJob(params: JobParameters): Boolean {
        val graph = (application as? WispApplication)?.graph ?: return false
        if (params.jobId == POLICY_CHECK_JOB) {
            var lastSuccess: Long? = null
            jobs.start(CoroutineScope(graph.scope.coroutineContext + Dispatchers.Main), params.jobId, finish = {
                jobFinished(params, lastSuccess == null)
                lastSuccess?.let { checkedAt ->
                    runCatching { schedulePolicyCheck(this, checkedAt, replace = true) }
                        .onFailure { graph.logStore.add(com.wisp.app.data.LogStore.LEVEL_WARN, "规则数据检查计划恢复失败") }
                }
            }) {
                try {
                    graph.ready.await()
                    val previous = graph.settingsStore.current().lastPolicyDataAutoCheckAtMs
                    val now = System.currentTimeMillis()
                    if (!PolicyDataAutoCheckPolicy.shouldCheck(now, previous, isOnWifi(this))) {
                        if (policyCheckDelay(now, previous) > 0) lastSuccess = previous
                        return@start
                    }
                    val result = graph.policyDataUpdater.checkAndUpdate { isOnWifi(this) }
                    if (result !is PolicyDataUpdateResult.Error) {
                        val checkedAt = System.currentTimeMillis()
                        graph.settingsStore.recordPolicyDataChecked(checkedAt)
                        lastSuccess = checkedAt
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    graph.logStore.add(com.wisp.app.data.LogStore.LEVEL_WARN, "规则数据检查未完成：${e.javaClass.simpleName}")
                }
            }
            return true
        }
        // Dispatch even on a warm start so jobFinished always follows onStartJob's return.
        jobs.start(CoroutineScope(graph.scope.coroutineContext + Dispatchers.Main), params.jobId,
            finish = { jobFinished(params, false) }) {
            try {
                graph.ready.await()
                val profile = graph.maintenanceStore.profileForJob(params.jobId) ?: return@start
                val prefs = graph.maintenanceStore.get(profile)
                val extras = params.extras
                if (extras.containsKey("profile") && (extras.getString("profile") != profile ||
                        extras.getInt("hours") != prefs.intervalHours || extras.getBoolean("wifi") != prefs.wifiOnly)
                ) return@start
                graph.controller.runAutoUpdate(profile)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                graph.logStore.add(com.wisp.app.data.LogStore.LEVEL_WARN, "后台更新未完成：${e.javaClass.simpleName}")
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        jobs.stop(params.jobId)
        return params.jobId == POLICY_CHECK_JOB
    }
}

/** Local reminder notifications for subscription expiry / low quota. */
class MaintenanceNotification(private val context: Context) {
    companion object {
        const val CHANNEL_ID = "wisp_maintenance"
        const val ID_BASE = 2100
    }

    private val manager = context.getSystemService(NotificationManager::class.java)

    fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "订阅提醒",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "订阅到期与流量不足提醒"
            setShowBadge(true)
        }
        manager?.createNotificationChannel(channel)
    }

    fun notifyReminder(profileId: String, profileName: String, trigger: ReminderTrigger) {
        val open = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = PendingIntent.getActivity(
            context, 2, open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val title = "${trigger.message}  $profileName"
        val text = if (trigger.kind == "expiry") {
            "可在配置页更新订阅或检查套餐，当前连接不受影响"
        } else {
            "可在配置页更新订阅用量，当前连接不受影响"
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(0xFF0A6CFF.toInt())
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .build()
        val id = ID_BASE + (profileId.hashCode() and 0x3f) * 2 + if (trigger.kind == "expiry") 0 else 1
        runCatching { manager?.notify(id, notification) }
    }
}
