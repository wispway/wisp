# Wisp · 交接

**2026-12-25｜本地 main，v0.6.0 构建 9，审计候选，待用户真机验收。未打标签、未推送。**

## 下一次开发 / 验收

1. 先看 `git status`，保留原有未跟踪文件（`.workbuddy/`、`mitm_mcp_traffic.db`、`.miora` 文件等），按路径提交，不用 `git add -A`。只有用户明确确认后才打标签、不主动推送。
2. 当前 HEAD 为 v0.6.0 代码版本 `6b2bf94`（阶段 A `cfed4d2` → B `f104728` → C `c779c08` → 版本号 `f6d1a95` → 模拟器实测修复 `6b2bf94`）。基线 `3291452`（v0.5.0 构建 8）以来的需求为 [PRD §3.8](PRD.md) 与 [CONTRACT §13](CONTRACT.md)，均已标为「审计候选」。
3. 优先在实体 ARM64 手机上保留数据覆盖安装候选包验收：用户真实 VLESS + Reality 订阅下的默认代理切换与既有规则/DNS 兼容、多第三方应用的包名解析与混合分流、长列表滚动。保留现有签名，不卸载清数据。

## 当前候选

- 路径：`.local/candidates/Wisp-0.6.0-6b2bf94-arm64-v8a.apk`（`.local/` 不入库）。
- 大小：**38,238,028** 字节；SHA-256：**`e147ff11c72c5573f3162160ffe6ea2e5d3131c4ae1a2348c40ac7d9d73e75f8`**。
- 包信息：`com.wisp.app`，versionCode **9** / versionName **0.6.0**，minSdk 26 / targetSdk 35，仅 `arm64-v8a`，启动 Activity `.ui.MainActivity`。
- 签名：v2 签名证书 SHA-256 `2661cd01fa0b0e794c776f682b5d271d995a117a6edc7a0932d9f4bd078d5c26`，与 v0.5.0（构建 8）及本工程既有候选包完全一致。同签名覆盖安装（保留数据）在模拟器上以 v0.5.0 → v0.6.0 `adb install -r` 实测通过。
- 全量统一验证（JDK 21，最小环境包装器 `bash .local/g.sh --offline --no-daemon --max-workers=4 :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleRelease :app:assembleDebug -PwispEmulator`）：
  - 单测 `core` 65 + `app` 223 = **288 全过**，失败/错误/跳过均为 0（较基线 272 新增 16 个：`NodeQuickPickTest` 9 个（含实测后补的运行冻结器测试）、`ConnectionDisplayTest` 4 个、`StageCPresentationTest` 3 个）。
  - `lintDebug`：**0 错误 / 6 警告 / 1 信息**，与基线完全一致，无新增警告。
  - `assembleRelease`（arm64-v8a）与 `assembleDebug -PwispEmulator`（x86_64 模拟器包）均构建成功。

## 本轮实现要点（模块位置）

- **选择规则与路由（纯逻辑）**：`app/src/main/java/com/wisp/app/data/NodeQuickPick.kt`
  - 路由：`defaultSelectGroup`（配置 `default_proxy` 指向的 `SELECT` 组）直接成员 → `DEFAULT_GROUP`；其他 `SELECT` 组直接成员 → `OTHER_GROUP`；自动/URL_TEST 或仅嵌套组可达 → `DETAIL_ONLY`（进 `NodeDetailSheet` 选入组，不改组结构）。
  - `validateTarget` 在执行/确认前重读有效配置核对 `nodeParamHash`、成员关系与 `SELECT` 类型（支持子组/内置目标成员）；`manualSelectedNodeId` 只取 `g_default` 的非自动生效选择（内核 > 已保存手选 > 组内首个非自动成员），同名/同 ID 以 `profileId + nodeId + paramHash` 隔离。
  - `ProbeOrderFreezer`（内部类）：空闲时持续记录屏幕行序，运行首帧即锁定该顺序直到结束（避免开测清空延迟导致首帧塌缩成来源顺序）。
- **选择事务**：`RunController.pickGroupMember` 返回挂起结果 `NodePickResult`；跨源未连接在锁内校验后保存并切 `currentId`（不启动 VPN）；跨源已连接走原 `applyReload` 重载事务，`commit` 成功回调内才 `saveExplicitTarget` + `setCurrent`；同源已连接在内核确认且状态匹配后才落盘。失败返回带中文原因的 `Failed`，原配置与原选择不变。
- **弹层与选择器**：
  - `ConnectivityDetailSheet`：点名称选、点 `LatencySlot` 只重测（兄弟点击区互不嵌套）；`CrossProfilePickSheet` 单次确认（未连接/已连接文案区分规则/DNS/现有连接影响）；轻量内联菜单（`ProbeSortFilterBar`：来源顺序/按延迟、全部/只看可用/只看失败）；`订阅地址不可达` 仅在地址检查失败时独立显示（原因经脱敏，不含 token/完整 URL）；测试中行序冻结，可取消、可立即重测。
  - `DefaultProxyPicker`（独立文件）：跨源收藏区带 `来源 · 协议` 副标题与独立测速；搜索跨源并按当前源优先；单候选且无跨源收藏时直接内嵌 `NodeDetailSheet`，不显示搜索/排序/空分组。
  - `NodeDetailSheet`：后台 IO 加载非当前来源配置并等待加载完成再判「来源已删除/节点已不存在」，新增来源行与「选入策略组」面板。
