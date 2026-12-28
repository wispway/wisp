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
    data object PendingUserAction : AppInstallEvent
    data object Success : AppInstallEvent
    data class Failed(val message: String) : AppInstallEvent
}

object AppInstallBus {
    private val _event = MutableStateFlow<AppInstallEvent?>(null)
    val event: StateFlow<AppInstallEvent?> = _event.asStateFlow()

    fun post(ev: AppInstallEvent?) {
        _event.value = ev
    }

    fun clear() {
        _event.value = null
    }
}

/**
 * Receives `PackageInstaller.Session.commit(...)` status callbacks for self-updates.
 * On stock Android 12+ with `USER_ACTION_NOT_REQUIRED`, self-updates complete directly;
 * on OEM ROMs requiring confirmation, launches `EXTRA_INTENT` seamlessly.
 */
class AppInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                AppInstallBus.post(AppInstallEvent.PendingUserAction)
                val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirmIntent != null) {
                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(confirmIntent) }.onFailure {
                        AppInstallBus.post(AppInstallEvent.Failed("无法拉起系统安装确认页"))
                    }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                AppInstallBus.post(AppInstallEvent.Success)
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                AppInstallBus.post(AppInstallEvent.Failed("已取消安装"))
            }
            else -> {
                val detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                val msg = when (status) {
                    PackageInstaller.STATUS_FAILURE_STORAGE -> "存储空间不足，无法安装更新"
                    PackageInstaller.STATUS_FAILURE_CONFLICT,
                    PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "安装包与当前版本不兼容"
                    else -> detail?.takeIf { it.isNotBlank() }?.let { "安装失败：$it" } ?: "安装未完成，请重试"
                }
                AppInstallBus.post(AppInstallEvent.Failed(msg))
            }
        }
    }
}
