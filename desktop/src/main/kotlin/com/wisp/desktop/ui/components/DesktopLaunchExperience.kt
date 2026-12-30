package com.wisp.desktop.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.AltRoute
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.WindowScope
import com.wisp.desktop.cloud.DesktopAuthProvider
import com.wisp.desktop.cloud.DesktopCloudResult
import com.wisp.desktop.cloud.DesktopCloudService
import com.wisp.desktop.runtime.DesktopAppGraph
import com.wisp.desktop.runtime.DesktopUpdateChecker
import com.wisp.desktop.ui.dialogs.registrationConfig
import com.wisp.desktop.ui.theme.LocalDesktopColors
import com.wisp.desktop.ui.theme.LocalDesktopStrings
import com.wisp.desktop.ui.theme.WispDesktopType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.net.URI
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal enum class DesktopWelcomeKind {
    FIRST_LAUNCH,
    POST_UPDATE,
}

internal enum class DesktopFirstLaunchStep {
    QUICK_IMPORT,
    SIGN_IN,
    REGISTER,
}

internal fun resolveDesktopWelcomeKind(
    lastSeenWelcomeVersion: String?,
    currentVersion: String = DesktopUpdateChecker.CURRENT_VERSION,
    signedIn: Boolean = false,
): DesktopWelcomeKind? = when {
    lastSeenWelcomeVersion == currentVersion -> null
    !signedIn && lastSeenWelcomeVersion.isNullOrBlank() -> DesktopWelcomeKind.FIRST_LAUNCH
    else -> DesktopWelcomeKind.POST_UPDATE
}

/**
 * Daily-launch subtle theme-matched curtain shown briefly (~220ms) while stores hydrate.
 */
@Composable
fun DesktopLaunchCurtain() {
    val c = LocalDesktopColors.current
    val inf = rememberInfiniteTransition()
    val pulse by inf.animateFloat(
        initialValue = 0.95f,
        targetValue = 1.03f,
        animationSpec = infiniteRepeatable(tween(1100, easing = FastOutSlowInEasing), RepeatMode.Reverse),
    )
    val auraAlpha by inf.animateFloat(
        initialValue = 0.14f,
        targetValue = 0.26f,
        animationSpec = infiniteRepeatable(tween(1100, easing = FastOutSlowInEasing), RepeatMode.Reverse),
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.shell)
            .pointerInput(Unit) {
                awaitPointerEventScope { while (true) awaitPointerEvent() }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(220.dp)) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(c.accent.copy(alpha = auraAlpha), Color.Transparent),
                    center = Offset(size.width / 2f, size.height / 2f),
                    radius = size.minDimension / 2f,
                ),
            )
        }
        WispBrandMark(size = 54.dp, modifier = Modifier.scale(pulse))
    }
}

/**
 * Seamless Frame-0 Cobalt Brand Stage shown during async startup on first install / post-update,
 * completely eliminating the white-screen-to-blue flash before DesktopWelcomeOverlay mounts.
 */
@Composable
fun DesktopCobaltPreloadStage() {
    val inf = rememberInfiniteTransition()
    val bloomSpin by inf.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(42000, easing = LinearEasing)),
    )
    val pulse by inf.animateFloat(
        initialValue = 0.96f,
        targetValue = 1.04f,
        animationSpec = infiniteRepeatable(tween(1200, easing = FastOutSlowInEasing), RepeatMode.Reverse),
    )
    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitPointerEventScope { while (true) awaitPointerEvent() }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(
                brush = Brush.linearGradient(
                    colors = listOf(Color(0xFF06132E), Color(0xFF0B3A9E), Color(0xFF146AEF)),
                    start = Offset(0f, 0f),
                    end = Offset(size.width, size.height),
                ),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF56B4FF).copy(alpha = 0.24f), Color.Transparent),
                    center = Offset(size.width * 0.5f, size.height * 0.48f),
                    radius = size.minDimension * 0.46f,
                ),
                center = Offset(size.width * 0.5f, size.height * 0.48f),
                radius = size.minDimension * 0.46f,
            )
            drawSculptedBloomWatermark(
                cx = size.width * 0.5f,
                cy = size.height * 0.5f,
                radius = size.minDimension * 0.34f,
                rotDeg = bloomSpin,
                alpha = 0.085f,
            )
        }
        WispBrandMark(size = 64.dp, modifier = Modifier.scale(pulse))
    }
}

