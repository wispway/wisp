package com.wisp.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex

/**
 * Tactile morphing Start/Stop primary action anchored in the docked bottom navigation bar (v2.0.1):
 * - Single unambiguous connection trigger across the app; never occludes any page content.
 * - Morphs smoothly across Idle (Brand Accent + Play), Connecting (Progress Ring),
 *   Live (Restrained Emerald + Stop), and Paused (Warm Amber + Play).
 */
@Composable
fun WispStartStopFab(
    live: Boolean,
    busy: Boolean,
    paused: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val c = LocalWispColors.current
    val haptic = LocalHapticFeedback.current
    val anims = LocalWispAnimationsEnabled.current
    val dur = effectiveMotionMs(220, anims)

    val containerTarget = when {
        paused -> c.warn
        live -> c.success
        else -> c.accent
    }
    val contentTarget = when {
        paused -> Color.White
        live -> Color.White
        else -> c.onAccent
    }
    val containerColor by animateColorAsState(containerTarget, tween(dur), label = "fabBg")
    val contentColor by animateColorAsState(contentTarget, tween(dur), label = "fabFg")
    val sizeDp = if (compact) 46.dp else 54.dp
    val cornerDp = if (compact) 14.dp else 18.dp
    val iconDp = if (compact) 21.dp else 23.dp
    val shape = RoundedCornerShape(cornerDp)
    val labelText = when {
        paused -> AppLang.tr("恢复连接", "Resume")
        busy -> AppLang.tr("正在连接", "Connecting")
        live -> AppLang.tr("断开连接", "Disconnect")
        else -> AppLang.tr("启动连接", "Connect")
    }

    Pressable(
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onClick()
        },
        role = Role.Button,
        stateDescription = labelText,
        modifier = modifier
            .size(sizeDp)
            .clip(shape)
            .background(containerColor)
            .border(0.6.dp, Color.White.copy(alpha = if (c.dark) 0.14f else 0.28f), shape)
            .semantics { contentDescription = labelText },
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            AnimatedContent(
                targetState = Triple(live, busy, paused),
                transitionSpec = {
                    if (!anims) fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                    else (fadeIn(tween(160)) + scaleIn(tween(160), initialScale = 0.84f)) togetherWith
                        (fadeOut(tween(120)) + scaleOut(tween(120), targetScale = 0.84f))
                },
                label = "fabIcon",
            ) { (isLive, isBusy, isPaused) ->
                when {
                    isBusy && !isLive -> CircularProgressIndicator(
                        modifier = Modifier.size(iconDp - 2.dp),
                        color = contentColor,
                        strokeWidth = 2.2.dp,
                        trackColor = contentColor.copy(alpha = 0.24f),
                    )
                    isLive && !isPaused -> Icon(
                        WispIcons.Stop,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(iconDp),
                    )
                    else -> Icon(
                        WispIcons.PlaySolid,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(iconDp),
                    )
                }
            }
        }
    }
}

