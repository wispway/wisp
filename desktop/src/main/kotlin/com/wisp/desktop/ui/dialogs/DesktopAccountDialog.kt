package com.wisp.desktop.ui.dialogs

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.LocalNetworkOptions
import com.wisp.core.compile.PerAppMode
import com.wisp.core.compile.ProbeSpec
import com.wisp.core.compile.ProxyMode
import com.wisp.core.parse.NodeRenameRule
import com.wisp.core.util.NetUtil
import com.wisp.desktop.data.windowsProcessName
import com.wisp.desktop.runtime.DesktopPolicyUpdateResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.wisp.desktop.cloud.DesktopAuthConfig
import com.wisp.desktop.cloud.DesktopAuthProvider
import com.wisp.desktop.cloud.DesktopCloudResult
import com.wisp.desktop.cloud.DesktopCloudService
import com.wisp.desktop.cloud.DesktopSnapshotItem
import com.wisp.desktop.data.DesktopAccountState
import com.wisp.desktop.data.DesktopProfileOverride
import com.wisp.desktop.data.DesktopProfileState
import com.wisp.desktop.data.DesktopProfileStore
import com.wisp.desktop.data.DesktopRuntimeState
import com.wisp.desktop.data.DesktopSettings
import com.wisp.desktop.data.DesktopSyncStatus
import com.wisp.desktop.data.TrayStyle
import com.wisp.desktop.runtime.DesktopAppGraph
import com.wisp.desktop.runtime.DesktopNetworkInfo
import com.wisp.desktop.runtime.DesktopNetworkSceneMonitor
import com.wisp.desktop.runtime.DesktopUpdateChecker
import com.wisp.desktop.runtime.DesktopUpdateInfo
import com.wisp.desktop.runtime.HotkeySpec
import com.wisp.desktop.runtime.WindowsStartupManager
import com.wisp.desktop.ui.components.CraftedAuthButton
import com.wisp.desktop.ui.components.CraftedAuthField
import com.wisp.desktop.ui.components.DesktopAccountAvatar
import com.wisp.desktop.ui.components.DesktopButton
import com.wisp.desktop.ui.components.DesktopTextField
import com.wisp.desktop.ui.components.GitHubBrandVector
import com.wisp.desktop.ui.components.LocalDesktopToast
import com.wisp.desktop.ui.components.OAuthProviderIcon
import com.wisp.desktop.ui.components.SlidingSegmentedControl
import com.wisp.desktop.ui.components.TextActionLink
import com.wisp.desktop.ui.components.ThirdPartyProviderSlot
import com.wisp.desktop.ui.components.WispBrandMark
import com.wisp.desktop.ui.components.WispDesktopSwitch
import com.wisp.desktop.ui.theme.DesktopFormat
import com.wisp.desktop.ui.theme.LocalDesktopColors
import com.wisp.desktop.ui.theme.LocalDesktopStrings
import com.wisp.desktop.ui.theme.WispDesktopType
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import com.wisp.core.parse.ProfileParser
import com.wisp.desktop.data.DesktopHttp
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch


internal enum class InvitePolicy(val placeholder: String) {
    Loading("邀请码（读取中…）"),
    Required("邀请码（必填）"),
    Optional("邀请码（选填）"),
    Unknown("邀请码（选填）"),
    ;

    // Legacy servers may not expose /auth/config. They still validate at registration.
    fun accepts(code: String) = this != Loading && (this != Required || code.isNotBlank())
}

internal data class RegistrationConfig(
    val policy: InvitePolicy,
    val providers: List<DesktopAuthProvider> = emptyList(),
)

@Composable
internal fun registrationConfig(
    attempt: Int,
    registering: Boolean,
    fetch: suspend () -> DesktopAuthConfig?,
): RegistrationConfig {
    var config by remember(attempt, registering) { mutableStateOf(RegistrationConfig(InvitePolicy.Loading)) }
    LaunchedEffect(attempt, registering) {
        while (true) {
            val response = fetch()
            val policy = when (response?.requireInvite) {
                true -> InvitePolicy.Required
                false -> InvitePolicy.Optional
                null -> InvitePolicy.Unknown
            }
            config = RegistrationConfig(policy, response?.browserProviders.orEmpty())
            if (!registering) break
            // An open form must not stay blocked after the admin relaxes the policy.
            delay(60_000L)
        }
    }
    return config
}