/**
 * Wisp-Original 3-Layer Parallax Fluid Ribbons + Rotating 8-Petal Bloom Sculpture Onboarding:
 * - First launch: Seamless Cobalt Brand Bloom -> 3-layer liquid tide split + Login/Register
 *   (zero subtitle, crafted icon inputs, gradient CTA, centered mode switch below CTA, frosted bottom-right "稍后再说 ›").
 * - Post-update: Same 3-layer fluid silk stage with top-left brand + version badge -> right "更新内容" 2x2 grid.
 */
@Composable
internal fun WindowScope.DesktopWelcomeOverlay(
    kind: DesktopWelcomeKind,
    graph: DesktopAppGraph,
    authScope: CoroutineScope,
    exiting: Boolean,
    skipInitialBloom: Boolean = false,
    onOAuthLogin: ((DesktopAuthProvider) -> Unit)? = null,
    onMinimize: () -> Unit,
    onClose: () -> Unit,
    onFinish: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val s = LocalDesktopStrings.current
    val toast = LocalDesktopToast.current
    val scope = rememberCoroutineScope()

    var bloomActive by remember(kind, skipInitialBloom) {
        mutableStateOf(!skipInitialBloom)
    }
    var step by remember { mutableStateOf(DesktopFirstLaunchStep.QUICK_IMPORT) }
    val isRegister = step == DesktopFirstLaunchStep.REGISTER
    val isImportStep = step == DesktopFirstLaunchStep.QUICK_IMPORT
    var quickImportText by remember { mutableStateOf("") }
    var quickImportError by remember { mutableStateOf<String?>(null) }
    var loginIdentifier by remember { mutableStateOf("") }
    var regUsername by remember { mutableStateOf("") }
    var regEmail by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var inviteCode by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var authConfigAttempt by remember { mutableIntStateOf(0) }
    var bloomPivotTurns by remember { mutableIntStateOf(0) }
    val clipboard = LocalClipboardManager.current

    LaunchedEffect(kind, skipInitialBloom) {
        if (bloomActive) {
            delay(380L)
            bloomActive = false
        }
    }

    val regState = if (kind == DesktopWelcomeKind.FIRST_LAUNCH && !exiting && !isImportStep) {
        registrationConfig(attempt = authConfigAttempt, registering = isRegister) {
            graph.cloudService.fetchAuthConfig()
        }
    } else null
    val invitePolicy = regState?.policy ?: com.wisp.desktop.ui.dialogs.InvitePolicy.Unknown
    val oauthProviders = regState?.providers.orEmpty()

    // Emotional color palette morph: Midnight Cobalt (Login) <-> Luminous Aurora Cyan-Blue (Register)
    val skyTop by animateColorAsState(
        targetValue = when {
            kind == DesktopWelcomeKind.POST_UPDATE -> Color(0xFF071B45)
            isRegister -> Color(0xFF052E61)
            else -> Color(0xFF06132E)
        },
        animationSpec = tween(560, easing = FastOutSlowInEasing),
    )
    val skyMid by animateColorAsState(
        targetValue = when {
            kind == DesktopWelcomeKind.POST_UPDATE -> Color(0xFF0A49C4)
            isRegister -> Color(0xFF006EE6)
            else -> Color(0xFF0B3FA8)
        },
        animationSpec = tween(560, easing = FastOutSlowInEasing),
    )
    val skyBot by animateColorAsState(
        targetValue = when {
            kind == DesktopWelcomeKind.POST_UPDATE -> Color(0xFF288EFF)
            isRegister -> Color(0xFF1CC2E6)
            else -> Color(0xFF1A74F6)
        },
        animationSpec = tween(560, easing = FastOutSlowInEasing),
    )

    // 3-layer staggered spring parallax waves — each ribbon sweeps at its own liquid inertia
    val waveTarget = if (isRegister) 1f else 0f
    val waveBack by animateFloatAsState(waveTarget, spring(dampingRatio = 0.72f, stiffness = 210f))
    val waveMid by animateFloatAsState(waveTarget, spring(dampingRatio = 0.68f, stiffness = 155f))
    val waveFront by animateFloatAsState(waveTarget, spring(dampingRatio = 0.76f, stiffness = 120f))

    val bloomPivotDeg by animateFloatAsState(
        targetValue = bloomPivotTurns * 45f,
        animationSpec = spring(dampingRatio = 0.66f, stiffness = 160f),
    )
    val inf = rememberInfiniteTransition()
    val slowDriftDeg by inf.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(48000, easing = LinearEasing)),
    )

    val splitFraction by animateFloatAsState(
        targetValue = if (bloomActive) 1f else 0.45f,
        animationSpec = tween(540, easing = FastOutSlowInEasing),
    )
    val rightContentAlpha by animateFloatAsState(
        targetValue = if (bloomActive) 0f else 1f,
        animationSpec = tween(360, delayMillis = if (bloomActive) 0 else 150, easing = FastOutSlowInEasing),
    )

    val versionShort = remember {
        DesktopUpdateChecker.CURRENT_VERSION.split('.').take(2).joinToString(".")
    }

    val inputGuard = if (exiting) {
        Modifier.onPreviewKeyEvent { true }.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
            }
        }
    } else Modifier

    fun switchStep(next: DesktopFirstLaunchStep) {
        if (busy || step == next) return
        step = next
        quickImportError = null
        bloomPivotTurns++
    }

    fun toggleMode() {
        switchStep(if (isRegister) DesktopFirstLaunchStep.SIGN_IN else DesktopFirstLaunchStep.REGISTER)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.canvas)
            .then(inputGuard),
    ) {
        // Right Crafted Form / Release Notes Surface
        Box(
            modifier = Modifier
                .fillMaxSize()
                .alpha(rightContentAlpha),
        ) content@{
            // Do not compose clickable/focusable controls under the opaque bloom.
            if (bloomActive || rightContentAlpha <= 0f) return@content
            Row(Modifier.fillMaxSize()) {
                Spacer(Modifier.fillMaxWidth(0.45f))
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(start = 46.dp, end = 44.dp, top = 54.dp, bottom = 26.dp),
                ) {
                    if (kind == DesktopWelcomeKind.FIRST_LAUNCH) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Column(
                                modifier = Modifier
                                    .widthIn(max = 376.dp)
                                    .fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(20.dp),
                            ) {
                                // Kinetic masked vertical title slide (zero subtitle)
                                AnimatedContent(
                                    targetState = step,
                                    transitionSpec = {
                                        val dir = if (targetState.ordinal >= initialState.ordinal) 1 else -1
                                        (fadeIn(tween(240, easing = FastOutSlowInEasing)) +
                                            slideInVertically(tween(280, easing = FastOutSlowInEasing)) { (it * 0.45f * dir).toInt() }) togetherWith
                                            (fadeOut(tween(140)) +
                                                slideOutVertically(tween(200, easing = FastOutSlowInEasing)) { (-it * 0.35f * dir).toInt() })
                                    },
                                    label = "welcome_title",
                                ) { currentStep ->
                                    Text(
                                        text = when (currentStep) {
                                            DesktopFirstLaunchStep.QUICK_IMPORT -> s.quickStartTitle
                                            DesktopFirstLaunchStep.SIGN_IN -> s.welcomeBack
                                            DesktopFirstLaunchStep.REGISTER -> s.createAccount
                                        },
                                        style = WispDesktopType.hero.copy(
                                            fontSize = 30.sp,
                                            fontWeight = FontWeight.Bold,
                                            letterSpacing = (-0.6).sp,
                                        ),
                                        color = c.ink,
                                    )
                                }

                                AnimatedContent(
                                    targetState = step,
                                    transitionSpec = {
                                        val dir = if (targetState.ordinal >= initialState.ordinal) 1 else -1
                                        (fadeIn(tween(260, easing = FastOutSlowInEasing)) +
                                            slideInHorizontally(tween(300, easing = FastOutSlowInEasing)) { (it * 0.09f * dir).toInt() }) togetherWith
                                            (fadeOut(tween(150)) +
                                                slideOutHorizontally(tween(190, easing = FastOutSlowInEasing)) { (-it * 0.07f * dir).toInt() })
                                    },
                                    label = "welcome_fields",
                                ) { currentStep ->
                                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        when (currentStep) {
                                            DesktopFirstLaunchStep.QUICK_IMPORT -> {
                                                CraftedAuthField(
                                                    value = quickImportText,
                                                    onValueChange = { if (!busy) { quickImportText = it; quickImportError = null } },
                                                    placeholder = s.quickStartPlaceholder,
                                                    leadingIcon = Icons.Outlined.Link,
                                                )
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Text(
                                                        text = s.tr("支持 Clash / sing-box 订阅与常见分享链接", "Supports Clash, sing-box URLs & share links"),
                                                        style = WispDesktopType.small,
                                                        color = c.quiet,
                                                    )
                                                    TextActionLink(
                                                        text = s.pasteFromClipboard,
                                                        color = c.accent,
                                                        onClick = {
                                                            if (busy) return@TextActionLink
                                                            val clip = clipboard.getText()?.text?.trim().orEmpty()
                                                            if (clip.isEmpty()) {
                                                                quickImportError = s.tr("剪贴板为空，请先复制订阅链接", "Clipboard is empty")
                                                            } else {
                                                                quickImportText = clip
                                                                quickImportError = null
                                                            }
                                                        },
                                                    )
                                                }
                                                if (!quickImportError.isNullOrBlank()) {
                                                    Text(
                                                        text = quickImportError!!,
                                                        style = WispDesktopType.caption,
                                                        color = c.red,
                                                    )
                                                }
                                            }
                                            DesktopFirstLaunchStep.SIGN_IN -> {
                                                CraftedAuthField(
                                                    value = loginIdentifier,
                                                    onValueChange = { if (!busy) loginIdentifier = it },
                                                    placeholder = s.tr("邮箱或用户名", "Email or username"),
                                                    leadingIcon = Icons.Outlined.PersonOutline,
                                                )
                                                CraftedAuthField(
                                                    value = password,
                                                    onValueChange = { if (!busy) password = it },
                                                    placeholder = s.tr("密码", "Password"),
                                                    leadingIcon = Icons.Outlined.Lock,
                                                    visualTransformation = PasswordVisualTransformation(),
                                                )
                                            }
                                            DesktopFirstLaunchStep.REGISTER -> {
                                                CraftedAuthField(
                                                    value = regUsername,
                                                    onValueChange = { if (!busy) regUsername = it },
                                                    placeholder = s.tr("用户名（3 至 32 位）", "Username (3–32 chars)"),
                                                    leadingIcon = Icons.Outlined.PersonOutline,
                                                )
                                                CraftedAuthField(
                                                    value = password,
                                                    onValueChange = { if (!busy) password = it },
                                                    placeholder = s.tr("密码（8–128 字节）", "Password (8–128 bytes)"),
                                                    leadingIcon = Icons.Outlined.Lock,
                                                    visualTransformation = PasswordVisualTransformation(),
                                                )
                                                CraftedAuthField(
                                                    value = regEmail,
                                                    onValueChange = { if (!busy) regEmail = it },
                                                    placeholder = s.tr("邮箱地址", "Email address"),
                                                    leadingIcon = Icons.Outlined.Email,
                                                )
                                                CraftedAuthField(
                                                    value = inviteCode,
                                                    onValueChange = { if (!busy) inviteCode = it.uppercase() },
                                                    placeholder = invitePolicy.placeholder,
                                                    leadingIcon = Icons.Outlined.Key,
                                                )
                                            }
                                        }
                                    }
                                }

                                val trimmedUser = regUsername.trim()
                                val canSubmit = when (step) {
                                    DesktopFirstLaunchStep.QUICK_IMPORT -> !busy && quickImportText.trim().isNotEmpty()
                                    DesktopFirstLaunchStep.REGISTER ->
                                        !busy &&
                                            trimmedUser.toByteArray(Charsets.UTF_8).size in 3..32 &&
                                            trimmedUser.none(Char::isWhitespace) &&
                                            DesktopCloudService.validNewPassword(password) &&
                                            regEmail.trim().contains("@") &&
                                            invitePolicy.accepts(inviteCode)
                                    DesktopFirstLaunchStep.SIGN_IN -> !busy && loginIdentifier.trim().isNotEmpty() && password.isNotEmpty()
                                }

                                CraftedAuthButton(
                                    text = when {
                                        busy && isImportStep -> s.tr("正在导入…", "Importing…")
                                        busy -> s.tr("请稍候…", "Please wait…")
                                        isImportStep -> s.importAndStart
                                        isRegister -> s.createAccount
                                        else -> s.signInAction
                                    },
                                    enabled = canSubmit,
                                    onClick = {
                                        if (busy) return@CraftedAuthButton
                                        busy = true
                                        quickImportError = null
                                        authScope.launch {
                                            if (isImportStep) {
                                                val raw = quickImportText.trim()
                                                val isSingleUrl = !raw.contains('\n') &&
                                                    (raw.startsWith("http://", true) || raw.startsWith("https://", true))
                                                val res = if (isSingleUrl) {
                                                    graph.profileStore.importFromUrl(raw, null, activate = true)
                                                } else {
                                                    graph.profileStore.importFromText(raw, s.tr("快速导入", "Quick Import"), activate = true)
                                                }
                                                busy = false
                                                res.onSuccess { p ->
                                                    toast.success(
                                                        s.tr(
                                                            "已导入「${p.meta.name}」（${p.meta.nodeCount} 个节点）",
                                                            "Imported \"${p.meta.name}\" (${p.meta.nodeCount} nodes)",
                                                        ),
                                                    )
                                                    onFinish()
                                                }.onFailure { err ->
                                                    quickImportError = err.message?.takeIf { it.isNotBlank() }
                                                        ?: s.tr("未能识别订阅或节点内容，请确认链接有效", "Could not parse subscription or node content")
                                                }
                                                return@launch
                                            }
                                            val res = if (isRegister) {
                                                graph.cloudService.register(
                                                    email = regEmail.trim(),
                                                    password = password,
                                                    inviteCode = inviteCode.trim().ifBlank { null },
                                                    username = regUsername.trim(),
                                                )
                                            } else {
                                                graph.cloudService.login(loginIdentifier.trim(), password)
                                            }
                                            busy = false
                                            when (res) {
                                                is DesktopCloudResult.Success -> {
                                                    password = ""
                                                    inviteCode = ""
                                                    toast.success(
                                                        if (isRegister) s.tr("注册并登录成功", "Account created")
                                                        else s.tr("登录成功", "Signed in"),
                                                    )
                                                    onFinish()
                                                }
                                                is DesktopCloudResult.Error -> {
                                                    if (isRegister) authConfigAttempt++
                                                    if (res.message.contains("未开放") || res.message.contains("未开启")) {
                                                        toast.warning(res.message)
                                                    } else {
                                                        toast.error(res.message)
                                                    }
                                                }
                                            }
                                        }
                                    },
                                )

                                // Centered Mode Switch directly below Primary CTA
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (isImportStep) {
                                        Text(
                                            text = s.signInToSyncPrompt,
                                            style = WispDesktopType.caption,
                                            color = c.mid,
                                        )
                                        Spacer(Modifier.width(5.dp))
                                        TextActionLink(
                                            text = s.signInToSyncAction,
                                            color = c.accent,
                                            onClick = { switchStep(DesktopFirstLaunchStep.SIGN_IN) },
                                        )
                                    } else {
                                        Text(
                                            text = if (isRegister) s.hasAccountPrompt else s.noAccountPrompt,
                                            style = WispDesktopType.caption,
                                            color = c.mid,
                                        )
                                        Spacer(Modifier.width(5.dp))
                                        TextActionLink(
                                            text = if (isRegister) s.hasAccountAction else s.noAccountAction,
                                            color = c.accent,
                                            onClick = ::toggleMode,
                                        )
                                        Spacer(Modifier.width(12.dp))
                                        TextActionLink(
                                            text = s.backToImport,
                                            color = c.mid,
                                            onClick = { switchStep(DesktopFirstLaunchStep.QUICK_IMPORT) },
                                        )
                                    }
                                }

                                if (!isImportStep && oauthProviders.isNotEmpty()) {
                                    ThirdPartyProviderSlot(
                                        label = s.orContinueWith,
                                        providers = oauthProviders,
                                        enabled = !busy,
                                        onSelect = { provider ->
                                            if (busy) return@ThirdPartyProviderSlot
                                            if (onOAuthLogin != null) {
                                                onOAuthLogin(provider)
                                            } else {
                                                busy = true
                                                authScope.launch {
                                                    val res = com.wisp.desktop.cloud.DesktopOAuthFlow.signIn(provider, graph.cloudService)
                                                    busy = false
                                                    when (res) {
                                                        is DesktopCloudResult.Success -> {
                                                            toast.success("已通过 ${provider.label} 登录")
                                                            onFinish()
                                                        }
                                                        is DesktopCloudResult.Error -> toast.error(res.message)
                                                    }
                                                }
                                            }
                                        },
                                    )
                                }
                            }
                        }

                        // Refined Bottom-Right Subtle Skip Pill
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 12.dp),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SkipForNowPill(
                                label = s.skipForNow,
                                enabled = !busy,
                                onClick = onFinish,
                            )
                        }
                    } else {
                        // Post-update screen: pure Apple-grade editorial typography (zero icons, zero cards)
                        val highlights = s.whatsNewHighlights
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Column(
                                modifier = Modifier
                                    .widthIn(max = 412.dp)
                                    .fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(24.dp),
                            ) {
                                Text(
                                    text = s.whatsNewTitle,
                                    style = WispDesktopType.hero.copy(
                                        fontSize = 30.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = (-0.6).sp,
                                    ),
                                    color = c.ink,
                                )

                                Column(modifier = Modifier.fillMaxWidth()) {
                                    highlights.forEachIndexed { idx, (title, subtitle) ->
                                        if (idx > 0) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(0.75.dp)
                                                    .background(c.surfaceBorder),
                                            )
                                        }
                                        UpdateEditorialRow(
                                            title = title,
                                            subtitle = subtitle,
                                        )
                                    }
                                }

                                Spacer(Modifier.height(4.dp))

                                CraftedAuthButton(
                                    text = s.continueUsing,
                                    enabled = true,
                                    onClick = onFinish,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Left 3-Layer Parallax Organic Fluid Silk Stage + Rotating Giant 8-Petal Bloom Sculpture
        Box(modifier = Modifier.fillMaxSize()) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val baseEdge = w * splitFraction
                val isFull = splitFraction >= 0.98f

                fun drawRibbon(edgeOffset: Float, wavePhase: Float, ampFactor: Float, brush: Brush) {
                    val edgeX = baseEdge + edgeOffset
                    val amp = if (isFull) 0f else w * ampFactor
                    val dir = 1f - 2f * wavePhase
                    val c1x = edgeX + amp * dir
                    val c2x = edgeX - amp * dir
                    val path = Path().apply {
                        moveTo(0f, 0f)
                        lineTo(edgeX, 0f)
                        cubicTo(c1x, h * 0.32f, c2x, h * 0.68f, edgeX, h)
                        lineTo(0f, h)
                        close()
                    }
                    drawPath(path = path, brush = brush)
                }

                // Ribbon 1 (Far translucent atmospheric trailing wave)
                if (!isFull) {
                    drawRibbon(
                        edgeOffset = w * 0.022f,
                        wavePhase = waveFront,
                        ampFactor = 0.056f,
                        brush = Brush.linearGradient(
                            colors = listOf(skyBot.copy(alpha = 0.16f), skyMid.copy(alpha = 0.10f)),
                            start = Offset(0f, 0f),
                            end = Offset(baseEdge + w * 0.05f, h),
                        ),
                    )
                    // Ribbon 2 (Mid silk sheen wave)
                    drawRibbon(
                        edgeOffset = w * 0.011f,
                        wavePhase = waveMid,
                        ampFactor = 0.044f,
                        brush = Brush.linearGradient(
                            colors = listOf(skyMid.copy(alpha = 0.32f), skyBot.copy(alpha = 0.24f)),
                            start = Offset(0f, 0f),
                            end = Offset(baseEdge + w * 0.03f, h),
                        ),
                    )
                }

                // Ribbon 3 (Primary deep ceramic fluid body)
                drawRibbon(
                    edgeOffset = 0f,
                    wavePhase = waveBack,
                    ampFactor = 0.038f,
                    brush = Brush.linearGradient(
                        colors = listOf(skyTop, skyMid, skyBot),
                        start = Offset(0f, 0f),
                        end = Offset(baseEdge, h),
                    ),
                )

                // Soft luminous upper-left mist glow
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color.White.copy(alpha = 0.18f), Color.Transparent),
                        center = Offset(baseEdge * 0.28f, h * 0.22f),
                        radius = h * 0.56f,
                    ),
                    center = Offset(baseEdge * 0.28f, h * 0.22f),
                    radius = h * 0.56f,
                )

                // Signature Wisp Giant Translucent 8-Petal Bloom Sculpture (pivots +45 deg on mode switch!)
                val bloomCx = if (isFull) w * 0.5f else baseEdge * 0.44f
                val bloomCy = if (isFull) h * 0.5f else h * 0.62f
                val bloomR = if (isFull) size.minDimension * 0.34f else minOf(baseEdge, h) * 0.52f
                drawSculptedBloomWatermark(
                    cx = bloomCx,
                    cy = bloomCy,
                    radius = bloomR,
                    rotDeg = slowDriftDeg + bloomPivotDeg,
                    alpha = if (isFull) 0.09f else 0.105f,
                )
            }

            val emblemScale by animateFloatAsState(
                targetValue = if (bloomActive) 1.38f else 1f,
                animationSpec = tween(500, easing = FastOutSlowInEasing),
            )
            if (bloomActive) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    WispBrandMark(size = 56.dp, modifier = Modifier.scale(emblemScale))
                }
            } else {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(start = 34.dp, top = 30.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    WispBrandMark(size = 32.dp)
                    Text(
                        text = "Wisp",
                        style = WispDesktopType.heading.copy(fontSize = 19.sp, fontWeight = FontWeight.Bold),
                        color = Color.White,
                    )
                    if (kind == DesktopWelcomeKind.POST_UPDATE) {
                        Text(
                            text = "v$versionShort",
                            style = WispDesktopType.monoStrong.copy(fontSize = 11.5.sp),
                            color = Color.White.copy(alpha = 0.94f),
                            modifier = Modifier
                                .clip(RoundedCornerShape(7.dp))
                                .background(Color.White.copy(alpha = 0.18f))
                                .border(0.75.dp, Color.White.copy(alpha = 0.24f), RoundedCornerShape(7.dp))
                                .padding(horizontal = 8.dp, vertical = 2.5.dp),
                        )
                    }
                }
            }
        }

        // Top Window Drag Strip + Minimal Window Controls
        WindowDraggableArea(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(48.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 14.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!bloomActive) {
                    WelcomeWinControl(Icons.Rounded.Remove, "最小化", onClick = onMinimize)
                    Spacer(Modifier.width(4.dp))
                    WelcomeWinControl(Icons.Rounded.Close, "关闭", danger = true, onClick = onClose)
                }
            }
        }
    }
}

