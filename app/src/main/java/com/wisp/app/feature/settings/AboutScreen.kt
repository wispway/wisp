package com.wisp.app.feature.settings

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wisp.app.AppGraph
import com.wisp.app.BuildConfig
import com.wisp.app.R
import com.wisp.app.data.UpdateCheckResult
import com.wisp.app.data.UpdateDownloadResult
import com.wisp.app.data.UpdateReleaseInfo
import com.wisp.app.service.formatBytes
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.PrimaryButton
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.RowSymbol
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.SmallSpinner
import com.wisp.app.ui.StatusDot
import com.wisp.app.ui.StatusPill
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispLazyPage
import com.wisp.app.ui.WispPage
import com.wisp.app.ui.WispRow
import com.wisp.app.ui.WispType
import kotlinx.coroutines.launch
import java.io.File

private const val WISP_GITHUB_URL = "https://github.com/wispway/wisp"

@Composable
internal fun AboutScreen(
    graph: AppGraph,
    sheets: SheetController,
    onBack: () -> Unit,
) {
    val c = LocalWispColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showLicense by rememberSaveable { mutableStateOf(false) }
    var checkingUpdate by remember { mutableStateOf(false) }
    var upToDate by remember { mutableStateOf(false) }
    var availableRelease by remember { mutableStateOf<UpdateReleaseInfo?>(null) }

    if (showLicense) {
        LicenseScreen { showLicense = false }
        return
    }
    BackHandler(onBack = onBack)

    fun checkUpdate() {
        if (checkingUpdate) return
        checkingUpdate = true
        upToDate = false
        scope.launch {
            val res = graph.updater.checkLatest(BuildConfig.VERSION_NAME)
            checkingUpdate = false
            when (res) {
                is UpdateCheckResult.UpToDate -> {
                    upToDate = true
                    availableRelease = null
                }
                is UpdateCheckResult.Available -> {
                    upToDate = false
                    availableRelease = res.release
                    sheets.open(SheetSpec("app-update-${res.release.tag}") { ctl ->
                        AppUpdateSheet(graph = graph, release = res.release, controller = ctl)
                    })
                }
                is UpdateCheckResult.Error -> {
                    Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    WispPage(
        title = "关于",
        onBack = onBack,
        backgroundTint = true,
    ) {
        // Editorial Surge-grade brand centerpiece card
        Panel(padding = PaddingValues(0.dp)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 22.dp, vertical = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val iconShape = RoundedCornerShape(22.dp)
                Box(
                    modifier = Modifier
                        .size(84.dp)
                        .shadow(14.dp, iconShape, ambientColor = c.accent.copy(alpha = 0.4f), spotColor = c.accent.copy(alpha = 0.4f))
                        .clip(iconShape)
                        .background(
                            Brush.linearGradient(
                                listOf(Color(0xFF42A1FF), Color(0xFF0A6CFF), Color(0xFF0648B8)),
                            ),
                        )
                        .border(0.8.dp, Color.White.copy(alpha = 0.28f), iconShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painter = painterResource(R.drawable.ic_launcher_foreground),
                        contentDescription = null,
                        modifier = Modifier.size(84.dp).scale(1.26f),
                    )
                }
                Spacer(Modifier.height(16.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Text(
                        "Wisp",
                        style = WispType.title.copy(fontSize = 26.sp),
                        color = c.ink,
                    )
                    Spacer(Modifier.width(8.dp))
                    StatusPill(text = "v${BuildConfig.VERSION_NAME}", tone = StatusTone.ACCENT)
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "清晰、可控的现代网络代理工具",
                    style = WispType.label,
                    color = c.mid,
                    textAlign = TextAlign.Center,
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        // Ordered cleanly: in-place updater (clean tap row, no chevron/capsule) -> license -> GitHub anchor at bottom
        Panel(padding = PaddingValues(0.dp)) {
            WispRow(
                title = "检查更新",
                value = when {
                    checkingUpdate -> "检查中"
                    availableRelease != null -> "发现新版本 v${availableRelease!!.versionName}"
                    upToDate -> "已是最新"
                    else -> null
                },
                valueColor = if (availableRelease != null) c.accent else c.mid,
                leading = { RowSymbol(WispIcons.Refresh, tint = c.mid) },
                chevron = false,
                trailing = if (checkingUpdate) {
                    { SmallSpinner(size = 16.dp) }
                } else null,
                onClick = ::checkUpdate,
            )
            InsetDivider(start = 56.dp)
            WispRow(
                title = "开源许可",
                value = "GPL-3.0",
                leading = { RowSymbol(WispIcons.Shield, tint = c.mid) },
                onClick = { showLicense = true },
            )
            InsetDivider(start = 56.dp)
            WispRow(
                title = "开源仓库",
                leading = {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(if (c.dark) Color.White.copy(alpha = 0.10f) else Color(0xFF0D1017).copy(alpha = 0.06f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            WispIcons.GitHub,
                            contentDescription = "GitHub",
                            tint = c.ink,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                },
                chevron = false,
                onClick = {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(WISP_GITHUB_URL))
                    runCatching { context.startActivity(intent) }
                        .onFailure { Toast.makeText(context, "未找到可用的浏览器应用", Toast.LENGTH_SHORT).show() }
                },
            )
        }
    }
}

@Composable
private fun AppUpdateSheet(
    graph: AppGraph,
    release: UpdateReleaseInfo,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var downloadedBytes by remember { mutableLongStateOf(0L) }
    var totalBytes by remember { mutableLongStateOf(release.apkSizeBytes) }
    var readyFile by remember { mutableStateOf<File?>(null) }
    var canInstall by remember { mutableStateOf(graph.updater.canRequestInstall()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { canInstall = graph.updater.canRequestInstall() }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    SheetHeader(
        title = "发现新版本 v${release.versionName}",
        subtitle = "当前 v${BuildConfig.VERSION_NAME} · 来自 GitHub Releases",
        controller = controller,
    )

    if (release.notes.isNotBlank()) {
        SheetPanel {
            Text(
                text = release.notes.take(1200),
                style = WispType.label,
                color = c.ink,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            )
        }
        Spacer(Modifier.height(12.dp))
    }

    if (downloading) {
        SheetPanel {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("正在下载安装包并校验签名…", style = WispType.label, color = c.ink, modifier = Modifier.weight(1f))
                    Text(
                        if (totalBytes > 0L) "${formatBytes(downloadedBytes)} / ${formatBytes(totalBytes)}"
                        else formatBytes(downloadedBytes),
                        style = WispType.caption,
                        color = c.mid,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Box(
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(c.track),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(progress.coerceIn(0.02f, 1f))
                            .fillMaxHeight()
                            .background(c.accent),
                    )
                }
            }
        }
    } else if (readyFile != null) {
        SheetPanel {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusDot(tone = StatusTone.SUCCESS, size = 7.dp)
                Spacer(Modifier.width(9.dp))
                Text(
                    "已校验 SHA-256、包名、版本与签名，可覆盖安装",
                    style = WispType.caption,
                    color = c.success,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        PrimaryButton(
            text = if (canInstall) "立即安装更新" else "允许安装应用",
            onClick = {
                val file = readyFile ?: return@PrimaryButton
                if (!graph.updater.canRequestInstall()) {
                    if (!graph.updater.openInstallPermissionSettings()) {
                        Toast.makeText(context, "请在系统设置中允许 Wisp 安装应用", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    if (!graph.updater.launchInstall(file)) {
                        Toast.makeText(context, "无法拉起系统安装器", Toast.LENGTH_SHORT).show()
                    }
                }
            },
        )
    } else {
        if (errorMsg != null) {
            SheetPanel {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusDot(tone = StatusTone.WARN, size = 7.dp)
                    Spacer(Modifier.width(9.dp))
                    Text(errorMsg!!, style = WispType.caption, color = c.warn, modifier = Modifier.weight(1f))
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        val sizeSuffix = if (release.apkSizeBytes > 0L) "（${formatBytes(release.apkSizeBytes)}）" else ""
        PrimaryButton(
            text = if (release.apkUrl != null) "下载并更新$sizeSuffix" else "前往 GitHub 下载",
            onClick = {
                if (release.apkUrl == null) {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.htmlUrl))) }
                    return@PrimaryButton
                }
                downloading = true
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
            },
        )
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.Center) {
            RowAction("在浏览器中查看 Release", color = c.mid, onClick = {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.htmlUrl))) }
            })
        }
    }
}

@Composable
private fun LicenseScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val paragraphs = remember {
        checkNotNull(BuildConfig::class.java.getResourceAsStream("/wisp-license.txt"))
            .bufferedReader().use { it.readText() }.replace("\r\n", "\n").trim().split("\n\n")
    }
    WispLazyPage(title = "开源许可", onBack = onBack) {
        items(paragraphs.size) { index ->
            Text(
                paragraphs[index].trim().replace(Regex("\\s+"), " "),
                style = if (index == 0) WispType.bodyStrong else WispType.value,
                color = LocalWispColors.current.ink,
                modifier = Modifier.padding(bottom = 12.dp),
            )
        }
    }
}
