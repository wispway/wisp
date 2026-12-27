package com.wisp.desktop.ui.dialogs

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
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
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.LocalNetworkOptions
import com.wisp.core.util.NetUtil
import com.wisp.desktop.cloud.DesktopAuthConfig
import com.wisp.desktop.cloud.DesktopCloudResult
import com.wisp.desktop.cloud.DesktopCloudService
import com.wisp.desktop.cloud.DesktopSnapshotItem
import com.wisp.desktop.data.DesktopAccountState
import com.wisp.desktop.data.DesktopProfileState
import com.wisp.desktop.data.DesktopProfileStore
import com.wisp.desktop.data.DesktopRuntimeState
import com.wisp.desktop.data.DesktopSettings
import com.wisp.desktop.data.DesktopSyncStatus
import com.wisp.desktop.data.TrayStyle
import com.wisp.desktop.runtime.DesktopAppGraph
import com.wisp.desktop.runtime.DesktopUpdateChecker
import com.wisp.desktop.runtime.DesktopUpdateInfo
import com.wisp.desktop.runtime.WindowsStartupManager
import com.wisp.desktop.ui.components.DesktopButton
import com.wisp.desktop.ui.components.DesktopTextField
import com.wisp.desktop.ui.components.LocalDesktopToast
import com.wisp.desktop.ui.components.SlidingSegmentedControl
import com.wisp.desktop.ui.components.TextActionLink
import com.wisp.desktop.ui.components.WispBrandMark
import com.wisp.desktop.ui.components.WispDesktopSwitch
import com.wisp.desktop.ui.theme.LocalDesktopColors
import com.wisp.desktop.ui.theme.WispDesktopType
import java.awt.Desktop
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal data class BatchSubscriptionEntry(
    val rawLine: String,
    val name: String?,
    val url: String,
)

/**
 * Parses multi-line batch subscription input.
 * Supports either bare `https://...` or `自定义名称 | https://...` per line (ignoring blank lines and `#` comments).
 */
internal fun parseBatchSubscriptions(raw: String): List<BatchSubscriptionEntry> =
    raw.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .map { line ->
            val pipeIdx = if (line.startsWith("https://", true) || line.startsWith("http://", true)) -1 else line.indexOf('|')
            if (pipeIdx >= 0) {
                val n = line.substring(0, pipeIdx).trim().takeIf { it.isNotEmpty() }
                val u = line.substring(pipeIdx + 1).trim()
                BatchSubscriptionEntry(line, n, u)
            } else {
                BatchSubscriptionEntry(line, null, line)
            }
        }
        .toList()

internal data class BatchResult(val count: Int, val nodes: Long, val failed: List<String>, val activated: Boolean)

internal suspend fun importBatch(
    store: DesktopProfileStore,
    entries: List<BatchSubscriptionEntry>,
    report: (String) -> Unit,
): BatchResult {
    var lastId: String? = null
    var nodes = 0L
    val failed = mutableListOf<String>()
    entries.forEachIndexed { index, entry ->
        report("导入中 ${index + 1}/${entries.size}…")
        // Don't advertise each intermediate profile while the old core is still running.
        val profile = try {
            store.importFromUrl(entry.url, entry.name, activate = false).getOrThrow()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed += entry.rawLine
            return@forEachIndexed
        }
        lastId = profile.meta.id
        nodes += profile.meta.nodeCount
    }
    val activated = lastId?.let { store.selectProfile(it) } ?: false
    return BatchResult(entries.size - failed.size, nodes, failed, activated)
}

internal data class ImportDraft(
    val tab: Int = 0,
    val name: String = "",
    val url: String = "",
    val batch: String = "",
    val raw: String = "",
) {
    fun afterImport(submitted: ImportDraft, failed: List<String> = emptyList()): ImportDraft {
        if (submitted.tab == 1) return if (batch == submitted.batch) copy(batch = failed.joinToString("\n")) else this
        val fromUrl = submitted.tab == 0
        if (name != submitted.name || (if (fromUrl) url != submitted.url else raw != submitted.raw)) return this
        val next = if (fromUrl) copy(url = "") else copy(raw = "")
        return if (next.url.isEmpty() && next.raw.isEmpty()) next.copy(name = "") else next
    }

    fun canDismiss(submitted: ImportDraft) = tab == submitted.tab && this == ImportDraft(tab)
}

