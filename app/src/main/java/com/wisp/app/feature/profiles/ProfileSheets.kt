package com.wisp.app.feature.profiles

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.AutoUpdatePrefs
import com.wisp.app.data.PendingUpdate
import com.wisp.app.data.ProfileSummary
import com.wisp.app.feature.home.ImportOptions
import com.wisp.app.service.ImportOutcome
import com.wisp.app.ui.ChoiceChip
import com.wisp.app.ui.LaterButton
import com.wisp.app.ui.LocalPageHorizontalPadding
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.Pressable
import com.wisp.app.ui.PrimaryButton
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.RowDivider
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetHint
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.ToggleRow
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispType
import com.wisp.app.ui.changeItemText
import com.wisp.app.ui.changeSummaryText
import com.wisp.app.ui.relativeTime
import com.wisp.core.model.ChangeSummary
import kotlinx.coroutines.launch

enum class ImportKind { ADD, SCAN, PHOTO, URL, PASTE, FILE }

/** "添加配置" sheet: the five import entry points (docs/preview sheets.js add). */
@Composable
fun AddProfileSheet(controller: SheetController, onPick: (ImportKind) -> Unit) {
    SheetHeader(title = "添加配置", controller = controller)
    SheetPanel {
        ImportOptions { pick ->
            val kind = when (pick) {
                com.wisp.app.feature.home.HomeImport.SCAN -> ImportKind.SCAN
                com.wisp.app.feature.home.HomeImport.PHOTO -> ImportKind.PHOTO
                com.wisp.app.feature.home.HomeImport.URL -> ImportKind.URL
                com.wisp.app.feature.home.HomeImport.PASTE -> ImportKind.PASTE
                com.wisp.app.feature.home.HomeImport.FILE -> ImportKind.FILE
                com.wisp.app.feature.home.HomeImport.ADD -> ImportKind.ADD
            }
            onPick(kind)
        }
    }
    SheetHint("导入成功前不会改动现有配置；支持订阅地址、Clash YAML、分享链接与 Wisp JSON。")
}

/** Manual subscription URL entry. The download starts only after the redacted preview is confirmed. */
@Composable
fun UrlInputSheet(controller: SheetController, onConfirm: (String, String?) -> Unit) {
    val c = LocalWispColors.current
    var url by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    SheetHeader(title = "订阅地址", controller = controller)
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text("https://… 或 http://…") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            colors = wispFieldColors(),
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("显示名称（可选）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            colors = wispFieldColors(),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            if (url.trimStart().startsWith("http://", ignoreCase = true))
                "HTTP 会明文传输订阅地址和节点信息，建议改用 HTTPS。"
            else "订阅地址仅保存在应用私有目录，不会自动打开网页。",
            style = WispType.caption,
            color = c.mid,
            lineHeight = 20.sp,
        )
    }
    PrimaryButton(
        text = "下一步",
        enabled = url.isNotBlank() && url.trim().let { it.startsWith("http://", true) || it.startsWith("https://", true) },
        onClick = { onConfirm(url.trim(), name.trim().takeIf { it.isNotEmpty() }) },
        modifier = Modifier.padding(top = 16.dp),
    )
}

/** Confirmation before any subscription is fetched or pasted content is imported (PRD §3.3 C). */
@Composable
fun ImportPreviewSheet(
    controller: SheetController,
    sourceTitle: String,
    typeTitle: String,
    summary: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
) {
    val c = LocalWispColors.current
    SheetHeader(title = sourceTitle, controller = controller)
    SheetPanel {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 15.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(typeTitle, style = WispType.bodyStrong.copy(fontWeight = FontWeight.SemiBold, fontSize = 17.sp), color = c.ink)
                Spacer(Modifier.height(4.dp))
                Text(summary, style = WispType.caption, color = c.mid, maxLines = 3)
            }
        }
    }
    PrimaryButton(text = confirmLabel, onClick = onConfirm, modifier = Modifier.padding(top = 16.dp))
}