- **按应用看出口**：`AppLabelResolver`（IO 解析并缓存应用标签）、`ConnectionDisplay.kt`（纯 JVM 来源文案/筛选匹配）、`ConnectionsLogsScreen.kt`（连接页去掉大图；已连接活动列表在前、`流量统计` 一行展开 `UsageTab`；断开只有统计与日志；主行目标、次行「应用 · 实际出口」；详情保留实际走向/出站链/来源应用并加「只看此应用」；一键清除）。
- **UI 与文案精修**：`Components.kt`（统一 `WispRowMinHeight = 56.dp`、`IconTool` 24.dp、`GroupTitle` 显式边距参数、`PowerToggle` 实色不用玻璃）、`LatencySlot.kt`（取消态显示 `已取消`，不与动作「取消」同字）、`ProxyScreen.kt`（`节点排序` 图标移出搜索框，单节点隐藏，分组标题反映排序状态）、`ProfilesScreen.kt`（一行一个主操作，失败原因单行替换并给「点刷新重试」下一步，敏感删除/导出确认保留）。改名：设置「代理范围」、规则「应用分流」。玻璃仍只用于 `SheetHost` 浮层与底栏 `BottomBar`；全工程无绿色主导色值。

## 本轮模拟器实测范围（已执行）

环境：AVD `WispAudit34`（API 34 x86_64），`-PwispEmulator` debug 包 `-r` 覆盖安装 0.5.0 保留数据。宿主本地夹具：4 个 sing-box Shadowsocks 入口（19101/19103 出口 A 经 SOCKS 10801、19102/19104 出口 B 经 SOCKS 10802）、1 个关闭端口 19199（不可达节点）、订阅服务 18080（含 `/admin/fail*` 与死地址源）、业务服务 18090 与 TCP 长连接保持服务 18091（`203.0.113.*` 在 SOCKS 端映射回本地）。**测完后夹具进程与模拟器已全部停止**（用户自身的 v2rayN sing-box 未动）。

- **选择隔离与同步**：两源同名节点（`同名节点`）与跨源同 nodeId（`同名同ID`）互不串选；明细点 `同名节点` 延迟后勾号与 `saved_selections` 均不变；点名称后勾号移到该节点且仅 `p_lab_sub_a` 的 `g_default` 落盘。跨源从 `订阅甲` 选 `配置 4` 的 `乙源专属`：一次确认后 `index.json` `currentId` 切换、目标 `g_default` 落盘、原配置已保存选择保留，返回来处明细并显示新「当前」标记，首页「默认代理」同步更新。死地址源 `订阅乙` 独立显示「订阅地址不可达 · 无法连接订阅服务器」，URL 中的 `token` 未出现在任何界面文本/描述里。
- **取消与敏感确认**：跨源确认弹层点 X 取消后 `currentId`、`saved_selections` 和首页默认代理均不变。管理配置中删除仍弹「确认删除『订阅乙』？此操作不可撤销。」，`取消` 后 `index.json` 四个配置完整。
- **排序/筛选/冻结/取消重测**：按延迟升序成功在前、失败排后；只看失败时健康源显示轻量空态、地址异常仍独立可见。按延迟排序下开测（`slow.flag` 拉长出口建连 4s）跨约 4s 连续 3 次采样行序与开测前屏幕顺序完全一致（修复了初版 `LaunchedEffect(capturedAtMs)` 和首帧结果清空导致的行跳动），期间「取消」一直可用。点击顶栏取消后 `running` 停止，未测完项显示 `已取消`；随即快速重测全部恢复 657–948ms 正常延迟。
- **默认代理选择器**：`本地配置丙`（1 候选、无跨源收藏）点「默认代理」直达 `节点详情`（无搜索/排序/空分组），详情展示来源、组选择（默认组标注）与收藏/置顶。收藏该节点后切到 `配置 4`，选择器出现「其他来源收藏」及 `本地配置丙 · Shadowsocks` 来源副标题；搜 ASCII `b` 命中跨源 `本地单节点B` 并标来源（1 个匹配节点）。
- **双本地出口与连接态切换**（VPN 已连接、规则模式；私网 `10.0.2.2` 命中工程内建 `10.0.0.0/8` 直连规则，故业务探针改用非私网测试段 `203.0.113.10:18090`）：
  - 默认代理为 `乙源专属`（19104→出口 B）时请求先打 1 次 `exitB`；同源选 `同名同ID`（19101→出口 A）后新请求 `exitA` +1、`exitB` 计数不变，选择器自动关闭且勾选在落盘后才更新。
  - 已连接状态从 `配置 4` 跨源选 `本地配置丙` 的 `本地单节点B`（19102→出口 B）：确认弹层提示「切换后按新来源的规则与 DNS 转发，现有连接可能中断。」，按钮 `切换并选择` 成功后 `currentId` 切到 `本地配置丙`、`g_default` 保存 `local-b`，新请求 `exitB` 从 1 增至 2、`exitA` 保持 1，VPN 保持 `已连接`。
  - 直连模式（`直连`）下进详情选默认代理后，设置存储 `mode` 仍为 `direct`，未自动切回规则、未拉起 VPN。
