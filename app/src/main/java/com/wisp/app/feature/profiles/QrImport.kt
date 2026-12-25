package com.wisp.app.feature.profiles

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.wisp.app.data.Redactor
import com.wisp.app.data.hostOfUrl
import com.wisp.app.ui.LaterButton
import com.wisp.app.ui.LocalWispAnimationsEnabled
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.Pressable
import com.wisp.app.ui.PrimaryButton
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetHint
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispType
import com.wisp.core.parse.ProfileParser
import com.wisp.core.policy.PolicyBackup
import com.wisp.core.policy.PolicyParseResult
import com.wisp.core.policy.PolicyTransfer
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

/**
 * Unified preview flow shared by QR scanning, gallery picking, pasting, files and system share:
 * classify locally -> show type and redacted summary -> fetch or save only after confirmation.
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

    data class PolicyBackupPlan(
        override val sourceTitle: String,
        override val typeTitle: String,
        override val summary: String,
        val backup: PolicyBackup,
        val rawText: String,
    ) : PreviewPlan {
        override val name: String? get() = null
        override val confirmLabel: String get() = "检查并恢复"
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

/** Pure classification of scanned, picked, pasted or shared text; JVM testable without Android UI. */
internal object ImportRecognizer {
    private val httpUrl = Regex("""^https?://[^\s]+$""", RegexOption.IGNORE_CASE)
    private val shareScheme = Regex("""^(vmess|vless|trojan|ss|hysteria2|hy2|tuic)://""", RegexOption.IGNORE_CASE)

