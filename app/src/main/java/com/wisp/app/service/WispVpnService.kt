package com.wisp.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import com.wisp.app.WispApplication

class WispVpnService : VpnService() {
    companion object {
        const val ACTION_START = "com.wisp.app.action.START"
        const val ACTION_DISCONNECT = "com.wisp.app.action.DISCONNECT"
        const val EXTRA_EPOCH = "epoch"
    }

    private val graph get() = (application as WispApplication).graph
    @Volatile
    private var tunPfd: ParcelFileDescriptor? = null
    @Volatile
    var destroyed: Boolean = false
        private set
    private var powerReceiverRegistered = false

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val pm = getSystemService(PowerManager::class.java) ?: return
            graph.controller.onDevicePowerStateChanged(
                screenInteractive = pm.isInteractive,
                deviceIdle = pm.isDeviceIdleMode,
            )
        }
    }

    override fun onCreate() {
        super.onCreate()
        destroyed = false
        registerPowerReceiver()
        graph.controller.onServiceCreated(this)
    }

    private fun registerPowerReceiver() {
        if (powerReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(powerReceiver, filter, RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(powerReceiver, filter)
            }
            powerReceiverRegistered = true
            val pm = getSystemService(PowerManager::class.java)
            if (pm != null) {
                graph.controller.onDevicePowerStateChanged(pm.isInteractive, pm.isDeviceIdleMode)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val epoch = intent.getLongExtra(EXTRA_EPOCH, -1L)
                if (!graph.controller.onServiceStartRequested(this, epoch)) {
                    stopSelfSafely()
                }
            }
            ACTION_DISCONNECT -> {
                graph.controller.disconnect()
                if (graph.controller.state.value.phase == ConnPhase.DISCONNECTED) {
                    shutdownService()
                }
            }
            else -> {
                graph.controller.disconnect()
                stopSelfSafely()
            }
        }
        return START_NOT_STICKY
    }

    override fun onRevoke() {
        graph.controller.onSystemRevoked(this)
        super.onRevoke()
    }

    override fun onDestroy() {
        destroyed = true
        if (powerReceiverRegistered) {
            powerReceiverRegistered = false
            runCatching { unregisterReceiver(powerReceiver) }
        }
        closeTun()
        graph.controller.onServiceDestroyed(this)
        super.onDestroy()
    }

    fun startForegroundSafe(notification: android.app.Notification) {
        startForeground(ConnectionNotification.NOTIFICATION_ID, notification)
    }

    fun updateNotification(notification: android.app.Notification) {
        if (destroyed) return
        runCatching {
            val manager = getSystemService(android.app.NotificationManager::class.java)
            manager?.notify(ConnectionNotification.NOTIFICATION_ID, notification)
        }
    }

    fun shutdownService(cancelNotification: Boolean = true) {
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        runCatching { stopSelf() }
        if (cancelNotification) graph.notifications.cancel()
    }

    fun stopSelfSafely() {
        graph.notifications.cancel()
        runCatching { stopSelf() }
    }

    @Synchronized
    fun closeTun() {
        val old = tunPfd
        tunPfd = null
        runCatching { old?.close() }
    }

    fun protectFd(fd: Int): Boolean = try {
        protect(fd)
    } catch (_: Throwable) {
        false
    }

    @Synchronized
    fun attachTun(pfd: ParcelFileDescriptor): Int {
        if (destroyed) {
            pfd.close()
            error("VPN 服务已销毁")
        }
        val old = tunPfd
        tunPfd = pfd
        runCatching { old?.close() }
        return pfd.fd
    }
}
