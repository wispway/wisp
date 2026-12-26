package com.wisp.app.feature.account

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.R
import com.wisp.app.data.SyncUiStatus
import com.wisp.app.data.WispAccountState
import com.wisp.app.data.WispAccountStore
import com.wisp.app.data.WispDeviceSession
import com.wisp.app.service.cloud.CloudResult
import com.wisp.app.ui.Chevron
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LaterButton
import com.wisp.app.ui.LocalWispColors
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
import com.wisp.app.ui.WispSegment
import com.wisp.app.ui.WispTextField
import com.wisp.app.ui.WispType
import com.wisp.app.ui.relativeTime
import com.wisp.app.ui.rowPressFeedback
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
                // Sculpted solid head centered optically above mid-line
                drawCircle(
                    color = figureColor,
                    radius = w * 0.185f,
                    center = Offset(w * 0.5f, h * 0.385f),
                )
                // Smooth solid shoulders oval seamlessly clipped by CircleShape bottom arc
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

/** Authentic 1st-party Wisp sculpted brand squircle used for the sign-in hero (matches AboutScreen). */
@Composable
private fun WispAccountEmblem(size: Dp = 64.dp) {
    val c = LocalWispColors.current
    val iconShape = RoundedCornerShape(size * 0.27f)
    Box(
        modifier = Modifier
            .size(size)
            .shadow(
                elevation = 12.dp,
                shape = iconShape,
                ambientColor = c.accent.copy(alpha = 0.36f),
                spotColor = c.accent.copy(alpha = 0.36f),
            )
            .clip(iconShape)
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF42A1FF), Color(0xFF0A6CFF), Color(0xFF0648B8)),
                ),
            )
            .border(0.75.dp, Color.White.copy(alpha = 0.28f), iconShape),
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
 * - Signed out: crisp single-viewport Apple-grade sign-in / registration with unified grouped fields.
 * - Signed in: monogram header, rules & scenes sync toggle, zero-knowledge E2EE vault toggle,
 *   manual sync, multi-device session management, and non-destructive sign-out.
 */
@Composable
fun AccountScreen(
    graph: AppGraph,
    sheets: SheetController,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val accountState by graph.accountStore.state.collectAsStateWithLifecycle()
    val session = accountState.session
    val customServerHost = remember(accountState.customServerUrl) {
        accountState.customServerUrl?.let { com.wisp.app.data.hostOfUrl(it) ?: it }
    }

    fun openServerSheet() {
        sheets.open(SheetSpec("account-server") { ctl ->
            CloudServerSheet(
                currentUrl = accountState.customServerUrl.orEmpty(),
                controller = ctl,
                onSave = { nextUrl ->
                    scope.launch {
                        val ok = graph.accountStore.setCustomServerUrl(nextUrl)
                        if (ok) ctl.close()
                        else Toast.makeText(context, "服务器地址无效", Toast.LENGTH_SHORT).show()
                    }
                },
            )
        })
    }

    WispPage(
        title = if (session == null) "" else "Wisp 账号",
        onBack = onBack,
        backgroundTint = session == null,
        contentPadding = PaddingValues(bottom = 32.dp),
    ) {
        if (session == null) {
            SignedOutAccountContent(
                graph = graph,
                customServerHost = customServerHost,
                onOpenServer = ::openServerSheet,
            )
        } else {
            SignedInAccountContent(
                graph = graph,
                accountState = accountState,
                customServerHost = customServerHost,
                sheets = sheets,
                onOpenServer = ::openServerSheet,
            )
        }
    }
}

