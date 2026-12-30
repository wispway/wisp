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

internal data class ClipboardImportMatch(
    val tab: Int,
    val content: String,
    val label: String,
)

private val shareLinkPrefixRegex = Regex(
    """(?i)\b(vless|vmess|trojan|ss|ssr|hy2|hysteria2|tuic|wireguard|anytls|socks5?)://""",
)

internal fun classifyClipboardImport(raw: String?): ClipboardImportMatch? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty() || ProfileParser.exceedsInputLimit(trimmed)) return null
    val nonCommentLines = trimmed.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .toList()
    if (nonCommentLines.isEmpty()) return null

    fun isHttpSubUrl(value: String): Boolean =
        ProfileParser.httpLinkKind(value) == ProfileParser.HttpLinkKind.SUBSCRIPTION &&
            (value.startsWith("https://", true) || DesktopHttp.isLoopbackUrl(value))

    // HTTPS proxy share links are node configuration, never subscription fetches.
    if (nonCommentLines.any { ProfileParser.httpLinkKind(it) == ProfileParser.HttpLinkKind.PROXY }) {
        return ClipboardImportMatch(tab = 2, content = trimmed, label = "已识别节点配置")
    }
    if (nonCommentLines.size == 1 && isHttpSubUrl(nonCommentLines[0])) {
        return ClipboardImportMatch(tab = 0, content = nonCommentLines[0], label = "已识别订阅链接")
    }
    if (nonCommentLines.size >= 2) {
        val batch = parseBatchSubscriptions(trimmed)
        if (batch.size == nonCommentLines.size && batch.all { isHttpSubUrl(it.url) }) {
            return ClipboardImportMatch(tab = 1, content = trimmed, label = "已识别 ${batch.size} 条批量订阅")
        }
    }
    if (shareLinkPrefixRegex.containsMatchIn(ProfileParser.shareLinkContent(trimmed)) ||
        trimmed.contains("proxies:", ignoreCase = true) ||
        trimmed.contains("\"outbounds\"", ignoreCase = true)
    ) {
        return ClipboardImportMatch(tab = 2, content = trimmed, label = "已识别节点配置")
    }
    return null
}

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
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var draft by remember { mutableStateOf(ImportDraft()) }
    val (tab, name, url, batchText, rawText) = draft
    var editingOverrideId by remember { mutableStateOf<String?>(null) }
    var ovFilterInfo by remember { mutableStateOf(false) }
    var ovKeywords by remember { mutableStateOf("") }
    var ovRegex by remember { mutableStateOf("") }
    var ovRenames by remember { mutableStateOf("") }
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
                        TextActionLink(if (p.override.isActive) "覆写*" else "覆写") {
                            if (editingOverrideId == p.id) {
                                editingOverrideId = null
                            } else {
                                editingOverrideId = p.id
                                ovFilterInfo = p.override.filterInfoNodes
                                ovKeywords = p.override.excludeKeywords.joinToString(", ")
                                ovRegex = p.override.excludeRegex
                                ovRenames = NodeRenameRule.formatLines(p.override.renameRules)
                            }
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
                            if (editingOverrideId == p.id) editingOverrideId = null
                            editProfile("已删除「${p.name}」", "删除配置失败") { graph.profileStore.deleteProfile(p.id) }
                        }
                    }
                    if (editingOverrideId == p.id) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(c.surfaceSubtle)
                                .border(0.8.dp, c.surfaceBorder, RoundedCornerShape(12.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(9.dp),
                        ) {
                            SettingSwitchRow("过滤套餐流量 / 到期提示节点", ovFilterInfo) { ovFilterInfo = it }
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
                                modifier = Modifier.fillMaxWidth().height(72.dp),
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
                                    val nextOverride = DesktopProfileOverride(
                                        filterInfoNodes = ovFilterInfo,
                                        excludeKeywords = ovKeywords.split(',', '，').map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
                                        excludeRegex = regexTrim,
                                        renameRules = NodeRenameRule.parseLines(ovRenames),
                                    )
                                    val pending = operations.submit {
                                        graph.profileStore.updateProfileOverride(p.id, nextOverride)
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

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DesktopButton(
                text = "从剪贴板识别",
                enabled = progress == null,
                onClick = {
                    val clip = runCatching { clipboard.getText()?.text }.getOrNull()
                    val match = classifyClipboardImport(clip)
                    if (match == null) {
                        toast.warning("剪贴板中未识别到有效订阅或节点")
                    } else {
                        draft = when (match.tab) {
                            0 -> draft.copy(tab = 0, url = match.content)
                            1 -> draft.copy(tab = 1, batch = match.content)
                            else -> draft.copy(tab = 2, raw = match.content)
                        }
                        toast.info(match.label)
                    }
                },
            )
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
                                result.count > 0 && !result.activated -> toast.warning("已导入 ${result.count} 个配置，切换时未生效")
                                result.failed.isNotEmpty() -> toast.warning("已导入 ${result.count} 个，另有 ${result.failed.size} 条未能导入")
                                else -> {
                                    toast.success("已导入 ${result.count} 个配置")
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
                                toast.success("已导入「${it.meta.name}」")
                                if (draft.canDismiss(submitted)) onDismiss()
                            }.onFailure {
                                toast.error("无法导入该配置，请检查链接或内容")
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
        title = if (session == null) (if (isRegister) s.createAccount else s.welcomeBack) else "账号",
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

internal class InstallerDownload(private val scope: CoroutineScope) {
    var progress by mutableStateOf<Float?>(null)
        private set

    fun start(fetch: suspend ((Float) -> Unit) -> Result<File>, complete: (Result<File>) -> Unit) {
        // Two clicks can arrive before the disabled button is recomposed.
        if (progress != null) return
        progress = -1f
        scope.launch {
            try {
                val result = fetch { progress = it }
                ensureActive()
                complete(result)
            } finally {
                progress = null
            }
        }
    }
}

// Keep the download across tab changes, not across a new release source or dialog exit.
@Composable
internal fun rememberInstallerDownload(update: DesktopUpdateInfo?, exiting: Boolean) = key(update, exiting) {
    val scope = rememberCoroutineScope()
    remember { InstallerDownload(scope) }
}

internal enum class SettingsSection(val title: String, val icon: ImageVector) {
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
    availableUpdate: DesktopUpdateInfo?,
    checkingUpdate: Boolean,
    onCheckUpdate: () -> Unit,
    onQuitForUpdate: () -> Unit = {},
    visibilityScope: AnimatedVisibilityScope? = null,
    onDismiss: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val s = LocalDesktopStrings.current
    val shape = RoundedCornerShape(18.dp)

    var section by remember { mutableStateOf(SettingsSection.APPEARANCE) }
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

    val download = rememberInstallerDownload(availableUpdate, exiting)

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
                    text = s.settingsTitle,
                    style = WispDesktopType.heading,
                    color = c.ink,
                    modifier = Modifier.padding(start = 8.dp, bottom = 12.dp),
                )
                SettingsSection.entries.forEach { item ->
                    val sel = item == section
                    val itemLabel = when (item) {
                        SettingsSection.APPEARANCE -> s.appearance
                        SettingsSection.GENERAL -> s.sectionGeneral
                        SettingsSection.NETWORK -> s.sectionNetwork
                        SettingsSection.ABOUT -> s.sectionAbout
                    }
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
                            text = itemLabel,
                            style = if (sel) WispDesktopType.bodyStrong else WispDesktopType.bodyMedium,
                            color = if (sel) c.ink else c.mid,
                            maxLines = 1,
                        )
                    }
                }
            }

            // Right elevated settings detail pane
            Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                val sectionTitle = when (section) {
                    SettingsSection.APPEARANCE -> s.appearance
                    SettingsSection.GENERAL -> s.sectionGeneral
                    SettingsSection.NETWORK -> s.sectionNetwork
                    SettingsSection.ABOUT -> s.sectionAbout
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 24.dp, end = 16.dp, top = 16.dp, bottom = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(sectionTitle, style = WispDesktopType.topbar, color = c.ink)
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

                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    SettingsDetailBody(
                        graph = graph,
                        settings = settings,
                        runtime = runtime,
                        section = section,
                        availableUpdate = availableUpdate,
                        checkingUpdate = checkingUpdate,
                        download = download,
                        onCheckUpdate = onCheckUpdate,
                        onQuitForUpdate = onQuitForUpdate,
                        fullWidth = false,
                    )
                }
            }
        }
    }
}