@Composable
fun DesktopModalFrame(
    title: String,
    width: Dp = 500.dp,
    onDismiss: () -> Unit,
    visibilityScope: AnimatedVisibilityScope? = null,
    content: @Composable () -> Unit,
) {
    val c = LocalDesktopColors.current
    val shape = RoundedCornerShape(18.dp)
    // AnimatedVisibility keeps the entire subtree alive during fade-out. Keep
    // the scrim blocking the window, but stop dispatching actions to the card.
    val exiting = visibilityScope != null && visibilityScope.transition.targetState != EnterExitState.Visible
    val inputGuard = if (exiting) {
        val focus = LocalFocusManager.current
        LaunchedEffect(Unit) { focus.clearFocus(force = true) }
        Modifier.onPreviewKeyEvent { true }.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
            }
        }
    } else Modifier
    val cardAnimModifier = if (visibilityScope != null) {
        with(visibilityScope) {
            Modifier.animateEnterExit(
                enter = scaleIn(
                    initialScale = 0.95f,
                    animationSpec = tween(220, easing = FastOutSlowInEasing),
                ) + slideInVertically(
                    initialOffsetY = { (it * 0.04f).toInt() },
                    animationSpec = tween(220, easing = FastOutSlowInEasing),
                ),
                exit = scaleOut(
                    targetScale = 0.97f,
                    animationSpec = tween(140, easing = FastOutSlowInEasing),
                ),
            )
        }
    } else {
        Modifier
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.modalScrim)
            .then(inputGuard)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = cardAnimModifier
                .width(width)
                .heightIn(max = 680.dp)
                .shadow(
                    elevation = 20.dp,
                    shape = shape,
                    ambientColor = Color.Black.copy(alpha = if (c.dark) 0.55f else 0.20f),
                    spotColor = Color.Black.copy(alpha = if (c.dark) 0.55f else 0.20f),
                )
                .clip(shape)
                .background(c.surface)
                .border(1.dp, c.surfaceBorder, shape)
                .animateContentSize(animationSpec = spring(dampingRatio = 0.84f, stiffness = 400f))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 18.dp, top = 20.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(title, style = WispDesktopType.heading, color = c.ink)
                val closeHover = remember { MutableInteractionSource() }
                val hovered by closeHover.collectIsHoveredAsState()
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (hovered) c.rowHover else Color.Transparent)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .hoverable(closeHover)
                        .clickable(interactionSource = closeHover, indication = null, onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = c.mid, modifier = Modifier.size(16.dp))
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 24.dp, end = 24.dp, top = 6.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                content()
            }
        }
    }
}

