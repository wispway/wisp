package com.wisp.app.feature.account

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wisp.app.AppGraph
import com.wisp.app.BuildConfig
import com.wisp.app.R
import com.wisp.app.data.SubFetchException
import com.wisp.app.data.SubscriptionUserinfo
import com.wisp.app.service.cloud.AndroidOAuthBus
import com.wisp.app.service.cloud.CloudAuthConfig
import com.wisp.app.service.cloud.CloudAuthProvider
import com.wisp.app.service.cloud.CloudResult
import com.wisp.app.service.cloud.WispCloudService
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LocalAppStrings
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal fun welcomeSheetVisible(bloomActive: Boolean, alpha: Float) = !bloomActive && alpha > 0f

internal enum class AppWelcomeKind {
    FIRST_LAUNCH,
    POST_UPDATE,
}

internal enum class AppFirstLaunchStep {
    QUICK_IMPORT,
    SIGN_IN,
    REGISTER,
}

internal fun resolveAppWelcomeKind(
    lastSeenWelcomeVersion: String?,
    currentVersion: String = BuildConfig.VERSION_NAME,
    signedIn: Boolean = false,
): AppWelcomeKind? = when {
    lastSeenWelcomeVersion == currentVersion -> null
    !signedIn && lastSeenWelcomeVersion.isNullOrBlank() -> AppWelcomeKind.FIRST_LAUNCH
    else -> AppWelcomeKind.POST_UPDATE
}

// DataStore can emit before the account (including its custom endpoint) has been loaded.
internal suspend fun initialWelcomeKind(
    lastSeen: String?,
    ready: Deferred<Unit>,
    currentVersion: String = BuildConfig.VERSION_NAME,
    signedIn: () -> Boolean,
): AppWelcomeKind? {
    if (!lastSeen.isNullOrBlank()) return resolveAppWelcomeKind(lastSeen, currentVersion)
    ready.await()
    return resolveAppWelcomeKind(lastSeen, currentVersion, signedIn())
}

/**
 * Wisp-Original 3-Layer Parallax Vertical Fluid Silk Veil + Rotating 8-Petal Bloom Onboarding:
 * - First launch: Cobalt Brand Bloom -> 3-layer liquid tide veil + Login/Register
 *   (zero subtitle, centered mode switch below primary CTA, refined bottom-right "稍后再说 ›" pill).
 * - Post-update: Same 3-layer fluid silk veil + top-left brand & version badge -> "更新内容" non-scrolling list.
 */