private fun DrawScope.drawSculptedBloomWatermark(
    cx: Float,
    cy: Float,
    radius: Float,
    rotDeg: Float,
    alpha: Float,
) {
    val rotRad = Math.toRadians(rotDeg.toDouble()).toFloat()
    fun petalPath(rBase: Float, depth: Float, offsetRad: Float): Path {
        val samples = 128
        val twoPi = (2.0 * PI).toFloat()
        return Path().apply {
            for (i in 0 until samples) {
                val theta = twoPi * i / samples
                val r = rBase * (1f + depth * (0.88f * cos(8 * theta) - 0.12f * cos(16 * theta)))
                val x = cx + r * cos(theta + offsetRad)
                val y = cy + r * sin(theta + offsetRad)
                if (i == 0) moveTo(x, y) else lineTo(x, y)
            }
            close()
        }
    }

    val outer = petalPath(radius, 0.082f, rotRad)
    drawPath(
        path = outer,
        brush = Brush.radialGradient(
            colors = listOf(Color.White.copy(alpha = alpha * 1.45f), Color.White.copy(alpha = alpha * 0.35f)),
            center = Offset(cx, cy),
            radius = radius * 1.1f,
        ),
    )
    drawPath(
        path = outer,
        color = Color.White.copy(alpha = alpha * 1.9f),
        style = Stroke(width = 1.2.dp.toPx()),
    )

    val inner = petalPath(radius * 0.72f, 0.065f, -rotRad * 0.6f)
    drawPath(
        path = inner,
        color = Color.White.copy(alpha = alpha * 1.35f),
        style = Stroke(width = 1.dp.toPx()),
    )
}

