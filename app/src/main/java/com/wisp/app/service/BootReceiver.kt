package com.wisp.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import com.wisp.app.WispApplication
import com.wisp.app.data.AppSettings
import com.wisp.app.data.LogStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Boot / package-replaced entry (FR-12, CONTRACT §6.1). Starts only when boot_connect is enabled,
 * authorization already exists, a valid profile is selected and the persisted mode is not direct.
 * Otherwise it stores a visible reason and never loops in the background.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val app = context.applicationContext as WispApplication
        val pending = goAsync()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            try {
                val graph = app.graph
                graph.ready.await()
                val settings = graph.settingsStore.current()
                if (!settings.bootConnect) {
                    graph.logStore.add(LogStore.LEVEL_INFO, "开机未自动连接：开机连接已关闭")
                    return@launch
                }
                if (settings.mode == AppSettings.MODE_DIRECT) {
                    graph.settingsStore.setStartNotice("上次为直连模式，开机未自动连接")
                    graph.logStore.add(LogStore.LEVEL_INFO, "开机未自动连接：当前为直连模式")
                    return@launch
                }
                val profile = graph.repository.currentProfileSync()
                if (profile == null) {
                    graph.settingsStore.setStartNotice("没有可用配置，开机未自动连接")
                    graph.logStore.add(LogStore.LEVEL_WARN, "开机未自动连接：没有可用配置")
                    return@launch
                }
                val prepare = runCatching { VpnService.prepare(app) }.getOrNull()
                if (prepare != null) {
                    graph.settingsStore.setStartNotice("系统需要 VPN 授权，开机未自动连接；请打开 Wisp 连接一次")
                    graph.logStore.add(LogStore.LEVEL_WARN, "开机未自动连接：系统需要 VPN 授权")
                    return@launch
                }
                graph.logStore.add(LogStore.LEVEL_INFO, "开机自动连接")
                withContext(Dispatchers.Main.immediate) {
                    graph.controller.requestConnect(Origin.BOOT)
                }
            } catch (t: Throwable) {
                runCatching {
                    app.graph.settingsStore.setStartNotice("开机自动连接失败：${t.message ?: t.javaClass.simpleName}")
                    app.graph.logStore.add(LogStore.LEVEL_WARN, "开机自动连接失败：${t.message ?: t.javaClass.simpleName}")
                }
            } finally {
                pending.finish()
            }
        }
    }
}
