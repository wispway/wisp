package com.wisp.app.feature.account

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.foundation.text.KeyboardActions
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.R
import com.wisp.app.data.SyncUiStatus
import com.wisp.app.data.WispAccountState
import com.wisp.app.data.WispDeviceSession
import com.wisp.app.service.cloud.CloudResult
import com.wisp.app.ui.Chevron
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LaterButton
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.PageTitleBar
import com.wisp.app.ui.Panel
import com.wisp.app.ui.PrimaryButton
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.RowSymbol
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetHint
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.SmallSpinner
import com.wisp.app.ui.ToggleRow
import com.wisp.app.ui.WispAlert
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispPage
import com.wisp.app.ui.WispRow
import com.wisp.app.ui.WispTextField
import com.wisp.app.ui.WispType
import com.wisp.app.ui.relativeTime
import com.wisp.app.ui.rowPressFeedback
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Apple Settings-grade top Account card (v1.8.0):
 * Sculptural iOS-style silhouette avatar when signed out, luminous monogram when signed in.
 */
@Composable
fun AccountSettingsCard(
    accountState: WispAccountState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalWispColors.current
    val session = accountState.session
    Panel(padding = PaddingValues(0.dp), modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .rowPressFeedback(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AccountAvatar(username = session?.username, size = 48.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = session?.username ?: "Wisp 账号",
                    style = WispType.bodyStrong.copy(fontSize = 17.sp, fontWeight = FontWeight.SemiBold),
                    color = c.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                val (subText, subColor) = when {
                    session == null -> "跨端同步与配置备份" to c.mid
                    accountState.syncStatus == SyncUiStatus.SYNCING -> "正在同步…" to c.accent
                    accountState.syncStatus == SyncUiStatus.ERROR -> "同步未完成" to c.warn
                    session.syncEnabled -> "云同步已开启" to c.mid
                    else -> "已登录" to c.mid
                }
                Text(
                    text = subText,
                    style = WispType.caption,
                    color = subColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Chevron()
        }
    }
}

/**
 * Flagship iOS-style sculptural account avatar:
 * - Signed out: metallic cool-slate vertical gradient disc with a clean solid white Apple-grade
 *   head & shoulder silhouette anchored seamlessly into the lower boundary + subtle top specular rim.
 * - Signed in: layered luminous ice-to-cobalt gradient disc with crisp optically centered monogram.
 */
@Composable
private fun AccountAvatar(username: String?, size: Dp) {
    val c = LocalWispColors.current
    if (username.isNullOrBlank()) {
        val bgTop = if (c.dark) Color(0xFF424A59) else Color(0xFFC9D1DE)
        val bgBottom = if (c.dark) Color(0xFF262B35) else Color(0xFF99A4B8)
        val figureColor = if (c.dark) Color(0xFFE7ECF5).copy(alpha = 0.90f) else Color.White.copy(alpha = 0.96f)
        val rimBrush = Brush.verticalGradient(
            listOf(
                Color.White.copy(alpha = if (c.dark) 0.16f else 0.55f),
                Color.Transparent,
            ),
        )
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(Brush.verticalGradient(listOf(bgTop, bgBottom)))
                .border(0.6.dp, rimBrush, CircleShape),
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val w = this.size.width
                val h = this.size.height
                drawCircle(
                    color = figureColor,
                    radius = w * 0.185f,
                    center = Offset(w * 0.5f, h * 0.385f),
                )
                drawOval(
                    color = figureColor,
                    topLeft = Offset(w * 0.155f, h * 0.615f),
                    size = Size(w * 0.69f, h * 0.56f),
                )
            }
        }
    } else {
        val initial = username.trim().first().uppercaseChar().toString()
        val rimBrush = Brush.verticalGradient(
            listOf(Color.White.copy(alpha = 0.38f), Color.Transparent),
        )
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(
                    Brush.verticalGradient(
                        listOf(Color(0xFF56B2FF), Color(0xFF0A7AFF), Color(0xFF0055D4)),
                    ),
                )
                .border(0.6.dp, rimBrush, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = initial,
                style = WispType.heroTitle.copy(
                    fontSize = (size.value * 0.41f).sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = Color.White,
            )
        }
    }
}

