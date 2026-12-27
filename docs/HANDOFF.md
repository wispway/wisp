# Wisp｜当前交接

Android 个人代理客户端（Kotlin + Compose + libbox 1.14.10，`:core` 纯 JVM）+ 自建云同步后端（`server/`，Go + PostgreSQL 16 + Docker Compose）。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与 [cloud-sync-api.md](api/cloud-sync-api.md)。

- 当前基线：`main` 已合入 `feat/v2.3.0-cloud`（`server/` 云端同步与管理端 API + Docker Compose + Android 客户端对齐 + 全量安全/并发审计加固）。最新已发布 GitHub Release 为 `v2.2.4`；`v2.3.0` 将待 Windows 桌面端与内置单容器 Web 管理后台完成后统一发布。
- 云端与客户端能力：`server/` 支持邮箱 + Argon2id + 邀请码注册、Access JWT + 轮换 Refresh Token 复用检测、实时设备/账号状态拦截、乐观锁 `SyncPayload v2` 与零知识 `EncryptedVaultBlob` 校验、滚动历史快照/回滚、分发接口及 `/admin/*` 完整控制面；Android 端支持自建服务器 URL 配置、`sessionEpoch` 会话隔离、401 自动轮换刷新、409 冲突安全合并、修改密码与历史快照恢复。
- 验证基线（JDK 21 + Go 1.26+）：Android `:core:test` 162 + `:app:testDebugUnitTest` 459 = 621 项全通过，`lintDebug` / `lintVitalRelease` 0 错误；Go `go vet ./...`、`go test ./...` 与 Linux AMD64 静态编译全通过。
- 下一步规划：Windows 桌面端（Compose Multiplatform Desktop 复用 `:core` + `sing-box.exe`，先视觉定稿再按图开发）⇒ 单容器内置 Web 管理后台（`server/web`）⇒ 统一封版 `v2.3.0`。本文滚动替换，不追加历史。
