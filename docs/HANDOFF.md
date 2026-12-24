# Wisp · 交接

**2026-12-24｜本地 main，v0.5.0（构建 7）A/B/C 全部完成并本地提交；未打标签、未推送。**

## 下次开发直接从这里开始

1. 先看 `git status`，保留无关未跟踪文件（`.workbuddy/`、`mitm_mcp_traffic.db`、`从 v0.3.0 实现 v0.4.0 全部阶段.miora`），禁止 `git add -A`。v0.4.0 交接按需 `git show 832439e:docs/HANDOFF.md`。
2. 本轮契约来源：[PRD §3.7](PRD.md)、[CONTRACT §12](CONTRACT.md)，分层边界 [ARCH §1](ARCH.md)。阶段提交：`6c47336`（A 独立探测内核与调度）→ `07037e0`（A 首页入口、同源延迟与明细）→ `cc71bc0`（B 入口收敛与精简反馈）→ `717b3a2`（C 活动区、弹层动效、按压与玻璃降级）。
3. 不卸载旧版覆盖安装（`adb install -r`）；未经确认不打标签、不推送。

## 当前可覆盖安装的候选

- 代码 `717b3a2`，`.local/candidates/Wisp-0.5.0-717b3a2-arm64-v8a.apk`，38,196,328 字节，SHA-256 `b4ef71c2309d2fc94e424c232e0a91a2e0d54e559a4f59a882ad06ba3ce9c12c`（`.local/` 不入库）。
- `com.wisp.app`，versionCode 7 / `0.5.0`，min 26 / target 35，仅 `arm64-v8a`。v2 验签通过，证书与构建 6 相同（SHA-256 `2661cd01fa0b0e794c776f682b5d271d995a117a6edc7a0932d9f4bd078d5c26`），可直接覆盖旧版。
- 构建与全量命令（JDK 21）：`.\gradlew.bat --offline --no-daemon --max-workers=4 :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleRelease`。core 65 + app 199 = **264 项单测全过**（0 失败/错误/跳过）；lint **0 错误、6 警告、1 信息**，与 v0.4.0 基线警告集完全一致、未新增。

## v0.5.0 交付要点

- **跨来源一键连通性测试（A）**：新增独立 `:probe` 进程非 TUN 内核（`ProbeHostService` 动态本地端口、独立运行目录、禁 TUN、禁止本机直连），由 `ConnectivityTester` 统一调度（互斥锁内同步置 `running`，按 `connectionHash` 去重共享一次探测但按 `ProbeNodeKey(profileId, nodeId, paramHash)` 保留各来源计数与结果）。探测复用 `NodeProbe` 多目标 HTTPS 判定；切网/取消/新一轮阻断旧结果回写；`ProbeHostService` 在 `onUnbind` 立即 `stopSelf()` 并在 `onDestroy` 同步限时清理后结束进程（避免 cached 冻结导致 `:probe` 残留）。订阅地址仅做有界只读检查且失败原因脱敏（不含 token/端口/完整 URL），本地来源无地址行。
- **入口与展示（A 接 B）**：首页操作组为「全局路由 / 默认代理 / 连通性测试」+ 合并的配置余量刷新行；进度就地 `8/24`、完成 `21/24 可用`，结果槽开按来源明细（可取消、重试失败、再测全部、单节点测）。首页、默认代理选择器、代理页读同一 `ui` 状态，未连接可测；单测只更新该节点不覆盖等价行。控件按用途区分动作/单选行/开关，DNS、Fake-IP、分应用、测速参数等下沉或内置；DNS/测速间隔/分应用/切网恢复移入设置「网络与运行」二级页，日志移入连接页二级入口；失败原位 `IssueRow`（原因+动作），成功原位更新不弹 Toast；保留高级规则/临时例外/跨配置搜索能力。
- **层次、动效与玻璃（C）**：连接时活动卡展开、断开整体收起（首页与连接页均无孤立「网络活动 / 0 个连接」行）；配置页改为单面板分隔线连续列表，列表行统一 `pressFeedback`。`SheetHost` 改为 `Animatable` 可打断进退场，位移在 `graphicsLayer` 内按外壳 `size.height + 28.dp` 滑出屏幕外再释放（`graphicsLayer` 位于 `shellMod` 之前，避免外壳滞留原位置跳没），单选勾号连续过渡。`Motion.kt` 监听系统 `ANIMATOR_DURATION_SCALE` 并经 `LocalWispAnimationsEnabled` 使按压/开关/分段/底栏/弹层/活动区在动画关闭时即时完成。低内存设备液态玻璃直接降级实底。全版无绿色。

## 本轮实测与边界

- **真实网络隔离探测（实测，x86_64 debug `-PwispEmulator` + 本地 SS 出口 A/B、计数 SOCKS、订阅 HTTP 夹具）**：未连接全测 6 节点 `5/6` 成功，跨来源同名同 ID 不同出口区分正确，等价节点出口 SOCKS 各仅 1 次 `CONNECT`（去重生效）；失效订阅地址 `Failed` 但已有节点照测且计数不变、错误原因无凭据，本地源无地址检查；当前配置、`startedAt`、选中节点、revision 全部不变。已连接（VPN 走出口 A）下全测 + 非当前出口单测同时，设备经 TUN 的 20 个连续业务响应为 `biz-47..66` 完整连续（服务端业务连接 45/45 全在出口 A、出口 B 为 0），`:probe` 每批结束 2 秒内退出并可干净重建。证据在 `.local/verify-050.probe/`（`result-disconnected.json`、`result-connected-verification.json`、`biz20-parsed.json`、各出口与 SOCKS 日志）。
- **UI 与动效（实测，API 34 模拟器 debug）**：三阶段页面结构、未连接一键测、明细取消/重试/单测与代理页延迟原位更新均已实机核对；C 阶段用 `screenrecord` + 逐帧像素差验证活动区收展、弹层完整滑出（移除边界帧差 0.007，消除外壳滞留跳变）、中途反向关闭回退至基准（差 0.032）再开与再关、`animator_duration_scale 0` 下弹层开关与断开即时完成；深色主题与 `font_scale 1.3` 下连通性行文字与数值不重叠（测后系统设置均恢复 1 / 1.0 / 浅色）。证据在 `.local/verify-050.stageC/`。
- **覆盖安装核验（实测+明确边界）**：对 ARM64 release 执行 `adb install -r`（未卸载）覆盖成功，`versionCode=7`、`primaryCpuAbi=arm64-v8a`、`DEBUGGABLE` 标志移除且数据保留。但 **ARM64 release 在本 x86_64 模拟器上启动会因 Google NDK 翻译器不支持 Go 运行库指令（`ndk_translation Undefined instruction 0xd53be001`）触发 `SIGILL`**（`app/build.gradle.kts` 已注明该限制）；随后已用 `adb install -r` 恢复 `-PwispEmulator` x86_64 debug 并确认原有配置完整。详细记录见 `.local/verify-050.stageC/release-install-check.json`。
- **未测边界**：未在实体 ARM64 真机 / ColorOS、真实运营商网络、用户真实订阅上运行 v0.5.0 ARM64 release 的运行时与 VPN；以上实机运行时结论均来自模拟器 x86_64 debug 与 JVM 自动化测试，真机验收只需日常覆盖安装候选包使用。
