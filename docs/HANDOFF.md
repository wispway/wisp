# Wisp · 迭代交接

## 当前断点（覆盖，不追加流水账）

**2026-12-24 · v0.3.0 A–D 已实现并提交，候选包已产出，待审计与用户真机验收。** 源码提交 `82d0ccd`（本交接更新为其后的单独文档提交，不改变包内容）；候选包 `.local/candidates/Wisp-0.3.0-82d0ccd-arm64-v8a.apk`，SHA-256 `57698d52f8f9902e36cb173831e95741dde7ba3601f1d9de22836d070db4c3a9`。

**交付概览**（提交：`22cc54f` A → `5a0d67d` B → `ec5d3a5` C → `82d0ccd` D）：

| 批次 | 已交付 | 主要代码入口 |
| --- | --- | --- |
| A | 真实出站多源测速（经内核探针槽位，两处独立 HTTPS 目标，校验响应）、精简首页/代理页/设置与共用操作 | `NodeProbe`、`SpeedTester`、`feature/home`、`feature/proxy`、`ui` |
| B | 智能分流/原配置/仅指定代理、个人规则、广告拦截、分应用策略、规则查询、连接快捷改走向；旧版升级不静默改方案 | `core`（Normalizer/Compiler/Policy）、`PlatformBridge`、`AndroidTun`、`feature/connections`、`feature/proxy` |
| C | 每订阅单自动计划（JobScheduler，仅 Wi‑Fi 用底层网络判断）、更新增删改摘要、后台待应用（暂存/忽略/立即应用/连接前生效）、到期与低流量提醒去重、收藏/置顶/本地别名、本地节点参数编辑、删除清理 | `ProfileRepository`、`MaintenanceStore`、`NodePrefsStore`、`AutoUpdate.kt`、`ChangeSummary.kt`、`feature/profiles`、`NodeSheets.kt` |
| D | 设置 → 网络诊断（本机网络/本机 DNS/代理可达性/出口 IP 与地区/常用站点，可取消，先结论后明细，IP 不写日志不落盘）；连接 → 流量（今日/本周/本月上下行，独立于 60 秒图表，定期落盘与断开结算，可清空）；五页深浅色与小屏大字打磨；版本 `0.3.0`（3） | `Diagnostics.kt`、`DiagnosticsScreen.kt`、`UsageStats.kt`、`ConnectionsLogsScreen.kt`、`RunController`、`WispApplication` |

**验证证据（2026-12-24，本机）**

- 全量回归：`bash .local/g.sh :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleRelease --offline -q` 退出码 0；core 49 测 + app 123 测 = 172 项全部通过；lint 0 错误 25 警告（与 v0.2.0 基线一致）。新增 `ConfigDiffTest`、`PhaseCMaintenanceTest`、`ProfileRepositoryMaintenanceTest`、`UsageStatsTest`（14 项：自然日/周一为周首/跨午夜跨周跨月、基线去重与计数回退、持久化/清空/坏文件/重启）、`DiagnosticsTest`（15 项：直连好代理坏、代理好单站失败、出口服务不可用与回退、未连接/直连、DNS 失败、取消、无效门户响应拒绝）。
- Release 包核对：`com.wisp.app`、`versionCode 3` / `versionName 0.3.0`、minSdk 26 / target 35、仅 `arm64-v8a`、37,945,952 字节；APK Signature Scheme v2；证书 SHA-256 `2661cd01fa0b0e794c776f682b5d271d995a117a6edc7a0932d9f4bd078d5c26`，与 `.local/candidates/Wisp-0.2.0-b9411ab-arm64-v8a.apk` 一致；旧包与 v0.1.0 / v0.2.0 标签未动。
- 模拟器实装（Android 34 x86_64 `WispAudit34`，debug 包，保留旧版数据升级）：本地夹具（`lab2.py`，订阅 HTTP 18440、VLESS Reality 18442、VMess 18443）。已实装检查：首页单/多节点与连接状态、请求经节点；旧数据可读（8 份配置与本地设置保留）、订阅手动更新与余量刷新；自动更新开启后系统 `JobScheduler` 实际存在任务 `#u0a193/8100 .service.AutoUpdateJobService`、`maintenance.json` 落盘；强制触发后台更新产生待应用（配置卡片「后台更新待应用」、详情摘要 + 查看明细 + 立即应用/忽略）、立即应用后连接重载且旧 revision 清理、忽略后清理；节点详情（订阅节点仅别名/收藏/置顶，本地节点有参数编辑且端口非法被拦截，连接中改参提示待重载与规则页「重新加载」）；提醒通知（构造近到期与低流量 userinfo 后重启弹出，去重落盘）；流量统计（真实发起浏览器请求后 `usage.json` 记录上下行、三周期同步、清空确认后归零）与断开连接；网络诊断（已连接：出口 IP/地区与「1 个站点未通过」结论及建议；未连接：代理项未测试、站点走直连；运行中取消显示已取消；弱网长耗时期间可取消）；深浅色五页并排检查，小屏 720×1280 + 字体 1.3 检查首页/配置/代理/节点详情（余量行加间距右对齐换行），恢复系统尺寸后回归正常。
- 实装截图（`.local/`，不入库）：浅色五页 `final-light-{home,profiles,proxy,connections,settings}.png`；深色五页 `final-dark-*.png`；小屏大字 `final-small-{home,proxy,node-detail}.png`；用量 `d-usage.png`、`d-usage-clear-dialog.png`、`d-usage-cleared.png`；诊断 `d-diag-running.png`、`d-diag-done.png`、`d-diag-cancelled.png`、`d-diag-disconnected.png`；Phase C 回归 `c-home-pending.png`、`c-detail-pending.png`、`c-detail-pending-items.png`、`c-card-pending.png`、`c-home-after-apply.png`、`c-manual-update-done.png`、`c-node-detail.png`、`c-node-alias.png`、`c-local-node-dirty-detail.png`、`c-rules-dirty.png` 等。