/**
 * Crafted tactile input field with subtle leading icon & smooth animated Cobalt focus ring.
 */
@Composable
internal fun CraftedAuthField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    leadingIcon: ImageVector,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    modifier: Modifier = Modifier,
) {
    val c = LocalDesktopColors.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val borderColor by animateColorAsState(
        targetValue = if (focused) c.accent else c.surfaceBorder,
        animationSpec = tween(180),
    )
    val iconTint by animateColorAsState(
        targetValue = if (focused) c.accent else c.quiet,
        animationSpec = tween(180),
    )
    val shape = RoundedCornerShape(12.dp)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(46.dp)
            .clip(shape)
            .background(if (focused) c.surface else c.surfaceSubtle)
            .border(if (focused) 1.35.dp else 0.85.dp, borderColor, shape)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = leadingIcon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(17.dp),
        )
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    style = WispDesktopType.body.copy(fontSize = 13.5.sp),
                    color = c.quiet,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                interactionSource = interaction,
                textStyle = WispDesktopType.body.copy(fontSize = 13.5.sp, color = c.ink),
                cursorBrush = SolidColor(c.accent),
                visualTransformation = visualTransformation,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * Elevated Cobalt gradient primary CTA button with tactile press spring.
 */
@Composable
internal fun CraftedAuthButton(
    text: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalDesktopColors.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.98f else 1f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 500f),
    )
    val shape = RoundedCornerShape(12.dp)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(46.dp)
            .scale(scale)
            .then(
                if (enabled) {
                    Modifier.shadow(
                        elevation = if (hovered) 10.dp else 6.dp,
                        shape = shape,
                        ambientColor = c.accent.copy(alpha = 0.34f),
                        spotColor = c.accent.copy(alpha = 0.34f),
                    )
                } else Modifier,
            )
            .clip(shape)
            .background(
                if (enabled) {
                    Brush.linearGradient(listOf(c.accentTop, c.accentBot))
                } else {
                    Brush.linearGradient(listOf(c.accent.copy(alpha = 0.34f), c.accent.copy(alpha = 0.34f)))
                },
            )
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .hoverable(interaction)
            .clickable(enabled = enabled, interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = WispDesktopType.bodyStrong.copy(fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold),
            color = Color.White.copy(alpha = if (enabled) 1f else 0.85f),
        )
    }
}

