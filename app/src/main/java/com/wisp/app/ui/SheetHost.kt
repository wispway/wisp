package com.wisp.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import com.wisp.app.ui.glass.liquidGlass
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.activity.compose.BackHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected

/**
 * Draws the topmost sheet from [stack] over the page: scrim + bottom sheet with 29dp top corners
 * (docs/preview/style.css .sheet). Scrim and system back close the sheet.
 */
@Composable
fun SheetHost(stack: List<SheetSpec>, controller: SheetController) {
    val target = stack.lastOrNull()
    var renderedSpec by remember { mutableStateOf<SheetSpec?>(null) }
    val progress = remember { Animatable(0f) }
    val anims = LocalWispAnimationsEnabled.current

    // Interruptible enter/exit: closing mid-entry reverses from current progress; reopening mid-exit
    // never flashes a new sheet. With animations disabled both directions snap without delay.
    LaunchedEffect(target, anims) {
        if (target != null) {
            renderedSpec = target
            if (!anims) progress.snapTo(1f)
            else progress.animateTo(1f, androidx.compose.animation.core.spring(stiffness = 520f, dampingRatio = 0.88f))
        } else {
            if (renderedSpec == null) return@LaunchedEffect
            if (!anims) progress.snapTo(0f)
            else progress.animateTo(0f, androidx.compose.animation.core.spring(stiffness = 560f, dampingRatio = 0.92f))
            renderedSpec = null
        }
    }

    val current = renderedSpec ?: return
    val c = LocalWispColors.current
    BackHandler { if (target != null) controller.close() }
    val glassState = com.wisp.app.ui.glass.LocalWispGlassState.current
    val glassStyle = com.wisp.app.ui.glass.rememberLiquidGlassStyle()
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
                .padding(top = 56.dp, start = 8.dp, end = 8.dp, bottom = 10.dp),
            contentAlignment = Alignment.BottomCenter,
        ) {
            // Glass shell rim around a solid, legible body: lists and text never sit on blur.
            val shellMod = if (glassState != null) {
                Modifier.liquidGlass(glassState, cornerRadius = 30.dp, style = glassStyle, blurRadius = 22.dp, refraction = 13.dp)
            } else {
                Modifier.background(c.glass, RoundedCornerShape(30.dp)).border(1.dp, c.lip, RoundedCornerShape(30.dp))
            }
            val bottomClearance = with(LocalDensity.current) { 28.dp.toPx() }
            Column(
                modifier = Modifier
                    .graphicsLayer {
                        val p = progress.value.coerceIn(0f, 1f)
                        // Slide the full shell height + bottom clearance so exit never vanishes mid-screen.
                        translationY = (1f - p) * (size.height.toFloat() + bottomClearance)
                    }
                    .fillMaxWidth()
                    .then(shellMod)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { },
                    )
                    .padding(6.dp),
            ) {
                Box(
                    Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(top = 2.dp, bottom = 6.dp)
                        .height(4.dp)
                        .width(34.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(c.quiet.copy(alpha = 0.45f)),
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(24.dp))
                        .background(c.paper)
                        .navigationBarsPadding()
                        .then(
                            if (current.scrollsOwnContent) Modifier
                            else Modifier.verticalScroll(remember(current.id) { ScrollState(0) }),
                        )
                        .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 26.dp),
                ) {
                    androidx.compose.runtime.key(current.id) { current.sheet(controller) }
                }
            }
        }
        // The outgoing sheet remains drawn, but must not accept a second tap on a stale action.
        if (target !== current) {
            Box(Modifier.matchParentSize().clickable(
                interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {},
            ))
        }
    }
}

/** Sheet header: title on the left, one 48dp close button on the right. */
@Composable
fun SheetHeader(title: String, controller: SheetController, subtitle: String? = null) {
    val c = LocalWispColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 2.dp, end = 0.dp, bottom = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = WispType.sheetTitle, color = c.ink)
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(subtitle, style = WispType.caption, color = c.mid)
            }
        }
        CloseButton(onClick = { controller.close() })
    }
}

@Composable
fun CloseButton(onClick: () -> Unit) {
    Pressable(
        onClick = onClick,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .semantics { contentDescription = "关闭" },
    ) {
        Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
            androidx.compose.material3.Icon(
                WispIcons.Close,
                contentDescription = null,
                tint = LocalWispColors.current.mid,
                modifier = Modifier.height(24.dp),
            )
        }
    }
}

/** Panel drawn inside a sheet: full width, no page margin. */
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

/** Row in a sheet whose content already sits inside [LocalPageHorizontalPadding]. */
@Composable
fun SheetRow(
    title: String,
    subtitle: String? = null,
    value: String? = null,
    titleColor: androidx.compose.ui.graphics.Color = LocalWispColors.current.ink,
    checked: Boolean? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val pad = LocalPageHorizontalPadding.current
    val c = LocalWispColors.current
    val base = Modifier.fillMaxWidth().heightIn(min = WispRowMinHeight)
    val mod = if (onClick != null) {
        base.pressFeedback(onClick, role = if (checked != null) Role.RadioButton else Role.Button)
            .then(if (checked != null) Modifier.semantics { selected = checked } else Modifier)
    } else base
    Row(
        modifier = mod.padding(horizontal = pad, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (checked != null) {
            Box(Modifier.width(23.dp), contentAlignment = Alignment.CenterStart) {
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
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
        GrowText(title = title, subtitle = subtitle, modifier = Modifier.weight(1f), titleColor = titleColor)
        if (value != null) {
            Text(
                value,
                style = WispType.value,
                color = c.mid,
                textAlign = androidx.compose.ui.text.style.TextAlign.End,
                modifier = Modifier.widthIn(max = rowValueWidth()),
            )
        }
        trailing?.invoke(this)
    }
}

/** Muted explanatory paragraph inside a sheet. [top] leaves room above the first paragraph. */
@Composable
fun SheetHint(text: String, modifier: Modifier = Modifier, top: Int = 0) {
    val c = LocalWispColors.current
    Text(
        text,
        style = WispType.label,
        color = c.mid,
        lineHeight = 24.sp,
        modifier = modifier.padding(start = 4.dp, end = 4.dp, top = (12 + top).dp, bottom = 2.dp),
    )
}
