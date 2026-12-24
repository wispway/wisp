package com.wisp.app.feature.profiles

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wisp.app.AppGraph
import com.wisp.app.data.ProfileIndex
import com.wisp.app.data.ProfileSummary
import com.wisp.app.data.Redactor
import com.wisp.app.data.SubFetchException
import com.wisp.app.data.SubscriptionUserinfo
import com.wisp.app.data.activeResourceWarnings
import com.wisp.app.feature.home.ImportOptions
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.ImportOutcome
import com.wisp.app.service.ImportOutcomeMapper
import com.wisp.app.service.ResourceIssue
import com.wisp.app.service.RunState
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.IssueRow
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.Pressable
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.RowDivider
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetHint
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.SmallSpinner
import com.wisp.app.ui.WispAlert
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispPage
import com.wisp.app.ui.WispType
import com.wisp.app.ui.changeSummaryText
import com.wisp.app.ui.expireLabel
import com.wisp.app.ui.formatTrafficAmount
import com.wisp.app.ui.pressFeedback
import com.wisp.app.ui.relativeTime
import com.wisp.app.ui.suggestedExportName
import com.wisp.app.ui.writeTextToUri
import com.wisp.app.ui.readTextFromUri
import com.wisp.app.ui.fileNameFromUri
import com.wisp.app.ui.shareTextFile
import com.wisp.core.model.Codes
import com.wisp.core.model.Diagnostic
import com.wisp.core.model.ImportReport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Profiles page (PRD §3.3 C, docs/preview light1). One card per profile with quota, issue rows,
 * last-success time and the subscription update action; all management lives in sheets.
 */
