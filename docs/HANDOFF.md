# Wisp · v0.3.0 修复交接 → v0.4.0

**2026-12-24｜从本地标签 `v0.3.0` 继续开发 v0.4.0。** 标签是本轮审计修复基线，不代表已发布或修复后真机全项通过。代码 `08c19bd`，未推送。上一轮测试与已知限制见 `git show 0d74d7c:docs/HANDOFF.md`。

## v0.4.0 阶段进展（最新状态见本节）

- [x] **品牌、图标与液态玻璃基座（阶段 0）**：原创标志主源 `docs/brand/wisp-logo.svg`（及单色源 `wisp-logo-monochrome.svg`），蓝渐变圆角方底 + 流光「W」+ 右上光点；全套自适应（含圆形）与 `<monochrome>` 图标、Android 12+ 原生启动页主题图标、通知白剪影图标、QS 磁贴图标。`WispIcons` 统一 24 viewport / 1.85dp 圆角笔画与配对实心图标（五底栏成对、返回/右箭头 `autoMirror`）。自研液态玻璃 `ui/glass/LiquidGlass.kt`（不引入外部模糊库）：`GlassSourceNode` 把真实背景子树录制进 `GraphicsLayer` 并通知玻璃节点 draw 失效（不触发重组）；`LiquidGlassNode` 按相交区域截取、AGSL SDF 圆角透镜边缘折射 + `RenderEffect` 模糊（API 33+ `REFRACT`，无色散绿色色边）、API 31–32 纯模糊（`BLUR`）、API 26–30 / 非硬件 canvas / 低内存设备实色降级（`SOLID`），叠加遮字 tint 与顶部高光描边，外圈 `.clip` 保证圆角不漏模糊。玻璃仅用于底栏、电源开关胶囊和浮层外壳（浮层内部正文仍 `c.paper` 实底）；底栏选中胶囊与分段选择器用 `graphicsLayer` 平移（不改测量尺寸、无负间距），按压反馈为 0.976 缩放 + 透明度过渡。
- 基座验证（模拟器 `WispAudit34`，Android 14 / API 34 x86_64，`-PwispEmulator` debug 包）：`:core:test :app:testDebugUnitTest` 通过（含新增 `LiquidGlassTest` 分级与折射边界、`AppLogicTest` 日志前缀去重）。实装确认：浅色/深色首页与玻璃开关胶囊、玻璃底栏悬浮在滚动日志上（下层文字模糊且不可辨认，局部边缘折射可见，截图 `D` 阶段统一归档）、浮层玻璃外壳 + 实底正文、启动/冷连接成功、状态栏 VPN 钥匙旁 W 剪影图标可见、桌面圆遮罩自适应图标（蓝底 W + 光点）在 safe zone 内（光点最远半径约 30.2dp < 33dp）。`Panel` 边框恢复 `c.edge` 原低 alpha（修正此前误写 `copy(alpha=0.55f)` 导致的深框）；日志消息去掉重复的 `DEBUG/INFO` 前缀避免「DEBUG DEBUG[…]」。版本升至 `0.4.0 (5)`，HTTP/NodeProbe UA 动态取 `BuildConfig.VERSION_NAME`。
- [x] **阶段 A 切网恢复与按网络自动策略（已完成并本地提交）**：
  - 代码按职责拆分在 `app/src/main/java/com/wisp/app/service/network/`（`NetworkModels.kt` 状态/快照模型，`NetworkPolicyRules.kt` 300ms 防抖、退避序列 `[0.5,1.2,2.5,5,5…]s`、纯函数 `resolveTargetScheme` 与 `cleanSsid`，`NetworkEnvironment.kt` 跳过 `TRANSPORT_VPN` 选底层网络并在有精确位置权限时读 SSID，`NetworkRecoveryCoordinator.kt` 代际 `generation` 取消旧周期 + `cycleJob` 串行执行 + 60ms 步进退避可被新事件唤醒）。
  - 恢复逻辑：底层链路只看 `NET_CAPABILITY_INTERNET`（兼容模拟器 `PARTIAL_CONNECTIVITY` 无 `VALIDATED`），代理可达用 `NodeProbe.testNode(activeNodeId, SPEED_TARGETS, 1400ms)` 走内核回环探针；断网置 `WAITING_NETWORK` 并清 `lastHealthyKey` 绝不重载；恢复后方案覆盖先于代理确认；代理不可达重试最多 8 轮、内部软重载（`RunController.performSoftReload` → `applyReload` 空 commit 不持久化、不重置 `startedAtMs`）最多 3 次（第 2/5 次失败后），耗尽置 `FAILED` 可点内联行/`recoverNow()` 手动重试。手动断开、撤权、切直连、服务丢失、不可恢复均调 `onSessionCancelled()`，并有 `_state.map { phase to epoch }.distinctUntilChanged()` 监听兜底，绝不自动拉起。
  - 按网络自动分流（设置 → 网络）：默认关；Wi-Fi SSID 匹配规则用对应方案、SSID 不可读/未匹配沿用持久方案（**不回落到蜂窝方案**）；蜂窝用 `cellularScheme` 否则持久方案；手动选方案置 `manualSchemeHold=true` 直到下次网络身份变化；全部覆盖只改运行时编译 `scheme`，持久 `summary.scheme` 不变，首页显示 ` · 自动` 后缀。
  - 修复 E2E 中发现的边界问题：外部切换运行模式（`规则→全局→规则`）会用持久方案重载内核，此前 coordinator 未收到通知导致 `appliedPolicy.scheme` 与 ` · 自动` 角标不同步；现 `handleSetMode` 重载成功后调 `recoveryCoordinator?.notifySettingsChanged()` 重新收敛（非规则模式清角标，规则模式补应用覆盖），并补单测。
  - 测试：`NetworkRecoveryTest` 9 项 JVM 单测（含受控时钟与挂起探针代际隔离）全过；`--offline :core:test :app:testDebugUnitTest` 全过。模拟器 `emulator-5554` 实网实测（3 个独立 sing-box SS 节点，出站分别绑 `127.0.0.11 / .12 / .13` 以便与 NAT 直连源 `127.0.0.1` 明确区分，`node_ctl.py` 单节点可控启停）：
    - Wi-Fi `AndroidWifi` → `智能分流 · 自动`，自动覆盖耗时 1.02s（0 重试）；Wi-Fi→蜂窝 `仅指定代理 · 自动` 覆盖延迟 2.33s（恢复 709ms / 重试 0），蜂窝→Wi-Fi 覆盖延迟 7.30s（含模拟器 Wi-Fi 重新关联；内核恢复 906ms / 重试 0）；全过程运行时长连续累加不重置（TUN 未重建）。
    - 节点 B 进程停机 + 手动 `recoverNow`：首页内联行依次显示第 1~4 次重试与退避，第 9s 重启节点 B 后自动恢复（共 16.94s、重试 4 次），恢复后业务 HTTP 200 且 `src_ips=127.0.0.12`（节点 B），无 DIRECT 回落。持续停机 38.1s 耗尽重试进入 `FAILED`（设置摘要 `需重试`、内联 `代理恢复未完成，点击重试`），重启节点 B 后点内联行 2.25s 恢复。
    - 节点 B 停机 15s 不触发探测（设计如此：链路未变且已确认健康时不轮询；持续节点健康/故障转移属阶段 B 职责），该窗口内持续业务客户端 44 笔中 5 笔超时失败、39 笔 OK 且 `src_ips=127.0.0.12`，节点恢复后无需干预自动续通。
    - 完全断网（飞行模式）→ 链路恢复：断网时设置摘要 `等待网络`、弹层 `无可用网络` / `等待可用网络…`，恢复后 `678 ms（重试 0 次）`，运行时长连续。
    - 恢复进行中手动断开：`正在确认代理连接…` 时断开立即 `未连接`，重启节点 B、来回切 Wi-Fi 并等 12s 仍保持 `未连接`。
    - 拒权：撤销 `ACCESS_FINE_LOCATION` 后重连 VPN，Wi-Fi 回落持久 `原配置`（无 ` · 自动`），弹层显示 `名称不可读`、权限引导卡片和原有规则保留；点「授权读取 Wi-Fi 名称」弹系统权限窗（本机为 Android 14 精确度升级窗），选 `Keep approximate location` 后 `ACCESS_FINE_LOCATION granted=false` 仍不报错并沿用持久方案；`pm grant` 恢复精确权限后 `recoverNow` 恢复 `智能分流 · 自动`。
  - 未测/限制：非官方 ARM64 ColorOS 真机与 API 26 实机未测（API 26 `SOLID` 玻璃降级由单测覆盖）。模拟器在硬杀进程并以 `-no-snapshot` 冷启动后，`libgoldfish-rild` 报 `RADIO_NOT_AVAILABLE`、蜂窝持续 `OUT_OF_SERVICE`（控制台 `gsm data off/home`、rild 重启均无效），故拒精确位置权限时「蜂窝方案独立生效」仅由 JVM 单测覆盖，真蜂窝切换证据取自本次模拟器冷启动前 A1 实测（数据与截图存于 `.local/v04-shots/a1-sheet-*.png` 与 `.local/v04-lab/a1_results.json`，不入库）。