**未测与限制（如实列出）**

- Release `arm64-v8a` 包未在真机安装；模拟器仅能安装 debug `x86_64` 包（构建参数 `-PwispEmulator`），真机验收待用户按 AC 场景执行。
- 自动更新的 6/12/24 小时真实周期触发受系统省电/调度影响，模拟器用 `cmd jobscheduler run -f` 强制触发验证；仅 Wi‑Fi 条件、关闭/改期取消旧任务、迟到结果丢弃由代码与单测覆盖，未做真实长时等待。
- 流量统计的跨午夜/跨周/跨月、重连与重启累计由 `UsageStatsTest` 覆盖；模拟器验证了真实连接累计、落盘与清空，未做真机跨日观察。
- 网络诊断的「出口服务不可用」「全部站点失败」「代理不可达」分支由 `DiagnosticsTest` 覆盖；模拟器实测了正常连接、单站失败、未连接与取消。诊断请求的固定公共目标为 `cp.cloudflare.com`、`www.cloudflare.com/cdn-cgi/trace`、`ipinfo.io`、百度、Google、GitHub；国内网络下 Google 项失败属预期，不影响代理可用结论。
- 通知磁贴、开机自动连接、系统 VPN 授权拒绝后的恢复沿用 v0.2.0 主流程，本版未逐项重演；本版改动过 `RunController` 连接/重载事务，模拟器已覆盖连接、断开、重载与后台更新，建议真机验收时顺带核对磁贴与最近任务返回。
- 当前模拟器状态与应用调试数据保留在 `.local/audit-72bf1ce.work/avd/`（`.workbuddy/` 与 `mitm_mcp_traffic.db` 为无关未跟踪文件，未提交）。

**阻塞项**：无代码阻塞。待审计后交用户真机验收（单条 VLESS + Reality 与同节点订阅）。

**审计入口**：[PRD §3.5](PRD.md)、[ARCH](ARCH.md)、[CONTRACT §10](CONTRACT.md)；提交 `git log --oneline v0.2.0..HEAD`；构建入口 `bash .local/g.sh <tasks> --offline -q`（模拟器加 `-PwispEmulator`，不推送、不打标签）；关键源码 `core/.../ChangeSummary.kt`、`app/.../data/{MaintenanceStore,NodePrefsStore,UsageStats,Diagnostics,ProfileRepository,NodeProbe}.kt`、`app/.../service/{RunController,AutoUpdate}.kt`、`app/.../feature/**`；测试位于 `core/src/test` 与 `app/src/test`。
