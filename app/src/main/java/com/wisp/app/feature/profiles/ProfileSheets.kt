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
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.IssueRow
import com.wisp.app.ui.LaterButton
import com.wisp.app.ui.LocalPageHorizontalPadding
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.Pressable
import com.wisp.app.ui.PrimaryButton
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetHint
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.ToggleRow
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispRow
import com.wisp.app.ui.WispTextField
import com.wisp.app.ui.WispType
import com.wisp.app.ui.changeItemText
import com.wisp.app.ui.changeSummaryText
import com.wisp.app.ui.relativeTime
import com.wisp.core.model.ChangeSummary
import kotlinx.coroutines.launch

enum class ImportKind { ADD, SCAN, PHOTO, URL, PASTE, FILE }

/** "添加配置" sheet: the five import entry points. */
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
}

/** Manual subscription URL entry. The download starts only after the redacted preview is confirmed. */
@Composable
fun UrlInputSheet(controller: SheetController, onConfirm: (String, String?) -> Unit) {
    val c = LocalWispColors.current
    var url by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    SheetHeader(title = "订阅地址", controller = controller)
    Column(Modifier.fillMaxWidth().padding(horizontal = 2.dp)) {
        WispTextField(
            value = url,
            onValueChange = { url = it },
            label = "链接",
            placeholder = "https://…",
        )
        Spacer(Modifier.height(10.dp))
        WispTextField(
            value = name,
            onValueChange = { name = it },
            label = "名称",
            placeholder = "可选，留空自动命名",
        )
        if (url.trimStart().startsWith("http://", ignoreCase = true)) {
            Text(
                "HTTP 为明文传输，建议使用 HTTPS",
                style = WispType.caption,
                color = c.warn,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
    PrimaryButton(
        text = "下一步",
        enabled = url.isNotBlank() && url.trim().let { it.startsWith("http://", true) || it.startsWith("https://", true) },
        onClick = { onConfirm(url.trim(), name.trim().takeIf { it.isNotEmpty() }) },
        modifier = Modifier.padding(top = 16.dp),
    )
}

/** Confirmation before any subscription is fetched or content is imported (supports duplicate notice). */
@Composable
fun ImportPreviewSheet(
    controller: SheetController,
    sourceTitle: String,
    typeTitle: String,
    summary: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    duplicateNotice: String? = null,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    val c = LocalWispColors.current
    SheetHeader(title = sourceTitle, controller = controller)
    SheetPanel {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
            Text(typeTitle, style = WispType.bodyStrong.copy(fontWeight = FontWeight.SemiBold, fontSize = 17.sp), color = c.ink)
            Spacer(Modifier.height(4.dp))
            Text(summary, style = WispType.caption, color = c.mid, maxLines = 3)
        }
        if (!duplicateNotice.isNullOrBlank()) {
            InsetDivider(16.dp)
            IssueRow(text = duplicateNotice)
        }
    }
    PrimaryButton(text = confirmLabel, onClick = onConfirm, modifier = Modifier.padding(top = 16.dp))
    if (!secondaryLabel.isNullOrBlank() && onSecondary != null) {
        LaterButton(text = secondaryLabel, onClick = onSecondary, modifier = Modifier.padding(top = 4.dp))
    }
}

/** Simplified import result (PRD §3.3 C). */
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
        report.pendingConfirmation -> "更新待确认"
        outcome.unchanged -> "订阅无变化"
        counts != null -> "已导入 ${counts.nodes} 个节点"
        else -> "导入完成"
    }
    SheetHeader(title = title, controller = controller)
    if (outcome.profileName != null) {
        Text(
            "${outcome.profileName}  ${if (outcome.isCurrent) "当前配置" else "未切换"}",
            style = WispType.body,
            color = c.mid,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
        )
    }
    if (report.pendingConfirmation) {
        Text("更新会影响附加节点，请在配置详情中确认", style = WispType.body, color = c.warn)
        LaterButton(text = "关闭", onClick = { controller.close() })
        return
    }
    if (!outcome.ok) {
        val first = report.errors.firstOrNull()
        Panel(modifier = Modifier.padding(top = 12.dp)) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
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
                            append("下载").append(if (stages.downloaded) "完成" else "失败")
                            append("  校验").append(if (!stages.downloaded) "未执行" else if (stages.validated) "通过" else "失败")
                            append("  应用").append(if (stages.applied) "已保存" else "未保存")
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
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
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
                        if (issue.reusedCache) "${issue.label}  已沿用缓存" else "${issue.label}  ${issue.impact}",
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
                Icon(
                    if (expanded) WispIcons.ChevronUp else WispIcons.ChevronDown,
                    contentDescription = null,
                    tint = c2.quiet,
                    modifier = Modifier.height(16.dp),
                )
            }
        }
        if (expanded) {
            Column(Modifier.padding(horizontal = 4.dp)) {
                if (counts != null) {
                    Text(
                        "${counts.nodes} 节点  ${counts.groups} 策略组  ${counts.rules} 规则  ${counts.ruleSets} 规则集",
                        style = WispType.label,
                        color = c2.mid,
                    )
                }
                if (outcome.autoAddedGroups || outcome.autoAddedMatch) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        when {
                            outcome.autoAddedGroups && outcome.autoAddedMatch -> "已自动补全默认代理与兜底规则"
                            outcome.autoAddedGroups -> "已自动补全默认代理"
                            else -> "已自动补全兜底规则"
                        },
                        style = WispType.label,
                        color = c2.mid,
                    )
                }
                outcome.resourceIssues.forEach { issue ->
                    Spacer(Modifier.height(4.dp))
                    Text("${issue.label}  ${if (issue.reusedCache) "已沿用缓存" else "不可用"}", style = WispType.caption, color = c2.mid)
                }
                outcome.stages?.let { stages ->
                    Spacer(Modifier.height(6.dp))
                    Text(
                        buildString {
                            append("下载").append(if (stages.downloaded) "完成" else "失败")
                            append("  校验").append(if (!stages.downloaded) "未执行" else if (stages.validated) "通过" else "失败")
                            append("  应用").append(if (stages.applied) "已保存" else "未保存")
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
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val attachedRefs = policyState.policyFor(live.id).attachedNodes
    val hasOtherSources = index.profiles.any { it.id != live.id }
    val showAttachedRow = hasOtherSources || attachedRefs.isNotEmpty()
    val prefs = maintenance.auto[live.id] ?: AutoUpdatePrefs()
    var saveFailed by remember(live.id) { mutableStateOf(false) }
    fun updatePrefs(change: (AutoUpdatePrefs) -> AutoUpdatePrefs) {
        scope.launch { saveFailed = !graph.controller.setAutoUpdate(live.id, change) }
    }
    val isSubscription = !live.sourceUrl.isNullOrBlank()
    SheetHeader(
        title = live.name,
        subtitle = "${if (isSubscription) "订阅" else "本地"}  ${live.nodes} 个节点",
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
    if (live.notices.isNotEmpty()) {
        val pad = LocalPageHorizontalPadding.current
        SheetPanel {
            Column(Modifier.fillMaxWidth().padding(horizontal = pad, vertical = 12.dp)) {
                Text("订阅信息", style = WispType.bodyStrong, color = c.ink)
                Spacer(Modifier.height(6.dp))
                live.notices.forEachIndexed { i, notice ->
                    if (i > 0) Spacer(Modifier.height(4.dp))
                    Text(notice.text, style = WispType.caption, color = c.mid, lineHeight = 19.sp)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    SheetPanel {
        SheetRow(title = if (isSubscription) "上次更新" else "上次导入", value = relativeTime(live.lastSuccessAt ?: live.updatedAt))
        if (isSubscription) {
            if (!live.webPageUrl.isNullOrBlank()) {
                InsetDivider(16.dp)
                SheetRow(
                    title = "打开订阅官网",
                    trailing = { com.wisp.app.ui.Chevron() },
                    onClick = {
                        runCatching {
                            val intent = android.content.Intent(
                                android.content.Intent.ACTION_VIEW,
                                android.net.Uri.parse(live.webPageUrl),
                            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                            context.startActivity(intent)
                        }
                    },
                )
            }
            InsetDivider(16.dp)
            ToggleRow(
                title = "自动更新",
                subtitle = live.suggestedIntervalHours?.let { "服务商建议每 $it 小时更新" },
                checked = prefs.enabled,
                onChange = { on -> updatePrefs { it.copy(enabled = on) } },
            )
            if (prefs.enabled) {
                InsetDivider(16.dp)
                AutoUpdateIntervalRow(
                    selectedHours = prefs.intervalHours,
                    onSelect = { hours -> updatePrefs { it.copy(intervalHours = hours) } },
                )
                InsetDivider(16.dp)
                ToggleRow(
                    title = "仅 Wi-Fi 更新",
                    checked = prefs.wifiOnly,
                    onChange = { on -> updatePrefs { it.copy(wifiOnly = on) } },
                )
            }
            InsetDivider(16.dp)
            ToggleRow(
                title = "到期提醒",
                subtitle = "提前 3 天",
                checked = prefs.expiryReminder,
                onChange = { on -> updatePrefs { it.copy(expiryReminder = on) } },
            )
            InsetDivider(16.dp)
            ToggleRow(
                title = "流量提醒",
                subtitle = "剩余不足 10%",
                checked = prefs.lowQuotaReminder,
                onChange = { on -> updatePrefs { it.copy(lowQuotaReminder = on) } },
            )
            InsetDivider(16.dp)
            SheetRow(
                title = "更新通道",
                value = when (live.fetchProxyMode) {
                    com.wisp.app.data.WispHttp.FETCH_PROXY_ONLY -> "仅经由代理"
                    com.wisp.app.data.WispHttp.FETCH_PROXY_DIRECT -> "仅直连"
                    else -> "自动优选"
                },
                trailing = { com.wisp.app.ui.Chevron() },
                onClick = {
                    controller.open(SheetSpec("sub-fetch-proxy-${live.id}") { ctl ->
                        SubscriptionFetchProxySheet(
                            controller = ctl,
                            currentMode = live.fetchProxyMode,
                            onSelect = { mode ->
                                ctl.close()
                                scope.launch {
                                    graph.controller.updateProfileOptions(
                                        profileId = live.id,
                                        fetchProxyMode = mode,
                                        clearFetchProxyMode = mode == null,
                                    )
                                }
                            },
                        )
                    })
                },
            )
            InsetDivider(16.dp)
            SheetRow(
                title = "拉取格式",
                value = when {
                    !live.customUserAgent.isNullOrBlank() -> "自定义 UA"
                    live.userAgentMode == com.wisp.app.data.WispHttp.UA_MODE_RAW -> "仅节点链接"
                    else -> "完整订阅"
                },
                trailing = { com.wisp.app.ui.Chevron() },
                onClick = {
                    controller.open(SheetSpec("sub-ua-mode-${live.id}") { ctl ->
                        SubscriptionUaModeSheet(
                            controller = ctl,
                            currentMode = live.userAgentMode,
                            currentCustomUa = live.customUserAgent,
                            onSave = { mode, customUa ->
                                ctl.close()
                                scope.launch {
                                    graph.controller.updateProfileOptions(
                                        profileId = live.id,
                                        userAgentMode = mode,
                                        clearUserAgentMode = mode == null,
                                        customUserAgent = customUa,
                                        clearCustomUserAgent = customUa.isNullOrBlank(),
                                    )
                                    graph.controller.updateProfileFromUi(live.id)
                                }
                            },
                        )
                    })
                },
            )
            InsetDivider(16.dp)
            val filterSummary = buildList {
                if (live.stripInfoNodes) add("去信息节点")
                if (live.excludeKeywords.isNotEmpty()) add("排除 ${live.excludeKeywords.size} 词")
                if (!live.excludeRegex.isNullOrBlank()) add("正则")
                if (live.renameRules.isNotEmpty()) add("重命名 ${live.renameRules.size}")
            }.joinToString(" · ").ifEmpty { "未设置" }
            SheetRow(
                title = "节点过滤与重命名",
                value = filterSummary,
                trailing = { com.wisp.app.ui.Chevron() },
                onClick = {
                    controller.open(SheetSpec("sub-filter-${live.id}") { ctl ->
                        NodePreprocessSheet(
                            controller = ctl,
                            initialStripInfo = live.stripInfoNodes,
                            initialKeywords = live.excludeKeywords,
                            initialRegex = live.excludeRegex.orEmpty(),
                            initialRenameRules = live.renameRules,
                            onSave = { stripInfo, keywords, regex, renameRules ->
                                ctl.close()
                                scope.launch {
                                    graph.controller.updateProfileOptions(
                                        profileId = live.id,
                                        excludeKeywords = keywords,
                                        stripInfoNodes = stripInfo,
                                        excludeRegex = regex,
                                        clearExcludeRegex = regex.isNullOrBlank(),
                                        renameRules = renameRules,
                                    )
                                    graph.controller.updateProfileFromUi(live.id)
                                }
                            },
                        )
                    })
                },
            )
        }
    }
    Spacer(Modifier.height(12.dp))
    SheetPanel {
        if (showAttachedRow) {
            SheetRow(
                title = "附加节点",
                value = if (attachedRefs.isEmpty()) "未添加" else "${attachedRefs.size} 个",
                trailing = { com.wisp.app.ui.Chevron() },
                onClick = {
                    controller.open(SheetSpec("attached-nodes-${live.id}") { ctl ->
                        AttachedNodesSheet(
                            graph = graph,
                            hostProfileId = live.id,
                            hostProfileName = live.name,
                            controller = ctl,
                        )
                    })
                },
            )
            InsetDivider(16.dp)
        }
        SheetRow(title = "重命名", onClick = { controller.close(); onRename() })
        InsetDivider(16.dp)
        SheetRow(title = "导出配置", onClick = { controller.close(); onExport() })
        InsetDivider(16.dp)
        SheetRow(title = "分享配置", onClick = { controller.close(); onShare() })
        if (onReplaceLocal != null) {
            InsetDivider(16.dp)
            SheetRow(title = "替换本地配置", onClick = { controller.close(); onReplaceLocal() })
        }
        InsetDivider(16.dp)
        SheetRow(title = "删除配置", titleColor = c.red, onClick = { controller.close(); onDelete() })
    }
}

@Composable
private fun AutoUpdateIntervalRow(selectedHours: Int, onSelect: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    WispRow(
        title = "更新间隔", value = "$selectedHours 小时", chevron = !expanded,
        onClick = { expanded = !expanded },
    )
    if (expanded) AutoUpdatePrefs.INTERVALS.forEach { hours ->
        InsetDivider(16.dp)
        SheetRow(title = "每 $hours 小时", checked = selectedHours == hours, onClick = {
            expanded = false
            if (selectedHours != hours) onSelect(hours)
        })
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
    val policies by graph.policyStore.state.collectAsStateWithLifecycle()
    val scenes by graph.networkSceneStore.state.collectAsStateWithLifecycle()
    var reviewed by remember(profileId, pending.revision, policies, scenes) {
        mutableStateOf<com.wisp.core.policy.AttachedImpactSummary?>(null)
    }
    androidx.compose.runtime.LaunchedEffect(profileId, pending.revision, policies, scenes) {
        reviewed = graph.controller.attachedNodes.pendingUpdateImpact(profileId)
    }
    val attachedImpactWarning = reviewed?.formatWarning("应用本次更新")
    val needsReview = pending.requiresConfirmation || attachedImpactWarning != null
    SheetPanel {
        Column(Modifier.fillMaxWidth().padding(horizontal = pad, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("待应用更新", style = WispType.bodyStrong, color = c.ink, modifier = Modifier.weight(1f))
                Text(relativeTime(pending.createdAt), style = WispType.caption, color = c.mid)
            }
            Spacer(Modifier.height(4.dp))
            Text(changeSummaryText(pending.changes), style = WispType.label, color = c.mid, lineHeight = 22.sp)
            if (attachedImpactWarning != null) {
                Spacer(Modifier.height(6.dp))
                Text(attachedImpactWarning, style = WispType.caption, color = c.warn, lineHeight = 19.sp)
            }
            ChangeItemsToggle(pending.changes)
            Spacer(Modifier.height(4.dp))
            val hint = when {
                reviewed == null -> "正在检查引用关系…"
                needsReview -> "确认前继续使用当前配置"
                else -> "下次连接前自动生效，立即应用会重新加载"
            }
            Text(hint, style = WispType.caption, color = c.mid, lineHeight = 20.sp)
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
                        graph.controller.discardPending(profileId, pending.revision)
                    },
                )
                Spacer(Modifier.width(16.dp))
                RowAction(
                    text = if (needsReview) "确认应用" else "立即应用",
                    enabled = reviewed != null,
                    onClick = {
                        val impact = reviewed ?: return@RowAction
                        controller.close()
                        graph.controller.applyPending(profileId, pending.revision, impact)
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
                if (expanded) WispIcons.ChevronUp else WispIcons.ChevronDown,
                contentDescription = null,
                tint = c.accent,
                modifier = Modifier.height(16.dp),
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
                Text("另有 $more 项未列出", style = WispType.caption, color = c.quiet)
            }
        }
    }
}

/** Local profile update: pick a replacement file or paste new content. */
@Composable
fun LocalReplaceSheet(controller: SheetController, onFile: () -> Unit, onPaste: () -> Unit) {
    SheetHeader(title = "替换本地配置", controller = controller)
    SheetPanel {
        SheetRow(title = "选择文件", subtitle = "节点链接或配置文件", onClick = { controller.close(); onFile() })
        InsetDivider(16.dp)
        SheetRow(title = "粘贴内容", onClick = { controller.close(); onPaste() })
    }
}

/** Multiline paste sheet used for importing content and replacing a local profile. */
@Composable
fun PasteSheet(
    controller: SheetController,
    title: String,
    confirmLabel: String,
    onConfirm: (String, String?) -> Unit,
) {
    var text by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    SheetHeader(title = title, controller = controller)
    Column(Modifier.fillMaxWidth().padding(horizontal = 2.dp)) {
        WispTextField(
            value = name,
            onValueChange = { name = it },
            label = "名称",
            placeholder = "可选，留空自动命名",
        )
        Spacer(Modifier.height(10.dp))
        WispTextField(
            value = text,
            onValueChange = { text = it },
            label = "内容",
            placeholder = "粘贴订阅地址、节点链接、配置文件或策略备份",
            singleLine = false,
            minLines = 6,
            maxLines = 9,
        )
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
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
            Text(typeTitle, style = WispType.bodyStrong, color = c.ink)
            Spacer(Modifier.height(6.dp))
            Text(summary, style = WispType.label, color = c.mid, lineHeight = 22.sp)
        }
    }
    LaterButton(text = "关闭", onClick = { controller.close() }, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun SubscriptionFetchProxySheet(
    controller: SheetController,
    currentMode: String?,
    onSelect: (String?) -> Unit,
) {
    SheetHeader(title = "更新通道", controller = controller)
    SheetPanel {
        SheetRow(
            title = "自动优选",
            subtitle = "已连接时优先走代理，失败自动回退直连",
            checked = currentMode == null || currentMode == com.wisp.app.data.WispHttp.FETCH_PROXY_AUTO,
            onClick = { onSelect(null) },
        )
        InsetDivider(16.dp)
        SheetRow(
            title = "仅经由代理",
            subtitle = "强制通过当前运行中的代理节点拉取订阅",
            checked = currentMode == com.wisp.app.data.WispHttp.FETCH_PROXY_ONLY,
            onClick = { onSelect(com.wisp.app.data.WispHttp.FETCH_PROXY_ONLY) },
        )
        InsetDivider(16.dp)
        SheetRow(
            title = "仅直连",
            subtitle = "不经过代理，始终直接请求订阅地址",
            checked = currentMode == com.wisp.app.data.WispHttp.FETCH_PROXY_DIRECT,
            onClick = { onSelect(com.wisp.app.data.WispHttp.FETCH_PROXY_DIRECT) },
        )
    }
}

@Composable
private fun SubscriptionUaModeSheet(
    controller: SheetController,
    currentMode: String?,
    currentCustomUa: String?,
    onSave: (mode: String?, customUa: String?) -> Unit,
) {
    var mode by remember { mutableStateOf(currentMode) }
    var customUa by remember { mutableStateOf(currentCustomUa.orEmpty()) }
    val isRaw = mode == com.wisp.app.data.WispHttp.UA_MODE_RAW
    SheetHeader(title = "拉取格式", controller = controller)
    SheetPanel {
        SheetRow(
            title = "完整订阅",
            subtitle = "优先获取策略组、分流规则与完整订阅信息",
            checked = !isRaw && customUa.isBlank(),
            onClick = { mode = null; customUa = "" },
        )
        InsetDivider(16.dp)
        SheetRow(
            title = "仅节点链接",
            subtitle = "仅拉取基础节点列表",
            checked = isRaw && customUa.isBlank(),
            onClick = { mode = com.wisp.app.data.WispHttp.UA_MODE_RAW; customUa = "" },
        )
    }
    Spacer(Modifier.height(12.dp))
    WispTextField(
        value = customUa,
        onValueChange = { customUa = it },
        label = "自定义 User-Agent",
        placeholder = "留空则使用上方预设格式",
        singleLine = true,
    )
    PrimaryButton(
        text = "保存并刷新",
        onClick = { onSave(mode, customUa.trim().takeIf { it.isNotEmpty() }) },
        modifier = Modifier.padding(top = 14.dp),
    )
}

@Composable
private fun NodePreprocessSheet(
    controller: SheetController,
    initialStripInfo: Boolean,
    initialKeywords: List<String>,
    initialRegex: String,
    initialRenameRules: List<com.wisp.core.parse.NodeRenameRule>,
    onSave: (Boolean, List<String>, String?, List<com.wisp.core.parse.NodeRenameRule>) -> Unit,
) {
    val c = LocalWispColors.current
    var stripInfo by remember { mutableStateOf(initialStripInfo) }
    var rawKeywords by remember { mutableStateOf(initialKeywords.joinToString("\n")) }
    var rawRegex by remember { mutableStateOf(initialRegex) }
    var rawRename by remember { mutableStateOf(com.wisp.core.parse.NodeRenameRule.formatLines(initialRenameRules)) }
    val regexInvalid = remember(rawRegex) {
        val t = rawRegex.trim()
        t.isNotEmpty() && runCatching { Regex(t) }.isFailure
    }

    SheetHeader(title = "节点过滤与重命名", controller = controller)
    SheetPanel {
        ToggleRow(
            title = "过滤套餐信息节点",
            subtitle = "自动隐藏剩余流量、到期时间、官网等提示节点",
            checked = stripInfo,
            onChange = { stripInfo = it },
        )
    }
    Spacer(Modifier.height(12.dp))
    Column(Modifier.fillMaxWidth().padding(horizontal = 2.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        WispTextField(
            value = rawKeywords,
            onValueChange = { rawKeywords = it },
            label = "排除关键词",
            placeholder = "每行或逗号分隔，命中任一词即隐藏",
            singleLine = false,
            minLines = 2,
            maxLines = 4,
        )
        WispTextField(
            value = rawRegex,
            onValueChange = { rawRegex = it },
            label = "排除正则",
            placeholder = "例如：倍率|实验|0\\.1x",
            singleLine = true,
        )
        if (regexInvalid) {
            Text("正则表达式语法有误", style = WispType.caption, color = c.red)
        }
        WispTextField(
            value = rawRename,
            onValueChange = { rawRename = it },
            label = "节点重命名",
            placeholder = "每行一条：原文本 => 替换文本（留空右侧即删除前缀）",
            singleLine = false,
            minLines = 2,
            maxLines = 4,
        )
    }
    PrimaryButton(
        text = "保存并刷新",
        enabled = !regexInvalid,
        onClick = {
            val keywords = rawKeywords.split('\n', ',', '，', ';', '；')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
            val rx = rawRegex.trim().takeIf { it.isNotEmpty() }
            val renames = com.wisp.core.parse.NodeRenameRule.parseLines(rawRename)
            onSave(stripInfo, keywords, rx, renames)
        },
        modifier = Modifier.padding(top = 16.dp),
    )
    if (initialStripInfo || initialKeywords.isNotEmpty() || initialRegex.isNotBlank() || initialRenameRules.isNotEmpty()) {
        LaterButton(
            text = "清空所有预处理规则",
            onClick = { onSave(false, emptyList(), null, emptyList()) },
        )
    }
}
