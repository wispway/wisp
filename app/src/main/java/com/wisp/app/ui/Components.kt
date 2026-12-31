package com.wisp.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import com.wisp.app.ui.glass.LiquidGlassStyle
import com.wisp.app.ui.glass.WispGlassState
import com.wisp.app.ui.glass.liquidGlass
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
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
import androidx.compose.ui.unit.Dp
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

/** Precision iOS inset-grouped horizontal margin (16dp gives crisp breathing room & wider labels). */
val LocalPageHorizontalPadding = staticCompositionLocalOf { 16.dp }

/** Shared list row minimum height so rows, toggles and sheet rows sit on one crisp rhythm (>= 48dp). */
val WispRowMinHeight = 52.dp
val LocalScrollToTop = staticCompositionLocalOf { {} }
/** True inside the 4 root tabs when the docked solid bottom navigation bar owns the bottom inset. */
val LocalHasDockedBottomBar = staticCompositionLocalOf { false }

/** A bottom sheet route. [id] is stable for keying; [sheet] draws the content. */
@Immutable
data class SheetSpec(
    val id: String,
    val scrollsOwnContent: Boolean = false,
    val sheet: @Composable (SheetController) -> Unit,
)

class SheetController(
    private val stack: MutableList<SheetSpec>,
    private val onChange: () -> Unit,
    private val onCloseWhenEmpty: (() -> Unit)? = null,
) {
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

    fun closeIfTop(id: String) {
        if (stack.lastOrNull()?.id == id) close()
    }

    fun close() {
        if (stack.isNotEmpty()) {
            stack.removeAt(stack.lastIndex)
            onChange()
        } else {
            onCloseWhenEmpty?.invoke()
        }
    }

    fun closeToPage() {
        stack.clear()
        onChange()
    }

    fun popToBottom() {
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
        onChange()
    }
}

/** Full-screen page with one large title and necessary actions (PRD §3.4). */
@Composable
fun WispPage(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    actions: (@Composable RowScope.() -> Unit)? = null,
    backgroundTint: Boolean = false,
    atmosphere: AtmosphereState? = null,
    contentPadding: PaddingValues = PaddingValues(bottom = 24.dp),
    scrollState: androidx.compose.foundation.ScrollState = rememberScrollState(),
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalWispColors.current
    val pad = LocalPageHorizontalPadding.current
    val hasDockedBar = LocalHasDockedBottomBar.current
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(c.paper),
    ) {
        if (atmosphere != null) {
            AmbientAtmosphereBackdrop(state = atmosphere)
        } else if (backgroundTint) {
            Box(Modifier.fillMaxSize().statusBarsPadding()) { PageTint() }
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .verticalScroll(scrollState)
                .then(if (hasDockedBar) Modifier else Modifier.navigationBarsPadding())
                .padding(contentPadding)
                .padding(horizontal = pad),
        ) {
            if (title.isNotEmpty() || onBack != null || actions != null) {
                PageTitleBar(title = title, onBack = onBack, actions = actions)
                Spacer(Modifier.height(10.dp))
            }
            content()
        }
    }
}

/** Virtualized LazyColumn version of [WispPage] for large connection/log feeds (v0.8.0 perf). */
@Composable
fun WispLazyPage(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    actions: (@Composable RowScope.() -> Unit)? = null,
    listState: LazyListState = rememberLazyListState(),
    content: LazyListScope.() -> Unit,
) {
    val c = LocalWispColors.current
    val pad = LocalPageHorizontalPadding.current
    val hasDockedBar = LocalHasDockedBottomBar.current
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(c.paper),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .then(if (hasDockedBar) Modifier else Modifier.navigationBarsPadding()),
            contentPadding = PaddingValues(start = pad, end = pad, bottom = 24.dp),
        ) {
            item(key = "__wisp_page_title__") {
                Column(Modifier.fillMaxWidth()) {
                    PageTitleBar(title = title, onBack = onBack, actions = actions)
                    Spacer(Modifier.height(10.dp))
                }
            }
            content()
        }
    }
}