@Composable
fun ProfilesScreen(
    graph: AppGraph,
    index: ProfileIndex,
    state: RunState,
    sheets: SheetController,
    scope: CoroutineScope,
    busyState: MutableState<String?>,
    pendingImport: ImportKind?,
    onPendingImportConsumed: () -> Unit,
    onOpenHome: () -> Unit,
) {
    val context = LocalContext.current
    val c = LocalWispColors.current
    var busy by busyState
    var replaceTargetId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingExportId by rememberSaveable { mutableStateOf<String?>(null) }
    var renameTarget by remember { mutableStateOf<ProfileSummary?>(null) }
    var deleteTarget by remember { mutableStateOf<ProfileSummary?>(null) }
    var exportTarget by remember { mutableStateOf<Pair<ProfileSummary, Boolean>?>(null) }
    var actionError by remember { mutableStateOf<String?>(null) }
    var failedDelete by remember { mutableStateOf<ProfileSummary?>(null) }

    fun deleteProfileNow(p: ProfileSummary) {
        scope.launch {
            busy = "正在删除配置…"
            val result = runCatching { graph.controller.deleteProfile(p.id) }
            busy = null
            if (result.isSuccess) {
                failedDelete = null
                actionError = null
            } else {
                failedDelete = p
            }
        }
    }

    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()

    fun openResult(profileId: String?, outcome: ImportOutcome, title: String? = null) {
        val committed = graph.repository.index.value
        val summary = profileId?.let { id -> committed.profiles.firstOrNull { it.id == id } }
        val current = profileId != null && profileId == committed.currentId
        val enriched = outcome.copy(
            profileName = summary?.name ?: outcome.profileName,
            isCurrent = current,
            isSubscription = !summary?.sourceUrl.isNullOrBlank(),
        )
        val retryResources: (() -> Unit)? = if (profileId != null && outcome.ok && outcome.resourceIssues.any { it.kind != ImportOutcomeMapper.KIND_PROVIDER }) {
            {
                graph.controller.retryResourcesFromUi(profileId)
            }
        } else null
        val specId = "import-result-${System.nanoTime()}"
        sheets.open(SheetSpec(specId) { ctl ->
            val retry: (() -> Unit)? = retryResources?.let { r -> { ctl.close(); r() } }
            if (title != null) {
                SheetHeader(title = title, controller = ctl)
                ImportResultBody(ctl, enriched, onHome = onOpenHome, onSetCurrent = {
                    profileId?.let { graph.controller.selectProfile(it) }
                }, onRetryResources = retry)
            } else {
                ImportResultSheet(
                    controller = ctl,
                    outcome = enriched,
                    onHome = onOpenHome,
                    onSetCurrent = { profileId?.let { graph.controller.selectProfile(it) } },
                    onRetryResources = retry,
                )
            }
        })
    }

    fun finishImport(profileId: String?, report: ImportReport) {
        val outcome = ImportOutcomeMapper.map(report)
        val stored = profileId ?: report.profileId
        openResult(stored, outcome)
    }

    // The host owns this operation so switching pages does not abandon a confirmed import.
    fun downloadSubscription(url: String, name: String?) {
        if (busy != null) return
        scope.launch {
            busy = "正在下载订阅…"
            val report = try {
                val response = graph.http.fetchSubscriptionWithHeader(url)
                val info = SubscriptionUserinfo.parse(response.userinfoHeader)
                graph.controller.importProfile(response.text, name, url, info, true)
            } catch (e: SubFetchException) {
                ImportReport(false, errors = listOf(Diagnostic(e.code, "subscription", e.message ?: "订阅下载失败")))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ImportReport(false, errors = listOf(Diagnostic(Codes.E_SUB_005, "subscription", "订阅下载失败")))
            } finally {
                busy = null
            }
            finishImport(null, report)
        }
    }

    /** Confirms a locally recognised plan: type + redacted summary first, fetch/save only on confirm. */
    fun showPreview(plan: PreviewPlan) {
        when (plan) {
            is PreviewPlan.Invalid -> sheets.open(SheetSpec("import-invalid") { ctl ->
                InvalidPreviewSheet(ctl, plan.sourceTitle, plan.typeTitle, plan.summary)
            })
            is PreviewPlan.Subscription -> sheets.open(SheetSpec("import-preview") { ctl ->
                ImportPreviewSheet(
                    controller = ctl,
                    sourceTitle = plan.sourceTitle,
                    typeTitle = plan.typeTitle,
                    summary = plan.summary,
                    confirmLabel = plan.confirmLabel,
                    onConfirm = {
                        ctl.close()
                        downloadSubscription(plan.rawUrl, plan.name)
                    },
                )
            })
            is PreviewPlan.Content -> sheets.open(SheetSpec("import-preview") { ctl ->
                ImportPreviewSheet(
                    controller = ctl,
                    sourceTitle = plan.sourceTitle,
                    typeTitle = plan.typeTitle,
                    summary = plan.summary,
                    confirmLabel = plan.confirmLabel,
                    onConfirm = {
                        ctl.close()
                        scope.launch {
                            busy = "正在解析并检查配置…"
                            val r = withContext(Dispatchers.IO) { graph.controller.importProfile(plan.text, plan.name, null) }
                            busy = null
                            finishImport(null, r)
                        }
                    },
                )
            })
        }
    }

    val qrFlow = rememberQrFlow(
        sheets = sheets,
        onToast = { toast(it) },
        onPlan = { sourceTitle, raw, name -> showPreview(ImportRecognizer.plan(sourceTitle, raw, name)) },
    )

    val importFileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                busy = "正在读取文件并导入…"
                val text = readTextFromUri(context, uri)
                busy = null
                if (text.isNullOrBlank()) {
                    openResult(null, ImportOutcomeMapper.map(ImportReport(false, errors = listOf(Diagnostic(Codes.E_IMPORT_001, "file", "文件为空或无法读取")))))
                } else {
                    val fallback = fileNameFromUri(context, uri)?.substringBeforeLast('.')?.takeIf { it.isNotBlank() }
                    showPreview(ImportRecognizer.plan("本地文件", text, fallback))
                }
            }
        }
    }
    val updateFileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = replaceTargetId
        replaceTargetId = null
        if (uri != null && id != null) {
            scope.launch {
                busy = "正在读取替换文件…"
                val text = readTextFromUri(context, uri)
                if (text.isNullOrBlank()) {
                    busy = null
                    openResult(id, ImportOutcomeMapper.map(ImportReport(false, profileId = id, errors = listOf(Diagnostic(Codes.E_IMPORT_001, "file", "文件为空或无法读取")))))
                } else {
                    val r = withContext(Dispatchers.IO) { graph.controller.updateProfile(id, text) }
                    busy = null
                    openResult(id, ImportOutcomeMapper.map(r))
                }
            }
        }
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val id = pendingExportId
        pendingExportId = null
        if (uri != null && id != null) {
            scope.launch {
                val json = graph.repository.exportConfig(id)
                if (json == null) actionError = "导出失败：配置内容不可读"
                else if (!writeTextToUri(context, uri, json)) actionError = "写入导出文件失败"
            }
        }
    }

    fun startImport(kind: ImportKind) {
        if (busy != null) return
        when (kind) {
            ImportKind.ADD -> sheets.open(SheetSpec("add-profile") { ctl ->
                AddProfileSheet(ctl) { pick ->
                    ctl.close()
                    startImport(pick)
                }
            })
            ImportKind.URL -> sheets.open(SheetSpec("import-url") { ctl ->
                UrlInputSheet(ctl) { url, name ->
                    ctl.replace(SheetSpec("import-url-preview") { p ->
                        ImportPreviewSheet(
                            controller = p,
                            sourceTitle = "订阅地址",
                            typeTitle = name ?: hostOf(url),
                            summary = redactUrl(url),
                            confirmLabel = "确认并下载",
                            onConfirm = {
                                p.close()
                                downloadSubscription(url, name)
                            },
                        )
                    })
                }
            })
            ImportKind.PASTE -> qrFlow.launchPaste()
            ImportKind.FILE -> {
                runCatching {
                    importFileLauncher.launch(arrayOf("application/json", "text/plain", "application/x-yaml", "text/yaml", "*/*"))
                }.onFailure { toast("无法打开系统文件选择器") }
            }
            ImportKind.SCAN -> qrFlow.launchScan()
            ImportKind.PHOTO -> qrFlow.launchPhoto()
        }
    }

    LaunchedEffect(pendingImport) {
        val kind = pendingImport ?: return@LaunchedEffect
        onPendingImportConsumed()
        startImport(kind)
    }

    WispPage(
        title = "配置",
        actions = {
            IconTool(WispIcons.Scan, "扫描二维码", onClick = { startImport(ImportKind.SCAN) })
            IconTool(WispIcons.Plus, "添加配置", onClick = { startImport(ImportKind.ADD) })
        },
    ) {
        if (busy != null) {
            Panel(modifier = Modifier.padding(bottom = 12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SmallSpinner()
                    Spacer(Modifier.width(10.dp))
                    Text(busy ?: "", style = WispType.label, color = c.mid)
                }
            }
        }
        actionError?.let { msg ->
            Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 12.dp)) {
                IssueRow(text = msg, actionLabel = "知道了", onAction = { actionError = null })
            }
        }
        failedDelete?.let { p ->
            Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 12.dp)) {
                IssueRow(
                    text = "删除「${p.name}」失败",
                    actionLabel = "重试",
                    onAction = { deleteProfileNow(p) },
                )
            }
        }
        if (index.profiles.isEmpty()) {
            GroupTitle("添加配置", Modifier.padding(top = 0.dp))
            Panel(padding = PaddingValues(0.dp)) {
                ImportOptions { pick ->
                    val kind = when (pick) {
                        com.wisp.app.feature.home.HomeImport.SCAN -> ImportKind.SCAN
                        com.wisp.app.feature.home.HomeImport.PHOTO -> ImportKind.PHOTO
                        com.wisp.app.feature.home.HomeImport.URL -> ImportKind.URL
                        com.wisp.app.feature.home.HomeImport.PASTE -> ImportKind.PASTE
                        com.wisp.app.feature.home.HomeImport.FILE -> ImportKind.FILE
                        com.wisp.app.feature.home.HomeImport.ADD -> ImportKind.ADD
                    }
                    startImport(kind)
                }
            }
            return@WispPage
        }
        val sorted = index.profiles.sortedWith(
            compareByDescending<ProfileSummary> { it.id == index.currentId }.thenBy { it.name },
        )
        // One continuous grouped list separated by hairlines rather than a stacked card per profile (PRD §3.7 C).
        Panel(padding = PaddingValues(0.dp)) {
            sorted.forEachIndexed { idx, p ->
                if (idx > 0) RowDivider()
                val update = state.updates[p.id]
                val issues = remember(p.resourceWarnings, p.scheme, p.id, state.runtimeWarnings, state.runningProfileId) {
                    val runtime = if (state.runningProfileId == p.id) state.runtimeWarnings else emptyList()
                    ImportOutcomeMapper.map(ImportReport(true, warnings = p.activeResourceWarnings() + runtime)).resourceIssues
                }
                ProfileCard(
                    profile = p,
                    isCurrent = p.id == index.currentId,
                    busy = busy != null || update?.busy == true,
                    update = update,
                    issues = issues,
                    onSelect = { graph.controller.selectProfile(p.id) },
                    onUpdate = { graph.controller.updateProfileFromUi(p.id) },
                    onApplyPending = { graph.controller.applyPending(p.id) },
                    onShowIssues = {
                        val specId = "issues-${p.id}"
                        sheets.open(SheetSpec(specId) { ctl -> ResourceIssueSheet(ctl, p, issues, onRetry = {
                            ctl.close()
                            graph.controller.retryResourcesFromUi(p.id)
                        }) })
                    },
                    onManage = {
                        sheets.open(SheetSpec("profile-detail-${p.id}") { ctl ->
                            ProfileDetailSheet(
                                controller = ctl,
                                graph = graph,
                                profile = p,
                                onRename = { renameTarget = p },
                                onExport = { exportTarget = p to false },
                                onShare = { exportTarget = p to true },
                                onReplaceLocal = if (p.sourceUrl.isNullOrBlank()) {
                                    {
                                        sheets.open(SheetSpec("local-replace-${p.id}") { rc ->
                                            LocalReplaceSheet(
                                                controller = rc,
                                                onFile = {
                                                    replaceTargetId = p.id
                                                    runCatching {
                                                        updateFileLauncher.launch(arrayOf("application/json", "text/plain", "application/x-yaml", "text/yaml", "*/*"))
                                                    }.onFailure { toast("无法打开系统文件选择器") }
                                                },
                                                onPaste = {
                                                    rc.replace(SheetSpec("local-replace-paste-${p.id}") { pc ->
                                                        PasteSheet(pc, title = "粘贴替换内容", confirmLabel = "更新") { text, _ ->
                                                            pc.close()
                                                            scope.launch {
                                                                busy = "正在更新配置…"
                                                                val r = withContext(Dispatchers.IO) { graph.controller.updateProfile(p.id, text) }
                                                                busy = null
                                                                openResult(p.id, ImportOutcomeMapper.map(r))
                                                            }
                                                        }
                                                    })
                                                },
                                            )
                                        })
                                    }
                                } else null,
                                onDelete = { deleteTarget = p },
                            )
                        })
                    },
                )
            }
        }
        Spacer(Modifier.height(8.dp))
    }

    renameTarget?.let { p ->
        RenameDialog(
            initial = p.name,
            onDismiss = { renameTarget = null },
            onSave = { newName ->
                renameTarget = null
                if (newName.isNotBlank()) {
                    scope.launch {
                        if (!runCatching { graph.controller.renameProfile(p.id, newName) }.getOrDefault(false)) {
                            toast("重命名失败，请重试")
                        }
                    }
                }
            },
        )
    }

    deleteTarget?.let { p ->
        WispAlert(
            title = "删除配置",
            message = if (p.id == index.currentId)
                "删除当前配置会先断开连接，再选中下一份配置（不会自动连接另一份）；如果没有其他配置则回到空状态。此操作不可撤销。"
            else "确认删除「${p.name}」？此操作不可撤销。",
            confirmText = "删除",
            danger = true,
            onConfirm = {
                deleteTarget = null
                deleteProfileNow(p)
            },
            onDismiss = { deleteTarget = null },
        )
    }

    exportTarget?.let { (p, share) ->
        WispAlert(
            title = if (share) "分享配置" else "导出配置",
            message = "导出文件包含节点凭据，以及可能带令牌的资源地址；不会包含原订阅地址。请妥善保管，仅在可信位置保存或分享。",
            confirmText = if (share) "继续分享" else "继续导出",
            onConfirm = {
                exportTarget = null
                if (!share) {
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
            },
            onDismiss = { exportTarget = null },
        )
    }
}

