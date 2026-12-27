# Wisp｜当前交接

多端个人代理客户端：Android（`:app`，Kotlin + Compose + libbox 1.14.10）、Windows 桌面端（`:desktop`，Compose Multiplatform Desktop + `sing-box 1.14.10`）、共享核心（`:core`，纯 JVM）与自建云同步及管理服务端（`server/`，Go + PostgreSQL 16 + 单容器内嵌 Web 管理后台 + Docker Compose）。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与 [cloud-sync-api.md](api/cloud-sync-api.md)。

- 当前基线：`main`（`c745077`，已合并并推送 `v2.3.0` 内置 Web 管理后台与 Fluid-Horizon 桌面端）。当前待验收分支 `feat/v2.4.0-vault-and-polish` 已完成 **桌面端细节打磨与多主题双栏设置重构**、**全端 E2EE 加密配置库（订阅同步）**、**Windows 开机自启 / 定时刷新订阅 / 自动检查更新**、**桌面端自定义策略组与链式代理管理** 及 **Android 端注册流与加密配置库对齐**，并已完成 `gpt-6.3-astra` 流式高强度独立审计加固（`1ddef32`）。
- 桌面端 v2.4.0 视觉与体验（`:desktop`）：注册密码提示收回输入框 placeholder 保持四栏统一；连通性测试升级为 Google / GitHub / OpenAI / YouTube 原生矢量品牌标；策略组快览改为语义矢量图标；设置升级为双栏面板（含与 Android 对齐的 4 套强调色板：钴蓝 / 清青 / 石墨 / 暖琥珀，支持原生 Win32 注册表开机静默自启、6/12/24h 定时刷新订阅与一键检查更新）；分流页新增搜索栏、自定义策略组与链式代理管理。
- 全端零知识加密配置库（`:core` + `:desktop` + `:app`）：共享 `VaultPayload` + `VaultMergeEngine`（跨端按规范化订阅 URL 去重与 LWW 合并，通过 `CloudVaultCrypto` AES-256-GCM + PBKDF2 + AAD 客户端加密，口令不落盘、错误口令绝不覆盖远端）。
- 验证基线（JDK 21 + Go 1.26+）：Gradle `:core:test` 167 + `:desktop:test` 78 + `:app:testDebugUnitTest` 462 = **707/707 全通过**；Go `server/` `go vet` / `go test` 与 Node SPA `12/12` 全通过；最新可执行桌面版见 `desktop/build/compose/binaries/main/app/Wisp/Wisp.exe`。
- 下一步规划：待用户验收 `feat/v2.4.0-vault-and-polish` 后合并回 `main` 并发布正式版（Android APK + Windows 安装包/绿色版 + Docker Compose 服务端）；macOS 与 iOS 按约定后置。本文滚动替换，不追加历史。
