package com.wisp.app.ui.glass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidGlassTest {
    @Test
    fun `API 26 to 30 and software or low-RAM always use solid legible fallback`() {
        for (sdk in listOf(26, 27, 28, 29, 30)) {
            assertEquals(GlassTier.SOLID, glassTierFor(sdk, hardwareAccelerated = true, lowRamDevice = false))
        }
        assertEquals(GlassTier.SOLID, glassTierFor(35, hardwareAccelerated = false, lowRamDevice = false))
        assertEquals(GlassTier.SOLID, glassTierFor(35, hardwareAccelerated = true, lowRamDevice = true))
    }

    @Test
    fun `API 31-32 use blur and API 33+ use lens refraction on hardware`() {
        assertEquals(GlassTier.BLUR, glassTierFor(31, true, false))
        assertEquals(GlassTier.BLUR, glassTierFor(32, true, false))
        assertEquals(GlassTier.REFRACT, glassTierFor(33, true, false))
        assertEquals(GlassTier.REFRACT, glassTierFor(35, true, false))
    }

    @Test
    fun `lens edge offset is bounded and decays smoothly with distance from rim`() {
        val strength = 28f
        val rim = lensEdgeOffset(0f, strength)
        assertEquals(-strength, rim, 0.001f)
        val d1 = lensEdgeOffset(12f, strength)
        val d2 = lensEdgeOffset(36f, strength)
        assertTrue(d1 > rim && d1 < 0f)
        assertTrue(d2 > d1)
        assertEquals(0f, lensEdgeOffset(-5f, strength), 0f)
        assertEquals(0f, lensEdgeOffset(5f, 0f), 0f)
    }
}