@Composable
private fun ProfileCard(
    profile: ProfileSummary,
    isCurrent: Boolean,
    busy: Boolean,
    update: com.wisp.app.service.UpdateUi?,
    issues: List<ResourceIssue>,
    onSelect: () -> Unit,
    onUpdate: () -> Unit,
    onApplyPending: () -> Unit,
    onShowIssues: () -> Unit,
    onManage: () -> Unit,
) {
    val c = LocalWispColors.current
    val isSubscription = !profile.sourceUrl.isNullOrBlank()
    val userinfo = profile.userinfo
    val retry = update?.takeIf { it.resourceRetry }
    val refresh = update?.takeUnless { it.resourceRetry }
    Column(Modifier.fillMaxWidth()) {
        // header: name + source line, current badge / set-current action (tapping the text opens management)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .pressFeedback(role = Role.Button, onClick = onManage)
                .semantics { contentDescription = "${profile.name}，管理配置" }
                .padding(horizontal = 20.dp, vertical = 15.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(profile.name, style = WispType.bodyStrong.copy(fontWeight = FontWeight.SemiBold, fontSize = 17.sp), color = c.ink, maxLines = 2)
                Spacer(Modifier.height(4.dp))
                Text("${if (isSubscription) "订阅" else "本地"} · ${profile.nodes} 个节点", style = WispType.caption, color = c.mid)
            }
            if (isCurrent) {
                Text("使用中", style = WispType.label, color = c.accent, fontWeight = FontWeight.Medium)
            } else {
                RowAction("设为当前", onClick = onSelect, enabled = !busy)
            }
        }
        // quota / expiry block (only when the server provided valid values)
        if (userinfo != null && (userinfo.hasQuota || userinfo.hasExpire)) {
            RowDivider(Modifier.padding(horizontal = 20.dp))
            QuotaBlock(userinfo)
        }
        profile.pendingUpdate?.let { pending ->
            RowDivider(Modifier.padding(horizontal = 20.dp))
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("下次连接生效", style = WispType.bodyStrong, color = c.ink)
                    Spacer(Modifier.height(3.dp))
                    Text(
                        changeSummaryText(pending.changes),
                        style = WispType.caption,
                        color = c.mid,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                }
                RowAction("立即应用", onClick = onApplyPending, enabled = !busy)
            }
        }
        // resource issue row (e.g. geosite-cn missing)
        if (issues.isNotEmpty() || retry?.busy == true || retry?.ok == false) {
            RowDivider(Modifier.padding(horizontal = 20.dp))
            val dns = issues.firstOrNull { it.isDomesticDns }
            IssueRow(
                text = when {
                    retry?.busy == true -> "正在下载资源…"
                    retry?.ok == false -> retry.failureText
                    dns != null && dns.reusedCache -> "国内域名列表已沿用缓存"
                    dns != null -> "国内域名解析有变"
                    issues.first().reusedCache -> "${issues.first().label} 已沿用缓存"
                    else -> "部分资源缺失"
                },
                actionLabel = if (issues.isEmpty()) null else "查看",
                busy = retry?.busy == true,
                onAction = onShowIssues,
            )
        }
        RowDivider(Modifier.padding(horizontal = 20.dp))
        if (isSubscription) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    if (refresh?.ok == false) {
                        Text(refresh.failureText, style = WispType.label, color = c.warn)
                        Spacer(Modifier.height(3.dp))
                    }
                    Text(relativeTime(profile.lastSuccessAt ?: profile.updatedAt), style = WispType.label, color = c.mid)
                }
                if (refresh?.busy == true) {
                    Box(Modifier.size(48.dp).semantics { contentDescription = "正在更新订阅" }, contentAlignment = Alignment.Center) {
                        SmallSpinner(color = c.accent, size = 18.dp)
                    }
                } else {
                    IconTool(WispIcons.Refresh, if (refresh?.ok == false) "重试更新" else "更新订阅", onUpdate, enabled = !busy)
                }
            }
        } else {
            Pressable(
                onClick = onManage,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("导入结果", style = WispType.bodyStrong, color = c.ink)
                        Spacer(Modifier.height(4.dp))
                        Text(relativeTime(profile.lastSuccessAt ?: profile.updatedAt), style = WispType.caption, color = c.mid)
                    }
                    androidx.compose.material3.Icon(
                        WispIcons.Right,
                        contentDescription = null,
                        tint = c.quiet.copy(alpha = 0.72f),
                        modifier = Modifier.height(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun QuotaBlock(userinfo: com.wisp.app.data.SubscriptionUserinfo) {
    val c = LocalWispColors.current
    val used = userinfo.usedBytes
    val total = userinfo.total
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (used != null && total != null && userinfo.exhausted) {
                Text("已用尽", style = WispType.bodyStrong.copy(fontWeight = FontWeight.SemiBold, fontSize = 18.sp), color = c.warn)
            } else if (used != null && total != null) {
                val remaining = (total - used).coerceAtLeast(0L)
                Row(verticalAlignment = Alignment.Bottom) {
                    Text("剩余 ", style = WispType.body, color = c.ink)
                    Text(
                        formatTrafficAmount(remaining),
                        style = WispType.bodyStrong.copy(fontWeight = FontWeight.Bold, fontSize = 21.sp),
                        color = c.ink,
                    )
                }
            } else if (userinfo.hasExpire) {
                Text("有效期", style = WispType.body, color = c.ink)
            }
            Spacer(Modifier.weight(1f))
            if (userinfo.hasExpire) {
                Text(
                    expireLabel(userinfo.expireEpochSec!!),
                    style = WispType.caption,
                    color = c.mid,
                    textAlign = TextAlign.End,
                    modifier = Modifier.padding(start = 10.dp),
                )
            }
        }
        if (used != null && total != null && total > 0L) {
            Spacer(Modifier.height(12.dp))
            val fraction = (userinfo.remainingBytes!!.toDouble() / total.toDouble()).coerceIn(0.0, 1.0).toFloat()
            Box(
                Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(10.dp)).background(c.track),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(fraction)
                        .height(6.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(c.lineDown),
                )
            }
            Spacer(Modifier.height(9.dp))
            Text(
                "已用 ${formatTrafficAmount(used)}，共 ${formatTrafficAmount(total)}",
                style = WispType.caption,
                color = c.mid,
            )
        }
    }
}

