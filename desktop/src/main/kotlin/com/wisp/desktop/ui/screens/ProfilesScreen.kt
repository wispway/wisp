package com.wisp.desktop.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.TlsConfig
import com.wisp.core.parse.NodeRenameRule
import com.wisp.core.parse.ShareLinkEncoder
import com.wisp.desktop.data.DesktopProfileMeta
import com.wisp.desktop.data.DesktopProfileOverride
import com.wisp.desktop.data.DesktopProfileState
import com.wisp.desktop.runtime.DesktopAppGraph
import com.wisp.desktop.ui.components.DesktopButton
import com.wisp.desktop.ui.components.DesktopTextField
import com.wisp.desktop.ui.components.LocalDesktopToast
import com.wisp.desktop.ui.components.SlidingSegmentedControl
import com.wisp.desktop.ui.components.SoftSurface
import com.wisp.desktop.ui.components.TextActionLink
import com.wisp.desktop.ui.components.WispDesktopSwitch
import com.wisp.desktop.ui.dialogs.ImportDraft
import com.wisp.desktop.ui.dialogs.classifyClipboardImport
import com.wisp.desktop.ui.dialogs.importBatch
import com.wisp.desktop.ui.dialogs.parseBatchSubscriptions
import com.wisp.desktop.ui.theme.DesktopFormat
import com.wisp.desktop.ui.theme.LocalDesktopColors
import com.wisp.desktop.ui.theme.WispDesktopType
import kotlinx.coroutines.launch
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val profileTimeFmt = DateTimeFormatter.ofPattern("MM/dd HH:mm").withZone(ZoneId.systemDefault())

internal fun isSupportedProfileDropFile(file: File): Boolean {
    if (!file.isFile || file.length() !in 1..(10L * 1024L * 1024L)) return false
    val ext = file.extension.lowercase()
    return ext in setOf("yaml", "yml", "json", "txt", "conf")
}

internal fun buildSingleNodeShareLink(
    protocol: String,
    name: String,
    server: String,
    port: Int,
    credential: String,
    sni: String = "",
    method: String = "aes-256-gcm",
    uuid: String = "",
): String? {
    val cleanServer = server.trim()
    val cleanCred = credential.trim()
    val cleanName = name.trim().ifBlank { "$cleanServer:$port" }
    val cleanSni = sni.trim().takeIf { it.isNotEmpty() }
    if (cleanServer.isEmpty() || port !in 1..65535) return null
    val node = when (protocol.lowercase()) {
        NodeTypes.VLESS -> {
            if (cleanCred.isEmpty()) return null
            Node(
                id = "manual_vless",
                name = cleanName,
                type = NodeTypes.VLESS,
                server = cleanServer,
                port = port,
                params = NodeParams(uuid = cleanCred),
                tls = TlsConfig(enabled = true, sni = cleanSni ?: cleanServer),
            )
        }
        NodeTypes.TROJAN -> {
            if (cleanCred.isEmpty()) return null
            Node(
                id = "manual_trojan",
                name = cleanName,
                type = NodeTypes.TROJAN,
                server = cleanServer,
                port = port,
                params = NodeParams(password = cleanCred),
                tls = TlsConfig(enabled = true, sni = cleanSni ?: cleanServer),
            )
        }
        NodeTypes.SHADOWSOCKS -> {
            if (cleanCred.isEmpty() || method.isBlank()) return null
            Node(
                id = "manual_ss",
                name = cleanName,
                type = NodeTypes.SHADOWSOCKS,
                server = cleanServer,
                port = port,
                params = NodeParams(method = method.trim(), password = cleanCred),
            )
        }
        NodeTypes.HYSTERIA2 -> {
            if (cleanCred.isEmpty()) return null
            Node(
                id = "manual_hy2",
                name = cleanName,
                type = NodeTypes.HYSTERIA2,
                server = cleanServer,
                port = port,
                params = NodeParams(password = cleanCred),
                tls = TlsConfig(enabled = true, sni = cleanSni ?: cleanServer),
            )
        }
        NodeTypes.TUIC -> {
            if (uuid.trim().isEmpty() || cleanCred.isEmpty()) return null
            Node(
                id = "manual_tuic",
                name = cleanName,
                type = NodeTypes.TUIC,
                server = cleanServer,
                port = port,
                params = NodeParams(uuid = uuid.trim(), password = cleanCred, congestionControl = "bbr"),
                tls = TlsConfig(enabled = true, sni = cleanSni ?: cleanServer),
            )
        }
        else -> return null
    }
    return ShareLinkEncoder.encode(node)
}

