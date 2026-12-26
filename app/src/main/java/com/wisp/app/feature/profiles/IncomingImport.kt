package com.wisp.app.feature.profiles

import android.content.Intent
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Inbound external share / view payload delivered to Wisp via Android intents (v1.0.0). */
sealed interface IncomingImport {
    val id: Long
    val sourceTitle: String

    data class Text(
        override val id: Long,
        override val sourceTitle: String,
        val raw: String,
        val name: String? = null,
    ) : IncomingImport

    data class FileUri(
        override val id: Long,
        override val sourceTitle: String,
        val uri: Uri,
        val name: String? = null,
    ) : IncomingImport
}

/** Single-slot handoff from MainActivity intents to WispApp / ProfilesScreen. */
object IncomingImportBus {
    private val _pending = MutableStateFlow<IncomingImport?>(null)
    val pending: StateFlow<IncomingImport?> = _pending.asStateFlow()

    fun submit(item: IncomingImport) {
        _pending.value = item
    }

    fun consume(id: Long) {
        if (_pending.value?.id == id) _pending.value = null
    }

    /** Extracts a share or open-with import from [intent], or null for ordinary launcher launches. */
    fun extract(intent: Intent?): IncomingImport? {
        if (intent == null) return null
        if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return null
        val id = System.nanoTime()
        return when (intent.action) {
            Intent.ACTION_SEND -> {
                val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim()?.takeIf { it.isNotEmpty() }
                val stream: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                if (stream != null) {
                    IncomingImport.FileUri(id, "系统分享", stream, subject)
                } else {
                    val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return null
                    IncomingImport.Text(id, "系统分享", text, subject)
                }
            }
            Intent.ACTION_VIEW -> {
                val uri = intent.data ?: return null
                val scheme = uri.scheme?.lowercase().orEmpty()
                when (scheme) {
                    "vless", "vmess", "trojan", "ss", "hysteria2", "hy2", "tuic", "anytls", "wireguard", "wg", "socks", "socks5", "socks5h" ->
                        IncomingImport.Text(id, "外部链接", uri.toString(), null)
                    "content", "file" ->
                        IncomingImport.FileUri(id, "打开文件", uri, null)
                    else -> null
                }
            }
            else -> null
        }
    }
}