@Composable
private fun SignedOutAccountContent(
    graph: AppGraph,
    customServerHost: String?,
    onOpenServer: () -> Unit,
) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    var mode by rememberSaveable { mutableIntStateOf(0) } // 0 = 登录, 1 = 注册
    var username by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var feedbackIsError by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        WispAccountEmblem(size = 64.dp)
        Spacer(Modifier.height(16.dp))
        Text(
            text = "Wisp 账号",
            style = WispType.title.copy(fontSize = 23.sp),
            color = c.ink,
        )
        Spacer(Modifier.height(5.dp))
        Text(
            text = "跨端同步规则与加密配置",
            style = WispType.caption,
            color = c.mid,
        )
    }

    Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 14.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp)) {
            WispSegment(
                options = listOf("登录", "注册"),
                selectedIndex = mode,
                onSelect = { mode = it; feedback = null },
            )
            Spacer(Modifier.height(14.dp))

            // Unified Apple-style grouped form container with hairline inset dividers
            val groupShape = RoundedCornerShape(14.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(groupShape)
                    .background(c.fieldBg)
                    .border(0.5.dp, c.cardBorder, groupShape),
            ) {
                GroupedFieldRow(
                    value = username,
                    onValueChange = { username = it; feedback = null },
                    placeholder = "用户名",
                )
                InsetDivider(14.dp)
                GroupedFieldRow(
                    value = password,
                    onValueChange = { password = it; feedback = null },
                    placeholder = "密码",
                    visualTransformation = PasswordVisualTransformation(),
                )
                if (mode == 1) {
                    InsetDivider(14.dp)
                    GroupedFieldRow(
                        value = email,
                        onValueChange = { email = it; feedback = null },
                        placeholder = "邮箱 选填",
                    )
                }
            }

            if (!feedback.isNullOrBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = feedback!!,
                    style = WispType.caption,
                    color = if (feedbackIsError) c.warn else c.mid,
                    modifier = Modifier.padding(horizontal = 2.dp),
                )
            }

            Spacer(Modifier.height(14.dp))
            PrimaryButton(
                text = if (mode == 0) "登录" else "创建账号",
                busy = busy,
                enabled = username.trim().isNotEmpty() && password.isNotEmpty(),
                onClick = {
                    if (busy) return@PrimaryButton
                    busy = true
                    feedback = null
                    scope.launch {
                        val res = if (mode == 0) {
                            graph.cloudService.login(username, password)
                        } else {
                            graph.cloudService.register(username, password, email)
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
                },
            )
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
        horizontalArrangement = Arrangement.Center,
    ) {
        RowAction(
            text = if (customServerHost != null) "服务器  $customServerHost" else "自定义服务器",
            onClick = onOpenServer,
            color = c.mid,
        )
    }
}

/** Single crisp row inside an Apple-style unified grouped form container. */
@Composable
private fun GroupedFieldRow(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    visualTransformation: VisualTransformation = VisualTransformation.None,
) {
    val c = LocalWispColors.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .background(if (focused) c.panel.copy(alpha = if (c.dark) 0.35f else 0.55f) else Color.Transparent)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) {
            Text(placeholder, style = WispType.body, color = c.quiet, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            interactionSource = interaction,
            visualTransformation = visualTransformation,
            textStyle = WispType.body.copy(color = c.ink),
            cursorBrush = SolidColor(c.accent),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun SignedInAccountContent(
    graph: AppGraph,
    accountState: WispAccountState,
    customServerHost: String?,
    sheets: SheetController,
    onOpenServer: () -> Unit,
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
        val sub = session.email?.takeIf { it.isNotBlank() } ?: customServerHost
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
            title = "服务器",
            value = customServerHost ?: "官方默认",
            onClick = onOpenServer,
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
private fun CloudServerSheet(
    currentUrl: String,
    controller: SheetController,
    onSave: (String?) -> Unit,
) {
    val c = LocalWispColors.current
    var url by remember(currentUrl) { mutableStateOf(currentUrl) }
    var error by remember { mutableStateOf<String?>(null) }

    SheetHeader(title = "云服务器", controller = controller)
    WispTextField(
        value = url,
        onValueChange = { url = it; error = null },
        label = "服务器地址",
        placeholder = "https://cloud.example.com",
    )
    if (error != null) {
        Text(error!!, style = WispType.caption, color = c.warn, modifier = Modifier.padding(start = 2.dp, top = 6.dp))
    }
    PrimaryButton(
        text = "保存",
        onClick = {
            val trimmed = url.trim()
            if (trimmed.isEmpty()) {
                onSave(null)
            } else if (WispAccountStore.normalizeServerUrl(trimmed) == null) {
                error = "请输入有效的 HTTPS 地址"
            } else {
                onSave(trimmed)
            }
        },
        modifier = Modifier.padding(top = 14.dp),
    )
    if (currentUrl.isNotBlank()) {
        LaterButton(text = "恢复官方默认", onClick = { onSave(null) })
    }
    SheetHint("留空使用官方默认服务")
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
