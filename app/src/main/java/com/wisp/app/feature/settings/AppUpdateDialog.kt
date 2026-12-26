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
import androidx.compose.runtime.getValue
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
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var downloading by remember(release.tag) { mutableStateOf(false) }
    var progress by remember(release.tag) { mutableFloatStateOf(0f) }
    var downloadedBytes by remember(release.tag) { mutableLongStateOf(0L) }
    var totalBytes by remember(release.tag) { mutableLongStateOf(release.apkSizeBytes) }
    var readyFile by remember(release.tag) { mutableStateOf<File?>(null) }
    var canInstall by remember { mutableStateOf(graph.updater.canRequestInstall()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { canInstall = graph.updater.canRequestInstall() }
    var errorMsg by remember(release.tag) { mutableStateOf<String?>(null) }
    var downloadViaProxy by remember(release.tag) { mutableStateOf<String?>(null) }

    val displayItems = remember(release.notes) {
        AppUpdateLogic.formatDisplayNotes(release.notes, maxItems = 6)
    }

    fun openExternalRelease() {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.htmlUrl))) }
            .onFailure { Toast.makeText(context, "未找到可用的浏览器应用", Toast.LENGTH_SHORT).show() }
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
                        Toast.makeText(context, "无法拉起系统安装器，请重试", Toast.LENGTH_SHORT).show()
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
        val notesBg = if (c.dark) Color.White.copy(alpha = 0.045f) else Color(0xFFF3F6FA)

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
                        text = if (forceUpdate) "重要版本更新" else "发现新版本",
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
                                    text = "需升级",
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

            Spacer(Modifier.height(14.dp))

            // Bounded, sanitized highlights box (never stretches full-screen)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(notesBg)
                    .heightIn(max = 164.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 13.dp, vertical = 11.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                if (displayItems.isEmpty()) {
                    Text(
                        text = if (forceUpdate) "当前版本已不再兼容，请升级至最新版本以继续使用" else "包含体验优化与稳定性改进",
                        style = WispType.caption.copy(fontSize = 13.sp, lineHeight = 19.sp),
                        color = c.mid,
                    )
                } else {
                    displayItems.forEach { item ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Box(
                                modifier = Modifier
                                    .padding(top = 7.dp)
                                    .size(4.5.dp)
                                    .clip(CircleShape)
                                    .background(c.accent.copy(alpha = 0.72f)),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = item,
                                style = WispType.caption.copy(fontSize = 13.sp, lineHeight = 19.sp),
                                color = c.ink,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }

            // Inline progress / ready / error indicator
            if (downloading) {
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (!downloadViaProxy.isNullOrBlank()) "经由代理下载中" else "正在下载",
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusDot(tone = StatusTone.ACCENT, size = 6.dp)
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = "已校验签名与完整性，可覆盖安装",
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
                        text = "下载中…",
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
                                text = "稍后再说",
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
                                text = "前往下载",
                                style = WispType.bodyStrong.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                                color = c.mid,
                            )
                        }
                    }
                    val primaryLabel = when {
                        readyFile != null && canInstall -> "立即安装"
                        readyFile != null -> "允许安装"
                        errorMsg != null -> "重试更新"
                        release.apkUrl != null -> "立即更新"
                        else -> "前往下载"
                    }
                    Box(
                        modifier = Modifier
                            .weight(if (!forceUpdate || errorMsg != null) 1.35f else 1f)
                            .height(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(c.accent)
                            .clickable {
                                val file = readyFile
                                if (file != null) {
                                    if (!graph.updater.canRequestInstall()) {
                                        if (!graph.updater.openInstallPermissionSettings()) {
                                            Toast.makeText(context, "请在系统设置中允许 Wisp 安装应用", Toast.LENGTH_SHORT).show()
                                        }
                                    } else if (!graph.updater.launchInstall(file)) {
                                        Toast.makeText(context, "无法拉起系统安装器", Toast.LENGTH_SHORT).show()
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
