package com.wisp.app.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wisp.app.AppGraph
import com.wisp.app.WispApplication

@Composable
fun rememberGraph(): AppGraph {
    val context = LocalContext.current
    return remember(context) { (context.applicationContext as WispApplication).graph }
}

val LocalPageHorizontalPadding = staticCompositionLocalOf { 20.dp }
val LocalScrollToTop = staticCompositionLocalOf { {} }

/** A bottom sheet route. [id] is stable for keying; [sheet] draws the content. */
@Immutable
data class SheetSpec(val id: String, val sheet: @Composable (SheetController) -> Unit)

class SheetController(private val stack: MutableList<SheetSpec>, private val onChange: () -> Unit) {
    fun open(spec: SheetSpec) {
        stack.add(spec)
        onChange()
    }

    fun replace(spec: SheetSpec) {
        if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
        stack.add(spec)
        onChange()
    }

    fun close() {
        if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
        onChange()
    }
}

/** Full-screen page with one large title and necessary actions (PRD §3.4). */
@Composable
fun WispPage(
    title: String,
    modifier: Modifier = Modifier,
    actions: (@Composable RowScope.() -> Unit)? = null,
    backgroundTint: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(bottom = 108.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalWispColors.current
    val pad = LocalPageHorizontalPadding.current
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(c.paper),
    ) {
        if (backgroundTint) {
            Box(Modifier.fillMaxSize().statusBarsPadding()) { PageTint() }
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(contentPadding)
                .padding(horizontal = pad),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 54.dp)
                    .padding(top = 22.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    title,
                    style = WispType.title,
                    color = c.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (actions != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(start = 8.dp),
                        content = actions,
                    )
                }
            }
            Spacer(Modifier.height(18.dp))
            content()
        }
    }
}

/** Soft two-corner blue glow used only behind the home page (docs/preview/style.css .page0). */
@Composable
private fun PageTint() {
    val c = LocalWispColors.current
    androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        drawRect(
            brush = androidx.compose.ui.graphics.Brush.radialGradient(
                colors = listOf(c.tintA, Color.Transparent),
                center = androidx.compose.ui.geometry.Offset(w * 1.10f, h * 0.58f),
                radius = maxOf(w * 1.15f, h * 0.56f),
            ),
        )
        drawRect(
            brush = androidx.compose.ui.graphics.Brush.radialGradient(
                colors = listOf(c.tintB, Color.Transparent),
                center = androidx.compose.ui.geometry.Offset(0f, h * 0.46f),
                radius = maxOf(w * 0.88f, h * 0.46f),
            ),
        )
    }
}

/** Solid content panel; lists and sheets never use blur (PRD §3.4). */
@Composable
fun Panel(
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(horizontal = LocalPageHorizontalPadding.current),
    shape: RoundedCornerShape = RoundedCornerShape(21.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalWispColors.current
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(padding),
        color = c.panel,
        shape = shape,
        shadowElevation = 0.dp,
        tonalElevation = 0.dp,
    ) {
        Column(content = content)
    }
}

@Composable
fun PanelDivider() {
    val c = LocalWispColors.current
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = LocalPageHorizontalPadding.current)
            .height(1.dp)
            .background(c.edge),
    )
}

/** Hairline between rows inside a panel. Pass [modifier] to inset it (e.g. horizontal 20dp). */
@Composable
fun RowDivider(modifier: Modifier = Modifier, indent: androidx.compose.ui.unit.Dp = 0.dp) {
    val c = LocalWispColors.current
    Box(
        modifier
            .fillMaxWidth()
            .padding(start = indent)
            .height(1.dp)
            .background(c.edge),
    )
}

/** 48dp+ touch target that only dims while pressed; no ripple waves. */
@Composable
fun Pressable(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    role: Role = Role.Button,
    stateDescription: String? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = role,
                onClick = onClick,
            )
            .then(
                if (stateDescription != null) {
                    Modifier.semantics { stateDescription?.let { this.stateDescription = it } }
                } else Modifier,
            ),
        content = content,
    )
}

