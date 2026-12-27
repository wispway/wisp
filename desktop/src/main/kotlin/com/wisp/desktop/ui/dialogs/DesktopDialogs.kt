package com.wisp.desktop.ui.dialogs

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
import androidx.compose.material.icons.rounded.Close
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.LocalNetworkOptions
import com.wisp.core.util.NetUtil
import com.wisp.desktop.cloud.DesktopCloudResult
import com.wisp.desktop.cloud.DesktopCloudService
import com.wisp.desktop.cloud.DesktopSnapshotItem
import com.wisp.desktop.data.DesktopAccountState
import com.wisp.desktop.data.DesktopProfileState
import com.wisp.desktop.data.DesktopRuntimeState
import com.wisp.desktop.data.DesktopSettings
import com.wisp.desktop.data.DesktopSyncStatus
import com.wisp.desktop.data.TrayStyle
import com.wisp.desktop.runtime.DesktopAppGraph
import com.wisp.desktop.ui.components.DesktopButton
import com.wisp.desktop.ui.components.DesktopTextField
import com.wisp.desktop.ui.components.LocalDesktopToast
import com.wisp.desktop.ui.components.SlidingSegmentedControl
import com.wisp.desktop.ui.components.TextActionLink
import com.wisp.desktop.ui.components.WispDesktopSwitch
import com.wisp.desktop.ui.theme.LocalDesktopColors
import com.wisp.desktop.ui.theme.WispDesktopType
import kotlinx.coroutines.async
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
            val pipeIdx = line.indexOf('|')
            if (pipeIdx >= 0) {
                val n = line.substring(0, pipeIdx).trim().takeIf { it.isNotEmpty() }
                val u = line.substring(pipeIdx + 1).trim()
                BatchSubscriptionEntry(line, n, u)
            } else {
                BatchSubscriptionEntry(line, null, line)
            }
        }
        .filter { it.url.isNotEmpty() }
        .toList()