@Composable
internal fun WelcomeVeilOverlay(
    kind: AppWelcomeKind,
    graph: AppGraph,
    exiting: Boolean,
    onOAuthLogin: ((CloudAuthProvider) -> Unit)? = null,
    onFinish: () -> Unit,
) {
    val c = LocalWispColors.current
    val s = LocalAppStrings.current
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    var bloomActive by remember(kind) { mutableStateOf(true) }
    var step by remember { mutableStateOf(AppFirstLaunchStep.QUICK_IMPORT) }
    val isRegister = step == AppFirstLaunchStep.REGISTER
    val isImportStep = step == AppFirstLaunchStep.QUICK_IMPORT
    var quickImportText by remember { mutableStateOf("") }
    var identifier by remember { mutableStateOf("") }
    var regUsername by remember { mutableStateOf("") }
    var regEmail by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var inviteCode by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var configAttempt by remember { mutableIntStateOf(0) }
    var authConfig by remember(step, configAttempt) { mutableStateOf<CloudAuthConfig?>(null) }
    var loadingConfig by remember(step, configAttempt) { mutableStateOf(true) }
    var bloomPivotTurns by remember { mutableIntStateOf(0) }

    LaunchedEffect(kind) {
        delay(450L)
        bloomActive = false
    }

    LaunchedEffect(kind, step, configAttempt) {
        if (kind == AppWelcomeKind.FIRST_LAUNCH && !isImportStep) {
            authConfig = graph.cloudService.fetchAuthConfig()
            loadingConfig = false
        }
    }

    LaunchedEffect(graph, exiting) {
        if (exiting) return@LaunchedEffect
        AndroidOAuthBus.pending.collect { cb ->
            if (!cb.error.isNullOrBlank()) {
                feedback = AndroidOAuthBus.friendlyErrorMessage(cb.error)
                return@collect
            }
            val code = cb.code
            if (code.isNullOrBlank()) {
                feedback = "第三方登录授权未完成"
                return@collect
            }
            busy = true
            feedback = null
            try {
                when (val res = graph.cloudService.exchangeOAuthCode(code, cb.codeVerifier, cb.redirectUri, cb.sessionEpoch)) {
                    is CloudResult.Success -> onFinish()
                    is CloudResult.Unavailable -> feedback = res.message
                    is CloudResult.Error -> feedback = res.message
                }
            } finally {
                busy = false
            }
        }
    }

    fun switchStep(next: AppFirstLaunchStep) {
        if (busy || step == next) return
        step = next
        feedback = null
        bloomPivotTurns++
    }

    fun toggleMode() {
        switchStep(if (isRegister) AppFirstLaunchStep.SIGN_IN else AppFirstLaunchStep.REGISTER)
    }

    BackHandler(enabled = !exiting && !busy) {
        when {
            kind == AppWelcomeKind.FIRST_LAUNCH && step == AppFirstLaunchStep.REGISTER -> switchStep(AppFirstLaunchStep.SIGN_IN)
            kind == AppWelcomeKind.FIRST_LAUNCH && step == AppFirstLaunchStep.SIGN_IN -> switchStep(AppFirstLaunchStep.QUICK_IMPORT)
            else -> onFinish()
        }
    }

    // Emotional color palette morph: Midnight Cobalt (Login) <-> Aurora Cyan-Blue (Register)
    val skyTop by animateColorAsState(
        targetValue = when {
            kind == AppWelcomeKind.POST_UPDATE -> Color(0xFF071B45)
            isRegister -> Color(0xFF052E61)
            else -> Color(0xFF06132E)
        },
        animationSpec = tween(560, easing = FastOutSlowInEasing),
        label = "veilSkyTop",
    )
    val skyMid by animateColorAsState(
        targetValue = when {
            kind == AppWelcomeKind.POST_UPDATE -> Color(0xFF0A49C4)
            isRegister -> Color(0xFF006EE6)
            else -> Color(0xFF0B3FA8)
        },
        animationSpec = tween(560, easing = FastOutSlowInEasing),
        label = "veilSkyMid",
    )
    val skyBot by animateColorAsState(
        targetValue = when {
            kind == AppWelcomeKind.POST_UPDATE -> Color(0xFF288EFF)
            isRegister -> Color(0xFF1CC2E6)
            else -> Color(0xFF1A74F6)
        },
        animationSpec = tween(560, easing = FastOutSlowInEasing),
        label = "veilSkyBot",
    )
    val veilRatio by animateFloatAsState(
        targetValue = when {
            bloomActive -> 1.04f
            kind == AppWelcomeKind.POST_UPDATE -> 0.25f
            isRegister -> 0.21f
            else -> 0.28f
        },
        animationSpec = tween(540, easing = FastOutSlowInEasing),
        label = "veilRatio",
    )
    val waveTarget = if (isRegister) 1f else 0f
    val waveBack by animateFloatAsState(waveTarget, spring(dampingRatio = 0.72f, stiffness = 210f), label = "wBack")
    val waveMid by animateFloatAsState(waveTarget, spring(dampingRatio = 0.68f, stiffness = 155f), label = "wMid")
    val waveFront by animateFloatAsState(waveTarget, spring(dampingRatio = 0.76f, stiffness = 120f), label = "wFront")

    val bloomPivotDeg by animateFloatAsState(
        targetValue = bloomPivotTurns * 45f,
        animationSpec = spring(dampingRatio = 0.66f, stiffness = 160f),
        label = "bloomPivot",
    )
    val inf = rememberInfiniteTransition(label = "veilDrift")
    val slowDriftDeg by inf.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(48000, easing = LinearEasing)),
        label = "slowDrift",
    )
    val sheetAlpha by animateFloatAsState(
        targetValue = if (bloomActive) 0f else 1f,
        animationSpec = tween(360, delayMillis = if (bloomActive) 0 else 150, easing = FastOutSlowInEasing),
        label = "veilSheetAlpha",
    )

    val versionShort = remember {
        BuildConfig.VERSION_NAME.split('.').take(2).joinToString(".")
    }

    val inputGuard = if (exiting) {
        Modifier.onPreviewKeyEvent { true }.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
            }
        }
    } else Modifier

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.paper)
            .then(inputGuard),
    ) {
        // Upper 3-Layer Parallax Organic Bezier Silk Veil + Rotating 8-Petal Bloom Watermark
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val baseY = h * veilRatio
            val isFull = veilRatio >= 0.99f

            fun drawVeilRibbon(yOffset: Float, phase: Float, ampFactor: Float, brush: Brush) {
                val y = baseY + yOffset
                val amp = if (isFull) 0f else h * ampFactor
                val dir = 1f - 2f * phase
                val c1y = y + amp * dir
                val c2y = y - amp * dir
                val path = Path().apply {
                    moveTo(0f, 0f)
                    lineTo(w, 0f)
                    lineTo(w, y)
                    cubicTo(w * 0.68f, c2y, w * 0.32f, c1y, 0f, y)
                    close()
                }
                drawPath(path = path, brush = brush)
            }

            if (!isFull) {
                drawVeilRibbon(
                    yOffset = h * 0.026f,
                    phase = waveFront,
                    ampFactor = 0.058f,
                    brush = Brush.linearGradient(
                        colors = listOf(skyBot.copy(alpha = 0.16f), skyMid.copy(alpha = 0.10f)),
                        start = Offset(0f, 0f),
                        end = Offset(w, baseY + h * 0.04f),
                    ),
                )
                drawVeilRibbon(
                    yOffset = h * 0.013f,
                    phase = waveMid,
                    ampFactor = 0.046f,
                    brush = Brush.linearGradient(
                        colors = listOf(skyMid.copy(alpha = 0.30f), skyBot.copy(alpha = 0.24f)),
                        start = Offset(0f, 0f),
                        end = Offset(w, baseY + h * 0.02f),
                    ),
                )
            }

            drawVeilRibbon(
                yOffset = 0f,
                phase = waveBack,
                ampFactor = 0.040f,
                brush = Brush.linearGradient(
                    colors = listOf(skyTop, skyMid, skyBot),
                    start = Offset(0f, 0f),
                    end = Offset(w, baseY),
                ),
            )

            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color.White.copy(alpha = 0.18f), Color.Transparent),
                    center = Offset(w * 0.24f, baseY * 0.38f),
                    radius = w * 0.65f,
                ),
                center = Offset(w * 0.24f, baseY * 0.38f),
                radius = w * 0.65f,
            )

            val bloomCx = if (isFull) w * 0.5f else w * 0.84f
            val bloomCy = if (isFull) h * 0.5f else baseY * 0.52f
            val bloomR = if (isFull) w * 0.38f else w * 0.28f
            drawAndroidBloomWatermark(
                cx = bloomCx,
                cy = bloomCy,
                radius = bloomR,
                rotDeg = slowDriftDeg + bloomPivotDeg,
                alpha = if (isFull) 0.09f else 0.11f,
            )
        }

        // Top Brand Emblem
        if (bloomActive) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                WelcomeBrandGlyph(size = 76.dp)
            }
        } else {
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .statusBarsPadding()
                    .padding(start = 24.dp, top = 22.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                WelcomeBrandGlyph(size = 34.dp)
                Text(
                    text = "Wisp",
                    style = WispType.title.copy(fontSize = 20.sp, fontWeight = FontWeight.Bold),
                    color = Color.White,
                )
                if (kind == AppWelcomeKind.POST_UPDATE) {
                    Text(
                        text = "v$versionShort",
                        style = WispType.caption.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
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

        // Alpha alone does not remove focus targets or suppress clicks.
        if (!welcomeSheetVisible(bloomActive, sheetAlpha)) return@Box

        // Lower Interactive Sheet
        Column(
            modifier = Modifier
                .fillMaxSize()
                .alpha(sheetAlpha)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 24.dp, vertical = 18.dp),
        ) {
            Spacer(Modifier.weight(if (kind == AppWelcomeKind.POST_UPDATE) 0.27f else if (isRegister) 0.22f else 0.30f))

            if (kind == AppWelcomeKind.FIRST_LAUNCH) {
                val requireInvite = authConfig?.requireInvite == true
                val inviteReady = !loadingConfig && (!requireInvite || inviteCode.trim().isNotEmpty())
                val cleanId = identifier.trim()
                val cleanRegUser = regUsername.trim()
                val cleanRegEmail = regEmail.trim()
                val canSubmit = when (step) {
                    AppFirstLaunchStep.QUICK_IMPORT -> !busy && quickImportText.trim().isNotEmpty()
                    AppFirstLaunchStep.REGISTER ->
                        !busy &&
                            WispCloudService.validUsername(cleanRegUser) &&
                            WispCloudService.validNewPassword(password) &&
                            WispCloudService.isLikelyEmail(cleanRegEmail) &&
                            inviteReady
                    AppFirstLaunchStep.SIGN_IN ->
                        !busy && cleanId.isNotEmpty() && !cleanId.any { it.isWhitespace() } && password.isNotEmpty()
                }

                Column(
                    modifier = Modifier.weight(0.78f).fillMaxWidth(),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
                        AnimatedContent(
                            targetState = step,
                            transitionSpec = {
                                val dir = if (targetState.ordinal >= initialState.ordinal) 1 else -1
                                (fadeIn(tween(240)) + slideInVertically(tween(260)) { (it * 0.42f * dir).toInt() }) togetherWith
                                    (fadeOut(tween(130)) + slideOutVertically(tween(180)) { (-it * 0.32f * dir).toInt() })
                            },
                            label = "veilAuthTitle",
                        ) { currentStep ->
                            Text(
                                text = when (currentStep) {
                                    AppFirstLaunchStep.QUICK_IMPORT -> s.quickStartTitle
                                    AppFirstLaunchStep.SIGN_IN -> s.welcomeBack
                                    AppFirstLaunchStep.REGISTER -> s.createAccount
                                },
                                style = WispType.title.copy(
                                    fontSize = 29.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = (-0.6).sp,
                                ),
                                color = c.ink,
                            )
                        }

                        if (!isImportStep) {
                            CustomServerNotice(graph.accountStore.current().customServerUrl)
                        }
                        val fieldShape = RoundedCornerShape(16.dp)
                        val surfaceBg = if (c.dark) Color(0xFF151821) else Color.White
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .shadow(
                                    elevation = if (c.dark) 0.dp else 4.dp,
                                    shape = fieldShape,
                                    ambientColor = Color.Black.copy(alpha = 0.06f),
                                    spotColor = Color.Black.copy(alpha = 0.06f),
                                )
                                .clip(fieldShape)
                                .background(surfaceBg)
                                .border(0.8.dp, c.cardBorder, fieldShape),
                        ) {
                            when (step) {
                                AppFirstLaunchStep.QUICK_IMPORT -> {
                                    VeilInputField(
                                        value = quickImportText,
                                        onValueChange = { if (!busy) { quickImportText = it; feedback = null } },
                                        placeholder = s.quickStartPlaceholder,
                                        keyboardType = KeyboardType.Uri,
                                        imeAction = ImeAction.Done,
                                    )
                                }
                                AppFirstLaunchStep.SIGN_IN -> {
                                    VeilInputField(
                                        value = identifier,
                                        onValueChange = { if (!busy) { identifier = it; feedback = null } },
                                        placeholder = s.tr("邮箱或用户名", "Email or username"),
                                        keyboardType = KeyboardType.Email,
                                        imeAction = ImeAction.Next,
                                    )
                                    InsetDivider()
                                    VeilInputField(
                                        value = password,
                                        onValueChange = { if (!busy) { password = it; feedback = null } },
                                        placeholder = s.tr("密码", "Password"),
                                        isPassword = true,
                                        imeAction = ImeAction.Done,
                                    )
                                }
                                AppFirstLaunchStep.REGISTER -> {
                                    VeilInputField(
                                        value = regUsername,
                                        onValueChange = { if (!busy) { regUsername = it; feedback = null } },
                                        placeholder = s.tr("用户名（3 至 32 位）", "Username (3–32 chars)"),
                                        imeAction = ImeAction.Next,
                                    )
                                    InsetDivider()
                                    VeilInputField(
                                        value = password,
                                        onValueChange = { if (!busy) { password = it; feedback = null } },
                                        placeholder = s.tr("密码（8–128 字节）", "Password (8–128 bytes)"),
                                        isPassword = true,
                                        imeAction = ImeAction.Next,
                                    )
                                    InsetDivider()
                                    VeilInputField(
                                        value = regEmail,
                                        onValueChange = { if (!busy) { regEmail = it; feedback = null } },
                                        placeholder = s.tr("邮箱地址", "Email address"),
                                        keyboardType = KeyboardType.Email,
                                        imeAction = ImeAction.Next,
                                    )
                                    InsetDivider()
                                    VeilInputField(
                                        value = inviteCode,
                                        onValueChange = { if (!busy) { inviteCode = it.uppercase(); feedback = null } },
                                        placeholder = when {
                                            loadingConfig -> s.tr("邀请码（读取中…）", "Invite code (loading…)")
                                            requireInvite -> s.tr("邀请码（必填）", "Invite code (required)")
                                            else -> s.tr("邀请码（选填）", "Invite code (optional)")
                                        },
                                        imeAction = ImeAction.Done,
                                    )
                                }
                            }
                        }

                        if (isImportStep) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = s.tr("支持订阅链接、分享链接与配置文本", "Subscriptions, share links, or configs"),
                                    style = WispType.caption,
                                    color = c.mid,
                                )
                                Text(
                                    text = s.pasteFromClipboard,
                                    style = WispType.bodyStrong.copy(fontSize = 13.sp),
                                    color = c.accent,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable(enabled = !busy) {
                                            val clip = clipboard.getText()?.text?.trim().orEmpty()
                                            if (clip.isEmpty()) {
                                                feedback = s.tr("剪贴板为空，请先复制订阅链接", "Clipboard is empty")
                                            } else {
                                                quickImportText = clip
                                                feedback = null
                                            }
                                        }
                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                )
                            }
                        }

                        if (!feedback.isNullOrBlank()) {
                            Text(
                                text = feedback!!,
                                style = WispType.caption.copy(fontSize = 13.sp),
                                color = c.warn,
                            )
                        }

                        // Elevated Gradient Primary CTA
                        val btnShape = RoundedCornerShape(15.dp)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                                .then(
                                    if (canSubmit) {
                                        Modifier.shadow(
                                            elevation = 8.dp,
                                            shape = btnShape,
                                            ambientColor = c.accent.copy(alpha = 0.32f),
                                            spotColor = c.accent.copy(alpha = 0.32f),
                                        )
                                    } else Modifier,
                                )
                                .clip(btnShape)
                                .background(
                                    if (canSubmit) {
                                        Brush.linearGradient(listOf(Color(0xFF399BFF), c.accent))
                                    } else {
                                        Brush.linearGradient(listOf(c.accent.copy(alpha = 0.34f), c.accent.copy(alpha = 0.34f)))
                                    },
                                )
                                .clickable(enabled = canSubmit) {
                                    busy = true
                                    feedback = null
                                    scope.launch {
                                        if (isImportStep) {
                                            val raw = quickImportText.trim()
                                            val isSingleUrl = !raw.contains('\n') &&
                                                (raw.startsWith("http://", true) || raw.startsWith("https://", true))
                                            val report = try {
                                                if (isSingleUrl) {
                                                    val response = withContext(Dispatchers.IO) {
                                                        graph.http.fetchSubscriptionWithHeader(raw)
                                                    }
                                                    val info = SubscriptionUserinfo.parse(response.userinfoHeader)
                                                    val resolvedName = response.suggestedName
                                                        ?: com.wisp.core.parse.SubscriptionIntelligence.parseInlineMeta(response.text)?.title
                                                    graph.controller.importProfile(
                                                        text = response.text,
                                                        name = resolvedName,
                                                        sourceUrl = raw,
                                                        userinfo = info,
                                                        refreshUserinfo = true,
                                                        contentType = response.contentType,
                                                        headerAnnounce = response.announce,
                                                        headerWebUrl = response.webPageUrl,
                                                        suggestedIntervalHours = response.updateIntervalHours,
                                                    )
                                                } else {
                                                    withContext(Dispatchers.IO) {
                                                        graph.controller.importProfile(raw, null, null)
                                                    }
                                                }
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: SubFetchException) {
                                                busy = false
                                                feedback = e.message?.takeIf { it.isNotBlank() }
                                                    ?: s.tr("订阅下载失败，请检查链接或网络", "Failed to download subscription")
                                                return@launch
                                            } catch (_: Exception) {
                                                busy = false
                                                feedback = s.tr("订阅导入失败，请检查链接或内容格式", "Failed to import subscription")
                                                return@launch
                                            }
                                            busy = false
                                            if (report.ok) {
                                                report.profileId?.let { graph.controller.selectProfile(it) }
                                                onFinish()
                                            } else {
                                                feedback = report.errors.firstOrNull()?.message?.takeIf { it.isNotBlank() }
                                                    ?: s.tr("未能识别有效的订阅或节点内容", "No valid subscription or nodes found")
                                            }
                                            return@launch
                                        }
                                        val res = if (isRegister) {
                                            graph.cloudService.register(
                                                username = cleanRegUser,
                                                password = password,
                                                email = cleanRegEmail,
                                                inviteCode = inviteCode.trim().ifBlank { null },
                                            )
                                        } else {
                                            graph.cloudService.login(cleanId, password)
                                        }
                                        busy = false
                                        when (res) {
                                            is CloudResult.Success -> {
                                                password = ""
                                                inviteCode = ""
                                                onFinish()
                                            }
                                            is CloudResult.Unavailable -> feedback = res.message
                                            is CloudResult.Error -> {
                                                if (isRegister) configAttempt++
                                                feedback = res.message
                                            }
                                        }
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = when {
                                    busy && isImportStep -> s.tr("正在导入…", "Importing…")
                                    busy -> s.tr("请稍候…", "Please wait…")
                                    isImportStep -> s.importAndStart
                                    isRegister -> s.createAccount
                                    else -> s.signInAction
                                },
                                style = WispType.bodyStrong.copy(fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold),
                                color = Color.White,
                            )
                        }

                        // Centered Mode Switch directly below Primary CTA
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (isImportStep) {
                                Text(
                                    text = s.signInToSyncPrompt,
                                    style = WispType.caption.copy(fontSize = 13.5.sp),
                                    color = c.mid,
                                )
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    text = s.signInToSyncAction,
                                    style = WispType.bodyStrong.copy(fontSize = 13.5.sp),
                                    color = c.accent,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable(
                                            enabled = !busy,
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null,
                                            onClick = { switchStep(AppFirstLaunchStep.SIGN_IN) },
                                        )
                                        .padding(vertical = 4.dp, horizontal = 4.dp),
                                )
                            } else {
                                Text(
                                    text = if (isRegister) s.hasAccountPrompt else s.noAccountPrompt,
                                    style = WispType.caption.copy(fontSize = 13.5.sp),
                                    color = c.mid,
                                )
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    text = if (isRegister) s.hasAccountAction else s.noAccountAction,
                                    style = WispType.bodyStrong.copy(fontSize = 13.5.sp),
                                    color = c.accent,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable(
                                            enabled = !busy,
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null,
                                            onClick = ::toggleMode,
                                        )
                                        .padding(vertical = 4.dp, horizontal = 4.dp),
                                )
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    text = s.backToImport,
                                    style = WispType.caption.copy(fontSize = 13.sp),
                                    color = c.mid,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable(
                                            enabled = !busy,
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null,
                                            onClick = { switchStep(AppFirstLaunchStep.QUICK_IMPORT) },
                                        )
                                        .padding(vertical = 4.dp, horizontal = 4.dp),
                                )
                            }
                        }

                        // Extensible Third-Party OAuth Provider Slot (hidden when empty)
                        val providers = authConfig?.browserProviders.orEmpty()
                        if (!isImportStep && providers.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Box(Modifier.weight(1f).height(0.75.dp).background(c.cardBorder))
                                    Text(s.orContinueWith, style = WispType.caption, color = c.mid)
                                    Box(Modifier.weight(1f).height(0.75.dp).background(c.cardBorder))
                                }
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    providers.forEach { provider ->
                                        Row(
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(46.dp)
                                                .clip(RoundedCornerShape(13.dp))
                                                .background(if (c.dark) Color(0xFF151821) else Color.White)
                                                .border(0.8.dp, c.cardBorder, RoundedCornerShape(13.dp))
                                                .clickable(enabled = !busy) {
                                                    if (onOAuthLogin != null) {
                                                        onOAuthLogin(provider)
                                                    } else {
                                                        val targetUri = android.net.Uri.parse(AndroidOAuthBus.begin(
                                                            provider.authUrl.trim(), graph.accountStore.current().sessionEpoch,
                                                        ))
                                                        runCatching {
                                                            context.startActivity(Intent(Intent.ACTION_VIEW, targetUri))
                                                        }.onFailure {
                                                            Toast.makeText(context, "未找到可用的浏览器应用", Toast.LENGTH_SHORT).show()
                                                        }
                                                    }
                                                }
                                                .padding(horizontal = 12.dp),
                                            horizontalArrangement = Arrangement.Center,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            AndroidOAuthProviderIcon(providerId = provider.id, size = 18.dp)
                                            Spacer(Modifier.width(8.dp))
                                            Text(provider.label, style = WispType.bodyStrong, color = c.ink)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Bottom-Right Refined Translucent Skip Pill
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (c.dark) Color.White.copy(alpha = 0.07f) else Color(0xFF0F172A).copy(alpha = 0.055f))
                                .border(0.75.dp, c.cardBorder, CircleShape)
                                .clickable(
                                    enabled = !busy,
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = onFinish,
                                )
                                .padding(start = 15.dp, end = 11.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = s.skipForNow,
                                style = WispType.caption.copy(fontSize = 13.5.sp, fontWeight = FontWeight.Medium),
                                color = c.mid,
                            )
                            Icon(
                                imageVector = WispIcons.Right,
                                contentDescription = null,
                                tint = c.mid,
                                modifier = Modifier.size(13.dp),
                            )
                        }
                    }
                }
            } else {
                // Post-Update First Open: pure Apple-grade editorial typography (zero icons, zero cards)
                Column(
                    modifier = Modifier.weight(0.73f).fillMaxWidth(),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        Text(
                            text = s.whatsNewTitle,
                            style = WispType.title.copy(
                                fontSize = 29.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = (-0.6).sp,
                            ),
                            color = c.ink,
                        )

                        Column(modifier = Modifier.fillMaxWidth()) {
                            s.whatsNewHighlights.forEachIndexed { idx, (title, subtitle) ->
                                if (idx > 0) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(0.75.dp)
                                            .background(c.cardBorder),
                                    )
                                }
                                UpdateFeatureRow(
                                    title = title,
                                    subtitle = subtitle,
                                )
                            }
                        }
                    }

                    val ctaShape = RoundedCornerShape(15.dp)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 14.dp)
                            .height(52.dp)
                            .shadow(
                                elevation = 8.dp,
                                shape = ctaShape,
                                ambientColor = c.accent.copy(alpha = 0.30f),
                                spotColor = c.accent.copy(alpha = 0.30f),
                            )
                            .clip(ctaShape)
                            .background(Brush.linearGradient(listOf(Color(0xFF399BFF), c.accent)))
                            .clickable(onClick = onFinish),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = s.continueUsing,
                            style = WispType.bodyStrong.copy(fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                        )
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawAndroidBloomWatermark(
    cx: Float,
    cy: Float,
    radius: Float,
    rotDeg: Float,
    alpha: Float,
) {
    val rotRad = Math.toRadians(rotDeg.toDouble()).toFloat()
    fun petalPath(rBase: Float, depth: Float, offsetRad: Float): Path {
        val samples = 120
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
            colors = listOf(Color.White.copy(alpha = alpha * 1.4f), Color.White.copy(alpha = alpha * 0.35f)),
            center = Offset(cx, cy),
            radius = radius * 1.1f,
        ),
    )
    drawPath(
        path = outer,
        color = Color.White.copy(alpha = alpha * 1.85f),
        style = Stroke(width = 1.2.dp.toPx()),
    )
    val inner = petalPath(radius * 0.72f, 0.065f, -rotRad * 0.6f)
    drawPath(
        path = inner,
        color = Color.White.copy(alpha = alpha * 1.3f),
        style = Stroke(width = 1.dp.toPx()),
    )
}

