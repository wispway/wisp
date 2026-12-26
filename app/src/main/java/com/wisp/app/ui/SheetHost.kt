package com.wisp.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Draws the topmost sheet from [stack] as a clean, single-layer bottom-anchored surface (v0.8.0 / v0.9.0):
 * - Vertical spring rise/dismiss for the first open and final close.
 * - Crisp directional horizontal transition + smooth height adaptation when pushing/popping stacked sheets.
 * - Fully respects [LocalWispAnimationsEnabled] (instant swap when animations are disabled).
 */
@Composable
fun SheetHost(stack: List<SheetSpec>, controller: SheetController) {
    val target = stack.lastOrNull()
    val depth = stack.size
    var renderedSpec by remember { mutableStateOf<SheetSpec?>(null) }
    var lastDepth by remember { mutableIntStateOf(0) }
    var navDirection by remember { mutableIntStateOf(1) } // 1 = push/replace, -1 = pop/back
    val progress = remember { Animatable(0f) }
    val anims = LocalWispAnimationsEnabled.current

    LaunchedEffect(target?.id, depth, anims) {
        if (target != null) {
            if (renderedSpec != null && renderedSpec?.id != target.id) {
                navDirection = if (depth < lastDepth) -1 else 1
            } else {
                navDirection = 1
            }
            lastDepth = depth
            renderedSpec = target
            if (!anims) progress.snapTo(1f)
            else progress.animateTo(1f, androidx.compose.animation.core.spring(stiffness = 500f, dampingRatio = 0.9f))
        } else {
            lastDepth = 0
            if (renderedSpec == null) return@LaunchedEffect
            if (!anims) progress.snapTo(0f)
            else progress.animateTo(0f, androidx.compose.animation.core.spring(stiffness = 560f, dampingRatio = 0.94f))
            renderedSpec = null
        }
    }

    val current = renderedSpec ?: return
    val c = LocalWispColors.current
    BackHandler { if (target != null) controller.close() }
    val topShape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    val bottomClearance = with(LocalDensity.current) { 24.dp.toPx() }

    Box(
        Modifier
            .fillMaxSize()
            .drawBehind {
                val p = progress.value.coerceIn(0f, 1f)
                drawRect(color = c.scrim.copy(alpha = c.scrim.alpha * p))
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { if (target != null) controller.close() },
            ),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .padding(top = 56.dp),
            contentAlignment = Alignment.BottomCenter,
        ) {
            CompositionLocalProvider(
                LocalPanelColor provides c.sheetCard,
                LocalInFullScreenRoute provides false,
            ) {
                Column(
                    modifier = Modifier
                        .graphicsLayer {
                            val p = progress.value.coerceIn(0f, 1f)
                            translationY = (1f - p) * (size.height.toFloat() + bottomClearance)
                        }
                        .fillMaxWidth()
                        .clip(topShape)
                        .background(c.sheetBg)
                        .border(
                            width = 0.75.dp,
                            brush = Brush.verticalGradient(
                                listOf(
                                    if (c.dark) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.9f),
                                    Color.Transparent,
                                ),
                            ),
                            shape = topShape,
                        )
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { },
                        ),
                ) {
                    Box(
                        Modifier
                            .align(Alignment.CenterHorizontally)
                            .padding(top = 9.dp, bottom = 6.dp)
                            .height(4.dp)
                            .width(36.dp)
                            .clip(CircleShape)
                            .background(c.quiet.copy(alpha = 0.36f)),
                    )
                    AnimatedContent(
                        targetState = current,
                        contentKey = { it.id },
                        transitionSpec = {
                            if (!anims) {
                                (EnterTransition.None togetherWith ExitTransition.None)
                                    .using(SizeTransform(clip = false))
                            } else if (navDirection >= 0) {
                                (slideInHorizontally(tween(190)) { it / 8 } + fadeIn(tween(170)))
                                    .togetherWith(slideOutHorizontally(tween(140)) { -it / 12 } + fadeOut(tween(110)))
                                    .using(SizeTransform(clip = false))
                            } else {
                                (slideInHorizontally(tween(190)) { -it / 10 } + fadeIn(tween(170)))
                                    .togetherWith(slideOutHorizontally(tween(140)) { it / 8 } + fadeOut(tween(110)))
                                    .using(SizeTransform(clip = false))
                            }
                        },
                        label = "sheetStackTransition",
                    ) { spec ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .navigationBarsPadding()
                                .then(
                                    if (spec.scrollsOwnContent) Modifier
                                    else Modifier.verticalScroll(remember(spec.id) { ScrollState(0) }),
                                )
                                .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                        ) {
                            spec.sheet(controller)
                        }
                    }
                }
            }
        }
        if (target !== current) {
            Box(
                Modifier.matchParentSize().clickable(
                    interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {},
                ),
            )
        }
    }
}

