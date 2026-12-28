package com.wisp.app.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.WispApplication
import com.wisp.app.feature.profiles.IncomingImportBus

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
        if (savedInstanceState == null) {
            handleExternalIntent(intent)
        }
        setContent {
            val graph = (application as WispApplication).graph
            val settings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = null)
            val dark = settings?.darkTheme
            WispTheme(darkOverride = dark, accentKey = settings?.accentTheme) {
                SystemBarsEffect(dark = dark ?: isSystemInDarkTheme())
                WispApp(graph)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleExternalIntent(intent)
    }

    private fun handleExternalIntent(incoming: Intent?) {
        if (com.wisp.app.service.cloud.AndroidOAuthBus.handleIntent(incoming)) {
            incoming?.action = null
            incoming?.data = null
            return
        }
        val shortcutAction = incoming?.getStringExtra(com.wisp.app.shortcut.ShortcutCommandBus.EXTRA_SHORTCUT_ACTION)
        if (!shortcutAction.isNullOrBlank()) {
            com.wisp.app.shortcut.ShortcutCommandBus.submit(shortcutAction)
            incoming.removeExtra(com.wisp.app.shortcut.ShortcutCommandBus.EXTRA_SHORTCUT_ACTION)
            return
        }
        val extracted = IncomingImportBus.extract(incoming) ?: return
        IncomingImportBus.submit(extracted)
        // Prevent activity recreation from re-delivering the same external import.
        incoming?.action = null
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
