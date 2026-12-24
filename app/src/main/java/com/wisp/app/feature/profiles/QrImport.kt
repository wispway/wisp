package com.wisp.app.feature.profiles

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.wisp.app.data.Redactor
import com.wisp.app.data.hostOfUrl
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.LaterButton
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.PrimaryButton
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetHint
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispType
import com.wisp.core.parse.ProfileParser
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

/**
 * The two-step flow shared by QR scanning, gallery picking, pasting and files (PRD §3.3 C):
 * recognise locally → show the kind and a redacted summary → only fetch/save after confirmation.
 * Unknown text is never opened as a URL; an http(s) link is only ever treated as a subscription.
 */
internal sealed interface PreviewPlan {
    val sourceTitle: String
    val typeTitle: String
    val summary: String
    val name: String?
    val confirmLabel: String

    data class Subscription(
        override val sourceTitle: String,
        override val typeTitle: String,
        override val summary: String,
        override val name: String?,
        val rawUrl: String,
    ) : PreviewPlan {
        override val confirmLabel: String get() = "确认并下载"
    }

    data class Content(
        override val sourceTitle: String,
        override val typeTitle: String,
        override val summary: String,
        val text: String,
        override val name: String? = null,
    ) : PreviewPlan {
        override val confirmLabel: String get() = "确认导入"
    }

    data class Invalid(
        override val sourceTitle: String,
        override val typeTitle: String,
        override val summary: String,
    ) : PreviewPlan {
        override val name: String? get() = null
        override val confirmLabel: String get() = ""
    }
}

/** Pure classification of scanned/picked/pasted text; free of Android UI types so JVM tests can cover it. */
internal object ImportRecognizer {
    private val httpUrl = Regex("""^https?://[^\s]+$""", RegexOption.IGNORE_CASE)
    private val shareScheme = Regex("""^(vmess|vless|trojan|ss|hysteria2|hy2|tuic)://""", RegexOption.IGNORE_CASE)

    fun plan(sourceTitle: String, raw: String, name: String? = null): PreviewPlan {
        val text = raw.trim().removePrefix("\uFEFF").trim()
        if (text.isEmpty()) {
            return PreviewPlan.Invalid(sourceTitle, "未识别到内容", "内容为空，没有可导入的信息。")
        }
        if (httpUrl.matches(text)) {
            val scheme = text.substringBefore("://").lowercase()
            val host = hostOfUrl(text) ?: "订阅"
            return PreviewPlan.Subscription(
                sourceTitle = sourceTitle,
                typeTitle = host,
                summary = "$scheme://$host · 仅显示域名，路径与令牌已隐藏",
                name = name,
                rawUrl = text,
            )
        }
        if (!text.contains("://") && looksLikeBase64(text)) {
            val decoded = decodeBase64(text)
            if (decoded != null && decoded.contains("://")) {
                val lines = decoded.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
                val known = lines.count { shareScheme.containsMatchIn(it) }
                if (known > 0) {
                    return PreviewPlan.Content(
                        sourceTitle = sourceTitle,
                        typeTitle = if (known == 1) "分享链接" else "分享链接 · $known 条",
                        summary = "Base64 解码后得到 ${lines.size} 行，仅在本机解析。",
                        text = decoded,
                        name = name,
                    )
                }
            }
            return PreviewPlan.Invalid(sourceTitle, "无法识别的文本", "不是支持的分享链接、Clash YAML、Wisp JSON 或订阅地址。")
        }
        return when (ProfileParser.detect(text)) {
            ProfileParser.Format.WISP_JSON -> PreviewPlan.Content(
                sourceTitle = sourceTitle,
                typeTitle = "Wisp JSON",
                summary = "Wisp 导出的完整配置副本，共 ${text.length} 个字符；不含原订阅地址。",
                text = text,
                name = name,
            )
            ProfileParser.Format.CLASH_YAML -> {
                val entries = text.lineSequence().count {
                    val line = it.trimStart()
                    line.startsWith("- {") || line.startsWith("- name:")
                }
                PreviewPlan.Content(
                    sourceTitle = sourceTitle,
                    typeTitle = if (entries > 0) "Clash YAML · 约 $entries 个条目" else "Clash YAML",
                    summary = "Clash 配置文本，仅在本机解析；导入时会自动补全默认代理组与兜底规则。",
                    text = text,
                    name = name,
                )
            }
            ProfileParser.Format.SHARE_LINKS -> {
                val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
                val known = lines.count { shareScheme.containsMatchIn(it) }
                if (known == 0) {
                    PreviewPlan.Invalid(sourceTitle, "无法识别的文本", "不是支持的分享链接、Clash YAML、Wisp JSON 或订阅地址。")
                } else {
                    PreviewPlan.Content(
                        sourceTitle = sourceTitle,
                        typeTitle = if (known == 1) "分享链接" else "分享链接 · $known 条",
                        summary = "仅在本机解析，凭据不会显示或上传；确认后保存到应用私有目录。",
                        text = text,
                        name = name,
                    )
                }
            }
        }
    }