@Composable
fun DesktopModalFrame(
    title: String,
    width: Dp = 500.dp,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    val c = LocalDesktopColors.current
    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.modalScrim)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .width(width)
                .heightIn(max = 680.dp)
                .shadow(
                    elevation = 20.dp,
                    shape = shape,
                    ambientColor = Color.Black.copy(alpha = if (c.dark) 0.55f else 0.20f),
                    spotColor = Color.Black.copy(alpha = if (c.dark) 0.55f else 0.20f),
                )
                .clip(shape)
                .background(c.canvas)
                .border(1.dp, c.canvasBorder, shape)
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
    onDismiss: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val toast = LocalDesktopToast.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) } // 0=订阅链接, 1=批量订阅, 2=粘贴内容
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var batchText by remember { mutableStateOf("") }
    var rawText by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var batchProgress by remember { mutableStateOf<String?>(null) }

    val batchEntries = remember(batchText) { parseBatchSubscriptions(batchText) }

    DesktopModalFrame(title = "配置管理", width = 548.dp, onDismiss = onDismiss) {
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
                            .background(if (active) c.rowActive else if (hovered) c.rowHover else c.surface)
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
                                    val result = graph.controller.saveAndReload { graph.profileStore.selectProfile(p.id) }
                                    scope.launch {
                                        if (result.await()) {
                                            toast.info("已切换至「${p.name}」")
                                        } else {
                                            toast.error("切换配置失败")
                                        }
                                    }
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
                                if (busy) return@TextActionLink
                                busy = true
                                val refresh = graph.scope.async {
                                    graph.profileStore.importFromUrl(p.sourceUrl, p.name, existingId = p.id)
                                        .onSuccess { graph.controller.reloadIfRunning() }
                                }
                                scope.launch {
                                    val r = refresh.await()
                                    busy = false
                                    r.onSuccess {
                                        toast.success("已更新「${it.meta.name}」（${it.meta.nodeCount} 节点）")
                                    }.onFailure {
                                        toast.error(it.message ?: "更新订阅失败")
                                    }
                                }
                            }
                        }
                        TextActionLink("删除", color = c.red) {
                            val result = graph.controller.saveAndReload { graph.profileStore.deleteProfile(p.id) }
                            scope.launch {
                                if (result.await()) {
                                    toast.info("已删除「${p.name}」")
                                } else {
                                    toast.error("删除配置失败")
                                }
                            }
                        }
                    }
                }
            }
        }

        SlidingSegmentedControl(
            items = listOf(0 to "订阅链接", 1 to "批量订阅", 2 to "粘贴内容"),
            selected = tab,
            onSelect = { tab = it },
            fillWidth = true,
            modifier = Modifier.fillMaxWidth(),
        )

        when (tab) {
            0 -> {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    DesktopTextField(value = name, onValueChange = { name = it }, placeholder = "配置名称（留空自动识别）", modifier = Modifier.fillMaxWidth())
                    DesktopTextField(value = url, onValueChange = { url = it }, placeholder = "https://...", modifier = Modifier.fillMaxWidth())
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
                        onValueChange = { batchText = it },
                        placeholder = "主线路 | https://example.com/sub1\nhttps://example.com/sub2",
                        singleLine = false,
                        modifier = Modifier.fillMaxWidth().height(132.dp),
                    )
                }
            }
            else -> {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    DesktopTextField(value = name, onValueChange = { name = it }, placeholder = "配置名称（留空自动识别）", modifier = Modifier.fillMaxWidth())
                    DesktopTextField(
                        value = rawText,
                        onValueChange = { rawText = it },
                        placeholder = "粘贴 Clash YAML、sing-box JSON 或 vless:// / trojan:// / ss:// 链接",
                        singleLine = false,
                        modifier = Modifier.fillMaxWidth().height(124.dp),
                    )
                }
            }
        }

        val canSubmit = !busy && when (tab) {
            0 -> url.isNotBlank()
            1 -> batchEntries.isNotEmpty()
            else -> rawText.isNotBlank()
        }
        val submitLabel = when {
            batchProgress != null -> batchProgress!!
            busy -> "导入中…"
            tab == 1 && batchEntries.size > 1 -> "批量导入（${batchEntries.size}）"
            else -> "导入配置"
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            DesktopButton(
                text = submitLabel,
                primary = true,
                enabled = canSubmit,
                onClick = {
                    if (tab == 1) {
                        val entries = batchEntries
                        if (entries.isEmpty()) return@DesktopButton
                        busy = true
                        batchProgress = "导入中 0/${entries.size}…"
                        val pendingBatch = graph.scope.async {
                            var okCount = 0
                            var totalNodes = 0
                            val failedLines = mutableListOf<String>()
                            var firstError: String? = null
                            entries.forEachIndexed { idx, entry ->
                                batchProgress = "导入中 ${idx + 1}/${entries.size}…"
                                val r = graph.profileStore.importFromUrl(entry.url, entry.name)
                                r.onSuccess {
                                    okCount++
                                    totalNodes += it.meta.nodeCount
                                }.onFailure { err ->
                                    failedLines += entry.rawLine
                                    if (firstError == null) firstError = err.message
                                }
                            }
                            if (okCount > 0) graph.controller.reloadIfRunning()
                            Triple(okCount, totalNodes, failedLines to firstError)
                        }
                        scope.launch {
                            val (okCount, totalNodes, failPair) = pendingBatch.await()
                            val (failedLines, firstErr) = failPair
                            busy = false
                            batchProgress = null
                            if (failedLines.isEmpty()) {
                                batchText = ""
                                toast.success("已批量导入 $okCount 个配置（共 $totalNodes 节点）")
                                onDismiss()
                            } else {
                                batchText = failedLines.joinToString("\n")
                                val summary = if (okCount > 0) {
                                    "成功导入 $okCount 个，${failedLines.size} 个失败"
                                } else {
                                    firstErr ?: "批量导入失败（${failedLines.size} 条）"
                                }
                                toast.error(summary)
                            }
                        }
                    } else {
                        busy = true
                        val fromUrl = tab == 0
                        val input = if (fromUrl) url else rawText
                        val inputName = name
                        val pendingImport = graph.scope.async {
                            val result = if (fromUrl) {
                                graph.profileStore.importFromUrl(input, inputName.ifBlank { null })
                            } else {
                                graph.profileStore.importFromText(input, inputName.ifBlank { "手动导入" })
                            }
                            result.onSuccess { graph.controller.reloadIfRunning() }
                        }
                        scope.launch {
                            val res = pendingImport.await()
                            busy = false
                            res.onSuccess {
                                if (fromUrl && url == input) url = ""
                                if (!fromUrl && rawText == input) rawText = ""
                                if (name == inputName) name = ""
                                toast.success("已导入「${it.meta.name}」（${it.meta.nodeCount} 节点）")
                                onDismiss()
                            }.onFailure {
                                toast.error(it.message ?: "导入配置失败")
                            }
                        }
                    }
                },
            )
        }
    }
}

