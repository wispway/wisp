package com.wisp.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wisp.app.AppGraph
import com.wisp.app.WispApplication
import com.wisp.app.ui.glass.liquidGlass

@Composable
fun rememberGraph(): AppGraph {
    val context = LocalContext.current
    return remember(context) { (context.applicationContext as WispApplication).graph }
}

val LocalPageHorizontalPadding = staticCompositionLocalOf { 20.dp }

/** Shared list row minimum height so rows, toggles and sheet rows sit on one rhythm. */
val WispRowMinHeight = 56.dp
val LocalScrollToTop = staticCompositionLocalOf { {} }

/** A bottom sheet route. [id] is stable for keying; [sheet] draws the content. */
@Immutable
data class SheetSpec(
    val id: String,
    val scrollsOwnContent: Boolean = false,
    val sheet: @Composable (SheetController) -> Unit,
)

class SheetController(private val stack: MutableList<SheetSpec>, private val onChange: () -> Unit) {
    fun open(spec: SheetSpec) {
        if (stack.lastOrNull()?.id == spec.id) return
        stack.add(spec)
        onChange()
    }

    fun replace(spec: SheetSpec) {
        if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
        stack.add(spec)
        onChange()
    }

    fun closeToPage() {
        stack.clear()
        onChange()
    }

    fun closeIfTop(id: String) {
        if (stack.lastOrNull()?.id == id) close()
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
    contentPadding: PaddingValues = PaddingValues(bottom = 118.dp),
    scrollState: androidx.compose.foundation.ScrollState = rememberScrollState(),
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
                .verticalScroll(scrollState)
                .navigationBarsPadding()
                .padding(contentPadding)
                .padding(horizontal = pad),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 54.dp)
                    .padding(top = 14.dp, bottom = 6.dp),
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
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

/** Soft two-corner blue glow used only behind the home page. */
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

/** Solid content panel; lists and body text stay crisp on opaque surfaces (PRD §3.4/§3.6). */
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
            .padding(padding)
            .border(1.dp, c.edge, shape),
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

/**
 * 48dp+ touch target with a bounded graphicsLayer press response (scale/dim only, never layout size).
 * Pure draw transforms cannot produce negative spacing during rapid reversals or at 0x animations.
 */
@Composable
fun Pressable(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    role: Role = Role.Button,
    stateDescription: String? = null,
    checked: Boolean? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier.pressFeedback(onClick, enabled, role, stateDescription, checked), content = content)
}

@Composable
internal fun Modifier.pressFeedback(
    onClick: () -> Unit,
    enabled: Boolean = true,
    role: Role = Role.Button,
    stateDescription: String? = null,
    checked: Boolean? = null,
): Modifier {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val anims = LocalWispAnimationsEnabled.current
    val scale by animateFloatAsState(
        if (pressed && enabled) 0.976f else 1f,
        animationSpec = wispSpringSpec(anims, stiffness = 680f, dampingRatio = 0.9f),
        label = "pressScale",
    )
    val alpha by animateFloatAsState(
        if (pressed && enabled) 0.8f else 1f,
        animationSpec = wispSpringSpec(anims, stiffness = 760f, dampingRatio = 1f),
        label = "pressAlpha",
    )
    val action = if (checked == null) {
        Modifier.clickable(interactionSource = interaction, indication = null, enabled = enabled, role = role, onClick = onClick)
    } else {
        Modifier.toggleable(checked, interaction, indication = null, enabled = enabled, role = role) { onClick() }
    }
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
        this.alpha = alpha
    }.then(action).then(
        if (stateDescription != null) Modifier.semantics { this.stateDescription = stateDescription } else Modifier,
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

/** Leave room for the label and disclosure mark even on narrow screens. */
@Composable
internal fun rowValueWidth() = (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp * 0.43f).dp
    .coerceAtMost(190.dp)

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
    val base = modifier.fillMaxWidth().heightIn(min = WispRowMinHeight)
    val rowModifier = if (onClick != null) base.pressFeedback(onClick, enabled) else base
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
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = rowValueWidth()),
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
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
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
        checked = checked,
        stateDescription = status,
        modifier = modifier
            .heightIn(min = 48.dp)
            .semantics { this.role = Role.Switch },
    ) {
        // Solid capsule: glass is reserved for overlays (sheets) and bottom navigation (PRD §3.8 C).
        val capsuleMod = Modifier
            .background(if (checked) c.focus else c.panel, RoundedCornerShape(25.dp))
            .border(1.dp, c.edge, RoundedCornerShape(25.dp))
        Row(
            modifier = Modifier
                .heightIn(min = 48.dp)
                .then(capsuleMod)
                .padding(start = 13.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                status,
                style = WispType.label,
                fontWeight = FontWeight.SemiBold,
                color = if (checked) c.accent else c.ink,
                maxLines = 1,
                modifier = Modifier.padding(end = 10.dp),
            )
            WispToggle(checked = checked)
        }
    }
}