    private fun looksLikeBase64(s: String): Boolean =
        s.length >= 16 && s.all {
            it.isWhitespace() || it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' || it == '-' || it == '_'
        }

    private fun decodeBase64(s: String): String? {
        val cleaned = s.filterNot { it.isWhitespace() }
        val padded = cleaned + "=".repeat((4 - cleaned.length % 4) % 4)
        val bytes = try {
            java.util.Base64.getDecoder().decode(padded)
        } catch (_: IllegalArgumentException) {
            try {
                java.util.Base64.getUrlDecoder().decode(padded)
            } catch (_: IllegalArgumentException) {
                return null
            }
        }
        return String(bytes, Charsets.UTF_8)
    }

    /** Redacted, length-limited preview text (never shows share-link credentials or URL paths). */
    fun safeSummary(raw: String, maxLines: Int = 3): String {
        val text = Redactor.sanitize(raw)
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.take(maxLines).toList()
        return if (lines.isEmpty()) "（空）" else lines.joinToString("\n").take(400)
    }
}

/** Launchers returned to the Profiles page; all entry points go through [rememberQrFlow]'s callbacks. */
internal class QrFlow(
    val launchScan: () -> Unit,
    val launchPhoto: () -> Unit,
    val launchPaste: () -> Unit,
)

/**
 * Wires the on-demand CAMERA permission, the system photo picker and the local scan dialog.
 * [onPlan] receives the recognised text after local decoding; it must only show a redacted preview.
 * A camera permission denial never blocks import: the fallback sheet offers photo picking and paste.
 */
@Composable
internal fun rememberQrFlow(
    sheets: SheetController,
    onToast: (String) -> Unit,
    onPlan: (sourceTitle: String, raw: String, name: String?) -> Unit,
): QrFlow {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showCamera by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch {
                val text = QrDecoder.decodeUri(context, uri)
                if (text.isNullOrBlank()) onToast("未在图片中识别到二维码")
                else onPlan("识别图片", text, null)
            }
        }
    }

    fun openFallback(note: String) {
        sheets.open(SheetSpec("import-scan-fallback") { ctl ->
            ScanFallbackSheet(
                controller = ctl,
                note = note,
                onPickPhoto = { ctl.close(); runCatching { picker.launchPhoto() }.onFailure { onToast("无法打开图片选择器") } },
                onPaste = { ctl.close(); openPaste(sheets, onPlan) },
            )
        })
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            showCamera = true
        } else {
            openFallback("未授予相机权限。仍可从相册选图，或粘贴链接与内容导入。")
        }
    }

    fun launchScan() {
        if (showCamera) return
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            showCamera = true
        } else {
            runCatching { permissionLauncher.launch(Manifest.permission.CAMERA) }.onFailure {
                openFallback("此设备无法申请相机权限。仍可从相册选图，或粘贴链接与内容导入。")
            }
        }
    }

    if (showCamera) {
        ScanDialog(
            onDismiss = { showCamera = false },
            onHit = { raw ->
                showCamera = false
                onPlan("扫码结果", raw, null)
            },
            onPhoto = { showCamera = false; runCatching { picker.launchPhoto() }.onFailure { onToast("无法打开图片选择器") } },
            onPaste = { showCamera = false; openPaste(sheets, onPlan) },
        )
    }

    return QrFlow(
        launchScan = { launchScan() },
        launchPhoto = { runCatching { picker.launchPhoto() }.onFailure { onToast("无法打开图片选择器") } },
        launchPaste = { openPaste(sheets, onPlan) },
    )
}

private fun androidx.activity.result.ActivityResultLauncher<PickVisualMediaRequest>.launchPhoto() {
    launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
}

private fun openPaste(sheets: SheetController, onPlan: (String, String, String?) -> Unit) {
    sheets.open(SheetSpec("import-paste") { ctl ->
        PasteSheet(ctl, title = "从剪贴板导入", confirmLabel = "下一步") { text, name ->
            ctl.close()
            onPlan("剪贴板", text, name)
        }
    })
}

/** Shown when the camera is unavailable or denied: photo or paste, never auto-opens URLs. */
@Composable
private fun ScanFallbackSheet(
    controller: SheetController,
    note: String,
    onPickPhoto: () -> Unit,
    onPaste: () -> Unit,
) {
    val c = LocalWispColors.current
    SheetHeader(title = "无法使用相机", controller = controller)
    SheetPanel {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp)) {
            Text("可用其他方式导入", style = WispType.bodyStrong, color = c.ink)
            Spacer(Modifier.height(6.dp))
            Text(note, style = WispType.label, color = c.mid, lineHeight = 22.sp)
        }
    }
    PrimaryButton(
        text = "从图片识别二维码",
        onClick = onPickPhoto,
        modifier = Modifier.padding(top = 14.dp),
    )
    LaterButton(text = "粘贴内容或订阅地址", onClick = onPaste)
    SheetHint("二维码与图片只在本机识别，不会上传，也不会保存原图。")
}