@Composable
internal fun SettingsDetailBody(
    graph: DesktopAppGraph,
    settings: DesktopSettings,
    runtime: DesktopRuntimeState,
    section: SettingsSection,
    availableUpdate: DesktopUpdateInfo?,
    checkingUpdate: Boolean,
    download: InstallerDownload,
    onCheckUpdate: () -> Unit,
    onQuitForUpdate: () -> Unit = {},
    fullWidth: Boolean = false,
) {
    val c = LocalDesktopColors.current
    val s = LocalDesktopStrings.current
    val toast = LocalDesktopToast.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    var accentExpanded by remember { mutableStateOf(false) }
    var shellKind by remember { mutableStateOf("powershell") }
    var backupMode by remember { mutableStateOf<String?>(null) }
    var backupPassphrase by remember { mutableStateOf("") }
    var backupBusy by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var bootBusy by remember { mutableStateOf(false) }
    var tunSvcBusy by remember { mutableStateOf(false) }
    var portText by remember(settings.mixedPort) { mutableStateOf(settings.mixedPort.toString()) }
    var directDns by remember(settings.directDns) { mutableStateOf(settings.directDns) }
    var remoteDoh by remember(settings.remoteDoh) { mutableStateOf(settings.remoteDoh) }
    var probeUrlText by remember(settings.probeUrl) { mutableStateOf(settings.probeUrl) }
    var bypassText by remember(settings.systemProxyBypass) { mutableStateOf(settings.systemProxyBypass) }
    var binPath by remember(settings.singBoxPath) { mutableStateOf(settings.singBoxPath.orEmpty()) }
    var newDnsDomain by remember { mutableStateOf("") }
    var newDnsServer by remember { mutableStateOf("") }
    var hkProxy by remember(settings.hotkeyToggleProxy) { mutableStateOf(settings.hotkeyToggleProxy) }
    var hkMode by remember(settings.hotkeyCycleMode) { mutableStateOf(settings.hotkeyCycleMode) }
    var hkWindow by remember(settings.hotkeyToggleWindow) { mutableStateOf(settings.hotkeyToggleWindow) }
    var detectedNet by remember { mutableStateOf(DesktopNetworkInfo()) }
    var newWifiSsid by remember { mutableStateOf("") }
    var newWifiMode by remember { mutableStateOf(ProxyMode.DIRECT) }
    var draftAllow by remember(settings.processProxyMode, settings.allowProcesses) { mutableStateOf(false) }
    val processMode = if (draftAllow) PerAppMode.ALLOW else settings.processProxyMode
    var newProcessName by remember(processMode) { mutableStateOf("") }
    val policyDataState by graph.policyDataUpdater.state.collectAsState()
    val policyState by graph.policyStore.state.collectAsState()
    LaunchedEffect(section) {
        if (section == SettingsSection.NETWORK) {
            detectedNet = DesktopNetworkSceneMonitor.detectCurrentNetwork()
            graph.controller.refreshTunServiceStatus()
        }
    }

    fun openExternalUrl(url: String) {
        runCatching {
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().browse(URI(url))
            } else {
                error("unsupported")
            }
        }.onFailure { toast.warning("未能打开系统浏览器") }
    }

    fun applySettings(edit: (DesktopSettings) -> DesktopSettings) {
        val result = graph.controller.saveAndReload { graph.settingsStore.update(edit) }
        scope.launch {
            if (!result.await()) toast.error("设置保存失败")
        }
    }

    AnimatedContent(
        targetState = section,
        transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(100)) },
        label = "settings_section",
        modifier = Modifier.fillMaxSize(),
    ) { current ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(
                    start = if (fullWidth) 4.dp else 24.dp,
                    end = if (fullWidth) 4.dp else 24.dp,
                    top = if (fullWidth) 2.dp else 6.dp,
                    bottom = 22.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (current) {
                            SettingsSection.APPEARANCE -> {
                                val swatches = remember {
                                    mapOf(
                                        DesktopSettings.ACCENT_BLUE to Color(0xFF0066FF),
                                        DesktopSettings.ACCENT_CYAN to Color(0xFF0891B2),
                                        DesktopSettings.ACCENT_SLATE to Color(0xFF334155),
                                        DesktopSettings.ACCENT_AMBER to Color(0xFFD97706),
                                    )
                                }
                                val currentAccentLabel = DesktopSettings.ACCENT_THEMES.firstOrNull { it.first == settings.accentTheme }?.second ?: "钴蓝"
                                val currentAccentDot = swatches[settings.accentTheme] ?: c.accent
                                val accentChevRot by animateFloatAsState(
                                    targetValue = if (accentExpanded) 180f else 0f,
                                    animationSpec = tween(180, easing = FastOutSlowInEasing),
                                )

                                SettingsGroupPanel(title = "外观") {
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text("主题模式", style = WispDesktopType.bodyMedium, color = c.ink)
                                        SlidingSegmentedControl(
                                            items = listOf(null to "跟随系统", false to "浅色", true to "深色"),
                                            selected = settings.darkTheme,
                                            onSelect = { mode ->
                                                scope.launch {
                                                    if (!graph.settingsStore.update { it.copy(darkTheme = mode) }) {
                                                        toast.error("未能切换主题模式")
                                                    }
                                                }
                                            },
                                        )
                                    }

                                    SettingsInsetDivider()

                                    // Compact single-row Accent selector; clicks to gently expand the 4-swatch strip
                                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text("强调色", style = WispDesktopType.bodyMedium, color = c.ink)
                                            val triggerHover = remember { MutableInteractionSource() }
                                            val triggerHovered by triggerHover.collectIsHoveredAsState()
                                            val triggerShape = RoundedCornerShape(9.dp)
                                            Row(
                                                modifier = Modifier
                                                    .clip(triggerShape)
                                                    .background(if (triggerHovered || accentExpanded) c.rowHover else c.surfaceSubtle)
                                                    .border(0.75.dp, c.surfaceBorder, triggerShape)
                                                    .pointerHoverIcon(PointerIcon.Hand)
                                                    .hoverable(triggerHover)
                                                    .clickable(interactionSource = triggerHover, indication = null) {
                                                        accentExpanded = !accentExpanded
                                                    }
                                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                                            ) {
                                                Box(
                                                    Modifier
                                                        .size(12.dp)
                                                        .clip(CircleShape)
                                                        .background(currentAccentDot),
                                                )
                                                Text(currentAccentLabel, style = WispDesktopType.caption.copy(fontWeight = FontWeight.Medium), color = c.ink)
                                                Icon(
                                                    imageVector = Icons.Rounded.KeyboardArrowDown,
                                                    contentDescription = "选择强调色",
                                                    tint = c.mid,
                                                    modifier = Modifier.size(15.dp).rotate(accentChevRot),
                                                )
                                            }
                                        }

                                        AnimatedVisibility(
                                            visible = accentExpanded,
                                            enter = expandVertically(tween(180, easing = FastOutSlowInEasing)) + fadeIn(tween(150)),
                                            exit = shrinkVertically(tween(150, easing = FastOutSlowInEasing)) + fadeOut(tween(120)),
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(c.surfaceSubtle)
                                                    .border(0.75.dp, c.surfaceBorder, RoundedCornerShape(10.dp))
                                                    .padding(6.dp),
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                DesktopSettings.ACCENT_THEMES.forEach { (key, label) ->
                                                    val active = settings.accentTheme == key
                                                    val dotColor = swatches[key] ?: c.accent
                                                    val swHover = remember(key) { MutableInteractionSource() }
                                                    val swHovered by swHover.collectIsHoveredAsState()
                                                    val chipShape = RoundedCornerShape(8.dp)
                                                    Row(
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .clip(chipShape)
                                                            .background(if (active) c.surface else if (swHovered) c.rowHover else Color.Transparent)
                                                            .then(if (active) Modifier.border(0.85.dp, c.accent.copy(alpha = 0.55f), chipShape) else Modifier)
                                                            .pointerHoverIcon(PointerIcon.Hand)
                                                            .hoverable(swHover)
                                                            .clickable(interactionSource = swHover, indication = null) {
                                                                accentExpanded = false
                                                                if (!active) {
                                                                    scope.launch {
                                                                        if (!graph.settingsStore.update { it.copy(accentTheme = key) }) {
                                                                            toast.error("未能切换强调色")
                                                                        }
                                                                    }
                                                                }
                                                            }
                                                            .padding(horizontal = 8.dp, vertical = 6.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                                                    ) {
                                                        Box(
                                                            modifier = Modifier
                                                                .size(12.dp)
                                                                .clip(CircleShape)
                                                                .background(dotColor),
                                                            contentAlignment = Alignment.Center,
                                                        ) {
                                                            if (active) {
                                                                Icon(Icons.Rounded.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(8.dp))
                                                            }
                                                        }
                                                        Text(
                                                            text = label,
                                                            style = if (active) WispDesktopType.small.copy(fontWeight = FontWeight.SemiBold) else WispDesktopType.small,
                                                            color = if (active) c.ink else c.mid,
                                                            maxLines = 1,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }

                                SettingsGroupPanel(title = s.languageLabel) {
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(s.languageLabel, style = WispDesktopType.bodyMedium, color = c.ink)
                                        SlidingSegmentedControl(
                                            items = listOf(
                                                DesktopSettings.LANG_SYSTEM to s.languageSystem,
                                                DesktopSettings.LANG_ZH to s.languageZh,
                                                DesktopSettings.LANG_EN to s.languageEn,
                                            ),
                                            selected = settings.language,
                                            onSelect = { lang ->
                                                scope.launch {
                                                    if (!graph.settingsStore.update { it.copy(language = lang) }) {
                                                        toast.error("未能切换语言")
                                                    }
                                                }
                                            },
                                        )
                                    }
                                }

                                SettingsGroupPanel(title = s.systemAndTray) {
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
                                                        toast.error("未能切换托盘样式")
                                                    }
                                                }
                                            },
                                        )
                                    }
                                    SettingsInsetDivider()
                                    SettingSwitchRow("关闭窗口时最小化到托盘", settings.minimizeToTray) { on ->
                                        scope.launch {
                                            if (!graph.settingsStore.update { it.copy(minimizeToTray = on) }) {
                                                toast.error("未能保存托盘偏好")
                                            }
                                        }
                                    }
                                }
                            }

                            SettingsSection.GENERAL -> {
                                SettingsGroupPanel(title = "启动与订阅") {
                                    SettingSwitchRow("开机自动启动", settings.startOnBoot) { on ->
                                        if (bootBusy) return@SettingSwitchRow
                                        bootBusy = true
                                        val update = graph.scope.async { WindowsStartupManager.setEnabled(on, graph.settingsStore) }
                                        scope.launch {
                                            update.await().onSuccess {
                                                toast.success(if (on) "已开启开机自启" else "已关闭开机自启")
                                            }.onFailure {
                                                toast.warning(it.message ?: "暂时无法修改开机自启")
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
                                        Text("自动更新订阅", style = WispDesktopType.bodyMedium, color = c.ink)
                                        SlidingSegmentedControl(
                                            items = listOf(0 to "关闭", 6 to "6h", 12 to "12h", 24 to "24h"),
                                            selected = settings.autoRefreshHours,
                                            onSelect = { hours ->
                                                scope.launch {
                                                    if (!graph.settingsStore.update { it.copy(autoRefreshHours = hours) }) {
                                                        toast.error("未能保存更新周期")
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

                                SettingsGroupPanel(title = "终端代理命令") {
                                    val proxyCmd = remember(shellKind, settings.mixedPort) {
                                        settings.mixedPort.takeIf(LocalNetworkOptions::validPort)?.let {
                                            DesktopFormat.terminalProxyCommand(shellKind, it)
                                        }
                                    }
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        SlidingSegmentedControl(
                                            items = listOf("powershell" to "PowerShell", "cmd" to "CMD", "bash" to "Bash"),
                                            selected = shellKind,
                                            onSelect = { shellKind = it },
                                        )
                                        DesktopButton(
                                            text = "复制命令",
                                            enabled = proxyCmd != null,
                                            accentSoft = true,
                                            leading = { Icon(Icons.Outlined.ContentCopy, contentDescription = null, tint = c.accent, modifier = Modifier.size(13.5.dp)) },
                                            onClick = {
                                                if (proxyCmd == null) return@DesktopButton
                                                try {
                                                    clipboard.setText(AnnotatedString(proxyCmd))
                                                    toast.success("已复制终端代理命令")
                                                } catch (_: IllegalStateException) {
                                                    toast.warning("剪贴板暂不可用，请稍后重试")
                                                }
                                            },
                                        )
                                    }
                                    Text(
                                        text = proxyCmd ?: "本地端口无效，请先在网络设置中修改",
                                        style = WispDesktopType.mono.copy(fontSize = 11.5.sp),
                                        color = c.mid,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(9.dp))
                                            .background(c.surfaceSubtle)
                                            .border(0.75.dp, c.surfaceBorder, RoundedCornerShape(9.dp))
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                    )
                                }

                                SettingsGroupPanel(title = "启动与快捷键") {
                                    SettingSwitchRow("启动时自动连接代理", settings.autoConnectOnLaunch) { on ->
                                        scope.launch {
                                            if (!graph.settingsStore.update { it.copy(autoConnectOnLaunch = on) }) {
                                                toast.error("未能保存自动连接偏好")
                                            }
                                        }
                                    }
                                    SettingsInsetDivider()
                                    SettingSwitchRow("启用全局快捷键", settings.hotkeysEnabled) { on ->
                                        scope.launch {
                                            if (!graph.settingsStore.update { it.copy(hotkeysEnabled = on) }) {
                                                toast.error("未能保存快捷键开关")
                                            }
                                        }
                                    }
                                    if (settings.hotkeysEnabled) {
                                        SettingsInsetDivider()
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            DesktopTextField(hkProxy, { hkProxy = it }, "启停（Ctrl+Alt+P）", modifier = Modifier.weight(1f))
                                            DesktopTextField(hkMode, { hkMode = it }, "模式（Ctrl+Alt+M）", modifier = Modifier.weight(1f))
                                            DesktopTextField(hkWindow, { hkWindow = it }, "主窗（Ctrl+Alt+W）", modifier = Modifier.weight(1f))
                                        }
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                            DesktopButton("保存快捷键", accentSoft = true) {
                                                val p1 = HotkeySpec.parse(hkProxy)?.normalized
                                                val p2 = HotkeySpec.parse(hkMode)?.normalized
                                                val p3 = HotkeySpec.parse(hkWindow)?.normalized
                                                if (p1 == null || p2 == null || p3 == null) {
                                                    toast.warning("格式需含修饰键，如 Ctrl+Alt+P")
                                                    return@DesktopButton
                                                }
                                                if (setOf(p1, p2, p3).size < 3) {
                                                    toast.warning("快捷键不能重复")
                                                    return@DesktopButton
                                                }
                                                scope.launch {
                                                    if (graph.settingsStore.update {
                                                            it.copy(hotkeyToggleProxy = p1, hotkeyCycleMode = p2, hotkeyToggleWindow = p3)
                                                        }
                                                    ) {
                                                        toast.success("全局快捷键已更新")
                                                    } else {
                                                        toast.error("保存快捷键失败")
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                SettingsGroupPanel(title = s.offlineBackup) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        DesktopButton(
                                            text = s.exportBackup,
                                            accentSoft = backupMode == "export",
                                            enabled = !backupBusy,
                                            modifier = Modifier.weight(1f),
                                            onClick = {
                                                backupPassphrase = ""
                                                backupMode = if (backupMode == "export") null else "export"
                                            },
                                        )
                                        DesktopButton(
                                            text = s.importBackup,
                                            accentSoft = backupMode == "import",
                                            enabled = !backupBusy,
                                            modifier = Modifier.weight(1f),
                                            onClick = {
                                                backupPassphrase = ""
                                                backupMode = if (backupMode == "import") null else "import"
                                            },
                                        )
                                    }
                                    AnimatedVisibility(visible = backupMode != null) {
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            DesktopTextField(
                                                value = backupPassphrase,
                                                onValueChange = { backupPassphrase = it },
                                                placeholder = s.backupPassphraseHint,
                                                visualTransformation = PasswordVisualTransformation(),
                                                modifier = Modifier.fillMaxWidth(),
                                            )
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                                            ) {
                                                DesktopButton(s.cancel, enabled = !backupBusy) {
                                                    backupMode = null
                                                    backupPassphrase = ""
                                                }
                                                DesktopButton(
                                                    text = if (backupBusy) "处理中…" else s.confirm,
                                                    primary = true,
                                                    enabled = !backupBusy && backupPassphrase.length >= 6,
                                                    onClick = {
                                                        val mode = backupMode ?: return@DesktopButton
                                                        val pass = backupPassphrase
                                                        val chosen = pickWispBackupFile(isSave = mode == "export")
                                                        if (chosen == null) return@DesktopButton
                                                        val target = if (mode == "export") backupDestination(chosen) { file ->
                                                            val prompt = if (s.isEnglish) "Replace ${file.name}?" else "覆盖 ${file.name}？"
                                                            javax.swing.JOptionPane.showConfirmDialog(
                                                                null, prompt, s.exportBackup, javax.swing.JOptionPane.YES_NO_OPTION,
                                                            ) == javax.swing.JOptionPane.YES_OPTION
                                                        } ?: return@DesktopButton else chosen
                                                        backupBusy = true
                                                        scope.launch {
                                                            if (mode == "export") {
                                                                graph.exportOfflineBackup(target, pass)
                                                                    .onSuccess {
                                                                        toast.success("加密备份已导出")
                                                                        backupMode = null
                                                                        backupPassphrase = ""
                                                                    }
                                                                    .onFailure { toast.error(it.message ?: "导出备份失败") }
                                                            } else {
                                                                graph.importOfflineBackup(chosen, pass)
                                                                    .onSuccess { count ->
                                                                        toast.success(if (count > 0) "已恢复规则与 $count 个配置" else "已恢复规则配置")
                                                                        backupMode = null
                                                                        backupPassphrase = ""
                                                                    }
                                                                    .onFailure { toast.error(it.message ?: "恢复备份失败") }
                                                            }
                                                            backupBusy = false
                                                        }
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            SettingsSection.NETWORK -> {
                                SettingsGroupPanel(title = "分流策略") {
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text("规则分流方案", style = WispDesktopType.bodyMedium, color = c.ink)
                                            Text(
                                                when (com.wisp.core.policy.Scheme.normalize(settings.routingScheme)) {
                                                    com.wisp.core.policy.Scheme.SMART -> "国内域名、国内 IP 与局域网直连，其余走代理"
                                                    com.wisp.core.policy.Scheme.PROXY_ONLY -> "仅个人与服务规则指定的流量走代理"
                                                    else -> "完全按订阅自带的规则列表匹配"
                                                },
                                                style = WispDesktopType.small,
                                                color = c.quiet,
                                            )
                                        }
                                        SlidingSegmentedControl(
                                            items = listOf(
                                                com.wisp.core.policy.Scheme.SMART to "智能分流",
                                                com.wisp.core.policy.Scheme.ORIGINAL to "原配置",
                                                com.wisp.core.policy.Scheme.PROXY_ONLY to "仅指定",
                                            ),
                                            selected = com.wisp.core.policy.Scheme.normalize(settings.routingScheme),
                                            onSelect = { scheme -> applySettings { it.copy(routingScheme = scheme) } },
                                        )
                                    }
                                }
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
                                    SettingsInsetDivider()
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text("Windows TUN 系统服务", style = WispDesktopType.bodyMedium, color = c.ink)
                                            Text(
                                                if (runtime.tunServiceInstalled) "已就绪，开关 TUN 无需管理员重启" else "安装一次后即可普通权限静默开关 TUN",
                                                style = WispDesktopType.small,
                                                color = if (runtime.tunServiceInstalled) c.success else c.quiet,
                                            )
                                        }
                                        DesktopButton(
                                            text = when {
                                                tunSvcBusy -> "处理中…"
                                                runtime.tunServiceInstalled -> "卸载服务"
                                                else -> "安装服务"
                                            },
                                            accentSoft = !runtime.tunServiceInstalled,
                                            enabled = !tunSvcBusy,
                                            onClick = {
                                                tunSvcBusy = true
                                                scope.launch {
                                                    val res = if (runtime.tunServiceInstalled) {
                                                        graph.tunService.uninstallService()
                                                    } else {
                                                        graph.tunService.installService()
                                                    }
                                                    graph.controller.refreshTunServiceStatus()
                                                    tunSvcBusy = false
                                                    res.onSuccess {
                                                        toast.success(if (runtime.tunServiceInstalled) "已卸载 TUN 服务" else "TUN 系统服务已安装就绪")
                                                    }.onFailure { err ->
                                                        toast.warning(err.message ?: "操作 TUN 服务失败")
                                                    }
                                                }
                                            },
                                        )
                                    }
                                }

                                SettingsGroupPanel(title = "连接自愈与巡检") {
                                    SettingSwitchRow("休眠唤醒与切网自动恢复", settings.autoRecoverOnWake) { on ->
                                        scope.launch {
                                            if (!graph.settingsStore.update { it.copy(autoRecoverOnWake = on) }) {
                                                toast.error("未能保存自动恢复开关")
                                            }
                                        }
                                    }
                                    SettingsInsetDivider()
                                    SettingSwitchRow("节点故障自动切换", settings.autoFailover) { on ->
                                        scope.launch {
                                            if (!graph.settingsStore.update { it.copy(autoFailover = on) }) {
                                                toast.error("未能保存自动切换开关")
                                            }
                                        }
                                    }
                                }

                                SettingsGroupPanel(title = "系统代理绕过列表") {
                                    Text(
                                        "默认已绕过本机与常见内网地址，可追加不走系统代理的域名或网段（分号或换行分隔）",
                                        style = WispDesktopType.small,
                                        color = c.quiet,
                                    )
                                    DesktopTextField(
                                        value = bypassText,
                                        onValueChange = { bypassText = it },
                                        placeholder = "例如 *.corp.local;nas.home;100.64.*",
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (bypassText.isNotBlank() || settings.systemProxyBypass.isNotBlank()) {
                                            TextActionLink("恢复默认", color = c.mid) {
                                                bypassText = ""
                                                scope.launch {
                                                    if (graph.controller.updateSystemProxyBypass("").await()) {
                                                        toast.success("已恢复默认绕过列表")
                                                    } else {
                                                        toast.error("更新绕过列表失败")
                                                    }
                                                }
                                            }
                                        }
                                        DesktopButton("保存并应用", accentSoft = true) {
                                            scope.launch {
                                                if (graph.controller.updateSystemProxyBypass(bypassText).await()) {
                                                    toast.success("已更新系统代理绕过列表")
                                                } else {
                                                    toast.error("更新绕过列表失败")
                                                }
                                            }
                                        }
                                    }
                                }

                                SettingsGroupPanel(title = "网络场景") {
                                    SettingSwitchRow("按网络自动切换模式", settings.networkScenesEnabled) { on ->
                                        scope.launch {
                                            if (!graph.settingsStore.update { it.copy(networkScenesEnabled = on) }) {
                                                toast.error("保存网络场景失败")
                                            }
                                        }
                                    }
                                    if (settings.networkScenesEnabled) {
                                        SettingsInsetDivider()
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                            Text("当前网络", style = WispDesktopType.caption, color = c.mid)
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                                Text(detectedNet.label, style = WispDesktopType.monoStrong, color = c.ink)
                                                val curSsid = detectedNet.wifiSsid
                                                if (!curSsid.isNullOrBlank() && curSsid !in settings.wifiModeRules) {
                                                    TextActionLink("填入") { newWifiSsid = curSsid }
                                                }
                                            }
                                        }
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                            Text("有线网络默认", style = WispDesktopType.caption, color = c.mid)
                                            SlidingSegmentedControl(
                                                items = listOf(null to "不切换", ProxyMode.RULE to "智能", ProxyMode.DIRECT to "直连", ProxyMode.GLOBAL to "全局"),
                                                selected = settings.ethernetMode,
                                                onSelect = { m ->
                                                    scope.launch { graph.settingsStore.update { it.copy(ethernetMode = m) } }
                                                },
                                            )
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                            DesktopTextField(newWifiSsid, { newWifiSsid = it }, "Wi-Fi 名称（SSID）", modifier = Modifier.weight(1f))
                                            SlidingSegmentedControl(
                                                items = listOf(ProxyMode.RULE to "智能", ProxyMode.DIRECT to "直连", ProxyMode.GLOBAL to "全局"),
                                                selected = newWifiMode,
                                                onSelect = { newWifiMode = it },
                                            )
                                            DesktopButton("添加", accentSoft = true, enabled = newWifiSsid.trim().isNotEmpty()) {
                                                val ssid = newWifiSsid.trim()
                                                scope.launch {
                                                    if (graph.settingsStore.update { it.copy(wifiModeRules = it.wifiModeRules + (ssid to newWifiMode)) }) {
                                                        newWifiSsid = ""
                                                        toast.success("已添加 Wi-Fi 场景「$ssid」")
                                                    }
                                                }
                                            }
                                        }
                                        settings.wifiModeRules.forEach { (ssid, mode) ->
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                                Text(ssid, style = WispDesktopType.bodyMedium, color = c.ink)
                                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                                    val modeLbl = when (mode) {
                                                        ProxyMode.RULE -> "智能"
                                                        ProxyMode.GLOBAL -> "全局"
                                                        ProxyMode.DIRECT -> "直连"
                                                    }
                                                    Text(modeLbl, style = WispDesktopType.small, color = c.accent)
                                                    TextActionLink("移除", color = c.red) {
                                                        scope.launch {
                                                            graph.settingsStore.update { it.copy(wifiModeRules = it.wifiModeRules - ssid) }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }

                                SettingsGroupPanel(title = "进程接管模式") {
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text("代理范围", style = WispDesktopType.bodyMedium, color = c.ink)
                                        SlidingSegmentedControl(
                                            items = listOf(
                                                PerAppMode.ALL to "全部进程",
                                                PerAppMode.ALLOW to "仅代理指定",
                                                PerAppMode.DISALLOW to "绕过指定",
                                            ),
                                            selected = processMode,
                                            onSelect = { nextMode ->
                                                if (nextMode == PerAppMode.ALLOW && settings.processScope(nextMode).isEmpty()) {
                                                    toast.info("请先添加至少一个要代理的进程名")
                                                    draftAllow = true
                                                } else {
                                                    draftAllow = false
                                                    if (settings.processProxyMode != nextMode) applySettings { it.copy(processProxyMode = nextMode) }
                                                }
                                            },
                                        )
                                    }
                                    if (processMode != PerAppMode.ALL) {
                                        val isAllow = processMode == PerAppMode.ALLOW
                                        val currentList = if (isAllow) settings.allowProcesses else settings.disallowProcesses
                                        SettingsInsetDivider()
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                            DesktopTextField(
                                                value = newProcessName,
                                                onValueChange = { newProcessName = it },
                                                placeholder = if (isAllow) "添加仅代理进程（如 chrome.exe）" else "添加绕过进程（如 steam.exe）",
                                                modifier = Modifier.weight(1f),
                                            )
                                            DesktopButton("添加", accentSoft = true, enabled = newProcessName.trim().isNotEmpty()) {
                                                val clean = windowsProcessName(newProcessName)
                                                if (clean == null) {
                                                    toast.warning("进程名格式无效")
                                                    return@DesktopButton
                                                }
                                                if (clean in currentList) {
                                                    toast.info("该进程已在列表中")
                                                    return@DesktopButton
                                                }
                                                newProcessName = ""
                                                applySettings { cur ->
                                                    if (isAllow) cur.copy(processProxyMode = PerAppMode.ALLOW, allowProcesses = (cur.allowProcesses + clean).distinct())
                                                    else cur.copy(disallowProcesses = (cur.disallowProcesses + clean).distinct())
                                                }
                                            }
                                        }
                                        if (currentList.isEmpty()) {
                                            Text(
                                                if (isAllow) "尚未添加进程，添加后即对所选进程生效" else "尚未添加绕过进程",
                                                style = WispDesktopType.small,
                                                color = c.quiet,
                                            )
                                        } else {
                                            currentList.forEach { proc ->
                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                                    Text(proc, style = WispDesktopType.monoStrong, color = c.ink, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                    TextActionLink("移除", color = c.red) {
                                                        applySettings { cur ->
                                                            if (isAllow) {
                                                                val next = cur.allowProcesses - proc
                                                                cur.copy(
                                                                    allowProcesses = next,
                                                                    processProxyMode = if (next.isEmpty()) PerAppMode.ALL else cur.processProxyMode,
                                                                )
                                                            } else {
                                                                cur.copy(disallowProcesses = cur.disallowProcesses - proc)
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }

                                SettingsGroupPanel(title = "策略规则库") {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text("版本 ${policyDataState.version}", style = WispDesktopType.bodyStrong, color = c.ink)
                                            Text(
                                                "直连域名 ${policyDataState.domesticDomainsCount} · 广告规则 ${policyDataState.adDomainsCount}",
                                                style = WispDesktopType.small,
                                                color = c.mid,
                                            )
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                            if (policyDataState.isOverridden) {
                                                TextActionLink("恢复随包", color = c.mid) {
                                                    scope.launch {
                                                        if (graph.policyDataUpdater.resetToBundled()) toast.info("已恢复随包规则库")
                                                        else toast.warning("恢复或应用规则库失败")
                                                    }
                                                }
                                            }
                                            DesktopButton(
                                                text = if (policyDataState.checking) "更新中…" else "检查规则库",
                                                accentSoft = true,
                                                enabled = !policyDataState.checking,
                                            ) {
                                                scope.launch {
                                                    when (val r = graph.policyDataUpdater.checkAndUpdate()) {
                                                        is DesktopPolicyUpdateResult.Updated -> toast.success("规则库已更新至 ${r.version}")
                                                        is DesktopPolicyUpdateResult.UpToDate -> toast.info("规则库已是最新版本")
                                                        is DesktopPolicyUpdateResult.Error -> toast.warning(r.message)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }

                                SettingsGroupPanel(title = "端口、测速与 DNS") {
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        DesktopTextField(portText, { if (!saving) portText = it.filter(Char::isDigit).take(5) }, "端口（7890）", modifier = Modifier.width(116.dp))
                                        DesktopTextField(directDns, { if (!saving) directDns = it }, "直连 DNS（223.5.5.5）", modifier = Modifier.weight(1f))
                                    }
                                    DesktopTextField(remoteDoh, { if (!saving) remoteDoh = it }, "远程 DoH（https://1.1.1.1/dns-query）", modifier = Modifier.fillMaxWidth())
                                    DesktopTextField(probeUrlText, { if (!saving) probeUrlText = it }, "测速探测 URL（https://www.gstatic.com/generate_204）", modifier = Modifier.fillMaxWidth())

                                    SettingsInsetDivider()
                                    Text("DNS 分流映射（指定域名走自定义上游，支持云同步）", style = WispDesktopType.small, color = c.mid)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        DesktopTextField(newDnsDomain, { newDnsDomain = it }, "域名后缀（如 corp.local）", modifier = Modifier.weight(1f))
                                        DesktopTextField(newDnsServer, { newDnsServer = it }, "上游 DNS（如 10.0.0.53）", modifier = Modifier.weight(1f))
                                        DesktopButton("添加", accentSoft = true, enabled = newDnsDomain.isNotBlank() && newDnsServer.isNotBlank()) {
                                            val dom = LocalNetworkOptions.host(newDnsDomain)
                                            val srv = newDnsServer.trim()
                                            if (dom == null || !NetUtil.isValidDirectDns(srv)) {
                                                toast.warning("请填写有效的域名后缀与 IPv4 / DoH / DoT 地址")
                                                return@DesktopButton
                                            }
                                            newDnsDomain = ""
                                            newDnsServer = ""
                                            val res = graph.controller.updatePolicy { cur ->
                                                cur.copy(dnsMappings = cur.dnsMappings + (dom to srv))
                                            }
                                            scope.launch {
                                                if (res.await()) toast.success("已添加 DNS 映射 $dom")
                                                else toast.error("保存 DNS 映射失败")
                                            }
                                        }
                                    }
                                    policyState.dnsMappings.entries.sortedBy { it.key }.forEach { (dom, srv) ->
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                            Text(dom, style = WispDesktopType.monoStrong, color = c.ink, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                                Text(srv, style = WispDesktopType.mono, color = c.mid)
                                                TextActionLink("移除", color = c.red) {
                                                    val res = graph.controller.updatePolicy { cur -> cur.copy(dnsMappings = cur.dnsMappings - dom) }
                                                    scope.launch { if (!res.await()) toast.error("移除 DNS 映射失败") }
                                                }
                                            }
                                        }
                                    }
                                }

                                SettingsGroupPanel(title = "代理内核") {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Text("当前状态", style = WispDesktopType.caption, color = c.mid)
                                        Text(
                                            if (runtime.singBoxFound) "已就绪  v${runtime.singBoxVersion}" else "未找到内核组件",
                                            style = WispDesktopType.small.copy(fontWeight = FontWeight.SemiBold),
                                            color = if (runtime.singBoxFound) c.success else c.amber,
                                        )
                                    }
                                    DesktopTextField(binPath, { if (!saving) binPath = it }, "自定义内核路径（留空使用内置内核）", modifier = Modifier.fillMaxWidth())
                                }

                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                    DesktopButton("保存并应用", primary = true, enabled = !saving) {
                                        if (saving) return@DesktopButton
                                        val port = portText.toIntOrNull()
                                        if (port == null || !LocalNetworkOptions.validPort(port)) {
                                            val reservedEnd = ProbeSpec.BASE_PORT + ProbeSpec.SLOT_COUNT - 1
                                            toast.warning("请填写 1024–65535，避开保留端口 ${ProbeSpec.BASE_PORT}–$reservedEnd")
                                            return@DesktopButton
                                        }
                                        if ((directDns.isNotBlank() && !NetUtil.isValidDirectDns(directDns.trim())) ||
                                            (remoteDoh.isNotBlank() && !NetUtil.isValidHttpsUrl(remoteDoh.trim())) ||
                                            (probeUrlText.isNotBlank() && !NetUtil.isValidHttpsUrl(probeUrlText.trim()))
                                        ) {
                                            toast.warning("DNS 或测速探测 URL 格式不正确")
                                            return@DesktopButton
                                        }
                                        val dns = directDns.trim().ifBlank { "223.5.5.5" }
                                        val doh = remoteDoh.trim().ifBlank { "https://1.1.1.1/dns-query" }
                                        val probe = probeUrlText.trim().ifBlank { com.wisp.core.compile.Compiler.DEFAULT_URLTEST_URL }
                                        val path = binPath.trim().ifBlank { null }
                                        saving = true
                                        val result = graph.controller.saveAndReload {
                                            val saved = graph.settingsStore.update {
                                                it.copy(mixedPort = port, directDns = dns, remoteDoh = doh, probeUrl = probe, singBoxPath = path)
                                            }
                                            if (saved) graph.controller.refreshBinaryStatus()
                                            saved
                                        }
                                        scope.launch {
                                            val saved = result.await()
                                            saving = false
                                            if (saved) toast.success("网络设置已生效")
                                            else toast.error("未能保存网络设置")
                                        }
                                    }
                                }
                            }

                            SettingsSection.ABOUT -> {
                                // Single unified Brand + Update card (zero redundant second card, progress bar embedded inside)
                                val found = availableUpdate
                                val prog = download.progress
                                SettingsGroupPanel {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        WispBrandMark(size = 46.dp)
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                                            ) {
                                                Text("Wisp", style = WispDesktopType.heading, color = c.ink)
                                                Text(
                                                    text = "v${DesktopUpdateChecker.CURRENT_VERSION}",
                                                    style = WispDesktopType.monoStrong.copy(fontSize = 11.sp),
                                                    color = c.accent,
                                                    modifier = Modifier
                                                        .clip(RoundedCornerShape(6.dp))
                                                        .background(c.accentSoft)
                                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                                )
                                                if (found != null) {
                                                    Text(
                                                        text = "→ v${found.versionName}",
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        style = WispDesktopType.monoStrong.copy(fontSize = 11.sp),
                                                        color = c.success,
                                                    )
                                                }
                                            }
                                            Text(s.brandTagline, style = WispDesktopType.caption, color = c.mid)
                                        }
                                        val updateBtnText = when {
                                            prog != null && prog < 0f -> s.downloading
                                            prog != null -> "${s.downloading} ${(prog * 100).toInt()}%"
                                            checkingUpdate -> s.checkingUpdate
                                            found != null && !DesktopUpdateChecker.canInstall(found) -> s.openDownloadPage
                                            found != null -> s.updateNow
                                            else -> s.checkUpdate
                                        }
                                        DesktopButton(
                                            text = updateBtnText,
                                            primary = found != null,
                                            accentSoft = found == null,
                                            enabled = !checkingUpdate && prog == null,
                                            onClick = {
                                                if (found == null) {
                                                    onCheckUpdate()
                                                } else if (!DesktopUpdateChecker.canInstall(found)) {
                                                    openExternalUrl(found.downloadUrl)
                                                } else {
                                                    download.start(fetch = { report ->
                                                        DesktopUpdateChecker.downloadAndVerifyInstaller(
                                                            info = found,
                                                            targetDir = File(graph.paths.rootDir, "updates"),
                                                            localMixedPort = graph.controller.runningMixedPort(),
                                                            onProgress = report,
                                                        )
                                                    }) { result ->
                                                        result.onSuccess { installer ->
                                                            val isExe = installer.name.endsWith(".exe", ignoreCase = true)
                                                            DesktopUpdateChecker.launchInstaller(installer, silent = isExe)
                                                                .onSuccess {
                                                                    if (isExe) {
                                                                        toast.success("正在安装更新并自动重启…")
                                                                        onQuitForUpdate()
                                                                    } else {
                                                                        toast.success("校验通过，正在启动安装程序")
                                                                    }
                                                                }
                                                                .onFailure { toast.warning(it.message ?: "无法启动安装程序") }
                                                        }.onFailure { err ->
                                                            toast.error(err.message ?: "下载安装包失败")
                                                        }
                                                    }
                                                }
                                            },
                                        )
                                    }

                                    AnimatedVisibility(visible = prog != null) {
                                        if (prog != null) {
                                            Box(modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                                                if (prog < 0f) {
                                                    androidx.compose.material3.LinearProgressIndicator(
                                                        modifier = Modifier.fillMaxWidth().height(3.5.dp).clip(CircleShape),
                                                        color = c.accent,
                                                        trackColor = c.track,
                                                    )
                                                } else {
                                                    androidx.compose.material3.LinearProgressIndicator(
                                                        progress = { prog.coerceIn(0f, 1f) },
                                                        modifier = Modifier.fillMaxWidth().height(3.5.dp).clip(CircleShape),
                                                        color = c.accent,
                                                        trackColor = c.track,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                SettingsGroupPanel(title = s.sectionResources) {
                                    AboutLinkRow(
                                        icon = GitHubBrandVector,
                                        title = s.githubRepo,
                                        onClick = { openExternalUrl("https://github.com/wispway/wisp") },
                                    )
                                    SettingsInsetDivider()
                                    AboutLinkRow(
                                        icon = Icons.Outlined.NewReleases,
                                        title = s.releaseNotes,
                                        onClick = { openExternalUrl("https://github.com/wispway/wisp/releases") },
                                    )
                                    SettingsInsetDivider()
                                    AboutLinkRow(
                                        icon = Icons.Outlined.BugReport,
                                        title = s.feedbackIssue,
                                        onClick = { openExternalUrl("https://github.com/wispway/wisp/issues") },
                                    )
                                    SettingsInsetDivider()
                                    AboutLinkRow(
                                        icon = Icons.Outlined.FolderOpen,
                                        title = s.openDataDir,
                                        onClick = {
                                            runCatching {
                                                graph.paths.rootDir.mkdirs()
                                                if (Desktop.isDesktopSupported()) {
                                                    Desktop.getDesktop().open(graph.paths.rootDir)
                                                } else error("unsupported")
                                            }.onFailure { toast.warning("未能打开数据目录") }
                                        },
                                    )
                                    SettingsInsetDivider()
                                    AboutLinkRow(
                                        icon = Icons.Outlined.BugReport,
                                        title = "导出脱敏诊断包（.zip）",
                                        onClick = {
                                            scope.launch {
                                                val chosen = withContext(Dispatchers.IO) {
                                                    val dialog = FileDialog(null as Frame?, "导出脱敏诊断包", FileDialog.SAVE)
                                                    dialog.file = "wisp-diagnostics.zip"
                                                    try {
                                                        dialog.isVisible = true
                                                        dialog.files.firstOrNull()
                                                    } finally {
                                                        dialog.dispose()
                                                    }
                                                } ?: return@launch
                                                val target = backupDestination(chosen, ".zip") { file ->
                                                    javax.swing.JOptionPane.showConfirmDialog(
                                                        null, "覆盖 ${file.name}？", "导出脱敏诊断包", javax.swing.JOptionPane.YES_NO_OPTION,
                                                    ) == javax.swing.JOptionPane.YES_OPTION
                                                } ?: return@launch
                                                graph.exportSanitizedDiagnostics(target)
                                                    .onSuccess { toast.success("已导出脱敏诊断包") }
                                                    .onFailure { toast.error(it.message ?: "导出诊断包失败") }
                                            }
                                        },
                                    )
                                }

                                SettingsGroupPanel(title = s.sectionRuntime) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(s.proxyCore, style = WispDesktopType.caption, color = c.mid)
                                        Text("sing-box ${runtime.singBoxVersion}", style = WispDesktopType.monoStrong, color = c.ink)
                                    }
                                    SettingsInsetDivider()
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(s.systemArch, style = WispDesktopType.caption, color = c.mid)
                                        Text("Windows ${System.getProperty("os.arch").orEmpty()}", style = WispDesktopType.mono, color = c.mid)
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

// Native FileDialog confirms the exact path; Swing JFileChooser does not.
internal fun backupDestination(
    chosen: File,
    extension: String = ".wisp",
    exactPathConfirmed: Boolean = true,
    confirm: (File) -> Boolean,
): File? {
    val exact = chosen.name.endsWith(extension, ignoreCase = true)
    if (exact && exactPathConfirmed) return chosen
    val target = if (exact) chosen else File(chosen.parentFile, "${chosen.name}$extension")
    return target.takeIf { !it.exists() || confirm(it) }
}

private fun pickWispBackupFile(isSave: Boolean): File? {
    val dialog = FileDialog(null as Frame?, if (isSave) "导出 Wisp 备份" else "选择 Wisp 备份文件", if (isSave) FileDialog.SAVE else FileDialog.LOAD)
    if (isSave) dialog.file = "wisp-backup.wisp"
    dialog.setFilenameFilter { _, name -> name.endsWith(".wisp", ignoreCase = true) }
    return try {
        dialog.isVisible = true
        dialog.files.firstOrNull()
    } finally {
        dialog.dispose()
    }
}

@Composable
private fun AboutLinkRow(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val hover = remember(title) { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(9.dp))
            .background(if (hovered) c.rowHover else Color.Transparent)
            .pointerHoverIcon(PointerIcon.Hand)
            .hoverable(hover)
            .clickable(interactionSource = hover, indication = null, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (hovered) c.accent else c.mid,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = title,
            style = WispDesktopType.bodyMedium,
            color = c.ink,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
            contentDescription = null,
            tint = c.quiet,
            modifier = Modifier.size(14.dp),
        )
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
