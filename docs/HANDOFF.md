# Wisp｜当前交接

多端个人代理客户端：Android（`:app`，Kotlin + Compose + libbox 1.14.10）、Windows 桌面端（`:desktop`，Compose Multiplatform Desktop + `sing-box 1.14.10`）、共享核心（`:core`，纯 JVM）、自建云同步与单容器 Web 管理后台（`server/`，Go + PostgreSQL 16 + Docker Compose），以及纯静态官方单页（`site/`，GitHub Pages 部署于 `https://wispway.github.io/wisp/`，同时挂载于 `https://wisp.papicure.de/`）。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md)、[ROADMAP](ROADMAP.md) 与 [cloud-sync-api.md](api/cloud-sync-api.md)。

- 线上云端与基线：`main` 已合并并发布 **`v2.8.0`** 正式版；官方自建云端已部署至 **`https://wisp.papicure.de`**（根路径托管 `site/` 官方首页，`/admin` 进入管理后台；Docker Compose + NPM Proxy Host `#50` + GitHub / Google OAuth 2.0 + 每日自动数据库备份至 `/opt/wisp/backups`，PostgreSQL 16 迁移至 `0006_user_oauth_password.sql`）。
- 桌面端统一代理与专业能力：桌面端头像、订阅导入/更新、云同步、策略规则库更新与更新器统一走 `DesktopUpdateHttp`（运行中的 Wisp 混合端口 → Windows 系统代理 → 直连回退，非幂等写仅在建连拒绝时回退）；双端头像加入本地磁盘缓存（最多 8 张 LRU）；新增可选开启的节点故障自动切换（2 次连续失败切换至同组最低延迟节点）、代理页高清二维码节点分享（`zxing-core` + `ShareLinkEncoder`）与配置管理剪贴板智能识别。
- 账号安全与云端运营：服务端持久化 `password_set` 与 `oauth_providers`，第三方登录用户可在 Windows / Android 直接设置初始登录密码并查看已绑定登录方式；Web 管理后台「版本与策略」新增「同步 GitHub 最新版」（`POST /admin/releases/sync-github`），自动解析 Windows / Android 发行版与 `SHA256SUMS.txt`。
- 验证与后续：完整跑过 Node、Go、Gradle（`:core:test`、`:desktop:test`、`:app:testDebugUnitTest`）及独立 `gpt-6.3-astra` 流式审计；macOS 与 iOS 按约定后置。本文滚动替换，不追加历史。