/** Crisp 1st-party sculpted Wisp brand squircle (clean, zero decorative rings). */
@Composable
private fun WispBrandMark(size: Dp = 56.dp) {
    val c = LocalWispColors.current
    val shape = RoundedCornerShape(size * 0.27f)
    Box(
        modifier = Modifier
            .size(size)
            .shadow(
                elevation = if (c.dark) 0.dp else 10.dp,
                shape = shape,
                ambientColor = c.accent.copy(alpha = 0.32f),
                spotColor = c.accent.copy(alpha = 0.32f),
            )
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF4CA8FF), Color(0xFF0A72FF), Color(0xFF0648B8)),
                ),
            )
            .border(0.75.dp, Color.White.copy(alpha = 0.28f), shape),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(R.drawable.ic_launcher_foreground),
            contentDescription = null,
            modifier = Modifier.size(size).scale(1.26f),
        )
    }
}

/**
 * Dedicated Wisp Account & Cloud Sync screen (v1.8.0):
 * - Signed out: True iOS 18 Apple Account / Things 3 / Linear hierarchy — cardless full-canvas layout,
 *   strong typographic anchor at top, single progressive focus field (Username -> Continue -> Password),
 *   and unmistakable full-width primary CTA anchored in the bottom thumb zone (with quiet secondary link).
 * - Signed in: Monogram profile header, sync controls, device management, and non-destructive sign-out.
 */
@Composable
fun AccountScreen(
    graph: AppGraph,
    sheets: SheetController,
    onBack: () -> Unit,
) {
    val accountState by graph.accountStore.state.collectAsStateWithLifecycle()
    val session = accountState.session

    if (session == null) {
        SignedOutAccountScreen(graph = graph, onBack = onBack)
    } else {
        BackHandler(onBack = onBack)
        WispPage(
            title = "Wisp 账号",
            onBack = onBack,
            contentPadding = PaddingValues(bottom = 32.dp),
        ) {
            SignedInAccountContent(
                graph = graph,
                accountState = accountState,
                sheets = sheets,
            )
        }
    }
}

