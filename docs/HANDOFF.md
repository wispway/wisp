# Wisp｜当前交接

多端个人代理客户端：Android（`:app`，Kotlin + Compose + libbox 1.14.10）、Windows 桌面端（`:desktop`，Compose Multiplatform Desktop + `sing-box 1.14.10`）、共享核心（`:core`，纯 JVM）、自建云同步与单容器 Web 管理后台（`server/`，Go + PostgreSQL 16 + Docker Compose），以及纯静态官方单页（`site/`，支持 GitHub Pages 与自建服务器无缝部署）。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与 [cloud-sync-api.md](api/cloud-sync-api.md)。

- 当前基线：`main`（`c745077`，已合并推送 `v2.3.0`）。待验收合版分支 `feat/v2.4.0-vault-and-polish` 已完成 **v2.5.0 全量交付**，并通过三轮 `gpt-6.3-astra` 流式高强度独立审计加固（`1ddef32`、`eeaadb3`、`bbf5fea`）。
- 桌面端 v2.5.0（`:desktop`）：
  - 体验与效率：概览当前配置显示订阅流量与到期进度；代理页新增地区快筛、延迟排序与隐藏超时；活动页新增实时 DNS 解析观测与按应用/域名流量排行；TUN 开关支持原生 Windows 提权检测与一键管理员重启（带单实例锁移交）；支持一键复制 PowerShell/CMD/Bash 终端代理命令与活动页一键进程分流。
  - 更新、备份与多语言：设置页新增独立「语言（跟随系统 / 简体中文 / English）」与离线加密备份（`.wisp` AES-256-GCM 原子导出与恢复）；关于页对齐双端标语「轻盈、克制的多端网络引擎」并去除 4 行多余副标题，支持强制 SHA-256 校验的应用内下载安装。
- Android 端与云同步（`:core` + `:app`）：共享 `PolicyAutoSync` 会话绑定防抖静默云同步、零知识 E2EE 配置库与离线 `.wisp` 快照加密；Android 设置页新增独立「语言」切换并对齐关于页标语。
- 官方单页与自动化（`site/` + `.github/workflows/`）：纯静态单页支持滚动渐现动效、Wisp 花瓣启停交互、桌面/移动实时预览与 4 套强调色实时换色、自动适配中英语言与自动拉取 GitHub Releases；新增 `ci.yml`、`release.yml`（多端打包 + SHA256SUMS + Docker 校验）、`pages.yml`。
- 验证与成品（JDK 21 + Go 1.26+）：Kotlin **732/732 全通过**（`:core` 171 + `:desktop` 98 + `:app` 463），JS 自动化 **14/14** 与 Go `server/` 全通过；最新成品见 `desktop/build/compose/binaries/main/app/Wisp/Wisp.exe`、`desktop/build/compose/binaries/main/msi/Wisp-2.5.0.msi`、`app/build/outputs/apk/release/app-release.apk` 及 `site/index.html`。
- 下一步规划：待用户验收后合并回 `main`、重写面向用户的 `README.md` / `CHANGELOG.md` 并推送 `v2.5.0` 标签触发正式发版与 GitHub Pages 官网上线；macOS 与 iOS 按约定后置。本文滚动替换，不追加历史。
