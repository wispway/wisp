package com.wisp.app

import androidx.compose.animation.core.SnapSpec
import androidx.compose.animation.core.SpringSpec
import com.wisp.app.ui.animatorScaleEnabled
import com.wisp.app.ui.effectiveMotionMs
import com.wisp.app.ui.wispSpringSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionTest {
    @Test
    fun animatorScaleZeroDisablesMotionAndPositiveEnablesIt() {
        assertFalse(animatorScaleEnabled(0f))
        assertFalse(animatorScaleEnabled(-1f))
        assertTrue(animatorScaleEnabled(0.5f))
        assertTrue(animatorScaleEnabled(1f))
    }

    @Test
    fun effectiveMotionMsCollapsesToZeroWhenDisabled() {
        assertEquals(240, effectiveMotionMs(240, true))
        assertEquals(0, effectiveMotionMs(240, false))
    }

    @Test
    fun wispSpringSpecSwitchesBetweenSpringAndSnap() {
        assertTrue(wispSpringSpec(true) is SpringSpec)
        assertTrue(wispSpringSpec(false) is SnapSpec)
    }
}