@Composable
private fun WelcomeBrandGlyph(size: androidx.compose.ui.unit.Dp) {
    val shape = RoundedCornerShape(size * 0.27f)
    Box(
        modifier = Modifier
            .size(size)
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF56B4FF), Color(0xFF0A72FF), Color(0xFF0648B8)),
                ),
            )
            .border(0.8.dp, Color.White.copy(alpha = 0.30f), shape),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(R.drawable.ic_launcher_foreground),
            contentDescription = null,
            modifier = Modifier.size(size).scale(1.26f),
        )
    }
}

@Composable
internal fun AndroidOAuthProviderIcon(
    providerId: String,
    size: androidx.compose.ui.unit.Dp = 18.dp,
) {
    val c = LocalWispColors.current
    when (providerId.trim().lowercase()) {
        "google" -> Image(
            imageVector = WispIcons.Google,
            contentDescription = "Google",
            modifier = Modifier.size(size),
        )
        "github" -> Icon(
            imageVector = WispIcons.GitHub,
            contentDescription = "GitHub",
            tint = c.ink,
            modifier = Modifier.size(size),
        )
        else -> Icon(
            imageVector = WispIcons.Globe,
            contentDescription = providerId,
            tint = c.mid,
            modifier = Modifier.size(size),
        )
    }
}