/** Shows grouped resource issues with impact and a retry action for downloadable resources. */
@Composable
private fun ResourceIssueSheet(
    controller: SheetController,
    profile: ProfileSummary,
    issues: List<ResourceIssue>,
    onRetry: () -> Unit,
) {
    val c = LocalWispColors.current
    SheetHeader(title = "资源提示", subtitle = profile.name, controller = controller)
    SheetPanel {
        issues.forEachIndexed { i, issue ->
            if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp)) {
                Text(issue.label, style = WispType.bodyStrong, color = c.ink)
                Spacer(Modifier.height(4.dp))
                Text(
                    if (issue.reusedCache) "本次更新失败，已沿用本机缓存；相关规则继续按缓存内容生效。" else issue.impact,
                    style = WispType.label,
                    color = c.mid,
                    lineHeight = 22.sp,
                )
            }
        }
    }
    if (issues.any { it.kind != ImportOutcomeMapper.KIND_PROVIDER }) {
        RowAction("重试下载资源", onClick = onRetry, modifier = Modifier.padding(top = 8.dp))
    }
    if (issues.any { it.kind == ImportOutcomeMapper.KIND_PROVIDER }) {
        SheetHint(if (profile.sourceUrl.isNullOrBlank()) "请重新导入原文件以刷新节点来源。" else "请更新订阅以刷新节点来源。")
    }
}

