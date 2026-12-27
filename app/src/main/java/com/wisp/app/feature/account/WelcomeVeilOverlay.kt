package com.wisp.app.feature.account

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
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
import com.wisp.app.service.cloud.CloudAuthConfig
import com.wisp.app.service.cloud.CloudResult
import com.wisp.app.service.cloud.WispCloudService
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LocalAppStrings
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispType
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal enum class AppWelcomeKind {
    FIRST_LAUNCH,
    POST_UPDATE,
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
 * First-launch & post-update Vertical Fluid Veil experience:
 * - First launch: Brand Bloom -> vertical organic Bezier veil + Login/Register (zero subtitle, "稍后再说" bottom-right).
 * - Post-update: compact Cobalt veil with top-left brand + version badge -> "更新内容" non-scrolling editorial list.
 * - Extensible third-party OAuth provider slot (hidden when empty).
 */
@Composable
internal fun WelcomeVeilOverlay(
    kind: AppWelcomeKind,
    graph: AppGraph,
    exiting: Boolean,
    onFinish: () -> Unit,
) {
    val c = LocalWispColors.current
    val s = LocalAppStrings.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var bloomActive by remember(kind) { mutableStateOf(kind == AppWelcomeKind.FIRST_LAUNCH) }
    var isRegister by remember { mutableStateOf(false) }
    var identifier by remember { mutableStateOf("") }
    var regUsername by remember { mutableStateOf("") }
    var regEmail by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var inviteCode by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var configAttempt by remember { mutableIntStateOf(0) }
    var authConfig by remember(isRegister, configAttempt) { mutableStateOf<CloudAuthConfig?>(null) }
    var loadingConfig by remember(isRegister, configAttempt) { mutableStateOf(true) }

    LaunchedEffect(kind) {
        if (kind == AppWelcomeKind.FIRST_LAUNCH) {
            delay(560L)
            bloomActive = false
        }
    }

    LaunchedEffect(kind, isRegister, configAttempt) {
        if (kind == AppWelcomeKind.FIRST_LAUNCH) {
            authConfig = graph.cloudService.fetchAuthConfig()
            loadingConfig = false
        }
    }

    BackHandler {
        if (busy || exiting) return@BackHandler
        if (kind == AppWelcomeKind.FIRST_LAUNCH && isRegister) {
            isRegister = false
            feedback = null
        } else {
            onFinish()
        }
    }

    val skyTop by animateColorAsState(
        targetValue = when {
            kind == AppWelcomeKind.POST_UPDATE -> Color(0xFF0A2463)
            isRegister -> Color(0xFF0A43C6)
            else -> Color(0xFF07193D)
        },
        animationSpec = tween(460, easing = FastOutSlowInEasing),
        label = "veilSkyTop",
    )
    val skyBot by animateColorAsState(
        targetValue = when {
            kind == AppWelcomeKind.POST_UPDATE -> Color(0xFF0066FF)
            isRegister -> Color(0xFF2891FF)
            else -> Color(0xFF0056DF)
        },
        animationSpec = tween(460, easing = FastOutSlowInEasing),
        label = "veilSkyBot",
    )
    val veilRatio by animateFloatAsState(
        targetValue = when {
            bloomActive -> 1.04f
            kind == AppWelcomeKind.POST_UPDATE -> 0.27f
            isRegister -> 0.25f
            else -> 0.31f
        },
        animationSpec = tween(540, easing = FastOutSlowInEasing),
        label = "veilRatio",
    )
    val waveMorph by animateFloatAsState(
        targetValue = if (isRegister) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 260f),
        label = "veilWaveMorph",
    )
    val sheetAlpha by animateFloatAsState(
        targetValue = if (bloomActive) 0f else 1f,
        animationSpec = tween(360, delayMillis = if (bloomActive) 0 else 160, easing = FastOutSlowInEasing),
        label = "veilSheetAlpha",
    )

    val versionShort = remember {
        BuildConfig.VERSION_NAME.split('.').take(2).joinToString(".")
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.paper)
            .onPreviewKeyEvent { exiting || bloomActive }
            .pointerInput(exiting, bloomActive) {
                if (exiting || bloomActive) awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            },
    ) {
        // Upper Organic Bezier Fluid Veil
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val baseY = h * veilRatio
            val amp = if (veilRatio >= 0.99f) 0f else h * 0.045f
            val c1Y = baseY + amp * (1f - 1.55f * waveMorph)
            val c2Y = baseY - amp * (1f - 1.55f * waveMorph)

            val veilPath = Path().apply {
                moveTo(0f, 0f)
                lineTo(w, 0f)
                lineTo(w, baseY)
                cubicTo(w * 0.68f, c2Y, w * 0.32f, c1Y, 0f, baseY)
                close()
            }
            drawPath(
                path = veilPath,
                brush = Brush.linearGradient(
                    colors = listOf(skyTop, skyBot),
                    start = Offset(0f, 0f),
                    end = Offset(w, baseY),
                ),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color.White.copy(alpha = 0.16f), Color.Transparent),
                    center = Offset(w * 0.24f, baseY * 0.42f),
                    radius = w * 0.62f,
                ),
                center = Offset(w * 0.24f, baseY * 0.42f),
                radius = w * 0.62f,
            )
        }

        // Top Brand Emblem (Centered during Brand Bloom -> Top-Left in Fluid Veil)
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
                        color = Color.White.copy(alpha = 0.92f),
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .background(Color.White.copy(alpha = 0.18f))
                            .padding(horizontal = 8.dp, vertical = 2.5.dp),
                    )
                }
            }
        }

        // Lower Interactive Sheet
        Column(
            modifier = Modifier
                .fillMaxSize()
                .alpha(sheetAlpha)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 24.dp, vertical = 22.dp),
        ) {
            Spacer(Modifier.weight(if (kind == AppWelcomeKind.POST_UPDATE) 0.34f else if (isRegister) 0.28f else 0.38f))

            if (kind == AppWelcomeKind.FIRST_LAUNCH) {
                val requireInvite = authConfig?.requireInvite == true
                val cleanId = identifier.trim()
                val cleanRegUser = regUsername.trim()
                val cleanRegEmail = regEmail.trim()
                val canSubmit = if (isRegister) {
                    !busy && !loadingConfig &&
                        WispCloudService.validUsername(cleanRegUser) &&
                        WispCloudService.validNewPassword(password) &&
                        WispCloudService.isLikelyEmail(cleanRegEmail) &&
                        (!requireInvite || inviteCode.trim().isNotEmpty())
                } else {
                    !busy && cleanId.isNotEmpty() && !cleanId.any { it.isWhitespace() } && password.isNotEmpty()
                }

                Column(
                    modifier = Modifier.weight(0.72f).fillMaxWidth(),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    // Reserve the footer even in landscape or with the IME open.
                    Column(
                        modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
                        AnimatedContent(
                            targetState = isRegister,
                            transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                            label = "veilAuthTitle",
                        ) { reg ->
                            Text(
                                text = if (reg) s.createAccount else s.welcomeBack,
                                style = WispType.title.copy(
                                    fontSize = 28.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = (-0.5).sp,
                                ),
                                color = c.ink,
                            )
                        }

                        val fieldShape = RoundedCornerShape(15.dp)
                        val surfaceBg = if (c.dark) Color(0xFF151821) else Color.White
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(fieldShape)
                                .background(surfaceBg)
                                .border(0.75.dp, c.cardBorder, fieldShape),
                        ) {
                            if (!isRegister) {
                                VeilInputField(
                                    value = identifier,
                                    onValueChange = { if (!busy) { identifier = it; feedback = null } },
                                    placeholder = "邮箱或用户名",
                                    keyboardType = KeyboardType.Email,
                                    imeAction = ImeAction.Next,
                                )
                                InsetDivider()
                                VeilInputField(
                                    value = password,
                                    onValueChange = { if (!busy) { password = it; feedback = null } },
                                    placeholder = "密码",
                                    isPassword = true,
                                    imeAction = ImeAction.Done,
                                )
                            } else {
                                VeilInputField(
                                    value = regUsername,
                                    onValueChange = { if (!busy) { regUsername = it; feedback = null } },
                                    placeholder = "用户名（3 至 32 位）",
                                    imeAction = ImeAction.Next,
                                )
                                InsetDivider()
                                VeilInputField(
                                    value = password,
                                    onValueChange = { if (!busy) { password = it; feedback = null } },
                                    placeholder = "设置密码（建议 8 位以上，含大小写字母、数字或符号）",
                                    isPassword = true,
                                    imeAction = ImeAction.Next,
                                )
                                InsetDivider()
                                VeilInputField(
                                    value = regEmail,
                                    onValueChange = { if (!busy) { regEmail = it; feedback = null } },
                                    placeholder = "邮箱地址",
                                    keyboardType = KeyboardType.Email,
                                    imeAction = ImeAction.Next,
                                )
                                InsetDivider()
                                VeilInputField(
                                    value = inviteCode,
                                    onValueChange = { if (!busy) { inviteCode = it.uppercase(); feedback = null } },
                                    placeholder = if (requireInvite) "邀请码（必填）" else "邀请码（选填）",
                                    imeAction = ImeAction.Done,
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

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (canSubmit) c.accent else c.accent.copy(alpha = 0.36f))
                                .clickable(enabled = canSubmit) {
                                    if (busy) return@clickable
                                    busy = true
                                    feedback = null
                                    scope.launch {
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
                                text = if (busy) "请稍候…" else if (isRegister) s.createAccount else s.signInAction,
                                style = WispType.bodyStrong.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                                color = Color.White,
                            )
                        }

                        // Extensible Third-Party OAuth Provider Slot (hidden when empty)
                        val providers = authConfig?.browserProviders.orEmpty()
                        if (providers.isNotEmpty()) {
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
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(44.dp)
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(if (c.dark) Color(0xFF151821) else Color.White)
                                                .border(0.75.dp, c.cardBorder, RoundedCornerShape(12.dp))
                                                .clickable(enabled = !busy) {
                                                    runCatching {
                                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(provider.authUrl)))
                                                    }.onFailure {
                                                        Toast.makeText(context, "未找到可用的浏览器应用", Toast.LENGTH_SHORT).show()
                                                    }
                                                },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(provider.label, style = WispType.bodyStrong, color = c.ink)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Bottom bar: bottom-left mode switch, bottom-right "稍后再说"
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (isRegister) s.hasAccountAction else s.noAccountAction,
                            style = WispType.bodyStrong.copy(fontSize = 14.5.sp),
                            color = c.accent,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(
                                    enabled = !busy,
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) {
                                    isRegister = !isRegister
                                    feedback = null
                                }
                                .padding(vertical = 6.dp, horizontal = 4.dp),
                        )
                        Text(
                            text = s.skipForNow,
                            style = WispType.body.copy(fontSize = 14.5.sp, fontWeight = FontWeight.Medium),
                            color = c.mid,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(
                                    enabled = !busy,
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) { onFinish() }
                                .padding(vertical = 6.dp, horizontal = 4.dp),
                        )
                    }
                }
            } else {
                // Post-Update First Open: "更新内容" (no subtitle, no Wisp 2.5 repeat), breathable non-scrolling editorial list
                val icons = remember {
                    listOf(
                        WispIcons.RoutingOutline,
                        WispIcons.PulseOutline,
                        WispIcons.NodesOutline,
                        WispIcons.Refresh,
                    )
                }
                Column(
                    modifier = Modifier.weight(0.66f).fillMaxWidth(),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(
                        modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(22.dp),
                    ) {
                        Text(
                            text = s.whatsNewTitle,
                            style = WispType.title.copy(
                                fontSize = 28.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = (-0.5).sp,
                            ),
                            color = c.ink,
                        )

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(18.dp))
                                .background(if (c.dark) Color(0xFF151821) else Color.White)
                                .border(0.75.dp, c.cardBorder, RoundedCornerShape(18.dp)),
                        ) {
                            s.whatsNewItems.forEachIndexed { idx, label ->
                                if (idx > 0) InsetDivider()
                                UpdateFeatureRow(
                                    icon = icons[idx % icons.size],
                                    title = label,
                                )
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(c.accent)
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
private fun UpdateFeatureRow(
    icon: ImageVector,
    title: String,
) {
    val c = LocalWispColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (c.dark) c.accent.copy(alpha = 0.16f) else c.focus),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = c.accent,
                modifier = Modifier.size(18.dp),
            )
        }
        Text(
            text = title,
            style = WispType.bodyStrong.copy(fontSize = 15.sp),
            color = c.ink,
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
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = WispType.body.copy(fontSize = 15.sp, color = c.ink),
        cursorBrush = SolidColor(c.accent),
        visualTransformation = if (isPassword) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (isPassword) KeyboardType.Password else keyboardType,
            imeAction = imeAction,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 15.dp),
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
