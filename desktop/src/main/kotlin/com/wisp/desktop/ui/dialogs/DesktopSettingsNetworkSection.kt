package com.wisp.desktop.ui.dialogs

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.LocalNetworkOptions
import com.wisp.core.compile.PerAppMode
import com.wisp.core.compile.ProbeSpec
import com.wisp.core.compile.ProxyMode
import com.wisp.core.parse.NodeRenameRule
import com.wisp.core.util.NetUtil
import com.wisp.desktop.data.windowsProcessName
import com.wisp.desktop.runtime.DesktopPolicyUpdateResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.wisp.desktop.cloud.DesktopAuthConfig
import com.wisp.desktop.cloud.DesktopAuthProvider
import com.wisp.desktop.cloud.DesktopCloudResult
import com.wisp.desktop.cloud.DesktopCloudService
import com.wisp.desktop.cloud.DesktopSnapshotItem
import com.wisp.desktop.data.DesktopAccountState
import com.wisp.desktop.data.DesktopProfileOverride
import com.wisp.desktop.data.DesktopProfileState
import com.wisp.desktop.data.DesktopProfileStore
import com.wisp.desktop.data.DesktopRuntimeState
import com.wisp.desktop.data.DesktopSettings
import com.wisp.desktop.data.DesktopSyncStatus
import com.wisp.desktop.data.TrayStyle
import com.wisp.desktop.runtime.DesktopAppGraph
import com.wisp.desktop.runtime.DesktopNetworkInfo
import com.wisp.desktop.runtime.DesktopNetworkSceneMonitor
import com.wisp.desktop.runtime.DesktopUpdateChecker
import com.wisp.desktop.runtime.DesktopUpdateInfo
import com.wisp.desktop.runtime.HotkeySpec
import com.wisp.desktop.runtime.WindowsStartupManager
import com.wisp.desktop.ui.components.CraftedAuthButton
import com.wisp.desktop.ui.components.CraftedAuthField
import com.wisp.desktop.ui.components.DesktopAccountAvatar
import com.wisp.desktop.ui.components.DesktopButton
import com.wisp.desktop.ui.components.DesktopTextField
import com.wisp.desktop.ui.components.GitHubBrandVector
import com.wisp.desktop.ui.components.LocalDesktopToast
import com.wisp.desktop.ui.components.OAuthProviderIcon
import com.wisp.desktop.ui.components.SlidingSegmentedControl
import com.wisp.desktop.ui.components.TextActionLink
import com.wisp.desktop.ui.components.ThirdPartyProviderSlot
import com.wisp.desktop.ui.components.WispBrandMark
import com.wisp.desktop.ui.components.WispDesktopSwitch
import com.wisp.desktop.ui.theme.DesktopFormat
import com.wisp.desktop.ui.theme.LocalDesktopColors
import com.wisp.desktop.ui.theme.LocalDesktopStrings
import com.wisp.desktop.ui.theme.WispDesktopType
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import com.wisp.core.parse.ProfileParser
import com.wisp.desktop.data.DesktopHttp
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch


@Composable
internal fun SettingsNetworkSection(
    graph: DesktopAppGraph,
    settings: DesktopSettings,
    runtime: DesktopRuntimeState,
    scope: CoroutineScope,
    drafts: SettingsDrafts,
    applySettings: ((DesktopSettings) -> DesktopSettings) -> Unit,
) {
    val c = LocalDesktopColors.current
    val s = LocalDesktopStrings.current
    val toast = LocalDesktopToast.current
    var saving by drafts.saving
    var tunSvcBusy by drafts.tunSvcBusy
    var portText by drafts.portText
    var directDns by drafts.directDns
    var remoteDoh by drafts.remoteDoh
    var probeUrlText by drafts.probeUrlText
    var bypassText by drafts.bypassText
    var binPath by drafts.binPath
    var sniffTimeoutText by drafts.sniffTimeoutText
    var fakeIpRangeText by drafts.fakeIpRangeText
    var newDnsDomain by drafts.newDnsDomain
    var newDnsServer by drafts.newDnsServer
    var detectedNet by drafts.detectedNet
    var newWifiSsid by drafts.newWifiSsid
    var newWifiMode by drafts.newWifiMode
    var draftAllow by drafts.draftAllow
    val processMode = if (draftAllow) PerAppMode.ALLOW else settings.processProxyMode
    var newProcessName by drafts.newProcessName
    val policyDataState by graph.policyDataUpdater.state.collectAsState()
    val policyState by graph.policyStore.state.collectAsState()

    LaunchedEffect(Unit) {
        detectedNet = DesktopNetworkSceneMonitor.detectCurrentNetwork()
        graph.controller.refreshTunServiceStatus()
    }
    SettingsGroupPanel(title = s.tr("分流策略", "Routing Scheme")) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(s.tr("规则分流方案", "Rule Mode Behavior"), style = WispDesktopType.bodyMedium, color = c.ink)
                Text(
                    when (com.wisp.core.policy.Scheme.normalize(settings.routingScheme)) {
                        com.wisp.core.policy.Scheme.SMART -> s.tr("国内域名、国内 IP 与局域网直连，其余走代理", "Direct for CN & LAN; proxy everything else")
                        com.wisp.core.policy.Scheme.PROXY_ONLY -> s.tr("仅个人与服务规则指定的流量走代理", "Proxy only traffic matched by your rules")
                        else -> s.tr("完全按订阅自带的规则列表匹配", "Follow rules bundled in the active profile")
                    },
                    style = WispDesktopType.small,
                    color = c.quiet,
                )
            }
            SlidingSegmentedControl(
                items = listOf(
                    com.wisp.core.policy.Scheme.SMART to s.tr("智能分流", "Smart"),
                    com.wisp.core.policy.Scheme.ORIGINAL to s.tr("原配置", "Original"),
                    com.wisp.core.policy.Scheme.PROXY_ONLY to s.tr("仅指定", "Specified"),
                ),
                selected = com.wisp.core.policy.Scheme.normalize(settings.routingScheme),
                onSelect = { scheme -> applySettings { it.copy(routingScheme = scheme) } },
            )
        }
    }
    SettingsGroupPanel(title = s.tunVirtualNic) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(s.tunStack, style = WispDesktopType.bodyMedium, color = c.ink)
            SlidingSegmentedControl(
                items = EffectiveSettings.TUN_STACKS.map { it to it.uppercase() },
                selected = settings.tunStack,
                onSelect = { st -> applySettings { it.copy(tunStack = st) } },
            )
        }
        SettingsInsetDivider()
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(s.tr("Windows TUN 系统服务", "Windows TUN System Service"), style = WispDesktopType.bodyMedium, color = c.ink)
                Text(
                    if (runtime.tunServiceInstalled) s.tr("已就绪，开关 TUN 无需管理员重启", "Ready — toggle TUN without UAC prompts")
                    else s.tr("安装一次后即可普通权限静默开关 TUN", "Install once to toggle TUN without elevation"),
                    style = WispDesktopType.small,
                    color = if (runtime.tunServiceInstalled) c.success else c.quiet,
                )
            }
            DesktopButton(
                text = when {
                    tunSvcBusy -> s.tr("处理中…", "Working...")
                    runtime.tunServiceInstalled -> s.tr("卸载服务", "Uninstall")
                    else -> s.tr("安装服务", "Install")
                },
                accentSoft = !runtime.tunServiceInstalled,
                enabled = !tunSvcBusy,
                onClick = {
                    if (tunSvcBusy) return@DesktopButton
                    tunSvcBusy = true
                    scope.launch {
                        val res = if (runtime.tunServiceInstalled) {
                            graph.tunService.uninstallService()
                        } else {
                            graph.tunService.installService()
                        }
                        graph.controller.refreshTunServiceStatus()
                        tunSvcBusy = false
                        res.onSuccess {
                            toast.success(
                                if (runtime.tunServiceInstalled) s.tr("已卸载 TUN 服务", "TUN service uninstalled")
                                else s.tr("TUN 系统服务已安装就绪", "TUN system service installed"),
                            )
                        }.onFailure { err ->
                            toast.warning(err.message ?: s.tr("操作 TUN 服务失败", "TUN service operation failed"))
                        }
                    }
                },
            )
        }
    }

    SettingsGroupPanel(title = s.tr("连接自愈与巡检", "Recovery & Failover")) {
        SettingSwitchRow(s.tr("休眠唤醒与切网自动恢复", "Auto-recover after sleep or network switch"), settings.autoRecoverOnWake) { on ->
            scope.launch {
                if (!graph.settingsStore.update { it.copy(autoRecoverOnWake = on) }) {
                    toast.error(s.tr("未能保存自动恢复开关", "Failed to save preference"))
                }
            }
        }
        SettingsInsetDivider()
        SettingSwitchRow(s.tr("节点故障自动切换", "Auto-failover on node error"), settings.autoFailover) { on ->
            scope.launch {
                if (!graph.settingsStore.update { it.copy(autoFailover = on) }) {
                    toast.error(s.tr("未能保存自动切换开关", "Failed to save preference"))
                }
            }
        }
    }

    SettingsGroupPanel(title = s.tr("系统代理绕过列表", "System Proxy Bypass")) {
        Text(
            s.tr(
                "默认已绕过本机与常见内网地址，可追加不走系统代理的域名或网段（分号或换行分隔）",
                "Localhost and private LAN ranges are bypassed by default. Add extra domains or subnets (semicolon or newline separated).",
            ),
            style = WispDesktopType.small,
            color = c.quiet,
        )
        DesktopTextField(
            value = bypassText,
            onValueChange = { bypassText = it },
            placeholder = s.tr("例如 *.corp.local;nas.home;100.64.*", "e.g. *.corp.local;nas.home;100.64.*"),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (bypassText.isNotBlank() || settings.systemProxyBypass.isNotBlank()) {
                TextActionLink(s.tr("恢复默认", "Reset"), color = c.mid) {
                    bypassText = ""
                    scope.launch {
                        if (graph.controller.updateSystemProxyBypass("").await()) {
                            toast.success(s.tr("已恢复默认绕过列表", "Bypass list reset to default"))
                        } else {
                            toast.error(s.tr("更新绕过列表失败", "Failed to update bypass list"))
                        }
                    }
                }
            }
            DesktopButton(s.saveAndApply, accentSoft = true) {
                scope.launch {
                    if (graph.controller.updateSystemProxyBypass(bypassText).await()) {
                        toast.success(s.tr("已更新系统代理绕过列表", "System proxy bypass updated"))
                    } else {
                        toast.error(s.tr("更新绕过列表失败", "Failed to update bypass list"))
                    }
                }
            }
        }
    }

    AnimatedVisibility(
        visible = settings.expertMode,
        enter = expandVertically(tween(240)) + fadeIn(tween(200)),
        exit = shrinkVertically(tween(180)) + fadeOut(tween(140)),
    ) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
    SettingsGroupPanel(title = s.tr("网络场景", "Network Scenes")) {
        SettingSwitchRow(s.tr("按网络自动切换模式", "Auto-switch mode by network"), settings.networkScenesEnabled) { on ->
            scope.launch {
                if (!graph.settingsStore.update { it.copy(networkScenesEnabled = on) }) {
                    toast.error(s.tr("保存网络场景失败", "Failed to save network scenes"))
                }
            }
        }
        if (settings.networkScenesEnabled) {
            SettingsInsetDivider()
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(s.tr("当前网络", "Current Network"), style = WispDesktopType.caption, color = c.mid)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(detectedNet.label, style = WispDesktopType.monoStrong, color = c.ink)
                    val curSsid = detectedNet.wifiSsid
                    if (!curSsid.isNullOrBlank() && curSsid !in settings.wifiModeRules) {
                        TextActionLink(s.tr("填入", "Fill")) { newWifiSsid = curSsid }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(s.tr("有线网络默认", "Ethernet Default"), style = WispDesktopType.caption, color = c.mid)
                SlidingSegmentedControl(
                    items = listOf(
                        null to s.tr("不切换", "Keep"),
                        ProxyMode.RULE to s.modeRule,
                        ProxyMode.DIRECT to s.modeDirect,
                        ProxyMode.GLOBAL to s.modeGlobal,
                    ),
                    selected = settings.ethernetMode,
                    onSelect = { m ->
                        scope.launch { graph.settingsStore.update { it.copy(ethernetMode = m) } }
                    },
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                DesktopTextField(newWifiSsid, { newWifiSsid = it }, s.tr("Wi-Fi 名称（SSID）", "Wi-Fi SSID"), modifier = Modifier.weight(1f))
                SlidingSegmentedControl(
                    items = listOf(ProxyMode.RULE to s.modeRule, ProxyMode.DIRECT to s.modeDirect, ProxyMode.GLOBAL to s.modeGlobal),
                    selected = newWifiMode,
                    onSelect = { newWifiMode = it },
                )
                DesktopButton(s.tr("添加", "Add"), accentSoft = true, enabled = newWifiSsid.trim().isNotEmpty()) {
                    val ssid = newWifiSsid.trim()
                    scope.launch {
                        if (graph.settingsStore.update { it.copy(wifiModeRules = it.wifiModeRules + (ssid to newWifiMode)) }) {
                            newWifiSsid = ""
                            toast.success(s.tr("已添加 Wi-Fi 场景「$ssid」", "Added Wi-Fi scene \"$ssid\""))
                        }
                    }
                }
            }
            settings.wifiModeRules.forEach { (ssid, mode) ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(ssid, style = WispDesktopType.bodyMedium, color = c.ink)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        val modeLbl = when (mode) {
                            ProxyMode.RULE -> s.modeRule
                            ProxyMode.GLOBAL -> s.modeGlobal
                            ProxyMode.DIRECT -> s.modeDirect
                        }
                        Text(modeLbl, style = WispDesktopType.small, color = c.accent)
                        TextActionLink(s.tr("移除", "Remove"), color = c.red) {
                            scope.launch {
                                graph.settingsStore.update { it.copy(wifiModeRules = it.wifiModeRules - ssid) }
                            }
                        }
                    }
                }
            }
        }
    }

    SettingsGroupPanel(title = s.tr("进程接管模式", "Process Takeover Scope")) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(s.tr("代理范围", "Scope"), style = WispDesktopType.bodyMedium, color = c.ink)
            SlidingSegmentedControl(
                items = listOf(
                    PerAppMode.ALL to s.tr("全部进程", "All"),
                    PerAppMode.ALLOW to s.tr("仅代理指定", "Allowlist"),
                    PerAppMode.DISALLOW to s.tr("绕过指定", "Bypass"),
                ),
                selected = processMode,
                onSelect = { nextMode ->
                    if (nextMode == PerAppMode.ALLOW && settings.processScope(nextMode).isEmpty()) {
                        toast.info(s.tr("请先添加至少一个要代理的进程名", "Add at least one process to proxy"))
                        draftAllow = true
                    } else {
                        draftAllow = false
                        if (settings.processProxyMode != nextMode) applySettings { it.copy(processProxyMode = nextMode) }
                    }
                },
            )
        }
        if (processMode != PerAppMode.ALL) {
            val isAllow = processMode == PerAppMode.ALLOW
            val currentList = if (isAllow) settings.allowProcesses else settings.disallowProcesses
            SettingsInsetDivider()
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                DesktopTextField(
                    value = newProcessName,
                    onValueChange = { newProcessName = it },
                    placeholder = if (isAllow) s.tr("添加仅代理进程（如 chrome.exe）", "Process to proxy (e.g. chrome.exe)")
                    else s.tr("添加绕过进程（如 steam.exe）", "Process to bypass (e.g. steam.exe)"),
                    modifier = Modifier.weight(1f),
                )
                DesktopButton(s.tr("添加", "Add"), accentSoft = true, enabled = newProcessName.trim().isNotEmpty()) {
                    val clean = windowsProcessName(newProcessName)
                    if (clean == null) {
                        toast.warning(s.tr("进程名格式无效", "Invalid process name"))
                        return@DesktopButton
                    }
                    if (clean in currentList) {
                        toast.info(s.tr("该进程已在列表中", "Process already listed"))
                        return@DesktopButton
                    }
                    newProcessName = ""
                    applySettings { cur ->
                        if (isAllow) cur.copy(processProxyMode = PerAppMode.ALLOW, allowProcesses = (cur.allowProcesses + clean).distinct())
                        else cur.copy(disallowProcesses = (cur.disallowProcesses + clean).distinct())
                    }
                }
            }
            if (currentList.isEmpty()) {
                Text(
                    if (isAllow) s.tr("尚未添加进程，添加后即对所选进程生效", "Add processes to enable allowlist mode")
                    else s.tr("尚未添加绕过进程", "No bypassed processes yet"),
                    style = WispDesktopType.small,
                    color = c.quiet,
                )
            } else {
                currentList.forEach { proc ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(proc, style = WispDesktopType.monoStrong, color = c.ink, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        TextActionLink(s.tr("移除", "Remove"), color = c.red) {
                            applySettings { cur ->
                                if (isAllow) {
                                    val next = cur.allowProcesses - proc
                                    cur.copy(
                                        allowProcesses = next,
                                        processProxyMode = if (next.isEmpty()) PerAppMode.ALL else cur.processProxyMode,
                                    )
                                } else {
                                    cur.copy(disallowProcesses = cur.disallowProcesses - proc)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    }
    }

    SettingsGroupPanel(title = s.tr("策略规则库", "Routing Rule Database")) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(s.tr("版本 ${policyDataState.version}", "Version ${policyDataState.version}"), style = WispDesktopType.bodyStrong, color = c.ink)
                Text(
                    s.tr(
                        "直连域名 ${policyDataState.domesticDomainsCount} · 广告规则 ${policyDataState.adDomainsCount}",
                        "Direct ${policyDataState.domesticDomainsCount} · Adblock ${policyDataState.adDomainsCount}",
                    ),
                    style = WispDesktopType.small,
                    color = c.mid,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (policyDataState.isOverridden) {
                    TextActionLink(s.tr("恢复随包", "Reset Bundled"), color = c.mid) {
                        scope.launch {
                            if (graph.policyDataUpdater.resetToBundled()) toast.info(s.tr("已恢复随包规则库", "Restored bundled rule database"))
                            else toast.warning(s.tr("恢复或应用规则库失败", "Failed to restore rule database"))
                        }
                    }
                }
                DesktopButton(
                    text = if (policyDataState.checking) s.tr("更新中…", "Checking...") else s.tr("检查规则库", "Check Updates"),
                    accentSoft = true,
                    enabled = !policyDataState.checking,
                ) {
                    scope.launch {
                        when (val r = graph.policyDataUpdater.checkAndUpdate()) {
                            is DesktopPolicyUpdateResult.Updated -> toast.success(s.tr("规则库已更新至 ${r.version}", "Rule database updated to ${r.version}"))
                            is DesktopPolicyUpdateResult.UpToDate -> toast.info(s.tr("规则库已是最新版本", "Rule database is up to date"))
                            is DesktopPolicyUpdateResult.Error -> toast.warning(r.message)
                        }
                    }
                }
            }
        }
    }

    SettingsGroupPanel(title = s.tr("端口、测速与 DNS", "Port, Probe & DNS")) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DesktopTextField(portText, { if (!saving) portText = it.filter(Char::isDigit).take(5) }, s.tr("端口（7890）", "Port (7890)"), modifier = Modifier.width(116.dp))
            DesktopTextField(directDns, { if (!saving) directDns = it }, s.tr("直连 DNS（223.5.5.5）", "Direct DNS (223.5.5.5)"), modifier = Modifier.weight(1f))
        }
        DesktopTextField(remoteDoh, { if (!saving) remoteDoh = it }, s.tr("远程 DoH（https://1.1.1.1/dns-query）", "Remote DoH (https://1.1.1.1/dns-query)"), modifier = Modifier.fillMaxWidth())
        DesktopTextField(probeUrlText, { if (!saving) probeUrlText = it }, s.tr("测速探测 URL（https://www.gstatic.com/generate_204）", "Probe URL (https://www.gstatic.com/generate_204)"), modifier = Modifier.fillMaxWidth())

        AnimatedVisibility(
            visible = settings.expertMode,
            enter = expandVertically(tween(220)) + fadeIn(tween(180)),
            exit = shrinkVertically(tween(160)) + fadeOut(tween(120)),
        ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsInsetDivider()
        Text(s.tr("DNS 分流映射（指定域名走自定义上游，支持云同步）", "Per-domain DNS overrides (cloud-synced)"), style = WispDesktopType.small, color = c.mid)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            DesktopTextField(newDnsDomain, { newDnsDomain = it }, s.tr("域名后缀（如 corp.local）", "Domain suffix (e.g. corp.local)"), modifier = Modifier.weight(1f))
            DesktopTextField(newDnsServer, { newDnsServer = it }, s.tr("上游 DNS（如 10.0.0.53）", "Upstream DNS (e.g. 10.0.0.53)"), modifier = Modifier.weight(1f))
            DesktopButton(s.tr("添加", "Add"), accentSoft = true, enabled = newDnsDomain.isNotBlank() && newDnsServer.isNotBlank()) {
                val dom = LocalNetworkOptions.host(newDnsDomain)
                val srv = newDnsServer.trim()
                if (dom == null || !NetUtil.isValidDirectDns(srv)) {
                    toast.warning(s.tr("请填写有效的域名后缀与 IPv4 / DoH / DoT 地址", "Enter a valid domain suffix and IPv4/DoH/DoT server"))
                    return@DesktopButton
                }
                newDnsDomain = ""
                newDnsServer = ""
                val res = graph.controller.updatePolicy { cur ->
                    cur.copy(dnsMappings = cur.dnsMappings + (dom to srv))
                }
                scope.launch {
                    if (res.await()) toast.success(s.tr("已添加 DNS 映射 $dom", "Added DNS mapping for $dom"))
                    else toast.error(s.tr("保存 DNS 映射失败", "Failed to save DNS mapping"))
                }
            }
        }
        policyState.dnsMappings.entries.sortedBy { it.key }.forEach { (dom, srv) ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(dom, style = WispDesktopType.monoStrong, color = c.ink, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(srv, style = WispDesktopType.mono, color = c.mid)
                    TextActionLink(s.tr("移除", "Remove"), color = c.red) {
                        val res = graph.controller.updatePolicy { cur -> cur.copy(dnsMappings = cur.dnsMappings - dom) }
                        scope.launch { if (!res.await()) toast.error(s.tr("移除 DNS 映射失败", "Failed to remove DNS mapping")) }
                    }
                }
            }
        }
        }
        }
    }

    AnimatedVisibility(
        visible = settings.expertMode,
        enter = expandVertically(tween(240)) + fadeIn(tween(200)),
        exit = shrinkVertically(tween(180)) + fadeOut(tween(140)),
    ) {
    SettingsGroupPanel(title = s.tr("代理内核", "Proxy Core")) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(s.tr("当前状态", "Status"), style = WispDesktopType.caption, color = c.mid)
            Text(
                if (runtime.singBoxFound) s.tr("已就绪  v${runtime.singBoxVersion}", "Ready  v${runtime.singBoxVersion}")
                else s.tr("未找到内核组件", "Core binary not found"),
                style = WispDesktopType.small.copy(fontWeight = FontWeight.SemiBold),
                color = if (runtime.singBoxFound) c.success else c.amber,
            )
        }
        DesktopTextField(binPath, { if (!saving) binPath = it }, s.tr("自定义内核路径（留空使用内置内核）", "Custom core path (leave blank for built-in)"), modifier = Modifier.fillMaxWidth())
        SettingsInsetDivider()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DesktopTextField(
                value = sniffTimeoutText,
                onValueChange = { if (!saving) sniffTimeoutText = it },
                placeholder = s.tr("嗅探超时 ms（50–1000）", "Sniff timeout ms (50–1000)"),
                modifier = Modifier.weight(1f),
            )
            DesktopTextField(
                value = fakeIpRangeText,
                onValueChange = { if (!saving) fakeIpRangeText = it },
                placeholder = s.tr("Fake-IP 网段（198.18.0.0/15）", "Fake-IP CIDR (198.18.0.0/15)"),
                modifier = Modifier.weight(1f),
            )
        }
    }
    }

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        DesktopButton(s.saveAndApply, primary = true, enabled = !saving) {
            if (saving) return@DesktopButton
            val port = portText.toIntOrNull()
            if (port == null || !LocalNetworkOptions.validPort(port)) {
                val reservedEnd = ProbeSpec.BASE_PORT + ProbeSpec.SLOT_COUNT - 1
                toast.warning(s.tr("请填写 1024–65535，避开保留端口 ${ProbeSpec.BASE_PORT}–$reservedEnd", "Enter 1024–65535 (excluding ${ProbeSpec.BASE_PORT}–$reservedEnd)"))
                return@DesktopButton
            }
            if ((directDns.isNotBlank() && !NetUtil.isValidDirectDns(directDns.trim())) ||
                (remoteDoh.isNotBlank() && !NetUtil.isValidHttpsUrl(remoteDoh.trim())) ||
                (probeUrlText.isNotBlank() && !NetUtil.isValidHttpsUrl(probeUrlText.trim()))
            ) {
                toast.warning(s.tr("DNS 或测速探测 URL 格式不正确", "Invalid DNS or probe URL"))
                return@DesktopButton
            }
            val sniffMs = sniffTimeoutText.trim().toIntOrNull()
            if (settings.expertMode && (sniffMs == null || sniffMs !in 50..1000)) {
                toast.warning(s.tr("嗅探超时需在 50–1000 ms 之间", "Sniff timeout must be 50–1000 ms"))
                return@DesktopButton
            }
            val fakeIpCidr = fakeIpRangeText.trim().ifBlank { EffectiveSettings.DEFAULT_FAKEIP_RANGE }
            if (settings.expertMode && !NetUtil.isSingBoxCidr(fakeIpCidr, ipv6 = false)) {
                toast.warning(s.tr("Fake-IP 网段需为有效 IPv4 CIDR（如 198.18.0.0/15）", "Fake-IP range must be valid IPv4 CIDR"))
                return@DesktopButton
            }
            val dns = directDns.trim().ifBlank { "223.5.5.5" }
            val doh = remoteDoh.trim().ifBlank { "https://1.1.1.1/dns-query" }
            val probe = probeUrlText.trim().ifBlank { com.wisp.core.compile.Compiler.DEFAULT_URLTEST_URL }
            val path = binPath.trim().ifBlank { null }
            val resolvedSniff = if (settings.expertMode && sniffMs != null) sniffMs else settings.sniffTimeoutMs
            val resolvedFakeIp = if (settings.expertMode) fakeIpCidr else settings.fakeIpInet4Range
            saving = true
            val result = graph.controller.saveAndReload {
                val saved = graph.settingsStore.update {
                    it.copy(
                        mixedPort = port,
                        directDns = dns,
                        remoteDoh = doh,
                        probeUrl = probe,
                        singBoxPath = path,
                        sniffTimeoutMs = resolvedSniff,
                        fakeIpInet4Range = resolvedFakeIp,
                    )
                }
                if (saved) graph.controller.refreshBinaryStatus()
                saved
            }
            scope.launch {
                val saved = result.await()
                saving = false
                if (saved) toast.success(s.tr("网络设置已生效", "Network settings applied"))
                else toast.error(s.tr("未能保存网络设置", "Failed to save network settings"))
            }
        }
    }
}