@Composable
fun AccountCloudDialog(
    graph: DesktopAppGraph,
    accountState: DesktopAccountState,
    authScope: CoroutineScope,
    visibilityScope: AnimatedVisibilityScope? = null,
    onDismiss: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val s = LocalDesktopStrings.current
    val toast = LocalDesktopToast.current
    val scope = rememberCoroutineScope()
    val session = accountState.session

    var isRegister by remember { mutableStateOf(false) }
    var loginIdentifier by remember { mutableStateOf("") }
    var regUsername by remember { mutableStateOf("") }
    var regEmail by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var inviteCode by remember { mutableStateOf("") }
    var registrationAttempt by remember { mutableStateOf(0) }
    var busy by remember { mutableStateOf(false) }

    var showChangePw by remember { mutableStateOf(false) }
    var oldPw by remember { mutableStateOf("") }
    var newPw by remember { mutableStateOf("") }
    var vaultPassphrase by remember { mutableStateOf("") }
    var snapshots by remember { mutableStateOf<List<DesktopSnapshotItem>>(emptyList()) }
    var showSnapshots by remember { mutableStateOf(false) }

    val exiting = visibilityScope != null && visibilityScope.transition.targetState != EnterExitState.Visible
    if (session != null && !exiting) {
        LaunchedEffect(session.accountId) {
            launch { graph.cloudService.refreshProfile() }
            launch { graph.cloudService.refreshDevices() }
        }
    }
    val config = if (session == null && !exiting) {
        registrationConfig(registrationAttempt, isRegister) { graph.cloudService.fetchAuthConfig() }
    } else RegistrationConfig(InvitePolicy.Unknown)
    val policy = config.policy

    DesktopModalFrame(
        title = if (session == null) (if (isRegister) s.createAccount else s.welcomeBack) else s.tr("账号", "Account"),
        width = 448.dp,
        onDismiss = onDismiss,
        visibilityScope = visibilityScope,
    ) {
        if (session == null) {
            SlidingSegmentedControl(
                items = listOf(false to s.signInAction, true to s.tr("注册", "Sign up")),
                selected = isRegister,
                onSelect = { if (!busy) isRegister = it },
                fillWidth = true,
                modifier = Modifier.fillMaxWidth(),
            )

            AnimatedContent(
                targetState = isRegister,
                transitionSpec = {
                    val dir = if (targetState) 1 else -1
                    (fadeIn(tween(210, easing = FastOutSlowInEasing)) +
                        slideInHorizontally(tween(230, easing = FastOutSlowInEasing)) { (it * 0.08f * dir).toInt() }) togetherWith
                        (fadeOut(tween(140)) +
                            slideOutHorizontally(tween(170, easing = FastOutSlowInEasing)) { (-it * 0.06f * dir).toInt() })
                },
                label = "auth_mode_switch",
            ) { registering ->
                Column(verticalArrangement = Arrangement.spacedBy(11.dp)) {
                    if (!registering) {
                        CraftedAuthField(
                            value = loginIdentifier,
                            onValueChange = { if (!busy) loginIdentifier = it },
                            placeholder = "邮箱或用户名",
                            leadingIcon = Icons.Outlined.PersonOutline,
                        )
                        CraftedAuthField(
                            value = password,
                            onValueChange = { if (!busy) password = it },
                            placeholder = "密码",
                            leadingIcon = Icons.Outlined.Lock,
                            visualTransformation = PasswordVisualTransformation(),
                        )
                    } else {
                        CraftedAuthField(
                            value = regUsername,
                            onValueChange = { if (!busy) regUsername = it },
                            placeholder = "用户名（3 至 32 位）",
                            leadingIcon = Icons.Outlined.PersonOutline,
                        )
                        CraftedAuthField(
                            value = password,
                            onValueChange = { if (!busy) password = it },
                            placeholder = "密码（8–128 字节）",
                            leadingIcon = Icons.Outlined.Lock,
                            visualTransformation = PasswordVisualTransformation(),
                        )
                        CraftedAuthField(
                            value = regEmail,
                            onValueChange = { if (!busy) regEmail = it },
                            placeholder = "邮箱地址",
                            leadingIcon = Icons.Outlined.Email,
                        )
                        CraftedAuthField(
                            value = inviteCode,
                            onValueChange = { if (!busy) inviteCode = it.uppercase() },
                            placeholder = policy.placeholder,
                            leadingIcon = Icons.Outlined.Key,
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
                    policy.accepts(inviteCode)
            } else {
                !busy && loginIdentifier.trim().isNotEmpty() && password.isNotEmpty()
            }

            CraftedAuthButton(
                text = if (busy) "请稍候…" else if (isRegister) s.createAccount else s.signInAction,
                enabled = canSubmit,
                onClick = {
                    if (busy) return@CraftedAuthButton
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
                                onDismiss()
                            }
                            is DesktopCloudResult.Error -> {
                                if (isRegister) registrationAttempt++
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
                ThirdPartyProviderSlot(
                    label = s.orContinueWith,
                    providers = config.providers,
                    enabled = !busy,
                    onSelect = { provider ->
                        if (busy) return@ThirdPartyProviderSlot
                        busy = true
                        authScope.launch {
                            val res = com.wisp.desktop.cloud.DesktopOAuthFlow.signIn(provider, graph.cloudService)
                            busy = false
                            when (res) {
                                is DesktopCloudResult.Success -> {
                                    toast.success("已通过 ${provider.label} 登录")
                                    onDismiss()
                                }
                                is DesktopCloudResult.Error -> toast.error(res.message)
                            }
                        }
                    },
                )
            }
        } else {
            // Signed in clean profile header
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    DesktopAccountAvatar(
                        username = session.username,
                        avatarUrl = session.avatarUrl,
                        size = 42.dp,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(session.username, style = WispDesktopType.heading, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (!session.email.isNullOrBlank()) {
                            Text(session.email, style = WispDesktopType.caption, color = c.mid, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (session.oauthProviders.isNotEmpty()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.padding(top = 2.dp),
                            ) {
                                session.oauthProviders.forEach { providerId ->
                                    val label = when (providerId.lowercase()) {
                                        "github" -> "GitHub"
                                        "google" -> "Google"
                                        else -> providerId
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        OAuthProviderIcon(providerId = providerId, size = 12.dp)
                                        Text(label, style = WispDesktopType.small, color = c.quiet)
                                    }
                                }
                            }
                        }
                    }
                }
                DesktopButton(
                    text = if (accountState.syncStatus == DesktopSyncStatus.SYNCING) "同步中…" else "立即同步",
                    primary = true,
                    enabled = accountState.syncStatus != DesktopSyncStatus.SYNCING &&
                        (!session.vaultEnabled || (vaultPassphrase.isNotBlank() && vaultPassphrase.length >= 6)),
                    onClick = {
                        val pass = if (session.vaultEnabled) vaultPassphrase else null
                        authScope.launch {
                            when (val r = graph.cloudService.syncNow(pass, accountState)) {
                                is DesktopCloudResult.Success -> {
                                    vaultPassphrase = ""
                                    val extra = when {
                                        r.data.vaultProfilesImported > 0 -> "，已导入 ${r.data.vaultProfilesImported} 个云端订阅"
                                        r.data.vaultSynced -> "（含加密配置库）"
                                        else -> ""
                                    }
                                    toast.success("同步完成 v${r.data.revision}$extra")
                                }
                                is DesktopCloudResult.Error -> toast.error(r.message)
                            }
                        }
                    },
                )
            }

            // E2EE Encrypted Subscription Vault
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.surfaceSubtle)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("加密配置库", style = WispDesktopType.bodyStrong, color = c.ink)
                        Text("端到端加密同步订阅", style = WispDesktopType.small, color = c.quiet)
                    }
                    WispDesktopSwitch(
                        checked = session.vaultEnabled,
                        onCheckedChange = { on ->
                            scope.launch {
                                if (!graph.accountStore.updateVaultEnabled(on, accountState)) {
                                    toast.error("保存配置库开关失败")
                                } else if (!on) {
                                    vaultPassphrase = ""
                                }
                            }
                        },
                    )
                }
                if (session.vaultEnabled) {
                    DesktopTextField(
                        value = vaultPassphrase,
                        onValueChange = { vaultPassphrase = it },
                        placeholder = "输入主口令，至少 6 位，仅本机使用",
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // Snapshots
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.surfaceSubtle)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("历史快照", style = WispDesktopType.bodyStrong, color = c.ink)
                    TextActionLink(if (showSnapshots) "收起" else "查看") {
                        showSnapshots = !showSnapshots
                        if (showSnapshots) {
                            scope.launch {
                                when (val r = graph.cloudService.listSnapshots()) {
                                    is DesktopCloudResult.Success -> snapshots = r.data
                                    is DesktopCloudResult.Error -> toast.error(r.message)
                                }
                            }
                        }
                    }
                }
                if (showSnapshots) {
                    if (snapshots.isEmpty()) {
                        Text("暂无历史快照", style = WispDesktopType.caption, color = c.quiet)
                    } else {
                        snapshots.take(8).forEach { sn ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("版本 v${sn.revision}", style = WispDesktopType.mono, color = c.mid)
                                TextActionLink("恢复") {
                                    scope.launch {
                                        when (val r = graph.cloudService.rollbackSnapshot(sn.revision)) {
                                            is DesktopCloudResult.Success -> toast.success("已恢复至 v${r.data.revision}")
                                            is DesktopCloudResult.Error -> toast.error(r.message)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Devices — flat linear icons + clean 2-line hierarchy (zero nested icon boxes or pills)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.surfaceSubtle)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("已登录设备", style = WispDesktopType.bodyStrong, color = c.ink)
                    Text("${session.devices.size} 台", style = WispDesktopType.small, color = c.quiet)
                }
                session.devices.forEachIndexed { idx, dev ->
                    if (idx > 0) {
                        Box(Modifier.fillMaxWidth().height(0.75.dp).background(c.surfaceBorder))
                    }
                    val platKey = dev.platform.trim().lowercase()
                    val platLabel = when (platKey) {
                        "windows" -> "Windows"
                        "android" -> "Android"
                        "macos" -> "macOS"
                        "ios" -> "iOS"
                        "web" -> "Web"
                        else -> dev.platform.ifBlank { "设备" }
                    }
                    val platIcon = when (platKey) {
                        "windows", "macos", "linux" -> Icons.Outlined.Computer
                        "android", "ios" -> Icons.Outlined.Smartphone
                        "web" -> Icons.Outlined.Language
                        else -> Icons.Outlined.Devices
                    }
                    val seenLabel = if (dev.lastSeenAtMs > 0L) {
                        val elapsedMin = ((System.currentTimeMillis() - dev.lastSeenAtMs) / 60_000L).coerceAtLeast(0L)
                        when {
                            elapsedMin < 2L -> "刚刚活跃"
                            elapsedMin < 60L -> "${elapsedMin} 分钟前"
                            elapsedMin < 1440L -> "${elapsedMin / 60} 小时前"
                            else -> "${elapsedMin / 1440} 天前"
                        }
                    } else null
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = platIcon,
                            contentDescription = platLabel,
                            tint = if (dev.current) c.accent else c.mid,
                            modifier = Modifier.size(18.dp),
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = dev.name.ifBlank { platLabel },
                                style = WispDesktopType.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                color = c.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = listOfNotNull(platLabel, seenLabel).joinToString("  "),
                                style = WispDesktopType.small,
                                color = c.quiet,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (dev.current) {
                            Text(
                                text = "当前",
                                style = WispDesktopType.small.copy(fontWeight = FontWeight.SemiBold),
                                color = c.accent,
                            )
                        } else {
                            TextActionLink("下线", color = c.red) {
                                scope.launch {
                                    when (val r = graph.cloudService.revokeDevice(dev.deviceId)) {
                                        is DesktopCloudResult.Success -> toast.info("已下线设备")
                                        is DesktopCloudResult.Error -> toast.error(r.message)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            val hasPw = session.hasPassword
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextActionLink(
                    text = if (showChangePw) {
                        if (hasPw) "取消修改密码" else "取消设置密码"
                    } else {
                        if (hasPw) "修改密码" else "设置登录密码"
                    },
                    color = c.mid,
                ) {
                    showChangePw = !showChangePw
                }
                TextActionLink("退出登录", color = c.red) {
                    authScope.launch {
                        if (graph.cloudService.logout()) {
                            toast.info("已退出登录")
                        } else {
                            toast.error("退出登录失败，请检查本地存储")
                        }
                    }
                }
            }

            if (showChangePw) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (hasPw) {
                        DesktopTextField(oldPw, { oldPw = it }, "当前密码", visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                    }
                    DesktopTextField(
                        newPw,
                        { newPw = it },
                        if (hasPw) "新密码（8–128 字节）" else "登录密码（8–128 字节）",
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    DesktopButton(
                        text = if (hasPw) "确认更新密码" else "确认设置密码",
                        primary = true,
                        enabled = (!hasPw || oldPw.isNotEmpty()) && DesktopCloudService.validNewPassword(newPw),
                    ) {
                        scope.launch {
                            when (val r = graph.cloudService.changePassword(if (hasPw) oldPw else "", newPw)) {
                                is DesktopCloudResult.Success -> {
                                    oldPw = ""
                                    newPw = ""
                                    showChangePw = false
                                    toast.success(if (hasPw) "密码已更新，其余设备已下线" else "已设置登录密码")
                                }
                                is DesktopCloudResult.Error -> toast.error(r.message)
                            }
                        }
                    }
                }
            }
        }
    }
}