/** Result body used when a custom title (e.g. local replace) is needed. */
@Composable
private fun ImportResultBody(
    controller: SheetController,
    outcome: ImportOutcome,
    onHome: () -> Unit,
    onSetCurrent: () -> Unit,
    onRetryResources: (() -> Unit)? = null,
) {
    ImportResultSheet(controller = controller, outcome = outcome, onHome = onHome, onSetCurrent = onSetCurrent, onRetryResources = onRetryResources)
}

@Composable
private fun RenameDialog(initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    val c = LocalWispColors.current
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.panel,
        titleContentColor = c.ink,
        shape = RoundedCornerShape(21.dp),
        title = { Text("重命名配置", style = WispType.sheetTitle, color = c.ink) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("显示名称") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = c.ink,
                    unfocusedTextColor = c.ink,
                    focusedBorderColor = c.accent,
                    unfocusedBorderColor = c.edge,
                    focusedLabelColor = c.accent,
                    unfocusedLabelColor = c.mid,
                    cursorColor = c.accent,
                ),
            )
        },
        confirmButton = {
            TextButton(onClick = { onSave(name.trim()) }) { Text("保存", color = c.accent, fontWeight = FontWeight.SemiBold) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消", color = c.mid) } },
    )
}

private fun hostOf(url: String): String = com.wisp.app.data.hostOfUrl(url) ?: "订阅"

/** Redacted summary: only scheme + host, never the path/query token. */
private fun redactUrl(url: String): String = runCatching {
    val u = okhttp3.HttpUrl.Companion.run { url.toHttpUrlOrNull() }
    if (u == null) Redactor.sanitize(url) else "${u.scheme}://${u.host}"
}.getOrDefault("订阅地址")
