# Wisp｜当前交接

Android 个人代理客户端，Kotlin + Compose + sing-box（libbox 1.14.10）。先看 `git status -sb` 和 `git log -3 --oneline`；下文是交接时的快照，以工作区和用户最新反馈为准。

## 当前落点
- 1.5.0（27），`feat/v1.5.0`，基线 `main@9fccfab`（已合入并推送 v1.4.0 审计修复及大项目标准仓库门面 `README.md`、`CHANGELOG.md`、`CONTRIBUTING.md`、`SECURITY.md` 与 `.github/` 模板），功能 `dfe0ce6`。分支已推送至 `origin/feat/v1.5.0`，未合入 `main`、未打标签，待用户真机验收与审计。
- 本版功能：
  1. **精准路由预测**：`SessionRouting.resolveNextLaunch` 统一驱动首页「滑动连接」摘要、规则页「查询走向」与真实连接启动，自动纳入当前命中的网络场景与待应用订阅更新。
  2. **指定网站全链路诊断**：「设置 → 网络诊断」顶部及「代理 → 规则 → 查询走向 → 实测该网站」联动支持输入域名查看分流命中与落地节点链路、本地 Host / DNS 解析与对应链路实测（代理严格走运行内核，绝不回退本机直连），支持就地「改走直连 / 改走代理 / 切换节点」并一键复测。
  3. **被动式节点质量记录**：`NodeQualityStore` 零后台偷跑测速，仅被动记录手动测速、恢复探测与网站诊断结果（14 天 / 近 20 次滑动窗口），优化节点排序、下线回退并在不稳定节点上展示克制提示。
  4. **订阅更新保障**：节点改名但参数指纹一致时同步迁移选择、收藏、网络场景、个人分流规则（`PolicyStore.migrateNodeIds`）与节点质量记录；节点真实下线时按同地区与历史稳定性优先回退。
  5. **实况 UI 精修**：首页改为「滑动连接」并升级为 70 粒子分层流体微光追尾动效（冰蓝→电光蓝→极光青→翠绿，无紫色、无方块像素、静止零帧）；关于页改为「检查更新 → 开源许可 → 开源仓库」，去除「检查更新」箭头与胶囊、「开源仓库」底部网址与箭头，点击直达。
- 正式包（本机，不入库）：`.local/candidates/Wisp-1.5.0-dfe0ce6-arm64-v8a.apk`（39,030,507 字节），Android 8+ / ARM64，v2 + v3 正式签名，证书指纹 `3ceafd53...88c65e6` 与前版一致，可直接覆盖安装。
- APK SHA-256：`b897046bb2ad3f12f7a690902f3975ee9e8ecc88a86d13fe9f6ec60fcaef50f9`。

## 证据与缺口
- 90 core + 338 app（共 428 项）全通过，零失败零跳过；`-PwispRequireReleaseSigning` 正式构建、`lintDebug`（0 错误，本版新增改动 0 警告）与 `lintVitalRelease` 全通过。回归入口：`V150TrustAndDiagnosticsTest`。
- Android 14 模拟器（`WispAudit34`）实测并视觉核验：70 粒子分层流体追尾充能（蓝青与达阈值翠绿两阶段，无斜纹）、精简版关于页深浅色（三行单行对齐）、以及在真实 `libbox 1.14.10` VPN 会话中对 `example.com` 执行指定网站诊断（代理失败归因 → 点击「改走直连」热重载 → 自动复测直连 HTTPS 200 → 规则页「查询走向 → 实测该网站」弹层联动）。
- 待真机实测项：真机 60/120Hz 流体粒子滑动手感与双段震动反馈；真实公网节点下「指定网站诊断」代理成功与 HTTP 403 地区受限识别；真实多订阅更新改名/下线回退及 ARM64 覆盖 build 26 安装。

## 按需定位
- `app`：`service/network/SessionRouting.kt`（`NextLaunchPreview` / `resolveNextLaunch`）、`data/SiteDiagnostics.kt` & `feature/settings/SiteDiagnosisSheet.kt`（指定网站诊断与就地改规则复测）、`data/NodeQualityStore.kt`（被动质量窗口与智能回退）、`data/PolicyStore.kt`（`migrateNodeIds`）、`feature/home/HomeScreen.kt`（分层流体粒子滑块）、`feature/settings/AboutScreen.kt`（极简关于页）。
- 仓库门面：[README](../README.md)、[CHANGELOG](../CHANGELOG.md)、[CONTRIBUTING](../CONTRIBUTING.md)、[SECURITY](../SECURITY.md)。本页滚动替换，不追加迭代流水账。
- 偏好：高度对齐 Surge 质感且保持原创克制、无紫色、少解释少开关、先沟通再开发，严格区分自动化、模拟器和真机结论。