@Composable
private fun UpdateFeatureRow(
    title: String,
    subtitle: String,
) {
    val c = LocalWispColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = title,
            style = WispType.bodyStrong.copy(fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold),
            color = c.ink,
        )
        Text(
            text = subtitle,
            style = WispType.caption.copy(fontSize = 13.5.sp),
            color = c.mid,
        )
    }
}

@Composable
private fun VeilInputField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    isPassword: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Next,
) {
    val c = LocalWispColors.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val bgTint by animateColorAsState(
        targetValue = if (focused) c.accent.copy(alpha = if (c.dark) 0.08f else 0.04f) else Color.Transparent,
        animationSpec = tween(160),
        label = "veilFieldFocus",
    )
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        interactionSource = interaction,
        textStyle = WispType.body.copy(fontSize = 15.sp, color = c.ink),
        cursorBrush = SolidColor(c.accent),
        visualTransformation = if (isPassword) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (isPassword) KeyboardType.Password else keyboardType,
            imeAction = imeAction,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .background(bgTint)
            .padding(horizontal = 16.dp, vertical = 16.dp),
        decorationBox = { inner ->
            Box(Modifier.fillMaxWidth()) {
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = WispType.body.copy(fontSize = 14.5.sp),
                        color = c.mid.copy(alpha = 0.72f),
                        maxLines = 1,
                    )
                }
                inner()
            }
        },
    )
}
