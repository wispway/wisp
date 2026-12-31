package com.wisp.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Shared lightweight sort + filter menu used inside connectivity detail and default proxy picker. */
@Composable
fun ProbeSortFilterBar(
    sortIndex: Int,
    onSort: (Int) -> Unit,
    filterIndex: Int,
    onFilter: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val s = LocalAppStrings.current
    SheetPanel(modifier = modifier) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            WispSegment(
                options = listOf(s.tr("来源顺序", "Source"), s.tr("按延迟", "Latency")),
                selectedIndex = sortIndex,
                onSelect = onSort,
            )
            Spacer(Modifier.height(8.dp))
            WispSegment(
                options = listOf(s.tr("全部", "All"), s.tr("只看可用", "Available"), s.tr("只看失败", "Failed")),
                selectedIndex = filterIndex,
                onSelect = onFilter,
            )
        }
    }
}