- [x] **阶段 B 故障转移、自动优选与跨订阅查找（已完成并本地提交）**：
  - 职责拆分：策略持久化 `data/GroupStrategyStore.kt`（DataStore `group_strategies`，键 `profileId|groupId`，`manual` 时移除条目；优先级按节点 ID 列表保存，`sanitizedPriority` 保留已有 ID 顺序并把新增成员追加尾部、跳过已删节点，重命名/同名重排不串位）；纯状态机 `service/selection/GroupHealthPolicy.kt`（连续失败 2 轮判 `down`、连续成功 2 轮才清 `down`；EWMA `0.5*prev + 0.5*d`；fallback 取第一个非 down 成员；auto 仅在领先超过容差 `80ms` 且距上次自动切换 ≥10s 冷却、或当前节点 down 时切换；全 down 保持当前选择绝不改 DIRECT）；协调器 `service/selection/GroupSelectionCoordinator.kt`（常规轮 12s、全 down 轮 30s、单次探针超时 3s、`Semaphore(2)` 强制并发 ≤2、单轮 `Semaphore` 不抢占手动测速 4 个探针槽；仅探测 `SELECT`、直连节点成员 ≥2、非 `manual` 的组；`epoch + profileId` 会话代际校验丢弃取消后的迟到结果；`Round` 协程互斥不重叠）。
  - 运行时应用与持久隔离：`RunController.applyRuntimeSelection` 在 `gate.withLock` 内 `bridge.selectOutbound` 并等待 `_state.groups` 确认后**只更新内存 `session.selections`**，绝不写 `settingsStore.saveSelection`；手动点选成员在成功后写 `GroupStrategy.manual()` 并回到手动策略。`DefaultProxyResolver.view` 优先采用内核 `selected`（须在成员列表内）再回落持久手选，保证首页/代理页「默认代理」标签实时反映运行时自动切换。策略跨内部软重载保留（`compileRuntime` 沿用 `session.selections`），重连应用时恢复持久手选；删除配置时 `clearForProfile` 清理该配置全部策略。
  - UI（`feature/proxy/GroupStrategySheets.kt`、`ProxyScreen.kt`）：策略组子页对符合条件的 SELECT 组提供「分组策略」行与弹层（手动选择 / 优先级故障转移含上下移优先级列表 / 延迟自动优选注明 80ms 容差）；组内展示 `主选组 · <策略> · 默认代理`、成员健康 EWMA 延迟与 `暂不可达 · 优先级 N`，全 down 时显示内联警告「所有成员暂时均不可达，保持当前选择并稍后重试（不会切到直连）」。单节点成员组不显示「分组策略」行也不探测。
  - 跨订阅查找（`data/CrossProfileSearch.kt`、`feature/proxy/CrossProfileSearchContent.kt`、`CrossProfileSwitchSheet`）：代理页「节点」子标签支持「当前配置 / 全部配置」切换（多配置时即使当前为单节点也显示搜索入口）；跨订阅结果保留来源 `profileId` 与 `配置名` 标签，优先排当前配置；`targetGroupId` 优先选包含该节点的 `defaultProxy` SELECT 组（否则第一个包含它的 SELECT 组），点击其他配置节点弹出「跨订阅切换确认」说明来源/目标配置、目标节点、入组组名与影响，确认后 `selectProfileWithTarget` → `handleSelectProfile(id, targetG, targetNode)` 一次 `compileRuntime` + `applyReload` 原子提交切配置+保存目标组手选，失败沿用原恢复事务回滚；已在目标配置则直接走 `handleSelectGroupMember`。
  - 修复单测发现的真实缺陷：`GroupHealthPolicy` 首次 AUTO 优选因 `lastAutoSwitchAtMs = Long.MIN_VALUE` 做 `nowMs - last` 发生 Long 溢出变负、误判仍在冷却期导致首次永不切换；已改为可空 `Long?`（首次必可切），补单测覆盖。
  - 测试：`GroupSelectionTest` 11 项 JVM 单测（手动/单节点零探测、单轮失败不判死、2 轮恢复回切、按 ID 存优先级抗重命名与删除、全 down 不切 DIRECT、AUTO 容差/冷却/当前 down 立即切、协调器并发峰值实测 =2、会话取消后挂起探针返回不切换、fallback 协调器端到端、跨订阅身份/目标组/删配置隔离、DefaultProxy 优先内核 selected）全过；`--offline :core:test :app:testDebugUnitTest` 全过。同版 `sing-box version` = 1.14.10 CLI `check -c` 对 rule / global / allow / real 四类代表性编译配置（修正副本中旧规则集绝对路径后）全部 `rc=0`；设备端 `applyReload` 亦经 `bridge.checkConfig` 通过。
  - 模拟器 `emulator-5554` 实机实测（`主选组` 优先级 `[节点A(127.0.0.11), 节点B(127.0.0.12)]`，业务客户端 `wisp.lab.clienta` 严格 HTTP 200 计 OK）：
    - 开启 fallback 自动选 A：基线业务 `4 OK / 0 ERR`，`src_ips={'127.0.0.11': 4}`；停节点 A 后 **23.73s** 默认代理自动切为 `节点B`，切后业务 `4/4 OK`、`src_ips={'127.0.0.12': 4}`；重启节点 A 后保持 B 观察稳定，**15.36s** 切回 `节点A`（满足连续 2 轮成功回切），业务 `4/4 OK`、`src_ips={'127.0.0.11': 4}`。全程 root 读取 `wisp_settings.preferences_pb` 确认 `saved_selections` 仍为持久手选 `n_b558adbaa5d33091`（节点 B）未被自动切换改写，`group_strategies.preferences_pb` 独立记录 fallback 与 ID 顺序。
    - 全 Down（A、B 同时停机）：业务 `0 OK / 3 ERR`、`src_ips={}`（无任何直连回落）；策略组页显示全 Down 警告与两个成员 `暂不可达 · 优先级 1/2`、`实际走向 节点A`（保持当前选择）；重启 A、B 后警告 **5.87s** 消除，业务恢复 `4/4 OK` 走节点 A。
    - 手动覆盖与 AUTO：手动点选成员 `节点B` 后组标题立即变为 `主选组 · 手动选择`（持久手选保存并切回 manual）；随后开启「延迟自动优选」并点「关闭」，组标题为 `主选组 · 延迟自动优选 · 默认代理`，本地环回双节点 EWMA 约 `672 / 686 ms` 差值 <80ms 容差，未发生来回抖动切换。带 >80ms 人为延迟差的优选决策与 10s 冷却由单测覆盖。
    - 跨订阅与单节点：搜索 `C` 得 `跨订阅结果 · 4 个（来自 3 份配置）`（含 `远端C-订阅二 / 配置 2 / 可入组：节点选择`）；点击后弹层显示「当前配置：配置 1 → 切换为：配置 2，目标节点：远端C-订阅二，选入策略组：节点选择」，确认 `切换配置并选入该节点` 后 VPN 保持开启、新配置生效，业务 `4/4 OK`、`src_ips={'127.0.0.13': 4}`（节点 C）。配置 2 的单节点组 `节点选择` 与 `二组` 均无「分组策略」行、标题为「手动选择」，且代理页仍有跨订阅搜索入口。再从跨订阅搜索切回配置 1 节点 A：首页 `已连接 / 默认代理 节点A / 配置 1`，业务 `4/4 OK` 走 `127.0.0.11`。
  - 未测/限制：模拟器蜂窝射频在本轮冷启动后仍 `RADIO_NOT_AVAILABLE`（见阶段 A 限制说明），阶段 B 不依赖蜂窝切换；>80ms 真实外网延迟差下的 AUTO 抖动抑制由单测覆盖（本地三节点同机环回延迟差过小）。浮层在按系统返回键时的关闭行为留待阶段 D 统一核对（弹层内「关闭」按钮已实测正常）。
