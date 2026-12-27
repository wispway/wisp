# Wisp｜当前交接

多端个人代理客户端：Android（`:app`，Kotlin + Compose + libbox 1.14.10）、Windows 桌面端（`:desktop`，Compose Multiplatform Desktop + `sing-box 1.14.10`）、共享核心（`:core`，纯 JVM）、自建云同步与单容器 Web 管理后台（`server/`，Go + PostgreSQL 16 + Docker Compose），以及纯静态官方单页（`site/`，支持 GitHub Pages 与自建服务器无缝部署）。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与 [cloud-sync-api.md](api/cloud-sync-api.md)。

- 当前基线：`main`（`c745077`，已合并推送 `v2.3.0`）。待验收合版分支 `feat/v2.4.0-vault-and-polish` 已完成 **v2.5.0 全量交付与终版打磨**，并通过五轮 `gpt-6.3-astra` 流式高强度独立审计加固（最新 `b36a1da`）。
- 桌面端 v2.5.0（`:desktop`）：
  - 启动、托盘与引导：冷启即刻弹出 Win11 原生圆角窗体并以轻量启动幕布异步初始化；托盘右键改为常驻复用预热窗体（隐藏时释放内容、保留 HWND/GPU 上下文），彻底消除每次右键冷启卡顿并加固跨屏 DPI 与焦点失焦边界；首次安装与版本更新后仅触发一次横屏流体对开引导（无副标题、「稍后再说」居右下角、预留第三方登录扩展槽、更新首开展示无滚动 2×2「更新内容」）；日常启动直达概览，检查更新弹窗去除冗长日志避免冲突。
  - 概览与效率：左侧导航栏去除多余计数；概览右侧速率升级为上下两行「↓ 下载 / ↑ 上传」+ 双曲线（去掉重复累计）；支持订阅流量与到期进度、代理地区快筛与延迟排序、活动页实时 DNS 与应用流量排行、TUN 原生提权重启、终端代理命令复制、离线 `.wisp` 加密备份、独立多语言切换与 SHA-256 校验的应用内更新。
- Android 端与云同步（`:core` + `:app`）：新增首装与版本更新竖屏流体帷幕引导（同样无副标题、「稍后再说」居右下角、更新首开展示无滚动「更新内容」、检查更新弹窗精简）；共享 `PolicyAutoSync` 防抖静默云同步、零知识 E2EE 配置库与离线 `.wisp` 快照加密；设置页支持独立「语言」切换。
- 官方单页与自动化（`site/` + `.github/workflows/`）：顶部导航随页自然滚动不悬停遮挡；右上角无框横向展开式多语言轨 + View Transitions 圆形光波深浅切换；左文右画去副标题突出标题 + 无底座高质感显示屏（带 OS 状态栏/Wi-Fi/电量/时间）与深色 Android 真机联动；纯净 `Core` 建筑排版、去胶囊双轨纯排版协议轮播、3D 玻璃能力叠卡与精简右下角页脚（仅 GitHub Logo 与反馈问题）；配套 `ci.yml`、`release.yml` 与 `pages.yml`。
- 验证与成品（JDK 21 + Go 1.26+）：全量测试 **752/752 通过**（`:core` 171 + `:desktop` 107 + `:app` 467 + `distribution.test.js` 7），最新成品见 `desktop/build/compose/binaries/main/app/Wisp/Wisp.exe`、`desktop/build/compose/binaries/main/msi/Wisp-2.5.0.msi`、`app/build/outputs/apk/release/app-release.apk` 及 `site/index.html`。
- 下一步规划：待用户验收后合并回 `main`、重写面向用户的 `README.md` / `CHANGELOG.md` 并推送 `v2.5.0` 标签触发正式发版与 GitHub Pages 官网上线；macOS 与 iOS 按约定后置。本文滚动替换，不追加历史。