@Composable
private fun SignedOutAccountScreen(
    graph: AppGraph,
    onBack: () -> Unit,
) {
    val c = LocalWispColors.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    var isRegister by rememberSaveable { mutableStateOf(false) }
    var step by rememberSaveable { mutableIntStateOf(0) } // 0 = 用户名, 1 = 密码(+邮箱)
    var username by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var feedbackIsError by remember { mutableStateOf(false) }

    val passwordFocus = remember { FocusRequester() }
    val emailFocus = remember { FocusRequester() }

    // Hardware/gesture Back in Step 2 gracefully steps back to Step 1 first (native iOS feel)
    BackHandler {
        if (step == 1 && !busy) {
            step = 0
            password = ""
            feedback = null
        } else {
            onBack()
        }
    }

    LaunchedEffect(step) {
        if (step == 1) {
            delay(130L)
            runCatching { passwordFocus.requestFocus() }
        }
    }

    val cleanUser = username.trim()
    val usernameReady = cleanUser.length in 3..32
    val passwordReady = password.length >= 8

    fun advanceToPassword() {
        if (!usernameReady) {
            feedback = "用户名需为 3 至 32 位字符"
            feedbackIsError = true
            return
        }
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        feedback = null
        step = 1
    }

    fun submitCredentials() {
        if (busy) return
        if (!usernameReady) {
            step = 0
            feedback = "用户名需为 3 至 32 位字符"
            feedbackIsError = true
            return
        }
        if (!passwordReady) {
            feedback = "密码至少需要 8 位"
            feedbackIsError = true
            return
        }
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        busy = true
        feedback = null
        scope.launch {
            val res = if (isRegister) {
                graph.cloudService.register(cleanUser, password, email)
            } else {
                graph.cloudService.login(cleanUser, password)
            }
            busy = false
            when (res) {
                is CloudResult.Success -> {
                    password = ""
                    feedback = null
                }
                is CloudResult.Unavailable -> {
                    feedback = res.message
                    feedbackIsError = false
                }
                is CloudResult.Error -> {
                    feedback = res.message
                    feedbackIsError = true
                }
            }
        }
    }

    // True full-viewport iOS 18 layout: top content + flexible whitespace + thumb-anchored bottom dock
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.paper)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 24.dp),
    ) {
        // Minimal navigation bar (Back button only; steps back from Step 2 -> Step 1 naturally)
        PageTitleBar(
            title = "",
            onBack = {
                if (step == 1 && !busy) {
                    step = 0
                    password = ""
                    feedback = null
                } else {
                    onBack()
                }
            },
        )

        // Scrollable upper zone so small screens with keyboard open never clip
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(22.dp))

            // Tier 1 Header Anchor: Clean Wisp icon + Large Bold iOS Title 1 + concise 1-line subtitle
            WispBrandMark(size = 56.dp)
            Spacer(Modifier.height(20.dp))
            AnimatedContent(
                targetState = isRegister,
                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(130)) },
                label = "iosAuthTitle",
            ) { reg ->
                Text(
                    text = if (reg) "创建 Wisp 账号" else "Wisp 账号",
                    style = WispType.title.copy(
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.6).sp,
                    ),
                    color = c.ink,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(8.dp))
            AnimatedContent(
                targetState = Triple(isRegister, step, cleanUser),
                transitionSpec = { fadeIn(tween(170)) togetherWith fadeOut(tween(130)) },
                label = "iosAuthSub",
            ) { (reg, curStep, usr) ->
                val sub = when {
                    curStep == 1 && reg -> "为 $usr 设置登录密码"
                    curStep == 1 -> "输入 $usr 的密码以继续"
                    reg -> "创建一个账号以跨端同步"
                    else -> "登录以同步规则、场景与加密配置"
                }
                Text(
                    text = sub,
                    style = WispType.body.copy(fontSize = 15.sp),
                    color = c.mid,
                    textAlign = TextAlign.Center,
                )
            }

            Spacer(Modifier.height(34.dp))

            // Tier 1 Action Core: Native iOS grouped surface directly on canvas (NO card-in-card!)
            val fieldSurfaceShape = RoundedCornerShape(14.dp)
            val surfaceBg = if (c.dark) Color(0xFF15171D) else Color.White
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(fieldSurfaceShape)
                    .background(surfaceBg)
                    .border(0.75.dp, c.cardBorder, fieldSurfaceShape),
            ) {
                if (step == 0) {
                    NativeInputRow(
                        value = username,
                        onValueChange = { username = it; feedback = null },
                        placeholder = "用户名",
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Ascii,
                            imeAction = ImeAction.Next,
                        ),
                        keyboardActions = KeyboardActions(onNext = { advanceToPassword() }),
                        trailing = if (username.isNotEmpty()) {
                            {
                                Box(
                                    modifier = Modifier
                                        .size(32.dp)
                                        .clip(CircleShape)
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null,
                                            role = Role.Button,
                                            onClick = { username = ""; feedback = null },
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(WispIcons.Close, contentDescription = "清除", tint = c.quiet, modifier = Modifier.size(14.dp))
                                }
                            }
                        } else null,
                    )
                } else {
                    // Locked username row at top of unified native grouped container
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = cleanUser,
                            style = WispType.bodyStrong,
                            color = c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        RowAction(
                            text = "更改",
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                step = 0
                                password = ""
                                feedback = null
                            },
                        )
                    }
                }

                // Apple Progressive Reveal: Password (+ optional Email on Register) expands seamlessly below hairline
                AnimatedVisibility(
                    visible = step == 1,
                    enter = fadeIn(tween(200)) + expandVertically(
                        animationSpec = spring(dampingRatio = 0.85f, stiffness = 380f),
                    ),
                    exit = fadeOut(tween(130)) + shrinkVertically(tween(160)),
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        InsetDivider(16.dp)
                        NativeInputRow(
                            value = password,
                            onValueChange = { password = it; feedback = null },
                            placeholder = if (isRegister) "设置密码  至少 8 位" else "密码",
                            modifier = Modifier.focusRequester(passwordFocus),
                            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                                imeAction = if (isRegister) ImeAction.Next else ImeAction.Done,
                            ),
                            keyboardActions = KeyboardActions(
                                onNext = { runCatching { emailFocus.requestFocus() } },
                                onDone = { submitCredentials() },
                            ),
                            trailing = {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null,
                                            role = Role.Button,
                                            onClick = { showPassword = !showPassword },
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        if (showPassword) WispIcons.EyeOff else WispIcons.Eye,
                                        contentDescription = if (showPassword) "隐藏密码" else "显示密码",
                                        tint = c.mid,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            },
                        )
                        if (isRegister) {
                            InsetDivider(16.dp)
                            NativeInputRow(
                                value = email,
                                onValueChange = { email = it; feedback = null },
                                placeholder = "邮箱 选填",
                                modifier = Modifier.focusRequester(emailFocus),
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Email,
                                    imeAction = ImeAction.Done,
                                ),
                                keyboardActions = KeyboardActions(onDone = { submitCredentials() }),
                            )
                        }
                    }
                }
            }

            // Thin 3-segment strength bar only while creating a password
            AnimatedVisibility(visible = step == 1 && isRegister && password.isNotEmpty()) {
                Box(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                    PasswordStrengthBar(password)
                }
            }

            // Actionable feedback message (only visible on validation or server response)
            AnimatedVisibility(visible = !feedback.isNullOrBlank()) {
                Text(
                    text = feedback.orEmpty(),
                    style = WispType.caption,
                    color = if (feedbackIsError) c.warn else c.mid,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                )
            }
        }

        // Bottom Thumb-Zone Action Dock (Unmistakable Primary CTA + Quiet Secondary Link)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp, bottom = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PrimaryButton(
                text = when {
                    step == 0 -> "继续"
                    isRegister -> "创建账号"
                    else -> "登录"
                },
                busy = busy,
                enabled = if (step == 0) usernameReady else passwordReady,
                onClick = {
                    if (step == 0) advanceToPassword() else submitCredentials()
                },
                modifier = Modifier.heightIn(min = 52.dp),
            )
            Spacer(Modifier.height(6.dp))
            LaterButton(
                text = if (isRegister) "已有账号，直接登录" else "创建新账号",
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    isRegister = !isRegister
                    step = 0
                    password = ""
                    feedback = null
                },
            )
        }
    }
}