- [ ] **阶段 C 真实连接详情与临时例外**
- [ ] **阶段 D 统一打磨与终验**（五页/弹层深浅色、小屏大字、API 26 降级说明、动画 1× 与 0 反向连点、帧耗时对比、录屏、arm64 release 覆盖包）

## 下一会话从这里开始

1. 先读 [PRD §3.6](PRD.md)、[CONTRACT §11](CONTRACT.md) 和 [ARCH §1](ARCH.md)。其余按需读，已有功能见 PRD §3.5、CONTRACT §10。保留用户已有改动，不提交测试数据、订阅或密钥。
2. 先定原创标志、图标与五页共用的排版、材质和动效，再按 A 切网恢复及网络策略 → B 节点故障转移、优选和跨订阅查找 → C 真实连接详情及临时例外 → D 实装统一打磨推进。别把功能塞进单个文件或把 UI 留到最后。没有新增底栏页。
3. 每阶段自行跑对应测试并本地提交，更新此处的完成项、验证、未测项和下一步。单节点用户不提供额外节点、订阅或 ADB；用本地多节点、模拟器和服务端记录验证。完成全版后给出可覆盖安装的 arm64 APK（构建号 > 4）、测试结果、实装截图和录屏，交回审计，不推送、不打 v0.4.0 标签。

