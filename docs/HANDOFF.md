# Wisp｜当前交接

Android 个人代理客户端，Kotlin + Compose + sing-box（libbox 1.14.10），`:core` 为纯 JVM。先看 `git status -sb`、`git log -3 --oneline`，按需读代码与 [CHANGELOG](../CHANGELOG.md)。

## 当前落点
- **`v1.6.1`（Build 31，热补丁）** 已合并至 `main`、打标注 Tag `v1.6.1` 并发布 GitHub Release（附 `arm64-v8a`、`armeabi-v7a`、`x86_64` 三架构正式签名 APK 及同名 `.sha256`）。
- 本次热补丁解决两项真机高频痛点：
  1. **应用内更新走当前运行代理加速**：`AppUpdater` 在 VPN 已连接时通过本机认证 SOCKS5 回环监听 + 远程 DNS（`Socks5TunnelSocketFactory` + `ProxyRemoteDns`）复用当前活动节点访问 GitHub API 与 CDN 安装包，彻底解决 Android VPN 排除自身包名导致挂代理仍直连极慢的问题，并具备节点异常自动回退直连保护。
  2. **居中紧凑更新弹窗**：`AppUpdateDialog` 替代原全宽底部弹层，自动清洗 Markdown 与校验哈希、限高滚动、双按钮克制布局，适配浅色与 OLED 深色模式。

## 验证与下一步
- 98 core + 361 app = **459 项通过**（0 失败/跳过）；新增真实本地 SOCKS5 认证+远程域名隧道单测验证 `OkHttp` 经代理与异常回退；`lintDebug`（0 错误）、`lintVitalRelease` 与三架构正式签名 Release 全通过；证书 `CN=Wisp Release`（`3ceafd53...88c65e6`，v2/v3）。
- 已确认的 **v1.7.0** 方向（待真机验收通过后从 `main@v1.6.1` 切 `feat/v1.7.0`）：附加节点随时无损换绑 + 单节点级失效拒绝模式 + 克制的影响预览/反向引用 + 改后双轨验证与旧连接一键断开 + `RunController` 持续瘦身（拆出健康探测与附加节点协调器）。

偏好：专业克制、对齐 Surge 6 质感并保持 Wisp 原创、无多余绿色/紫色与开发术语；新功能先沟通再开发。本文滚动替换，不追加历史。