@Composable
internal fun PageTitleBar(
    title: String,
    onBack: (() -> Unit)? = null,
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    val c = LocalWispColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .padding(top = 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f, fill = false),
        ) {
            if (onBack != null) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(c.tile)
                        .border(0.5.dp, c.cardBorder, CircleShape)
                        .rowPressFeedback(onClick = onBack, role = Role.Button, stateDescription = AppLang.tr("返回", "Back")),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(WispIcons.Back, contentDescription = AppLang.tr("返回", "Back"), tint = c.ink, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(10.dp))
            }
            Text(
                title,
                style = WispType.title,
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
        if (actions != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 8.dp),
                content = actions,
            )
        }
    }
}

/** Subtle top-header atmospheric wash used only behind the home page. */
@Composable
private fun PageTint() {
    val c = LocalWispColors.current
    androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        drawRect(
            brush = androidx.compose.ui.graphics.Brush.radialGradient(
                colors = listOf(c.tintA, Color.Transparent),
                center = androidx.compose.ui.geometry.Offset(w * 0.88f, h * 0.04f),
                radius = maxOf(w * 0.95f, h * 0.34f),
            ),
        )
        drawRect(
            brush = androidx.compose.ui.graphics.Brush.radialGradient(
                colors = listOf(c.tintB, Color.Transparent),
                center = androidx.compose.ui.geometry.Offset(w * 0.14f, h * 0.12f),
                radius = maxOf(w * 0.72f, h * 0.26f),
            ),
        )
    }
}

/**
 * Solid inset-grouped surface (v1.1.0 unified 18dp geometry):
 * Crisp contrast against cool alabaster / pure OLED black with a whisper 0.5dp perimeter.
 */
@Composable
fun Panel(
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(horizontal = LocalPageHorizontalPadding.current),
    shape: RoundedCornerShape = RoundedCornerShape(20.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalWispColors.current
    val fill = LocalPanelColor.current ?: c.panel
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(padding)
            .border(0.5.dp, c.cardBorder, shape),
        color = fill,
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
            .height(0.5.dp)
            .background(c.edge),
    )
}

/** True 0.5dp hairline between rows inside a panel. */
@Composable
fun RowDivider(modifier: Modifier = Modifier, indent: Dp = 0.dp) {
    val c = LocalWispColors.current
    Box(
        modifier
            .fillMaxWidth()
            .padding(start = indent)
            .height(0.5.dp)
            .background(c.edge),
    )
}

/** Precision iOS-style hairline aligned to text axis on the left and flush to the right edge. */
@Composable
fun InsetDivider(start: Dp = 16.dp) {
    val c = LocalWispColors.current
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = start)
            .height(0.5.dp)
            .background(c.edge),
    )
}

/**
 * Virtualized inset-grouped row helper (v0.8.0 / v0.9.0): draws exact 16dp outer corners on
 * first/last LazyColumn items with a continuous 0.5dp perimeter and zero seam between neighbors.
 */
@Composable
fun GroupedCardRow(
    index: Int,
    count: Int,
    modifier: Modifier = Modifier,
    dividerStart: Dp = 16.dp,
    content: @Composable () -> Unit,
) {
    val c = LocalWispColors.current
    val fill = LocalPanelColor.current ?: c.panel
    val topR = if (index == 0) 20.dp else 0.dp
    val botR = if (index == count - 1) 20.dp else 0.dp
    val shape = RoundedCornerShape(topStart = topR, topEnd = topR, bottomStart = botR, bottomEnd = botR)
    val borderColor = c.cardBorder
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(fill)
            .drawWithContent {
                drawContent()
                val stroke = 0.5.dp.toPx()
                val r = 20.dp.toPx()
                val half = stroke / 2f
                if (count == 1) {
                    drawRoundRect(
                        color = borderColor,
                        topLeft = Offset(half, half),
                        size = Size(size.width - stroke, size.height - stroke),
                        cornerRadius = CornerRadius(r, r),
                        style = Stroke(width = stroke),
                    )
                } else {
                    val topY = if (index == 0) r else 0f
                    val botY = if (index == count - 1) size.height - r else size.height
                    drawLine(borderColor, Offset(half, topY), Offset(half, botY), strokeWidth = stroke)
                    drawLine(borderColor, Offset(size.width - half, topY), Offset(size.width - half, botY), strokeWidth = stroke)
                    if (index == 0) {
                        drawLine(borderColor, Offset(r, half), Offset(size.width - r, half), strokeWidth = stroke)
                        drawArc(borderColor, 180f, 90f, false, Offset(half, half), Size(r * 2f, r * 2f), style = Stroke(stroke))
                        drawArc(borderColor, 270f, 90f, false, Offset(size.width - r * 2f - half, half), Size(r * 2f, r * 2f), style = Stroke(stroke))
                    }
                    if (index == count - 1) {
                        drawLine(borderColor, Offset(r, size.height - half), Offset(size.width - r, size.height - half), strokeWidth = stroke)
                        drawArc(borderColor, 90f, 90f, false, Offset(half, size.height - r * 2f - half), Size(r * 2f, r * 2f), style = Stroke(stroke))
                        drawArc(borderColor, 0f, 90f, false, Offset(size.width - r * 2f - half, size.height - r * 2f - half), Size(r * 2f, r * 2f), style = Stroke(stroke))
                    }
                }
            },
    ) {
        if (index > 0) InsetDivider(dividerStart)
        content()
    }
}

