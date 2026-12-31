package com.wisp.app.feature.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.BuildConfig
import com.wisp.app.feature.proxy.personalTypeLabel
import com.wisp.app.feature.proxy.policyTargetLabel
import com.wisp.app.feature.proxy.policyTargetOptions
import com.wisp.app.feature.proxy.rememberAttachedResolution
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.IssueRow
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.PrimaryButton
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.RowIconBadge
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetHint
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.StatusDot
import com.wisp.app.ui.StatusPill
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.ToggleRow
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispInlineError
import com.wisp.app.ui.WispLoadingRow
import com.wisp.app.ui.WispPage
import com.wisp.app.ui.WispRow
import com.wisp.app.ui.WispRowMinHeight
import com.wisp.app.ui.WispSegment
import com.wisp.app.ui.WispType
import com.wisp.app.ui.readTextFromUri
import com.wisp.app.ui.rowPressFeedback
import com.wisp.app.ui.shareTextFile
import com.wisp.app.ui.writeTextToUri
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.ConflictResolution
import com.wisp.core.policy.MissingTargetResolution
import com.wisp.core.policy.PolicyAuditor
import com.wisp.core.policy.PolicyBackup
import com.wisp.core.policy.PolicyImportDecisions
import com.wisp.core.policy.PolicyImportMode
import com.wisp.core.policy.PolicyImportSummary
import com.wisp.core.policy.PolicyParseResult
import com.wisp.core.policy.PolicyScope
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.PolicyTransfer
import com.wisp.core.policy.ProfilePolicy
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Secondary Settings screen for credential-free personal policy backup & smart restore (v0.9.0).
 * Keeps node passwords, subscription URLs and VPN per-app scope strictly out of policy backups.
 */