@Composable
private fun wispFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = LocalWispColors.current.ink,
    unfocusedTextColor = LocalWispColors.current.ink,
    focusedContainerColor = LocalWispColors.current.panel,
    unfocusedContainerColor = LocalWispColors.current.panel,
    focusedBorderColor = LocalWispColors.current.accent,
    unfocusedBorderColor = LocalWispColors.current.edge,
    focusedLabelColor = LocalWispColors.current.accent,
    unfocusedLabelColor = LocalWispColors.current.mid,
    cursorColor = LocalWispColors.current.accent,
)

/** Simplified import result (docs/preview sheets.js report, PRD §3.3 C). */
@Composable
fun ImportResultSheet(
    controller: SheetController,
    outcome: ImportOutcome,
    onHome: () -> Unit,
    onSetCurrent: () -> Unit,
    onRetryResources: (() -> Unit)? = null,
) {
    val c = LocalWispColors.current
    val report = outcome.report
    val counts = report.counts
    val title = when {
        !outcome.ok -> "导入未成功"
        outcome.unchanged -> "订阅无变化"
        counts != null -> "已导入 ${counts.nodes} 个节点"
        else -> "导入完成"
    }
    SheetHeader(title = title, controller = controller)
    if (outcome.profileName != null) {
        Text(
            "${outcome.profileName} · ${if (outcome.isCurrent) "当前配置" else "未切换配置"}",
            style = WispType.body,
            color = c.mid,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
        )
    }
    if (!outcome.ok) {
        val first = report.errors.firstOrNull()
        Panel(modifier = Modifier.padding(top = 12.dp)) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp)) {
                Text(first?.message?.let { com.wisp.app.data.Redactor.sanitize(it) } ?: "配置未导入", style = WispType.bodyStrong, color = c.warn)
                if (first != null && first.code.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text("错误码 ${first.code}", style = WispType.caption, color = c.mid)
                }
                val stages = outcome.stages
                if (stages != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        buildString {
                            append("下载 ").append(if (stages.downloaded) "完成" else "失败")
                            append(" · 校验 ").append(if (!stages.downloaded) "未执行" else if (stages.validated) "通过" else "失败")
                            append(" · 应用 ").append(if (stages.applied) "已保存" else "未保存")
                        },
                        style = WispType.caption,
                        color = c.mid,
                    )
                }
            }
        }
    }
    if (outcome.resourceIssues.isNotEmpty()) {
        val dns = outcome.resourceIssues.firstOrNull { it.isDomesticDns }
        Panel(modifier = Modifier.padding(top = 12.dp)) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp)) {
                Text(
                    when {
                        dns != null && dns.reusedCache -> "国内域名列表更新失败，已沿用缓存"
                        dns != null -> "国内域名列表下载失败"
                        else -> "部分资源未下载"
                    },
                    style = WispType.bodyStrong.copy(fontWeight = FontWeight.SemiBold),
                    color = c.ink,
                )
                outcome.resourceIssues.forEach { issue ->
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (issue.reusedCache) "${issue.label} · 已沿用本机缓存" else "${issue.label} · ${issue.impact}",
                        style = WispType.label,
                        color = c.mid,
                        lineHeight = 22.sp,
                    )
                }
                if (onRetryResources != null) {
                    Spacer(Modifier.height(2.dp))
                    RowAction("重试下载资源", onClick = onRetryResources)
                }
            }
        }
    }
    if (outcome.ok) {
        var expanded by remember { mutableStateOf(false) }
        val c2 = LocalWispColors.current
        Pressable(
            onClick = { expanded = !expanded },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            stateDescription = if (expanded) "已展开" else "已折叠",
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("导入详情", style = WispType.label, color = c2.mid, modifier = Modifier.weight(1f))
                androidx.compose.material3.Icon(
                    if (expanded) com.wisp.app.ui.WispIcons.Up else com.wisp.app.ui.WispIcons.Down,
                    contentDescription = null,
                    tint = c2.quiet,
                    modifier = Modifier.height(20.dp),
                )
            }
        }
        if (expanded) {
            Column(Modifier.padding(horizontal = 4.dp)) {
                if (counts != null) {
                    Text(
                        "${counts.nodes} 个节点 · ${counts.groups} 个策略组 · ${counts.rules} 条规则 · ${counts.ruleSets} 个规则集",
                        style = WispType.label,
                        color = c2.mid,
                    )
                }
                if (outcome.autoAddedGroups || outcome.autoAddedMatch) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        when {
                            outcome.autoAddedGroups && outcome.autoAddedMatch -> "已添加默认代理组和兜底规则（MATCH）。"
                            outcome.autoAddedGroups -> "已添加默认代理组。"
                            else -> "已添加兜底规则（MATCH）。"
                        },
                        style = WispType.label,
                        color = c2.mid,
                    )
                }
                outcome.resourceIssues.forEach { issue ->
                    Spacer(Modifier.height(4.dp))
                    Text("${issue.label} · ${if (issue.reusedCache) "已沿用缓存" else "不可用"}", style = WispType.caption, color = c2.mid)
                }
                outcome.stages?.let { stages ->
                    Spacer(Modifier.height(6.dp))
                    Text(
                        buildString {
                            append("下载 ").append(if (stages.downloaded) "完成" else "失败")
                            append(" · 校验 ").append(if (!stages.downloaded) "未执行" else if (stages.validated) "通过" else "失败")
                            append(" · 应用 ").append(if (stages.applied) "已保存" else "未保存")
                        },
                        style = WispType.caption,
                        color = c2.mid,
                    )
                    if (outcome.apply?.message != null) {
                        Spacer(Modifier.height(2.dp))
                        Text(outcome.apply.message, style = WispType.caption, color = c2.mid)
                    }
                }
            }
        }
    }
    if (outcome.ok) {
        Spacer(Modifier.height(8.dp))
        if (outcome.isCurrent) {
            PrimaryButton(text = "返回首页", onClick = {
                controller.close()
                onHome()
            }, modifier = Modifier.padding(top = 8.dp))
        } else {
            PrimaryButton(text = "设为当前配置", onClick = {
                controller.close()
                onSetCurrent()
            }, modifier = Modifier.padding(top = 8.dp))
            LaterButton(text = "暂不切换", onClick = { controller.close() })
        }
    } else {
        LaterButton(text = "关闭", onClick = { controller.close() })
    }
}