/** Unified restrained empty-state row inside panels and sheets (v0.9.0). */
@Composable
fun WispEmptyRow(
    text: String,
    modifier: Modifier = Modifier,
) {
    val c = LocalWispColors.current
    Text(
        text = text,
        style = WispType.label,
        color = c.mid,
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp),
    )
}

/** Unified restrained loading row inside panels and sheets (v0.9.0). */
@Composable
fun WispLoadingRow(
    text: String,
    modifier: Modifier = Modifier,
) {
    val c = LocalWispColors.current
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SmallSpinner(size = 16.dp)
        Spacer(Modifier.width(10.dp))
        Text(text, style = WispType.label, color = c.mid)
    }
}

/** Unified inline error strip with optional action (v0.9.0). */
@Composable
fun WispInlineError(
    text: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val c = LocalWispColors.current
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.redBg)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(tone = StatusTone.DANGER, size = 6.dp)
        Spacer(Modifier.width(9.dp))
        Text(text, style = WispType.label, color = c.red, modifier = Modifier.weight(1f))
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.width(8.dp))
            RowAction(actionLabel, onAction, color = c.red)
        }
    }
}

/**
 * Tactile scale feedback for standalone pill buttons, switches and chips.
 * Never used for inset-grouped list rows (which use [rowPressFeedback] for calm native highlight).
 */
@Composable
fun Pressable(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    role: Role = Role.Button,
    stateDescription: String? = null,
    checked: Boolean? = null,
    onLongClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier.pressFeedback(onClick, enabled, role, stateDescription, checked, onLongClick), content = content)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Modifier.pressFeedback(
    onClick: () -> Unit,
    enabled: Boolean = true,
    role: Role = Role.Button,
    stateDescription: String? = null,
    checked: Boolean? = null,
    onLongClick: (() -> Unit)? = null,
): Modifier {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val anims = LocalWispAnimationsEnabled.current
    val scale by animateFloatAsState(
        if (pressed && enabled) 0.978f else 1f,
        animationSpec = wispSpringSpec(anims, stiffness = 700f, dampingRatio = 0.92f),
        label = "pressScale",
    )
    val alpha by animateFloatAsState(
        if (pressed && enabled) 0.84f else 1f,
        animationSpec = wispSpringSpec(anims, stiffness = 780f, dampingRatio = 1f),
        label = "pressAlpha",
    )
    val action = when {
        checked != null -> Modifier.toggleable(checked, interaction, indication = null, enabled = enabled, role = role) { onClick() }
        onLongClick != null -> Modifier.combinedClickable(
            interactionSource = interaction,
            indication = null,
            enabled = enabled,
            role = role,
            onLongClick = onLongClick,
            onClick = onClick,
        )
        else -> Modifier.clickable(interactionSource = interaction, indication = null, enabled = enabled, role = role, onClick = onClick)
    }
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
        this.alpha = alpha
    }.then(action).then(
        if (stateDescription != null) Modifier.semantics { this.stateDescription = stateDescription } else Modifier,
    )
}

