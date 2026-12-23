# Wisp DECISIONS（决策记录）

格式：`编号 · 日期 · 状态 · 决策`，下一行写原因与（如适用）被否决方案。`Proposed` 需在对应阶段结束时改为 `Accepted`。

---

**D-01 · 2026-12-23 · Accepted · 目标平台与验收设备**
Android 优先；验收机为一加 Ace 5（ColorOS / Android 15），minSdk 26、compileSdk/targetSdk 35，仅 `arm64-v8a`，包名 `com.wisp.app`，中文界面，Material 3 跟随系统深浅色。iOS 后置，不进入 v0.1.0。
原因：作者主力机与个人使用场景；单 ABI 控包体与构建时间。被否决：同时支持多 ABI（包体翻倍、收益为 0）。

**D-02 · 2026-12-23 · Accepted · 代理内核选用 sing-box `libbox`**
原因：官方同时提供 Android AAR 与 iOS xcframework，`PlatformInterface` 双端一致；协议集合（SS/VMess/VLESS+Reality/Trojan/Hysteria2/TUIC/WireGuard 等）与规则引擎（rule_set、selector/urltest）由内核提供，MVP 无需自研协议与路由层。
被否决：mihomo（iOS 无现成封装，双端复用弱）；Xray-core（无移动端库形态与策略组/rule_set 抽象，MVP 工作量更大）；Rust 自研内核（1–2 年且需长期追协议，与单人目标冲突）。
代价：GPL-3.0 传染性（接受，见 D-10）；libbox 版本升级需跟 schema（用 D-04 隔离）。

**D-03 · 2026-12-23 · Accepted · UI 用 Kotlin + Compose 原生，不做跨端 UI**
原因：单人 + AI 开发，Android 系统集成（VpnService、磁贴、通知、分应用、保活引导）密集用原生 API；iOS 的 NE 扩展本身必须 Swift 且不能跑跨端 UI；UI 共享的收益在 Wisp 场景为负。
被否决：Flutter（NE 割裂、包体与桥接成本）；KMP + Compose Multiplatform（iOS 侧仍需 Swift 壳且学习成本高，v0.1.0 无收益）。

**D-04 · 2026-12-23 · Accepted · 自有 IR（WispConfig v1）+ 编译器生成 sing-box JSON**
IR 为稳定模型（节点/策略组/规则/规则集/DNS），运行时才由 `Compiler` 编译为 sing-box JSON 写入 `filesDir/work/`；IR 不持久化任何 sing-box 私有字段。
原因：sing-box 配置 schema 随版本变动（1.11/1.12 起多处字段/弃用项调整）；用户数据、导出备份、体检报告不应被内核格式绑架；UI 需要语义化模型（组/成员/目标）。与早期口头讨论"直接以 sing-box JSON 为 IR"的差异**已知并有意为之**。
被否决：直接存 sing-box JSON（schema 变动污染用户数据，UI 编辑困难）。
代价：Compiler 需要跟随内核 schema 维护 + golden 测试（CONTRACT §9）。

**D-05 · 2026-12-23 · Proposed · libbox 版本锁定**
P1 第 1 天锁定 sing-box 最新 stable 版本，记入 `gradle/libs.versions.toml`，并在 CONTRACT 附录 A 回填实际 API 映射；升级内核需新增 ADR。
原因：libbox API 签名跨版本变动较大，先锁后补文档比先写死错误签名更安全。风险：P1 首日阻塞，需第一时间验证。

**D-06 · 2026-12-23 · Accepted · MVP 策略组只做 select 与 url-test**
fallback / load-balance 推迟到 Backlog（B-01）；Clash 的 fallback 导入降级为 select、load-balance 降级为 url-test 并告警。
原因：sing-box 原生策略类型为 selector/urltest；模拟 fallback（严格按顺序故障切换）与 load-balance 需自研调度或改内核，超出 MVP；降级不阻断导入。

