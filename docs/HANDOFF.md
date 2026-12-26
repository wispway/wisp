# Wisp｜当前交接

Android 个人代理客户端，Kotlin + Compose + libbox 1.14.10，`:core` 纯 JVM。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与代码。

- 发布基线：`main` / `v2.0.0`（37 / `2.0.0`）。上一正式版为 `v1.11.0`（36）。
- v2.0.0 核心成果：4-Tab 导航（概览 / 代理 / 分流 / 活动）+ 右上角设置齿轮 + 左上角配置速切胶囊 + 全屏重编辑器路由；Design System 2.0（状态响应氛围背景、4 套强调色、形态变换启停 FAB、一键直切模式、Bento 卡片定制、双列/紧凑密度切换与内联日志）；新增 WireGuard（sing-box 1.14 `endpoints`）、AnyTLS、HTTPUpgrade、Hysteria2 原生端口跳跃、TUN 栈/MTU/IPv6、DoH/DoT 直连 DNS、`.srs`/`.json` 远程规则集与云同步 Schema v2；开启 R8 压缩与资源裁剪。
- 成品交付：`.local/candidates/Wisp-2.0.0-{arm64-v8a,armeabi-v7a,x86_64}.apk`（`arm64-v8a` 30.23 MiB，较 v1.11.0 缩减 7.56 MiB）与 `SHA256SUMS-2.0.0.txt` 均通过正式 v2/v3 证书 `apksigner` 校验；`v1.11.0` 签名包同步留存于 `.local/candidates/`。
- 发布审计：兼容旧节点 ID；修复前置依赖去重、循环校验和跨配置独立测速，补齐组合规则资源、WireGuard 链接与 Tab 状态恢复。具体见 [CHANGELOG](../CHANGELOG.md)。
- 验证基线（JDK 21）：`:core:test` 156 + `:app:testDebugUnitTest` 427 = 583 项通过，`lintDebug` 0 错误 / 22 警告，`lintVitalRelease`、R8 与三架构签名构建通过。Android 14 x86_64 模拟器验证 `1.11.0` 覆盖升级、配置保留、AnyTLS 导入和三页分段恢复；未做 ARM 真机及真实线路端到端测试。本文滚动替换，不追加历史。
