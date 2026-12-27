# Wisp｜当前交接

多端个人代理客户端：Android（`:app`，Kotlin + Compose + libbox 1.14.10）、Windows 桌面端（`:desktop`，Compose Multiplatform Desktop + `sing-box 1.14.10`）、共享核心（`:core`，纯 JVM）、自建云同步与单容器 Web 管理后台（`server/`，Go + PostgreSQL 16 + Docker Compose），以及纯静态官方单页（`site/`，支持 GitHub Pages 与自建服务器无缝部署）。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与 [cloud-sync-api.md](api/cloud-sync-api.md)。

- 当前基线：`main` 已正式封版发布 **`v2.5.0`**（含用户视角重写后的 `README.md` / `CHANGELOG.md`、多端成品构建与 GitHub Actions `ci.yml` / `release.yml` / `pages.yml` 自动化流水线，历经五轮 `gpt-6.3-astra` 独立审计验证）。
- Windows 桌面端 v2.5.0（`:desktop`）：冷启即刻弹出 Win11 原生圆角窗体并以微光幕布异步初始化；托盘右键改为常驻复用窗体（零卡顿瞬时弹出 + 跨屏 DPI / 焦点隔离）；首次与版本更新展示横屏流体对开引导与无滚动 2×2「更新内容」；概览采用上下两行速率与双曲线、订阅流量进度、连通性测速、地区快筛、实时 DNS 与流量排行、一键进程分流、TUN 原生提权重启、终端代理命令复制、`.wisp` 离线加密备份、独立语言切换与 SHA-256 校验应用内更新。
- Android 端与共享核心（`:core` + `:app`）：新增首装与版本更新竖屏流体帷幕引导与无滚动「更新内容」；共享 `PolicyAutoSync` 防抖静默云同步、零知识 E2EE 配置库与离线 `.wisp` 快照加密；支持独立「语言」切换与精简更新提示。
- 官方单页（`site/`）：非悬停自然滚动顶栏、右上角无框 `文A` 对勾下拉（零页面位移平滑淡入切换）+ 柔化细竖线 + View Transitions 圆形光波深浅切换、无副标题左文右画与无底座 Studio 显示屏（带 OS Wi-Fi/电量/时间）+ 深色 Android 真机联动、纯净 `Core` 建筑排版、去胶囊纯排版双轨协议轮播、3D 玻璃叠卡与极简页脚。
- 验证基线（JDK 21 + Go 1.26+）：全量测试 **752/752 通过**（`:core` 171 + `:desktop` 107 + `:app` 467 + `distribution.test.js` 7）；本地成品见 `desktop/build/compose/binaries/main/app/Wisp/Wisp.exe`、`desktop/build/compose/binaries/main/msi/Wisp-2.5.0.msi`、`app/build/outputs/apk/release/app-release.apk`。
- 下一步规划：开启 `v2.6.0` 迭代讨论（备选主线：云端真实托管与 OAuth 第三方登录 / 桌面端网络场景自动切换、全局快捷键与规则命中测试器及订阅 Override / Android `.wisp` 离线备份互通与小组件升级）；macOS 与 iOS 按约定继续后置。本文滚动替换，不追加历史。
