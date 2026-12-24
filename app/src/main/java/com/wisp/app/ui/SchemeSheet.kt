package com.wisp.app.ui

import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.wisp.core.policy.Scheme

/** Rule-mode scheme chooser shared by home and proxy pages: exactly three schemes. */
@Composable
fun SchemeSheet(current: String, onSelect: (String) -> Unit, controller: SheetController) {
    SheetHeader(title = "规则分流", controller = controller)
    SheetPanel {
        val entries = listOf(
            Scheme.SMART to "国内域名与 IP 直连，其余走默认代理",
            Scheme.ORIGINAL to "按订阅自带规则和兜底决定",
            Scheme.PROXY_ONLY to "除个人规则外都走默认代理",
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