## v0.3.0 修复包

- `.local/candidates/Wisp-0.3.0-08c19bd-arm64-v8a.apk`（本机文件，不入库，37,960,216 字节）。SHA-256 `88719296d57020f91589e783d14b9bd0b6be4ec6abc7977ab6be12c60c9109fd`。
- `com.wisp.app`，`0.3.0`（4），min 26 / target 35，仅 `arm64-v8a`。APK v2 验签通过，测试证书 SHA-256 `2661cd01fa0b0e794c776f682b5d271d995a117a6edc7a0932d9f4bd078d5c26`，与上个构建 `03defd7` 一致。直接覆盖，勿卸载。

## 本轮问题与验证

- **开关闪退**：旧包开 1× 动画后复现 `WispToggle` 负间距异常。改为有界进度移动滑块，保留实际开关语义。Android 14 / API 34 x86_64 模拟器覆盖安装调试版，最终包在 1×、0.5×、2×、关闭、1× 下共 70 次切换和快速反向点击，进程未退出；另查首页、广告、个人规则、收藏置顶、订阅自动更新与提醒。再测用 `-PwispEmulator :app:assembleDebug`，在测试模拟器断开 VPN、打开设置页后执行 `python scripts/check-toggle.py emulator-5554`（替换为实际模拟器序列号）。不能只关动画测。
- **切换分流**：旧版仅保存，界面名称先变，实际需二次重载。规则模式下现选即应用，先成功再保存，失败走原恢复事务。个人规则等批量编辑仍需重载，入口移到首页活动区下方。修正「仅指定代理」说明和多处偏好相互覆盖问题。实测连续切换三种方案不需第二次操作。
- **实际出站**：智能分流补本地网络直连和国内版 UU 远程精确包名默认直连；上层规则仍优先。两款自建测试应用访问同一 Fake-IP 目标，使用 UU 包名的测试端 TCP / UDP 均直连，对照端均到本地 VLESS + Reality A。另测指定 VMess B、恢复跟随、全局、国内测试域名与局域网，按目标端和代理端记录核对。Android 10 以下不声称支持按连接识别应用。缺部分国内数据也提示，仍使用可用部分。
- **自动化**：JDK 21，`.\gradlew.bat --offline :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleRelease --rerun-tasks --console=plain`，89 项任务执行成功。core 56 + app 136 = 192 项全过，无跳过；lint 0 错误、25 条警告。核对了安装包内三份规则数据。证据在 `.local/audit-0d74d7c.work/`（`crash-before.log`、`stress-final.log`、`smoke.log`、`verified-routes.log`、`override.log`、`verify.log` 等）。已卸载两个模拟器测试端并关闭本轮服务和模拟器，动画保留 1×。
- **限制**：上述测试端不是官方 UU 远程；未在用户 ARM64 / ColorOS 手机上复验官方客户端的地区结果。智能分流根据可识别的包名、域名和真实 IP 判断，不以 Fake-IP 猜地区，未知目标仍代理。其他应用也可能使用未收录的服务域名或境外中继。覆盖安装后用「规则 → 智能分流」，重新打开 UU 建立新连接即可，不要求用户提供更多测试资源。
