package com.wisp.desktop

import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.WispConfig
import com.wisp.desktop.data.DesktopRuntimeState
import com.wisp.desktop.data.TrayStyle
import com.wisp.desktop.runtime.ProfileOperations
import com.wisp.desktop.runtime.WindowsStartupManager
import com.wisp.desktop.runtime.DesktopUpdateChecker
import com.wisp.desktop.ui.TrayAnchor
import com.wisp.desktop.ui.TrayPopoverWindow
import com.wisp.desktop.ui.WindowsDwmStyler
import com.wisp.desktop.ui.components.AppIconLoader
import com.wisp.desktop.ui.components.WindowsAppIconCache
import com.wisp.desktop.ui.components.DesktopToastController
import com.wisp.desktop.ui.dialogs.ImportDraft
import com.wisp.desktop.ui.dialogs.parseBatchSubscriptions
import com.wisp.desktop.ui.trayPopoverBounds
import com.wisp.desktop.ui.trayTargets
import com.wisp.desktop.ui.screens.proxyGroupTabs
import com.wisp.desktop.ui.screens.recentProxyPercent
import com.wisp.desktop.ui.screens.recentUsageStats
import com.wisp.desktop.ui.screens.selectedMember
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.GraphicsEnvironment
import java.awt.Point
import java.awt.Toolkit
import java.awt.Window
import java.awt.event.WindowEvent
import java.awt.Insets
import java.awt.Rectangle
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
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

    @Test fun quickViewDoesNotHijackSidebarOrOtherProfiles() {
        val navigation = DesktopNavigation()
        navigation.openProxies("a", "group2")
        assertEquals(DesktopTab.PROXIES, navigation.tab)
        assertEquals("group2", navigation.initialGroup("a"))
        assertNull(navigation.initialGroup("b"))
        navigation.select(DesktopTab.ACTIVITY)
        navigation.select(DesktopTab.PROXIES)
        assertNull(navigation.initialGroup("a"))
    }

    @Test fun lateAuthenticationCannotDismissReopenedAccountDialog() {
        val dialog = AccountDialogState()
        dialog.open()
        val original = dialog.opening
        dialog.dismiss(original)
        dialog.open()
        dialog.dismiss(original)
        assertTrue(dialog.visible)
        dialog.dismiss(dialog.opening)
        assertFalse(dialog.visible)
    }

    @Test fun automaticGroupsHaveNoStaticallySelectedMember() {
        val selector = Group("g", "Group", GroupType.SELECT, listOf("n1", "n2"))
        val auto = selector.copy(type = GroupType.URL_TEST)
        val saved = mapOf("g" to "n2")
        assertNull(auto.selectedMember(emptyMap()))
        assertNull(auto.selectedMember(saved))
        assertEquals("n1", selector.selectedMember(mapOf("g" to "removed")))
        assertEquals("n2", selector.selectedMember(saved))
    }

    @Test fun overviewDistinguishesRecentTrafficAndAllRejectionsFromSessionTotals() {
        val state = DesktopRuntimeState(totalDownloadBytes = 1024, proxyBytes = 13, directBytes = 7, blockedCount = 2)
        assertEquals(listOf("近期代理" to "13 B", "近期直连" to "7 B", "近期拦截" to "2 次"), state.recentUsageStats())
    }

    @Test fun scrollableTabsReachGroupsBeyondSixAndCountOnlyNodes() {
        val groups = (1..8).map { Group("g$it", "Group $it", members = listOf("n", "nested")) }
        val tabs = proxyGroupTabs(groups, setOf("n"))
        assertEquals(groups.map { it.id }, tabs.map { it.first })
        assertEquals("Group 8 1", tabs.last().second)
        assertEquals("全部节点 1", proxyGroupTabs(emptyList(), setOf("n")).single().second)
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

    @Test fun trayDoesNotDropNestedSelectorChoicesOrTestThemAsNodes() {
        val root = Group("root", "Root", members = listOf("auto", "n"))
        val group = Group("auto", "Automatic", members = listOf("n"))
        val config = WispConfig(nodes = listOf(Node("n", "Node")), groups = listOf(root, group))
        val choices = trayTargets(config, root)
        assertEquals(listOf("Automatic", "Node"), choices.map { it.name })
        assertEquals(listOf("n"), choices.filter { it.isNode }.map { it.id })
    }

    @Test fun traySettingsAreNotReplayedOnNormalRestore() = SwingUtilities.invokeAndWait {
        val lifecycle = DesktopWindowLifecycle()
        lifecycle.settingsVisible = true
        lifecycle.show()
        assertTrue(lifecycle.settingsVisible)
        lifecycle.close(true, true)
        lifecycle.show()
        assertFalse(lifecycle.settingsVisible)
    }

    @Test fun trayUsesTopTaskbarAndFitsSmallNegativeOriginWorkAreas() {
        val upper = Rectangle(-1024, -680, 1024, 680)
        val below = trayPopoverBounds(Point(-50, -700), TrayStyle.MENU, upper)
        assertEquals(-670, below.y)
        assertTrue(upper.contains(below))
        val small = Rectangle(-280, 80, 280, 400)
        val panel = trayPopoverBounds(Point(-14, 500), TrayStyle.PANEL, small)
        assertEquals(Rectangle(-270, 90, 260, 380), panel)
    }

    private interface DwmQuery : StdCallLibrary {
        fun DwmGetWindowAttribute(hwnd: Pointer, attribute: Int, result: IntByReference, size: Int): Int
    }

    @Test fun nativeDecorationRoundTripsOnSupportedWindowsPeers() {
        org.junit.Assume.assumeTrue(Platform.isWindows() && !GraphicsEnvironment.isHeadless())
        val api = Native.load("dwmapi", DwmQuery::class.java)
        SwingUtilities.invokeAndWait {
            val window = java.awt.Frame().apply { isUndecorated = true }
            try {
                window.addNotify()
                val hwnd = checkNotNull(Native.getComponentPointer(window))
                val result = IntByReference()
                for (dark in listOf(true, false)) {
                    WindowsDwmStyler.apply(window, dark, rounded = dark)
                    // Older builds may not implement one or both attributes.
                    if (api.DwmGetWindowAttribute(hwnd, 20, result, 4) == 0) assertEquals(if (dark) 1 else 0, result.value)
                    if (api.DwmGetWindowAttribute(hwnd, 33, result, 4) == 0) assertEquals(if (dark) 2 else 1, result.value)
                }
            } finally {
                window.dispose()
            }
        }
    }

    @Test fun trayWindowIsUtilityBeforePeerCreationAndIgnoresLateEvents() {
        org.junit.Assume.assumeFalse(GraphicsEnvironment.isHeadless())
        SwingUtilities.invokeAndWait {
            val gc = GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration
            val anchor1 = TrayAnchor(Point(150, 200), gc)
            val anchor2 = TrayAnchor(Point(220, 240), gc)
            val dismissed = mutableListOf<TrayAnchor>()
            val popover = TrayPopoverWindow { dismissed += it }
            val window = popover.create(TrayStyle.MENU)
            val gained = WindowEvent(window, WindowEvent.WINDOW_GAINED_FOCUS)
            val lost = WindowEvent(window, WindowEvent.WINDOW_LOST_FOCUS)
            try {
                assertEquals(Window.Type.UTILITY, window.type)
                assertTrue(window.isUndecorated && !window.isTransparent && !window.isResizable)
                assertFalse(window.isDisplayable)
                // Hidden window ignores focus-loss events before first show.
                popover.windowLostFocus(lost)
                assertEquals(0, dismissed.size)
                window.focusableWindowState = false
                popover.sync(window, anchor1, TrayStyle.MENU)
                window.isVisible = true
                popover.windowGainedFocus(gained)
                popover.windowLostFocus(lost)
                assertEquals(listOf(anchor1), dismissed)
                popover.sync(window, null, TrayStyle.MENU)
                window.isVisible = false
                assertTrue(window.isDisplayable)
                popover.windowLostFocus(lost)
                assertEquals(1, dismissed.size)

                // A loss queued by hide cannot dismiss the next opening before it gains focus.
                popover.sync(window, anchor2, TrayStyle.PANEL)
                window.isVisible = true
                popover.windowLostFocus(lost)
                assertEquals(listOf(anchor1), dismissed)
                val area = workArea(gc.bounds, Toolkit.getDefaultToolkit().getScreenInsets(gc))
                assertEquals(trayPopoverBounds(anchor2.point, TrayStyle.PANEL, area), window.bounds)
                popover.windowGainedFocus(gained)
                popover.sync(window, anchor2, TrayStyle.MENU)
                assertEquals(trayPopoverBounds(anchor2.point, TrayStyle.MENU, area), window.bounds)
                popover.windowLostFocus(lost)
                popover.windowClosing(WindowEvent(window, WindowEvent.WINDOW_CLOSING))
                assertEquals(listOf(anchor1, anchor2), dismissed)
            } finally {
                popover.dispose(window)
            }
            assertFalse(window.isDisplayable)
            popover.windowLostFocus(lost)
            assertEquals(2, dismissed.size)
        }
    }

    @Test fun trayReappliesLogicalBoundsAfterPeerScaleAdjustment() {
        org.junit.Assume.assumeFalse(GraphicsEnvironment.isHeadless())
        val gc = GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration
        val anchor = TrayAnchor(Point(150, 200), gc)
        val popover = TrayPopoverWindow {}
        lateinit var window: ComposeWindow
        SwingUtilities.invokeAndWait { window = popover.create(TrayStyle.PANEL) }
        try {
            SwingUtilities.invokeAndWait {
                window.addNotify()
                popover.sync(window, anchor, TrayStyle.PANEL)
                // Simulate a peer resize and the subsequent AWT monitor notification on a single screen.
                window.setSize(498, 696)
                val change = java.beans.PropertyChangeEvent(window, "graphicsConfiguration", null, gc)
                window.getPropertyChangeListeners(change.propertyName).forEach { it.propertyChange(change) }
            }
            SwingUtilities.invokeAndWait {
                val area = workArea(gc.bounds, Toolkit.getDefaultToolkit().getScreenInsets(gc))
                assertEquals(trayPopoverBounds(anchor.point, TrayStyle.PANEL, area), window.bounds)
            }
        } finally {
            SwingUtilities.invokeAndWait { popover.dispose(window) }
        }
    }

    @Test fun reusedTrayTimesOutEvenWhenComposeShowsItAfterTheUpdateTurn() {
        org.junit.Assume.assumeFalse(GraphicsEnvironment.isHeadless())
        val gc = GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration
        val first = TrayAnchor(Point(150, 200), gc)
        val next = TrayAnchor(Point(180, 210), gc)
        val dismissed = java.util.concurrent.LinkedBlockingQueue<TrayAnchor>()
        val popover = TrayPopoverWindow { dismissed.add(it) }
        lateinit var window: ComposeWindow
        SwingUtilities.invokeAndWait {
            window = popover.create(TrayStyle.MENU)
            window.focusableWindowState = false // Simulate denied foreground activation.
        }
        try {
            SwingUtilities.invokeAndWait {
                popover.sync(window, first, TrayStyle.MENU)
                window.isVisible = true
            }
            SwingUtilities.invokeAndWait {
                window.isVisible = false
                popover.sync(window, null, TrayStyle.MENU)
                popover.sync(window, next, TrayStyle.MENU)
            }
            // Drain queued update callbacks before the second show. No second WINDOW_OPENED fires.
            SwingUtilities.invokeAndWait { window.isVisible = true }
            assertEquals(next, dismissed.poll(5, TimeUnit.SECONDS))
        } finally {
            SwingUtilities.invokeAndWait { popover.dispose(window) }
        }
    }

    @Test fun importCompletionPreservesLaterEditsAndOtherTabs() {
        val batch = ImportDraft(tab = 1, batch = "a\nb")
        val edited = batch.copy(batch = "a\nb\nc")
        assertEquals(edited, edited.afterImport(batch, listOf("b")))
        assertFalse(edited.afterImport(batch).canDismiss(batch))
        assertEquals("b", batch.afterImport(batch, listOf("b")).batch)
        assertTrue(batch.afterImport(batch).canDismiss(batch))
        val single = ImportDraft(url = "https://example.com", name = "one")
        val renamed = single.copy(name = "two")
        assertEquals(renamed, renamed.afterImport(single))
        val switched = single.copy(tab = 2, raw = "other draft").afterImport(single)
        assertEquals("other draft", switched.raw)
        assertFalse(switched.canDismiss(single))
        assertTrue(single.afterImport(single).canDismiss(single))
    }

    @Test fun malformedNamedLinesAreNotSilentlyLostAndBareUrlsKeepPipes() {
        val url = "https://example.com/?filter=a|b"
        val entries = parseBatchSubscriptions("incomplete |\r\n$url")
        assertEquals("incomplete |", entries.first().rawLine)
        assertEquals("", entries.first().url)
        assertEquals(url, entries.last().url)
        assertNull(entries.last().name)
    }

    @Test fun reopenedDialogCannotRacePendingProfileOperation() = runTest {
        val operations = ProfileOperations(this)
        val resume = CompletableDeferred<Unit>()
        val pending = checkNotNull(operations.submit { report -> report("1/2"); resume.await() })
        val dialog = launch { pending.await() }
        testScheduler.runCurrent()
        dialog.cancel()
        assertEquals("1/2", operations.progress.value)
        assertNull(operations.submit { error("must not run") })
        resume.complete(Unit)
        pending.await()
        assertNull(operations.progress.value)
        assertTrue(checkNotNull(operations.submit { true }).await())
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun toastExpiresWithoutAWindowButHoverPausesAndReplacementSurvives() = runTest {
        val controller = DesktopToastController()
        controller.info("notice")
        val item = controller.items.value.single()
        item.paused = true
        val timer = launch { controller.expire(item) { testScheduler.currentTime * 1_000_000 } }
        testScheduler.advanceTimeBy(5000)
        assertEquals(item.durationMs, item.remainingMs)
        item.paused = false
        testScheduler.advanceTimeBy(3250)
        assertEquals(0L, item.remainingMs)
        controller.info("notice")
        timer.join()
        val replacement = controller.items.value.single()
        assertTrue(replacement.id != item.id)
        controller.expire(replacement) { testScheduler.currentTime * 1_000_000 }
        assertTrue(controller.items.value.isEmpty())
    }

    @Test fun outboundTagAndRuleFormattingHideInternalIds() {
        val nodes = mapOf("n_7e0891cfd56611e8" to "🇺🇸 US DMIT-US")
        val groups = mapOf("g_default" to "节点选择")
        assertEquals("DMIT-US", com.wisp.desktop.ui.theme.DesktopFormat.resolveOutboundTag("n_7e0891cfd56611e8", nodes, groups))
        assertEquals("节点选择", com.wisp.desktop.ui.theme.DesktopFormat.resolveOutboundTag("g_default", nodes, groups))
        assertEquals("直连", com.wisp.desktop.ui.theme.DesktopFormat.resolveOutboundTag("direct", nodes, groups))
        assertEquals("拦截", com.wisp.desktop.ui.theme.DesktopFormat.resolveOutboundTag("reject", nodes, groups))
        assertEquals("默认路由", com.wisp.desktop.ui.theme.DesktopFormat.formatRuleLabel("final"))
        assertEquals("广告拦截", com.wisp.desktop.ui.theme.DesktopFormat.formatRuleLabel("rule_set", "wisp_ad_reject"))
        assertEquals("应用分流", com.wisp.desktop.ui.theme.DesktopFormat.formatRuleLabel("process_name"))
    }

    @Test fun officialWispIconsLoadFromResources() {
        val icon256 = loadWispIcon("icons/wisp-256.png")
        val icon64 = loadWispIcon("icons/wisp-64.png")
        assertEquals(256, icon256.width)
        assertEquals(64, icon64.width)
    }

    @Test fun trayLeftClickShowsMainWindowAndOnlyRightClickOpensTrayUi() {
        org.junit.Assume.assumeFalse(GraphicsEnvironment.isHeadless())
        var mainShown = 0
        var trayToggled = 0
        val controller = com.wisp.desktop.ui.WindowsTrayController(
            iconImage = loadWispIcon("icons/wisp-64.png"),
            onShowMainWindow = { mainShown++ },
            onToggleTrayUi = { trayToggled++ },
        )
        val dummyComp = java.awt.Button()
        val leftClick = java.awt.event.MouseEvent(
            dummyComp, java.awt.event.MouseEvent.MOUSE_CLICKED, 0L, 0, 100, 100, 1, false, java.awt.event.MouseEvent.BUTTON1,
        )
        val rightRelease = java.awt.event.MouseEvent(
            dummyComp, java.awt.event.MouseEvent.MOUSE_RELEASED, 0L, 0, 100, 100, 1, true, java.awt.event.MouseEvent.BUTTON3,
        )
        controller.dispatchMouseClick(leftClick)
        assertEquals(1, mainShown)
        assertEquals(0, trayToggled)
        controller.dispatchMouseRelease(rightRelease)
        assertEquals(1, mainShown)
        assertEquals(1, trayToggled)
    }

    @Test fun iconMissesForConcurrentRowsShareOneShellLookup() = runBlocking {
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val loader = AppIconLoader {
            calls.incrementAndGet()
            check(release.await(5, TimeUnit.SECONDS))
            null
        }
        val rows = List(20) {
            async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                loader.load(if (it % 2 == 0) "C:\\Test.exe" else "c:\\test.EXE")
            }
        }
        release.countDown()
        assertTrue(rows.awaitAll().all { it == null })
        assertEquals(1, calls.get())
    }

    @Test fun appIconCacheFiltersUnsafePathsAndBuildsCleanMonograms() {
        assertTrue(WindowsAppIconCache.isSafeLocalExecutablePath("C:\\Program Files\\Chrome\\chrome.exe"))
        assertFalse(WindowsAppIconCache.isSafeLocalExecutablePath("\\\\fileserver\\share\\app.exe"))
        assertFalse(WindowsAppIconCache.isSafeLocalExecutablePath("C:\\temp\\notes.txt"))
        for (path in listOf("app.exe", "C:app.exe", "C:\\..\\app.exe", "C:\\a:app.exe", "//host/share/app.exe")) {
            assertFalse(path, WindowsAppIconCache.isSafeLocalExecutablePath(path))
        }
        assertTrue(WindowsAppIconCache.isSafeLocalExecutablePath("c:/bin/a.EXE"))
        assertEquals("🚀", WindowsAppIconCache.monogramFor("🚀.exe"))
        assertEquals("C", WindowsAppIconCache.monogramFor("chrome.exe"))
        assertEquals("王", WindowsAppIconCache.monogramFor("王者万象棋.exe"))
    }

    @Test fun proxyGroupSemanticIconsClassifyByTypeAndPurpose() {
        assertEquals(
            com.wisp.desktop.ui.components.ProxyGroupIconKind.AUTO_TEST,
            com.wisp.desktop.ui.components.classifyProxyGroupIcon(Group("g_auto", "自动选择", GroupType.URL_TEST)),
        )
        assertEquals(
            com.wisp.desktop.ui.components.ProxyGroupIconKind.AI,
            com.wisp.desktop.ui.components.classifyProxyGroupIcon(Group("g_ai", "AI 专用", GroupType.SELECT)),
        )
        assertEquals(
            com.wisp.desktop.ui.components.ProxyGroupIconKind.MEDIA,
            com.wisp.desktop.ui.components.classifyProxyGroupIcon(Group("g_media", "流媒体影音", GroupType.SELECT)),
        )
        assertEquals(
            com.wisp.desktop.ui.components.ProxyGroupIconKind.SELECTOR,
            com.wisp.desktop.ui.components.classifyProxyGroupIcon(Group("g_def", "节点选择", GroupType.SELECT)),
        )
    }

    @Test fun startupChangeRollsBackExactPreviousValueAndSurvivesDialogCancellation() = runBlocking {
        var value: String? = "previous command"
        val write: (String?) -> Unit = { value = it }
        assertTrue(WindowsStartupManager.applyChange(null, { value }, write) { false }.isFailure)
        assertEquals("previous command", value)
        assertTrue(WindowsStartupManager.applyChange("new", { value }, write) { error("disk") }.isFailure)
        assertEquals("previous command", value)
        val started = CompletableDeferred<Unit>()
        val complete = CompletableDeferred<Unit>()
        var saved = false
        val dialog = launch {
            WindowsStartupManager.applyChange(null, { value }, write) {
                started.complete(Unit)
                complete.await()
                saved = true
                true
            }
        }
        started.await()
        dialog.cancel()
        complete.complete(Unit)
        dialog.join()
        assertTrue(saved)
        assertNull(value)
        assertNull(WindowsStartupManager.buildStartupCommand("Wisp.exe"))
        assertNull(WindowsStartupManager.buildStartupCommand("C:\\Other.exe"))
    }

    @Test fun scheduledRefreshAndRestoreWaitForEditsAndReleaseOnCancellation() = runTest {
        val operations = ProfileOperations(this)
        val resume = CompletableDeferred<Unit>()
        val edit = operations.submit { resume.await() }!!
        val scheduled = async { operations.submitWhenIdle { 42 }.await() }
        testScheduler.runCurrent()
        assertFalse(scheduled.isCompleted)
        resume.complete(Unit)
        edit.await()
        assertEquals(42, scheduled.await())
        val restore = launch { operations.whenIdle { kotlinx.coroutines.awaitCancellation() } }
        testScheduler.runCurrent()
        assertNull(operations.submit { error("overlap") })
        restore.cancel()
        restore.join()
        assertNull(operations.progress.value)
    }

    @Test fun updateMetadataHandlesPrereleasesBuildsAndMissingNotes() {
        val checker = DesktopUpdateChecker
        assertEquals("2.10.1", checker.CURRENT_VERSION)
        assertEquals(0, checker.compareSemver("v2.10.1+build.9", "2.10.1"))
        assertTrue(checker.compareSemver("2.9.0-rc.9", "2.9.0-rc.12") < 0)
        assertTrue(checker.compareSemver("2.9.0", "2.9.0-rc.1") > 0)
        assertTrue(runCatching { checker.compareSemver("invalid", "2.9.0") }.isFailure)
        val release = checker.parseGitHubRelease("""{"tag_name":"v2.10.2+build.2","body":null,"assets":[
            {"name":"Wisp.msi.sha256","browser_download_url":"https://example.org/hash"},
            {"name":"Wisp.msi","browser_download_url":"https://example.org/setup"}]}""", checker.CURRENT_VERSION)
        assertTrue(release.isNewer)
        assertEquals("", release.releaseNotes)
        assertEquals("https://example.org/setup", release.downloadUrl)
        assertEquals("https://example.org/hash", release.sha256AssetUrl)
        assertEquals("Wisp.msi", release.assetName)
        assertTrue(checker.isDirectInstallerUrl("https://example.org/setup", "Wisp.msi"))
        assertFalse(checker.isDirectInstallerUrl("http://example.org/Wisp.msi", "Wisp.msi"))
    }

    @Test fun startupCommandRejectsJavaAndQuotesPackagedWispExe() {
        assertNull(com.wisp.desktop.runtime.WindowsStartupManager.buildStartupCommand("C:\\Program Files\\JDK\\bin\\java.exe"))
        assertNull(com.wisp.desktop.runtime.WindowsStartupManager.buildStartupCommand("C:\\temp\\script.bat"))
        assertEquals(
            "\"C:\\Program Files\\Wisp\\Wisp.exe\" --minimized",
            com.wisp.desktop.runtime.WindowsStartupManager.buildStartupCommand("C:\\Program Files\\Wisp\\Wisp.exe"),
        )
    }

    @Test fun updateCheckerComparesSemverAndRejectsInsecureUrls() {
        assertTrue(com.wisp.desktop.runtime.DesktopUpdateChecker.compareSemver("2.5.0", "2.4.0") > 0)
        assertEquals(0, com.wisp.desktop.runtime.DesktopUpdateChecker.compareSemver("v2.4.0", "2.4.0"))
        assertTrue(com.wisp.desktop.runtime.DesktopUpdateChecker.compareSemver("2.3.9", "2.4.0") < 0)
        assertTrue(com.wisp.desktop.runtime.DesktopUpdateChecker.isSafeHttpsUrl("https://github.com/wispway/wisp/releases"))
        assertFalse(com.wisp.desktop.runtime.DesktopUpdateChecker.isSafeHttpsUrl("http://example.com/Wisp.exe"))
        assertFalse(com.wisp.desktop.runtime.DesktopUpdateChecker.isSafeHttpsUrl("https://user:pass@example.com/Wisp.exe"))
    }

    @Test fun desktopThemeSupportsAllFourAccentPalettesInLightAndDark() {
        val lightAccents = com.wisp.desktop.data.DesktopSettings.ACCENT_THEMES.map { (k, _) ->
            com.wisp.desktop.ui.theme.buildLightDesktopColors(k).accent
        }.toSet()
        val darkAccents = com.wisp.desktop.data.DesktopSettings.ACCENT_THEMES.map { (k, _) ->
            com.wisp.desktop.ui.theme.buildDarkDesktopColors(k).accent
        }.toSet()
        assertEquals(4, lightAccents.size)
        assertEquals(4, darkAccents.size)
    }

    @Test fun terminalProxyCommandFormatsPowerShellCmdBashAndClampsPort() {
        val ps = com.wisp.desktop.ui.theme.DesktopFormat.terminalProxyCommand("powershell", 7890)
        assertTrue(ps.contains("\$env:HTTP_PROXY=\"http://127.0.0.1:7890\""))
        assertTrue(ps.contains("\$env:HTTPS_PROXY=\"http://127.0.0.1:7890\""))
        val cmd = com.wisp.desktop.ui.theme.DesktopFormat.terminalProxyCommand("cmd", 10808)
        assertEquals("set \"HTTP_PROXY=http://127.0.0.1:10808\" && set \"HTTPS_PROXY=http://127.0.0.1:10808\"", cmd)
        val bash = com.wisp.desktop.ui.theme.DesktopFormat.terminalProxyCommand("bash", 99999)
        assertTrue(bash.contains("all_proxy=socks5://127.0.0.1:65535"))
    }

    @Test fun cmdProxyValuesHaveNoTrailingWhitespace() {
        org.junit.Assume.assumeTrue(Platform.isWindows())
        val cmd = com.wisp.desktop.ui.theme.DesktopFormat.terminalProxyCommand("cmd", 10808)
        val process = ProcessBuilder("cmd.exe", "/d", "/q").redirectErrorStream(true).start()
        try {
            process.outputStream.bufferedWriter().use {
                it.write("$cmd\r\necho [%HTTP_PROXY%][%HTTPS_PROXY%]\r\nexit\r\n")
            }
            assertTrue(process.waitFor(5, TimeUnit.SECONDS))
            val output = process.inputStream.bufferedReader().use { it.readText() }
            assertTrue(output.contains("[http://127.0.0.1:10808][http://127.0.0.1:10808]"))
        } finally {
            process.destroyForcibly()
        }
    }

    @Test fun toastControllerSupportsWarningTierAndDuration() {
        val tc = com.wisp.desktop.ui.components.DesktopToastController()
        tc.warning("请先连接代理")
        val item = tc.items.value.single()
        assertEquals(com.wisp.desktop.ui.components.ToastKind.WARNING, item.kind)
        assertEquals(3500L, item.durationMs)
    }

    @Test fun desktopStringsResolveSystemZhAndEnWithAlignedTagline() {
        val zh = com.wisp.desktop.ui.theme.desktopStringsFor(com.wisp.desktop.data.DesktopSettings.LANG_ZH)
        val en = com.wisp.desktop.ui.theme.desktopStringsFor(com.wisp.desktop.data.DesktopSettings.LANG_EN)
        assertEquals("轻盈、克制的多端网络引擎", zh.brandTagline)
        assertEquals("A light, restrained multi-platform network engine", en.brandTagline)
        assertFalse(zh.isEnglish)
        assertTrue(en.isEnglish)
        assertEquals(
            com.wisp.desktop.data.DesktopSettings.LANG_EN,
            com.wisp.desktop.ui.theme.resolveDesktopLanguage(com.wisp.desktop.data.DesktopSettings.LANG_SYSTEM, java.util.Locale.US),
        )
        assertEquals(
            com.wisp.desktop.data.DesktopSettings.LANG_ZH,
            com.wisp.desktop.ui.theme.resolveDesktopLanguage(com.wisp.desktop.data.DesktopSettings.LANG_SYSTEM, java.util.Locale.SIMPLIFIED_CHINESE),
        )
    }

    @Test fun dnsLogParserAndSha256SumsParserWorkCleanly() {
        val entry = com.wisp.desktop.runtime.parseDnsLogLine(
            "INFO[0012] dns: exchanged api.github.com. IN A 140.82.121.6",
            id = 1L,
            nowMs = 1000L,
        )
        org.junit.Assert.assertNotNull(entry)
        assertEquals("api.github.com", entry!!.domain)
        assertEquals("A", entry.recordType)
        assertEquals("140.82.121.6", entry.answer)

        val hash = "a".repeat(64)
        val parsed = DesktopUpdateChecker.parseSha256ForFile("$hash  Wisp-2.5.0.msi\n", "Wisp-2.5.0.msi")
        assertEquals(hash, parsed)
    }
}
