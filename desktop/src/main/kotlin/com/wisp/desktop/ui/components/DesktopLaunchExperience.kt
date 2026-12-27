package com.wisp.desktop.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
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
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.AltRoute
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.QueryStats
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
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

internal enum class DesktopWelcomeKind {
    FIRST_LAUNCH,
    POST_UPDATE,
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
 * Instant subtle launch curtain displayed inside the immediately opened rounded window
 * while local stores and engine state hydrate asynchronously (~260ms).
 */
@Composable
fun DesktopLaunchCurtain() {
    val c = LocalDesktopColors.current
    val inf = rememberInfiniteTransition()
    val pulse by inf.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.03f,
        animationSpec = infiniteRepeatable(tween(1100, easing = FastOutSlowInEasing), RepeatMode.Reverse),
    )
    val auraAlpha by inf.animateFloat(
        initialValue = 0.14f,
        targetValue = 0.28f,
        animationSpec = infiniteRepeatable(tween(1100, easing = FastOutSlowInEasing), RepeatMode.Reverse),
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.shell)
            .pointerInput(Unit) {
                // Keep the fading curtain above the newly mounted shell for hit testing.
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
        WispBrandMark(
            size = 54.dp,
            modifier = Modifier.scale(pulse),
        )
    }
}

/**
 * First-launch & post-update Horizontal Fluid Split experience:
 * - First launch: quick Brand Bloom -> curved Midnight/Cobalt fluid split + Login/Register (zero subtitle, skip bottom-right).
 * - Post-update: curved Cobalt stage with top-left brand + version badge -> right "更新内容" non-scrolling 2x2 architectural grid.
 * - Extensible third-party OAuth provider slot (hidden when empty).
 */
