package com.wisp.app.feature.profiles

import com.wisp.app.ui.*

import androidx.compose.runtime.saveable.rememberSaveable
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.wisp.app.AppGraph
import com.wisp.app.data.ProfileIndex
import com.wisp.app.data.ProfileSummary
import com.wisp.app.data.SubFetchException
import com.wisp.app.service.RunState
import com.wisp.core.model.Codes
import com.wisp.core.model.Diagnostic
import com.wisp.core.model.ImportReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class ImportKind { URL, PASTE }
private enum class ExportAction { SAVE, SHARE }

@Composable
fun ProfilesScreen(
    graph: AppGraph,
    index: ProfileIndex,
    state: RunState,
    onOpenHome: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf<String?>(null) }
    var reportTitle by remember { mutableStateOf<String?>(null) }
    var report by remember { mutableStateOf<ImportReport?>(null) }
    var importKind by remember { mutableStateOf<ImportKind?>(null) }
    var pendingExportId by rememberSaveable { mutableStateOf<String?>(null) }
    var updateById by rememberSaveable { mutableStateOf<String?>(null) }
    var renameTarget by remember { mutableStateOf<ProfileSummary?>(null) }
    var deleteTarget by remember { mutableStateOf<ProfileSummary?>(null) }
    var exportTarget by remember { mutableStateOf<Pair<ProfileSummary, ExportAction>?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var showLocalUpdateChoice by remember { mutableStateOf(false) }
    var updateChoiceTarget by remember { mutableStateOf<ProfileSummary?>(null) }
    var localUpdatePaste by remember { mutableStateOf<String?>(null) }
    var localUpdatePasteText by remember { mutableStateOf("") }

    fun toast(msg: String) {
        notice = msg
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }

    val importFileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                busy = "正在读取文件并导入…"
                val text = readTextFromUri(context, uri)
                if (text.isNullOrBlank()) {
                    busy = null
                    reportTitle = "导入文件"
                    report = ImportReport(ok = false, errors = listOf(Diagnostic(Codes.E_IMPORT_001, "file", "文件为空或无法读取")))
                } else {
                    val fallback = fileNameFromUri(context, uri)
                    val r = graph.controller.importProfile(text, fallback?.substringBeforeLast('.')?.takeIf { it.isNotBlank() }, null)
                    busy = null
                    reportTitle = "导入文件"
                    report = r
                }
            }
        }
    }
    val updateFileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = updateById
        if (uri != null && id != null) {
            scope.launch {
                busy = "正在读取替换文件…"
                val text = readTextFromUri(context, uri)
                if (text.isNullOrBlank()) {
                    busy = null
                    reportTitle = "更新配置"
                    report = ImportReport(ok = false, profileId = id, errors = listOf(Diagnostic(Codes.E_IMPORT_001, "file", "文件为空或无法读取")))
                } else {
                    val r = withContext(Dispatchers.IO) { graph.controller.updateProfile(id, text) }
                    busy = null
                    reportTitle = "更新配置"
                    report = r
                }
            }
        }
        updateById = null
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val id = pendingExportId
        pendingExportId = null
        if (uri != null && id != null) {
            scope.launch {
                val json = graph.repository.exportConfig(id)
                if (json == null) {
                    toast("导出失败：配置内容不可读")
                } else {
                    val ok = writeTextToUri(context, uri, json)
                    toast(if (ok) "已保存导出文件" else "写入导出文件失败")
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("配置管理", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            if (busy != null) Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.height(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.height(4.dp))
                Text(" $busy", style = MaterialTheme.typography.labelSmall)
            }
        }

        SectionCard("新增配置") {
            Text(
                "支持 Clash YAML（订阅 / 文件 / 粘贴）、逐行分享链接（VMess、VLESS、Trojan、Shadowsocks、Hysteria2、TUIC）和 Wisp JSON。导入成功前不会改动现有配置。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { importKind = ImportKind.URL }, modifier = Modifier.weight(1f), enabled = busy == null) { Text("订阅 URL") }
                OutlinedButton(
                    onClick = {
                        runCatching { importFileLauncher.launch(arrayOf("application/json", "text/plain", "application/x-yaml", "text/yaml", "*/*")) }
                    },
                    modifier = Modifier.weight(1f),
                    enabled = busy == null,
                ) { Text("本地文件") }
                OutlinedButton(onClick = { importKind = ImportKind.PASTE }, modifier = Modifier.weight(1f), enabled = busy == null) { Text("粘贴") }
            }
        }

        if (index.profiles.isEmpty()) {
            SectionCard {
                Text("还没有配置", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text("导入一份订阅、分享链接或本地文件后即可连接。", style = MaterialTheme.typography.bodySmall)
            }
        }

        index.profiles.sortedWith(compareByDescending<ProfileSummary> { it.id == index.currentId }.thenBy { it.name }).forEach { p ->
            ProfileCard(
                profile = p,
                isCurrent = p.id == index.currentId,
                connected = state.phase != com.wisp.app.service.ConnPhase.DISCONNECTED && state.runningProfileId == p.id,
                busy = busy != null,
                onSelect = { graph.controller.selectProfile(p.id) },
                onUpdate = {
                    if (p.sourceUrl != null) {
                        scope.launch {
                            busy = "正在更新订阅…"
                            val r = withContext(Dispatchers.IO) { graph.controller.updateProfile(p.id, null) }
                            busy = null
                            reportTitle = "更新订阅"
                            report = r
                        }
                    } else {
                        updateById = p.id
                        showLocalUpdateChoice = true
                        updateChoiceTarget = p
                    }
                },
                onRename = { renameTarget = p },
                onExport = { exportTarget = p to ExportAction.SAVE },
                onShare = { exportTarget = p to ExportAction.SHARE },
                onDelete = { deleteTarget = p },
            )
        }
        Spacer(Modifier.height(16.dp))
    }

    // ---- dialogs
    if (showLocalUpdateChoice && updateChoiceTarget != null) {
        AlertDialog(
            onDismissRequest = { showLocalUpdateChoice = false; updateById = null },
            title = { Text("更新本地配置") },
            text = {
                Text("该配置来自本地文件或粘贴，没有订阅地址。请选择新的本地文件，或粘贴新的内容覆盖；失败时旧版本保持不变。")
            },
            confirmButton = {
                TextButton(onClick = {
                    val id = updateChoiceTarget?.id
                    showLocalUpdateChoice = false
                    updateById = id
                    runCatching { updateFileLauncher.launch(arrayOf("application/json", "text/plain", "application/x-yaml", "text/yaml", "*/*")) }
                }) { Text("选择文件") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        val id = updateChoiceTarget?.id
                        showLocalUpdateChoice = false
                        updateById = id
                        localUpdatePasteText = ""
                        localUpdatePaste = id
                    }) { Text("粘贴内容") }
                    TextButton(onClick = { showLocalUpdateChoice = false; updateById = null }) { Text("取消") }
                }
            },
        )
    }

    localUpdatePaste?.let { id ->
        AlertDialog(
            onDismissRequest = { localUpdatePaste = null; updateById = null },
            title = { Text("粘贴替换内容") },
            text = {
                OutlinedTextField(
                    value = localUpdatePasteText,
                    onValueChange = { localUpdatePasteText = it },
                    label = { Text("Clash YAML / 分享链接 / Wisp JSON") },
                    modifier = Modifier.fillMaxWidth().height(220.dp),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val text = localUpdatePasteText
                    localUpdatePaste = null
                    if (text.isNotBlank()) {
                        scope.launch {
                            busy = "正在更新配置…"
                            val r = withContext(Dispatchers.IO) { graph.controller.updateProfile(id, text) }
                            busy = null
                            reportTitle = "更新配置"
                            report = r
                        }
                    }
                }) { Text("更新") }
            },
            dismissButton = { TextButton(onClick = { localUpdatePaste = null; updateById = null }) { Text("取消") } },
        )
    }

    importKind?.let { kind ->
        ImportDialog(
            kind = kind,
            onDismiss = { importKind = null },
            onImportUrl = { url, name ->
                importKind = null
                scope.launch {
                    busy = "正在下载订阅…"
                    val r = try {
                        val text = withContext(Dispatchers.IO) { graph.http.fetchSubscription(url) }
                        graph.controller.importProfile(text, name, url)
                    } catch (e: SubFetchException) {
                        ImportReport(ok = false, errors = listOf(Diagnostic(e.code, "subscription", e.message ?: "订阅下载失败")))
                    } catch (t: Throwable) {
                        ImportReport(ok = false, errors = listOf(Diagnostic(Codes.E_SUB_005, "subscription", "订阅下载失败")))
                    }
                    busy = null
                    reportTitle = "导入订阅"
                    report = r
                }
            },
            onImportText = { text, name ->
                importKind = null
                scope.launch {
                    busy = "正在解析并检查配置…"
                    val r = withContext(Dispatchers.IO) { graph.controller.importProfile(text, name, null) }
                    busy = null
                    reportTitle = "导入内容"
                    report = r
                }
            },
        )
    }

    report?.let { r ->
        ReportDialog(title = reportTitle ?: "导入报告", report = r, onDismiss = { report = null })
    }

    renameTarget?.let { p ->
        var name by remember(p.id) { mutableStateOf(p.name) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("重命名配置") },
            text = { OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("显示名称") }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    val newName = name
                    renameTarget = null
                    if (newName.isNotBlank()) {
                        scope.launch {
                            if (!runCatching { graph.controller.renameProfile(p.id, newName) }.getOrDefault(false)) {
                                toast("重命名失败，请重试")
                            }
                        }
                    }
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("取消") } },
        )
    }

    deleteTarget?.let { p ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除配置") },
            text = {
                Text(
                    if (p.id == index.currentId) "删除当前配置会先断开连接，再选中下一份配置（不会自动连接另一份）；如果没有其他配置则回到空状态。此操作不可撤销。"
                    else "确认删除「${p.name}」？此操作不可撤销。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    scope.launch {
                        busy = "正在删除配置…"
                        val result = runCatching { graph.controller.deleteProfile(p.id) }
                        busy = null
                        toast(if (result.isSuccess) "配置已删除" else "删除失败，请重试")
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("取消") } },
        )
    }

    exportTarget?.let { (p, action) ->
        AlertDialog(
            onDismissRequest = { exportTarget = null },
            title = { Text(if (action == ExportAction.SAVE) "导出配置" else "分享配置") },
            text = {
                Text("导出文件包含节点凭据，以及可能带令牌的资源地址；不会包含原订阅地址。请妥善保管，仅在可信位置保存或分享。")
            },
            confirmButton = {
                TextButton(onClick = {
                    exportTarget = null
                    if (action == ExportAction.SAVE) {
                        pendingExportId = p.id
                        runCatching { exportLauncher.launch(suggestedExportName(p.name)) }.onFailure {
                            pendingExportId = null
                            toast("无法打开系统保存界面")
                        }
                    } else {
                        scope.launch {
                            val json = graph.repository.exportConfig(p.id)
                            if (json == null || !shareTextFile(context, graph.repository.exportsDir(), suggestedExportName(p.name), json, "application/json")) {
                                toast("无法分享配置，请尝试导出文件")
                            }
                        }
                    }
                }) { Text(if (action == ExportAction.SAVE) "继续导出" else "继续分享") }
            },
            dismissButton = { TextButton(onClick = { exportTarget = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun ProfileCard(
    profile: ProfileSummary,
    isCurrent: Boolean,
    connected: Boolean,
    busy: Boolean,
    onSelect: () -> Unit,
    onUpdate: () -> Unit,
    onRename: () -> Unit,
    onExport: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isCurrent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f) else MaterialTheme.colorScheme.surface,
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text(profile.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                if (isCurrent) {
                    Text(
                        if (connected) "● 运行中" else "● 当前",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            val sourceLabel = when (profile.sourceKind) {
                "clash" -> "Clash"
                "wisp" -> "Wisp JSON"
                else -> "分享链接"
            }
            Text(
                buildString {
                    append(sourceLabel)
                    profile.sourceHost?.let { host ->
                        append("订阅 · ")
                        append(if (profile.sourceUrl?.startsWith("http://", ignoreCase = true) == true) "HTTP 明文 · " else "HTTPS · ")
                        append(host)
                    }
                    append(" · 更新于 ").append(profile.updatedAt.take(19).replace('T', ' '))
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "节点 ${profile.nodes} · 策略组 ${profile.groups} · 规则 ${profile.rules} · 规则集 ${profile.ruleSets}" +
                    if (profile.warningCount > 0) " · 提示 ${profile.warningCount}" else "",
                style = MaterialTheme.typography.bodySmall,
            )
            if (!isCurrent) {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onSelect, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text(if (isCurrent) "当前配置" else "设为当前配置")
                }
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                TextButton(onClick = onUpdate, enabled = !busy) { Text("更新") }
                TextButton(onClick = onRename, enabled = !busy) { Text("重命名") }
                TextButton(onClick = onExport, enabled = !busy) { Text("导出") }
                TextButton(onClick = onShare, enabled = !busy) { Text("分享") }
                TextButton(onClick = onDelete, enabled = !busy) { Text("删除", color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}

@Composable
private fun ImportDialog(
    kind: ImportKind,
    onDismiss: () -> Unit,
    onImportUrl: (String, String?) -> Unit,
    onImportText: (String, String?) -> Unit,
) {
    var url by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (kind == ImportKind.URL) "导入订阅 URL" else "粘贴配置内容") },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("显示名称（可选）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                if (kind == ImportKind.URL) {
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        label = { Text("https://… 或 http://…") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (url.trimStart().startsWith("http://", ignoreCase = true))
                            "HTTP 会明文传输订阅地址和节点信息，建议改用 HTTPS。"
                        else "订阅地址仅保存在应用私有目录。",
                        style = MaterialTheme.typography.labelSmall,
                    )
                } else {
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        label = { Text("Clash YAML / 分享链接 / Wisp JSON") },
                        modifier = Modifier.fillMaxWidth().height(240.dp),
                    )
                    Spacer(Modifier.height(6.dp))
                    Text("只保留在本次导入，不会上传。", style = MaterialTheme.typography.labelSmall)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = if (kind == ImportKind.URL) url.isNotBlank() else text.isNotBlank(),
                onClick = {
                    if (kind == ImportKind.URL) onImportUrl(url.trim(), name.trim().takeIf { it.isNotEmpty() })
                    else onImportText(text, name.trim().takeIf { it.isNotEmpty() })
                },
            ) { Text("导入") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
fun ReportDialog(title: String, report: ImportReport, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (report.ok) "$title · 导入成功" else "$title · 未成功") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val counts = report.counts
                if (report.ok && counts != null) {
                    Text("实际保留数量", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text("节点 ${counts.nodes} · 策略组 ${counts.groups} · 规则 ${counts.rules} · 规则集 ${counts.ruleSets}")
                    Spacer(Modifier.height(6.dp))
                    Text("解析成功不等于已经测通；请连接后确认实际出口。", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                }
                if (report.errors.isNotEmpty()) {
                    Text("失败（${report.errors.size}）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error)
                    Spacer(Modifier.height(4.dp))
                    if (report.errors.size > 100) Text("仅展示前 100 条错误")
                    report.errors.take(100).forEach { d ->
                        Text(
                            buildString {
                                append(d.code)
                                if (d.where.isNotBlank()) append(" @ ").append(com.wisp.app.data.Redactor.sanitize(d.where))
                                if (d.message.isNotBlank()) append("：").append(com.wisp.app.data.Redactor.sanitize(d.message))
                            },
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(vertical = 2.dp),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                }
                if (report.warnings.isNotEmpty()) {
                    Text("提示 / 降级 / 跳过（${report.warnings.size}）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    if (report.warnings.size > 100) Text("仅展示前 100 条提示")
                    report.warnings.take(100).forEach { d ->
                        val sev = if (d.severity == Diagnostic.SEV_ERROR) "失败" else "提示"
                        Text(
                            buildString {
                                append("[$sev] ").append(d.code)
                                if (d.where.isNotBlank()) append(" @ ").append(com.wisp.app.data.Redactor.sanitize(d.where))
                                if (d.message.isNotBlank()) append("：").append(com.wisp.app.data.Redactor.sanitize(d.message))
                            },
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(vertical = 2.dp),
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}
