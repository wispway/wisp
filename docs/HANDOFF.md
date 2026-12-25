# Wisp · 交接

**v0.6.0 · 构建 10**｜代码 `c61de9e`，本地 `main`，`v0.6.0` 是审计基线，待用户真机验收，未正式发布。

## 安装与验收

- 本机候选包：`.local/candidates/Wisp-0.6.0-c61de9e-arm64-v8a.apk`（38,238,800 字节，不入库）。`com.wisp.app`，Android 8.0+，仅 `arm64-v8a`。
- APK SHA-256：`2c1cbd75f9e42b6290ce9d0a3fd94c2c43e6cbb68576192ff07a9f3df4e5feab`。
- v2 测试签名，证书 SHA-256：`2661cd01fa0b0e794c776f682b5d271d995a117a6edc7a0932d9f4bd078d5c26`，与构建 9 一致。保留签名和数据，直接覆盖安装。
- 真机只需已有的 VLESS + Reality 和含同一节点的订阅：切换两份来源、更新订阅、按日常习惯用规则模式。出口相同正常，不要求额外节点或 ADB。

## 本轮已验证

- 修复跨来源单节点不可选、快速返回中断提交或遗留旧选择页、确认期间目标改变、保存失败回退、重测时列表跳动、共享连接归属和旧详情误用。
- JDK 21、SDK 35，`./gradlew --offline --no-daemon --max-workers=4 -PwispEmulator :core:clean :app:clean :core:test :app:testDebugUnitTest :app:assembleDebug :app:lintDebug :app:assembleRelease`。首次构建先按 [README](../README.md) 准备依赖，未缓存时去掉 `--offline`。
- 单测 core 65 + app 232，全部通过，无跳过。Lint 无错误，2 条警告：`OldTargetApi`、`ChromeOsAbiSupport`。已核对 release 包名、版本、架构及签名。
- Android 14 x86_64 模拟器用 debug 包从构建 9 覆盖到 10。离线选点不自动连接，同源、跨源切换后立即返回，用两个本地出口核对新请求；复验首页无旧弹层，实测连接详情与「只看此应用」。未实测 ARM64 真机、真实订阅、厂商后台保活或长时负载。

## 下次开发 · v0.7.0

1. 先看 `git status`、[PRD §3.9](PRD.md) 和 [CONTRACT §14](CONTRACT.md)。从连接查看应用的实际出口，直接编辑当前配置的应用分流，再用新请求确认。复用现有策略，不新增首页开关或历史记录。
2. 开发中按改动跑定向测试；合版按契约 §12.5 跑全量、双出口联测和签名核对。本机复用 `D:\Code\Wisp-tools` 下的 `avd`（`WispAudit34`）、`fixtures` 和 `singbox-cli`，不依赖用户设备。
3. 按路径提交，更新本页和候选包。保留已有工具数据、签名和依赖，临时资料不入库；未明确要求不打标签或推送。