/** Camera resources owned by one scan dialog; released as soon as a code is hit or the dialog exits. */
private class ScanBinding {
    var provider: ProcessCameraProvider? = null
    @Volatile var released = false

    fun release() {
        released = true
        runCatching { provider?.unbindAll() }
        provider = null
    }
}

/**
 * Full-screen camera sheet. CameraX is bound only while this dialog is on screen: the preview and
 * the analyzer are unbound on hit, on close and on dispose, so nothing keeps running in background.
 */
@Composable
private fun ScanDialog(
    onDismiss: () -> Unit,
    onHit: (String) -> Unit,
    onPhoto: () -> Unit,
    onPaste: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val binding = remember { ScanBinding() }
    val analyzerExecutor = remember { Executors.newSingleThreadExecutor() }
    var errorText by remember { mutableStateOf<String?>(null) }

    fun closeCamera() {
        binding.release()
    }

    BackHandler(onBack = {
        closeCamera()
        onDismiss()
    })
    DisposableEffect(Unit) {
        onDispose {
            binding.release()
            runCatching { analyzerExecutor.shutdown() }
        }
    }

    Dialog(
        onDismissRequest = {
            closeCamera()
            onDismiss()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            if (errorText == null) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        val previewView = PreviewView(ctx).apply {
                            scaleType = PreviewView.ScaleType.FILL_CENTER
                            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                        }
                        val mainExecutor = ContextCompat.getMainExecutor(ctx)
                        val future = ProcessCameraProvider.getInstance(ctx)
                        future.addListener({
                            if (binding.released) return@addListener
                            try {
                                val provider = future.get()
                                val selector = when {
                                    provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) -> CameraSelector.DEFAULT_BACK_CAMERA
                                    provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) -> CameraSelector.DEFAULT_FRONT_CAMERA
                                    else -> throw IllegalStateException("没有可用相机")
                                }
                                val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                                val analysis = ImageAnalysis.Builder()
                                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                    .build()
                                analysis.setAnalyzer(
                                    analyzerExecutor,
                                    QrAnalyzer(onHit = { raw ->
                                        mainExecutor.execute {
                                            if (binding.released) return@execute
                                            binding.release()
                                            onHit(raw)
                                        }
                                    }),
                                )
                                provider.unbindAll()
                                provider.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
                                binding.provider = provider
                            } catch (t: Throwable) {
                                binding.release()
                                errorText = "无法启动相机：${t.message ?: "未知错误"}"
                            }
                        }, mainExecutor)
                        previewView
                    },
                )
            }
            // top bar overlay (dark scrim keeps the controls legible over a bright preview)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconTool(WispIcons.Close, "关闭扫码", onClick = { closeCamera(); onDismiss() }, tint = Color.White)
                Spacer(Modifier.weight(1f))
                Text("扫描二维码", style = WispType.bodyStrong, color = Color.White)
                Spacer(Modifier.weight(1f))
                Spacer(Modifier.width(48.dp))
            }
            if (errorText == null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(240.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(Color.White.copy(alpha = 0.06f)),
                )
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.62f))
                        .navigationBarsPadding()
                        .padding(horizontal = 32.dp, vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        "将订阅二维码或分享链接二维码放入框内，识别只在本机进行",
                        style = WispType.label,
                        color = Color.White.copy(alpha = 0.92f),
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                CameraFallbackOverlay(
                    message = errorText ?: "",
                    onPhoto = onPhoto,
                    onPaste = onPaste,
                    modifier = Modifier.align(Alignment.Center).padding(horizontal = 24.dp),
                )
            }
        }
    }
}

@Composable
private fun CameraFallbackOverlay(
    message: String,
    onPhoto: () -> Unit,
    onPaste: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalWispColors.current
    Column(modifier = modifier.fillMaxWidth()) {
        Panel(padding = PaddingValues(0.dp)) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp)) {
                Text("扫码暂不可用", style = WispType.bodyStrong, color = c.ink)
                Spacer(Modifier.height(6.dp))
                Text(message, style = WispType.label, color = c.mid, lineHeight = 22.sp)
            }
        }
        PrimaryButton(text = "从图片识别二维码", onClick = onPhoto, modifier = Modifier.padding(top = 14.dp))
        LaterButton(text = "粘贴内容或订阅地址", onClick = onPaste)
    }
}