@Composable
fun ProfilesScreen(
    graph: DesktopAppGraph,
    profileState: DesktopProfileState,
) {
    val c = LocalDesktopColors.current
    val s = com.wisp.desktop.ui.theme.LocalDesktopStrings.current
    val toast = LocalDesktopToast.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val operations = graph.profileOperations
    val progress by operations.progress.collectAsState()

    var draft by remember { mutableStateOf(ImportDraft()) }
    var editingOverrideId by remember { mutableStateOf<String?>(null) }
    var ovFilterInfo by remember { mutableStateOf(false) }
    var ovKeywords by remember { mutableStateOf("") }
    var ovRegex by remember { mutableStateOf("") }
    var ovRenames by remember { mutableStateOf("") }
    var ovExtraRules by remember { mutableStateOf("") }

    // Manual single-node builder state (tab == 3)
    var nodeProto by remember { mutableStateOf(NodeTypes.VLESS) }
    var nodeName by remember { mutableStateOf("") }
    var nodeServer by remember { mutableStateOf("") }
    var nodePort by remember { mutableStateOf("443") }
    var nodeCred by remember { mutableStateOf("") }
    var nodeUuid by remember { mutableStateOf("") }
    var nodeSni by remember { mutableStateOf("") }
    var nodeMethod by remember { mutableStateOf("aes-256-gcm") }

    val batchEntries = remember(draft.batch) { parseBatchSubscriptions(draft.batch) }
    val editingProfile = remember(editingOverrideId, profileState.profiles) {
        profileState.profiles.firstOrNull { it.id == editingOverrideId }
    }

    fun editProfile(success: String, failure: String, edit: suspend () -> Boolean) {
        val pending = graph.submitProfileEdit(edit) ?: return
        scope.launch {
            if (pending.await()) toast.info(success) else toast.error(failure)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 24.dp, end = 24.dp, top = 2.dp, bottom = 22.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Top Action Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = s.tr(
                    "共 ${profileState.profiles.size} 个配置，支持拖放 .yaml / .json / .txt 文件导入",
                    "${profileState.profiles.size} profiles · Drop .yaml, .json, or .txt files to import",
                ),
                style = WispDesktopType.caption,
                color = c.mid,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            DesktopButton(
                text = "从剪贴板识别",
                enabled = progress == null,
                leading = { Icon(Icons.Outlined.ContentPaste, contentDescription = null, tint = c.mid, modifier = Modifier.size(14.dp)) },
                onClick = {
                    val clip = runCatching { clipboard.getText()?.text }.getOrNull()
                    val match = classifyClipboardImport(clip)
                    if (match == null) {
                        toast.warning("剪贴板中未识别到有效订阅或节点")
                    } else {
                        editingOverrideId = null
                        draft = when (match.tab) {
                            0 -> draft.copy(tab = 0, url = match.content)
                            1 -> draft.copy(tab = 1, batch = match.content)
                            else -> draft.copy(tab = 2, raw = match.content)
                        }
                        toast.info(match.label)
                    }
                },
            )

            val hasRemoteSubs = profileState.profiles.any { !it.sourceUrl.isNullOrBlank() }
            DesktopButton(
                text = progress ?: "更新全部",
                accentSoft = true,
                enabled = progress == null && hasRemoteSubs,
                leading = { Icon(Icons.Outlined.Refresh, contentDescription = null, tint = c.accent, modifier = Modifier.size(14.dp)) },
                onClick = {
                    val pending = operations.submit { report ->
                        val remotes = graph.profileStore.current().profiles.filter { !it.sourceUrl.isNullOrBlank() }
                        var ok = 0
                        var fail = 0
                        remotes.forEachIndexed { idx, meta ->
                            report("更新中 ${idx + 1}/${remotes.size}…")
                            val r = graph.profileStore.importFromUrl(meta.sourceUrl!!, meta.name, existingId = meta.id, activate = false)
                            if (r.isSuccess) ok++ else fail++
                        }
                        if (ok > 0) graph.controller.reloadIfRunning()
                        ok to fail
                    } ?: return@DesktopButton
                    scope.launch {
                        val (ok, fail) = pending.await()
                        when {
                            ok > 0 && fail == 0 -> toast.success("已更新全部 $ok 个订阅")
                            ok > 0 -> toast.warning("已更新 $ok 个订阅，另有 $fail 个失败")
                            else -> toast.error("更新订阅失败")
                        }
                    }
                },
            )
        }

        // Split Workspace: Left Profile Cards Grid + Right Import / Override Inspector
        Row(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (profileState.profiles.isEmpty()) {
                SoftSurface(modifier = Modifier.weight(1f).fillMaxHeight(), padding = PaddingValues(24.dp)) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("尚未导入任何配置", style = WispDesktopType.heading, color = c.ink)
                            Text("可在右侧粘贴订阅链接、批量导入、新建单节点，或直接拖放配置文件到窗口", style = WispDesktopType.caption, color = c.mid)
                        }
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 270.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(bottom = 8.dp),
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                ) {
                    items(profileState.profiles, key = { it.id }) { p ->
                        ProfileCardFull(
                            meta = p,
                            active = p.id == profileState.activeProfileId,
                            editingOverride = p.id == editingOverrideId,
                            busy = progress != null,
                            onSelect = {
                                if (p.id != profileState.activeProfileId) {
                                    editProfile("已切换至「${p.name}」", "切换配置失败") {
                                        graph.profileStore.selectProfile(p.id)
                                    }
                                }
                            },
                            onRefresh = p.sourceUrl?.takeIf { it.isNotBlank() }?.let { src ->
                                {
                                    val refresh = operations.submit {
                                        graph.profileStore.importFromUrl(src, p.name, existingId = p.id)
                                            .onSuccess { graph.controller.reloadIfRunning() }
                                    }
                                    if (refresh != null) {
                                        scope.launch {
                                            refresh.await().onSuccess {
                                                val warnNote = it.meta.importWarnings.size.takeIf { n -> n > 0 }
                                                    ?.let { n -> " · $n 项兼容转换" }.orEmpty()
                                                toast.success("已更新「${it.meta.name}」（${it.meta.nodeCount} 节点$warnNote）")
                                            }.onFailure { err ->
                                                toast.error(err.message?.takeIf { it.isNotBlank() } ?: "更新订阅失败")
                                            }
                                        }
                                    }
                                }
                            },
                            onToggleOverride = {
                                if (editingOverrideId == p.id) {
                                    editingOverrideId = null
                                } else {
                                    editingOverrideId = p.id
                                    ovFilterInfo = p.override.filterInfoNodes
                                    ovKeywords = p.override.excludeKeywords.joinToString(", ")
                                    ovRegex = p.override.excludeRegex
                                    ovRenames = NodeRenameRule.formatLines(p.override.renameRules)
                                    ovExtraRules = p.override.extraRulesText
                                }
                            },
                            onDelete = {
                                if (editingOverrideId == p.id) editingOverrideId = null
                                editProfile("已删除「${p.name}」", "删除配置失败") {
                                    graph.profileStore.deleteProfile(p.id)
                                }
                            },
                        )
                    }
                }
            }

            // Right Side Pane: Override Editor OR Full Import / Single-Node Builder
            SoftSurface(
                modifier = Modifier.width(356.dp).fillMaxHeight(),
                padding = PaddingValues(20.dp),
            ) {
                Column(
                    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(13.dp),
                ) {
                    if (editingProfile != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("订阅局部覆写", style = WispDesktopType.eyebrow, color = c.mid)
                                Text(editingProfile.name, style = WispDesktopType.bodyStrong, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            TextActionLink("返回导入", color = c.mid) { editingOverrideId = null }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("过滤套餐流量 / 到期提示节点", style = WispDesktopType.bodyMedium, color = c.ink)
                            WispDesktopSwitch(checked = ovFilterInfo, onCheckedChange = { ovFilterInfo = it })
                        }

                        DesktopTextField(
                            value = ovKeywords,
                            onValueChange = { ovKeywords = it },
                            placeholder = "排除关键词（逗号分隔，如 官网, 倍率0.1）",
                            modifier = Modifier.fillMaxWidth(),
                        )
                        DesktopTextField(
                            value = ovRegex,
                            onValueChange = { ovRegex = it },
                            placeholder = "排除正则（选填，如 (?i)expire|traffic）",
                            modifier = Modifier.fillMaxWidth(),
                        )
                        DesktopTextField(
                            value = ovRenames,
                            onValueChange = { ovRenames = it },
                            placeholder = "批量重命名（每行：原文本 => 替换文本，支持 re: 前缀）",
                            singleLine = false,
                            modifier = Modifier.fillMaxWidth().height(92.dp),
                        )
                        Text("规则覆写仅在规则模式的原配置方案下生效", style = WispDesktopType.caption, color = c.mid)
                        DesktopTextField(
                            value = ovExtraRules,
                            onValueChange = { ovExtraRules = it },
                            placeholder = "追加规则覆写（每行：DOMAIN-SUFFIX,corp.local,DIRECT）",
                            singleLine = false,
                            modifier = Modifier.fillMaxWidth().height(92.dp),
                        )

                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        ) {
                            DesktopButton("取消") { editingOverrideId = null }
                            DesktopButton("保存覆写", primary = true, enabled = progress == null) {
                                val regexTrim = ovRegex.trim()
                                if (regexTrim.isNotEmpty() && runCatching { Regex(regexTrim) }.isFailure) {
                                    toast.warning("排除正则表达式无效")
                                    return@DesktopButton
                                }
                                val (_, invalidRules) = com.wisp.desktop.data.parseExtraOverrideRules(ovExtraRules, "PROXY")
                                if (invalidRules.isNotEmpty()) {
                                    toast.warning("规则覆写格式无效：${invalidRules.first()}")
                                    return@DesktopButton
                                }
                                val nextOverride = DesktopProfileOverride(
                                    filterInfoNodes = ovFilterInfo,
                                    excludeKeywords = ovKeywords.split(',', '，').map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
                                    excludeRegex = regexTrim,
                                    renameRules = NodeRenameRule.parseLines(ovRenames),
                                    extraRulesText = ovExtraRules.trim(),
                                )
                                val pending = operations.submit {
                                    graph.profileStore.updateProfileOverride(editingProfile.id, nextOverride)
                                        .onSuccess { graph.controller.reloadIfRunning() }
                                } ?: return@DesktopButton
                                scope.launch {
                                    pending.await().onSuccess {
                                        editingOverrideId = null
                                        toast.success("已应用覆写（剩余 ${it.meta.nodeCount} 节点）")
                                    }.onFailure { err ->
                                        toast.error(err.message ?: "应用覆写失败")
                                    }
                                }
                            }
                        }
                    } else {
                        Text(s.tr("导入与新建配置", "Import & Create Profile"), style = WispDesktopType.eyebrow, color = c.mid)

                        SlidingSegmentedControl(
                            items = listOf(0 to s.tr("订阅", "URL"), 1 to s.tr("批量", "Batch"), 2 to s.tr("文本", "Text"), 3 to s.tr("单节点", "Node")),
                            selected = draft.tab,
                            onSelect = { draft = draft.copy(tab = it) },
                            fillWidth = true,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        when (draft.tab) {
                            0 -> {
                                DesktopTextField(
                                    value = draft.name,
                                    onValueChange = { draft = draft.copy(name = it) },
                                    placeholder = "配置名称（留空自动识别）",
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                DesktopTextField(
                                    value = draft.url,
                                    onValueChange = { draft = draft.copy(url = it) },
                                    placeholder = "https://...",
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            1 -> {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("每行一条，支持「名称 | https://...」", style = WispDesktopType.small, color = c.quiet)
                                    if (batchEntries.isNotEmpty()) {
                                        Text("${batchEntries.size} 条", style = WispDesktopType.small, color = c.accent)
                                    }
                                }
                                DesktopTextField(
                                    value = draft.batch,
                                    onValueChange = { draft = draft.copy(batch = it) },
                                    placeholder = "主线路 | https://example.com/sub1\nhttps://example.com/sub2",
                                    singleLine = false,
                                    modifier = Modifier.fillMaxWidth().height(160.dp),
                                )
                            }
                            2 -> {
                                DesktopTextField(
                                    value = draft.name,
                                    onValueChange = { draft = draft.copy(name = it) },
                                    placeholder = "配置名称（留空自动识别）",
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                DesktopTextField(
                                    value = draft.raw,
                                    onValueChange = { draft = draft.copy(raw = it) },
                                    placeholder = "粘贴 Clash YAML、sing-box JSON 或节点链接",
                                    singleLine = false,
                                    modifier = Modifier.fillMaxWidth().height(160.dp),
                                )
                            }
                            else -> {
                                SlidingSegmentedControl(
                                    items = listOf(
                                        NodeTypes.VLESS to "VLESS",
                                        NodeTypes.TROJAN to "Trojan",
                                        NodeTypes.SHADOWSOCKS to "SS",
                                        NodeTypes.HYSTERIA2 to "Hy2",
                                        NodeTypes.TUIC to "TUIC",
                                    ),
                                    selected = nodeProto,
                                    onSelect = { nodeProto = it },
                                    fillWidth = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                DesktopTextField(nodeName, { nodeName = it }, "节点名称（选填）", modifier = Modifier.fillMaxWidth())
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    DesktopTextField(nodeServer, { nodeServer = it }, "服务器地址", modifier = Modifier.weight(1f))
                                    DesktopTextField(nodePort, { nodePort = it.filter(Char::isDigit).take(5) }, "端口", modifier = Modifier.width(86.dp))
                                }
                                if (nodeProto == NodeTypes.SHADOWSOCKS) {
                                    DesktopTextField(
                                        value = nodeMethod,
                                        onValueChange = { nodeMethod = it },
                                        placeholder = "加密方式（如 aes-256-gcm / 2022-blake3-aes-128-gcm）",
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        listOf(
                                            "aes-256-gcm",
                                            "chacha20-ietf-poly1305",
                                            "2022-blake3-aes-128-gcm",
                                            "2022-blake3-aes-256-gcm",
                                        ).forEach { preset ->
                                            val active = nodeMethod.equals(preset, ignoreCase = true)
                                            val chipShape = RoundedCornerShape(7.dp)
                                            Text(
                                                text = preset,
                                                style = WispDesktopType.small,
                                                color = if (active) c.accent else c.mid,
                                                modifier = Modifier
                                                    .clip(chipShape)
                                                    .background(if (active) c.accentSoft else c.surfaceSubtle)
                                                    .border(0.75.dp, if (active) c.accent.copy(alpha = 0.45f) else c.surfaceBorder, chipShape)
                                                    .pointerHoverIcon(PointerIcon.Hand)
                                                    .clickable { nodeMethod = preset }
                                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                            )
                                        }
                                    }
                                }
                                if (nodeProto == NodeTypes.TUIC) {
                                    DesktopTextField(nodeUuid, { nodeUuid = it }, "UUID", modifier = Modifier.fillMaxWidth())
                                }
                                DesktopTextField(
                                    value = nodeCred,
                                    onValueChange = { nodeCred = it },
                                    placeholder = if (nodeProto == NodeTypes.VLESS) "UUID" else "密码",
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                if (nodeProto != NodeTypes.SHADOWSOCKS) {
                                    DesktopTextField(nodeSni, { nodeSni = it }, "TLS SNI（留空同服务器地址）", modifier = Modifier.fillMaxWidth())
                                }
                            }
                        }

                        val canSubmit = progress == null && when (draft.tab) {
                            0 -> draft.url.isNotBlank()
                            1 -> batchEntries.isNotEmpty()
                            2 -> draft.raw.isNotBlank()
                            else -> nodeServer.trim().isNotEmpty() &&
                                (nodePort.toIntOrNull() ?: 0) in 1..65535 &&
                                nodeCred.trim().isNotEmpty() &&
                                (nodeProto != NodeTypes.TUIC || nodeUuid.trim().isNotEmpty())
                        }
                        DesktopButton(
                            text = progress ?: when {
                                draft.tab == 1 && batchEntries.size > 1 -> "批量导入（${batchEntries.size}）"
                                draft.tab == 3 -> "创建单节点配置"
                                else -> "导入配置"
                            },
                            primary = true,
                            enabled = canSubmit,
                            leading = { Icon(Icons.Outlined.Add, contentDescription = null, tint = Color.White, modifier = Modifier.size(15.dp)) },
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                val submitted = draft
                                when (submitted.tab) {
                                    1 -> {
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
                                                result.count > 0 && !result.activated -> toast.warning("已导入 ${result.count} 个配置，切换时未生效")
                                                result.failed.isNotEmpty() -> toast.warning("已导入 ${result.count} 个，另有 ${result.failed.size} 条未能导入")
                                                else -> toast.success("已导入 ${result.count} 个配置")
                                            }
                                        }
                                    }
                                    3 -> {
                                        val portNum = nodePort.toIntOrNull() ?: 0
                                        val link = buildSingleNodeShareLink(
                                            protocol = nodeProto,
                                            name = nodeName,
                                            server = nodeServer,
                                            port = portNum,
                                            credential = nodeCred,
                                            sni = nodeSni,
                                            method = nodeMethod,
                                            uuid = nodeUuid,
                                        )
                                        if (link == null) {
                                            toast.warning("请检查节点参数是否完整")
                                            return@DesktopButton
                                        }
                                        val title = nodeName.trim().ifBlank { nodeServer.trim() }
                                        val pending = operations.submit {
                                            graph.profileStore.importFromText(link, title)
                                                .onSuccess { graph.controller.reloadIfRunning() }
                                        } ?: return@DesktopButton
                                        scope.launch {
                                            pending.await().onSuccess {
                                                nodeName = ""
                                                nodeServer = ""
                                                nodeCred = ""
                                                nodeUuid = ""
                                                nodeSni = ""
                                                toast.success("已创建节点配置「${it.meta.name}」")
                                            }.onFailure { err ->
                                                toast.error(err.message ?: "创建节点失败")
                                            }
                                        }
                                    }
                                    else -> {
                                        val pending = operations.submit {
                                            val res = if (submitted.tab == 0) {
                                                graph.profileStore.importFromUrl(submitted.url, submitted.name.ifBlank { null })
                                            } else {
                                                graph.profileStore.importFromText(submitted.raw, submitted.name.ifBlank { "手动导入" })
                                            }
                                            res.onSuccess { graph.controller.reloadIfRunning() }
                                        } ?: return@DesktopButton
                                        scope.launch {
                                            pending.await().onSuccess {
                                                draft = draft.afterImport(submitted)
                                                val warnNote = it.meta.importWarnings.size.takeIf { n -> n > 0 }
                                                    ?.let { n -> " · $n 项兼容转换" }.orEmpty()
                                                toast.success("已导入「${it.meta.name}」（${it.meta.nodeCount} 节点$warnNote）")
                                            }.onFailure { err ->
                                                toast.error(err.message?.takeIf { it.isNotBlank() } ?: "无法导入该配置，请检查链接或内容")
                                            }
                                        }
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileCardFull(
    meta: DesktopProfileMeta,
    active: Boolean,
    editingOverride: Boolean,
    busy: Boolean,
    onSelect: () -> Unit,
    onRefresh: (() -> Unit)?,
    onToggleOverride: () -> Unit,
    onDelete: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val hover = remember(meta.id) { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    val shape = RoundedCornerShape(14.dp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (active) c.rowActive else if (hovered) c.surfaceHover else c.surface)
            .border(
                width = if (active) 1.4.dp else 1.dp,
                color = if (active) c.accent.copy(alpha = 0.55f) else if (editingOverride) c.accent.copy(alpha = 0.35f) else c.surfaceBorder,
                shape = shape,
            )
            .hoverable(hover)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = hover, indication = null, onClick = onSelect)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                modifier = Modifier.weight(1f),
            ) {
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (active) c.accent else c.quiet.copy(alpha = 0.45f)),
                )
                Text(
                    text = meta.name,
                    style = WispDesktopType.bodyStrong,
                    color = if (active) c.accent else c.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (active) {
                Text("当前", style = WispDesktopType.small.copy(fontWeight = FontWeight.SemiBold), color = c.accent)
            }
        }

        val updatedText = if (meta.updatedAtMs > 0L) profileTimeFmt.format(Instant.ofEpochMilli(meta.updatedAtMs)) else "本地导入"
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("${meta.nodeCount} 个节点", style = WispDesktopType.caption, color = c.mid)
            Text(updatedText, style = WispDesktopType.small, color = c.quiet)
        }

        val quota = meta.quota
        if (quota != null && quota.hasQuota) {
            val frac = quota.usedRatio
            val used = quota.usedBytes ?: 0L
            val tot = quota.total ?: 0L
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                LinearProgressIndicator(
                    progress = { frac },
                    modifier = Modifier.fillMaxWidth().height(3.5.dp).clip(CircleShape),
                    color = if (frac > 0.88f) c.amber else c.accent,
                    trackColor = c.track,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        "${DesktopFormat.bytes(used)} / ${DesktopFormat.bytes(tot)}",
                        style = WispDesktopType.small,
                        color = c.mid,
                    )
                    quota.remainingDays()?.let { days ->
                        Text(
                            if (days <= 0L) "已到期" else "剩余 $days 天",
                            style = WispDesktopType.small,
                            color = if (days <= 5L) c.amber else c.quiet,
                        )
                    }
                }
            }
        }

        val s = com.wisp.desktop.ui.theme.LocalDesktopStrings.current
        var showWarnings by remember(meta.id, meta.configVersion) { mutableStateOf(false) }
        if (meta.importWarnings.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TextActionLink(
                    text = if (showWarnings) {
                        s.tr("收起转换说明 (${meta.importWarnings.size})", "Hide notes (${meta.importWarnings.size})")
                    } else {
                        s.tr("${meta.importWarnings.size} 项兼容转换说明 ›", "${meta.importWarnings.size} import notes ›")
                    },
                    color = c.amber,
                ) { showWarnings = !showWarnings }
                if (showWarnings) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(c.amber.copy(alpha = 0.08f))
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        meta.importWarnings.take(5).forEach { w ->
                            Text("• $w", style = WispDesktopType.small, color = c.mid, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }

        Box(Modifier.fillMaxWidth().height(0.75.dp).background(c.surfaceBorder))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (onRefresh != null) {
                    TextActionLink(s.tr("更新", "Refresh"), color = if (busy) c.quiet else c.accent) { if (!busy) onRefresh() }
                }
                TextActionLink(
                    if (meta.override.isActive) s.tr("覆写*", "Override*") else s.tr("覆写", "Override"),
                    color = if (editingOverride) c.accent else c.mid,
                ) {
                    onToggleOverride()
                }
            }
            TextActionLink(s.tr("删除", "Delete"), color = if (busy) c.quiet else c.red) { if (!busy) onDelete() }
        }
    }
}