@Composable
fun ProfilesDialog(
    graph: DesktopAppGraph,
    profileState: DesktopProfileState,
    visibilityScope: AnimatedVisibilityScope? = null,
    onDismiss: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val toast = LocalDesktopToast.current
    val scope = rememberCoroutineScope()
    var draft by remember { mutableStateOf(ImportDraft()) }
    val (tab, name, url, batchText, rawText) = draft
    val operations = graph.profileOperations
    val progress by operations.progress.collectAsState()
    val batchEntries = remember(batchText) { parseBatchSubscriptions(batchText) }

    fun editProfile(success: String, failure: String, edit: suspend () -> Boolean) {
        val pending = graph.submitProfileEdit(edit) ?: return
        scope.launch {
            if (pending.await()) toast.info(success) else toast.error(failure)
        }
    }

    DesktopModalFrame(title = "配置管理", width = 548.dp, onDismiss = onDismiss, visibilityScope = visibilityScope) {
        if (profileState.profiles.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("已导入配置", style = WispDesktopType.eyebrow, color = c.mid)
                profileState.profiles.forEach { p ->
                    val active = p.id == profileState.activeProfileId
                    val hover = remember { MutableInteractionSource() }
                    val hovered by hover.collectIsHoveredAsState()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (active) c.rowActive else if (hovered) c.rowHover else c.surfaceSubtle)
                            .hoverable(hover)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(
                            Modifier
                                .weight(1f)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                                    editProfile("已切换至「${p.name}」", "切换配置失败") { graph.profileStore.selectProfile(p.id) }
                                },
                        ) {
                            Text(
                                text = p.name,
                                style = WispDesktopType.bodyStrong,
                                color = if (active) c.accent else c.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text("${p.nodeCount} 个节点", style = WispDesktopType.small, color = c.quiet)
                        }
                        if (!p.sourceUrl.isNullOrBlank()) {
                            TextActionLink("更新") {
                                val refresh = operations.submit {
                                    graph.profileStore.importFromUrl(p.sourceUrl, p.name, existingId = p.id)
                                        .onSuccess { graph.controller.reloadIfRunning() }
                                } ?: return@TextActionLink
                                scope.launch {
                                    val r = refresh.await()
                                    r.onSuccess {
                                        toast.success("已更新「${it.meta.name}」（${it.meta.nodeCount} 节点）")
                                    }.onFailure {
                                        toast.error("更新订阅失败")
                                    }
                                }
                            }
                        }
                        TextActionLink("删除", color = c.red) {
                            editProfile("已删除「${p.name}」", "删除配置失败") { graph.profileStore.deleteProfile(p.id) }
                        }
                    }
                }
            }
        }

        SlidingSegmentedControl(
            items = listOf(0 to "订阅链接", 1 to "批量导入", 2 to "手动导入"),
            selected = tab,
            onSelect = { draft = draft.copy(tab = it) },
            fillWidth = true,
            modifier = Modifier.fillMaxWidth(),
        )

        when (tab) {
            0 -> {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    DesktopTextField(value = name, onValueChange = { draft = draft.copy(name = it) }, placeholder = "配置名称（留空自动识别）", modifier = Modifier.fillMaxWidth())
                    DesktopTextField(value = url, onValueChange = { draft = draft.copy(url = it) }, placeholder = "https://...", modifier = Modifier.fillMaxWidth())
                }
            }
            1 -> {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("每行一条订阅，支持「名称 | https://...」", style = WispDesktopType.caption, color = c.quiet)
                        if (batchEntries.isNotEmpty()) {
                            Text("共 ${batchEntries.size} 条", style = WispDesktopType.small, color = c.accent)
                        }
                    }
                    DesktopTextField(
                        value = batchText,
                        onValueChange = { draft = draft.copy(batch = it) },
                        placeholder = "主线路 | https://example.com/sub1\nhttps://example.com/sub2",
                        singleLine = false,
                        modifier = Modifier.fillMaxWidth().height(132.dp),
                    )
                }
            }
            else -> {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    DesktopTextField(value = name, onValueChange = { draft = draft.copy(name = it) }, placeholder = "配置名称（留空自动识别）", modifier = Modifier.fillMaxWidth())
                    DesktopTextField(
                        value = rawText,
                        onValueChange = { draft = draft.copy(raw = it) },
                        placeholder = "粘贴 Clash YAML、sing-box JSON 或 vless:// / trojan:// / ss:// 链接",
                        singleLine = false,
                        modifier = Modifier.fillMaxWidth().height(124.dp),
                    )
                }
            }
        }

        val canSubmit = progress == null && when (tab) {
            0 -> url.isNotBlank()
            1 -> batchEntries.isNotEmpty()
            else -> rawText.isNotBlank()
        }
        val submitLabel = progress ?: when {
            tab == 1 && batchEntries.size > 1 -> "批量导入（${batchEntries.size}）"
            else -> "导入配置"
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            DesktopButton(
                text = submitLabel,
                primary = true,
                enabled = canSubmit,
                onClick = {
                    val submitted = draft
                    if (submitted.tab == 1) {
                        val entries = parseBatchSubscriptions(submitted.batch)
                        if (entries.isEmpty()) return@DesktopButton
                        val pending = operations.submit { report ->
                            val result = importBatch(graph.profileStore, entries, report)
                            if (result.activated) graph.controller.reloadIfRunning()
                            result
                        } ?: return@DesktopButton
                        scope.launch {
                            val result = pending.await()
                            draft = draft.afterImport(submitted, result.failed)
                            when {
                                result.count > 0 && !result.activated -> toast.error("已导入 ${result.count} 个配置，但切换配置失败")
                                result.failed.isNotEmpty() -> toast.error("成功导入 ${result.count} 个，${result.failed.size} 个失败")
                                else -> {
                                    toast.success("已批量导入 ${result.count} 个配置（共 ${result.nodes} 节点）")
                                    if (draft.canDismiss(submitted)) onDismiss()
                                }
                            }
                        }
                    } else {
                        val pending = operations.submit {
                            val result = if (submitted.tab == 0) {
                                graph.profileStore.importFromUrl(submitted.url, submitted.name.ifBlank { null })
                            } else {
                                graph.profileStore.importFromText(submitted.raw, submitted.name.ifBlank { "手动导入" })
                            }
                            result.onSuccess { graph.controller.reloadIfRunning() }
                        } ?: return@DesktopButton
                        scope.launch {
                            pending.await().onSuccess {
                                draft = draft.afterImport(submitted)
                                toast.success("已导入「${it.meta.name}」（${it.meta.nodeCount} 节点）")
                                if (draft.canDismiss(submitted)) onDismiss()
                            }.onFailure {
                                // Network exceptions may contain the subscription URL.
                                toast.error("导入配置失败，请检查订阅地址或配置内容")
                            }
                        }
                    }
                },
            )
        }
    }
}

