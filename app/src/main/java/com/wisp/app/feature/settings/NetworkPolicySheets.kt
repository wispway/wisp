package com.wisp.app.feature.settings

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.wisp.app.data.AppSettings
import com.wisp.app.service.RunState
import com.wisp.app.service.network.AndroidNetworkEnvironment
import com.wisp.app.service.network.NetworkSnapshot
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.PrimaryButton
import com.wisp.app.ui.RowDivider
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetHint
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.WispType
import androidx.compose.material3.Text
import com.wisp.core.policy.Scheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
private fun rememberLiveNetwork(env: AndroidNetworkEnvironment): NetworkSnapshot? {
    var snapshot by remember { mutableStateOf(env.current()) }
    LaunchedEffect(Unit) {
        while (true) {
            snapshot = env.current()
            delay(1_500L)
        }
    }
    return snapshot
}

@Composable
fun WifiSchemeSheet(
    graph: com.wisp.app.AppGraph,
    settings: AppSettings,
    controller: SheetController,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val c = LocalWispColors.current
    val env = remember(context) { AndroidNetworkEnvironment(context.applicationContext) }
    val current = rememberLiveNetwork(env)
    var permTick by remember { mutableIntStateOf(0) }
    val hasLocation = remember(permTick, context) { env.hasFineLocationPermission() }
    var editingSsid by remember { mutableStateOf<String?>(null) }
    var manualSsid by remember { mutableStateOf("") }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permTick++
        graph.controller.recoveryCoordinator?.notifyNetworkOrPermissionChanged()
    }

    SheetHeader(
        title = if (editingSsid == null) "Wi-Fi 分流方案" else "指定方案",
        subtitle = if (editingSsid == null) "按网络自动分流 · 仅对规则模式生效" else editingSsid,
        controller = controller,
    )

    val target = editingSsid
    if (target != null) {
        SheetPanel {
            val options = listOf<String?>(null, Scheme.SMART, Scheme.ORIGINAL, Scheme.PROXY_ONLY)
            options.forEachIndexed { index, opt ->
                if (index > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
                SheetRow(
                    title = opt?.let { Scheme.label(it) } ?: "移除该 Wi-Fi 规则",
                    subtitle = when (opt) {
                        null -> "此 Wi-Fi 下沿用你选择的默认方案"
                        Scheme.SMART -> "国内与局域网直连，其余走默认代理"
                        Scheme.ORIGINAL -> "使用订阅自带规则与兜底"
                        else -> "仅显式指定流量走代理，其余直连"
                    },
                    checked = if (opt == null) settings.wifiSchemeMap[target] == null else settings.wifiSchemeMap[target] == opt,
                    onClick = {
                        scope.launch {
                            graph.settingsStore.setWifiScheme(target, opt)
                            graph.controller.recoveryCoordinator?.notifySettingsChanged()
                            editingSsid = null
                        }
                    },
                )
            }
        }
        SheetHint("选择后立即对当前匹配网络生效（已连接时内部重载一次），不会改动配置里保存的默认分流方案。")
        SheetRow(title = "返回列表", onClick = { editingSsid = null })
        return
    }

    if (!hasLocation) {
        SheetPanel {
            Column(Modifier.padding(20.dp)) {
                Text("Wi-Fi 名称需要位置权限才能读取", style = WispType.bodyStrong, color = c.ink)
                Spacer(Modifier.height(6.dp))
                Text(
                    "拒绝或名称不可读时不会报错，会自动沿用你选择的方案。仅授权读取名称，不获取或上传位置。",
                    style = WispType.label, color = c.mid,
                )
                Spacer(Modifier.height(12.dp))
                PrimaryButton(
                    text = "授权读取 Wi-Fi 名称",
                    onClick = { launcher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) },
                )
            }
        }
        Spacer(Modifier.height(12.dp))
    }

    SheetPanel {
        SheetRow(
            title = "当前 Wi-Fi",
            value = when {
                current == null || current.transport.name != "WIFI" -> "当前不在 Wi-Fi"
                current.ssid != null -> current.ssid!!
                else -> "名称不可读"
            },
            subtitle = if (current != null && current.transport.name == "WIFI" && current.ssid != null) {
                "点下方「添加当前 Wi-Fi」快速指定方案"
            } else null,
        )
        if (current != null && current.transport.name == "WIFI" && current.ssid != null) {
            RowDivider(Modifier.padding(horizontal = 20.dp))
            SheetRow(
                title = "添加当前 Wi-Fi（${current.ssid}）",
                value = if (settings.wifiSchemeMap.containsKey(current.ssid)) "修改" else "指定方案",
                onClick = { editingSsid = current.ssid },
            )
        }
    }

    GroupTitle("已指定的 Wi-Fi", Modifier.padding(top = 14.dp, bottom = 8.dp))
    if (settings.wifiSchemeMap.isEmpty()) {
        SheetHint("还没有指定任何 Wi-Fi。可添加当前 Wi-Fi，或在下方手动输入 SSID。")
    } else {
        SheetPanel {
            val entries = settings.wifiSchemeMap.entries.sortedBy { it.key }
            entries.forEachIndexed { index, (ssid, scheme) ->
                if (index > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
                SheetRow(
                    title = ssid,
                    value = Scheme.label(scheme),
                    subtitle = if (current?.ssid == ssid) "当前所在网络" else null,
                    onClick = { editingSsid = ssid },
                )
            }
        }
    }

    Spacer(Modifier.height(12.dp))
    OutlinedTextField(
        value = manualSsid,
        onValueChange = { manualSsid = it },
        modifier = Modifier.fillMaxWidth(),
        label = { Text("手动输入 Wi-Fi 名称（SSID）") },
        singleLine = true,
    )
    Spacer(Modifier.height(10.dp))
    PrimaryButton(
        text = "为此 Wi-Fi 指定方案",
        enabled = manualSsid.trim().isNotEmpty(),
        onClick = {
            val clean = manualSsid.trim()
            manualSsid = ""
            editingSsid = clean
        },
    )
    SheetHint("匹配不到或 Wi-Fi 名称不可读时，沿用你在首页选择的方案；离开指定 Wi-Fi 后自动恢复。手动在首页切换方案会优先于自动规则，直到下一次网络变化。")
}

