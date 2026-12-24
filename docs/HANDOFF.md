# Wisp · 迭代交接

## 当前断点（覆盖，不追加流水账）

**2026-12-24 · v0.3.0 范围已定，尚未动应用代码。从 A 开始，交付完整 A–D 候选包。** 用户主要用规则模式，只有单条 VLESS + Reality 和仅含同一节点的订阅；多节点、异常、定时更新和多应用路径用本地夹具与模拟器验证，不要求用户找节点或接 ADB。

**最小阅读**：[PRD §3.4–3.5](PRD.md) 看视觉和范围 → [ARCH §1、§5](ARCH.md) 看职责和验证 → [CONTRACT §10](CONTRACT.md) 只看当前批次。其余按需查，旧版网页原型只作历史参考。不要把需求原话写成界面文案。

| 批次 | 当批交付和验证重点 | 按需查代码 |
| --- | --- | --- |
| A | 真实出站多源测速先验证；精简首页、代理页、设置及共用操作。看单节点列表是否只剩一个测速位、点击是否会误选。 | `SpeedTester`、`CoreBridge`、`ui`、`feature/home`、`feature/proxy` |
| B | 智能分流、个人规则、广告拦截、分应用策略、规则查询、连接快捷操作；验证实际出站及旧配置兼容。 | `Normalizer`、`Compiler`、`PlatformBridge`、`AndroidTun`、`feature/connections` |
| C | 自动更新、变更预览与待应用、提醒、收藏/置顶/别名、本地节点编辑；重启、失败恢复与并发。 | `ProfileRepository`、`ProfileStore`、`ResourceService`、`ReloadTransaction` |
| D | 主动网络诊断、本地用量、五页和弹层统一打磨、全量回归与打包。 | `TrafficSampler`、`feature/settings`、`feature/connections`、`app/build.gradle.kts` |

各批包含实现、真实界面、验证和本地 Git 提交，按顺序连续完成，不等逐批确认。切会话才需更新中间断点：已完成的提交、测试证据、未通过项、下一步，保留交付要求。关键能力受阻先做可复现实验并继续独立项，不得用假结果或无效按钮充数。

## 交付给审计

- 基线 `v0.2.0`（`6388637`，验收源码 `b9411ab`）已通过用户真机验收；旧包 `.local/candidates/Wisp-0.2.0-b9411ab-arm64-v8a.apk`。v0.1.0 和 v0.2.0 标签均不移动。上次 76 项测试通过、lint 0 错误 25 警告，仅作对照。旧版详情可用 `git show v0.2.0:docs/HANDOFF.md`。
- JDK 21。模拟器用 `.\gradlew.bat -PwispEmulator :app:assembleDebug`；最终用 `.\gradlew.bat :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleRelease`，核对 `com.wisp.app`、`0.3.0` / `versionCode 3`、仅 arm64-v8a、签名与旧包一致。不要改动签名环境；旧包保留。
- 将候选包放在 `.local/candidates/Wisp-0.3.0-<源码短提交>-arm64-v8a.apk`。交接改写为源码提交、包路径及 SHA-256、实装截图路径、已跑与未测项目、阻塞项和审计入口。测试凭据、产物、截图不入库。不碰无关改动，不推送、不打标签。先审计修复，再交用户真机验收。
