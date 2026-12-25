package com.wisp.app.service

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.PersistableBundle
import com.wisp.app.WispApplication
import com.wisp.core.compile.ProxyMode
import kotlinx.coroutines.launch

/** Scheduling boundary for temporary proxy pause auto-resume (testable without JobScheduler). */
interface PauseScheduler {
    fun schedule(untilMs: Long)
    fun pendingDeadline(): Long?
    fun cancel()
}

class AndroidPauseScheduler(private val context: Context) : PauseScheduler {
    companion object {
        const val JOB_ID = 9901
        private const val DEADLINE = "pauseUntilMs"
    }

    private val jobs = context.getSystemService(JobScheduler::class.java)

    // The scheduled job is also the source of truth after Android reclaims the app process.
    override fun pendingDeadline(): Long? = runCatching {
        jobs?.getPendingJob(JOB_ID)?.extras?.getLong(DEADLINE)?.takeIf { it > 0L }
    }.getOrNull()

    override fun schedule(untilMs: Long) {
        val scheduler = jobs ?: return
        val delay = (untilMs - System.currentTimeMillis()).coerceAtLeast(1_000L)
        val service = ComponentName(context, PauseResumeJobService::class.java)
        val info = JobInfo.Builder(JOB_ID, service)
            .setExtras(PersistableBundle().apply { putLong(DEADLINE, untilMs) })
            .setMinimumLatency(delay)
            .setOverrideDeadline(delay + 15_000L)
            .build()
        runCatching { scheduler.schedule(info) }
    }

    override fun cancel() {
        runCatching { jobs?.cancel(JOB_ID) }
    }
}

/** Wakes up after a temporary proxy pause expires even if the process was backgrounded. */
class PauseResumeJobService : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val graph = (application as? WispApplication)?.graph ?: return false
        graph.scope.launch {
            try {
                graph.ready.await()
                graph.controller.onPauseDeadlineReached()
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = false
}

/** Handles quick actions from the ongoing connection / pause notification without foreground-service restrictions. */
class NotificationActionReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_TOGGLE_MODE = "com.wisp.app.notif.TOGGLE_MODE"
        const val ACTION_PAUSE_15M = "com.wisp.app.notif.PAUSE_15M"
        const val ACTION_RESUME_PAUSE = "com.wisp.app.notif.RESUME_PAUSE"
        const val ACTION_CANCEL_PAUSE = "com.wisp.app.notif.CANCEL_PAUSE"
        const val ACTION_DISCONNECT = "com.wisp.app.notif.DISCONNECT"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val graph = (context.applicationContext as? WispApplication)?.graph ?: return
        val pending = goAsync()
        graph.scope.launch {
            try {
                graph.ready.await()
                when (action) {
                    ACTION_TOGGLE_MODE -> {
                        val cur = graph.controller.state.value
                        val next = if ((cur.activeMode ?: cur.mode) == ProxyMode.RULE) ProxyMode.GLOBAL else ProxyMode.RULE
                        graph.controller.setMode(next)
                    }
                    ACTION_PAUSE_15M -> graph.controller.pauseConnection(PauseDurations.MIN_15_MS)
                    ACTION_RESUME_PAUSE -> graph.controller.resumeFromPause()
                    ACTION_CANCEL_PAUSE -> graph.controller.cancelPause()
                    ACTION_DISCONNECT -> graph.controller.disconnect()
                }
            } finally {
                runCatching { pending.finish() }
            }
        }
    }
}
