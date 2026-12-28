# Wisp｜当前交接

多端个人代理客户端：Android（`:app`，Kotlin + Compose + libbox 1.14.10）、Windows 桌面端（`:desktop`，Compose Multiplatform Desktop + `sing-box 1.14.10`）、共享核心（`:core`，纯 JVM）、自建云同步与单容器 Web 管理后台（`server/`，Go + PostgreSQL 16 + Docker Compose），以及纯静态官方单页（`site/`，GitHub Pages 部署于 `https://wispway.github.io/wisp/`）。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与 [cloud-sync-api.md](api/cloud-sync-api.md)。

- 线上云端与基线：`main` 已合并并推送 **`v2.7.1`** 正式版；官方自建云端已部署至 **`https://wisp.papicure.de`**（Docker Compose + NPM Proxy Host `#50` + GitHub / Google OAuth 2.0 + 每日自动数据库备份至 `/opt/wisp/backups`，PostgreSQL 16 已应用 `0001`–`0005` 全部迁移）。
- 云端能力与无感升级：双端内置官方云端 `https://wisp.papicure.de`，接入 `/v1/announcements` 服务公告与 `/v1/policy-data/latest` 策略规则库热更新；Windows 更新器支持优先复用运行中的 Wisp 本地端口或 Windows 系统代理（失败自动回退直连）并静默覆盖安装重启，「关于」页收口为单卡一键更新与内嵌进度轨；Android 升级使用 `PackageInstaller` Session API（`UPDATE_PACKAGES_WITHOUT_USER_ACTION`）。
- 视觉与账号体验打磨：双端更新后首启统一呈现钴蓝花冠过渡动画与零图标纯排版「更新内容」清单；双端第三方登录按钮带 GitHub / Google 官方图标；服务端持久化 `avatar_url` 与 `device_generation`，双端与 Web 后台统一安全展示真实 OAuth 头像；Android 注册密码提示精简防截断并移除自定义服务器界面入口。
- Web 管理后台全面翻新：全宽视图 + 丝滑侧滑抽屉（用户详情/设备、邀请码生成、版本/策略发布、公告新建/编辑与启停切换、审计技术详情），系统概览与审计日志全中文人话化并支持事件类型筛选与并发冲突防护（`HTTP 409`）。
- 验证与后续：两轮独立 `gpt-6.3-astra` 流式审计（`bc2176e` + `1182147`）全部修复落地；Node（18/18）、Go（`go vet` + 全包 `go test`）、Gradle（`:core:test` 180 + `:desktop:test` 124 + `:app:testDebugUnitTest` 476）全绿；macOS 与 iOS 按约定后置。本文滚动替换，不追加历史。
