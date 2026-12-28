package com.wisp.desktop.ui.components

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.wisp.core.model.Node
import com.wisp.desktop.ui.dialogs.DesktopModalFrame
import com.wisp.desktop.ui.theme.DesktopFormat
import com.wisp.desktop.ui.theme.LocalDesktopColors
import com.wisp.desktop.ui.theme.WispDesktopType
import kotlin.math.floor

internal fun encodeQrMatrix(content: String): BitMatrix? {
    if (content.isBlank()) return null
    return runCatching {
        val hints = mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to 1,
        )
        QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, hints)
    }.getOrNull()
}

@Composable
fun DesktopQrCodePlate(
    content: String,
    size: Dp = 200.dp,
    modifier: Modifier = Modifier,
) {
    val c = LocalDesktopColors.current
    val matrix = remember(content) { encodeQrMatrix(content) }
    val plateShape = RoundedCornerShape(16.dp)
    Box(
        modifier = modifier
            .size(size)
            .clip(plateShape)
            .background(Color.White)
            .border(1.dp, c.surfaceBorder, plateShape)
            .padding(14.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (matrix != null) {
            Canvas(modifier = Modifier.size(size - 28.dp)) {
                val cols = matrix.width
                val rows = matrix.height
                if (cols <= 0 || rows <= 0) return@Canvas
                val cell = floor(minOf(this.size.width / cols, this.size.height / rows)).coerceAtLeast(1f)
                val offsetX = (this.size.width - cell * cols) / 2f
                val offsetY = (this.size.height - cell * rows) / 2f
                val dark = Color(0xFF0F172A)
                for (y in 0 until rows) {
                    for (x in 0 until cols) {
                        if (matrix.get(x, y)) {
                            drawRect(
                                color = dark,
                                topLeft = Offset(offsetX + x * cell, offsetY + y * cell),
                                size = Size(cell + 0.25f, cell + 0.25f),
                            )
                        }
                    }
                }
            }
        } else {
            Text("无法生成二维码", style = WispDesktopType.caption, color = c.quiet)
        }
    }
}

@Composable
fun NodeShareDialog(
    node: Node,
    shareLink: String,
    visibilityScope: AnimatedVisibilityScope? = null,
    onDismiss: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val toast = LocalDesktopToast.current
    val clipboard = LocalClipboardManager.current
    val cc = DesktopFormat.regionCode(node.name)
    val displayName = DesktopFormat.cleanNodeName(node.name, cc)

    DesktopModalFrame(
        title = "分享节点",
        width = 412.dp,
        onDismiss = onDismiss,
        visibilityScope = visibilityScope,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = displayName,
                    style = WispDesktopType.bodyStrong,
                    color = c.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${node.type.uppercase()}  ${node.server}:${node.port}",
                    style = WispDesktopType.mono.copy(fontSize = 11.5.sp),
                    color = c.mid,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            DesktopQrCodePlate(content = shareLink, size = 204.dp)

            Text(
                text = shareLink,
                style = WispDesktopType.mono.copy(fontSize = 11.sp),
                color = c.mid,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(c.surfaceSubtle)
                    .border(0.75.dp, c.surfaceBorder, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                DesktopButton(
                    text = "关闭",
                    modifier = Modifier.weight(1f),
                    onClick = onDismiss,
                )
                DesktopButton(
                    text = "复制分享链接",
                    primary = true,
                    modifier = Modifier.weight(1.4f),
                    leading = {
                        Icon(
                            imageVector = Icons.Outlined.ContentCopy,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(14.dp),
                        )
                    },
                    onClick = {
                        try {
                            clipboard.setText(AnnotatedString(shareLink))
                            toast.success("已复制分享链接")
                        } catch (_: IllegalStateException) {
                            toast.warning("剪贴板暂不可用")
                        }
                    },
                )
            }
        }
    }
}