/** Surge 6-inspired top-left Profile Switcher Pill for the Dashboard app bar. */
@Composable
fun WispTopProfilePill(
    name: String,
    statusTone: StatusTone,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalWispColors.current
    val shape = CircleShape
    Pressable(
        onClick = onClick,
        role = Role.Button,
        stateDescription = AppLang.tr("切换或管理配置", "Switch or manage profiles"),
        modifier = modifier
            .heightIn(min = 40.dp)
            .widthIn(max = 220.dp)
            .clip(shape)
            .background(c.panel)
            .border(0.5.dp, c.cardBorder, shape),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusDot(tone = statusTone, size = 7.dp)
            Spacer(Modifier.width(8.dp))
            Text(
                text = name,
                style = WispType.bodyStrong.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(5.dp))
            Icon(
                WispIcons.ChevronDown,
                contentDescription = null,
                tint = c.mid,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

/** Crisp 40dp tonal circular icon button used in top app bars (Settings gear, Ping, Density, Pause). */
@Composable
fun WispTopIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = LocalWispColors.current.ink,
    active: Boolean = false,
    enabled: Boolean = true,
) {
    val c = LocalWispColors.current
    val shape = CircleShape
    val bg = if (active) c.focus else c.panel
    val border = if (active) c.accent.copy(alpha = 0.28f) else c.cardBorder
    val fg = if (active) c.accent else tint
    Pressable(
        onClick = onClick,
        enabled = enabled,
        role = Role.Button,
        stateDescription = contentDescription,
        modifier = modifier
            .size(40.dp)
            .clip(shape)
            .background(bg)
            .border(0.5.dp, border, shape)
            .semantics { this.contentDescription = contentDescription },
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(
                icon,
                contentDescription = null,
                tint = if (enabled) fg else fg.copy(alpha = 0.42f),
                modifier = Modifier.size(19.dp),
            )
        }
    }
}

/**
 * Custom vector Precision-Core Chip icon for Android matching Desktop's `ExpertCoreIcon`:
 * - Standard mode: crisp hollow square frame + center dot + 4 short cardinal pin ticks.
 * - Expert mode: damped-spring 90° precision micro-turn + inner core bloom.
 */
@Composable
fun WispExpertToggleButton(
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalWispColors.current
    val s = LocalAppStrings.current
    val anims = LocalWispAnimationsEnabled.current
    val haptic = LocalHapticFeedback.current
    val progress by animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = if (!anims) tween(0) else androidx.compose.animation.core.spring(dampingRatio = 0.68f, stiffness = 420f),
        label = "androidExpertCoreProgress",
    )
    val tint by animateColorAsState(
        targetValue = if (active) c.accent else c.mid,
        animationSpec = tween(effectiveMotionMs(180, anims)),
        label = "androidExpertCoreTint",
    )
    val bg by animateColorAsState(
        targetValue = if (active) c.focus else c.panel,
        animationSpec = tween(effectiveMotionMs(180, anims)),
        label = "androidExpertCoreBg",
    )
    val border by animateColorAsState(
        targetValue = if (active) c.accent.copy(alpha = 0.30f) else c.cardBorder,
        animationSpec = tween(effectiveMotionMs(180, anims)),
        label = "androidExpertCoreBorder",
    )
    val desc = if (active) s.tr("专家模式 · 点击切回标准", "Expert Mode · Switch to Standard")
    else s.tr("标准模式 · 点击开启专家模式", "Standard · Switch to Expert")
    val shape = CircleShape

    Pressable(
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        },
        role = Role.Switch,
        stateDescription = desc,
        modifier = modifier
            .size(40.dp)
            .clip(shape)
            .background(bg)
            .border(0.5.dp, border, shape)
            .semantics { contentDescription = desc },
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            androidx.compose.foundation.Canvas(Modifier.size(19.dp)) {
                val w = this.size.width
                val h = this.size.height
                val cx = w / 2f
                val cy = h / 2f
                val stroke = (1.55.dp.toPx()).coerceAtLeast(1.3f)
                val bodySize = w * 0.56f
                val bodyHalf = bodySize / 2f
                val bodyCorner = bodySize * 0.24f
                val pinLen = w * (0.14f + 0.03f * progress)
                val pinStart = bodyHalf + w * 0.04f

                val pins = listOf(
                    androidx.compose.ui.geometry.Offset(cx, cy - pinStart) to androidx.compose.ui.geometry.Offset(cx, cy - pinStart - pinLen),
                    androidx.compose.ui.geometry.Offset(cx, cy + pinStart) to androidx.compose.ui.geometry.Offset(cx, cy + pinStart + pinLen),
                    androidx.compose.ui.geometry.Offset(cx - pinStart, cy) to androidx.compose.ui.geometry.Offset(cx - pinStart - pinLen, cy),
                    androidx.compose.ui.geometry.Offset(cx + pinStart, cy) to androidx.compose.ui.geometry.Offset(cx + pinStart + pinLen, cy),
                )
                for ((start, end) in pins) {
                    drawLine(
                        color = tint.copy(alpha = 0.78f + 0.22f * progress),
                        start = start,
                        end = end,
                        strokeWidth = stroke,
                        cap = androidx.compose.ui.graphics.StrokeCap.Round,
                    )
                }

                drawContext.canvas.save()
                drawContext.transform.rotate(degrees = 90f * progress, pivot = androidx.compose.ui.geometry.Offset(cx, cy))
                drawRoundRect(
                    color = tint,
                    topLeft = androidx.compose.ui.geometry.Offset(cx - bodyHalf, cy - bodyHalf),
                    size = androidx.compose.ui.geometry.Size(bodySize, bodySize),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(bodyCorner, bodyCorner),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke),
                )
                val coreSize = bodySize * (0.28f + 0.24f * progress)
                val coreHalf = coreSize / 2f
                val coreCorner = coreSize * (0.5f - 0.26f * progress)
                drawRoundRect(
                    color = tint.copy(alpha = 0.80f + 0.20f * progress),
                    topLeft = androidx.compose.ui.geometry.Offset(cx - coreHalf, cy - coreHalf),
                    size = androidx.compose.ui.geometry.Size(coreSize, coreSize),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(coreCorner, coreCorner),
                )
                drawContext.canvas.restore()
            }
        }
    }
}