/**
 * Calm native table-row highlight (Surge / Shadowrocket / iOS HIG):
 * Pressing fills with a soft surface highlight without shrinking or shifting row typography.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Modifier.rowPressFeedback(
    onClick: () -> Unit,
    enabled: Boolean = true,
    role: Role = Role.Button,
    stateDescription: String? = null,
    checked: Boolean? = null,
    onLongClick: (() -> Unit)? = null,
): Modifier {
    val c = LocalWispColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val anims = LocalWispAnimationsEnabled.current
    val bg by animateColorAsState(
        targetValue = if (pressed && enabled) c.press else Color.Transparent,
        animationSpec = tween(durationMillis = if (!anims) 0 else if (pressed) 45 else 150),
        label = "rowPressBg",
    )
    val action = when {
        checked != null -> Modifier.toggleable(checked, interaction, indication = null, enabled = enabled, role = role) { onClick() }
        onLongClick != null -> Modifier.combinedClickable(
            interactionSource = interaction,
            indication = null,
            enabled = enabled,
            role = role,
            onLongClick = onLongClick,
            onClick = onClick,
        )
        else -> Modifier.clickable(interactionSource = interaction, indication = null, enabled = enabled, role = role, onClick = onClick)
    }
    return background(bg).then(action).then(
        if (stateDescription != null) Modifier.semantics { this.stateDescription = stateDescription } else Modifier,
    )
}

/** Clean bare precision symbol aligned on a 24dp optical lane (Shadowrocket / Surge clarity). */
@Composable
fun RowSymbol(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    tint: Color = LocalWispColors.current.accent,
) {
    Box(
        modifier = modifier.size(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
    }
}

/** Monochrome squircle icon anchor reserved for standalone status / alert accents. */
@Composable
fun RowIconBadge(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    tint: Color = LocalWispColors.current.accent,
    containerColor: Color = LocalWispColors.current.focus,
    size: Dp = 26.dp,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(8.dp))
            .background(containerColor),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(15.dp))
    }
}

/** Semantic tones calibrated to Surge 6 craft: brand blue, restrained emerald, amber, red, neutral. */
enum class StatusTone { ACCENT, SUCCESS, NEUTRAL, WARN, DANGER }

@Composable
fun StatusPill(
    text: String,
    tone: StatusTone,
    modifier: Modifier = Modifier,
) {
    val c = LocalWispColors.current
    val (bg, fg) = when (tone) {
        StatusTone.ACCENT -> c.focus to c.accent
        StatusTone.SUCCESS -> c.successBg to c.success
        StatusTone.NEUTRAL -> c.neutralBg to c.mid
        StatusTone.WARN -> c.warnBg to c.warn
        StatusTone.DANGER -> c.redBg to c.red
    }
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(bg)
            .padding(horizontal = 8.dp, vertical = 2.5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = WispType.badge, color = fg, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun StatusDot(
    tone: StatusTone,
    modifier: Modifier = Modifier,
    size: Dp = 6.dp,
) {
    val c = LocalWispColors.current
    val color = when (tone) {
        StatusTone.ACCENT -> c.accent
        StatusTone.SUCCESS -> c.success
        StatusTone.NEUTRAL -> c.quiet
        StatusTone.WARN -> c.warn
        StatusTone.DANGER -> c.red
    }
    Box(modifier = modifier.size(size).clip(CircleShape).background(color))
}

/** Clean top-right live status capsule (lightweight tonal surface without per-frame offscreen capture). */
@Composable
fun GlassStatusCapsule(
    text: String,
    tone: StatusTone,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalWispColors.current
    val shape = CircleShape
    val bg = when (tone) {
        StatusTone.SUCCESS -> c.successBg
        StatusTone.ACCENT -> c.focus
        StatusTone.WARN -> c.warnBg
        StatusTone.DANGER -> c.redBg
        StatusTone.NEUTRAL -> c.panel
    }
    val fg = when (tone) {
        StatusTone.SUCCESS -> c.success
        StatusTone.ACCENT -> c.accent
        StatusTone.WARN -> c.warn
        StatusTone.DANGER -> c.red
        StatusTone.NEUTRAL -> c.mid
    }
    Pressable(
        onClick = onClick,
        role = Role.Button,
        stateDescription = text,
        modifier = modifier.heightIn(min = 38.dp),
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 34.dp)
                .clip(shape)
                .background(bg)
                .border(0.6.dp, fg.copy(alpha = 0.24f), shape)
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusDot(tone = tone, size = 7.dp)
            Spacer(Modifier.width(7.dp))
            Text(text, style = WispType.label.copy(fontWeight = FontWeight.SemiBold), color = fg, maxLines = 1, softWrap = false)
        }
    }
}

