package com.wisp.app.feature.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.wisp.app.BuildConfig
import com.wisp.app.R
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispLazyPage
import com.wisp.app.ui.WispPage
import com.wisp.app.ui.WispRow
import com.wisp.app.ui.WispType

@Composable
internal fun AboutScreen(onBack: () -> Unit) {
    val c = LocalWispColors.current
    var showLicense by rememberSaveable { mutableStateOf(false) }
    if (showLicense) {
        LicenseScreen { showLicense = false }
        return
    }
    BackHandler(onBack = onBack)
    WispPage(
        title = "关于", backgroundTint = true,
        actions = { IconTool(WispIcons.Back, "返回设置", onBack) },
    ) {
        Column(
            Modifier.fillMaxWidth().padding(top = 32.dp, bottom = 38.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val shape = RoundedCornerShape(22.dp)
            Box(
                Modifier.size(88.dp).shadow(10.dp, shape, ambientColor = c.accent, spotColor = c.accent)
                    .background(Brush.linearGradient(listOf(Color(0xFF3B95FF), Color(0xFF136FE8), Color(0xFF0B4FC4))), shape)
                    .border(1.dp, Color.White.copy(alpha = 0.24f), shape),
                contentAlignment = Alignment.Center,
            ) {
                Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.size(88.dp).scale(1.28f))
            }
            Spacer(Modifier.height(16.dp))
            Text("Wisp", style = WispType.title, color = c.ink)
            Spacer(Modifier.height(4.dp))
            Text("版本号：${BuildConfig.VERSION_NAME}", style = WispType.label, color = c.mid)
            Spacer(Modifier.height(20.dp))
            Text("为不同应用选择直连或代理。", style = WispType.body, color = c.ink, textAlign = TextAlign.Center)
        }
        Panel(padding = PaddingValues(0.dp)) {
            WispRow(title = "开源许可", onClick = { showLicense = true })
            InsetDivider(16.dp)
            WispRow(title = "开源仓库", value = "暂未公开", chevron = false)
        }
    }
}

@Composable
private fun LicenseScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val paragraphs = remember {
        checkNotNull(BuildConfig::class.java.getResourceAsStream("/wisp-license.txt"))
            .bufferedReader().use { it.readText() }.replace("\r\n", "\n").trim().split("\n\n")
    }
    WispLazyPage(title = "开源许可", actions = { IconTool(WispIcons.Back, "返回关于", onBack) }) {
        items(paragraphs.size) { index ->
            Text(
                paragraphs[index].trim().replace(Regex("\\s+"), " "),
                style = if (index == 0) WispType.bodyStrong else WispType.value,
                color = LocalWispColors.current.ink,
                modifier = Modifier.padding(bottom = 12.dp),
            )
        }
    }
}