/** Title + subtitle text block used in every row (one text axis, no leading icons). */
@Composable
fun GrowText(
    title: String,
    subtitle: String? = null,
    titleStyle: TextStyle = WispType.bodyStrong,
    titleColor: Color = LocalWispColors.current.ink,
    modifier: Modifier = Modifier,
    subtitleColor: Color = LocalWispColors.current.mid,
    maxTitleLines: Int = 2,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.Center) {
        Text(title, style = titleStyle, color = titleColor, maxLines = maxTitleLines, overflow = TextOverflow.Ellipsis)
        if (!subtitle.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(subtitle, style = WispType.caption, color = subtitleColor, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Standard row: title, optional subtitle, optional trailing content and a chevron. */
@Composable
fun WispRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    value: String? = null,
    valueColor: Color = LocalWispColors.current.mid,
    titleColor: Color = LocalWispColors.current.ink,
    trailing: (@Composable () -> Unit)? = null,
    chevron: Boolean = true,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    val c = LocalWispColors.current
    val pad = LocalPageHorizontalPadding.current
    val base = modifier.fillMaxWidth().heightIn(min = 57.dp)
    val rowModifier = if (onClick != null) {
        base.then(
            Modifier.clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            ),
        )
    } else base
    Row(
        modifier = rowModifier.padding(horizontal = pad, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GrowText(title = title, subtitle = subtitle, modifier = Modifier.weight(1f), titleColor = titleColor)
        if (!value.isNullOrBlank()) {
            Spacer(Modifier.width(10.dp))
            Text(
                value,
                style = WispType.value,
                color = valueColor,
                textAlign = TextAlign.End,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 230.dp),
            )
        }
        trailing?.invoke()
        if (chevron) {
            Spacer(Modifier.width(2.dp))
            Icon(WispIcons.Right, contentDescription = null, tint = c.quiet.copy(alpha = 0.72f), modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
fun Chevron() {
    Icon(WispIcons.Right, contentDescription = null, tint = LocalWispColors.current.quiet.copy(alpha = 0.72f), modifier = Modifier.size(20.dp))
}

/** Blue text action with a 48dp minimum touch target. */
@Composable
fun RowAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color = LocalWispColors.current.accent,
    busy: Boolean = false,
) {
    Pressable(
        onClick = onClick,
        enabled = enabled && !busy,
        modifier = modifier.heightIn(min = 48.dp),
    ) {
        Row(
            modifier = Modifier.heightIn(min = 48.dp).padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (busy) {
                SmallSpinner(color = color, modifier = Modifier.padding(end = 6.dp))
            }
            Text(
                text,
                style = WispType.value,
                fontWeight = FontWeight.Medium,
                color = if (enabled) color else color.copy(alpha = 0.45f),
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
fun IconTool(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = LocalWispColors.current.accent,
) {
    Pressable(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .size(48.dp)
            .semantics { contentDescription = label },
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(25.dp))
        }
    }
}

/** Title-right connection switch: status text + toggle, same blue for selected/connected. */
@Composable
fun PowerToggle(
    status: String,
    checked: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val c = LocalWispColors.current
    Pressable(
        onClick = onClick,
        enabled = enabled,
        role = Role.Switch,
        stateDescription = status,
        modifier = modifier
            .heightIn(min = 48.dp)
            .semantics { this.role = Role.Switch },
    ) {
        Row(
            modifier = Modifier.heightIn(min = 48.dp).padding(start = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                status,
                style = WispType.label,
                fontWeight = FontWeight.Medium,
                color = c.ink,
                maxLines = 1,
                modifier = Modifier.padding(end = 11.dp),
            )
            WispToggle(checked = checked)
        }
    }
}

@Composable
fun WispToggle(checked: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = LocalWispColors.current
    val offset by animateDpAsState(if (checked) 20.dp else 0.dp, animationSpec = spring(stiffness = 700f, dampingRatio = 0.85f), label = "toggle")
    val bg by animateFloatAsState(if (checked) 1f else 0f, label = "toggleBg")
    val track = lerpColor(c.toggleTrack, c.toggleOn, bg)
    Box(
        modifier = modifier
            .width(50.dp)
            .height(30.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(if (enabled) track else track.copy(alpha = 0.5f))
            .padding(2.5.dp),
    ) {
        Box(
            Modifier
                .padding(start = offset)
                .size(25.dp)
                .clip(RoundedCornerShape(50))
                .background(Color.White),
        )
    }
}

fun lerpColor(a: Color, b: Color, t: Float): Color = Color(
    red = a.red + (b.red - a.red) * t,
    green = a.green + (b.green - a.green) * t,
    blue = a.blue + (b.blue - a.blue) * t,
    alpha = a.alpha + (b.alpha - a.alpha) * t,
)

/** Segmented control used for modes and for the active/logs switch. */
@Composable
fun WispSegment(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val c = LocalWispColors.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(13.dp))
            .background(c.track)
            .padding(3.dp),
    ) {
        val fraction = 1f / options.size.coerceAtLeast(1)
        Row(Modifier.fillMaxWidth()) {
            options.forEachIndexed { i, label ->
                val active = i == selectedIndex
                Pressable(
                    onClick = { if (enabled) onSelect(i) },
                    enabled = enabled,
                    role = Role.Tab,
                    stateDescription = if (active) "已选中" else "未选中",
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (active) c.selected else Color.Transparent),
                ) {
                    Box(Modifier.fillMaxWidth().heightIn(min = 40.dp), contentAlignment = Alignment.Center) {
                        Text(
                            label,
                            style = WispType.label.copy(fontSize = 14.8.sp),
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            color = c.ink,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        // A 1px measure keeps the fraction referenced for future animated segments.
        if (fraction < 0f) Spacer(Modifier.width(0.dp))
    }
}

/** Section label outside panels. */
@Composable
fun GroupTitle(text: String, modifier: Modifier = Modifier) {
    val c = LocalWispColors.current
    val pad = LocalPageHorizontalPadding.current
    Text(
        text,
        style = WispType.groupLabel,
        color = c.mid,
        modifier = modifier.padding(start = pad, end = pad, top = 18.dp, bottom = 9.dp),
    )
}

/** Small trailing toggle row. */
@Composable
fun ToggleRow(
    title: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    subtitle: String? = null,
    enabled: Boolean = true,
) {
    val c = LocalWispColors.current
    val pad = LocalPageHorizontalPadding.current
    Pressable(
        onClick = { if (enabled) onChange(!checked) },
        enabled = enabled,
        role = Role.Switch,
        stateDescription = if (checked) "已开启" else "已关闭",
        modifier = Modifier.fillMaxWidth().heightIn(min = 57.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 57.dp).padding(horizontal = pad, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GrowText(title = title, subtitle = subtitle, modifier = Modifier.weight(1f), titleStyle = WispType.body)
            Spacer(Modifier.width(12.dp))
            WispToggle(checked = checked, enabled = enabled)
        }
    }
}

@Composable
fun SmallSpinner(color: Color = LocalWispColors.current.accent, modifier: Modifier = Modifier, size: androidx.compose.ui.unit.Dp = 16.dp) {
    androidx.compose.material3.CircularProgressIndicator(
        modifier = modifier.size(size),
        color = color,
        strokeWidth = 2.dp,
        trackColor = Color.Transparent,
    )
}

/** Warning / degradation row inside a panel: amber text with one clear action. */
@Composable
fun IssueRow(
    text: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    busy: Boolean = false,
) {
    val c = LocalWispColors.current
    val pad = LocalPageHorizontalPadding.current
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = pad, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = WispType.label, color = c.warn, modifier = Modifier.weight(1f))
        if (actionLabel != null && onAction != null) {
            RowAction(actionLabel, onAction, busy = busy, enabled = !busy)
        }
    }
}

/** Primary filled action (blue). */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    busy: Boolean = false,
) {
    val c = LocalWispColors.current
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (enabled) c.toggleOn else c.toggleTrack)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled && !busy,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            if (busy) {
                SmallSpinner(color = c.onAccent, modifier = Modifier.padding(end = 8.dp), size = 18.dp)
            }
            Text(text, style = WispType.bodyStrong, fontWeight = FontWeight.SemiBold, color = c.onAccent, textAlign = TextAlign.Center)
        }
    }
}

@Composable
fun LaterButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = LocalWispColors.current
    Pressable(onClick = onClick, modifier = modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
            Text(text, style = WispType.bodyStrong, color = c.accent, textAlign = TextAlign.Center)
        }
    }
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier, color: Color = LocalWispColors.current.mid) {
    val pad = LocalPageHorizontalPadding.current
    Text(
        text,
        style = WispType.label,
        color = color,
        lineHeight = 24.sp,
        modifier = modifier.padding(horizontal = pad, vertical = 6.dp),
    )
}

/** Simple confirmation dialog for destructive or sensitive actions. */
@Composable
fun WispAlert(
    title: String,
    message: String,
    confirmText: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissText: String = "取消",
    danger: Boolean = false,
) {
    val c = LocalWispColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.panel,
        titleContentColor = c.ink,
        textContentColor = c.mid,
        shape = RoundedCornerShape(21.dp),
        title = { Text(title, style = WispType.sheetTitle, color = c.ink) },
        text = { Text(message, style = WispType.label, color = c.mid, lineHeight = 22.sp) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(confirmText, color = if (danger) c.red else c.accent, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(dismissText, color = c.mid) }
        },
    )
}