/** Compact recessed search field replacing clunky Material 3 OutlinedTextField across pages/sheets. */
@Composable
fun WispSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    val c = LocalWispColors.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(42.dp)
            .clip(shape)
            .background(c.fieldBg)
            .then(if (focused) Modifier.border(1.dp, c.accent.copy(alpha = 0.65f), shape) else Modifier)
            .padding(start = 12.dp, end = if (value.isNotEmpty()) 4.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(WispIcons.Search, contentDescription = null, tint = c.quiet, modifier = Modifier.size(17.dp))
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text(placeholder, style = WispType.label, color = c.quiet, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                interactionSource = interaction,
                textStyle = WispType.label.copy(color = c.ink),
                cursorBrush = SolidColor(c.accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (value.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = { onValueChange("") },
                    )
                    .semantics { contentDescription = AppLang.tr("清除搜索", "Clear search") },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(18.dp).clip(CircleShape).background(c.quiet.copy(alpha = 0.28f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(WispIcons.Close, contentDescription = null, tint = c.ink, modifier = Modifier.size(11.dp))
                }
            }
        }
    }
}

/** Compact recessed single- or multi-line input field consistent with Wisp's design language. */
@Composable
fun WispTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    label: String? = null,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else 6,
    visualTransformation: androidx.compose.ui.text.input.VisualTransformation = androidx.compose.ui.text.input.VisualTransformation.None,
) {
    val c = LocalWispColors.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(12.dp)
    Column(modifier = modifier.fillMaxWidth()) {
        if (!label.isNullOrBlank()) {
            Text(
                label,
                style = WispType.caption.copy(fontSize = 12.sp, lineHeight = 16.sp),
                color = if (focused) c.accent else c.mid,
                modifier = Modifier.padding(start = 2.dp, bottom = 5.dp),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = if (singleLine) 42.dp else 64.dp)
                .clip(shape)
                .background(c.fieldBg)
                .then(if (focused) Modifier.border(1.dp, c.accent.copy(alpha = 0.7f), shape) else Modifier)
                .padding(horizontal = 13.dp, vertical = 10.dp),
            contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart,
        ) {
            if (value.isEmpty()) {
                Text(
                    placeholder,
                    style = WispType.label.copy(fontSize = 13.5.sp, lineHeight = 19.sp),
                    color = c.quiet,
                    maxLines = if (singleLine) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = singleLine,
                minLines = minLines,
                maxLines = maxLines,
                interactionSource = interaction,
                visualTransformation = visualTransformation,
                textStyle = WispType.value.copy(fontSize = 14.sp, lineHeight = 20.sp, color = c.ink),
                cursorBrush = SolidColor(c.accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** Title + subtitle text block used in every row. */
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
            Spacer(Modifier.height(2.dp))
            Text(subtitle, style = WispType.caption, color = subtitleColor, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Leave room for the label and disclosure mark even on narrow screens. */
@Composable
internal fun rowValueWidth() = (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp * 0.44f).dp
    .coerceAtMost(195.dp)

/** Standard row: optional monochrome leading icon, title/subtitle, trailing value/slot and sleek chevron. */
@Composable
fun WispRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    value: String? = null,
    valueColor: Color = LocalWispColors.current.mid,
    titleColor: Color = LocalWispColors.current.ink,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    chevron: Boolean = true,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    val c = LocalWispColors.current
    val pad = LocalPageHorizontalPadding.current
    val base = modifier.fillMaxWidth().heightIn(min = WispRowMinHeight)
    val rowModifier = if (onClick != null) base.rowPressFeedback(onClick, enabled) else base
    Row(
        modifier = rowModifier.padding(horizontal = pad, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(12.dp))
        }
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
            Spacer(Modifier.width(4.dp))
            Chevron()
        }
    }
}

/** Quiet, refined 15dp disclosure chevron (never visually competes with row text). */
@Composable
fun Chevron() {
    Icon(
        WispIcons.Right,
        contentDescription = null,
        tint = LocalWispColors.current.quiet.copy(alpha = 0.56f),
        modifier = Modifier.size(15.dp),
    )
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
        modifier = modifier.heightIn(min = 44.dp),
    ) {
        Row(
            modifier = Modifier.heightIn(min = 44.dp).padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (busy) {
                SmallSpinner(color = color, modifier = Modifier.padding(end = 6.dp))
            }
            Text(
                text,
                style = WispType.value,
                fontWeight = FontWeight.Medium,
                color = if (enabled) color else color.copy(alpha = 0.42f),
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
            .size(44.dp)
            .semantics { contentDescription = label },
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        }
    }
}

/** Title-right connection switch: subtle status dot + label + sleek toggle capsule. */
@Composable
fun PowerToggle(
    status: String,
    checked: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tone: StatusTone = if (checked) StatusTone.ACCENT else StatusTone.NEUTRAL,
) {
    val c = LocalWispColors.current
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val bg = when (tone) {
        StatusTone.ACCENT -> c.focus
        StatusTone.SUCCESS -> c.successBg
        StatusTone.WARN -> c.warnBg
        StatusTone.DANGER -> c.redBg
        StatusTone.NEUTRAL -> c.panel
    }
    val fg = when (tone) {
        StatusTone.ACCENT -> c.accent
        StatusTone.SUCCESS -> c.success
        StatusTone.WARN -> c.warn
        StatusTone.DANGER -> c.red
        StatusTone.NEUTRAL -> c.ink
    }
    val border = when (tone) {
        StatusTone.ACCENT -> c.accent.copy(alpha = 0.24f)
        StatusTone.SUCCESS -> c.success.copy(alpha = 0.28f)
        StatusTone.WARN -> c.warn.copy(alpha = 0.28f)
        StatusTone.DANGER -> c.red.copy(alpha = 0.28f)
        StatusTone.NEUTRAL -> c.cardBorder
    }
    Pressable(
        onClick = {
            haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
            onClick()
        },
        enabled = enabled,
        role = Role.Switch,
        checked = checked,
        stateDescription = status,
        modifier = modifier
            .heightIn(min = 44.dp)
            .semantics { this.role = Role.Switch },
    ) {
        val capsuleShape = RoundedCornerShape(22.dp)
        Row(
            modifier = Modifier
                .heightIn(min = 40.dp)
                .clip(capsuleShape)
                .background(bg)
                .border(0.5.dp, border, capsuleShape)
                .padding(start = 11.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusDot(tone = tone, size = 6.dp)
            Spacer(Modifier.width(7.dp))
            Text(
                status,
                style = WispType.label,
                fontWeight = FontWeight.SemiBold,
                color = fg,
                maxLines = 1,
                modifier = Modifier.padding(end = 9.dp),
            )
            WispToggle(checked = checked)
        }
    }
}

@Composable
fun WispToggle(
    checked: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    large: Boolean = false,
) {
    val c = LocalWispColors.current
    val animated by animateFloatAsState(
        if (checked) 1f else 0f,
        animationSpec = wispSpringSpec(LocalWispAnimationsEnabled.current, stiffness = 700f, dampingRatio = 1f),
        label = "toggle",
    )
    val progress = animated.coerceIn(0f, 1f)
    val track = lerpColor(c.toggleTrack, c.toggleOn, progress)
    val trackW = if (large) 54.dp else 46.dp
    val trackH = if (large) 32.dp else 27.dp
    val pad = if (large) 3.dp else 2.5.dp
    val knob = if (large) 26.dp else 22.dp
    val travel = trackW - knob - pad * 2
    Box(
        modifier = modifier
            .width(trackW)
            .height(trackH)
            .clip(CircleShape)
            .background(if (enabled) track else track.copy(alpha = 0.5f))
            .padding(pad),
    ) {
        Box(
            Modifier
                .offset(x = travel * progress)
                .size(knob)
                .clip(CircleShape)
                .background(Color.White)
                .border(0.4.dp, Color.Black.copy(alpha = 0.06f), CircleShape),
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
    val shape = RoundedCornerShape(16.dp)
    Pressable(
        onClick = onClick,
        enabled = enabled,
        role = Role.RadioButton,
        stateDescription = if (selected) "已选中" else "未选中",
        modifier = modifier
            .heightIn(min = 34.dp)
            .clip(shape)
            .background(if (selected) c.focus else c.track)
            .then(if (selected) Modifier.border(0.5.dp, c.accent.copy(alpha = 0.25f), shape) else Modifier),
    ) {
        Row(
            modifier = Modifier.heightIn(min = 34.dp).padding(horizontal = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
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

/** Crisp iOS-style segmented control with smooth sliding pill and hairline rim (no muddy drop shadow). */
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
            .clip(RoundedCornerShape(11.dp))
            .background(c.track)
            .padding(2.5.dp),
    ) {
        val count = options.size.coerceAtLeast(1)
        val boundedIndex = selectedIndex.coerceIn(0, count - 1)
        val indexAnim by animateFloatAsState(
            boundedIndex.toFloat(),
            animationSpec = wispSpringSpec(LocalWispAnimationsEnabled.current, stiffness = 620f, dampingRatio = 0.88f),
            label = "segmentIndex",
        )
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val cellWidth = maxWidth / count
            val pillShape = RoundedCornerShape(8.5.dp)
            Box(
                Modifier
                    .width(cellWidth)
                    .heightIn(min = 34.dp)
                    .graphicsLayer {
                        translationX = indexAnim.coerceIn(0f, (count - 1).toFloat()) * size.width
                    }
                    .clip(pillShape)
                    .background(c.selected)
                    .border(0.5.dp, c.cardBorder, pillShape),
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
                            .heightIn(min = 34.dp),
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 34.dp)
                                .padding(horizontal = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                label,
                                style = if (count >= 4) WispType.label.copy(fontSize = 12.5.sp) else WispType.label,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (active) c.ink else c.mid,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Section label outside panels. */
@Composable
fun GroupTitle(
    text: String,
    modifier: Modifier = Modifier,
    horizontal: Dp = 4.dp,
    top: Dp = 16.dp,
    bottom: Dp = 7.dp,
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

/** Small trailing toggle row with calm native highlight. */
@Composable
fun ToggleRow(
    title: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
) {
    val pad = LocalPageHorizontalPadding.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = WispRowMinHeight)
            .rowPressFeedback(
                onClick = { if (enabled) onChange(!checked) },
                enabled = enabled,
                role = Role.Switch,
                checked = checked,
                stateDescription = if (checked) "已开启" else "已关闭",
            )
            .padding(horizontal = pad, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(12.dp))
        }
        GrowText(title = title, subtitle = subtitle, modifier = Modifier.weight(1f), titleStyle = WispType.body)
        Spacer(Modifier.width(12.dp))
        WispToggle(checked = checked, enabled = enabled)
    }
}

@Composable
fun SmallSpinner(color: Color = LocalWispColors.current.accent, modifier: Modifier = Modifier, size: Dp = 16.dp) {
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
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 46.dp)
            .padding(horizontal = pad, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(tone = StatusTone.WARN, size = 6.dp)
        Spacer(Modifier.width(9.dp))
        Text(text, style = WispType.label, color = c.warn, modifier = Modifier.weight(1f))
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.width(8.dp))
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
    Pressable(
        onClick = onClick,
        enabled = enabled && !busy,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(
                if (enabled) c.toggleOn
                else c.accent.copy(alpha = if (c.dark) 0.26f else 0.36f),
            ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (busy) {
                SmallSpinner(color = c.onAccent, modifier = Modifier.padding(end = 8.dp), size = 16.dp)
            }
            Text(
                text,
                style = WispType.bodyStrong,
                fontWeight = FontWeight.SemiBold,
                color = if (enabled) c.onAccent else c.onAccent.copy(alpha = if (c.dark) 0.56f else 0.90f),
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
fun LaterButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = LocalWispColors.current
    Pressable(onClick = onClick, modifier = modifier.fillMaxWidth().heightIn(min = 46.dp)) {
        Box(Modifier.fillMaxWidth().heightIn(min = 46.dp), contentAlignment = Alignment.Center) {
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
        lineHeight = 22.sp,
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
    dismissText: String = AppLang.tr("取消", "Cancel"),
    danger: Boolean = false,
) {
    val c = LocalWispColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.sheetCard,
        titleContentColor = c.ink,
        textContentColor = c.mid,
        shape = RoundedCornerShape(18.dp),
        title = { Text(title, style = WispType.sheetTitle, color = c.ink) },
        text = { Text(message, style = WispType.label, color = c.mid, lineHeight = 20.sp) },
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

@Composable
fun LockLtr(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr, content = content)
}
