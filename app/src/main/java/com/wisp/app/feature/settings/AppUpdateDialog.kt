package com.wisp.app.feature.settings

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.wisp.app.service.update.AppInstallEvent
import com.wisp.app.service.update.AppInstallBus
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.wisp.app.AppGraph
import com.wisp.app.R
import com.wisp.app.data.AppUpdateLogic
import com.wisp.app.data.UpdateDownloadResult
import com.wisp.app.data.UpdateReleaseInfo
import com.wisp.app.service.formatBytes
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.StatusDot
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.WispType
import kotlinx.coroutines.launch
import java.io.File

/**
 * Compact big-tech centered update dialog (v1.6.1, unified root-hosted & force-update capable in v1.7.0):
 * Shared identically by active background update detection and manual About-page checks.
 * Keeps any active VPN running during forced updates so users can download smoothly via proxy.
 */
@Composable
fun AppUpdateDialog(
    graph: AppGraph,
    release: UpdateReleaseInfo,
    forceUpdate: Boolean,
    onDismiss: () -> Unit,
) {
    val c = LocalWispColors.current
    val s = com.wisp.app.ui.LocalAppStrings.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var downloading by remember(release.tag) { mutableStateOf(false) }
    var progress by remember(release.tag) { mutableFloatStateOf(0f) }
    var downloadedBytes by remember(release.tag) { mutableLongStateOf(0L) }
    var totalBytes by remember(release.tag) { mutableLongStateOf(release.apkSizeBytes) }
    var readyFile by remember(release.tag) { mutableStateOf<File?>(null) }
    var canInstall by remember { mutableStateOf(graph.updater.canRequestInstall()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { canInstall = graph.updater.canRequestInstall() }
    val installEvent by AppInstallBus.event.collectAsStateWithLifecycle()
    var errorMsg by remember(release.tag) { mutableStateOf<String?>(null) }
    var downloadViaProxy by remember(release.tag) { mutableStateOf<String?>(null) }
    val installing = installEvent is AppInstallEvent.Installing
    val pending = installEvent as? AppInstallEvent.PendingUserAction
    LaunchedEffect(installEvent) {
        if (installEvent is AppInstallEvent.Failed) {
            errorMsg = (installEvent as AppInstallEvent.Failed).message
        }
    }

    fun openExternalRelease() {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.htmlUrl))) }
            .onFailure { Toast.makeText(context, s.tr("未找到可用的浏览器应用", "No browser app found"), Toast.LENGTH_SHORT).show() }
    }

    fun startDownload() {
        if (release.apkUrl == null) {
            openExternalRelease()
            return
        }
        downloading = true
        downloadViaProxy = graph.controller.activeProxyForDiagnostics()?.name
        errorMsg = null
        progress = 0f
        downloadedBytes = 0L
        scope.launch {
            val res = graph.updater.downloadAndVerify(release) { dl, total ->
                downloadedBytes = dl
                if (total > 0L) {
                    totalBytes = total
                    progress = (dl.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                }
            }
            downloading = false
            when (res) {
                is UpdateDownloadResult.Ready -> {
                    readyFile = res.apkFile
                    canInstall = graph.updater.canRequestInstall()
                    if (canInstall && !graph.updater.launchInstall(res.apkFile)) {
                        Toast.makeText(context, s.tr("无法拉起系统安装器，请重试", "Could not open system installer; please retry"), Toast.LENGTH_SHORT).show()
                    }
                }
                is UpdateDownloadResult.Error -> {
                    errorMsg = res.message
                }
            }
        }
    }

    val allowDismiss = !downloading && !forceUpdate
    Dialog(
        onDismissRequest = { if (allowDismiss) onDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = allowDismiss,
            dismissOnClickOutside = allowDismiss,
            usePlatformDefaultWidth = false,
        ),
    ) {
        val cardShape = RoundedCornerShape(24.dp)
        val borderColor = if (c.dark) Color.White.copy(alpha = 0.09f) else Color(0xFF0D1017).copy(alpha = 0.06f)

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 28.dp)
                .widthIn(max = 336.dp)
                .shadow(
                    elevation = if (c.dark) 0.dp else 22.dp,
                    shape = cardShape,
                    ambientColor = Color.Black.copy(alpha = 0.14f),
                    spotColor = Color.Black.copy(alpha = 0.16f),
                )
                .clip(cardShape)
                .background(c.sheetCard)
                .border(0.8.dp, borderColor, cardShape)
                .padding(horizontal = 20.dp, vertical = 20.dp),
        ) {
            // Compact brand + version header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val iconShape = RoundedCornerShape(11.dp)
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(iconShape)
                        .background(
                            Brush.linearGradient(
                                listOf(Color(0xFF42A1FF), Color(0xFF0A6CFF), Color(0xFF0648B8)),
                            ),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painter = painterResource(R.drawable.ic_launcher_foreground),
                        contentDescription = null,
                        modifier = Modifier.size(40.dp).scale(1.26f),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = if (forceUpdate) s.tr("重要版本更新", "Required Update") else s.tr("发现新版本", "Update Available"),
                        style = WispType.bodyStrong.copy(fontSize = 17.sp, fontWeight = FontWeight.SemiBold),
                        color = c.ink,
                    )
                    Spacer(Modifier.height(3.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(c.focus)
                                .padding(horizontal = 6.dp, vertical = 1.5.dp),
                        ) {
                            Text(
                                text = "v${release.versionName}",
                                style = WispType.caption.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                                color = c.accent,
                            )
                        }
                        if (forceUpdate) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(c.warnBg)
                                    .padding(horizontal = 6.dp, vertical = 1.5.dp),
                            ) {
                                Text(
                                    text = s.tr("需升级", "Required"),
                                    style = WispType.caption.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                                    color = c.warn,
                                )
                            }
                        }
                        if (release.apkSizeBytes > 0L) {
                            Text(
                                text = formatBytes(release.apkSizeBytes),
                                style = WispType.caption.copy(fontSize = 12.sp),
                                color = c.mid,
                            )
                        }
                    }
                }
            }

            if (forceUpdate) {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = s.tr("当前版本需升级后继续使用", "This version must be updated to continue"),
                    style = WispType.caption.copy(fontSize = 13.sp),
                    color = c.mid,
                )
            }

            // Inline progress / ready / error indicator
            if (downloading) {
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (!downloadViaProxy.isNullOrBlank()) s.tr("经由代理下载中", "Downloading via proxy") else s.tr("正在下载", "Downloading"),
                        style = WispType.caption.copy(fontSize = 12.sp),
                        color = c.mid,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = if (totalBytes > 0L) "${formatBytes(downloadedBytes)} / ${formatBytes(totalBytes)}"
                        else formatBytes(downloadedBytes),
                        style = WispType.caption.copy(fontSize = 12.sp),
                        color = c.mid,
                    )
                }
                Spacer(Modifier.height(7.dp))
                Box(
                    modifier = Modifier.fillMaxWidth().height(5.dp).clip(CircleShape).background(c.track),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(progress.coerceIn(0.02f, 1f))
                            .fillMaxHeight()
                            .background(c.accent),
                    )
                }
            } else if (readyFile != null) {
                Spacer(Modifier.height(12.dp))
                val readyLabel = when (installEvent) {
                    is AppInstallEvent.Installing -> s.tr("正在提交系统安装，请稍候…", "Submitting to system installer…")
                    is AppInstallEvent.PendingUserAction -> s.tr("请在系统弹窗中确认安装", "Confirm installation in system dialog")
                    is AppInstallEvent.Success -> s.tr("更新安装完成", "Update installed")
                    else -> s.tr("已校验签名与完整性，可覆盖安装", "Verified and ready to install")
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusDot(tone = StatusTone.ACCENT, size = 6.dp)
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = readyLabel,
                        style = WispType.caption.copy(fontSize = 12.sp),
                        color = c.accent,
                    )
                }
            } else if (errorMsg != null) {
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusDot(tone = StatusTone.WARN, size = 6.dp)
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = errorMsg!!,
                        style = WispType.caption.copy(fontSize = 12.sp),
                        color = c.warn,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            // Footer: optional dual-button vs forced single/fallback button
            if (downloading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(c.neutralBg),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = s.tr("下载中…", "Downloading…"),
                        style = WispType.bodyStrong.copy(fontSize = 14.sp),
                        color = c.mid,
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (!forceUpdate) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(44.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(c.neutralBg)
                                .clickable(onClick = onDismiss),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = s.skipForNow,
                                style = WispType.bodyStrong.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                                color = c.mid,
                            )
                        }
                    } else if (errorMsg != null) {
                        // Never deadlock a forced update if in-app download fails.
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(44.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(c.neutralBg)
                                .clickable(onClick = ::openExternalRelease),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = s.tr("前往下载", "Download"),
                                style = WispType.bodyStrong.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                                color = c.mid,
                            )
                        }
                    }
                    val primaryLabel = when {
                        installing -> s.tr("正在安装…", "Installing…")
                        pending != null -> s.tr("确认安装", "Confirm")
                        readyFile != null && canInstall -> s.tr("立即安装", "Install Now")
                        readyFile != null -> s.tr("允许安装", "Allow Install")
                        errorMsg != null -> s.tr("重试更新", "Retry")
                        release.apkUrl != null -> s.tr("立即更新", "Update Now")
                        else -> s.tr("前往下载", "Download")
                    }
                    Box(
                        modifier = Modifier
                            .weight(if (!forceUpdate || errorMsg != null) 1.35f else 1f)
                            .height(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(c.accent)
                            .clickable(enabled = !installing) {
                                val file = readyFile
                                errorMsg = null
                                if (pending != null) {
                                    runCatching { context.startActivity(pending.confirmation) }.onFailure {
                                        AppInstallBus.failConfirmation(pending)?.let { id ->
                                            runCatching { context.packageManager.packageInstaller.abandonSession(id) }
                                        }
                                    }
                                } else if (file != null) {
                                    if (!graph.updater.canRequestInstall()) {
                                        if (!graph.updater.openInstallPermissionSettings()) {
                                            Toast.makeText(context, "请在系统设置中允许 Wisp 安装应用", Toast.LENGTH_SHORT).show()
                                        }
                                    } else scope.launch {
                                        if (!graph.updater.launchInstall(file)) {
                                            readyFile = null
                                            errorMsg = "无法拉起系统安装器，请重新下载"
                                        }
                                    }
                                } else {
                                    startDownload()
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = primaryLabel,
                            style = WispType.bodyStrong.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                        )
                    }
                }
            }
        }
    }
}
