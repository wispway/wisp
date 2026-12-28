# Wisp｜当前交接

多端个人代理客户端：Android（`:app`，Kotlin + Compose + libbox 1.14.10）、Windows 桌面端（`:desktop`，Compose Multiplatform Desktop + `sing-box 1.14.10`）、共享核心（`:core`，纯 JVM）、自建云同步与单容器 Web 管理后台（`server/`，Go + PostgreSQL 16 + Docker Compose），以及纯静态官方单页（`site/`，GitHub Pages 部署于 `https://wispway.github.io/wisp/`，亦支持服务端单域挂载）。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与 [cloud-sync-api.md](api/cloud-sync-api.md)。

- 当前基线：`main` 为已封版 **`v2.5.0`**（GitHub Releases 全量签名产物与 GitHub Pages 已上线）；待验收开发分支 **`feat/v2.6.0-power-and-cloud`**（已合入 `gpt-6.3-astra` 独立审计修复 `55b06da`，尚未合并 `main` 或打 tag）。
- 启动与引导升级（`:desktop` + `:app`）：桌面端冷启零白屏直出深钴蓝舞台（`DesktopSettingsStore.peekInitial()` 同步预读），桌面与 Android 双端升级为三层视差贝塞尔流体丝带（登录深钴蓝 ↔ 注册极光青蓝）+ 巨幅八瓣花冠旋转（切模式 +45° 弹性旋入）+ 表单聚焦光环与渐变主按钮 + 主按钮下方居中模式切换 + 右下角磨砂「稍后再说 ›」胶囊；更新后「更新内容」无滚动卡片同步升级。
- Windows 多语言安装器与分发对齐（`desktop/installer/` + `site/` + `.github/workflows/release.yml`）：新增 Inno Setup 6 多语言 `.exe` 安装器（内置 `ChineseSimplified.isl` + `English`，自动匹配系统语言）、`scripts/build-windows-setup.ps1`、官网与 `DesktopUpdateChecker` 优先匹配 `.exe`（保留 `.msi` 兼容回退）。
- 桌面端进阶效率工具（`:desktop`）：规则命中测试器（`RulesScreen` 直连 `:core` `PolicyQuery` 展示命中来源与实际出口节点）、订阅局部覆写 Override/Mixin（过滤信息节点/排除关键词/正则排除/批量重命名，刷新订阅保留）、Windows 原生全局快捷键（JNA `RegisterHotKey`）、桌面端网络场景自动切换（Wi-Fi SSID / 有线网络自动切换分流模式）。
- 服务端生产化与 OAuth 2.0 闭环（`server/` + `:desktop` + `:app`）：面向 Nginx Proxy Manager（NPM）优化（无 Caddy、`WISP_TRUST_PROXY` + `WISP_PUBLIC_BASE_URL` + 可选 `WISP_SITE_DIR` 同域托管官网 + PostgreSQL 原子备份/事务恢复脚本）；完整实现 GitHub & Google OAuth 2.0 + PKCE `S256`（桌面端临时 `127.0.0.1` 回环回调、Android `wisp://oauth/callback` Deep Link，严格遵守邀请码策略）；新增公开与管理端服务公告 API（`/v1/announcements`、`/admin/announcements`）及管理后台 OAuth 状态与「服务公告」管理页。
- 验证与下一步：Node（21/21）、Go（`go vet` + 全包 `go test`）、Gradle（`:core:test` / `:desktop:test` / `:app:testDebugUnitTest`）及数据库备份/恢复回归测试全绿；等待用户验收 `v2.6.0` 后合并 `main`、更新用户向 `README.md`/`CHANGELOG.md` 并推送 `v2.6.0` 正式发版（macOS 与 iOS 按约定继续后置）。本文滚动替换，不追加历史。
