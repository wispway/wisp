package com.wisp.app

import com.wisp.app.feature.profiles.profileRowSecondaryText
import com.wisp.app.feature.proxy.nodeSortSummary
import com.wisp.app.ui.WispRowMinHeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StageCPresentationTest {
    @Test
    fun nodeSortLabelIsVisibleOutsideSearch() {
        assertEquals("节点 · 12", nodeSortSummary(12, 0, crossSearch = false))
        assertEquals("节点 · 12 · 名称", nodeSortSummary(12, 1, crossSearch = false))
        assertEquals("节点 · 12 · 延迟", nodeSortSummary(12, 2, crossSearch = false))
        assertEquals("全部配置", nodeSortSummary(12, 2, crossSearch = true))
    }

    @Test
    fun failureReplacesNormalAuxiliaryLineAndKeepsNextStep() {
        val normal = profileRowSecondaryText(isSubscription = true, nodesCount = 5, updatedText = "刚刚", failureText = null)
        assertEquals("订阅 · 5 个节点 · 刚刚", normal)
        val failed = profileRowSecondaryText(isSubscription = true, nodesCount = 5, updatedText = "刚刚", failureText = "网络超时，已保留原配置")
        assertTrue(failed.contains("网络超时") && failed.contains("点刷新重试"))
        assertFalse(failed.contains("5 个节点"))
        assertFalse(failed.contains("\n"))
        // Local profiles never show subscription refresh failure text.
        assertEquals("本地 · 2 个节点 · 刚刚", profileRowSecondaryText(false, 2, "刚刚", "某错误"))
    }

    @Test
    fun sharedRowHeightTokenMatchesListRhythm() {
        assertEquals(52, WispRowMinHeight.value.toInt())
    }
}