/** Semantic latency badge shared by Proxies grid, compact list and Dashboard. */
@Composable
fun WispLatencyBadge(
    delayMs: Int?,
    modifier: Modifier = Modifier,
    down: Boolean = false,
    testing: Boolean = false,
) {
    val c = LocalWispColors.current
    val s = LocalAppStrings.current
    when {
        testing -> SmallSpinner(size = 12.dp, color = c.accent, modifier = modifier)
        down -> Text(
            text = s.tr("不可达", "Timeout"),
            style = WispType.badge.copy(fontSize = 10.5.sp),
            color = c.warn,
            maxLines = 1,
            modifier = modifier,
        )
        delayMs != null -> {
            val fg = when {
                delayMs < 180 -> c.success
                delayMs < 450 -> c.accent
                else -> c.warn
            }
            Text(
                text = "$delayMs ms",
                style = WispType.badge.copy(fontSize = 11.sp),
                color = fg,
                maxLines = 1,
                modifier = modifier,
            )
        }
    }
}

val LocalInFullScreenRoute = staticCompositionLocalOf { false }

/**
 * Full-screen pushed route surface that hosts any heavy Wisp editor or diagnostic flow
 * with edge-to-edge system bar insets, full IME keyboard resize, and native Back handling.
 */
@Composable
fun WispFullScreenRouteSurface(
    onBack: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalWispColors.current
    val pad = LocalPageHorizontalPadding.current
    BackHandler(onBack = onBack)
    CompositionLocalProvider(
        LocalInFullScreenRoute provides true,
        LocalPanelColor provides c.panel,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(c.paper)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = pad, vertical = 10.dp)
                .padding(bottom = 24.dp),
            content = content,
        )
    }
}

/**
 * Full-screen pushed route container for heavy editors & diagnostics (v2.0.0).
 * Replaces cramped multi-level bottom sheets with true Android full-canvas ergonomics + IME support.
 */
@Composable
fun WispFullScreenEditorScaffold(
    title: String,
    subtitle: String? = null,
    onBack: () -> Unit,
    actions: (@Composable RowScope.() -> Unit)? = null,
    bottomBar: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalWispColors.current
    val pad = LocalPageHorizontalPadding.current
    BackHandler(onBack = onBack)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.paper)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(horizontal = pad, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WispTopIconButton(
                icon = WispIcons.Back,
                contentDescription = "返回",
                onClick = onBack,
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = WispType.heroTitle,
                    color = c.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        subtitle,
                        style = WispType.caption,
                        color = c.mid,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (actions != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    content = actions,
                )
            }
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = pad)
                .padding(top = 4.dp, bottom = 20.dp),
            content = content,
        )
        if (bottomBar != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(c.paper)
                    .border(0.5.dp, c.edge)
                    .padding(horizontal = pad, vertical = 12.dp),
            ) {
                bottomBar()
            }
        }
    }
}

/**
 * Reusable vertical drag-to-reorder panel for bottom sheets (v2.2.1):
 * - Attaches `detectVerticalDragGestures` strictly to the 6-dot `⋮⋮` drag handle so normal sheet
 *   scrolling never collides with reordering.
 * - Provides tactile haptics on lift and every slot swap, subtle lift scale/elevation, live
 *   neighbor swapping, and commits the reordered list cleanly on release.
 */