@Composable
fun CellularSchemeSheet(
    graph: com.wisp.app.AppGraph,
    settings: AppSettings,
    controller: SheetController,
) {
    val scope = rememberCoroutineScope()
    SheetHeader(title = "蜂窝网络方案", subtitle = "移动到数据网络时生效", controller = controller)
    SheetPanel {
        val options = listOf<Pair<String?, String>>(
            null to "不切换，沿用你的选择",
            Scheme.ORIGINAL to "订阅自带规则与兜底",
            Scheme.SMART to "国内与局域网直连，其余代理",
            Scheme.PROXY_ONLY to "仅显式指定流量走代理",
        )
        options.forEachIndexed { index, pair ->
            if (index > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
            SheetRow(
                title = pair.first?.let { Scheme.label(it) } ?: "沿用默认方案",
                subtitle = pair.second,
                checked = settings.cellularScheme == pair.first,
                onClick = {
                    scope.launch {
                        graph.settingsStore.setCellularScheme(pair.first)
                        graph.controller.recoveryCoordinator?.notifySettingsChanged()
                        controller.close()
                    }
                },
            )
        }
    }
    SheetHint("切换方案为本次运行的临时覆盖，不改持久保存的默认方案；仅规则模式生效，切回 Wi-Fi 或未匹配网络自动恢复。")
}

@Composable
fun RecoveryStatusSheet(
    graph: com.wisp.app.AppGraph,
    settings: AppSettings,
    state: RunState,
    controller: SheetController,
) {
    val context = LocalContext.current
    val env = remember(context) { AndroidNetworkEnvironment(context.applicationContext) }
    val current = rememberLiveNetwork(env)
    val r = state.recovery
    SheetHeader(title = "切网恢复", subtitle = "底层网络与代理可达分开确认", controller = controller)
    SheetPanel {
        SheetRow(title = "当前底层网络", value = current?.label ?: "无可用网络")
        RowDivider(Modifier.padding(horizontal = 20.dp))
        SheetRow(title = "当前状态", value = r.statusText ?: when (r.phase) {
            com.wisp.app.service.network.RecoveryPhase.RECOVERED -> "已恢复"
            else -> "正常监控"
        })
        RowDivider(Modifier.padding(horizontal = 20.dp))
        SheetRow(
            title = "上次恢复耗时",
            value = r.lastRecoveryMs?.let { ms ->
                val text = if (ms >= 1000) "%.2f 秒".format(ms / 1000.0) else "$ms ms"
                "$text（重试 ${r.lastRetries} 次）"
            } ?: "尚无恢复记录",
        )
    }
    if (r.appliedOverrideScheme != null) {
        SheetHint("当前网络自动分流正在生效：${Scheme.label(r.appliedOverrideScheme)}（临时覆盖，未改动保存的方案）。")
    }
    Spacer(Modifier.height(12.dp))
    PrimaryButton(
        text = if (state.phase.name == "CONNECTED") "立即检查代理并恢复" else "未连接（连接后自动检查）",
        enabled = state.phase.name == "CONNECTED",
        onClick = { graph.controller.recoverNow() },
    )
    SheetHint("Wi-Fi 与移动网络互切、断网再恢复时：合并重复回调 → 确认链路可用 → 多目标确认当前代理 → 仅在代理不可达时做一次内部软重载并退避重试。手动断开、撤权或切直连会立即取消恢复，绝不自动重新连接。")
}
