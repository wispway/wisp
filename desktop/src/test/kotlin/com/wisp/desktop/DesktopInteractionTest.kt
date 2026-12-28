package com.wisp.desktop

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowScope
import com.wisp.core.model.Targets
import com.wisp.desktop.cloud.DesktopAuthConfig
import com.wisp.desktop.data.DesktopProfileState
import com.wisp.desktop.data.DesktopRuntimeState
import com.wisp.desktop.data.DesktopSettings
import com.wisp.desktop.data.LiveConnection
import com.wisp.desktop.data.DesktopPaths
import com.wisp.desktop.runtime.DesktopAppGraph
import com.wisp.desktop.runtime.DesktopUpdateInfo
import com.wisp.desktop.ui.components.DesktopWelcomeKind
import com.wisp.desktop.ui.components.DesktopWelcomeOverlay
import com.wisp.desktop.ui.components.DesktopSmoothSparkline
import com.wisp.desktop.ui.components.DesktopSpeedSparkTile
import com.wisp.desktop.ui.components.DesktopToastController
import com.wisp.desktop.ui.components.FluidSpeedStream
import com.wisp.desktop.ui.components.LocalDesktopToast
import com.wisp.desktop.ui.components.SlidingSegmentedControl
import com.wisp.desktop.ui.components.StackedDualSpeedStream
import com.wisp.desktop.ui.components.ToastKind
import com.wisp.desktop.ui.components.WispBloomSealButton
import com.wisp.desktop.ui.dialogs.DesktopModalFrame
import com.wisp.desktop.ui.dialogs.InstallerDownload
import com.wisp.desktop.ui.dialogs.InvitePolicy
import com.wisp.desktop.ui.dialogs.rememberInstallerDownload
import com.wisp.desktop.ui.dialogs.SettingsDialog
import com.wisp.desktop.ui.dialogs.registrationConfig
import com.wisp.desktop.ui.screens.ActivityScreen
import com.wisp.desktop.ui.screens.OverviewScreen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.Frame
import java.awt.GraphicsEnvironment
import javax.swing.SwingUtilities

