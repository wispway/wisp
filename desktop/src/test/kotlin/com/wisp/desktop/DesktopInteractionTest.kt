package com.wisp.desktop

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.window.WindowScope
import com.wisp.desktop.data.DesktopPaths
import com.wisp.desktop.runtime.DesktopAppGraph
import com.wisp.desktop.ui.components.DesktopSmoothSparkline
import com.wisp.desktop.ui.components.DesktopSpeedSparkTile
import com.wisp.desktop.ui.components.DesktopToastController
import com.wisp.desktop.ui.components.FluidSpeedStream
import com.wisp.desktop.ui.components.LocalDesktopToast
import com.wisp.desktop.ui.components.WispBloomSealButton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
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

    @Test fun expandedProfilesLeaveFooterUsableOnShortWorkAreas() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val graph = DesktopAppGraph(DesktopPaths(tmp.root))
        runBlocking {
            graph.initialize()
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
                        scope.WispDesktopApp(graph, toast, lifecycle, false, {}, {}, {})
                    }
                }
                try {
                    var time = 0L
                    fun settle() = repeat(6) {
                        scene.render(time).close()
                        time += 100_000_000L
                    }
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
}