/**
 * Profile detail / management sheet: subscription maintenance (auto update + reminders),
 * pending background update apply, last change summary, rename, export, share, local replace, delete.
 */
@Composable
fun ProfileDetailSheet(
    controller: SheetController,
    graph: AppGraph,
    profile: ProfileSummary,
    onRename: () -> Unit,
    onExport: () -> Unit,
    onShare: () -> Unit,
    onReplaceLocal: (() -> Unit)?,
    onDelete: () -> Unit,
) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val live = index.profiles.firstOrNull { it.id == profile.id } ?: profile
    val maintenance by graph.maintenanceStore.state.collectAsStateWithLifecycle()
    val prefs = maintenance.auto[live.id] ?: AutoUpdatePrefs()
    var saveFailed by remember(live.id) { mutableStateOf(false) }
    fun updatePrefs(change: (AutoUpdatePrefs) -> AutoUpdatePrefs) {
        scope.launch { saveFailed = !graph.controller.setAutoUpdate(live.id, change) }
    }
    val isSubscription = !live.sourceUrl.isNullOrBlank()
    SheetHeader(
        title = live.name,
        subtitle = "${if (isSubscription) "订阅" else "本地"} · ${live.nodes} 个节点",
        controller = controller,
    )
    if (saveFailed) {
        Text("设置未生效，请重试", style = WispType.caption, color = c.warn, modifier = Modifier.padding(bottom = 12.dp))
    }
    live.pendingUpdate?.let { pending ->
        PendingUpdatePanel(controller, graph, live.id, pending)
        Spacer(Modifier.height(12.dp))
    }
    if (live.pendingUpdate == null) {
        live.lastChanges?.takeIf { !it.isEmpty }?.let { changes ->
            ChangeSummaryBlock(title = "最近更新", changes = changes)
            Spacer(Modifier.height(12.dp))
        }
    }
    SheetPanel {
        SheetRow(title = "最后成功时间", value = relativeTime(live.lastSuccessAt ?: live.updatedAt))
        if (isSubscription) {
            RowDivider(Modifier.padding(horizontal = 20.dp))
            ToggleRow(
                title = "自动更新",
                checked = prefs.enabled,
                onChange = { on ->
                    updatePrefs { it.copy(enabled = on) }
                },
            )
            if (prefs.enabled) {
                RowDivider(Modifier.padding(horizontal = 20.dp))
                AutoUpdateIntervalRow(
                    selectedHours = prefs.intervalHours,
                    onSelect = { hours ->
                        updatePrefs { it.copy(intervalHours = hours) }
                    },
                )
                RowDivider(Modifier.padding(horizontal = 20.dp))
                ToggleRow(
                    title = "仅 Wi-Fi 更新",
                    checked = prefs.wifiOnly,
                    onChange = { on ->
                        updatePrefs { it.copy(wifiOnly = on) }
                    },
                )
            }
            RowDivider(Modifier.padding(horizontal = 20.dp))
            ToggleRow(
                title = "到期提醒",
                subtitle = "提前 3 天",
                checked = prefs.expiryReminder,
                onChange = { on ->
                    updatePrefs { it.copy(expiryReminder = on) }
                },
            )
            RowDivider(Modifier.padding(horizontal = 20.dp))
            ToggleRow(
                title = "流量提醒",
                subtitle = "剩余 ≤ 10%",
                checked = prefs.lowQuotaReminder,
                onChange = { on ->
                    updatePrefs { it.copy(lowQuotaReminder = on) }
                },
            )
        }
    }
    Spacer(Modifier.height(12.dp))
    SheetPanel {
        SheetRow(title = "重命名", onClick = { controller.close(); onRename() })
        RowDivider(Modifier.padding(horizontal = 20.dp))
        SheetRow(title = "导出配置", onClick = { controller.close(); onExport() })
        RowDivider(Modifier.padding(horizontal = 20.dp))
        SheetRow(title = "分享配置", onClick = { controller.close(); onShare() })
        if (onReplaceLocal != null) {
            RowDivider(Modifier.padding(horizontal = 20.dp))
            SheetRow(title = "更新本地内容", subtitle = "选择文件或粘贴新的内容覆盖", onClick = { controller.close(); onReplaceLocal() })
        }
        RowDivider(Modifier.padding(horizontal = 20.dp))
        SheetRow(title = "删除配置", titleColor = c.red, onClick = { controller.close(); onDelete() })
    }
    SheetHint("导出文件包含节点凭据与可能带令牌的资源地址，不含原订阅地址。")
}