/** Sheet header: adapts automatically to a full-screen Top Bar when inside a pushed AppRoute. */
@Composable
fun SheetHeader(title: String, controller: SheetController, subtitle: String? = null) {
    val c = LocalWispColors.current
    if (LocalInFullScreenRoute.current) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .padding(bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WispTopIconButton(
                icon = WispIcons.Back,
                contentDescription = "返回",
                onClick = { controller.close() },
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = WispType.heroTitle, color = c.ink)
                if (!subtitle.isNullOrBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(subtitle, style = WispType.caption, color = c.mid)
                }
            }
        }
        return
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 2.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = WispType.sheetTitle, color = c.ink)
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, style = WispType.caption, color = c.mid)
            }
        }
        CloseButton(onClick = { controller.close() })
    }
}

@Composable
fun CloseButton(onClick: () -> Unit) {
    val c = LocalWispColors.current
    Pressable(
        onClick = onClick,
        modifier = Modifier
            .size(44.dp)
            .semantics { contentDescription = "关闭" },
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Box(
                Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(c.neutralBg),
                contentAlignment = Alignment.Center,
            ) {
                androidx.compose.material3.Icon(
                    WispIcons.Close,
                    contentDescription = null,
                    tint = c.mid,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}

/** Panel drawn inside a sheet: full width, uses elevated sheetCard fill automatically. */
@Composable
fun SheetPanel(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Panel(
        modifier = modifier,
        padding = androidx.compose.foundation.layout.PaddingValues(0.dp),
        content = content,
    )
}

/** Row in a sheet using calm native press highlight instead of scaling text. */
@Composable
fun SheetRow(
    title: String,
    subtitle: String? = null,
    value: String? = null,
    titleColor: Color = LocalWispColors.current.ink,
    valueColor: Color = LocalWispColors.current.mid,
    checked: Boolean? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val pad = LocalPageHorizontalPadding.current
    val c = LocalWispColors.current
    val base = Modifier.fillMaxWidth().heightIn(min = WispRowMinHeight)
    val mod = if (onClick != null) {
        base.rowPressFeedback(onClick, role = if (checked != null) Role.RadioButton else Role.Button)
            .then(if (checked != null) Modifier.semantics { selected = checked } else Modifier)
    } else base
    Row(
        modifier = mod.padding(horizontal = pad, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (checked != null) {
            Box(Modifier.width(20.dp), contentAlignment = Alignment.CenterStart) {
                val anims = LocalWispAnimationsEnabled.current
                androidx.compose.animation.AnimatedVisibility(
                    visible = checked,
                    enter = if (anims) fadeIn() + scaleIn(initialScale = 0.72f) else EnterTransition.None,
                    exit = if (anims) fadeOut() + scaleOut(targetScale = 0.72f) else ExitTransition.None,
                ) {
                    androidx.compose.material3.Icon(
                        WispIcons.Check,
                        contentDescription = null,
                        tint = c.accent,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
        }
        if (leading != null) leading()
        GrowText(title = title, subtitle = subtitle, modifier = Modifier.weight(1f), titleColor = titleColor)
        if (value != null) {
            Text(
                value,
                style = WispType.value,
                color = valueColor,
                textAlign = androidx.compose.ui.text.style.TextAlign.End,
                modifier = Modifier.widthIn(max = rowValueWidth()),
            )
        }
        trailing?.invoke(this)
    }
}

/** Muted explanatory paragraph inside a sheet (used sparingly only when impact/risk needs clarity). */
@Composable
fun SheetHint(text: String, modifier: Modifier = Modifier, top: Int = 0) {
    val c = LocalWispColors.current
    Text(
        text,
        style = WispType.caption,
        color = c.mid,
        lineHeight = 19.sp,
        modifier = modifier.padding(start = 4.dp, end = 4.dp, top = (10 + top).dp, bottom = 2.dp),
    )
}