fun formatTime(ms: Long): String {
    val d = java.util.Date(ms)
    return java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US).format(d)
}

/**
 * Legacy grouped panel kept only while the remaining pages migrate to the v0.2 layout.
 * Renders with the same tokens as [Panel]; removed once every page uses the new rows.
 */
@Composable
fun SectionCard(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    val c = LocalWispColors.current
    val pad = LocalPageHorizontalPadding.current
    if (!title.isNullOrBlank()) {
        Text(
            title,
            style = WispType.groupLabel,
            color = c.mid,
            modifier = Modifier.padding(start = pad, end = pad, top = 16.dp, bottom = 8.dp),
        )
    }
    Panel(padding = PaddingValues(horizontal = 0.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = pad, vertical = 12.dp), content = content)
    }
}

/** Legacy two-column info line; subordinate text stays muted (PRD §3.4). */
@Composable
fun InfoRow(label: String, value: String, mono: Boolean = false) {
    val c = LocalWispColors.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = WispType.label, color = c.mid, modifier = Modifier.weight(1f))
        Text(
            value,
            style = if (mono) WispType.mono else WispType.value,
            color = c.ink,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1.4f),
        )
    }
}

/** Localized right-to-left safety: phone UI is always LTR in Chinese. */
@Composable
fun LockLtr(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr, content = content)
}