@OptIn(ExperimentalComposeUiApi::class)
class DesktopInteractionTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun ImageComposeScene.click(x: Float, y: Float) {
        val point = Offset(x, y)
        sendPointerEvent(PointerEventType.Move, point)
        sendPointerEvent(PointerEventType.Press, point, button = PointerButton.Primary)
        sendPointerEvent(PointerEventType.Release, point, button = PointerButton.Primary)
    }

    @Test fun sealDoesNotQueueAnotherStartWhileStoppingOrAnimateForeverAtRest() {
        val busy = mutableStateOf(true)
        var clicks = 0
        val scene = ImageComposeScene(70, 70) {
            WispBloomSealButton(false, busy.value, { clicks++ })
        }
        try {
            scene.render(0L).close()
            scene.click(35f, 35f)
            assertEquals(0, clicks)
            busy.value = false
            scene.render(100_000_000L).close()
            scene.click(35f, 35f)
            assertEquals(1, clicks)
            repeat(8) { scene.render((it + 1) * 500_000_000L).close() }
            assertFalse(scene.hasInvalidations())
        } finally {
            scene.close()
        }
    }

    @Test fun speedTileShimmerStopsAfterFirstSampleEvenWhenIdle() {
        val history = mutableStateOf(emptyList<Long>())
        val scene = ImageComposeScene(166, 128) {
            DesktopSpeedSparkTile("↑ 上传", "0", "B/s", "累计 0 B", history.value, Color.Blue, history.value.isEmpty())
        }
        try {
            repeat(3) { scene.render(it * 100_000_000L).close() }
            assertTrue(scene.hasInvalidations())
            history.value = listOf(0L)
            repeat(8) { scene.render((it + 1) * 500_000_000L).close() }
            assertFalse(scene.hasInvalidations())
        } finally {
            scene.close()
        }
    }

    @Test fun fluidSpeedStreamStopsShimmerAfterFirstSample() {
        val history = mutableStateOf(emptyList<Long>())
        val scene = ImageComposeScene(220, 124) {
            FluidSpeedStream("↓ 下载", "0", "B/s", "累计 0 B", history.value, Color.Blue, history.value.isEmpty())
        }
        try {
            repeat(3) { scene.render(it * 100_000_000L).close() }
            assertTrue(scene.hasInvalidations())
            history.value = listOf(0L)
            repeat(8) { scene.render((it + 1) * 500_000_000L).close() }
            assertFalse(scene.hasInvalidations())
        } finally {
            scene.close()
        }
    }

    @Test fun stackedSpeedStreamSettlesAfterFirstSampleAndDrawsBothDirections() {
        val history = mutableStateOf(emptyList<Long>())
        val scene = ImageComposeScene(270, 160) {
            StackedDualSpeedStream(
                "↓ Download", "0", "B/s", "↑ Upload", "0", "B/s",
                history.value, history.value.map { it / 2 }, Color.Blue, Color.Red,
                warmingUp = history.value.isEmpty(), modifier = Modifier.height(160.dp),
            )
        }
        try {
            repeat(3) { scene.render(it * 100_000_000L).close() }
            assertTrue(scene.hasInvalidations())
            history.value = List(24) { 1_000_000L }
            repeat(8) { scene.render((it + 1) * 500_000_000L).close() }
            assertFalse(scene.hasInvalidations())
            scene.render(5_000_000_000L).use { image ->
                Bitmap.makeFromImage(image).use { pixels ->
                    val colors = (128 until 160).map { pixels.getColor(135, it) }.filter { it ushr 24 > 100 }
                    assertTrue(colors.any { it and 0xff > 200 })
                    assertTrue(colors.any { (it ushr 16) and 0xff > 200 })
                }
            }
        } finally {
            scene.close()
        }
    }

    @Test fun sparklineDoesNotClipBothPlateausDuringAnUpwardScaleTransition() {
        val history = mutableStateOf(listOf(1L))
        val scene = ImageComposeScene(230, 32) { DesktopSmoothSparkline(history.value, Color.Blue) }
        try {
            scene.render(0L).close()
            history.value = List(12) { 500_000L } + List(12) { 1_000_000L }
            scene.render(100_000_000L).use { image ->
                Bitmap.makeFromImage(image).use { pixels ->
                    // The half-height plateau must not touch the 4px top padding.
                    assertEquals(0, pixels.getColor(50, 4) ushr 24)
                    assertTrue(pixels.getColor(50, 17) ushr 24 > 100)
                    assertTrue(pixels.getColor(180, 4) ushr 24 > 100)
                }
            }
        } finally {
            scene.close()
        }
    }

    @Test fun closingModalBlocksInputUntilDisposed() {
        val visible = mutableStateOf(true)
        var clicks = 0
        val scene = ImageComposeScene(500, 400) {
            AnimatedVisibility(visible.value, exit = fadeOut()) {
                DesktopModalFrame("Test", onDismiss = { visible.value = false }, visibilityScope = this) {
                    Box(Modifier.fillMaxWidth().height(100.dp).clickable { clicks++ })
                }
            }
        }
        try {
            repeat(4) { scene.render(it * 100_000_000L).close() }
            scene.click(250f, 220f)
            assertEquals(1, clicks)
            visible.value = false
            scene.render(400_000_000L).close()
            scene.render(430_000_000L).close()
            scene.click(250f, 220f)
            assertEquals(1, clicks)
        } finally {
            scene.close()
        }
    }

    @Test fun registrationRefreshesOnRetryAndReentryWithoutAssumingOpenRegistration() {
        val attempt = mutableStateOf(0)
        val active = mutableStateOf(true)
        val first = CompletableDeferred<DesktopAuthConfig>()
        var reads = 0
        var current: InvitePolicy? = null
        val scene = ImageComposeScene(100, 100) {
            current = if (active.value) registrationConfig(attempt.value, registering = true) {
                when (++reads) {
                    1 -> first.await()
                    2 -> DesktopAuthConfig(false)
                    else -> null
                }
            }.policy else null
        }
        try {
            var time = 0L
            fun settle() = repeat(4) { scene.render(time).close(); time += 100_000_000L }
            settle()
            assertEquals(InvitePolicy.Loading, current)
            assertFalse(current!!.accepts(""))
            first.complete(DesktopAuthConfig(true))
            settle()
            assertEquals(InvitePolicy.Required, current)
            assertFalse(current!!.accepts(" "))
            assertTrue(current!!.accepts("CODE"))
            attempt.value++
            settle()
            assertEquals(InvitePolicy.Optional, current)
            assertTrue(current!!.accepts(""))
            active.value = false
            settle()
            active.value = true
            settle()
            assertEquals(InvitePolicy.Unknown, current)
            assertTrue(current!!.accepts(""))
            assertEquals(3, reads)
        } finally {
            scene.close()
        }
    }

    @Test fun refreshedProfileCannotKeepAnInvisibleRegionFilter() {
        val regions = mutableStateOf(listOf("HK", "JP"))
        lateinit var filter: androidx.compose.runtime.MutableState<String?>
        val scene = ImageComposeScene(100, 100) {
            filter = com.wisp.desktop.ui.screens.rememberRegionFilter("profile", "group", regions.value)
        }
        try {
            scene.render(0L).close()
            filter.value = "JP"
            Snapshot.withMutableSnapshot { regions.value = listOf("HK") }
            scene.render(100_000_000L).close()
            assertNull(filter.value)
        } finally {
            scene.close()
        }
    }

    @Test fun recentHostStillRendersAtMinimumWindowWidth() {
        val graph = DesktopAppGraph(DesktopPaths(tmp.root))
        runBlocking { graph.initialize() }
        val connection = mutableStateOf(LiveConnection(
            id = "1", process = "test.exe", host = "aaa.test", port = "443", network = "TCP",
            rule = "final", rulePayload = "", chains = listOf("direct"), downloadBytes = 1,
            uploadBytes = 0, startEpochMs = 0,
        ))
        // 980 dp window minus the 230 dp sidebar and 10 dp end inset.
        val scene = ImageComposeScene(740, 850) {
            OverviewScreen(graph, DesktopSettings(), DesktopProfileState(),
                DesktopRuntimeState(connections = listOf(connection.value)), {}, {}, {})
        }
        try {
            var time = 0L
            fun frame(): ByteArray {
                repeat(4) { scene.render(time).close(); time += 100_000_000L }
                return scene.render(time).use { image -> image.encodeToData()!!.use { it.bytes } }
            }
            val before = frame()
            assertTrue(before.contentEquals(frame()))
            connection.value = connection.value.copy(host = "zzz.test")
            assertFalse(before.contentEquals(frame()))
        } finally {
            scene.close()
            graph.shutdownBlocking()
        }
    }

    @Test fun profileEditsCannotBypassAPendingImport() = runBlocking {
        val graph = DesktopAppGraph(DesktopPaths(tmp.root))
        graph.initialize()
        try {
            val gate = CompletableDeferred<Unit>()
            val pending = checkNotNull(graph.profileOperations.submit { gate.await() })
            assertNull(graph.submitProfileEdit { error("must not run during import") })
            gate.complete(Unit)
            pending.await()
            assertTrue(checkNotNull(graph.submitProfileEdit { true }).await())
        } finally {
            graph.shutdown()
        }
    }

    @Test fun installerDownloadIsSingleFlightAndStopsOnReplacementOrDialogExit() {
        val update = mutableStateOf(DesktopUpdateInfo("3", "", "https://example.org/setup.exe", isNewer = true))
        val exiting = mutableStateOf(false)
        lateinit var download: InstallerDownload
        val scene = ImageComposeScene(100, 100) {
            download = rememberInstallerDownload(update.value, exiting.value)
        }
        try {
            var time = 0L
            fun settle() = repeat(4) { scene.render(time).close(); time += 100_000_000L }
            settle()
            repeat(2) { attempt ->
                val gate = CompletableDeferred<Unit>()
                var starts = 0
                var stopped = false
                var launched = false
                repeat(2) {
                    download.start(fetch = { report ->
                        starts++
                        report(.5f)
                        try { gate.await() } finally { stopped = true }
                        Result.success(tmp.root)
                    }) { launched = true }
                }
                settle()
                assertEquals(1, starts)
                assertEquals(.5f, download.progress)
                if (attempt == 0) update.value = update.value.copy(versionName = "4") else exiting.value = true
                settle()
                assertTrue(stopped)
                gate.complete(Unit)
                settle()
                assertFalse(launched)
                assertNull(download.progress)
            }
        } finally {
            scene.close()
        }
    }

    @Test fun updateChecksSurviveTrayRestoreAndDoNotPublishFromAnOldSource() {
        val lifecycle = DesktopWindowLifecycle(initialVisible = false)
        val toast = DesktopToastController()
        val endpoint = mutableStateOf("first")
        val pending = CompletableDeferred<Result<DesktopUpdateInfo>>()
        val newer = DesktopUpdateInfo("3.0", "", "https://example.org", isNewer = true)
        val calls = mutableListOf<String?>()
        lateinit var updates: DesktopUpdates
        val scene = ImageComposeScene(100, 100) {
            updates = rememberDesktopUpdates(lifecycle, endpoint.value, toast) { source ->
                calls.add(source)
                when (calls.size) {
                    1 -> pending.await()
                    2 -> Result.success(newer)
                    else -> Result.success(newer.copy(isNewer = false))
                }
            }
        }
        try {
            var time = 0L
            fun settle() = repeat(4) { scene.render(time).close(); time += 100_000_000L }
            settle()
            assertTrue(calls.isEmpty())
            lifecycle.show()
            settle()
            assertTrue(updates.checking)
            updates.refresh()
            lifecycle.close(true, true)
            settle()
            lifecycle.show()
            settle()
            assertEquals(listOf("first"), calls)
            endpoint.value = "second"
            settle()
            pending.complete(Result.success(newer.copy(versionName = "4.0")))
            settle()
            assertEquals(newer, updates.available)
            assertTrue(toast.items.value.isEmpty())
            updates.refresh()
            updates.refresh()
            settle()
            assertEquals(listOf("first", "second", "second"), calls)
            assertNull(updates.available)
            assertFalse(updates.checking)
            assertEquals("当前已是最新版本", toast.items.value.single().message)
        } finally {
            scene.close()
        }
    }

    @Test fun postUpdateContinueIsNotClickableUnderTheBloom() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val graph = DesktopAppGraph(DesktopPaths(tmp.root))
        try {
            SwingUtilities.invokeAndWait {
                val scope = object : WindowScope { override val window = Frame() }
                val skip = mutableStateOf(false)
                var finished = false
                val toast = DesktopToastController()
                val scene = ImageComposeScene(1000, 760) {
                    CompositionLocalProvider(LocalDesktopToast provides toast) {
                        scope.DesktopWelcomeOverlay(
                            DesktopWelcomeKind.POST_UPDATE, graph, androidx.compose.runtime.rememberCoroutineScope(),
                            exiting = false, skipInitialBloom = skip.value, onMinimize = {}, onClose = {},
                            onFinish = { finished = true },
                        )
                    }
                }
                try {
                    var time = 0L
                    fun settle() = repeat(8) { scene.render(time).close(); time += 100_000_000L }
                    fun clickContinue() {
                        for (y in 500..720 step 16) scene.click(720f, y.toFloat())
                    }
                    scene.render(time).close() // First, fully opaque bloom frame.
                    clickContinue()
                    assertFalse(finished)
                    skip.value = true
                    settle()
                    clickContinue()
                    assertTrue(finished)
                } finally {
                    scene.close()
                    scope.window.dispose()
                }
            }
        } finally {
            graph.shutdownBlocking()
        }
    }

    @Test fun expandedProfilesLeaveFooterUsableOnShortWorkAreas() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val graph = DesktopAppGraph(DesktopPaths(tmp.root))
        runBlocking {
            graph.initialize()
            graph.settingsStore.update { it.copy(lastSeenWelcomeVersion = "0.1") }
            repeat(6) {
                graph.profileStore.importFromText("socks://198.51.100.1:1080#Test", "Test $it").getOrThrow()
            }
        }
        try {
            SwingUtilities.invokeAndWait {
                val lifecycle = DesktopWindowLifecycle()
                val scope = object : WindowScope { override val window = Frame() }
                val toast = DesktopToastController()
                val scene = ImageComposeScene(1000, 540) {
                    CompositionLocalProvider(LocalDesktopToast provides toast) {
                        scope.WispDesktopApp(graph, toast, lifecycle, false, {}, {}, {}, DesktopUpdates(null, false) {})
                    }
                }
                try {
                    var time = 0L
                    fun settle() = repeat(6) {
                        scene.render(time).close()
                        time += 100_000_000L
                    }
                    settle()
                    // The old launch screen let clicks go straight through its opaque left side.
                    scene.click(197f, 504f)
                    assertFalse(lifecycle.settingsVisible)
                    lifecycle.dismissWelcome(graph)
                    scene.render(time).close()
                    time += 60_000_000L
                    scene.render(time).close()
                    scene.click(197f, 504f) // Still covered during the exit fade.
                    assertFalse(lifecycle.settingsVisible)
                    settle()
                    scene.click(80f, 80f) // Profile picker
                    settle()
                    scene.click(197f, 504f) // Bottom-right gear inside the sidebar
                    assertTrue(lifecycle.settingsVisible)
                } finally {
                    scene.close()
                    scope.window.dispose()
                }
            }
        } finally {
            graph.shutdownBlocking()
        }
    }

    @Test fun terminalCopyRejectsReservedPortsAndHandlesABusyWindowsClipboard() {
        val graph = DesktopAppGraph(DesktopPaths(tmp.root))
        runBlocking { graph.initialize() }
        val toast = DesktopToastController()
        val port = mutableStateOf(com.wisp.core.compile.ProbeSpec.BASE_PORT)
        val writes = mutableListOf<String>()
        val clipboard = object : ClipboardManager {
            override fun getText(): AnnotatedString? = null
            override fun setText(annotatedString: AnnotatedString) {
                writes.add(annotatedString.text)
                if (writes.size == 1) error("busy")
            }
        }
        val scene = ImageComposeScene(676, 544) {
            CompositionLocalProvider(LocalClipboardManager provides clipboard, LocalDesktopToast provides toast) {
                SettingsDialog(graph, DesktopSettings(mixedPort = port.value), DesktopRuntimeState(), null, false, {}) {}
            }
        }
        try {
            var time = 0L
            fun settle() = repeat(6) { scene.render(time).close(); time += 100_000_000L }
            settle()
            scene.click(80f, 115f) // 运行与常规
            settle()
            scene.click(590f, 400f) // 复制命令
            assertTrue(writes.isEmpty())
            port.value = 10808
            settle()
            scene.click(590f, 400f)
            assertEquals(ToastKind.WARNING, toast.items.value.single().kind)
            scene.click(590f, 400f)
            assertEquals(ToastKind.SUCCESS, toast.items.value.last().kind)
            assertEquals(2, writes.size)
            assertTrue(writes.last().contains("127.0.0.1:10808"))
        } finally {
            scene.close()
            graph.shutdownBlocking()
        }
    }

    @Test fun shortInspectorKeepsProcessActionsUsableWithoutRetargetingAnActivePress() {
        val graph = DesktopAppGraph(DesktopPaths(tmp.root))
        runBlocking { graph.initialize() }
        val connection = mutableStateOf(LiveConnection(
            id = "1", process = "first.exe", host = "very-long-subdomain.example.test", port = "443",
            network = "TCP", rule = "domain", rulePayload = "example.test", chains = listOf("direct"),
            downloadBytes = 1, uploadBytes = 0, startEpochMs = 0, destinationIp = "192.0.2.1",
        ))
        var renderedId: String? = null
        val scene = ImageComposeScene(740, 380) {
            val displayed = connection.value
            ActivityScreen(graph, DesktopRuntimeState(connections = listOf(displayed)))
            androidx.compose.runtime.SideEffect { renderedId = displayed.id }
        }
        try {
            var time = 0L
            // Rendering five frames can outrun snapshot notifications. A release on the old row
            // is a valid click, so wait for the intended row before sending each pointer event.
            fun settle() = runBlocking {
                val expectedId = connection.value.id
                withTimeout(5000) {
                    do {
                        scene.render(time).close()
                        time += 100_000_000L
                        if (renderedId != expectedId) kotlinx.coroutines.delay(5)
                    } while (renderedId != expectedId)
                }
            }
            settle()
            val point = Offset(490f, 320f)
            scene.sendPointerEvent(PointerEventType.Press, point, button = PointerButton.Primary)
            connection.value = connection.value.copy(id = "2", process = "other.exe")
            settle()
            scene.sendPointerEvent(PointerEventType.Release, point, button = PointerButton.Primary)
            connection.value = connection.value.copy(id = "3", process = "third.exe")
            settle()
            scene.click(point.x, point.y)
            runBlocking {
                withTimeout(5000) { graph.policyStore.state.first { "third.exe" in it.global.appPolicies } }
            }
            assertEquals(mapOf("third.exe" to Targets.DIRECT), graph.policyStore.current().global.appPolicies)
        } finally {
            scene.close()
            graph.shutdownBlocking()
        }
    }

    @Test fun segmentedThumbTracksPhysicalBoundsAndDoesNotInventASelection() {
        val selected = mutableStateOf("group") // Synced service target not represented by a preset.
        val scene = ImageComposeScene(300, 50) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                Box {
                    SlidingSegmentedControl(
                        items = listOf("default" to "A", "proxy" to "B"), selected = selected.value,
                        onSelect = { selected.value = it }, fillWidth = true,
                    )
                }
            }
        }
        try {
            var time = 0L
            fun thumbPixels(): Pair<Boolean, Boolean> {
                repeat(10) { scene.render(time).close(); time += 100_000_000L }
                return scene.render(time).use { image ->
                    Bitmap.makeFromImage(image).use { pixels ->
                        (pixels.getColor(25, 15) == -1) to (pixels.getColor(275, 15) == -1)
                    }
                }
            }
            assertEquals(false to false, thumbPixels())
            scene.click(275f, 15f)
            assertEquals("default", selected.value)
            assertEquals(false to true, thumbPixels())
            scene.click(25f, 15f)
            assertEquals(true to false, thumbPixels())
            assertFalse(scene.hasInvalidations())
        } finally {
            scene.close()
        }
    }

    @Test fun brandIconsAndSlidingSegmentedControlRenderCrisply() {
        val scene = ImageComposeScene(480, 220) {
            com.wisp.desktop.ui.theme.WispDesktopTheme(darkOverride = false) {
                Column(
                    modifier = Modifier
                        .background(Color(0xFFF6F8FC))
                        .padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(24.dp),
                    ) {
                        com.wisp.desktop.ui.components.ConnectivityBrandIcon("Google", 48.dp)
                        com.wisp.desktop.ui.components.ConnectivityBrandIcon("GitHub", 48.dp)
                        com.wisp.desktop.ui.components.ConnectivityBrandIcon("OpenAI", 48.dp)
                        com.wisp.desktop.ui.components.ConnectivityBrandIcon("YouTube", 48.dp)
                    }
                    com.wisp.desktop.ui.components.SlidingSegmentedControl(
                        items = listOf("a" to "跟随系统", "b" to "浅色", "c" to "深色"),
                        selected = "b",
                        onSelect = {},
                    )
                }
            }
        }
        try {
            var time = 0L
            repeat(5) { scene.render(time).close(); time += 100_000_000L }
            val png = scene.render(time).use { image -> image.encodeToData()!!.use { it.bytes } }
            assertTrue(png.size > 500)
            val exportPath = System.getenv("WISP_RENDER_BRAND_CHECK")
            if (!exportPath.isNullOrBlank()) {
                java.io.File(exportPath).apply { parentFile?.mkdirs(); writeBytes(png) }
            }
        } finally {
            scene.close()
        }
    }
}