@Composable
private fun SkipForNowPill(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed && enabled) 0.96f else 1f, spring(0.65f, 520f))
    val shape = CircleShape

    Row(
        modifier = Modifier
            .scale(scale)
            .clip(shape)
            .background(if (hovered) c.rowHover else c.surfaceSubtle)
            .border(0.8.dp, if (hovered) c.accent.copy(alpha = 0.28f) else c.surfaceBorder, shape)
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .hoverable(interaction)
            .clickable(enabled = enabled, interactionSource = interaction, indication = null, onClick = onClick)
            .padding(start = 14.dp, end = 10.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            text = label,
            style = WispDesktopType.caption.copy(fontWeight = FontWeight.Medium),
            color = if (hovered) c.ink else c.mid,
        )
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = if (hovered) c.accent else c.quiet,
            modifier = Modifier.size(15.dp),
        )
    }
}

@Composable
private fun UpdateEditorialRow(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
) {
    val c = LocalDesktopColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 13.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = title,
            style = WispDesktopType.bodyStrong.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
            color = c.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = subtitle,
            style = WispDesktopType.caption.copy(fontSize = 13.sp),
            color = c.mid,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun ThirdPartyProviderSlot(
    label: String,
    providers: List<DesktopAuthProvider>,
    enabled: Boolean = true,
    onSelect: (DesktopAuthProvider) -> Unit,
) {
    val c = LocalDesktopColors.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(Modifier.weight(1f).height(0.8.dp).background(c.surfaceBorder))
            Text(label, style = WispDesktopType.small, color = c.quiet)
            Box(Modifier.weight(1f).height(0.8.dp).background(c.surfaceBorder))
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            providers.forEach { provider ->
                OAuthProviderButton(
                    provider = provider,
                    enabled = enabled,
                    modifier = Modifier.weight(1f),
                    onClick = { onSelect(provider) },
                )
            }
        }
    }
}

@Composable
private fun OAuthProviderButton(
    provider: DesktopAuthProvider,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.975f else 1f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 500f),
    )
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = modifier
            .height(42.dp)
            .scale(scale)
            .clip(shape)
            .background(if (hovered && enabled) c.rowHover else c.surfaceSubtle)
            .border(0.85.dp, if (hovered && enabled) c.accent.copy(alpha = 0.30f) else c.surfaceBorder, shape)
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .hoverable(interaction)
            .clickable(enabled = enabled, interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OAuthProviderIcon(providerId = provider.id, size = 16.dp)
        Spacer(Modifier.width(8.dp))
        Text(
            text = provider.label,
            style = WispDesktopType.bodyStrong.copy(fontSize = 13.5.sp),
            color = if (enabled) c.ink else c.quiet,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun WelcomeWinControl(
    icon: ImageVector,
    contentDescription: String,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(
                when {
                    hovered && danger -> c.red.copy(alpha = 0.14f)
                    hovered -> c.rowHover
                    else -> Color.Transparent
                },
            )
            .pointerHoverIcon(PointerIcon.Hand)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (hovered && danger) c.red else if (hovered) c.ink else c.mid,
            modifier = Modifier.size(15.dp),
        )
    }
}
