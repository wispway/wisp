package com.wisp.app.ui

import android.content.Context
import android.net.Uri
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val MAX_TEXT_BYTES = 10 * 1024 * 1024

suspend fun readTextFromUri(context: Context, uri: Uri, maxBytes: Int = MAX_TEXT_BYTES): String? = withContext(Dispatchers.IO) {
    runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) return@use null
                out.write(buf, 0, n)
            }
            out.toByteArray().toString(Charsets.UTF_8)
        }
    }.getOrNull()
}

suspend fun writeTextToUri(context: Context, uri: Uri, text: String): Boolean = withContext(Dispatchers.IO) {
    runCatching {
        context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
            out.flush()
            true
        } ?: false
    }.getOrDefault(false)
}

suspend fun fileNameFromUri(context: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
    runCatching {
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()
}

class ExportProvider : FileProvider()

// Share only one private snapshot; another export must not change a previously granted URI.
suspend fun shareTextFile(context: Context, dir: File, name: String, text: String, mime: String): Boolean = runCatching {
    val uri = withContext(Dispatchers.IO) {
        val file = File.createTempFile("wisp-", "." + name.substringAfterLast('.'), dir)
        file.writeText(text)
        FileProvider.getUriForFile(context, "${context.packageName}.exports", file, name)
    }
    val send = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, "分享文件"))
    true
}.getOrDefault(false)

fun suggestedExportName(name: String): String {
    val safe = name.trim().replace(Regex("""[\\/:*?"<>|]"""), "_").take(48).ifBlank { "wisp" }
    return "$safe.wisp.json"
}
