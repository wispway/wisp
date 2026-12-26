# Wisp｜当前交接

Android 个人代理客户端，Kotlin + Compose + libbox 1.14.10，`:core` 纯 JVM。先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与代码。

- 当前开发分支 `feat/v1.10.0`（`versionCode = 35` / `1.10.0`），基于已发布基线 `main@9e22866`（`v1.9.0` 已打 Tag 并发布 GitHub Release）；本分支已完成本地提交，尚未合并 `main`、打 Tag 或发布，待真机验收与审计。
- **核心新增一｜多订阅聚合与自主动态策略组**：`:core` 新增 `NodeRegion`、`CustomGroups`（`CustomGroupResolver` + `SmartNodeScorer`），支持跨订阅按地区/协议/关键词/正则/服务可达性动态筛选、策略组嵌套防循环与 4 种诚实策略（`SMART` / `LATENCY` / `FALLBACK` / `MANUAL`，不做虚假负载均衡），按需编译 `cgn:*` 临时出站且绝不复制凭据，空匹配安全回退默认代理；全局规则/应用分流/规则集/网络场景/服务分流及 `PolicyAuditor` 均原生识别 `GROUP:cg_*`。
- **核心新增二｜服务级分流中心**：`:core` 内置 `services.json`（4 大类 18 项服务）与 `ServiceCatalog` / `ServiceRuleResolver`，支持经 `PolicyDataUpdater` 附带 SHA-256 校验在线热更新，编译期生成本地 `service-<id>.json` 规则集与包名规则，优先级位于个人规则之后、内置智能分流之前；`代理` 页升级为 `节点 / 策略组 / 服务 / 规则` 四分段，支持覆写内置域名、按服务目标出口实测可达性及按需钉选到首页（默认关）。
- **核心新增三｜分层节点综合测试与智能选路**：新增 `NodeTestStore`（7 天持久化与重命名迁移）与 `NodeDiagnosticsEngine`（Tier 1 连续 3 次延迟/抖动/丢包、出口 IP/地区/ISP/ASN、IPv4/IPv6 与服务可达性；Tier 2 显式限额 5 MB/6 s 下载测速与真实 RFC 1928 SOCKS5 `UDP ASSOCIATE` DNS 转发探测），结果直连 `SmartNodeScorer` 排序选路。
- 自动化验证（JDK 21）：`:core:test` **127** + `:app:testDebugUnitTest` **402** = **529 项全通过**；`lintDebug` / `lintVitalRelease` **0 错误**；`:app:assembleRelease -PwispRequireReleaseSigning -PwispAbiSplits` 三架构正式签名（`CN=Wisp Release`，`3ceafd53...`）核验通过。
- Android 14 x86_64 模拟器 + `libbox 1.14.10` 实机核验：双多区订阅导入 → 新建跨订阅 `AI-Pro` 动态匹配 2 个美区节点 → `ChatGPT` 绑定 `AI-Pro` 并钉选首页 → 节点综合检测 → 实启 `libbox 1.14.10` VPN（`VPN_RUNNING=True`，0 崩溃、0 内核报错），浅色与 OLED 深色全页面截图视觉走查并精修完成。
- 候选交付包与校验和：`.local/candidates/Wisp-1.10.0-arm64-v8a.apk`、`.local/candidates/Wisp-1.10.0-armeabi-v7a.apk`、`.local/candidates/Wisp-1.10.0-x86_64.apk` 与 `.local/candidates/SHA256SUMS-1.10.0.txt`。

下一小版本规划（按 SemVer）：`v1.10.1` 聚焦高级可视化组合规则（`logical` AND/OR/NOT，同时反哺 `sing-box` JSON 路由完整转换）与可视化链式代理（`detour`，先做真协议组合兼容性验证）。本文滚动替换，不追加历史。