@Composable
internal fun WindowScope.DesktopWelcomeOverlay(
    kind: DesktopWelcomeKind,
    graph: DesktopAppGraph,
    authScope: CoroutineScope,
    onMinimize: () -> Unit,
    onClose: () -> Unit,
    exiting: Boolean,
    onFinish: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val s = LocalDesktopStrings.current
    val toast = LocalDesktopToast.current

    var bloomActive by remember(kind) { mutableStateOf(kind == DesktopWelcomeKind.FIRST_LAUNCH) }
    var isRegister by remember { mutableStateOf(false) }
    var loginIdentifier by remember { mutableStateOf("") }
    var regUsername by remember { mutableStateOf("") }
    var regEmail by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var inviteCode by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var authConfigAttempt by remember { mutableIntStateOf(0) }

    LaunchedEffect(kind) {
        if (kind == DesktopWelcomeKind.FIRST_LAUNCH) {
            delay(560L)
            bloomActive = false
        }
    }

    val config = if (kind == DesktopWelcomeKind.FIRST_LAUNCH) {
        registrationConfig(authConfigAttempt, isRegister) { graph.cloudService.fetchAuthConfig() }
    } else null

    val stageTop by animateColorAsState(
        targetValue = when {
            kind == DesktopWelcomeKind.POST_UPDATE -> Color(0xFF0A2463)
            isRegister -> Color(0xFF0842C4)
            else -> Color(0xFF071739)
        },
        animationSpec = tween(460, easing = FastOutSlowInEasing),
    )
    val stageBot by animateColorAsState(
        targetValue = when {
            kind == DesktopWelcomeKind.POST_UPDATE -> Color(0xFF0066FF)
            isRegister -> Color(0xFF288EFF)
            else -> Color(0xFF0052D9)
        },
        animationSpec = tween(460, easing = FastOutSlowInEasing),
    )
    val curveShift by animateFloatAsState(
        targetValue = if (isRegister) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 260f),
    )
    val splitFraction by animateFloatAsState(
        targetValue = if (bloomActive) 1f else 0.43f,
        animationSpec = tween(560, easing = FastOutSlowInEasing),
    )
    val rightContentAlpha by animateFloatAsState(
        targetValue = if (bloomActive) 0f else 1f,
        animationSpec = tween(360, delayMillis = if (bloomActive) 0 else 160, easing = FastOutSlowInEasing),
    )

    val versionShort = remember {
        DesktopUpdateChecker.CURRENT_VERSION.split('.').take(2).joinToString(".")
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.canvas)
            .onPreviewKeyEvent { exiting || bloomActive }
            .pointerInput(exiting, bloomActive) {
                if (exiting || bloomActive) awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            },
    ) {
        // Right form / release notes canvas
        Box(
            modifier = Modifier
                .fillMaxSize()
                .alpha(rightContentAlpha),
        ) {
            Row(Modifier.fillMaxSize()) {
                Spacer(Modifier.fillMaxWidth(0.43f))
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(start = 42.dp, end = 42.dp, top = 56.dp, bottom = 30.dp),
                ) {
                    if (config != null) {
                        val invitePolicy = config.policy
                        Column(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .widthIn(max = 368.dp)
                                .fillMaxWidth()
                                .padding(vertical = 36.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(22.dp),
                        ) {
                            AnimatedContent(
                                targetState = isRegister,
                                transitionSpec = {
                                    fadeIn(tween(200)) togetherWith fadeOut(tween(130))
                                },
                                label = "welcome_title",
                            ) { reg ->
                                Text(
                                    text = if (reg) s.createAccount else s.welcomeBack,
                                    style = WispDesktopType.hero.copy(fontSize = 28.sp, fontWeight = FontWeight.Bold),
                                    color = c.ink,
                                )
                            }

                            AnimatedContent(
                                targetState = isRegister,
                                transitionSpec = {
                                    val dir = if (targetState) 1 else -1
                                    (fadeIn(tween(220, easing = FastOutSlowInEasing)) +
                                        slideInHorizontally(tween(240, easing = FastOutSlowInEasing)) { (it * 0.08f * dir).toInt() }) togetherWith
                                        (fadeOut(tween(140)) +
                                            slideOutHorizontally(tween(170, easing = FastOutSlowInEasing)) { (-it * 0.06f * dir).toInt() })
                                },
                                label = "welcome_fields",
                            ) { registering ->
                                Column(verticalArrangement = Arrangement.spacedBy(11.dp)) {
                                    if (!registering) {
                                        DesktopTextField(
                                            value = loginIdentifier,
                                            onValueChange = { if (!busy) loginIdentifier = it },
                                            placeholder = "邮箱或用户名",
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        DesktopTextField(
                                            value = password,
                                            onValueChange = { if (!busy) password = it },
                                            placeholder = "密码",
                                            visualTransformation = PasswordVisualTransformation(),
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    } else {
                                        DesktopTextField(
                                            value = regUsername,
                                            onValueChange = { if (!busy) regUsername = it },
                                            placeholder = "用户名（3 至 32 位）",
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        DesktopTextField(
                                            value = password,
                                            onValueChange = { if (!busy) password = it },
                                            placeholder = "设置密码（建议 8 位以上，含大小写字母、数字或符号）",
                                            visualTransformation = PasswordVisualTransformation(),
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        DesktopTextField(
                                            value = regEmail,
                                            onValueChange = { if (!busy) regEmail = it },
                                            placeholder = "邮箱地址",
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        DesktopTextField(
                                            value = inviteCode,
                                            onValueChange = { if (!busy) inviteCode = it.uppercase() },
                                            placeholder = invitePolicy.placeholder,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                }
                            }

                            val trimmedUser = regUsername.trim()
                            val canSubmit = if (isRegister) {
                                !busy &&
                                    trimmedUser.toByteArray(Charsets.UTF_8).size in 3..32 &&
                                    trimmedUser.none(Char::isWhitespace) &&
                                    DesktopCloudService.validNewPassword(password) &&
                                    regEmail.trim().contains("@") &&
                                    invitePolicy.accepts(inviteCode)
                            } else {
                                !busy && loginIdentifier.trim().isNotEmpty() && password.isNotEmpty()
                            }

                            DesktopButton(
                                text = if (busy) "请稍候…" else if (isRegister) s.createAccount else s.signInAction,
                                primary = true,
                                enabled = canSubmit,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    if (busy) return@DesktopButton
                                    busy = true
                                    authScope.launch {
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
                                                toast.success(if (isRegister) "注册并登录成功" else "登录成功")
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

                            if (config.providers.isNotEmpty()) {
                                ThirdPartyProviderSlot(s.orContinueWith, config.providers, enabled = !busy)
                            }
                        }

                        // Footer row: bottom-left mode switch, bottom-right "稍后再说"
                        Row(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextActionLink(
                                text = if (isRegister) s.hasAccountAction else s.noAccountAction,
                                color = c.accent,
                                onClick = { if (!busy) isRegister = !isRegister },
                            )
                            TextActionLink(
                                text = s.skipForNow,
                                color = c.quiet,
                                onClick = { if (!busy) onFinish() },
                            )
                        }
                    } else {
                        // Post-update screen: title "更新内容" (no subtitle, no Wisp 2.5 duplicate), breathable non-scrolling 2x2 grid
                        val highlightIcons = remember {
                            listOf(
                                Icons.AutoMirrored.Outlined.AltRoute,
                                Icons.Outlined.QueryStats,
                                Icons.Outlined.Lock,
                                Icons.Outlined.Language,
                            )
                        }
                        val items = s.whatsNewItems
                        Column(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .widthIn(max = 428.dp)
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(26.dp),
                        ) {
                            Text(
                                text = s.whatsNewTitle,
                                style = WispDesktopType.hero.copy(fontSize = 28.sp, fontWeight = FontWeight.Bold),
                                color = c.ink,
                            )

                            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                for (rowIdx in 0 until items.size step 2) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                                    ) {
                                        for (colOffset in 0..1) {
                                            val idx = rowIdx + colOffset
                                            if (idx < items.size) {
                                                UpdateHighlightTile(
                                                    icon = highlightIcons[idx % highlightIcons.size],
                                                    title = items[idx],
                                                    modifier = Modifier.weight(1f),
                                                )
                                            } else {
                                                Spacer(Modifier.weight(1f))
                                            }
                                        }
                                    }
                                }
                            }

                            Spacer(Modifier.height(4.dp))

                            DesktopButton(
                                text = s.continueUsing,
                                primary = true,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = onFinish,
                            )
                        }
                    }
                }
            }
        }

        // Left Organic Curved Fluid Stage (shrinks gracefully from 100% Brand Bloom to 43% split)
        Box(modifier = Modifier.fillMaxSize()) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val edgeX = w * splitFraction
                val waveAmp = if (splitFraction >= 0.98f) 0f else w * 0.036f
                val ctrl1X = edgeX + waveAmp * (1f - 1.6f * curveShift)
                val ctrl2X = edgeX - waveAmp * (1f - 1.6f * curveShift)

                val stagePath = Path().apply {
                    moveTo(0f, 0f)
                    lineTo(edgeX, 0f)
                    cubicTo(ctrl1X, h * 0.34f, ctrl2X, h * 0.68f, edgeX, h)
                    lineTo(0f, h)
                    close()
                }
                drawPath(
                    path = stagePath,
                    brush = Brush.linearGradient(
                        colors = listOf(stageTop, stageBot),
                        start = Offset(0f, 0f),
                        end = Offset(edgeX, h),
                    ),
                )
                // Soft upper-left atmospheric sheen
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color.White.copy(alpha = 0.16f), Color.Transparent),
                        center = Offset(edgeX * 0.32f, h * 0.24f),
                        radius = h * 0.52f,
                    ),
                    center = Offset(edgeX * 0.32f, h * 0.24f),
                    radius = h * 0.52f,
                )
            }

            // Brand emblem: centered during Bloom, glides cleanly to top-left in Split state
            val emblemScale by animateFloatAsState(
                targetValue = if (bloomActive) 1.45f else 1f,
                animationSpec = tween(520, easing = FastOutSlowInEasing),
            )
            if (bloomActive) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    WispBrandMark(size = 56.dp, modifier = Modifier.scale(emblemScale))
                }
            } else {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(start = 32.dp, top = 28.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    WispBrandMark(size = 30.dp)
                    Text(
                        text = "Wisp",
                        style = WispDesktopType.heading.copy(fontSize = 18.sp, fontWeight = FontWeight.Bold),
                        color = Color.White,
                    )
                    if (kind == DesktopWelcomeKind.POST_UPDATE) {
                        Text(
                            text = "v$versionShort",
                            style = WispDesktopType.monoStrong.copy(fontSize = 11.5.sp),
                            color = Color.White.copy(alpha = 0.92f),
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color.White.copy(alpha = 0.16f))
                                .padding(horizontal = 7.dp, vertical = 2.dp),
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

@Composable
private fun UpdateHighlightTile(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
) {
    val c = LocalDesktopColors.current
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(c.surfaceSubtle)
            .border(0.8.dp, c.surfaceBorder, shape)
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(c.accentSoft),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = c.accent,
                modifier = Modifier.size(17.dp),
            )
        }
        Text(
            text = title,
            style = WispDesktopType.bodyStrong.copy(fontSize = 14.sp),
            color = c.ink,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun ThirdPartyProviderSlot(
    label: String,
    providers: List<DesktopAuthProvider>,
    enabled: Boolean,
) {
    val c = LocalDesktopColors.current
    val toast = LocalDesktopToast.current
    val scope = rememberCoroutineScope()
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
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            providers.forEach { provider ->
                DesktopButton(
                    text = provider.label,
                    modifier = Modifier.weight(1f),
                    enabled = enabled,
                    onClick = {
                        scope.launch {
                            val opened = withContext(Dispatchers.IO) {
                                runCatching {
                                    Desktop.getDesktop().browse(URI(provider.authUrl))
                                }.isSuccess
                            }
                            if (!opened) toast.warning("未能打开系统浏览器")
                        }
                    },
                )
            }
        }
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
