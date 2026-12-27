package com.wisp.desktop

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.wisp.core.model.Group
import com.wisp.desktop.ui.screens.proxyGroupTabs
import com.wisp.desktop.ui.screens.recentProxyPercent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Insets
import java.awt.Rectangle
import javax.swing.SwingUtilities

class DesktopShellTest {
    @Test fun closeCannotStrandTheAppWithoutATray() = SwingUtilities.invokeAndWait {
        for ((minimize, installed) in listOf(true to false, false to true, false to false)) {
            val state = DesktopWindowLifecycle()
            state.close(minimize, installed)
            assertTrue(state.quitting)
            state.show()
            assertFalse(state.visible)
        }
    }

    @Test fun trayRestoresHiddenAndAlreadyVisibleWindowsButNotAfterQuit() = SwingUtilities.invokeAndWait {
        val state = DesktopWindowLifecycle()
        state.close(minimizeToTray = true, trayInstalled = true)
        assertFalse(state.visible)
        assertFalse(state.quitting)
        state.show()
        assertTrue(state.visible)
        val first = state.restoreRequest
        state.show()
        assertTrue(state.restoreRequest > first)
        state.quit()
        state.show()
        assertTrue(state.quitting)
        assertFalse(state.visible)
    }

    @Test fun taskbarAndNegativeMonitorOriginsAreRespectedOnSmallScreens() {
        val area = workArea(Rectangle(-1024, -40, 1024, 768), Insets(32, 20, 48, 0))
        assertEquals(Rectangle(-1004, -8, 1004, 688), area)
        assertEquals(DpSize(1004.dp, 688.dp), initialWindowSize(area))
        assertEquals(DpSize(1280.dp, 810.dp), initialWindowSize(Rectangle(1920, 1080)))
    }

    @Test fun scrollableTabsReachGroupsBeyondSixAndCountOnlyNodes() {
        val groups = (1..8).map { Group("g$it", "Group $it", members = listOf("n", "nested")) }
        val tabs = proxyGroupTabs(groups, setOf("n"))
        assertEquals(groups.map { it.id }, tabs.map { it.first })
        assertEquals("Group 8 · 1", tabs.last().second)
        assertEquals("全部节点 · 1", proxyGroupTabs(emptyList(), setOf("n")).single().second)
    }

    @Test fun directOnlyTrafficIsNotAnEmptySampleAndLargeCountersDoNotOverflow() {
        assertNull(recentProxyPercent(0, 0))
        assertEquals(0, recentProxyPercent(0, 123))
        assertEquals(100, recentProxyPercent(123, 0))
        assertEquals(50, recentProxyPercent(Long.MAX_VALUE, Long.MAX_VALUE))
    }

    @Test fun batchSubscriptionParserHandlesNamesCommentsAndBareUrls() {
        val raw = """
            # comment line

            主线路 | https://sub.example.com/a
            https://sub.example.com/b
             | https://sub.example.com/c
        """.trimIndent()
        val parsed = com.wisp.desktop.ui.dialogs.parseBatchSubscriptions(raw)
        assertEquals(3, parsed.size)
        assertEquals("主线路", parsed[0].name)
        assertEquals("https://sub.example.com/a", parsed[0].url)
        assertNull(parsed[1].name)
        assertEquals("https://sub.example.com/b", parsed[1].url)
        assertEquals("https://sub.example.com/c", parsed[2].url)
    }

    @Test fun trayPopoverPositionClampsInsideMonitorWorkArea() {
        val area = Rectangle(0, 0, 1920, 1040)
        val pos = com.wisp.desktop.ui.computeTrayPopoverLocation(java.awt.Point(1890, 1060), 332, 464, area)
        assertTrue(pos.x >= 10 && pos.x + 332 <= 1910)
        assertTrue(pos.y >= 10 && pos.y + 464 <= 1030)
    }

    @Test fun toastControllerDeduplicatesCapsAtThreeAndDismisses() {
        val tc = com.wisp.desktop.ui.components.DesktopToastController()
        tc.error("云服务暂未开放")
        tc.error("云服务暂未开放")
        assertEquals(1, tc.items.value.size)
        tc.success("导入成功 1")
        tc.info("提示 2")
        tc.success("导入成功 3")
        assertEquals(3, tc.items.value.size)
        val firstId = tc.items.value.first().id
        tc.dismiss(firstId)
        assertEquals(2, tc.items.value.size)
    }
}