/** Crisp full-width native iOS input row inside a unified grouped field surface. */
@Composable
private fun NativeInputRow(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = LocalWispColors.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .background(if (focused) c.accent.copy(alpha = if (c.dark) 0.06f else 0.03f) else Color.Transparent)
            .padding(start = 16.dp, end = if (trailing != null) 10.dp else 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) {
                Text(placeholder, style = WispType.body.copy(fontSize = 16.sp), color = c.quiet, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                interactionSource = interaction,
                visualTransformation = visualTransformation,
                keyboardOptions = keyboardOptions,
                keyboardActions = keyboardActions,
                textStyle = WispType.body.copy(fontSize = 16.sp, color = c.ink),
                cursorBrush = SolidColor(c.accent),
                modifier = modifier.fillMaxWidth(),
            )
        }
        trailing?.invoke()
    }
}

/** Restrained 3-segment cool-blue password strength cue (zero prose clutter). */
@Composable
private fun PasswordStrengthBar(password: String) {
    val c = LocalWispColors.current
    val hasLetter = password.any { it.isLetter() }
    val hasDigit = password.any { it.isDigit() }
    val hasSymbol = password.any { !it.isLetterOrDigit() }
    val level = when {
        password.length >= 12 && ((hasLetter && hasDigit) || hasSymbol) -> 3
        password.length >= 8 && (hasLetter && hasDigit) -> 2
        password.length >= 8 -> 1
        else -> 0
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (i in 1..3) {
            val active = i <= level
            val barColor by animateColorAsState(
                targetValue = when {
                    !active -> c.track
                    level == 1 -> Color(0xFF7BB8FF)
                    level == 2 -> Color(0xFF389BFF)
                    else -> c.accent
                },
                animationSpec = tween(180),
                label = "strength$i",
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(3.dp)
                    .clip(CircleShape)
                    .background(barColor),
            )
        }
    }
}

