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
import com.wisp.desktop.runtime.DesktopAppGraph
import com.wisp.desktop.ui.components.DesktopButton
import com.wisp.desktop.ui.components.DesktopTextField
import com.wisp.desktop.ui.components.SlidingSegmentedControl
import com.wisp.desktop.ui.components.TextActionLink
import com.wisp.desktop.ui.components.WispDesktopSwitch
import com.wisp.desktop.ui.theme.LocalDesktopColors
import com.wisp.desktop.ui.theme.WispDesktopType
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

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
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) } // 0=订阅链接, 1=粘贴内容
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var rawText by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }

    DesktopModalFrame(title = "配置管理", width = 540.dp, onDismiss = onDismiss) {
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
                                        if (!result.await()) {
                                            isError = true
                                            statusMsg = "切换配置失败"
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
                                statusMsg = null
                                val refresh = graph.scope.async {
                                    graph.profileStore.importFromUrl(p.sourceUrl, p.name, existingId = p.id)
                                        .onSuccess { graph.controller.reloadIfRunning() }
                                }
                                scope.launch {
                                    val r = refresh.await()
                                    busy = false
                                    r.onSuccess {
                                        isError = false
                                        statusMsg = "已更新「${it.meta.name}」（${it.meta.nodeCount} 节点）"
                                    }.onFailure {
                                        isError = true
                                        statusMsg = it.message ?: "更新失败"
                                    }
                                }
                            }
                        }
                        TextActionLink("删除", color = c.red) {
                            val result = graph.controller.saveAndReload { graph.profileStore.deleteProfile(p.id) }
                            scope.launch {
                                if (!result.await()) {
                                    isError = true
                                    statusMsg = "删除配置失败"
                                }
                            }
                        }
                    }
                }
            }
        }

        SlidingSegmentedControl(
            items = listOf(0 to "订阅链接", 1 to "粘贴节点 / YAML"),
            selected = tab,
            onSelect = { tab = it },
            fillWidth = true,
            modifier = Modifier.fillMaxWidth(),
        )

        DesktopTextField(value = name, onValueChange = { name = it }, placeholder = "配置名称（留空自动识别）", modifier = Modifier.fillMaxWidth())
        if (tab == 0) {
            DesktopTextField(value = url, onValueChange = { url = it; statusMsg = null }, placeholder = "https://...", modifier = Modifier.fillMaxWidth())
        } else {
            DesktopTextField(
                value = rawText,
                onValueChange = { rawText = it; statusMsg = null },
                placeholder = "粘贴 Clash YAML、sing-box JSON 或 vless:// / trojan:// / ss:// 链接",
                singleLine = false,
                modifier = Modifier.fillMaxWidth().height(120.dp),
            )
        }

        statusMsg?.let { msg ->
            Text(msg, style = WispDesktopType.caption, color = if (isError) c.red else c.success)
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            DesktopButton(
                text = if (busy) "导入中…" else "导入配置",
                primary = true,
                enabled = !busy && (if (tab == 0) url.isNotBlank() else rawText.isNotBlank()),
                onClick = {
                    busy = true
                    statusMsg = null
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
                            isError = false
                            statusMsg = "导入成功：${it.meta.name}（${it.meta.nodeCount} 节点）"
                        }.onFailure {
                            isError = true
                            statusMsg = it.message ?: "导入失败"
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
    val scope = rememberCoroutineScope()
    val session = accountState.session

    var isRegister by remember { mutableStateOf(false) }
    var emailOrUser by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var inviteCode by remember { mutableStateOf("") }
    var nickname by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }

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

    DesktopModalFrame(title = if (session == null) "账号登录" else "账号", width = 460.dp, onDismiss = onDismiss) {
        val endpoint = graph.cloudService.effectiveBaseUrl(accountState)
        if (endpoint != null) {
            Text(endpoint, style = WispDesktopType.caption, color = c.mid)
        } else {
            Text(if (session == null) "云服务暂未开放" else "无法确认会话服务器，请退出后重新登录", style = WispDesktopType.caption, color = c.amber)
        }
        if (session == null) {
            SlidingSegmentedControl(
                items = listOf(false to "登录", true to "注册"),
                selected = isRegister,
                onSelect = { isRegister = it; message = null },
                fillWidth = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DesktopTextField(
                    value = emailOrUser,
                    onValueChange = { emailOrUser = it; message = null },
                    placeholder = if (isRegister) "邮箱地址" else "邮箱或用户名",
                    modifier = Modifier.fillMaxWidth(),
                )
                DesktopTextField(
                    value = password,
                    onValueChange = { password = it; message = null },
                    placeholder = if (isRegister) "设置密码（8 至 128 字节）" else "密码",
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (isRegister) {
                    DesktopTextField(
                        value = inviteCode,
                        onValueChange = { inviteCode = it.uppercase(); message = null },
                        placeholder = "邀请码",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    DesktopTextField(
                        value = nickname,
                        onValueChange = { nickname = it; message = null },
                        placeholder = "昵称（选填）",
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            message?.let { msg ->
                Text(msg, style = WispDesktopType.caption, color = if (isError) c.red else c.success)
            }

            DesktopButton(
                text = if (busy) "请稍候…" else if (isRegister) "创建账号" else "登录",
                primary = true,
                enabled = endpoint != null && !busy && emailOrUser.isNotBlank() && password.isNotEmpty() &&
                    (!isRegister || DesktopCloudService.validNewPassword(password)),
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    busy = true
                    message = null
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
                                isError = false
                                message = null
                            }
                            is DesktopCloudResult.Error -> {
                                isError = true
                                message = res.message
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
                                is DesktopCloudResult.Success -> {
                                    isError = false
                                    message = "同步完成（版本 v${r.data.revision}）"
                                }
                                is DesktopCloudResult.Error -> {
                                    isError = true
                                    message = r.message
                                }
                            }
                        }
                    },
                )
            }

            message?.let { msg ->
                Text(msg, style = WispDesktopType.caption, color = if (isError) c.red else c.success)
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
                                val r = graph.cloudService.listSnapshots()
                                if (r is DesktopCloudResult.Success) snapshots = r.data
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
                                            is DesktopCloudResult.Success -> {
                                                isError = false
                                                message = "已恢复至 v${r.data.revision}"
                                            }
                                            is DesktopCloudResult.Error -> {
                                                isError = true
                                                message = r.message
                                            }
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
                                scope.launch { graph.cloudService.revokeDevice(dev.deviceId) }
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
                        if (!graph.cloudService.logout()) {
                            isError = true
                            message = "退出登录失败，请检查本地存储"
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
                                    isError = false
                                    message = "密码已更新，其余设备已下线"
                                }
                                is DesktopCloudResult.Error -> {
                                    isError = true
                                    message = r.message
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
fun SettingsDialog(
    graph: DesktopAppGraph,
    settings: DesktopSettings,
    runtime: DesktopRuntimeState,
    onDismiss: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val scope = rememberCoroutineScope()
    var portText by remember(settings.mixedPort) { mutableStateOf(settings.mixedPort.toString()) }
    var directDns by remember(settings.directDns) { mutableStateOf(settings.directDns) }
    var remoteDoh by remember(settings.remoteDoh) { mutableStateOf(settings.remoteDoh) }
    var binPath by remember(settings.singBoxPath) { mutableStateOf(settings.singBoxPath.orEmpty()) }
    var feedback by remember { mutableStateOf<String?>(null) }

    fun applySettings(edit: (DesktopSettings) -> DesktopSettings) {
        val result = graph.controller.saveAndReload { graph.settingsStore.update(edit) }
        scope.launch {
            if (!result.await()) feedback = "设置保存失败"
        }
    }

    DesktopModalFrame(title = "设置", width = 540.dp, onDismiss = onDismiss) {
        // Appearance
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("外观", style = WispDesktopType.bodyMedium, color = c.ink)
            SlidingSegmentedControl(
                items = listOf(null to "跟随系统", false to "浅色", true to "深色"),
                selected = settings.darkTheme,
                onSelect = { mode -> scope.launch { graph.settingsStore.update { it.copy(darkTheme = mode) } } },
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
                scope.launch { graph.settingsStore.update { it.copy(minimizeToTray = on) } }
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

        feedback?.let { Text(it, style = WispDesktopType.caption, color = c.accent) }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            DesktopButton("保存并应用", primary = true) {
                val port = portText.toIntOrNull()
                if (port == null || !LocalNetworkOptions.validPort(port)) {
                    feedback = "端口需在 1024–65535 且不与测速端口冲突"
                    return@DesktopButton
                }
                if ((directDns.isNotBlank() && !NetUtil.isValidDirectDns(directDns.trim())) ||
                    (remoteDoh.isNotBlank() && !NetUtil.isValidHttpsUrl(remoteDoh.trim()))
                ) {
                    feedback = "直连 DNS 或远程 DoH 地址无效"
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
                    feedback = if (result.await()) "设置已保存" else "设置保存失败"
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