- **连接页（阶段 B）**：已连接优先显示活动连接，无首页大图，`流量统计` 收成一行（`今日 74.1 KB`）点击展开原 `今日/本周/本月/清空统计`；主行 `目标:端口`、次行 `Shell · 本地单节点B`；详情展示实际走向、出站链（`本地单节点B → 默认代理`）、来源应用（`Shell / com.android.shell`）及「未知（事件未上报）」命中规则（核心连接事件未上报规则字段，如实标注未猜测）。「只看此应用」显示筛选横幅与「不同请求出口可不同」说明，点 `取消` 或顶部 `清除` 一键恢复；搜索 `10.0.2.2` 显示 `活动连接 · 1/2` 且只留匹配目标；`按出口类型筛选` 展开 `全部/代理/直连/拒绝` 分段。断开后只保留 `流量统计` 与右上 `日志`，无任何搜索/筛选控件。
- **命名、导航与材质/健壮性**：设置 `代理范围`（弹层标题同名）与规则 `应用分流` 已替换旧名；`代理` 页三节点时显示搜索框外 `节点排序` 图标（展开 `默认顺序/按名称/按延迟`），单节点时自动隐藏；配置页主行切换 + 右侧管理图标 + `关于` 显示 `0.6.0`。深色截图与 1.3 倍大字截图人工核对：蓝/冷灰/炭黑、失败暖色、无绿色，行对齐与数字基线统一、图标笔画一致、玻璃仅在浮层边缘与导航、大字无横向越界。关动画后连续快速返回无崩溃（退出回桌面属正常栈耗尽），`CrashReport-Wisp.log` 全程 0 字节未变。测试后 `font_scale`、`animator/window/transition` 缩放与夜间模式均已恢复原始值。

## 未测 / 边界说明

- **未在实体 ARM64 手机、ColorOS、用户真实 VLESS + Reality 订阅、运营商网络下测试**；未测试实体手机上多第三方 App（微信/浏览器等）的真实包名标签与按应用分流效果。模拟器为 x86_64，ARM64 release 包仅做 ABI、版本、签名证书与哈希核验，未用翻译器在 x86 模拟器上运行 ARM64 内核（模拟器实测均用同源码 `-PwispEmulator` 包）。
- 「确认期间来源被删除 / 参数或成员被改」时的重读拒绝、「已连接跨源切换内核重载失败保留原配置与原选择」未在模拟器注入并发删改或内核崩溃强造，由 `NodeQuickPickTest`（参数变更、成员移除、自动组、来源缺失、同名同 ID）与事务代码路径覆盖；模拟器实测了成功与主动取消路径。
- `OTHER_GROUP` / `DETAIL_ONLY` 非默认组路由与嵌套/自动组勾号排除由单测覆盖；实机节点均属于默认组直接成员，实机点了详情内默认组选择行。
- 私网 IP（如 `10.0.2.2`）命中工程内建私网直连规则属既有策略（非本轮引入），实机中该连接核心上报的出口/链路如实显示为实际选路结果；核心连接事件本身未携带命中规则字段，详情显示 `未知（事件未上报）`。
- 长列表（数百/上千节点）滚动帧率、1 小时长连 PSS 未专项压测（列表为 `LazyColumn` 懒加载，单测覆盖 205 节点分批逻辑）；浅色模式未单独截图人工比对（沿用统一语义色 token，无新增硬编码色值）。

## 证据与本地环境备注

- 本地联测脚本与证据在 `.local/v060-verify/`（`lab.py`、`u.py`、`state.py`、`t_freeze.py`、`t_stageB.py`、`biz.py`、`dark_detail.png`、`bigfont_picker.png` 等，均不入库）。模拟器与本地夹具已停止，后续如需复测可重新运行 `lab.py` 并启动该 AVD。
- 构建与测试命令务必通过 `.local/g.sh` 运行（该机器环境变量过大，直接起 Gradle 会失败）；模拟器包加 `-PwispEmulator`，正式候选包不要加。
- 交接历史：构建 7/8 记录见 `git show 3291452:docs/HANDOFF.md`。
