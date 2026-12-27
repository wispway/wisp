# Wisp｜当前交接

Android 个人代理客户端（Kotlin + Compose + libbox 1.14.10，`:core` 纯 JVM）+ 自建云同步后端（`server/`，Go + PostgreSQL 16 + Docker Compose）。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与 [cloud-sync-api.md](api/cloud-sync-api.md)。

- 当前基线：`main`（`cbb2fa8`，已含 `v2.2.4` 发布版 44 / `2.2.4` + 安全审计加固）；当前开发分支 `feat/v2.3.0-cloud` 已完成 **Milestone 1（云同步服务端 + Android 客户端对齐）**，待用户验收后再合并与推进桌面端。
- `server/` 云端同步后端（Go + PostgreSQL + Docker Compose）：邮箱 + Argon2id 密码 + 邀请码注册（单/多次、过期、撤销、`WISP_REQUIRE_INVITE` 开关）；Access JWT（15m HS256）+ 设备绑定轮换 Refresh Token（30d，复用检测自动吊销整族）；修改密码自动下线其余设备；`GET/PUT /v1/sync/state` 完整对齐 `:core` `SyncPayload v2` 与零知识 `EncryptedVaultBlob` 校验，支持 `expectedRevision` 乐观锁 `409 Conflict` 返回最新态与自动滚动快照/回滚；内置 `/v1/releases/latest`、`/v1/policy-data/latest` 与完整 `/admin/*` 管理端（统计、邀请码、用户、设备、发版、策略包、审计日志）。
- Android 客户端对齐（`app/`）：`WispAccountStore` 新增 `customServerUrl`（仅 HTTPS 或回环 HTTP）与独立 `refresh.tok` 原子存储；`WispCloudService` 支持邮箱+密码+邀请码注册、401 互斥锁自动刷新轮换、409 冲突自动拉取重合并重推、修改密码、历史快照列表与回滚；`设置 → 网络与控制 → 云端同步` 提供自建服务器配置入口，未配置服务器时设置首页保持极简无顶部账号卡片。
- 下一步规划：待用户验收 `feat/v2.3.0-cloud` 后，基于统一 `v2.3.0` 基线启动 Windows 桌面客户端（Compose Multiplatform Desktop 复用 `:core` + Design System 2.0，Surge + FlClash 融合大屏布局）。本文滚动替换，不追加历史。
