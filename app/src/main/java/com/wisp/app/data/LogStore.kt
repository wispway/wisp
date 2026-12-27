package com.wisp.app.data

import com.wisp.app.corebridge.CoreLogLine
import com.wisp.app.corebridge.logLevelName
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class LogLine(
    val id: Long,
    val level: Int,
    val levelName: String,
    val message: String,
    val timestampMs: Long,
)

/** Removes credentials, share links, complete URLs and secret fields before anything reaches UI, disk or exports. */
object Redactor {
    private val ansi = Regex("\\u001B\\[[0-9;]*m")
    private val uuid = Regex("(?i)\\b[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\\b")
    private val shareLink = Regex("""(?i)\b(vmess|vless|trojan|ss|hysteria2|hy2|tuic|anytls|wireguard|wg|socks5h?|socks)://\S+""")
    private val httpUrl = Regex("""(?i)\b(https?)://([^/\s@]+@)?([^/\s?#]+)([^\s]*)""")
    private val secretField = Regex(
        """(?i)\b(password|passwd|pass|pwd|(?:auth[_-]?|access[_-]?|refresh[_-]?)?token|secret|uuid|(?:private|public|peer[_-]?public|pre[_-]?shared)[_-]?key|psk|pbk|pb|short[_-]?id|sid|authorization)["']?\s*[=:]\s*(?:(?:Bearer|Basic)\s+)?("(?:\\.|[^"\\]++)*+"|'[^']*'|[^\s,;]+)""",
    )

    fun sanitize(text: String): String {
        var s = shareLink.replace(ansi.replace(text, "")) { m -> "${m.groupValues[1]}://[已脱敏]" }
        s = httpUrl.replace(s) { m ->
            val scheme = m.groupValues[1]
            val host = m.groupValues[3]
            val rest = m.groupValues[4]
            val suffix = if (rest.isNotEmpty() && rest != "/") "/…" else rest
            "$scheme://$host$suffix"
        }
        s = secretField.replace(s) { m -> "${m.groupValues[1]}=[已脱敏]" }
        return uuid.replace(s, "[已脱敏]")
    }
}

/** Single ring buffer (2000 lines) shared by the log page, exports and diagnostics (ARCH §4). */
class LogStore {
    private val lock = Any()
    private val buffer = ArrayDeque<LogLine>()
    private var nextId = 1L
    private val _lines = MutableStateFlow<List<LogLine>>(emptyList())
    val lines: StateFlow<List<LogLine>> = _lines.asStateFlow()

    companion object {
        const val MAX_LINES = 2000
        const val LEVEL_ERROR = 2
        const val LEVEL_WARN = 3
        const val LEVEL_INFO = 4
        const val LEVEL_DEBUG = 5
    }

    fun add(level: Int, message: String) {
        append(listOf(LogLine(0, level, logLevelName(level), cleanMessage(message), System.currentTimeMillis())))
    }

    fun addCore(lines: List<CoreLogLine>) {
        if (lines.isEmpty()) return
        val now = System.currentTimeMillis()
        append(
            lines.map { line ->
                LogLine(0, line.level, logLevelName(line.level), cleanMessage(line.message), line.timestampMs.takeIf { it > 0 } ?: now)
            },
        )
    }

    private fun cleanMessage(message: String): String {
        val noAnsi = CORE_ANSI.replace(message, "")
        return Redactor.sanitize(CORE_LEVEL_PREFIX.replace(noAnsi, "")).trimStart()
    }

    private val CORE_ANSI = Regex("\\u001B\\[[0-9;]*m")
    private val CORE_LEVEL_PREFIX = Regex("^(?:TRACE|DEBUG|INFO|WARN|ERROR)\\s*(?=\\[)", RegexOption.IGNORE_CASE)

    private fun append(newLines: List<LogLine>) {
        synchronized(lock) {
            for (l in newLines) {
                buffer.addLast(l.copy(id = nextId++))
                while (buffer.size > MAX_LINES) buffer.removeFirst()
            }
            _lines.value = buffer.toList()
        }
    }

    fun clear() {
        synchronized(lock) {
            buffer.clear()
            _lines.value = emptyList()
        }
    }

    /** Export plain text. Caller has already shown the privacy notice. */
    fun exportText(levelFilter: Int? = null, keyword: String = ""): String {
        val snapshot = _lines.value
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        val kw = keyword.trim()
        return buildString {
            for (line in snapshot) {
                if (levelFilter != null && line.level > levelFilter) continue
                if (kw.isNotEmpty() && !line.message.contains(kw, ignoreCase = true)) continue
                append(fmt.format(Date(line.timestampMs)))
                append(' ')
                append(line.levelName.uppercase(Locale.US).padEnd(5))
                append(' ')
                append(line.message)
                append('\n')
            }
        }
    }
}
