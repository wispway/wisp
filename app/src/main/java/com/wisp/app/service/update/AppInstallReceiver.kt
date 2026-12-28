package com.wisp.app.service.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface AppInstallEvent {
    data object Installing : AppInstallEvent
    data class PendingUserAction(val confirmation: Intent) : AppInstallEvent
    data object Success : AppInstallEvent
    data class Failed(val message: String) : AppInstallEvent
}

/** Only one session may own the dialog. A cold receiver can adopt an existing commit. */
internal class InstallState {
    private val state = MutableStateFlow<AppInstallEvent?>(null)
    val event: StateFlow<AppInstallEvent?> = state.asStateFlow()
    private var session: Int? = null
    private var cold = true

    @Synchronized fun begin(): Boolean {
        if (state.value is AppInstallEvent.Installing || state.value is AppInstallEvent.PendingUserAction) return false
        cold = false
        session = null
        state.value = AppInstallEvent.Installing
        return true
    }

    @Synchronized fun bind(id: Int) { session = id }

    @Synchronized fun fallback() {
        session = null
        state.value = null
    }

    @Synchronized fun failConfirmation(pending: AppInstallEvent.PendingUserAction): Int? {
        if (state.value !== pending) return null
        state.value = AppInstallEvent.Failed("无法拉起系统安装确认页，请重试")
        return session
    }

    @Synchronized fun receive(id: Int, next: AppInstallEvent): Boolean {
        if (id < 0 || (!cold && session != id)) return false
        cold = false
        if (state.value is AppInstallEvent.Success || state.value is AppInstallEvent.Failed) return false
        session = id
        state.value = next
        return true
    }
}

internal val AppInstallBus = InstallState()

/** Explicit, non-exported target of the mutable PackageInstaller status sender. */
class AppInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val id = intent.getIntExtra(SESSION, -1)
        if (id < 0 || intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, id) != id) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val event = when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmation = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                    }
                }.getOrNull()
                if (confirmation == null) AppInstallEvent.Failed("系统未提供安装确认页，请重试")
                else AppInstallEvent.PendingUserAction(confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> AppInstallEvent.Success
            PackageInstaller.STATUS_FAILURE_ABORTED -> AppInstallEvent.Failed("已取消安装")
            PackageInstaller.STATUS_FAILURE_STORAGE -> AppInstallEvent.Failed("存储空间不足，无法安装更新")
            PackageInstaller.STATUS_FAILURE_CONFLICT,
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> AppInstallEvent.Failed("安装包与当前版本不兼容")
            else -> AppInstallEvent.Failed("安装未完成，请重试")
        }
        if (!AppInstallBus.receive(id, event)) return
        if (event is AppInstallEvent.PendingUserAction) {
            // Background launches can be silently blocked; also offer the same intent from the UI.
            runCatching { context.startActivity(event.confirmation) }
        } else if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            runCatching { context.packageManager.packageInstaller.abandonSession(id) }
        }
    }

    companion object {
        const val ACTION = "com.wisp.app.INSTALL_STATUS"
        const val SESSION = "com.wisp.app.INSTALL_SESSION"
    }
}