@Composable
fun AccountCloudDialog(
    graph: DesktopAppGraph,
    accountState: DesktopAccountState,
    onDismiss: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val toast = LocalDesktopToast.current
    val scope = rememberCoroutineScope()
    val session = accountState.session

    var isRegister by remember { mutableStateOf(false) }
    var emailOrUser by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var inviteCode by remember { mutableStateOf("") }
    var nickname by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    var showChangePw by remember { mutableStateOf(false) }
    var oldPw by remember { mutableStateOf("") }
    var newPw by remember { mutableStateOf("") }
    var snapshots by remember { mutableStateOf<List<DesktopSnapshotItem>>(emptyList()) }
    var showSnapshots by remember { mutableStateOf(false) }

    LaunchedEffect(session?.accountId) {
        if (session != null) {
            graph.cloudService.refreshDevices()
        }
    }

    DesktopModalFrame(title = if (session == null) "账号登录" else "账号", width = 448.dp, onDismiss = onDismiss) {
        if (session == null) {
            SlidingSegmentedControl(
                items = listOf(false to "登录", true to "注册"),
                selected = isRegister,
                onSelect = { isRegister = it },
                fillWidth = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DesktopTextField(
                    value = emailOrUser,
                    onValueChange = { emailOrUser = it },
                    placeholder = if (isRegister) "邮箱地址" else "邮箱或用户名",
                    modifier = Modifier.fillMaxWidth(),
                )
                DesktopTextField(
                    value = password,
                    onValueChange = { password = it },
                    placeholder = if (isRegister) "设置密码（8 至 128 字节）" else "密码",
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (isRegister) {
                    DesktopTextField(
                        value = inviteCode,
                        onValueChange = { inviteCode = it.uppercase() },
                        placeholder = "邀请码",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    DesktopTextField(
                        value = nickname,
                        onValueChange = { nickname = it },
                        placeholder = "昵称（选填）",
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            DesktopButton(
                text = if (busy) "请稍候…" else if (isRegister) "创建账号" else "登录",
                primary = true,
                enabled = !busy && emailOrUser.isNotBlank() && password.isNotEmpty() &&
                    (!isRegister || DesktopCloudService.validNewPassword(password)),
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    busy = true
                    scope.launch {
                        val res = if (isRegister) {
                            graph.cloudService.register(emailOrUser.trim(), password, inviteCode.trim(), nickname.trim().ifBlank { null })
                        } else {
                            graph.cloudService.login(emailOrUser.trim(), password)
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
                    enabled = accountState.syncStatus != DesktopSyncStatus.SYNCING,
                    onClick = {
                        scope.launch {
                            when (val r = graph.cloudService.syncNow()) {
                                is DesktopCloudResult.Success -> toast.success("同步完成（v${r.data.revision}）")
                                is DesktopCloudResult.Error -> toast.error(r.message)
                            }
                        }
                    },
                )
            }

            // Snapshots
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.surface)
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
                    .background(c.surface)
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
                    scope.launch {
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
                    DesktopTextField(newPw, { newPw = it }, "新密码（8 至 128 字节）", visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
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

@Composable
fun SettingsDialog(
    graph: DesktopAppGraph,
    settings: DesktopSettings,
    runtime: DesktopRuntimeState,
    onDismiss: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val toast = LocalDesktopToast.current
    val scope = rememberCoroutineScope()
    var portText by remember(settings.mixedPort) { mutableStateOf(settings.mixedPort.toString()) }
    var directDns by remember(settings.directDns) { mutableStateOf(settings.directDns) }
    var remoteDoh by remember(settings.remoteDoh) { mutableStateOf(settings.remoteDoh) }
    var binPath by remember(settings.singBoxPath) { mutableStateOf(settings.singBoxPath.orEmpty()) }

    fun applySettings(edit: (DesktopSettings) -> DesktopSettings) {
        val result = graph.controller.saveAndReload { graph.settingsStore.update(edit) }
        scope.launch {
            if (!result.await()) toast.error("设置保存失败")
        }
    }

    DesktopModalFrame(title = "设置", width = 540.dp, onDismiss = onDismiss) {
        // Appearance
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("外观", style = WispDesktopType.bodyMedium, color = c.ink)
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
            )
        }

        // Tray Style (面板 / 菜单)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("托盘样式", style = WispDesktopType.bodyMedium, color = c.ink)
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

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(c.surface)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SettingSwitchRow("局域网共享", settings.allowLan) { on ->
                applySettings { it.copy(allowLan = on) }
            }
            SettingSwitchRow("Fake-IP 解析", settings.fakeIp) { on ->
                applySettings { it.copy(fakeIp = on) }
            }
            SettingSwitchRow("关闭窗口时最小化到托盘", settings.minimizeToTray) { on ->
                scope.launch {
                    if (!graph.settingsStore.update { it.copy(minimizeToTray = on) }) {
                        toast.error("保存托盘设置失败")
                    }
                }
            }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("TUN 协议栈", style = WispDesktopType.bodyMedium, color = c.ink)
            SlidingSegmentedControl(
                items = EffectiveSettings.TUN_STACKS.map { it to it.uppercase() },
                selected = settings.tunStack,
                onSelect = { st ->
                    applySettings { it.copy(tunStack = st) }
                },
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("端口与 DNS", style = WispDesktopType.eyebrow, color = c.mid)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DesktopTextField(portText, { portText = it.filter(Char::isDigit).take(5) }, "端口（7890）", modifier = Modifier.width(120.dp))
                DesktopTextField(directDns, { directDns = it }, "直连 DNS（223.5.5.5）", modifier = Modifier.weight(1f))
            }
            DesktopTextField(remoteDoh, { remoteDoh = it }, "远程 DoH（https://1.1.1.1/dns-query）", modifier = Modifier.fillMaxWidth())
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("sing-box 内核路径", style = WispDesktopType.eyebrow, color = c.mid)
                Text(
                    if (runtime.singBoxFound) "已就绪 (${runtime.singBoxVersion})" else "未检测到 sing-box.exe",
                    style = WispDesktopType.small,
                    color = if (runtime.singBoxFound) c.success else c.amber,
                )
            }
            DesktopTextField(binPath, { binPath = it }, "留空自动查找内置内核", modifier = Modifier.fillMaxWidth())
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            DesktopButton("保存并应用", primary = true) {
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
                val result = graph.controller.saveAndReload {
                    val saved = graph.settingsStore.update {
                        it.copy(mixedPort = port, directDns = dns, remoteDoh = doh, singBoxPath = path)
                    }
                    if (saved) graph.controller.refreshBinaryStatus()
                    saved
                }
                scope.launch {
                    if (result.await()) {
                        toast.success("设置已保存")
                        onDismiss()
                    } else {
                        toast.error("设置保存失败")
                    }
                }
            }
        }
    }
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