@Composable
private fun AutoUpdateIntervalRow(selectedHours: Int, onSelect: (Int) -> Unit) {
    val c = LocalWispColors.current
    val pad = LocalPageHorizontalPadding.current
    Column(Modifier.fillMaxWidth().padding(horizontal = pad, vertical = 10.dp)) {
        Text("更新间隔", style = WispType.body, color = c.ink)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AutoUpdatePrefs.INTERVALS.forEach { hours ->
                ChoiceChip(
                    text = "每 $hours 小时",
                    selected = selectedHours == hours,
                    onClick = { onSelect(hours) },
                )
            }
        }
    }
}

@Composable
private fun PendingUpdatePanel(
    controller: SheetController,
    graph: AppGraph,
    profileId: String,
    pending: PendingUpdate,
) {
    val c = LocalWispColors.current
    val pad = LocalPageHorizontalPadding.current
    SheetPanel {
        Column(Modifier.fillMaxWidth().padding(horizontal = pad, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("待应用更新", style = WispType.bodyStrong, color = c.ink, modifier = Modifier.weight(1f))
                Text(relativeTime(pending.createdAt), style = WispType.caption, color = c.mid)
            }
            Spacer(Modifier.height(4.dp))
            Text(changeSummaryText(pending.changes), style = WispType.label, color = c.mid, lineHeight = 22.sp)
            ChangeItemsToggle(pending.changes)
            Spacer(Modifier.height(4.dp))
            Text("下次连接前自动生效；立即应用会重新加载当前连接。", style = WispType.caption, color = c.mid, lineHeight = 20.sp)
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RowAction(
                    text = "忽略",
                    color = c.mid,
                    onClick = {
                        controller.close()
                        graph.controller.discardPending(profileId)
                    },
                )
                Spacer(Modifier.width(16.dp))
                RowAction(
                    text = "立即应用",
                    onClick = {
                        controller.close()
                        graph.controller.applyPending(profileId)
                    },
                )
            }
        }
    }
}

