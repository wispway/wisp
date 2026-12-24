package com.wisp.app.ui

import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.wisp.core.policy.Scheme

/** Rule-mode scheme chooser shared by home and proxy pages: exactly three schemes. */
@Composable
fun SchemeSheet(current: String, reload: Boolean, onSelect: (String) -> Unit, controller: SheetController) {
    SheetHeader(
        title = "规则分流", controller = controller,
        subtitle = if (reload) "切换将重新加载规则，现有连接可能中断" else null,
    )
    SheetPanel {
        val entries = listOf(
            Scheme.SMART to "本地网络和国内目标直连，其余走默认代理",
            Scheme.ORIGINAL to "按订阅自带规则和兜底决定",
            Scheme.PROXY_ONLY to "只代理规则指定的流量，其余直连",
        )
        entries.forEachIndexed { i, (value, desc) ->
            if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
            SheetRow(
                title = Scheme.label(value),
                subtitle = desc,
                checked = value == current,
                onClick = { onSelect(value) },
            )
        }
    }
}
