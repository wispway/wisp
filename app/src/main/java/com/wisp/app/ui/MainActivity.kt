package com.wisp.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.graphics.toArgb
import com.wisp.app.WispApplication

class MainActivity : ComponentActivity() {
    override fun onStart() {
        super.onStart()
        (application as? WispApplication)?.graph?.controller?.setUiForeground(true)
    }

    override fun onStop() {
        (application as? WispApplication)?.graph?.controller?.setUiForeground(false)
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val graph = (application as WispApplication).graph
            val settings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = null)
            val dark = settings?.darkTheme
            WispTheme(darkOverride = dark) {
                SystemBarsEffect(dark = dark ?: isSystemInDarkTheme())
                WispApp(graph)
            }
        }
    }
}

/**
 * Keeps the system bar area and glyphs in step with the in-app appearance. The window background
 * follows the resolved palette so the status/navigation bar strips never show the other theme's paper.
 */
@Composable
private fun SystemBarsEffect(dark: Boolean) {
    val view = androidx.compose.ui.platform.LocalView.current
    LaunchedEffect(dark) {
        val window = (view.context as? android.app.Activity)?.window ?: return@LaunchedEffect
        val paper = if (dark) DarkWispColors.paper else LightWispColors.paper
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(paper.toArgb()))
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
}
