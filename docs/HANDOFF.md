# Wisp｜当前交接

Android 个人代理客户端，Kotlin + Compose + libbox 1.14.10，`:core` 纯 JVM。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与代码。

- 当前正式基线：`main` 已发布 **v1.10.0**（`versionCode = 35` / `1.10.0`，Tag `v1.10.0`，GitHub Release 附带 3 架构正式签名 APK 与 `SHA256SUMS-1.10.0.txt`）。
- **v1.10.0 主线与审计加固**：
  - 跨订阅动态策略组（`CustomGroups` + `SmartNodeScorer` + `CustomRoutingCoordinator`）：支持跨订阅按地区/协议/关键词/正则/服务可达性动态聚合、嵌套防循环与 `SMART` / `LATENCY` / `FALLBACK` / `MANUAL` 四策略；运行时接入健康探测与主备切回、手动固定按来源与参数指纹跨配置保持、统一 `gate` 事务避免来源更新死锁及回滚冲突。
  - 服务级分流中心（`services.json` 18 项服务 + `ServiceCatalog` + `ServicesTab` + `ServiceProbeRoute`）：支持两级作用域（通用设置 / 仅当前配置覆盖）、清单 SHA-256 与重启校验热更新、按实际规则与内核实时选项递归实测出口，以及按需钉选首页。
  - 分层节点综合检测（`NodeTestStore` + `NodeDiagnosticsEngine`）：各指标独立 7 天有效期、下载多地址共享 5 MB / 6 秒总预算、真实 SOCKS5 UDP 转发探测。
- 回归基线（JDK 21）：`:core:test` **128** + `:app:testDebugUnitTest` **410** = **538 项全通过**，`lintDebug` / `lintVitalRelease` **0 错误**，三架构正式签名（`CN=Wisp Release`，`3ceafd53...`）核验通过。
- 下一迭代方向待用户确认：可视化高级组合规则（AND / OR / NOT + `sing-box` JSON 路由完整转换）与可视化链式代理（`detour` 协议组合实测验证后再落地）。本文滚动替换，不追加历史。