internal enum class InvitePolicy(val placeholder: String) {
    Loading("邀请码（读取中…）"),
    Required("邀请码（必填）"),
    Optional("邀请码（选填）"),
    Unknown("邀请码（选填）"),
    ;

    // Legacy servers may not expose /auth/config. They still validate at registration.
    fun accepts(code: String) = this != Loading && (this != Required || code.isNotBlank())
}

@Composable
internal fun registrationPolicy(attempt: Int, fetch: suspend () -> DesktopAuthConfig?): InvitePolicy {
    var policy by remember(attempt) { mutableStateOf(InvitePolicy.Loading) }
    LaunchedEffect(attempt) {
        while (true) {
            policy = when (fetch()?.requireInvite) {
                true -> InvitePolicy.Required
                false -> InvitePolicy.Optional
                null -> InvitePolicy.Unknown
            }
            // An open form must not stay blocked after the admin relaxes the policy.
            delay(60_000L)
        }
    }
    return policy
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
        LaunchedEffect(session.accountId) { graph.cloudService.refreshDevices() }
    }
    val policy = if (session == null && isRegister && !exiting) {
        registrationPolicy(registrationAttempt) { graph.cloudService.fetchAuthConfig() }
    } else InvitePolicy.Unknown

    DesktopModalFrame(
        title = if (session == null) (if (isRegister) "注册账号" else "账号登录") else "账号",
        width = 448.dp,
        onDismiss = onDismiss,
        visibilityScope = visibilityScope,
    ) {
        if (session == null) {
            SlidingSegmentedControl(
                items = listOf(false to "登录", true to "注册"),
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
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                            placeholder = policy.placeholder,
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
                    policy.accepts(inviteCode)
            } else {
                !busy && loginIdentifier.trim().isNotEmpty() && password.isNotEmpty()
            }

            DesktopButton(
                text = if (busy) "请稍候…" else if (isRegister) "创建账号" else "登录",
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
                                onDismiss()
                            }
                            is DesktopCloudResult.Error -> {
                                if (isRegister) registrationAttempt++
                                toast.error(res.message)
                            }
                        }
                    }
                },
            )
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
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(Brush.linearGradient(listOf(Color(0xFF56B2FF), Color(0xFF0A7AFF), Color(0xFF004EC4)))),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = session.username.firstOrNull()?.uppercaseChar()?.toString() ?: "W",
                            style = WispDesktopType.heading.copy(fontWeight = FontWeight.Bold),
                            color = Color.White,
                        )
                    }
                    Column {
                        Text(session.username, style = WispDesktopType.heading, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (!session.email.isNullOrBlank()) {
                            Text(session.email, style = WispDesktopType.caption, color = c.mid, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                DesktopButton(
                    text = if (accountState.syncStatus == DesktopSyncStatus.SYNCING) "同步中…" else "立即同步",
                    primary = true,
                    enabled = accountState.syncStatus != DesktopSyncStatus.SYNCING &&
                        (!session.vaultEnabled || vaultPassphrase.isNotEmpty()),
                    onClick = {
                        val pass = if (session.vaultEnabled) vaultPassphrase else null
                        scope.launch {
                            when (val r = graph.cloudService.syncNow(pass)) {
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
                SettingSwitchRow("加密配置库（端到端同步订阅）", session.vaultEnabled) { on ->
                    scope.launch {
                        if (!graph.accountStore.updateVaultEnabled(on, accountState)) {
                            toast.error("保存配置库开关失败")
                        } else if (!on) {
                            vaultPassphrase = ""
                        }
                    }
                }
                if (session.vaultEnabled) {
                    DesktopTextField(
                        value = vaultPassphrase,
                        onValueChange = { vaultPassphrase = it },
                        placeholder = "输入主口令以加密/解密订阅（仅本机使用）",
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

            // Devices
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.surfaceSubtle)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("已登录设备（${session.devices.size}）", style = WispDesktopType.bodyStrong, color = c.ink)
                session.devices.forEach { dev ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column {
                            Text(dev.name.ifBlank { dev.platform }, style = WispDesktopType.bodyMedium, color = c.ink)
                            Text(
                                if (dev.current) "${dev.platform} · 当前设备" else dev.platform,
                                style = WispDesktopType.small,
                                color = if (dev.current) c.accent else c.quiet,
                            )
                        }
                        if (!dev.current) {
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

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextActionLink(if (showChangePw) "取消修改密码" else "修改密码", color = c.mid) {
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
                    DesktopTextField(oldPw, { oldPw = it }, "当前密码", visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                    DesktopTextField(newPw, { newPw = it }, "新密码（建议 8 位以上，含大小写字母、数字或符号）", visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                    DesktopButton("确认更新密码", primary = true, enabled = oldPw.isNotEmpty() && DesktopCloudService.validNewPassword(newPw)) {
                        scope.launch {
                            when (val r = graph.cloudService.changePassword(oldPw, newPw)) {
                                is DesktopCloudResult.Success -> {
                                    oldPw = ""
                                    newPw = ""
                                    showChangePw = false
                                    toast.success("密码已更新，其余设备已下线")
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

private enum class SettingsSection(val title: String, val icon: ImageVector) {
    APPEARANCE("外观与主题", Icons.Outlined.Palette),
    GENERAL("运行与常规", Icons.Outlined.Tune),
    NETWORK("网络与内核", Icons.Outlined.Memory),
    ABOUT("关于与更新", Icons.Outlined.Info),
}

@Composable
fun SettingsDialog(
    graph: DesktopAppGraph,
    settings: DesktopSettings,
    runtime: DesktopRuntimeState,
    visibilityScope: AnimatedVisibilityScope? = null,
    onDismiss: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val toast = LocalDesktopToast.current
    val scope = rememberCoroutineScope()
    val shape = RoundedCornerShape(18.dp)

    var section by remember { mutableStateOf(SettingsSection.APPEARANCE) }
    var saving by remember { mutableStateOf(false) }
    var bootBusy by remember { mutableStateOf(false) }
    var portText by remember(settings.mixedPort) { mutableStateOf(settings.mixedPort.toString()) }
    var directDns by remember(settings.directDns) { mutableStateOf(settings.directDns) }
    var remoteDoh by remember(settings.remoteDoh) { mutableStateOf(settings.remoteDoh) }
    var binPath by remember(settings.singBoxPath) { mutableStateOf(settings.singBoxPath.orEmpty()) }
    var checkingUpdate by remember { mutableStateOf(false) }
    var updateInfo by remember { mutableStateOf<DesktopUpdateInfo?>(null) }

    val exiting = visibilityScope != null && visibilityScope.transition.targetState != EnterExitState.Visible
    val inputGuard = if (exiting) {
        val focus = LocalFocusManager.current
        LaunchedEffect(Unit) { focus.clearFocus(force = true) }
        Modifier.onPreviewKeyEvent { true }.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
            }
        }
    } else Modifier

    val cardAnimModifier = if (visibilityScope != null) {
        with(visibilityScope) {
            Modifier.animateEnterExit(
                enter = scaleIn(
                    initialScale = 0.95f,
                    animationSpec = tween(220, easing = FastOutSlowInEasing),
                ) + slideInVertically(
                    initialOffsetY = { (it * 0.04f).toInt() },
                    animationSpec = tween(220, easing = FastOutSlowInEasing),
                ),
                exit = scaleOut(
                    targetScale = 0.97f,
                    animationSpec = tween(140, easing = FastOutSlowInEasing),
                ),
            )
        }
    } else Modifier

    fun applySettings(edit: (DesktopSettings) -> DesktopSettings) {
        val result = graph.controller.saveAndReload { graph.settingsStore.update(edit) }
        scope.launch {
            if (!result.await()) toast.error("设置保存失败")
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.modalScrim)
            .then(inputGuard)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = cardAnimModifier
                .width(676.dp)
                .height(544.dp)
                .shadow(
                    elevation = 22.dp,
                    shape = shape,
                    ambientColor = Color.Black.copy(alpha = if (c.dark) 0.56f else 0.18f),
                    spotColor = Color.Black.copy(alpha = if (c.dark) 0.56f else 0.18f),
                )
                .clip(shape)
                .background(c.canvas)
                .border(1.dp, c.surfaceBorder, shape)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
        ) {
            // Left tactile settings sidebar
            Column(
                modifier = Modifier
                    .width(168.dp)
                    .fillMaxHeight()
                    .background(c.shell)
                    .padding(horizontal = 12.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "设置",
                    style = WispDesktopType.heading,
                    color = c.ink,
                    modifier = Modifier.padding(start = 8.dp, bottom = 12.dp),
                )
                SettingsSection.entries.forEach { item ->
                    val sel = item == section
                    val hover = remember(item) { MutableInteractionSource() }
                    val hovered by hover.collectIsHoveredAsState()
                    val navShape = RoundedCornerShape(10.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(navShape)
                            .background(if (sel) c.surface else if (hovered) c.rowHover else Color.Transparent)
                            .then(if (sel) Modifier.border(0.75.dp, c.surfaceBorder, navShape) else Modifier)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .hoverable(hover)
                            .clickable(interactionSource = hover, indication = null) { section = item }
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        Icon(
                            imageVector = item.icon,
                            contentDescription = null,
                            tint = if (sel) c.accent else c.mid,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = item.title,
                            style = if (sel) WispDesktopType.bodyStrong else WispDesktopType.bodyMedium,
                            color = if (sel) c.ink else c.mid,
                            maxLines = 1,
                        )
                    }
                }
            }

            // Right elevated settings detail pane
            Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 24.dp, end = 16.dp, top = 16.dp, bottom = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(section.title, style = WispDesktopType.topbar, color = c.ink)
                    val closeHover = remember { MutableInteractionSource() }
                    val hovered by closeHover.collectIsHoveredAsState()
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (hovered) c.rowHover else Color.Transparent)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .hoverable(closeHover)
                            .clickable(interactionSource = closeHover, indication = null, onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = c.mid, modifier = Modifier.size(16.dp))
                    }
                }

                AnimatedContent(
                    targetState = section,
                    transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(100)) },
                    label = "settings_section",
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                ) { current ->
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(start = 24.dp, end = 24.dp, top = 6.dp, bottom = 22.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        when (current) {
                            SettingsSection.APPEARANCE -> {
                                SettingsGroupPanel(title = "主题模式") {
                                    SlidingSegmentedControl(
                                        items = listOf(null to "跟随系统", false to "浅色", true to "深色"),
                                        selected = settings.darkTheme,
                                        onSelect = { mode ->
                                            scope.launch {
                                                if (!graph.settingsStore.update { it.copy(darkTheme = mode) }) {
                                                    toast.error("保存外观失败")
                                                }
                                            }
                                        },
                                        fillWidth = true,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }

                                val swatches = remember {
                                    mapOf(
                                        DesktopSettings.ACCENT_BLUE to Color(0xFF0066FF),
                                        DesktopSettings.ACCENT_CYAN to Color(0xFF0891B2),
                                        DesktopSettings.ACCENT_SLATE to Color(0xFF334155),
                                        DesktopSettings.ACCENT_AMBER to Color(0xFFD97706),
                                    )
                                }
                                SettingsGroupPanel(title = "强调色") {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        DesktopSettings.ACCENT_THEMES.forEach { (key, label) ->
                                            val active = settings.accentTheme == key
                                            val dotColor = swatches[key] ?: c.accent
                                            val swHover = remember(key) { MutableInteractionSource() }
                                            val swHovered by swHover.collectIsHoveredAsState()
                                            val swShape = RoundedCornerShape(12.dp)
                                            Column(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .clip(swShape)
                                                    .background(if (active) c.accentSoft else if (swHovered) c.rowHover else c.surfaceSubtle)
                                                    .border(
                                                        width = if (active) 1.5.dp else 0.75.dp,
                                                        color = if (active) c.accent else c.surfaceBorder,
                                                        shape = swShape,
                                                    )
                                                    .pointerHoverIcon(PointerIcon.Hand)
                                                    .hoverable(swHover)
                                                    .clickable(interactionSource = swHover, indication = null) {
                                                        if (!active) {
                                                            scope.launch {
                                                                if (!graph.settingsStore.update { it.copy(accentTheme = key) }) {
                                                                    toast.error("保存主题色失败")
                                                                }
                                                            }
                                                        }
                                                    }
                                                    .padding(vertical = 11.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                verticalArrangement = Arrangement.spacedBy(7.dp),
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(22.dp)
                                                        .clip(CircleShape)
                                                        .background(dotColor),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    if (active) {
                                                        Icon(Icons.Rounded.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(13.dp))
                                                    }
                                                }
                                                Text(
                                                    text = label,
                                                    style = if (active) WispDesktopType.caption.copy(fontWeight = FontWeight.SemiBold) else WispDesktopType.caption,
                                                    color = if (active) c.ink else c.mid,
                                                )
                                            }
                                        }
                                    }
                                }

                                SettingsGroupPanel(title = "系统托盘") {
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text("托盘右键样式", style = WispDesktopType.bodyMedium, color = c.ink)
                                        SlidingSegmentedControl(
                                            items = listOf(TrayStyle.PANEL to "面板", TrayStyle.MENU to "菜单"),
                                            selected = settings.trayStyle,
                                            onSelect = { style ->
                                                scope.launch {
                                                    if (!graph.settingsStore.update { it.copy(trayStyle = style) }) {
                                                        toast.error("保存托盘样式失败")
                                                    }
                                                }
                                            },
                                        )
                                    }
                                    SettingsInsetDivider()
                                    SettingSwitchRow("关闭窗口时最小化到托盘", settings.minimizeToTray) { on ->
                                        scope.launch {
                                            if (!graph.settingsStore.update { it.copy(minimizeToTray = on) }) {
                                                toast.error("保存托盘设置失败")
                                            }
                                        }
                                    }
                                }
                            }

                            SettingsSection.GENERAL -> {
                                SettingsGroupPanel(title = "启动与后台") {
                                    SettingSwitchRow("开机自动启动（静默驻留托盘）", settings.startOnBoot) { on ->
                                        if (bootBusy) return@SettingSwitchRow
                                        bootBusy = true
                                        scope.launch {
                                            val reg = WindowsStartupManager.setEnabled(on)
                                            if (reg.isSuccess) {
                                                val saved = graph.settingsStore.update { it.copy(startOnBoot = on) }
                                                if (saved) toast.success(if (on) "已开启开机自启" else "已关闭开机自启")
                                                else toast.error("保存开机自启状态失败")
                                            } else {
                                                toast.error(reg.exceptionOrNull()?.message ?: "修改开机自启失败")
                                            }
                                            bootBusy = false
                                        }
                                    }
                                    SettingsInsetDivider()
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text("定时刷新订阅", style = WispDesktopType.bodyMedium, color = c.ink)
                                        SlidingSegmentedControl(
                                            items = listOf(0 to "关闭", 6 to "6h", 12 to "12h", 24 to "24h"),
                                            selected = settings.autoRefreshHours,
                                            onSelect = { hours ->
                                                scope.launch {
                                                    if (!graph.settingsStore.update { it.copy(autoRefreshHours = hours) }) {
                                                        toast.error("保存刷新周期失败")
                                                    }
                                                }
                                            },
                                        )
                                    }
                                }

                                SettingsGroupPanel(title = "代理行为") {
                                    SettingSwitchRow("局域网共享", settings.allowLan) { on ->
                                        applySettings { it.copy(allowLan = on) }
                                    }
                                    SettingsInsetDivider()
                                    SettingSwitchRow("Fake-IP 解析", settings.fakeIp) { on ->
                                        applySettings { it.copy(fakeIp = on) }
                                    }
                                }
                            }

                            SettingsSection.NETWORK -> {
                                SettingsGroupPanel(title = "TUN 虚拟网卡") {
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text("协议栈", style = WispDesktopType.bodyMedium, color = c.ink)
                                        SlidingSegmentedControl(
                                            items = EffectiveSettings.TUN_STACKS.map { it to it.uppercase() },
                                            selected = settings.tunStack,
                                            onSelect = { st -> applySettings { it.copy(tunStack = st) } },
                                        )
                                    }
                                }

                                SettingsGroupPanel(title = "端口与 DNS") {
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        DesktopTextField(portText, { if (!saving) portText = it.filter(Char::isDigit).take(5) }, "端口（7890）", modifier = Modifier.width(116.dp))
                                        DesktopTextField(directDns, { if (!saving) directDns = it }, "直连 DNS（223.5.5.5）", modifier = Modifier.weight(1f))
                                    }
                                    DesktopTextField(remoteDoh, { if (!saving) remoteDoh = it }, "远程 DoH（https://1.1.1.1/dns-query）", modifier = Modifier.fillMaxWidth())
                                }

                                SettingsGroupPanel(title = "sing-box 内核") {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Text("内核状态", style = WispDesktopType.caption, color = c.mid)
                                        Text(
                                            if (runtime.singBoxFound) "已就绪  v${runtime.singBoxVersion}" else "未检测到 sing-box.exe",
                                            style = WispDesktopType.small.copy(fontWeight = FontWeight.SemiBold),
                                            color = if (runtime.singBoxFound) c.success else c.amber,
                                        )
                                    }
                                    DesktopTextField(binPath, { if (!saving) binPath = it }, "自定义内核路径（留空自动查找内置内核）", modifier = Modifier.fillMaxWidth())
                                }

                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                    DesktopButton("保存并应用", primary = true, enabled = !saving) {
                                        if (saving) return@DesktopButton
                                        val port = portText.toIntOrNull()
                                        if (port == null || !LocalNetworkOptions.validPort(port)) {
                                            toast.error("端口需在 1024–65535 且不与测速端口冲突")
                                            return@DesktopButton
                                        }
                                        if ((directDns.isNotBlank() && !NetUtil.isValidDirectDns(directDns.trim())) ||
                                            (remoteDoh.isNotBlank() && !NetUtil.isValidHttpsUrl(remoteDoh.trim()))
                                        ) {
                                            toast.error("直连 DNS 或远程 DoH 地址无效")
                                            return@DesktopButton
                                        }
                                        val dns = directDns.trim().ifBlank { "223.5.5.5" }
                                        val doh = remoteDoh.trim().ifBlank { "https://1.1.1.1/dns-query" }
                                        val path = binPath.trim().ifBlank { null }
                                        saving = true
                                        val result = graph.controller.saveAndReload {
                                            val saved = graph.settingsStore.update {
                                                it.copy(mixedPort = port, directDns = dns, remoteDoh = doh, singBoxPath = path)
                                            }
                                            if (saved) graph.controller.refreshBinaryStatus()
                                            saved
                                        }
                                        scope.launch {
                                            val saved = result.await()
                                            saving = false
                                            if (saved) toast.success("网络与内核设置已生效")
                                            else toast.error("设置保存失败")
                                        }
                                    }
                                }
                            }

                            SettingsSection.ABOUT -> {
                                SettingsGroupPanel {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        WispBrandMark(size = 46.dp)
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Text("Wisp Desktop", style = WispDesktopType.heading, color = c.ink)
                                            Text(
                                                "版本 v${DesktopUpdateChecker.CURRENT_VERSION}  ·  sing-box ${runtime.singBoxVersion}",
                                                style = WispDesktopType.caption,
                                                color = c.mid,
                                            )
                                        }
                                        DesktopButton(
                                            text = if (checkingUpdate) "检查中…" else "检查更新",
                                            accentSoft = true,
                                            enabled = !checkingUpdate,
                                            onClick = {
                                                checkingUpdate = true
                                                scope.launch {
                                                    val res = DesktopUpdateChecker.checkLatest(graph.cloudService.effectiveBaseUrl())
                                                    checkingUpdate = false
                                                    res.onSuccess { info ->
                                                        updateInfo = info
                                                        if (info.isNewer) toast.info("发现新版本 v${info.versionName}")
                                                        else toast.success("当前已是最新版本")
                                                    }.onFailure {
                                                        toast.error("检查更新失败，请稍后重试")
                                                    }
                                                }
                                            },
                                        )
                                    }
                                }

                                val found = updateInfo
                                if (found != null) {
                                    SettingsGroupPanel(title = if (found.isNewer) "发现新版本 v${found.versionName}" else "版本状态") {
                                        Text(
                                            text = if (found.isNewer) found.releaseNotes.ifBlank { "包含体验优化与稳定性修复" }
                                            else "当前版本 v${DesktopUpdateChecker.CURRENT_VERSION} 已是最新（远端 v${found.versionName}）",
                                            style = WispDesktopType.caption,
                                            color = c.mid,
                                        )
                                        if (found.isNewer) {
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                                DesktopButton("前往下载", primary = true) {
                                                    runCatching {
                                                        if (Desktop.isDesktopSupported()) {
                                                            Desktop.getDesktop().browse(URI(found.downloadUrl))
                                                        }
                                                    }.onFailure { toast.error("无法打开浏览器下载链接") }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsGroupPanel(
    title: String? = null,
    content: @Composable () -> Unit,
) {
    val c = LocalDesktopColors.current
    val shape = RoundedCornerShape(14.dp)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!title.isNullOrBlank()) {
            Text(
                text = title,
                style = WispDesktopType.eyebrow.copy(fontSize = 12.sp),
                color = c.mid,
                modifier = Modifier.padding(start = 2.dp),
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(c.surface)
                .border(0.85.dp, c.surfaceBorder, shape)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            content()
        }
    }
}

@Composable
private fun SettingsInsetDivider() {
    val c = LocalDesktopColors.current
    Box(Modifier.fillMaxWidth().height(0.8.dp).background(c.surfaceBorder))
}

@Composable
private fun SettingSwitchRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val c = LocalDesktopColors.current
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = WispDesktopType.bodyMedium, color = c.ink)
        WispDesktopSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
