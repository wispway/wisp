# Wisp｜当前交接

Android 个人代理客户端，Kotlin + Compose + sing-box（libbox 1.14.10）。先看 `git status -sb` 和 `git log -3 --oneline`；下文是交接时的快照，以工作区和用户最新反馈为准。

## 当前落点
- 1.4.0（25），`feat/v1.4.0`，基线 `main@f86348a`（已合入并推送 v1.3.0 审计修复），功能 `bad9dac`。分支已推送至 `origin/feat/v1.4.0`，未合入 `main`、未打标签，待用户真机验收与审计。
- 本版功能：
  1. 首页四段充能滑块（`滑动启动`，冰蓝→电光蓝→极光青→翠绿，无紫色；能量轨道、外扩光晕、卡片光边、双段触感、羽化消隐与轻触充能爆发）。
  2. 关于页去除开源仓库外链箭头（保留整行跳转 `https://github.com/wispway/wisp`），新增 GitHub Releases 应用内云更新（`检查更新`、`arm64-v8a` APK 进度下载、SHA-256 + 包名 + 签名证书比对校验与系统安装器拉起）。
  3. 局域网代理共享（sing-box `mixed-in` HTTP/SOCKS5 混合入站、可改端口、实时局域网 IPv4 展示与复制）并接入网络场景（每个场景可独立设沿用全局 / 开启 / 关闭）。
  4. 高级 DNS 预设（阿里 / 腾讯 / 114 直连与 Cloudflare / Google / Quad9 DoH 一键填入）与原生本地 Host 映射（sing-box 1.14 `hosts` DNS 服务器 + 最高优先级规则）。
  5. 大订阅地区/收藏自动筛选栏、`隐藏未测得 / 超时` 过滤，以及路由弹层手动按需 `查看实际出口`（零后台探测，保留全量连通性测试与当前节点延迟两处手动测速入口）。
  6. 按成熟开源项目标准重写 [README](../README.md) 并附 4 张深浅色实机预览图（`docs/assets/`）。
- 正式包（本机，不入库）：`.local/candidates/Wisp-1.4.0-bad9dac-arm64-v8a.apk`（38,945,903 字节），Android 8+ / ARM64，v2 + v3 正式签名，证书指纹 `3ceafd53...88c65e6` 与 v1.0.0–v1.3.0 一致，可直接覆盖安装。
- APK SHA-256：`6e2087b9deddad4597c82f78eafc7af6de3a3870c3f9b3ccae53e3acb933640b`。

## 证据与缺口
- 90 core + 323 app（共 413 项）全通过，零失败零跳过；`-PwispRequireReleaseSigning` 正式构建、`lintDebug`（0 错误）与 `lintVitalRelease` 全通过。
- Android 14 模拟器（`WispAudit34`）完成 12 组深浅色界面视觉核验，并在真实 `libbox 1.14.10` VPN 内核下实测同时开启局域网共享（`mixed-in`）与本地 Host 映射（`nas.home -> 192.168.1.10`）正常启动无报错。
- 待真机实测项：真机 60/120Hz 滑动充能手感与双段震动反馈；仓库发布正式 Release 资产后的云更新下载与系统安装器覆盖；局域网内其他设备实连手机混合代理端口；公网环境手动 `查看实际出口` 以及 ARM64 覆盖 build 24 安装。

## 按需定位
- `app`：`feature/home/HomeScreen.kt`（四段充能滑块）、`feature/home/EgressLookupSheet.kt` + `data/EgressChecker.kt`（按需出口查询与局域网 IP 解析）、`data/AppUpdater.kt` + `feature/settings/AboutScreen.kt`（GitHub Releases 云更新）、`data/NodeRegionClassifier.kt` + `feature/proxy/ProxyScreen.kt`（地区筛选与隐藏未测得）、`feature/settings/SettingsScreen.kt` & `NetworkScenesScreen.kt`（局域网共享、本地 Host、DNS 预设）、`service/network/SessionRouting.kt`（场景叠加与重载判定）。
- `core`：`compile/CompileTypes.kt` & `compile/Compiler.kt`（`mixed` 入站与 sing-box 1.14 `hosts` DNS 服务器编译）。回归入口：`V140ProFeaturesTest`。
- 构建看 [README](../README.md)，签名看 [RELEASE](RELEASE.md)。本页滚动替换，不追加迭代流水账。
- 偏好：高度对齐 Surge 质感且保持原创克制、无紫色、少解释少开关、先沟通再开发，严格区分自动化、模拟器和真机结论。
