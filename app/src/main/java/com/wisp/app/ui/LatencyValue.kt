package com.wisp.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.wisp.app.data.SpeedState

/** A result, never a second tap target inside a node row. */
@Composable
internal fun LatencyValue(state: SpeedState?, modifier: Modifier = Modifier, prominent: Boolean = false) {
    val c = LocalWispColors.current
    when (state) {
        is SpeedState.Success -> Text(
            "${state.delayMs} ms", modifier = modifier, maxLines = 1,
            style = if (prominent) WispType.stat else WispType.value,
            color = when {
                state.delayMs < 200 -> c.accent
                state.delayMs <= 500 -> c.ink
                else -> c.warn
            },
        )
        SpeedState.Testing -> Box(modifier) { SmallSpinner(color = c.accent, size = 16.dp) }
        SpeedState.Failed -> Text(LocalAppStrings.current.tr("未测得", "No reply"), modifier = modifier, style = WispType.label, color = c.warn)
        SpeedState.Cancelled, SpeedState.Untested, null -> Unit
    }
}
