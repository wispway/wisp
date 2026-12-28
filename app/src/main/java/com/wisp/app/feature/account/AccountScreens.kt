package com.wisp.app.feature.account

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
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
import com.wisp.app.service.cloud.AndroidOAuthBus
import com.wisp.app.service.cloud.CloudAuthProvider
import com.wisp.app.service.cloud.CloudResult
import com.wisp.app.service.cloud.WispCloudService
import com.wisp.app.service.cloud.SyncSnapshotItem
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
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.SmallSpinner
import com.wisp.app.ui.ToggleRow
import com.wisp.app.ui.WispAlert
import com.wisp.app.ui.WispEmptyRow
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispLoadingRow
import com.wisp.app.ui.WispPage
import com.wisp.app.ui.WispRow
import com.wisp.app.ui.WispTextField
import com.wisp.app.ui.WispType
import com.wisp.app.ui.relativeTime
import com.wisp.app.ui.rowPressFeedback
import com.wisp.core.util.AvatarPolicy
import com.wisp.core.util.Hashing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit

/**
 * Top Account card shown in Settings once a cloud server is configured or signed in.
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
            AccountAvatar(username = session?.username, avatarUrl = session?.avatarUrl, size = 48.dp)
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

// The cache is optional: on a failed atomic replacement keep the old image intact.
internal fun writeAvatarAtomic(target: File, bytes: ByteArray) {
    val tmp = File.createTempFile("avatar-", ".tmp", target.parentFile)
    try {
        tmp.writeBytes(bytes)
        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } finally {
        tmp.delete()
    }
}

private object AndroidAvatarCache {
    private const val MAX_BYTES = 2 * 1024 * 1024
    private const val MAX_DISK_ENTRIES = 8
    private val cache = LruCache<String, ImageBitmap>(24)
    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    fun get(url: String): ImageBitmap? = synchronized(cache) { cache.get(url) }

    private fun diskDir(cacheDir: File): File = File(cacheDir, "wisp_avatars")

    private fun diskFile(cacheDir: File, url: String): File =
        File(diskDir(cacheDir), "${Hashing.sha256Hex(url.toByteArray(Charsets.UTF_8))}.img")

    private fun decodeTrustedBytes(bytes: ByteArray): ImageBitmap? {
        if (bytes.isEmpty() || bytes.size > MAX_BYTES) return null
        return runCatching {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            if (!AvatarPolicy.canDecode(options.outWidth, options.outHeight)) return@runCatching null
            options.inJustDecodeBounds = false
            options.inSampleSize = 1
            while (maxOf(options.outWidth, options.outHeight) > 256 * options.inSampleSize) {
                options.inSampleSize *= 2
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
        }.getOrNull()
    }

    private fun saveToDisk(cacheDir: File, url: String, bytes: ByteArray) {
        val dir = diskDir(cacheDir)
        dir.mkdirs()
        val target = diskFile(cacheDir, url)
        writeAvatarAtomic(target, bytes)
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".img") } ?: return
        if (files.size > MAX_DISK_ENTRIES) {
            files.sortedBy { it.lastModified() }
                .take(files.size - MAX_DISK_ENTRIES)
                .forEach { runCatching { it.delete() } }
        }
    }

    suspend fun load(url: String, cacheDir: File? = null): ImageBitmap? = withContext(Dispatchers.IO) {
        if (AvatarPolicy.trustedUrl(url) == null) return@withContext null
        get(url)?.let { return@withContext it }

        if (cacheDir != null) {
            val file = diskFile(cacheDir, url)
            if (file.isFile && file.length() in 1..MAX_BYTES) {
                val diskBytes = runCatching { file.readBytes() }.getOrNull()
                val diskBmp = diskBytes?.let(::decodeTrustedBytes)
                if (diskBmp != null) {
                    runCatching { file.setLastModified(System.currentTimeMillis()) }
                    synchronized(cache) { cache.put(url, diskBmp) }
                    return@withContext diskBmp
                } else {
                    runCatching { file.delete() }
                }
            }
        }

        val bytes = runCatching {
            val req = Request.Builder().url(url).get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val stream = resp.body?.byteStream() ?: return@use null
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = stream.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > MAX_BYTES) return@use null
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        }.getOrNull() ?: return@withContext null
        val bmp = decodeTrustedBytes(bytes) ?: return@withContext null
        if (cacheDir != null) {
            runCatching { saveToDisk(cacheDir, url, bytes) }
        }
        synchronized(cache) { cache.put(url, bmp) }
        bmp
    }
}

@Composable
private fun AccountAvatar(username: String?, avatarUrl: String? = null, size: Dp) {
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
        val context = LocalContext.current
        val cleanUrl = AvatarPolicy.trustedUrl(avatarUrl)
        var bitmap by remember(cleanUrl) { mutableStateOf(cleanUrl?.let(AndroidAvatarCache::get)) }
        LaunchedEffect(cleanUrl) {
            if (cleanUrl != null && bitmap == null) {
                bitmap = AndroidAvatarCache.load(cleanUrl, context.cacheDir)
            }
        }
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
            val img = bitmap
            if (img != null) {
                Image(
                    bitmap = img,
                    contentDescription = username,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(size).clip(CircleShape),
                )
            } else {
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
}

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

@Composable
fun AccountScreen(
    graph: AppGraph,
    sheets: SheetController,
    onBack: () -> Unit,
) {
    val accountState by graph.accountStore.state.collectAsStateWithLifecycle()
    val session = accountState.session

    if (session == null) {
        SignedOutAccountScreen(
            graph = graph,
            accountState = accountState,
            onBack = onBack,
        )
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

// Older installs can still target a self-hosted service after sign-out. Keep
// that destination visible without exposing the server editor or a URL path.
internal fun customServerOrigin(url: String?): String? {
    val uri = url?.let { runCatching { URI(it) }.getOrNull() } ?: return null
    if (uri.host == null || uri.rawUserInfo != null) return null
    return "${uri.scheme}://${uri.rawAuthority}"
}

@Composable
internal fun CustomServerNotice(url: String?) {
    val origin = remember(url) { customServerOrigin(url) } ?: return
    Text("自定义服务器：$origin", style = WispType.caption, color = LocalWispColors.current.mid)
}

@Composable
private fun SignedOutAccountScreen(
    graph: AppGraph,
    accountState: WispAccountState,
    onBack: () -> Unit,
) {
    val c = LocalWispColors.current
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    var isRegister by rememberSaveable { mutableStateOf(false) }
    var step by rememberSaveable { mutableIntStateOf(0) } // Login: 0=邮箱/用户名, 1=密码; Register: 统一四栏（用户名/密码/邮箱/邀请码）
    var identifier by rememberSaveable { mutableStateOf("") }
    var regUsername by rememberSaveable { mutableStateOf("") }
    var regEmail by rememberSaveable { mutableStateOf("") }
    val serverUrl = graph.cloudService.effectiveBaseUrl(accountState)
    var password by remember(serverUrl, isRegister) { mutableStateOf("") }
    var inviteCode by remember(serverUrl, isRegister) { mutableStateOf("") }
    var requireInvite by remember(serverUrl, isRegister) { mutableStateOf(false) }
    var oauthProviders by remember(serverUrl) { mutableStateOf<List<CloudAuthProvider>>(emptyList()) }
    var registrationAttempt by remember { mutableIntStateOf(0) }
    var showPassword by remember(serverUrl, isRegister, step) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var feedbackIsError by remember { mutableStateOf(false) }

    val passwordFocus = remember { FocusRequester() }
    val emailFocus = remember { FocusRequester() }
    val inviteFocus = remember { FocusRequester() }

    LaunchedEffect(isRegister, serverUrl, registrationAttempt) {
        if (serverUrl != null) {
            val cfg = graph.cloudService.fetchAuthConfig()
            if (cfg != null) {
                requireInvite = cfg.requireInvite
                oauthProviders = cfg.browserProviders
            }
        }
    }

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

    val cleanId = identifier.trim()
    val cleanRegUser = regUsername.trim()
    val cleanRegEmail = regEmail.trim()
    val idReady = cleanId.isNotEmpty() && !cleanId.any { it.isWhitespace() }
    val regUserReady = WispCloudService.validUsername(cleanRegUser)
    val regEmailReady = WispCloudService.isLikelyEmail(cleanRegEmail)
    val passwordReady = WispCloudService.validNewPassword(password)
    val inviteReady = !requireInvite || inviteCode.trim().isNotEmpty()
    val registerReady = regUserReady && passwordReady && regEmailReady && inviteReady

    fun advanceToPassword() {
        if (!idReady) {
            feedback = "请输入有效邮箱或用户名"
            feedbackIsError = true
            return
        }
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        feedback = null
        step = 1
    }

    fun submitCredentials() {
        if (busy) return
        if (isRegister) {
            if (!regUserReady) {
                feedback = "用户名需为 3 至 32 位字符"
                feedbackIsError = true
                return
            }
            if (!passwordReady) {
                feedback = "密码长度需为 8 至 128 字节"
                feedbackIsError = true
                return
            }
            if (!regEmailReady) {
                feedback = "请输入有效邮箱地址"
                feedbackIsError = true
                return
            }
            if (!inviteReady) {
                feedback = "当前服务器需要填写邀请码"
                feedbackIsError = true
                return
            }
        } else {
            if (!idReady) {
                step = 0
                feedback = "请输入有效邮箱或用户名"
                feedbackIsError = true
                return
            }
            if (password.isEmpty()) {
                feedback = "请输入密码"
                feedbackIsError = true
                return
            }
        }
        if (serverUrl == null) {
            feedback = "云端服务暂未开放"
            feedbackIsError = false
            return
        }
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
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
                    feedback = null
                }
                is CloudResult.Unavailable -> {
                    feedback = res.message
                    feedbackIsError = false
                }
                is CloudResult.Error -> {
                    if (isRegister) registrationAttempt++
                    feedback = res.message
                    feedbackIsError = true
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.paper)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 24.dp),
    ) {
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

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(20.dp))

            WispBrandMark(size = 56.dp)
            Spacer(Modifier.height(20.dp))
            AnimatedContent(
                targetState = isRegister,
                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(130)) },
                label = "iosAuthTitle",
            ) { reg ->
                Text(
                    text = if (reg) "创建账号" else "欢迎回来",
                    style = WispType.title.copy(
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.6).sp,
                    ),
                    color = c.ink,
                    textAlign = TextAlign.Center,
                )
            }

            CustomServerNotice(accountState.customServerUrl)
            Spacer(Modifier.height(28.dp))

            val fieldSurfaceShape = RoundedCornerShape(14.dp)
            val surfaceBg = if (c.dark) Color(0xFF15171D) else Color.White
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(fieldSurfaceShape)
                    .background(surfaceBg)
                    .border(0.75.dp, c.cardBorder, fieldSurfaceShape),
            ) {
                if (isRegister) {
                    NativeInputRow(
                        value = regUsername,
                        onValueChange = { regUsername = it; feedback = null },
                        placeholder = "用户名（3 至 32 位）",
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Text,
                            imeAction = ImeAction.Next,
                        ),
                        keyboardActions = KeyboardActions(onNext = { runCatching { passwordFocus.requestFocus() } }),
                    )
                    InsetDivider(16.dp)
                    NativeInputRow(
                        value = password,
                        onValueChange = { password = it; feedback = null },
                        placeholder = "密码（8–128 字节）",
                        modifier = Modifier.focusRequester(passwordFocus),
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Next,
                        ),
                        keyboardActions = KeyboardActions(onNext = { runCatching { emailFocus.requestFocus() } }),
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
                    InsetDivider(16.dp)
                    NativeInputRow(
                        value = regEmail,
                        onValueChange = { regEmail = it; feedback = null },
                        placeholder = "邮箱地址",
                        modifier = Modifier.focusRequester(emailFocus),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Email,
                            imeAction = ImeAction.Next,
                        ),
                        keyboardActions = KeyboardActions(onNext = { runCatching { inviteFocus.requestFocus() } }),
                    )
                    InsetDivider(16.dp)
                    NativeInputRow(
                        value = inviteCode,
                        onValueChange = { inviteCode = it.uppercase(); feedback = null },
                        placeholder = if (requireInvite) "邀请码（必填）" else "邀请码（选填）",
                        modifier = Modifier.focusRequester(inviteFocus),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Ascii,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(onDone = { submitCredentials() }),
                    )
                } else {
                    if (step == 0) {
                        NativeInputRow(
                            value = identifier,
                            onValueChange = { identifier = it; feedback = null },
                            placeholder = "邮箱或用户名",
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Email,
                                imeAction = ImeAction.Next,
                            ),
                            keyboardActions = KeyboardActions(onNext = { advanceToPassword() }),
                            trailing = if (identifier.isNotEmpty()) {
                                {
                                    Box(
                                        modifier = Modifier
                                            .size(32.dp)
                                            .clip(CircleShape)
                                            .clickable(
                                                interactionSource = remember { MutableInteractionSource() },
                                                indication = null,
                                                role = Role.Button,
                                                onClick = { identifier = ""; feedback = null },
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(WispIcons.Close, contentDescription = "清除", tint = c.quiet, modifier = Modifier.size(14.dp))
                                    }
                                }
                            } else null,
                        )
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = cleanId,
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
                                placeholder = "密码",
                                modifier = Modifier.focusRequester(passwordFocus),
                                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Password,
                                    imeAction = ImeAction.Done,
                                ),
                                keyboardActions = KeyboardActions(onDone = { submitCredentials() }),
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
                        }
                    }
                }
            }

            AnimatedVisibility(visible = isRegister && password.isNotEmpty()) {
                Box(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                    PasswordStrengthBar(password)
                }
            }

            AnimatedVisibility(visible = !feedback.isNullOrBlank()) {
                Text(
                    text = feedback.orEmpty(),
                    style = WispType.caption,
                    color = if (feedbackIsError) c.warn else c.mid,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                )
            }

            if (oauthProviders.isNotEmpty()) {
                Spacer(Modifier.height(22.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(Modifier.weight(1f).height(0.75.dp).background(c.cardBorder))
                    Text("或使用以下方式继续", style = WispType.caption, color = c.mid)
                    Box(Modifier.weight(1f).height(0.75.dp).background(c.cardBorder))
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    oauthProviders.forEach { provider ->
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp)
                                .clip(RoundedCornerShape(13.dp))
                                .background(if (c.dark) Color(0xFF15171D) else Color.White)
                                .border(0.8.dp, c.cardBorder, RoundedCornerShape(13.dp))
                                .clickable(enabled = !busy) {
                                    val targetUri = Uri.parse(
                                        AndroidOAuthBus.begin(provider.authUrl.trim(), graph.accountStore.current().sessionEpoch),
                                    )
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, targetUri))
                                    }.onFailure {
                                        Toast.makeText(context, "未找到可用的浏览器应用", Toast.LENGTH_SHORT).show()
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

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp, bottom = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PrimaryButton(
                text = when {
                    isRegister -> "创建账号"
                    step == 0 -> "继续"
                    else -> "登录"
                },
                busy = busy,
                enabled = when {
                    isRegister -> registerReady
                    step == 0 -> idReady
                    else -> password.isNotEmpty()
                },
                onClick = {
                    if (!isRegister && step == 0) advanceToPassword() else submitCredentials()
                },
                modifier = Modifier.heightIn(min = 52.dp),
            )
            Spacer(Modifier.height(6.dp))
            LaterButton(
                text = if (isRegister) "已有账号，直接登录" else "创建新账号",
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    if (busy) return@LaterButton
                    isRegister = !isRegister
                    step = 0
                    password = ""
                    inviteCode = ""
                    feedback = null
                },
            )
        }
    }
}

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
                Text(placeholder, style = WispType.body.copy(fontSize = 15.sp), color = c.quiet, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
        launch { graph.cloudService.refreshProfile() }
        launch { graph.cloudService.refreshDevices() }
    }

    fun runSync(passphrase: String? = null) {
        if (accountState.syncStatus == SyncUiStatus.SYNCING) return
        scope.launch {
            when (val res = graph.cloudService.syncNow(passphrase, accountState)) {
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
        AccountAvatar(username = session.username, avatarUrl = session.avatarUrl, size = 64.dp)
        Spacer(Modifier.height(12.dp))
        Text(session.username, style = WispType.heroTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        CustomServerNotice(accountState.customServerUrl)
        val emailText = session.email?.takeIf { it.isNotBlank() }
        if (emailText != null) {
            Spacer(Modifier.height(3.dp))
            Text(emailText, style = WispType.caption, color = c.mid, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (session.oauthProviders.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                session.oauthProviders.forEach { providerId ->
                    val label = when (providerId.lowercase()) {
                        "github" -> "GitHub"
                        "google" -> "Google"
                        else -> providerId
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        AndroidOAuthProviderIcon(providerId = providerId, size = 14.dp)
                        Text(label, style = WispType.caption, color = c.mid)
                    }
                }
            }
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
        InsetDivider(16.dp)
        WispRow(
            title = "历史快照",
            value = if (session.lastSyncRevision > 0L) "v${session.lastSyncRevision}" else null,
            onClick = {
                sheets.open(SheetSpec("sync-snapshots") { ctl ->
                    SyncSnapshotsSheet(graph = graph, controller = ctl)
                })
            },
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
            if (idx > 0) InsetDivider(46.dp)
            val platformName = when (device.platform.lowercase()) {
                "android" -> "Android"
                "windows" -> "Windows"
                "macos" -> "macOS"
                "ios" -> "iOS"
                "web" -> "Web"
                else -> device.platform.ifBlank { "设备" }
            }
            val seenText = if (device.lastSeenAtMs > 0L) {
                relativeTime(java.time.Instant.ofEpochMilli(device.lastSeenAtMs).toString())
            } else null
            val sub = listOfNotNull(platformName, seenText).joinToString("  ")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = WispIcons.Devices,
                    contentDescription = platformName,
                    tint = if (device.current) c.accent else c.mid,
                    modifier = Modifier.size(18.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = device.name.ifBlank { platformName },
                        style = WispType.bodyStrong,
                        color = c.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = sub,
                        style = WispType.caption,
                        color = c.quiet,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (device.current) {
                    Text(
                        text = "当前",
                        style = WispType.caption.copy(fontWeight = FontWeight.SemiBold),
                        color = c.accent,
                    )
                } else if (revokingId == device.deviceId) {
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
        }
    }

    GroupTitle("账号安全", top = 2.dp, bottom = 6.dp)
    Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 14.dp)) {
        WispRow(
            title = if (session.hasPassword) "修改密码" else "设置登录密码",
            onClick = {
                sheets.open(SheetSpec("account-change-password") { ctl ->
                    ChangePasswordSheet(graph = graph, hasPassword = session.hasPassword, controller = ctl)
                })
            },
        )
        InsetDivider(16.dp)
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
private fun ChangePasswordSheet(
    graph: AppGraph,
    hasPassword: Boolean,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var currentPw by remember { mutableStateOf("") }
    var newPw by remember { mutableStateOf("") }
    var confirmPw by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    SheetHeader(title = if (hasPassword) "修改密码" else "设置登录密码", controller = controller)
    if (hasPassword) {
        WispTextField(
            value = currentPw,
            onValueChange = { currentPw = it; error = null },
            label = "当前密码",
            placeholder = "输入当前密码",
            visualTransformation = PasswordVisualTransformation(),
        )
        Spacer(Modifier.height(10.dp))
    }
    WispTextField(
        value = newPw,
        onValueChange = { newPw = it; error = null },
        label = if (hasPassword) "新密码" else "登录密码",
        placeholder = "8–128 字节",
        visualTransformation = PasswordVisualTransformation(),
    )
    Spacer(Modifier.height(10.dp))
    WispTextField(
        value = confirmPw,
        onValueChange = { confirmPw = it; error = null },
        label = if (hasPassword) "确认新密码" else "确认密码",
        placeholder = if (hasPassword) "再次输入新密码" else "再次输入密码",
        visualTransformation = PasswordVisualTransformation(),
    )
    if (error != null) {
        Text(error!!, style = WispType.caption, color = c.warn, modifier = Modifier.padding(start = 2.dp, top = 8.dp))
    }
    PrimaryButton(
        text = if (hasPassword) "更新密码" else "设置密码",
        busy = busy,
        enabled = (!hasPassword || currentPw.isNotEmpty()) && WispCloudService.validNewPassword(newPw) && confirmPw.isNotEmpty(),
        onClick = {
            if (newPw != confirmPw) {
                error = "两次输入的密码不一致"
                return@PrimaryButton
            }
            busy = true
            error = null
            scope.launch {
                when (val res = graph.cloudService.changePassword(if (hasPassword) currentPw else "", newPw)) {
                    is CloudResult.Success -> {
                        Toast.makeText(context, if (hasPassword) "密码已更新" else "已设置登录密码", Toast.LENGTH_SHORT).show()
                        controller.close()
                    }
                    is CloudResult.Unavailable -> error = res.message
                    is CloudResult.Error -> error = res.message
                }
                busy = false
            }
        },
        modifier = Modifier.padding(top = 14.dp),
    )
}

@Composable
private fun SyncSnapshotsSheet(
    graph: AppGraph,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var snapshots by remember { mutableStateOf<List<SyncSnapshotItem>>(emptyList()) }
    var rollingBackRev by remember { mutableStateOf<Long?>(null) }
    var confirmRev by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(Unit) {
        when (val res = graph.cloudService.listSyncSnapshots()) {
            is CloudResult.Success -> snapshots = res.data
            is CloudResult.Unavailable -> error = res.message
            is CloudResult.Error -> error = res.message
        }
        loading = false
    }

    SheetHeader(title = "历史快照", controller = controller)
    SheetPanel {
        when {
            loading -> WispLoadingRow("正在加载历史快照")
            error != null -> WispEmptyRow(error!!)
            snapshots.isEmpty() -> WispEmptyRow("暂无云端历史快照")
            else -> {
                snapshots.forEachIndexed { idx, item ->
                    if (idx > 0) InsetDivider(16.dp)
                    val timeText = if (item.createdAtMs > 0L) {
                        relativeTime(java.time.Instant.ofEpochMilli(item.createdAtMs).toString())
                    } else ""
                    val subtitle = listOfNotNull(
                        timeText.takeIf { it.isNotBlank() },
                        if (item.hasVault) "含加密配置库" else null,
                    ).joinToString("  ")
                    WispRow(
                        title = "版本 v${item.revision}",
                        subtitle = subtitle.takeIf { it.isNotBlank() },
                        chevron = false,
                        trailing = {
                            if (rollingBackRev == item.revision) {
                                SmallSpinner(size = 16.dp)
                            } else {
                                RowAction(
                                    text = "恢复",
                                    onClick = { confirmRev = item.revision },
                                    color = c.accent,
                                )
                            }
                        },
                    )
                }
            }
        }
    }

    confirmRev?.let { targetRev ->
        WispAlert(
            title = "恢复至 v$targetRev",
            message = "将以该历史快照生成新版本并覆盖当前云端与本机同步配置",
            confirmText = "恢复",
            onConfirm = {
                confirmRev = null
                rollingBackRev = targetRev
                scope.launch {
                    when (val res = graph.cloudService.rollbackSyncSnapshot(targetRev)) {
                        is CloudResult.Success -> {
                            Toast.makeText(context, "已恢复至 v${res.data.revision}", Toast.LENGTH_SHORT).show()
                            controller.close()
                        }
                        is CloudResult.Unavailable -> Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                        is CloudResult.Error -> Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                    }
                    rollingBackRev = null
                }
            },
            onDismiss = { confirmRev = null },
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
        placeholder = "输入同步口令",
        visualTransformation = PasswordVisualTransformation(),
    )
    if (error != null) {
        Text(error!!, style = WispType.caption, color = c.warn, modifier = Modifier.padding(start = 2.dp, top = 6.dp))
    }
    PrimaryButton(
        text = "加密并同步",
        enabled = passphrase.isNotEmpty(),
        onClick = {
            if (passphrase.isBlank() || passphrase.length < 6) {
                error = "口令至少需要 6 位"
            } else {
                onConfirm(passphrase)
            }
        },
        modifier = Modifier.padding(top = 14.dp),
    )
}