@Composable
fun PolicyTransferScreen(
    graph: AppGraph,
    sheets: SheetController,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val c = LocalWispColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val currentConfig by graph.repository.currentConfig.collectAsStateWithLifecycle()
    val index by graph.repository.index.collectAsStateWithLifecycle()

    val activeProfileId = index.currentId
    val activeConfig = currentConfig?.takeIf { it.id == activeProfileId }
    val activeProfilePolicy = activeProfileId?.let { policyState.profiles[it] } ?: ProfilePolicy()
    val profileItemCount = activeProfilePolicy.personalRules.size + activeProfilePolicy.appPolicies.size

    var includeProfile by rememberSaveable(activeProfileId) { mutableStateOf(false) }
    var copiedFeedback by remember { mutableStateOf(false) }
    var pendingSaveJson by remember { mutableStateOf<String?>(null) }
    var pendingSaveWisp by remember { mutableStateOf<String?>(null) }
    var wispMode by remember { mutableStateOf<String?>(null) } // "export" | "import"
    var wispPassphrase by remember { mutableStateOf("") }
    var wispBusy by remember { mutableStateOf(false) }
    var pendingImportWispRaw by remember { mutableStateOf<String?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var statusNotice by remember { mutableStateOf<Pair<String, String?>?>(null) }

    LaunchedEffect(copiedFeedback) {
        if (copiedFeedback) {
            delay(3_000)
            copiedFeedback = false
        }
    }

    suspend fun buildExportJson(): String? {
        val snapshot = policyState
        val attachProfile = includeProfile && activeConfig != null && profileItemCount > 0
        val pkgs = buildList {
            addAll(snapshot.global.appPolicies.keys)
            if (attachProfile) addAll(activeProfilePolicy.appPolicies.keys)
        }.distinct()
        val labels = graph.appLabels.resolve(pkgs)
        val allConfigs = graph.repository.loadAllSourceConfigs().first.values
        return try {
            withContext(Dispatchers.Default) {
                val backup = PolicyTransfer.exportBackup(
                    globalPolicy = snapshot.global,
                    adSettings = snapshot.adSettings,
                    profilePolicy = activeProfilePolicy,
                    profileConfig = activeConfig,
                    appLabels = labels,
                    includeProfile = attachProfile,
                    exportedAtMs = System.currentTimeMillis(),
                    appVersion = BuildConfig.VERSION_NAME,
                    customGroups = snapshot.customGroups,
                    servicePolicies = snapshot.servicePolicies,
                    proxyChains = snapshot.proxyChains,
                    allSourceConfigs = allConfigs,
                )
                PolicyTransfer.encode(backup)
            }
        } catch (e: IllegalArgumentException) {
            errorMsg = e.message ?: "无法导出策略备份"
            null
        }
    }

    fun suggestedPolicyFileName(): String {
        val stamp = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        return "wisp-policy-$stamp.json"
    }

    suspend fun openImportPreview(rawText: String) {
        errorMsg = null
        statusNotice = null
        when (val parsed = withContext(Dispatchers.Default) { PolicyTransfer.parse(rawText) }) {
            is PolicyParseResult.Error -> errorMsg = parsed.message
            is PolicyParseResult.Ok -> {
                val backup = parsed.backup
                sheets.open(
                    SheetSpec("policy-import-preview-${System.nanoTime()}") { ctl ->
                        PolicyImportPreviewSheet(
                            graph = graph,
                            backup = backup,
                            controller = ctl,
                            onDone = { summary, auditCount ->
                                val parts = buildList {
                                    if (summary.appliedRules > 0) add("${summary.appliedRules} 条规则")
                                    if (summary.appliedApps > 0) add("${summary.appliedApps} 项应用分流")
                                    if (summary.appliedCustomGroups > 0) add("${summary.appliedCustomGroups} 个策略组")
                                    if (summary.appliedServicePolicies > 0) add("${summary.appliedServicePolicies} 项服务分流")
                                    if (summary.appliedProxyChains > 0) add("${summary.appliedProxyChains} 条链式代理")
                                    if (summary.appliedAdSettings) add("广告拦截设置")
                                }
                                val mainLine = if (parts.isEmpty()) {
                                    if (summary.removedItems > 0) "已移除 ${summary.removedItems} 项旧策略" else "已完成检查，无新增变更"
                                } else {
                                    "已恢复 ${parts.joinToString("  ")}"
                                }
                                val sub = buildList {
                                    if (parts.isNotEmpty() && summary.removedItems > 0) add("移除 ${summary.removedItems} 项旧策略")
                                    if (summary.skippedDuplicates > 0) add("跳过 ${summary.skippedDuplicates} 项重复")
                                    if (summary.skippedUnresolvedChains > 0) add("${summary.skippedUnresolvedChains} 条链路节点未匹配已跳过")
                                    if (summary.keptUninstalledApps > 0) add("预留 ${summary.keptUninstalledApps} 个未安装应用")
                                    if (auditCount > 0) add("规则页有 $auditCount 项优先级提示")
                                }.joinToString("  ").takeIf { it.isNotEmpty() }
                                statusNotice = mainLine to sub
                            },
                        )
                    },
                )
            }
        }
    }

    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val json = pendingSaveJson
        pendingSaveJson = null
        if (uri != null && json != null) {
            scope.launch {
                if (writeTextToUri(context, uri, json)) {
                    statusNotice = "已导出个人策略备份" to null
                } else {
                    errorMsg = "写入备份文件失败"
                }
            }
        }
    }

    val importFileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val text = readTextFromUri(context, uri, PolicyTransfer.MAX_IMPORT_BYTES)
                if (text == null) {
                    errorMsg = "无法读取所选文件，或文件超过 1 MB 上限"
                } else {
                    openImportPreview(text)
                }
            }
        }
    }

    val saveWispLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val sealed = pendingSaveWisp
        pendingSaveWisp = null
        if (uri != null && sealed == null) errorMsg = "备份已过期，请重新导出"
        if (uri != null && sealed != null) {
            wispBusy = true
            scope.launch {
                val saved = withContext(kotlinx.coroutines.NonCancellable) { writeTextToUri(context, uri, sealed) }
                wispBusy = false
                if (saved) {
                    wispMode = null
                    wispPassphrase = ""
                    statusNotice = "已导出离线加密备份（.wisp）" to "可与 Windows 桌面端直接互通恢复"
                } else {
                    errorMsg = "写入 .wisp 备份文件失败"
                }
            }
        }
    }

    val openWispLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            wispBusy = true
            scope.launch {
                val raw = readTextFromUri(context, uri, com.wisp.core.sync.WispOfflineBackupEnvelope.MAX_BACKUP_BYTES)
                wispBusy = false
                if (raw == null) {
                    errorMsg = "无法读取所选 .wisp 备份文件，或文件超过 4 MB 上限"
                } else {
                    pendingImportWispRaw = raw
                    wispMode = "import"
                    wispPassphrase = ""
                    errorMsg = null
                }
            }
        }
    }

    val s = com.wisp.app.ui.LocalAppStrings.current
    WispPage(
        title = s.tr("个人策略迁移", "Backup & Transfer"),
        onBack = onBack,
    ) {
        statusNotice?.let { (title, sub) ->
            Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusDot(tone = StatusTone.ACCENT, size = 7.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(title, style = WispType.bodyStrong, color = c.ink)
                        if (sub != null) {
                            Spacer(Modifier.height(2.dp))
                            Text(sub, style = WispType.caption, color = c.mid)
                        }
                    }
                    RowAction(s.tr("知道了", "Got it"), onClick = { statusNotice = null })
                }
            }
        }

        errorMsg?.let { msg ->
            WispInlineError(
                text = msg,
                actionLabel = s.tr("清除", "Clear"),
                onAction = { errorMsg = null },
                modifier = Modifier.padding(bottom = 12.dp),
            )
        }

        // ---- Cross-platform .wisp Offline Encrypted Backup (Android <-> Windows) ----
        GroupTitle(s.tr("离线加密备份（.wisp）", "Offline Encrypted Backup (.wisp)"), top = 2.dp)
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 12.dp)) {
            WispRow(
                title = s.tr("导出加密备份（含规则与订阅）", "Export Encrypted Backup"),
                subtitle = s.tr("与 Windows 桌面端完全互通，使用 AES-256-GCM 加密", "AES-256-GCM encrypted; compatible with Windows Desktop"),
                leading = { RowIconBadge(WispIcons.Lock, tint = c.accent, containerColor = c.focus) },
                onClick = {
                    if (wispBusy) return@WispRow
                    statusNotice = null
                    errorMsg = null
                    pendingImportWispRaw = null
                    wispPassphrase = ""
                    wispMode = if (wispMode == "export") null else "export"
                },
            )
            InsetDivider(16.dp)
            WispRow(
                title = s.tr("从 .wisp 文件恢复", "Restore from .wisp File"),
                leading = { RowIconBadge(WispIcons.FolderOutline, tint = c.mid, containerColor = c.neutralBg) },
                onClick = {
                    if (wispBusy) return@WispRow
                    statusNotice = null
                    errorMsg = null
                    runCatching { openWispLauncher.launch(arrayOf("*/*")) }.onFailure {
                        errorMsg = s.tr("无法打开系统文件选择器", "Could not open file picker")
                    }
                },
            )
            if (wispMode != null) {
                InsetDivider(16.dp)
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    com.wisp.app.ui.WispTextField(
                        value = wispPassphrase,
                        onValueChange = { if (!wispBusy) wispPassphrase = it },
                        placeholder = if (wispMode == "export") s.tr("设置加密口令（至少 6 位）", "Set passphrase (min 6 chars)") else s.tr("输入备份加密口令", "Enter backup passphrase"),
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PrimaryButton(
                            text = if (wispBusy) s.tr("处理中…", "Working…") else if (wispMode == "export") s.tr("加密并保存", "Encrypt & Save") else s.tr("解密并恢复", "Decrypt & Restore"),
                            enabled = !wispBusy && (if (wispMode == "export") wispPassphrase.length >= 6 else wispPassphrase.isNotEmpty()),
                            onClick = {
                                if (wispBusy) return@PrimaryButton
                                statusNotice = null
                                errorMsg = null
                                wispBusy = true
                                scope.launch {
                                    if (wispMode == "export") {
                                        val res = graph.exportOfflineWispBackup(wispPassphrase)
                                        wispBusy = false
                                        res.onSuccess { sealed ->
                                            wispPassphrase = ""
                                            pendingSaveWisp = sealed
                                            val stamp = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
                                            runCatching { saveWispLauncher.launch("wisp-backup-$stamp.wisp") }.onFailure {
                                                pendingSaveWisp = null
                                                errorMsg = "无法打开系统文件保存器"
                                            }
                                        }.onFailure { err ->
                                            errorMsg = err.message ?: "导出加密备份失败"
                                        }
                                    } else {
                                        val raw = pendingImportWispRaw
                                        if (raw == null) {
                                            wispBusy = false
                                            errorMsg = "请先选择 .wisp 备份文件"
                                            return@launch
                                        }
                                        val res = graph.importOfflineWispBackup(raw, wispPassphrase)
                                        wispBusy = false
                                        res.onSuccess { importedCount ->
                                            wispMode = null
                                            wispPassphrase = ""
                                            pendingImportWispRaw = null
                                            statusNotice = "已恢复离线加密备份" to (if (importedCount > 0) "同步导入 $importedCount 个订阅配置" else "已合并全部规则与策略")
                                        }.onFailure { err ->
                                            errorMsg = err.message ?: "解密或恢复失败"
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        // ---- Export panel ----
        GroupTitle("仅导出策略（不含订阅凭据）", top = 2.dp)
        val globalRulesCount = policyState.global.personalRules.size
        val globalAppsCount = policyState.global.appPolicies.size
        val groupsCount = policyState.customGroups.size
        val servicesCount = policyState.servicePolicies.size
        val chainsCount = policyState.proxyChains.size
        val adCustomCount = policyState.adSettings.blockDomains.size + policyState.adSettings.allowDomains.size
        val summaryText = buildList {
            add("规则 $globalRulesCount")
            add("应用 $globalAppsCount")
            if (groupsCount > 0) add("策略组 $groupsCount")
            if (servicesCount > 0) add("服务 $servicesCount")
            if (chainsCount > 0) add("链路 $chainsCount")
            add(if (policyState.adSettings.enabled) "广告拦截开" else "广告拦截关")
            if (adCustomCount > 0) add("名单 $adCustomCount")
        }.joinToString("  ")

        Panel(padding = PaddingValues(0.dp)) {
            WispRow(
                title = "备份范围",
                subtitle = summaryText,
                chevron = false,
            )
            if (activeConfig != null && profileItemCount > 0) {
                InsetDivider(16.dp)
                ToggleRow(
                    title = "附带当前配置专属策略",
                    subtitle = "${activeConfig.name} · $profileItemCount 项",
                    checked = includeProfile,
                    onChange = { includeProfile = it },
                )
            }
            InsetDivider(16.dp)
            WispRow(
                title = "保存为文件",
                leading = { RowIconBadge(WispIcons.FolderOutline, tint = c.accent, containerColor = c.focus) },
                onClick = {
                    errorMsg = null
                    scope.launch {
                        pendingSaveJson = buildExportJson() ?: return@launch
                        runCatching { saveLauncher.launch(suggestedPolicyFileName()) }.onFailure {
                            pendingSaveJson = null
                            errorMsg = "无法打开系统文件保存器"
                        }
                    }
                },
            )
            InsetDivider(56.dp)
            WispRow(
                title = "分享备份文件",
                leading = { RowIconBadge(WispIcons.Transfer, tint = c.mid, containerColor = c.neutralBg) },
                onClick = {
                    errorMsg = null
                    scope.launch {
                        val json = buildExportJson() ?: return@launch
                        val ok = shareTextFile(
                            context,
                            graph.repository.exportsDir(),
                            suggestedPolicyFileName(),
                            json,
                            "application/json",
                        )
                        if (!ok) errorMsg = "无法调起系统分享，请改用「保存为文件」"
                    }
                },
            )
            InsetDivider(56.dp)
            WispRow(
                title = "复制策略文本",
                value = if (copiedFeedback) "已复制" else null,
                valueColor = c.accent,
                leading = { RowIconBadge(WispIcons.Copy, tint = c.mid, containerColor = c.neutralBg) },
                chevron = false,
                onClick = {
                    errorMsg = null
                    scope.launch {
                        val json = buildExportJson() ?: return@launch
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val ok = runCatching {
                            requireNotNull(cm).setPrimaryClip(ClipData.newPlainText("Wisp Policy Backup", json))
                        }.isSuccess
                        if (ok) copiedFeedback = true else errorMsg = "写入剪贴板失败"
                    }
                },
            )
        }
        Text(
            "不含节点密码、订阅地址和连接记录",
            style = WispType.caption,
            color = c.mid,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
        )

        // ---- Import panel ----
        GroupTitle("导入与恢复", top = 16.dp)
        Panel(padding = PaddingValues(0.dp)) {
            WispRow(
                title = "从文件导入",
                leading = { RowIconBadge(WispIcons.Down, tint = c.accent, containerColor = c.focus) },
                onClick = {
                    errorMsg = null
                    runCatching {
                        importFileLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                    }.onFailure {
                        errorMsg = "无法打开系统文件选择器"
                    }
                },
            )
            InsetDivider(56.dp)
            WispRow(
                title = "从剪贴板导入",
                leading = { RowIconBadge(WispIcons.Copy, tint = c.mid, containerColor = c.neutralBg) },
                onClick = {
                    errorMsg = null
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    val clip = runCatching {
                        cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                    }.getOrNull()
                    if (clip.isNullOrBlank()) {
                        errorMsg = "剪贴板为空，请先复制策略备份文本"
                    } else {
                        scope.launch { openImportPreview(clip) }
                    }
                },
            )
        }
    }
}

/**
 * Smart Restore pre-flight preview sheet (v0.9.0):
 * - Automatically classifies ready items, duplicates (auto-skipped), conflicts, missing targets, and uninstalled apps.
 * - Group-level 1-tap defaults with optional per-item drill-down; zero name-based node guessing.
 * - Commits everything in a single atomic transaction via [PolicyTransactionCoordinator.importPolicy].
 */
@Composable
internal fun PolicyImportPreviewSheet(
    graph: AppGraph,
    backup: PolicyBackup,
    controller: SheetController,
    onDone: (PolicyImportSummary, Int) -> Unit,
) {
    val c = LocalWispColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val livePolicyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val liveConfig by graph.repository.currentConfig.collectAsStateWithLifecycle()
    val index by graph.repository.index.collectAsStateWithLifecycle()

    // Snapshot original state & active config on sheet open for CAS verification on commit.
    val originalState = remember { livePolicyState }
    val targetProfileId = remember { index.currentId }
    val shownConfig: WispConfig? = remember { liveConfig?.takeIf { it.id == targetProfileId } }
    val attachedRefs = targetProfileId?.let { originalState.policyFor(it).attachedNodes }.orEmpty()
    val attached = shownConfig?.let { rememberAttachedResolution(graph, it.id, attachedRefs) }
    val appRoutingSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    var loadingApps by remember { mutableStateOf(true) }
    var appCheckFailed by remember { mutableStateOf(false) }
    var installedPackages by remember { mutableStateOf<Set<String>>(emptySet()) }
    var localAppLabels by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var allLocalConfigs by remember { mutableStateOf<Map<String, WispConfig>>(emptyMap()) }

    LaunchedEffect(backup) {
        allLocalConfigs = graph.repository.loadAllSourceConfigs().first
        val packages = backup.globalApps.orEmpty() + backup.profileSection?.appPolicies.orEmpty()
        if (appRoutingSupported && packages.isNotEmpty()) {
            val requested = packages.mapTo(HashSet()) { it.packageName.trim() }
            installedPackages = withContext(Dispatchers.IO) {
                runCatching {
                    context.packageManager.getInstalledApplications(0).asSequence()
                        .filter { it.enabled && it.packageName != context.packageName && it.packageName in requested }
                        .map { it.packageName }.toSet()
                }.getOrNull()
            } ?: run {
                appCheckFailed = true
                return@LaunchedEffect
            }
            localAppLabels = graph.appLabels.resolve(installedPackages)
        }
        loadingApps = false
    }

    var mode by rememberSaveable { mutableStateOf(PolicyImportMode.MERGE) }
    var defaultConflict by rememberSaveable { mutableStateOf(ConflictResolution.KEEP_LOCAL) }
    var conflictOverrides by remember { mutableStateOf<Map<String, ConflictResolution>>(emptyMap()) }
    var defaultMissing by remember { mutableStateOf<MissingTargetResolution>(MissingTargetResolution.Skip) }
    var missingOverrides by remember { mutableStateOf<Map<String, MissingTargetResolution>>(emptyMap()) }
    var keepUninstalled by rememberSaveable { mutableStateOf(false) }
    var includeAds by rememberSaveable { mutableStateOf(true) }
    var includeProfile by rememberSaveable { mutableStateOf(shownConfig != null) }

    var readyExpanded by rememberSaveable { mutableStateOf(false) }
    var conflictsExpanded by rememberSaveable { mutableStateOf(false) }
    var uninstalledExpanded by rememberSaveable { mutableStateOf(false) }
    var pickingMissingId by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var opError by remember { mutableStateOf<String?>(null) }

    SheetHeader(
        title = "恢复个人策略",
        subtitle = backup.appVersion?.let { "来自 Wisp $it 备份" } ?: "导入前自动检查",
        controller = controller,
    )

    if (appCheckFailed) {
        WispInlineError(text = "无法核对已安装应用，请稍后重新导入")
        return
    }
    if (loadingApps || (shownConfig != null && attached == null)) {
        SheetPanel { WispLoadingRow("正在检查本机策略与已安装应用…") }
        return
    }

    val plan = remember(
        backup, originalState, shownConfig, installedPackages, localAppLabels, allLocalConfigs, mode, appRoutingSupported, includeProfile,
    ) {
        PolicyTransfer.planImport(
            backup = if (includeProfile) backup else backup.copy(profileSection = null),
            currentGlobal = originalState.global,
            currentProfile = targetProfileId?.let { originalState.policyFor(it) },
            currentAdSettings = originalState.adSettings,
            targetConfig = shownConfig,
            installedPackages = installedPackages,
            appRoutingSupported = appRoutingSupported,
            mode = mode,
            localAppLabels = localAppLabels,
            excludedPackage = context.packageName,
            currentCustomGroups = originalState.customGroups,
            currentServicePolicies = originalState.servicePolicies,
            currentProxyChains = originalState.proxyChains,
            allLocalConfigs = allLocalConfigs,
        )
    }

    val decisions = remember(
        defaultConflict, conflictOverrides, defaultMissing, missingOverrides, keepUninstalled, includeProfile, includeAds, mode,
    ) {
        PolicyImportDecisions(
            defaultConflict = defaultConflict,
            conflictOverrides = conflictOverrides,
            defaultMissingTarget = defaultMissing,
            missingTargetOverrides = missingOverrides,
            keepUninstalledApps = keepUninstalled,
            includeProfileSection = includeProfile && shownConfig != null,
            includeAdSettings = mode == PolicyImportMode.MERGE || includeAds,
        )
    }

    val previewApplication = remember(plan, decisions) {
        var idx = 0
        PolicyTransfer.applyPlan(
            plan = plan,
            currentGlobal = originalState.global,
            currentProfile = targetProfileId?.let { originalState.policyFor(it) },
            currentAdSettings = originalState.adSettings,
            decisions = decisions,
            currentCustomGroups = originalState.customGroups,
            currentServicePolicies = originalState.servicePolicies,
            currentProxyChains = originalState.proxyChains,
            idFactory = { "preview_${++idx}" },
        )
    }

    WispSegment(
        options = listOf("合并导入", "替换导入"),
        selectedIndex = if (mode == PolicyImportMode.MERGE) 0 else 1,
        onSelect = { idx ->
            val next = if (idx == 0) PolicyImportMode.MERGE else PolicyImportMode.REPLACE
            if (next != mode) {
                mode = next
                conflictOverrides = emptyMap()
                opError = null
            }
        },
        modifier = Modifier.padding(bottom = 10.dp),
    )

    // ---- 1. Overview card ----
    val visibleReadyRules = plan.readyRules
    val visibleReadyApps = plan.readyApps
    val readyTotal = visibleReadyRules.size + visibleReadyApps.size +
        plan.readyCustomGroups.size + plan.readyServicePolicies.size + plan.readyProxyChains.size

    SheetPanel {
        SheetRow(
            title = "可直接恢复",
            value = if (readyTotal > 0) "$readyTotal 项" else "无新增",
            trailing = if (readyTotal > 0) {
                {
                    Icon(
                        if (readyExpanded) WispIcons.ChevronUp else WispIcons.ChevronDown,
                        contentDescription = if (readyExpanded) "收起明细" else "展开明细",
                        tint = c.mid,
                        modifier = Modifier.size(16.dp),
                    )
                }
            } else null,
            onClick = if (readyTotal > 0) ({ readyExpanded = !readyExpanded }) else null,
        )
        if (readyExpanded && readyTotal > 0) {
            PreviewItems(visibleReadyRules) { _, r ->
                InsetDivider(16.dp)
                SheetRow(
                    title = r.value,
                    subtitle = "${personalTypeLabel(r.type)} · ${policyTargetLabel(shownConfig, r.target)}" +
                        if (!r.enabled) " · 已停用" else "",
                    trailing = {
                        StatusPill(
                            text = if (r.scope == PolicyScope.GLOBAL) "通用" else "当前",
                            tone = if (r.scope == PolicyScope.GLOBAL) StatusTone.ACCENT else StatusTone.NEUTRAL,
                        )
                    },
                )
            }
            PreviewItems(visibleReadyApps) { _, a ->
                InsetDivider(16.dp)
                SheetRow(
                    title = a.appLabelHint ?: a.packageName,
                    subtitle = "应用分流 · ${policyTargetLabel(shownConfig, a.target)}",
                    trailing = {
                        StatusPill(
                            text = if (a.scope == PolicyScope.GLOBAL) "通用" else "当前",
                            tone = if (a.scope == PolicyScope.GLOBAL) StatusTone.ACCENT else StatusTone.NEUTRAL,
                        )
                    },
                )
            }
        }

        plan.adSummary?.let { ad ->
            InsetDivider(16.dp)
            val adValue = when {
                mode == PolicyImportMode.REPLACE -> if (ad.backup.enabled) "替换为开启" else "替换为关闭"
                ad.newBlockDomains.isNotEmpty() || ad.newAllowDomains.isNotEmpty() ->
                    "新增 ${ad.newBlockDomains.size + ad.newAllowDomains.size} 条域名"
                ad.enabledDiffers -> "开关有冲突"
                else -> "与本机一致"
            }
            if (mode == PolicyImportMode.REPLACE && ad.backup != originalState.adSettings) {
                ToggleRow(
                    title = "替换广告拦截设置与名单",
                    subtitle = "$adValue · ${ad.backup.blockDomains.size + ad.backup.allowDomains.size} 条域名",
                    checked = includeAds,
                    onChange = { includeAds = it },
                )
            } else SheetRow(title = "广告拦截", value = adValue)
        }

        if (plan.readyCustomGroups.isNotEmpty() || plan.readyServicePolicies.isNotEmpty() || plan.readyProxyChains.isNotEmpty()) {
            InsetDivider(16.dp)
            val orchSummary = buildList {
                if (plan.readyCustomGroups.isNotEmpty()) add("策略组 ${plan.readyCustomGroups.size}")
                if (plan.readyServicePolicies.isNotEmpty()) add("服务 ${plan.readyServicePolicies.size}")
                if (plan.readyProxyChains.isNotEmpty()) add("链路 ${plan.readyProxyChains.size}")
            }.joinToString("  ")
            SheetRow(title = "路由编排", value = orchSummary)
        }
        if (plan.incompleteGroups.isNotEmpty()) {
            InsetDivider(16.dp)
            IssueRow(text = "${plan.incompleteGroups.size} 个策略组有来源或节点未能匹配，请在恢复后检查成员")
        }
        if (plan.unresolvedServices > 0) {
            InsetDivider(16.dp)
            IssueRow(text = "${plan.unresolvedServices} 项服务分流的目标不可用，已跳过")
        }
        if (plan.unresolvedProxyChains.isNotEmpty()) {
            InsetDivider(16.dp)
            IssueRow(
                text = "${plan.unresolvedProxyChains.size} 条链式代理未匹配到可用节点或策略组，已跳过",
            )
        }

        if (plan.duplicateCount > 0) {
            InsetDivider(16.dp)
            SheetRow(title = "自动跳过重复", value = "${plan.duplicateCount} 项")
        }

        val profSec = backup.profileSection
        if (profSec != null) {
            InsetDivider(16.dp)
            if (shownConfig != null) {
                ToggleRow(
                    title = "恢复专属策略到「${shownConfig.name}」",
                    subtitle = profSec.profileNameHint?.takeIf { it != shownConfig.name }
                        ?.let { "原配置：$it" },
                    checked = includeProfile,
                    onChange = { includeProfile = it },
                )
            } else {
                IssueRow(text = "尚未导入配置，备份中的专属策略将跳过")
            }
        }
    }

    val visibleMissing = remember(plan.missingTargets, keepUninstalled) {
        plan.missingTargets.filter { it.app?.installed != false || keepUninstalled }
    }
    if (visibleMissing.isNotEmpty()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GroupTitle("找不到节点或策略组 · ${visibleMissing.size}", Modifier.weight(1f), horizontal = 4.dp, top = 0.dp, bottom = 0.dp)
            RowAction("全部跳过", onClick = {
                defaultMissing = MissingTargetResolution.Skip
                missingOverrides = emptyMap()
            })
            Spacer(Modifier.width(10.dp))
            RowAction("改默认代理", onClick = {
                defaultMissing = MissingTargetResolution.UseDefaultProxy
                missingOverrides = emptyMap()
            })
        }
        val repickOptions = remember(com.wisp.app.ui.LocalAppStrings.current.isEnglish, shownConfig, attached) {
            shownConfig?.let { cfg ->
                policyTargetOptions(cfg, includeFollow = false, includeReject = false, attachedNodes = requireNotNull(attached))
                    .filter { it.raw.startsWith("NODE:") || it.raw.startsWith("GROUP:") }
            }.orEmpty()
        }
        SheetPanel {
            PreviewItems(visibleMissing) { idx, item ->
                if (idx > 0) InsetDivider(16.dp)
                val chosen = decisions.missingTargetFor(item.id)
                val resLabel = when (chosen) {
                    MissingTargetResolution.Skip -> "跳过"
                    MissingTargetResolution.UseDefaultProxy -> "默认代理"
                    is MissingTargetResolution.Repick -> policyTargetLabel(shownConfig, chosen.target, attachedRefs)
                }
                val resTone = when (chosen) {
                    MissingTargetResolution.Skip -> StatusTone.WARN
                    else -> StatusTone.ACCENT
                }
                val expanded = pickingMissingId == item.id
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = WispRowMinHeight)
                        .rowPressFeedback(onClick = { pickingMissingId = if (expanded) null else item.id })
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            item.title,
                            style = WispType.bodyStrong.copy(fontWeight = FontWeight.Medium),
                            color = c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "原目标：${item.targetHint ?: item.originalTarget}",
                            style = WispType.caption,
                            color = c.mid,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    StatusPill(resLabel, resTone)
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        if (expanded) WispIcons.ChevronUp else WispIcons.ChevronDown,
                        contentDescription = null,
                        tint = c.mid,
                        modifier = Modifier.size(16.dp),
                    )
                }
                if (expanded) {
                    InsetDivider(16.dp)
                    SheetRow(
                        title = "跳过此项",
                        checked = chosen == MissingTargetResolution.Skip,
                        onClick = {
                            missingOverrides = missingOverrides + (item.id to MissingTargetResolution.Skip)
                            pickingMissingId = null
                        },
                    )
                    InsetDivider(16.dp)
                    SheetRow(
                        title = "改为默认代理",
                        checked = chosen == MissingTargetResolution.UseDefaultProxy,
                        onClick = {
                            missingOverrides = missingOverrides + (item.id to MissingTargetResolution.UseDefaultProxy)
                            pickingMissingId = null
                        },
                    )
                    if (item.allowProfileRepick && repickOptions.isNotEmpty()) {
                        PreviewItems(repickOptions, maxHeight = 220) { _, opt ->
                            InsetDivider(16.dp)
                            SheetRow(
                                title = opt.label,
                                subtitle = opt.sub,
                                checked = (chosen as? MissingTargetResolution.Repick)?.target == opt.raw,
                                onClick = {
                                    missingOverrides = missingOverrides + (item.id to MissingTargetResolution.Repick(opt.raw))
                                    pickingMissingId = null
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    val visibleUninstalled = plan.uninstalledApps
    if (visibleUninstalled.isNotEmpty()) {
        GroupTitle("本机尚未安装的应用 · ${visibleUninstalled.size}", horizontal = 4.dp, top = 14.dp, bottom = 6.dp)
        SheetPanel {
            ToggleRow(
                title = "预先保留未安装应用",
                subtitle = "开启后装回应用即自动生效；关闭则跳过",
                checked = keepUninstalled,
                onChange = { keepUninstalled = it },
            )
            InsetDivider(16.dp)
            SheetRow(
                title = "查看未安装清单",
                value = "${visibleUninstalled.size} 个",
                trailing = {
                    Icon(
                        if (uninstalledExpanded) WispIcons.ChevronUp else WispIcons.ChevronDown,
                        contentDescription = null,
                        tint = c.mid,
                        modifier = Modifier.size(16.dp),
                    )
                },
                onClick = { uninstalledExpanded = !uninstalledExpanded },
            )
            if (uninstalledExpanded) {
                PreviewItems(visibleUninstalled) { _, app ->
                    InsetDivider(16.dp)
                    SheetRow(
                        title = app.appLabelHint ?: app.packageName,
                        subtitle = if (app.appLabelHint != null && app.appLabelHint != app.packageName) app.packageName else null,
                        value = policyTargetLabel(shownConfig, app.target),
                    )
                }
            }
        }
    }

    val missingIds = remember(plan) { plan.missingTargets.mapTo(HashSet()) { it.id } }
    val visibleConflicts = plan.conflicts.filter {
        (it.app?.installed != false || keepUninstalled) &&
            (it.id !in missingIds || decisions.missingTargetFor(it.id) != MissingTargetResolution.Skip)
    }
    if (visibleConflicts.isNotEmpty()) {
        GroupTitle("冲突项 · ${visibleConflicts.size}", horizontal = 4.dp, top = 14.dp, bottom = 6.dp)
        WispSegment(
            options = listOf("全部保留本机", "全部使用备份"),
            selectedIndex = if (defaultConflict == ConflictResolution.KEEP_LOCAL) 0 else 1,
            onSelect = { idx ->
                defaultConflict = if (idx == 0) ConflictResolution.KEEP_LOCAL else ConflictResolution.USE_BACKUP
                conflictOverrides = emptyMap()
            },
            modifier = Modifier.padding(bottom = 8.dp),
        )
        SheetPanel {
            SheetRow(
                title = "查看冲突明细",
                value = if (defaultConflict == ConflictResolution.KEEP_LOCAL) "默认保留本机" else "默认使用备份",
                trailing = {
                    Icon(
                        if (conflictsExpanded) WispIcons.ChevronUp else WispIcons.ChevronDown,
                        contentDescription = null,
                        tint = c.mid,
                        modifier = Modifier.size(16.dp),
                    )
                },
                onClick = { conflictsExpanded = !conflictsExpanded },
            )
            if (conflictsExpanded) {
                PreviewItems(visibleConflicts) { _, item ->
                    InsetDivider(16.dp)
                    val chosen = decisions.conflictFor(item.id)
                    val useBackup = chosen == ConflictResolution.USE_BACKUP
                    val replacement = if (item.id !in missingIds) item.backupSummary else {
                        when (val picked = decisions.missingTargetFor(item.id)) {
                            is MissingTargetResolution.Repick -> policyTargetLabel(shownConfig, picked.target, attachedRefs)
                            else -> "默认代理"
                        }
                    }
                    val tier = if (item.scope == PolicyScope.GLOBAL) "通用" else "当前"
                    SheetRow(
                        title = item.title,
                        subtitle = "$tier · 本机 ${item.localSummary} → 备份 $replacement",
                        trailing = {
                            StatusPill(
                                text = if (useBackup) "用备份" else "留本机",
                                tone = if (useBackup) StatusTone.ACCENT else StatusTone.NEUTRAL,
                            )
                        },
                        onClick = {
                            conflictOverrides = conflictOverrides + (
                                item.id to if (useBackup) ConflictResolution.KEEP_LOCAL else ConflictResolution.USE_BACKUP
                                )
                        },
                    )
                }
            }
        }
    }

    if (plan.skippedInvalidCount > 0 || plan.skippedAppsBecauseUnsupported > 0) {
        val notes = buildList {
            if (plan.skippedInvalidCount > 0) add("已忽略 ${plan.skippedInvalidCount} 条格式无效的条目")
            if (plan.skippedAppsBecauseUnsupported > 0) add("当前系统低于 Android 10，已忽略 ${plan.skippedAppsBecauseUnsupported} 项应用分流")
        }.joinToString("；")
        SheetHint(notes, top = 2)
    }

    opError?.let { msg ->
        WispInlineError(text = msg, modifier = Modifier.padding(top = 10.dp))
    }

    val removed = previewApplication.summary.removedItems
    if (plan.unsafeReplacement) {
        SheetHint("备份含无效条目，建议改用合并导入", top = 8)
    } else if (removed > 0) {
        IssueRow(text = "替换将移除 $removed 项本机策略")
    }
    val appliedCount = previewApplication.summary.totalApplied
    val willModify = originalState.withImport(previewApplication, targetProfileId) != originalState

    PrimaryButton(
        text = when {
            !willModify -> "无变更，关闭"
            mode == PolicyImportMode.REPLACE -> "确认替换并应用"
            else -> "确认恢复 $appliedCount 项"
        },
        busy = busy,
        enabled = !willModify || !plan.unsafeReplacement,
        modifier = Modifier.padding(top = 14.dp),
        onClick = {
            if (!willModify) {
                controller.close()
                return@PrimaryButton
            }
            busy = true
            opError = null
            scope.launch {
                val res = graph.controller.policyCoordinator.importPolicy(
                    plan = plan,
                    decisions = decisions,
                    original = originalState,
                    shownConfig = shownConfig,
                )
                if (res.ok) {
                    val after = graph.policyStore.current()
                    val auditCount = withContext(Dispatchers.Default) {
                        shownConfig?.let {
                            val policy = after.policyFor(it.id)
                            val resolved = graph.repository.resolveAttachedNodes(it.id, policy.attachedNodes)
                            PolicyAuditor.audit(it, policy, after.global, resolved, after.customGroups, after.proxyChains).size
                        } ?: 0
                    }
                    controller.close()
                    res.summary?.let { onDone(it, auditCount) }
                } else {
                    busy = false
                    opError = res.message ?: "导入失败，原策略未改动"
                }
            }
        },
    )
    if (mode == PolicyImportMode.REPLACE) {
        SheetHint("替换模式仅覆盖所选层级，其余保持不变", top = 2)
    }
}

@Composable
private fun <T> PreviewItems(items: List<T>, maxHeight: Int = 320, row: @Composable (Int, T) -> Unit) {
    if (items.isEmpty()) return
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = maxHeight.dp)) {
        itemsIndexed(items) { index, item -> row(index, item) }
    }
}
