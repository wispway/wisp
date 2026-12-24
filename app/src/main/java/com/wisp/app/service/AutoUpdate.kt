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
import androidx.core.app.NotificationCompat
import com.wisp.app.R
import com.wisp.app.WispApplication
import com.wisp.app.data.AutoUpdatePrefs
import com.wisp.app.data.ReminderTrigger
import com.wisp.app.ui.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Scheduling boundary so maintenance logic stays testable without JobScheduler. */
interface AutoUpdateScheduler {
    fun schedule(profileId: String, prefs: AutoUpdatePrefs)
    fun cancel(jobId: Int)
}

class AndroidAutoUpdateScheduler(private val context: Context) : AutoUpdateScheduler {
    private val jobs = context.getSystemService(JobScheduler::class.java)

    override fun schedule(profileId: String, prefs: AutoUpdatePrefs) {
        if (prefs.jobId == 0) return
        if (!prefs.enabled) {
            jobs?.cancel(prefs.jobId)
            return
        }
        val network = if (prefs.wifiOnly) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY
        val info = JobInfo.Builder(prefs.jobId, ComponentName(context, AutoUpdateJobService::class.java))
            .setPeriodic(prefs.intervalHours * 60L * 60L * 1000L)
            .setPersisted(true)
            .setRequiredNetworkType(network)
            .build()
        runCatching { jobs?.schedule(info) }
    }

    override fun cancel(jobId: Int) {
        if (jobId != 0) runCatching { jobs?.cancel(jobId) }
    }
}

/** True when an actual non-VPN underlying network is Wi-Fi (ignores VPN transport). */
fun isOnWifi(context: Context): Boolean {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
    return try {
        cm.allNetworks.any { network ->
            val caps = cm.getNetworkCapabilities(network) ?: return@any false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        }
    } catch (_: Throwable) {
        false
    }
}

/**
 * Background subscription refresh. Wakes only through JobScheduler with the profile's saved
 * constraint; never starts a VPN session and never touches the running service.
 */
class AutoUpdateJobService : JobService() {
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val app = application as? WispApplication ?: return false
        val graph = app.graph
        val profileId = graph.maintenanceStore.profileForJob(params.jobId)
        if (profileId == null) {
            jobFinished(params, false)
            return false
        }
        val prefs = graph.maintenanceStore.get(profileId)
        if (prefs.wifiOnly && !isOnWifi(this)) {
            graph.logStore.add(com.wisp.app.data.LogStore.LEVEL_INFO, "自动更新已跳过：当前未连接 Wi-Fi")
            jobFinished(params, false)
            return false
        }
        work = graph.scope.launch {
            try {
                graph.ready.await()
                graph.controller.runAutoUpdate(profileId)
            } catch (_: Throwable) {
                // Failures are recorded on the profile by the update flow; keep the schedule alive.
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        work = null
        return false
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
        val title = "${trigger.message} · $profileName"
        val text = if (trigger.kind == "expiry") {
            "在「配置」中更新订阅或检查套餐。当前连接不受影响。"
        } else {
            "流量余量低于 10%，可在「配置」中更新订阅用量。当前连接不受影响。"
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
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