@Composable
fun WispToggle(checked: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = LocalWispColors.current
    val animated by animateFloatAsState(
        if (checked) 1f else 0f,
        animationSpec = wispSpringSpec(LocalWispAnimationsEnabled.current, stiffness = 700f, dampingRatio = 1f),
        label = "toggle",
    )
    // A spring can overshoot on reversal. Move the thumb without changing its measured size.
    val progress = animated.coerceIn(0f, 1f)
    val track = lerpColor(c.toggleTrack, c.toggleOn, progress)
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
                .offset(x = 20.dp * progress)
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

/** Compact selection chip used for filters and option sets. */
@Composable
fun ChoiceChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val c = LocalWispColors.current
    Pressable(
        onClick = onClick,
        enabled = enabled,
        role = Role.RadioButton,
        stateDescription = if (selected) "已选中" else "未选中",
        modifier = modifier
            .heightIn(min = 36.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(if (selected) c.focus else c.track),
    ) {
        Row(
            modifier = Modifier.heightIn(min = 36.dp).padding(horizontal = 14.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            Text(
                text,
                style = WispType.label,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) c.accent else c.ink,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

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
            .clip(RoundedCornerShape(14.dp))
            .background(c.track)
            .padding(3.dp),
    ) {
            val count = options.size.coerceAtLeast(1)
        val boundedIndex = selectedIndex.coerceIn(0, count - 1)
        val indexAnim by animateFloatAsState(
            boundedIndex.toFloat(),
            animationSpec = wispSpringSpec(LocalWispAnimationsEnabled.current, stiffness = 620f, dampingRatio = 0.86f),
            label = "segmentIndex",
        )
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val cellWidth = maxWidth / count
            Box(
                Modifier
                    .width(cellWidth)
                    .heightIn(min = 40.dp)
                    .graphicsLayer {
                        translationX = indexAnim.coerceIn(0f, (count - 1).toFloat()) * size.width
                    }
                    .shadow(3.dp, RoundedCornerShape(10.dp))
                    .clip(RoundedCornerShape(10.dp))
                    .background(c.selected),
            )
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
                            .heightIn(min = 40.dp),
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
        }
    }
}

/** Section label outside panels; padding parameters compose cleanly instead of stacking with modifiers. */
@Composable
fun GroupTitle(
    text: String,
    modifier: Modifier = Modifier,
    horizontal: Dp = LocalPageHorizontalPadding.current,
    top: Dp = 18.dp,
    bottom: Dp = 9.dp,
) {
    val c = LocalWispColors.current
    Text(
        text,
        style = WispType.groupLabel,
        color = c.mid,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.padding(start = horizontal, end = horizontal, top = top, bottom = bottom),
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
        checked = checked,
        stateDescription = if (checked) "已开启" else "已关闭",
        modifier = Modifier.fillMaxWidth().heightIn(min = WispRowMinHeight),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = WispRowMinHeight).padding(horizontal = pad, vertical = 12.dp),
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
fun LockLtr(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr, content = content)
}