@Composable
private fun ChangeSummaryBlock(title: String, changes: ChangeSummary) {
    val c = LocalWispColors.current
    val pad = LocalPageHorizontalPadding.current
    SheetPanel {
        Column(Modifier.fillMaxWidth().padding(horizontal = pad, vertical = 14.dp)) {
            Text(title, style = WispType.bodyStrong, color = c.ink)
            Spacer(Modifier.height(4.dp))
            Text(changeSummaryText(changes), style = WispType.label, color = c.mid, lineHeight = 22.sp)
            ChangeItemsToggle(changes)
        }
    }
}

@Composable
private fun ChangeItemsToggle(changes: ChangeSummary) {
    if (changes.items.isEmpty()) return
    val c = LocalWispColors.current
    var expanded by remember(changes) { mutableStateOf(false) }
    Pressable(
        onClick = { expanded = !expanded },
        modifier = Modifier.fillMaxWidth(),
        stateDescription = if (expanded) "已展开" else "已折叠",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (expanded) "收起明细" else "查看明细",
                style = WispType.label,
                color = c.accent,
                modifier = Modifier.weight(1f),
            )
            Icon(
                if (expanded) WispIcons.Up else WispIcons.Down,
                contentDescription = null,
                tint = c.accent,
                modifier = Modifier.height(20.dp),
            )
        }
    }
    if (expanded) {
        Column(
            modifier = Modifier.padding(bottom = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            changes.items.forEach { item ->
                Text(changeItemText(item), style = WispType.caption, color = c.mid, lineHeight = 20.sp)
            }
            val more = changes.total - changes.items.size
            if (more > 0) {
                Text("另有 $more 项变化未列出", style = WispType.caption, color = c.quiet)
            }
        }
    }
}

/** Local profile update: pick a replacement file or paste new content. */
@Composable
fun LocalReplaceSheet(controller: SheetController, onFile: () -> Unit, onPaste: () -> Unit) {
    SheetHeader(title = "更新本地配置", controller = controller)
    SheetPanel {
        SheetRow(title = "选择文件", subtitle = "Clash YAML / 分享链接 / Wisp JSON", onClick = { controller.close(); onFile() })
        RowDivider(Modifier.padding(horizontal = 20.dp))
        SheetRow(title = "粘贴内容", onClick = { controller.close(); onPaste() })
    }
    SheetHint("失败时旧版本保持不变；内容相同不会重启正在运行的连接。")
}

/** Multiline paste sheet used for importing content and replacing a local profile. */
@Composable
fun PasteSheet(
    controller: SheetController,
    title: String,
    confirmLabel: String,
    onConfirm: (String, String?) -> Unit,
) {
    val c = LocalWispColors.current
    var text by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    SheetHeader(title = title, controller = controller)
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("显示名称（可选）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            colors = wispFieldColors(),
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text("Clash YAML / 分享链接 / Wisp JSON") },
            modifier = Modifier.fillMaxWidth().height(200.dp),
            colors = wispFieldColors(),
        )
        Spacer(Modifier.height(8.dp))
        Text("内容只用于本次导入，不会上传。", style = WispType.caption, color = c.mid)
    }
    PrimaryButton(
        text = confirmLabel,
        enabled = text.isNotBlank(),
        onClick = { onConfirm(text, name.trim().takeIf { it.isNotEmpty() }) },
        modifier = Modifier.padding(top = 16.dp),
    )
}

/** Shown when scanned/picked text is not a supported format; nothing is fetched or opened. */
@Composable
fun InvalidPreviewSheet(controller: SheetController, sourceTitle: String, typeTitle: String, summary: String) {
    val c = LocalWispColors.current
    SheetHeader(title = sourceTitle, controller = controller)
    SheetPanel {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp)) {
            Text(typeTitle, style = WispType.bodyStrong, color = c.ink)
            Spacer(Modifier.height(6.dp))
            Text(summary, style = WispType.label, color = c.mid, lineHeight = 22.sp)
        }
    }
    LaterButton(text = "关闭", onClick = { controller.close() }, modifier = Modifier.padding(top = 8.dp))
    SheetHint("Wisp 不会自动打开未知链接或网页。")
}
