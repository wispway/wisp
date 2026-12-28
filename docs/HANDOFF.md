# Wisp｜当前交接

多端个人代理客户端：Android（`:app`，Kotlin + Compose + libbox 1.14.10）、Windows 桌面端（`:desktop`，Compose Multiplatform Desktop + `sing-box 1.14.10` + `wisp-service.exe`）、共享核心（`:core`，纯 JVM）、自建云同步与单容器 Web 管理后台（`server/`，Go + PostgreSQL 16 + Docker Compose），以及纯静态官方单页（`site/`，GitHub Pages 部署于 `https://wispway.github.io/wisp/`，同时挂载于 `https://wisp.papicure.de/`）。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md)、[ROADMAP](ROADMAP.md) 与 [cloud-sync-api.md](api/cloud-sync-api.md)。

- 线上云端与基线：`v2.9.0`（分支 `feat/v2.9.0-desktop-architecture-and-core`）；官方自建云端部署于 **`https://wisp.papicure.de`**（根路径托管 `site/` 官方首页，`/admin` 进入管理后台；Docker Compose + NPM Proxy Host `#50` + GitHub / Google OAuth 2.0 + 每日自动数据库备份至 `/opt/wisp/backups`，PostgreSQL 16 迁移至 `0006_user_oauth_password.sql`）。
- 桌面端全宽架构与 TUN 系统服务：左侧导航升级为 6 项（`概览 / 代理 / 订阅 / 分流 / 活动 / 诊断`）+ 底部齿轮直达全宽「设置」工作区；「订阅」支持卡片网格、批量/拖放文件导入与单节点表单；「诊断」集成分级内核日志、四步全链路域名诊断与局域网共享二维码；新增独立纯 Go `desktop/service`（`wisp-service.exe`）实现一次 UAC 安装后普通权限静默开关 TUN，并补齐启动时自动连接。
- 核心与双端对齐：`:core` 新增按域名后缀上游 DNS 分流映射（`dnsMappings`）、自定义测速目标 URL（`probeUrl`）与 `SyncPayload` 全局 `customRuleSets` / `dnsMappings` 跨端同步（服务端同步放宽并严格校验）；桌面端补齐远程规则集管理与 `Fallback` 等全部 4 种策略组模式；Windows 与 Android 双端「已登录设备」完成零嵌套视觉重构。
- 验证与后续：全量通过 Node、Go（`server/` 与 `desktop/service/`）、Gradle（`:core:test`、`:desktop:test`、`:app:testDebugUnitTest`）与 `gpt-6.3-astra` 全项目流式审计；macOS / iOS / TV 按约定后置。本文滚动替换，不追加历史。