@Composable
fun <T> WispDraggableReorderPanel(
    items: List<T>,
    keyOf: (T) -> Any,
    onCommitOrder: (List<T>) -> Unit,
    modifier: Modifier = Modifier,
    onDragStart: ((T) -> Unit)? = null,
    rowContent: @Composable (item: T, isDragging: Boolean, dragHandle: @Composable () -> Unit) -> Unit,
) {
    val c = LocalWispColors.current
    val anims = LocalWispAnimationsEnabled.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val fallbackRowPx = with(density) { 54.dp.toPx() }

    var working by remember { mutableStateOf(items) }
    var draggingKey by remember { mutableStateOf<Any?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    val rowHeights = remember { mutableStateMapOf<Any, Int>() }

    val latestItems by rememberUpdatedState(items)
    val latestCommit by rememberUpdatedState(onCommitOrder)
    val latestDragStart by rememberUpdatedState(onDragStart)

    LaunchedEffect(items) {
        if (draggingKey == null) {
            working = items
        }
    }

    val draggingIndex = remember(working, draggingKey) {
        if (draggingKey == null) -1 else working.indexOfFirst { keyOf(it) == draggingKey }
    }

    SheetPanel(modifier = modifier) {
        working.forEachIndexed { idx, item ->
            val itemKey = keyOf(item)
            key(itemKey) {
                val isDragging = draggingKey == itemKey
                val hideDivider = idx == 0 || isDragging || (draggingIndex >= 0 && idx - 1 == draggingIndex)
                val liftScale by animateFloatAsState(
                    targetValue = if (isDragging) 1.018f else 1f,
                    animationSpec = wispSpringSpec(anims, stiffness = 560f, dampingRatio = 0.85f),
                    label = "dragLiftScale",
                )
                val dragBg by animateColorAsState(
                    targetValue = if (isDragging) c.focus else Color.Transparent,
                    animationSpec = tween(effectiveMotionMs(140, anims)),
                    label = "dragRowBg",
                )
                val dragBorder by animateColorAsState(
                    targetValue = if (isDragging) c.accent.copy(alpha = 0.28f) else Color.Transparent,
                    animationSpec = tween(effectiveMotionMs(140, anims)),
                    label = "dragRowBorder",
                )

                val dragHandle: @Composable () -> Unit = {
                    Box(
                        modifier = Modifier
                            .size(width = 40.dp, height = 48.dp)
                            .semantics { contentDescription = "按住拖动排序" }
                            .pointerInput(itemKey) {
                                detectVerticalDragGestures(
                                    onDragStart = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        draggingKey = itemKey
                                        dragOffsetY = 0f
                                        val started = working.firstOrNull { keyOf(it) == itemKey }
                                        if (started != null) latestDragStart?.invoke(started)
                                    },
                                    onVerticalDrag = { change, dragAmount ->
                                        change.consume()
                                        if (draggingKey != itemKey) return@detectVerticalDragGestures
                                        dragOffsetY += dragAmount
                                        var currentIdx = working.indexOfFirst { keyOf(it) == itemKey }
                                        if (currentIdx < 0) return@detectVerticalDragGestures

                                        while (dragOffsetY > 0f && currentIdx < working.lastIndex) {
                                            val nextKey = keyOf(working[currentIdx + 1])
                                            val nextH = (rowHeights[nextKey]?.toFloat() ?: fallbackRowPx).coerceAtLeast(1f)
                                            if (dragOffsetY > nextH * 0.50f) {
                                                val swapped = working.toMutableList().apply {
                                                    val moved = removeAt(currentIdx)
                                                    add(currentIdx + 1, moved)
                                                }
                                                working = swapped
                                                dragOffsetY -= nextH
                                                currentIdx += 1
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            } else {
                                                break
                                            }
                                        }
                                        while (dragOffsetY < 0f && currentIdx > 0) {
                                            val prevKey = keyOf(working[currentIdx - 1])
                                            val prevH = (rowHeights[prevKey]?.toFloat() ?: fallbackRowPx).coerceAtLeast(1f)
                                            if (dragOffsetY < -prevH * 0.50f) {
                                                val swapped = working.toMutableList().apply {
                                                    val moved = removeAt(currentIdx)
                                                    add(currentIdx - 1, moved)
                                                }
                                                working = swapped
                                                dragOffsetY += prevH
                                                currentIdx -= 1
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            } else {
                                                break
                                            }
                                        }
                                    },
                                    onDragEnd = {
                                        val committed = working.toList()
                                        draggingKey = null
                                        dragOffsetY = 0f
                                        if (committed != latestItems) {
                                            latestCommit(committed)
                                        }
                                    },
                                    onDragCancel = {
                                        val committed = working.toList()
                                        draggingKey = null
                                        dragOffsetY = 0f
                                        if (committed != latestItems) {
                                            latestCommit(committed)
                                        }
                                    },
                                )
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            WispIcons.DragHandle,
                            contentDescription = null,
                            tint = if (isDragging) c.accent else c.quiet,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .zIndex(if (isDragging) 1f else 0f)
                        .onSizeChanged { rowHeights[itemKey] = it.height }
                        .graphicsLayer {
                            val clampedY = when {
                                !isDragging -> 0f
                                idx == 0 && dragOffsetY < 0f -> dragOffsetY.coerceAtLeast(-fallbackRowPx * 0.22f)
                                idx == working.lastIndex && dragOffsetY > 0f -> dragOffsetY.coerceAtMost(fallbackRowPx * 0.22f)
                                else -> dragOffsetY
                            }
                            translationY = clampedY
                            scaleX = liftScale
                            scaleY = liftScale
                            shadowElevation = if (isDragging) 12.dp.toPx() else 0f
                            shape = RoundedCornerShape(14.dp)
                            clip = isDragging
                        }
                        .background(dragBg)
                        .then(
                            if (isDragging) Modifier.border(0.6.dp, dragBorder, RoundedCornerShape(14.dp))
                            else Modifier,
                        ),
                ) {
                    if (!hideDivider) InsetDivider(48.dp)
                    rowContent(item, isDragging, dragHandle)
                }
            }
        }
    }
}
