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
