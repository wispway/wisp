package com.wisp.desktop.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wisp.desktop.ui.theme.LocalDesktopColors
import com.wisp.desktop.ui.theme.WispDesktopType
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong

enum class ToastKind { INFO, SUCCESS, ERROR }

data class DesktopToastItem(
    val id: Long,
    val message: String,
    val kind: ToastKind,
    val durationMs: Long,
) {
    internal var remainingMs by mutableLongStateOf(durationMs)
    internal var paused = false
}

@Stable
class DesktopToastController {
    private val nextId = AtomicLong(1L)
    private val _items = MutableStateFlow<List<DesktopToastItem>>(emptyList())
    val items: StateFlow<List<DesktopToastItem>> = _items.asStateFlow()

    fun show(message: String, kind: ToastKind = ToastKind.INFO, durationMs: Long = defaultDuration(kind)) {
        val clean = message.trim()
        if (clean.isEmpty()) return
        val item = DesktopToastItem(nextId.getAndIncrement(), clean, kind, durationMs.coerceAtLeast(1200L))
        _items.update { cur ->
            // Deduplicate identical consecutive message and cap visible stack at 3.
            (cur.filterNot { it.message == clean && it.kind == kind } + item).takeLast(3)
        }
    }

    fun success(message: String) = show(message, ToastKind.SUCCESS)
    fun error(message: String) = show(message, ToastKind.ERROR)
    fun info(message: String) = show(message, ToastKind.INFO)

    fun dismiss(id: Long) {
        _items.update { cur -> cur.filterNot { it.id == id } }
    }

    // The application owns expiry, not the disposable main window. Account for
    // delayed EDT wakeups and never dismiss a replacement with the same text.
    internal suspend fun expire(item: DesktopToastItem, now: () -> Long = System::nanoTime) {
        var last = now()
        while (item.remainingMs > 0) {
            delay(30)
            val current = now()
            if (!item.paused) {
                item.remainingMs = (item.remainingMs - (current - last) / 1_000_000).coerceAtLeast(0)
            }
            last = current
        }
        delay(200)
        dismiss(item.id)
    }

    private fun defaultDuration(kind: ToastKind): Long = when (kind) {
        ToastKind.ERROR -> 4200L
        ToastKind.SUCCESS -> 3000L
        ToastKind.INFO -> 3200L
    }
}

val LocalDesktopToast = compositionLocalOf { DesktopToastController() }

@Composable
internal fun DesktopToastTimers(controller: DesktopToastController) {
    val items by controller.items.collectAsState()
    items.forEach { item ->
        key(item.id) {
            LaunchedEffect(item.id) { controller.expire(item) }
        }
    }
}

/**
 * Global bottom-right floating Toast stack with smooth countdown progress bar
 * and pause-on-hover behavior (floating above all screens and modals).
 */
@Composable
fun DesktopToastHost(
    controller: DesktopToastController,
    modifier: Modifier = Modifier,
) {
    val items by controller.items.collectAsState()
    Column(
        modifier = modifier.padding(end = 20.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.End,
    ) {
        items.forEach { item ->
            key(item.id) {
                DesktopToastCard(
                    item = item,
                    onDismiss = { controller.dismiss(item.id) },
                )
            }
        }
    }
}

@Composable
private fun DesktopToastCard(
    item: DesktopToastItem,
    onDismiss: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()

    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(item.id) { visible = true }
    DisposableEffect(item, hovered) {
        item.paused = hovered
        onDispose { item.paused = false }
    }

    val progress = item.remainingMs.toFloat() / item.durationMs
    val smoothProgress by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 40, easing = LinearEasing),
    )

    val accent = when (item.kind) {
        ToastKind.SUCCESS -> c.success
        ToastKind.ERROR -> c.red
        ToastKind.INFO -> c.accent
    }
    val icon = when (item.kind) {
        ToastKind.SUCCESS -> Icons.Outlined.CheckCircle
        ToastKind.ERROR -> Icons.Outlined.Cancel
        ToastKind.INFO -> Icons.Outlined.Info
    }
    val shape = RoundedCornerShape(12.dp)
    val cardBg = if (c.dark) Color(0xFF1E2535) else Color(0xFFFFFFFF)
    val cardBorder = if (c.dark) Color(0x1EFFFFFF) else Color(0x140F172A)

    AnimatedVisibility(
        visible = visible && item.remainingMs > 0,
        enter = slideInHorizontally(tween(210)) { it / 3 } + fadeIn(tween(180)),
        exit = slideOutHorizontally(tween(180)) { it / 3 } + fadeOut(tween(160)),
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 276.dp, max = 380.dp)
                .shadow(
                    elevation = if (c.dark) 12.dp else 10.dp,
                    shape = shape,
                    ambientColor = Color.Black.copy(alpha = if (c.dark) 0.48f else 0.14f),
                    spotColor = Color.Black.copy(alpha = if (c.dark) 0.48f else 0.14f),
                )
                .clip(shape)
                .background(cardBg)
                .border(1.dp, cardBorder, shape)
                .hoverable(interaction),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 10.dp, top = 13.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(19.dp),
                )
                Text(
                    text = item.message,
                    style = WispDesktopType.bodyMedium,
                    color = c.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                val closeHover = remember { MutableInteractionSource() }
                val closeHovered by closeHover.collectIsHoveredAsState()
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (closeHovered) c.rowHover else Color.Transparent)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .hoverable(closeHover)
                        .clickable(interactionSource = closeHover, indication = null) {
                            visible = false
                            onDismiss()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭提示",
                        tint = c.quiet,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }

            // Smooth bottom countdown bar
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(accent.copy(alpha = if (c.dark) 0.16f else 0.10f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(smoothProgress)
                        .fillMaxHeight()
                        .background(accent),
                )
            }
        }
    }
}
