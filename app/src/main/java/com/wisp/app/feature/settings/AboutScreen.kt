package com.wisp.app.feature.settings

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wisp.app.BuildConfig
import com.wisp.app.R
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.RowSymbol
import com.wisp.app.ui.StatusPill
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispLazyPage
import com.wisp.app.ui.WispPage
import com.wisp.app.ui.WispRow
import com.wisp.app.ui.WispType

private const val WISP_GITHUB_URL = "https://github.com/wispway/wisp"

@Composable
internal fun AboutScreen(onBack: () -> Unit) {
    val c = LocalWispColors.current
    val context = LocalContext.current
    var showLicense by rememberSaveable { mutableStateOf(false) }
    if (showLicense) {
        LicenseScreen { showLicense = false }
        return
    }
    BackHandler(onBack = onBack)

    WispPage(
        title = "关于",
        onBack = onBack,
        backgroundTint = true,
    ) {
        // Editorial Surge-grade brand centerpiece card
        Panel(padding = PaddingValues(0.dp)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 22.dp, vertical = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val iconShape = RoundedCornerShape(22.dp)
                Box(
                    modifier = Modifier
                        .size(84.dp)
                        .shadow(14.dp, iconShape, ambientColor = c.accent.copy(alpha = 0.4f), spotColor = c.accent.copy(alpha = 0.4f))
                        .clip(iconShape)
                        .background(
                            Brush.linearGradient(
                                listOf(Color(0xFF42A1FF), Color(0xFF0A6CFF), Color(0xFF0648B8)),
                            ),
                        )
                        .border(0.8.dp, Color.White.copy(alpha = 0.28f), iconShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painter = painterResource(R.drawable.ic_launcher_foreground),
                        contentDescription = null,
                        modifier = Modifier.size(84.dp).scale(1.26f),
                    )
                }
                Spacer(Modifier.height(16.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Text(
                        "Wisp",
                        style = WispType.title.copy(fontSize = 26.sp),
                        color = c.ink,
                    )
                    Spacer(Modifier.width(8.dp))
                    StatusPill(text = "v${BuildConfig.VERSION_NAME}", tone = StatusTone.ACCENT)
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "清晰、可控的现代网络代理工具",
                    style = WispType.label,
                    color = c.mid,
                    textAlign = TextAlign.Center,
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        // Open-source links with crisp GitHub Invertocat mark
        Panel(padding = PaddingValues(0.dp)) {
            WispRow(
                title = "开源仓库",
                subtitle = "github.com/wispway/wisp",
                leading = {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(if (c.dark) Color.White.copy(alpha = 0.10f) else Color(0xFF0D1017).copy(alpha = 0.06f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            WispIcons.GitHub,
                            contentDescription = "GitHub",
                            tint = c.ink,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                },
                trailing = {
                    Icon(
                        WispIcons.ExternalLink,
                        contentDescription = "打开 GitHub",
                        tint = c.quiet,
                        modifier = Modifier.size(16.dp),
                    )
                },
                chevron = false,
                onClick = {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(WISP_GITHUB_URL))
                    runCatching { context.startActivity(intent) }
                        .onFailure { Toast.makeText(context, "未找到可用的浏览器应用", Toast.LENGTH_SHORT).show() }
                },
            )
            InsetDivider(start = 56.dp)
            WispRow(
                title = "开源许可",
                value = "GPL-3.0",
                leading = { RowSymbol(WispIcons.Shield, tint = c.mid) },
                onClick = { showLicense = true },
            )
        }

        Spacer(Modifier.height(18.dp))
        Text(
            "本机优先 · 不上传配置、凭据与流量记录",
            style = WispType.caption,
            color = c.quiet,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )
    }
}

@Composable
private fun LicenseScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val paragraphs = remember {
        checkNotNull(BuildConfig::class.java.getResourceAsStream("/wisp-license.txt"))
            .bufferedReader().use { it.readText() }.replace("\r\n", "\n").trim().split("\n\n")
    }
    WispLazyPage(title = "开源许可", onBack = onBack) {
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
