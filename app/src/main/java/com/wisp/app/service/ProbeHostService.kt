package com.wisp.app.service

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import com.wisp.app.corebridge.IsolatedProbeEngine
import com.wisp.app.data.Redactor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Runs inside `com.wisp.app:probe`. Bridges Messenger commands to [IsolatedProbeEngine], never
 * touches AppGraph or WispVpnService, and terminates its own process after shutdown/idle so native
 * outbounds and memory are fully reclaimed.
 */
class ProbeHostService : Service() {
    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private lateinit var binder: IBinder
    private val engine by lazy { IsolatedProbeEngine(this) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var shutdownScheduled = false
    private val idleShutdown = Runnable { shutdownProcess() }

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("wisp-probe-ipc").also { it.start() }
        handler = Handler(thread.looper) { msg ->
            handleMessage(msg)
            true
        }
        binder = Messenger(handler).binder
        resetIdleTimer()
    }

    override fun onBind(intent: Intent?): IBinder {
        resetIdleTimer()
        return binder
    }

    override fun onUnbind(intent: Intent?): Boolean {
        // Bound-only service: stop immediately on last unbind so native resources and the isolated
        // process are reclaimed deterministically instead of lingering in a frozen cached process.
        mainHandler.removeCallbacks(idleShutdown)
        runCatching { stopSelf() }
        return false
    }

    private fun resetIdleTimer() {
        mainHandler.removeCallbacks(idleShutdown)
        mainHandler.postDelayed(idleShutdown, IDLE_SHUTDOWN_MS)
    }

    private fun handleMessage(msg: Message) {
        if (msg.what != ProbeIpc.MSG_SHUTDOWN) resetIdleTimer()
        val replyTo = msg.replyTo
        val requestId = msg.arg1
        when (msg.what) {
            ProbeIpc.MSG_CONFIGURE -> {
                val config = msg.data.getString(ProbeIpc.KEY_CONFIG).orEmpty()
                scope.launch {
                    val error = runCatching { engine.ensureStarted(config) }.exceptionOrNull()?.message
                    sendReply(replyTo, requestId, ok = error == null, error = error)
                }
            }
            ProbeIpc.MSG_SELECT -> {
                val slot = msg.data.getInt(ProbeIpc.KEY_SLOT, -1)
                val tag = msg.data.getString(ProbeIpc.KEY_TAG).orEmpty()
                scope.launch {
                    val error = runCatching { engine.select(slot, tag) }.exceptionOrNull()?.message
                    sendReply(replyTo, requestId, ok = error == null, error = error)
                }
            }
            ProbeIpc.MSG_RESET -> {
                scope.launch {
                    val error = runCatching { engine.reset() }.exceptionOrNull()?.message
                    sendReply(replyTo, requestId, ok = error == null, error = error)
                }
            }
            ProbeIpc.MSG_SHUTDOWN -> shutdownProcess()
        }
    }

    private fun sendReply(replyTo: Messenger?, requestId: Int, ok: Boolean, error: String?) {
        if (replyTo == null) return
        val bundle = Bundle().apply {
            putBoolean(ProbeIpc.KEY_OK, ok)
            if (!error.isNullOrBlank()) putString(ProbeIpc.KEY_ERROR, Redactor.sanitize(error).take(160))
        }
        val msg = Message.obtain(null, ProbeIpc.MSG_REPLY).apply {
            arg1 = requestId
            data = bundle
        }
        runCatching { replyTo.send(msg) }
    }

    private fun shutdownProcess() {
        if (shutdownScheduled) return
        shutdownScheduled = true
        mainHandler.removeCallbacks(idleShutdown)
        scope.launch {
            runCatching { kotlinx.coroutines.withTimeoutOrNull(3_000L) { engine.reset() } }
            shutdownServiceOnMain()
        }
    }

    private fun shutdownServiceOnMain() {
        mainHandler.post {
            runCatching { stopSelf() }
            scope.cancel()
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(idleShutdown)
        scope.cancel()
        runCatching { kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeoutOrNull(3_000L) { engine.reset() } } }
        thread.quitSafely()
        super.onDestroy()
        // Process dies with its Service instance (safe against re-bind races, never frozen beforehand).
        Process.killProcess(Process.myPid())
    }

    companion object {
        private const val IDLE_SHUTDOWN_MS = 5 * 60_000L
    }
}

object ProbeIpc {
    const val MSG_CONFIGURE = 1
    const val MSG_SELECT = 2
    const val MSG_RESET = 3
    const val MSG_SHUTDOWN = 4
    const val MSG_REPLY = 100

    const val KEY_CONFIG = "config"
    const val KEY_SLOT = "slot"
    const val KEY_TAG = "tag"
    const val KEY_OK = "ok"
    const val KEY_ERROR = "error"
}
