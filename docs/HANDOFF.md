# Wisp｜当前交接

多端个人代理客户端：Android（`:app`，Kotlin + Compose + libbox 1.14.10）、Windows 桌面端（`:desktop`，Compose Multiplatform Desktop + `sing-box 1.14.10`）、共享核心（`:core`，纯 JVM）、自建云同步与单容器 Web 管理后台（`server/`，Go + PostgreSQL 16 + Docker Compose），以及纯静态官方单页（`site/`，GitHub Pages 部署于 `https://wispway.github.io/wisp/`）。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与 [cloud-sync-api.md](api/cloud-sync-api.md)。

- 线上云端与基线：`main` 已合并并推送 **`v2.7.0`** 正式版；官方自建云端已热更新部署至 **`https://wisp.papicure.de`**（Docker Compose + NPM Proxy Host `#50` + GitHub / Google OAuth 2.0 + 每日自动数据库备份至 `/opt/wisp/backups`，PostgreSQL 16 已成功应用全部 5 个迁移 `0001`–`0005`）。
- 云端能力与无感升级：双端内置官方云端 `https://wisp.papicure.de`，接入 `/v1/announcements` 服务公告与 `/v1/policy-data/latest` 策略规则库热更新；Windows 升级支持静默覆盖安装并自动拉起新版，Android 升级使用 `PackageInstaller` Session API（`UPDATE_PACKAGES_WITHOUT_USER_ACTION`）。
- 视觉与账号体验打磨：双端更新页重构为无框 Apple 风格纵向清单；双端第三方登录按钮补齐 GitHub / Google 官方品牌矢量图标；服务端新增 `avatar_url` 持久化与 `device_generation` 会话立即吊销（`0004` / `0005`），双端与 Web 后台统一通过 `AvatarPolicy`（禁用重定向 + 内存解码上限）安全展示真实 OAuth 头像；桌面端账号弹窗重构加密配置库与已登录设备排版。
- Web 管理后台全面翻新：全宽视图 + 丝滑侧滑抽屉（用户详情/设备、邀请码生成、版本/策略发布、公告新建/编辑与启停切换、审计技术详情），系统概览与审计日志全中文人话化并支持事件类型筛选与并发冲突防护（`HTTP 409`）。
- 验证与后续：两轮独立 `gpt-6.3-astra` 流式审计（`bc2176e` + `1182147`）全部修复落地；Node（18/18）、Go（`go vet` + 全包 `go test`）、Gradle（`:core:test` 180 + `:desktop:test` 124 + `:app:testDebugUnitTest` 476）全绿；macOS 与 iOS 按约定后置。本文滚动替换，不追加历史。
