# Wisp · 交接

**2026-12-25｜本地 main，v0.5.0 构建 8，审计候选，待用户真机验收。未打标签、未推送。**

## 下一次开发

1. 先看 `git status`，保留原有未跟踪文件（`.workbuddy/`、`mitm_mcp_traffic.db`、`.miora` 文件等），按路径提交，不用 `git add -A`。只有用户明确确认后才打标签。
2. 从 `6952448` 的代码继续。只读 [PRD §3.8](PRD.md)、[CONTRACT §13](CONTRACT.md) 和 [ARCH §1](ARCH.md)，旧章节按需查。v0.6.0（构建 9）：A 测完选节点与收藏快选 → B 按应用查实际出口 → C 整体减负；一个版本做完，阶段内带回归并本地提交，最后统一合版。不加第二套测速、选择或规则引擎。
3. 用户只有一条 VLESS + Reality，订阅内也是同一节点。多来源、失败、切换等用本地夹具，不要求用户提供更多节点或 ADB。保留签名，出 ARM64 覆盖安装包，记录版本、提交、校验值、实测与未测范围；不卸载清数据、不推送。

## 当前候选

- `6eceabb` 修复任务抢占、取消计数、过期回写、换网旧值和测速服务残留；收拢规则、设置、配置等页面。`6952448` 统一连接出口显示和筛选。构建 7 的实现与测试记录见 `git show fa79ed7:docs/HANDOFF.md`。
- `.local/candidates/Wisp-0.5.0-6952448-arm64-v8a.apk`，38,195,712 字节，SHA-256 `10b417e24e7d2d2dc207c080379a57af91b74795027ff28d814bb00d3ab9a69f`。`com.wisp.app`，min 26 / target 35，仅 arm64-v8a。v2 测试签名与构建 7 一致。`.local/` 不入库。
- JDK 21：`gradlew.bat --offline --no-daemon --max-workers=4 :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleRelease` 通过。core 65 + app 207 = **272**，失败/错误/跳过均 0。lint 0 错误、6 警告、1 信息。新增回归覆盖取消、快速重测、旧请求、切网、205 节点分批和未知出口等。

## 本轮实测范围

- API 34 x86_64 模拟器，`-PwispEmulator` debug 覆盖安装，保留数据。两订阅 + 一本地配置，6 节点中 5 可用，失效地址不阻断存量节点。连接出口 A 后同时全测，12 个业务请求连续返回（19–30），A/B 计数 12/0，配置索引与偏好校验值不变。取消后快速重测恢复 5/6。模拟测速进程中途被回收：修前仍有服务绑定和重启进程，修后无残留，重测成功。核对规则、分应用、测速明细及首页数值对齐。模拟器与本地夹具已停止。
- 证据：`.local/audit-fa79ed7.work/` 下 `red.log`、`live-final.log`、`loss-before.log`、`loss-after.log`、`restart.log`、`final-route.log`。模拟器联测对应 `6eceabb`；其后 `6952448` 仅调整连接出口展示/筛选及测试，已跑 JVM 回归、lint 与签名构建，未再跑模拟器。**未在实体 ARM64 / ColorOS、用户真实订阅或运营商网络上测试。** 不在 x86 模拟器用翻译器运行 ARM64 Go 内核。