@Composable
private fun SignedInAccountContent(
    graph: AppGraph,
    accountState: WispAccountState,
    sheets: SheetController,
) {
    val c = LocalWispColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val session = accountState.session ?: return
    var confirmSignOut by remember { mutableStateOf(false) }
    var revokingId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(session.accountId) {
        graph.cloudService.refreshDevices()
    }

    fun runSync(passphrase: String? = null) {
        if (accountState.syncStatus == SyncUiStatus.SYNCING) return
        scope.launch {
            when (val res = graph.cloudService.syncNow(passphrase)) {
                is CloudResult.Success -> Toast.makeText(context, "同步完成", Toast.LENGTH_SHORT).show()
                is CloudResult.Unavailable -> Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                is CloudResult.Error -> Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AccountAvatar(username = session.username, size = 64.dp)
        Spacer(Modifier.height(12.dp))
        Text(session.username, style = WispType.heroTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val sub = session.email?.takeIf { it.isNotBlank() }
        if (!sub.isNullOrBlank()) {
            Spacer(Modifier.height(3.dp))
            Text(sub, style = WispType.caption, color = c.mid, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }

    GroupTitle("云同步", top = 2.dp, bottom = 6.dp)
    Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 14.dp)) {
        ToggleRow(
            title = "规则与场景同步",
            checked = session.syncEnabled,
            onChange = { on ->
                scope.launch { graph.accountStore.updateSyncPreferences(syncEnabled = on) }
            },
        )
        InsetDivider(16.dp)
        ToggleRow(
            title = "加密配置库",
            subtitle = "本机端到端加密",
            checked = session.vaultEnabled,
            onChange = { on ->
                scope.launch { graph.accountStore.updateSyncPreferences(vaultEnabled = on) }
            },
        )
        InsetDivider(16.dp)
        val syncing = accountState.syncStatus == SyncUiStatus.SYNCING
        val syncValue = when {
            syncing -> "同步中"
            accountState.syncStatus == SyncUiStatus.ERROR -> "同步失败"
            session.lastSyncedAtMs > 0L -> relativeTime(java.time.Instant.ofEpochMilli(session.lastSyncedAtMs).toString())
            else -> "未同步"
        }
        WispRow(
            title = "立即同步",
            subtitle = accountState.lastError,
            titleColor = if (syncing) c.mid else c.accent,
            value = syncValue,
            valueColor = if (accountState.syncStatus == SyncUiStatus.ERROR) c.warn else c.mid,
            trailing = if (syncing) {
                { SmallSpinner(size = 16.dp) }
            } else null,
            chevron = false,
            onClick = if (syncing) null else ({
                if (session.vaultEnabled) {
                    sheets.open(SheetSpec("vault-passphrase") { ctl ->
                        VaultPassphraseSheet(controller = ctl) { pass ->
                            ctl.close()
                            runSync(pass)
                        }
                    })
                } else {
                    runSync(null)
                }
            }),
        )
    }

    GroupTitle("已登录设备", top = 2.dp, bottom = 6.dp)
    Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 14.dp)) {
        val devices = session.devices.ifEmpty {
            listOf(
                WispDeviceSession(
                    deviceId = accountState.deviceId,
                    name = "本机",
                    platform = "android",
                    lastSeenAtMs = System.currentTimeMillis(),
                    current = true,
                ),
            )
        }
        devices.forEachIndexed { idx, device ->
            if (idx > 0) InsetDivider(52.dp)
            val platformName = when (device.platform.lowercase()) {
                "android" -> "Android"
                "windows" -> "Windows"
                "macos" -> "macOS"
                "ios" -> "iOS"
                else -> device.platform.ifBlank { "设备" }
            }
            val sub = if (device.current) {
                "$platformName  当前设备"
            } else if (device.lastSeenAtMs > 0L) {
                "$platformName  ${relativeTime(java.time.Instant.ofEpochMilli(device.lastSeenAtMs).toString())}"
            } else {
                platformName
            }
            WispRow(
                title = device.name.ifBlank { platformName },
                subtitle = sub,
                leading = { RowSymbol(WispIcons.Devices, tint = if (device.current) c.accent else c.mid) },
                chevron = false,
                trailing = if (!device.current) {
                    {
                        if (revokingId == device.deviceId) {
                            SmallSpinner(size = 16.dp)
                        } else {
                            RowAction(
                                text = "下线",
                                onClick = {
                                    revokingId = device.deviceId
                                    scope.launch {
                                        val r = graph.cloudService.revokeDevice(device.deviceId)
                                        revokingId = null
                                        if (r is CloudResult.Error) {
                                            Toast.makeText(context, r.message, Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                },
                                color = c.red,
                            )
                        }
                    }
                } else null,
            )
        }
    }

    Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 14.dp)) {
        WispRow(
            title = "退出登录",
            titleColor = c.red,
            chevron = false,
            onClick = { confirmSignOut = true },
        )
    }

    if (confirmSignOut) {
        WispAlert(
            title = "退出登录",
            message = "仅断开云端同步，本机配置与规则全部保留",
            confirmText = "退出登录",
            danger = true,
            onConfirm = {
                confirmSignOut = false
                scope.launch { graph.cloudService.logout() }
            },
            onDismiss = { confirmSignOut = false },
        )
    }
}

@Composable
private fun VaultPassphraseSheet(
    controller: SheetController,
    onConfirm: (String) -> Unit,
) {
    val c = LocalWispColors.current
    var passphrase by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    SheetHeader(title = "加密配置库口令", controller = controller)
    WispTextField(
        value = passphrase,
        onValueChange = { passphrase = it; error = null },
        label = "同步口令",
        placeholder = "仅在本机加密，不会上传明文",
        visualTransformation = PasswordVisualTransformation(),
    )
    if (error != null) {
        Text(error!!, style = WispType.caption, color = c.warn, modifier = Modifier.padding(start = 2.dp, top = 6.dp))
    }
    PrimaryButton(
        text = "加密并同步",
        enabled = passphrase.isNotEmpty(),
        onClick = {
            if (passphrase.length < 6) {
                error = "口令至少需要 6 位"
            } else {
                onConfirm(passphrase)
            }
        },
        modifier = Modifier.padding(top = 14.dp),
    )
    SheetHint("请妥善保存口令，遗忘后无法解密云端配置库")
}
