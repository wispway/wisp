package com.wisp.desktop.ui.screens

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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.unit.dp
import com.wisp.desktop.data.DesktopRuntimeState
import com.wisp.desktop.data.DesktopSettings
import com.wisp.desktop.runtime.DesktopAppGraph
import com.wisp.desktop.runtime.DesktopUpdateInfo
import com.wisp.desktop.ui.dialogs.SettingsDetailBody
import com.wisp.desktop.ui.dialogs.SettingsSection
import com.wisp.desktop.ui.dialogs.rememberInstallerDownload
import com.wisp.desktop.ui.theme.LocalDesktopColors
import com.wisp.desktop.ui.theme.LocalDesktopStrings
import com.wisp.desktop.ui.theme.WispDesktopType

/**
 * Full-width Settings workspace embedded directly in the floating right canvas,
 * replacing the cramped 676x544 centered modal with spacious, calm breathing room.
 */
@Composable
fun SettingsScreen(
    graph: DesktopAppGraph,
    settings: DesktopSettings,
    runtime: DesktopRuntimeState,
    availableUpdate: DesktopUpdateInfo?,
    checkingUpdate: Boolean,
    onCheckUpdate: () -> Unit,
    onQuitForUpdate: () -> Unit = {},
) {
    val c = LocalDesktopColors.current
    val s = LocalDesktopStrings.current
    var section by remember { mutableStateOf(SettingsSection.APPEARANCE) }
    val download = rememberInstallerDownload(availableUpdate, exiting = false)

    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 24.dp, end = 24.dp, top = 2.dp, bottom = 22.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        // Left Settings Sub-Navigation Rail
        Column(
            modifier = Modifier
                .width(176.dp)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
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
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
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

        // Right Full-Width Settings Detail Pane
        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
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
                fullWidth = true,
            )
        }
    }
}