    fun plan(sourceTitle: String, raw: String, name: String? = null): PreviewPlan {
        val text = raw.trim().removePrefix("\uFEFF").trim()
        if (text.isEmpty()) {
            return PreviewPlan.Invalid(sourceTitle, "没有可导入的内容", "内容为空")
        }
        if (httpUrl.matches(text)) {
            val scheme = text.substringBefore("://").lowercase()
            val host = hostOfUrl(text) ?: "订阅"
            return PreviewPlan.Subscription(
                sourceTitle = sourceTitle,
                typeTitle = host,
                summary = "$scheme://$host  路径与令牌已隐藏",
                name = name,
                rawUrl = text,
            )
        }
        if (text.startsWith("{") && text.contains("wisp-policy")) {
            val parsed = PolicyTransfer.parse(text)
            if (parsed is PolicyParseResult.Ok) {
                val b = parsed.backup
                val parts = buildList {
                    val gRules = b.globalRules.orEmpty().size
                    val gApps = b.globalApps.orEmpty().size
                    val pCount = (b.profileSection?.personalRules.orEmpty().size) +
                        (b.profileSection?.appPolicies.orEmpty().size)
                    if (gRules > 0) add("通用规则 $gRules 条")
                    if (gApps > 0) add("应用分流 $gApps 项")
                    if (pCount > 0) add("配置专属 $pCount 项")
                    if (b.adSettings != null) add("广告拦截设置")
                }
                return PreviewPlan.PolicyBackupPlan(
                    sourceTitle = sourceTitle,
                    typeTitle = "个人策略备份",
                    summary = if (parts.isEmpty()) "空白策略备份" else parts.joinToString("  "),
                    backup = b,
                    rawText = text,
                )
            }
        }
        if (!text.contains("://") && looksLikeBase64(text)) {
            val decoded = decodeBase64(text)
            if (decoded != null && decoded.contains("://")) {
                val lines = decoded.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
                val known = lines.count { shareScheme.containsMatchIn(it) }
                if (known > 0) {
                    return PreviewPlan.Content(
                        sourceTitle = sourceTitle,
                        typeTitle = if (known == 1) "节点链接" else "$known 个节点链接",
                        summary = "仅在本机解析，凭据不会显示或上传",
                        text = decoded,
                        name = name,
                    )
                }
            }
            return PreviewPlan.Invalid(sourceTitle, "无法识别该内容", "支持订阅地址、节点链接、配置文件和个人策略备份")
        }
        return when (ProfileParser.detect(text)) {
            ProfileParser.Format.WISP_JSON -> PreviewPlan.Content(
                sourceTitle = sourceTitle,
                typeTitle = "Wisp 配置文件",
                summary = "完整配置副本，不含原订阅地址",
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
                    typeTitle = if (entries > 0) "配置文件 · 约 $entries 个节点" else "配置文件",
                    summary = "仅在本机解析，导入时自动补全默认代理与兜底规则",
                    text = text,
                    name = name,
                )
            }
            ProfileParser.Format.SHARE_LINKS -> {
                val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
                val known = lines.count { shareScheme.containsMatchIn(it) }
                if (known == 0) {
                    PreviewPlan.Invalid(sourceTitle, "无法识别该内容", "支持订阅地址、节点链接、配置文件和个人策略备份")
                } else {
                    PreviewPlan.Content(
                        sourceTitle = sourceTitle,
                        typeTitle = if (known == 1) "节点链接" else "$known 个节点链接",
                        summary = "仅在本机解析，凭据不会显示或上传",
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
                if (text.isNullOrBlank()) onToast("图片中未识别到二维码")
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
            openFallback("未开启相机权限，可从相册选图或粘贴导入")
        }
    }

    fun launchScan() {
        if (showCamera) return
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            showCamera = true
        } else {
            runCatching { permissionLauncher.launch(Manifest.permission.CAMERA) }.onFailure {
                openFallback("此设备无法申请相机权限，可从相册选图或粘贴导入")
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
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
            Text("使用其他方式导入", style = WispType.bodyStrong, color = c.ink)
            Spacer(Modifier.height(6.dp))
            Text(note, style = WispType.label, color = c.mid, lineHeight = 22.sp)
        }
    }
    PrimaryButton(
        text = "从相册识别二维码",
        onClick = onPickPhoto,
        modifier = Modifier.padding(top = 14.dp),
    )
    LaterButton(text = "粘贴链接或内容", onClick = onPaste)
    SheetHint("识别仅在本机完成，不会上传原图")
}

/** Camera resources owned by one scan dialog; released as soon as a code is hit or the dialog exits. */
private class ScanBinding {
    var provider: ProcessCameraProvider? = null
    var camera: Camera? = null
    @Volatile var released = false

    fun release() {
        released = true
        runCatching { camera?.cameraControl?.enableTorch(false) }
        camera = null
        runCatching { provider?.unbindAll() }
        provider = null
    }
}

/**
 * Edge-to-edge full-screen QR scanner (v1.0.0):
 * - Proper edge-to-edge DialogProperties(decorFitsSystemWindows = false) so bottom hints never clip.
 * - Darkened vignette with crisp punched-out scan frame, Wisp-blue corner brackets and gentle sweep.
 * - Direct floating controls for Torch (when hardware supports flash) and Photo Gallery.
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
    val haptic = LocalHapticFeedback.current
    val animsEnabled = LocalWispAnimationsEnabled.current
    val c = LocalWispColors.current
    val binding = remember { ScanBinding() }
    val analyzerExecutor = remember { Executors.newSingleThreadExecutor() }
    var errorText by remember { mutableStateOf<String?>(null) }
    var hasFlash by remember { mutableStateOf(false) }
    var torchOn by remember { mutableStateOf(false) }

    fun closeCamera() {
        torchOn = false
        binding.release()
    }

    BackHandler(onBack = {
        closeCamera()
        onDismiss()
    })
    DisposableEffect(Unit) {
        val activityWindow = (context as? android.app.Activity)?.window
        val prevStatus = @Suppress("DEPRECATION") activityWindow?.statusBarColor
        val prevNav = @Suppress("DEPRECATION") activityWindow?.navigationBarColor
        activityWindow?.let { w ->
            @Suppress("DEPRECATION")
            w.statusBarColor = android.graphics.Color.BLACK
            @Suppress("DEPRECATION")
            w.navigationBarColor = android.graphics.Color.BLACK
            WindowCompat.getInsetsController(w, w.decorView).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            }
        }
        onDispose {
            activityWindow?.let { w ->
                if (prevStatus != null) {
                    @Suppress("DEPRECATION")
                    w.statusBarColor = prevStatus
                }
                if (prevNav != null) {
                    @Suppress("DEPRECATION")
                    w.navigationBarColor = prevNav
                }
                WindowCompat.getInsetsController(w, w.decorView).apply {
                    isAppearanceLightStatusBars = !c.dark
                    isAppearanceLightNavigationBars = !c.dark
                }
            }
            binding.release()
            runCatching { analyzerExecutor.shutdown() }
        }
    }

    Dialog(
        onDismissRequest = {
            closeCamera()
            onDismiss()
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        val dialogView = LocalView.current
        SideEffect {
            dialogWindow?.let { w ->
                WindowCompat.setDecorFitsSystemWindows(w, false)
                w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
                w.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.BLACK))
                @Suppress("DEPRECATION")
                w.statusBarColor = android.graphics.Color.BLACK
                @Suppress("DEPRECATION")
                w.navigationBarColor = android.graphics.Color.BLACK
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                    w.isNavigationBarContrastEnforced = false
                }
                w.setLayout(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                )
                WindowCompat.getInsetsController(w, dialogView).apply {
                    isAppearanceLightStatusBars = false
                    isAppearanceLightNavigationBars = false
                }
            }
        }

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
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            binding.release()
                                            onHit(raw)
                                        }
                                    }),
                                )
                                provider.unbindAll()
                                val cam = provider.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
                                binding.provider = provider
                                binding.camera = cam
                                hasFlash = cam.cameraInfo.hasFlashUnit()
                            } catch (t: Throwable) {
                                binding.release()
                                errorText = "无法打开相机（${t.message ?: "未知原因"}）"
                            }
                        }, mainExecutor)
                        previewView
                    },
                )

                ScannerReticleOverlay(animsEnabled = animsEnabled)
            }

            // Floating translucent top header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Pressable(
                    onClick = { closeCamera(); onDismiss() },
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.42f))
                        .border(0.5.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                        .semantics { contentDescription = "关闭扫码" },
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(WispIcons.Close, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                    }
                }
                Spacer(Modifier.weight(1f))
                Text(
                    "扫描二维码",
                    style = WispType.bodyStrong.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                )
                Spacer(Modifier.weight(1f))
                Spacer(Modifier.width(40.dp))
            }

            if (errorText == null) {
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(start = 24.dp, end = 24.dp, bottom = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        "对准二维码自动识别",
                        style = WispType.label.copy(fontSize = 14.sp),
                        color = Color.White.copy(alpha = 0.90f),
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                    )
                    Spacer(Modifier.height(22.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (hasFlash) {
                            ScannerToolButton(
                                icon = WispIcons.Torch,
                                label = if (torchOn) "关闭照明" else "手电筒",
                                active = torchOn,
                                onClick = {
                                    val next = !torchOn
                                    runCatching { binding.camera?.cameraControl?.enableTorch(next) }
                                    torchOn = next
                                },
                            )
                        }
                        ScannerToolButton(
                            icon = WispIcons.Photo,
                            label = "相册",
                            active = false,
                            onClick = {
                                closeCamera()
                                onPhoto()
                            },
                        )
                    }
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
private fun ScannerToolButton(
    icon: ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    val accent = Color(0xFF3B8CFF)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Pressable(
            onClick = onClick,
            modifier = Modifier
                .size(54.dp)
                .clip(CircleShape)
                .background(if (active) accent.copy(alpha = 0.28f) else Color.Black.copy(alpha = 0.48f))
                .border(
                    width = if (active) 1.dp else 0.6.dp,
                    color = if (active) accent else Color.White.copy(alpha = 0.22f),
                    shape = CircleShape,
                )
                .semantics { contentDescription = label },
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = if (active) accent else Color.White,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            label,
            style = WispType.caption.copy(fontSize = 12.sp),
            color = Color.White.copy(alpha = 0.86f),
            maxLines = 1,
        )
    }
}

@Composable
private fun ScannerReticleOverlay(animsEnabled: Boolean) {
    val sweep = if (animsEnabled) {
        val transition = rememberInfiniteTransition(label = "qrSweep")
        val progress by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "qrSweepLine",
        )
        progress
    } else {
        -1f
    }

    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen),
    ) {
        val frameSide = minOf(size.width * 0.68f, 256.dp.toPx())
        val left = (size.width - frameSide) / 2f
        val top = (size.height - frameSide) * 0.42f
        val corner = 24.dp.toPx()

        // Smooth dimmed surround with crisp punched-out scan aperture
        drawRect(color = Color.Black.copy(alpha = 0.56f))
        drawRoundRect(
            color = Color.Transparent,
            topLeft = Offset(left, top),
            size = Size(frameSide, frameSide),
            cornerRadius = CornerRadius(corner, corner),
            blendMode = BlendMode.Clear,
        )

        // Subtle inner hairline frame
        drawRoundRect(
            color = Color.White.copy(alpha = 0.22f),
            topLeft = Offset(left, top),
            size = Size(frameSide, frameSide),
            cornerRadius = CornerRadius(corner, corner),
            style = Stroke(width = 0.75.dp.toPx()),
        )

        // Four crisp Wisp-blue corner brackets
        val bracketColor = Color(0xFF3B8CFF)
        val strokeW = 3.dp.toPx()
        val leg = 26.dp.toPx()
        val r = corner
        val right = left + frameSide
        val bottom = top + frameSide
        val stroke = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round)

        fun cornerPath(block: Path.() -> Unit) = Path().apply(block)
        // Top-left
        drawPath(
            cornerPath {
                moveTo(left, top + r + leg)
                lineTo(left, top + r)
                quadraticTo(left, top, left + r, top)
                lineTo(left + r + leg, top)
            },
            color = bracketColor,
            style = stroke,
        )
        // Top-right
        drawPath(
            cornerPath {
                moveTo(right - r - leg, top)
                lineTo(right - r, top)
                quadraticTo(right, top, right, top + r)
                lineTo(right, top + r + leg)
            },
            color = bracketColor,
            style = stroke,
        )
        // Bottom-left
        drawPath(
            cornerPath {
                moveTo(left, bottom - r - leg)
                lineTo(left, bottom - r)
                quadraticTo(left, bottom, left + r, bottom)
                lineTo(left + r + leg, bottom)
            },
            color = bracketColor,
            style = stroke,
        )
        // Bottom-right
        drawPath(
            cornerPath {
                moveTo(right - r - leg, bottom)
                lineTo(right - r, bottom)
                quadraticTo(right, bottom, right, bottom - r)
                lineTo(right, bottom - r - leg)
            },
            color = bracketColor,
            style = stroke,
        )

        // Subtle animated scan beam inside the aperture
        if (sweep >= 0f) {
            val inset = 16.dp.toPx()
            val y = top + inset + (frameSide - inset * 2f) * sweep
            val beamAlpha = when {
                sweep < 0.12f -> sweep / 0.12f
                sweep > 0.88f -> (1f - sweep) / 0.12f
                else -> 1f
            }
            drawLine(
                brush = Brush.horizontalGradient(
                    colors = listOf(
                        Color.Transparent,
                        bracketColor.copy(alpha = 0.78f * beamAlpha),
                        Color.Transparent,
                    ),
                    startX = left + inset,
                    endX = right - inset,
                ),
                start = Offset(left + inset, y),
                end = Offset(right - inset, y),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round,
            )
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
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                Text("扫码暂不可用", style = WispType.bodyStrong, color = c.ink)
                Spacer(Modifier.height(6.dp))
                Text(message, style = WispType.label, color = c.mid, lineHeight = 22.sp)
            }
        }
        PrimaryButton(text = "从相册识别二维码", onClick = onPhoto, modifier = Modifier.padding(top = 14.dp))
        LaterButton(text = "粘贴链接或内容", onClick = onPaste)
    }
}