**D-07 · 2026-12-23 · Accepted · "直连"模式 = 停止内核并断开 VPN**
不是"隧道内全部 direct 出站"。
原因：零开销、无 fake-ip/DNS 副作用、语义直观（用户说直连就是不要代理）；实现与断开连接一条路径。
配套：直连 → 规则/全局时，若设置 `auto_reconnect=true`（默认）则自动重连。

**D-08 · 2026-12-23 · Accepted · 规则资源在导入/更新时预下载缓存，编译只引用本地文件**
GEOIP/GEOSITE 用 sing-box 官方 rule-set 仓库 `.srs`；Clash rule-provider 拉取后编译为本地 sing-box source rule_set。下载失败降级跳过规则并告警（`W-IMPORT-501`/`W-COMPILE-001`）。
原因：连接时零外网依赖、行为确定、可离线验证；失败不阻断是可用性底线（FR-07/F-09）。
被否决：运行时由内核直接拉远程 rule_set（连接依赖外网、失败不可见、测试不确定）。

**D-09 · 2026-12-23 · Accepted · 本地明文存储 + `allowBackup=false`；无遥测**
Profile、节点凭据、订阅 URL 存应用私有目录明文；依赖 Android 沙箱；关闭系统备份，避免凭据进云备份。
原因：个人工具，无账号/云同步（PRD §2）；加密需用户口令机制，超出 MVP。风险：root/调试环境可读。

**D-10 · 2026-12-23 · Accepted · 全项目 GPL-3.0，不引入 GPL 不兼容依赖**
认证、合规与内核（sing-box GPL-3.0）一致；发布 APK 时同步提供对应 git tag 源码与构建说明。
约束：后续叠加依赖前必须核对许可证（Apache-2.0/MIT/BSD 可，GPLv3 兼容）。

**D-11 · 2026-12-23 · Accepted · 双模块结构：`:core`（纯 JVM）+ `:app`（Android）**
`:core` 承载 IR、解析、校验、编译（纯 Kotlin/JVM，无 Android、无 libbox 依赖）；`:app` 承载 UI/服务/`CoreBridge`/存储。
原因：让核心逻辑在没有模拟器的环境可单测、可 CI、AI 可独立迭代；边界清楚避免 Android 依赖渗入。
被否决：单模块（测试必须跑 Android 仪器化，慢且脆）；拆更多模块（单人无收益）。

**D-12 · 2026-12-23 · Accepted · 不引入 DI 框架、Room 等重框架**
手动构造 `AppContainer` 注入；持久化用 JSON 文件 + DataStore Preferences；序列化用 kotlinx.serialization。
原因：减少注解处理器/KSP 与构建复杂度；数据模型小；AI 改动面可控。被否决：Hilt + Room（收益不抵复杂度）。

**D-13 · 2026-12-23 · Accepted · 测试金字塔：`:core` JVM 单测 + golden 夹具为主，真机手测兜底**
逻辑层全部 JVM 单测；转换/编译用 golden 夹具（CONTRACT §9）；端到端用本机 sing-box 测试服务端 + Android 模拟器（`10.0.2.2`）；真机只做 AC-01~12 验收。
原因：真机/模拟器噪声大，单人 + AI 必须在 JVM 层锁定行为。

**D-14 · 2026-12-23 · Accepted · 发布与冻结规则**
MVP 期间只删不加；AC-01~12 全过 + 单测/CI 通过即冻结 `v0.1.0`（PRD §6）；语义化版本，之后每版最多做 1–2 项 Backlog 或修缺陷。
原因：单人项目最常见死法是范围膨胀；冻结线是唯一刹车。

**D-15 · 2026-12-23 · Proposed · 本地 git 身份**
仓库内 `user.name = wisp-dev`、`user.email = wisp@localhost`（仅本仓库，不动全局配置），提交按阶段单 commit（基线：`docs: P0 specification baseline`）。
状态：P1 开工前可被用户覆盖。
