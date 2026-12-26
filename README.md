<div align="center">

<img src="docs/assets/wisp-logo.svg" width="96" height="96" alt="Wisp Logo" />

<h1>Wisp</h1>

<p><strong>清晰、可控、稳定省心的现代 Android 网络代理客户端</strong></p>

<p>基于 <code>sing-box</code> 1.14 内核 · 原生 Kotlin 与 Jetpack Compose 构建</p>

<p>
  <a href="https://github.com/wispway/wisp/releases">
    <img src="https://img.shields.io/github/v/release/wispway/wisp?include_prereleases&style=flat-square&color=007AFF&label=Release" alt="Release" />
  </a>
  <a href="https://github.com/wispway/wisp/actions/workflows/ci.yml">
    <img src="https://img.shields.io/github/actions/workflow/status/wispway/wisp/ci.yml?branch=main&style=flat-square&label=CI" alt="CI" />
  </a>
  <img src="https://img.shields.io/badge/Android-8.0%2B%20Multi--ABI-007AFF?style=flat-square" alt="Android 8.0+ Multi-ABI" />
  <img src="https://img.shields.io/badge/Core-sing--box%201.14.10-1C1C1E?style=flat-square" alt="sing-box 1.14.10" />
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-GPL--3.0-007AFF?style=flat-square" alt="GPL-3.0" />
  </a>
</p>

<p>
  <a href="#界面预览">界面预览</a> ·
  <a href="#功能特性">功能特性</a> ·
  <a href="#协议支持">协议支持</a> ·
  <a href="#下载安装">下载安装</a> ·
  <a href="#从源码构建">从源码构建</a> ·
  <a href="CHANGELOG.md">更新日志</a>
</p>

</div>

---

## 简介

**Wisp** 是一款面向日常主力与进阶网络调优的开源 Android 代理客户端。它以原生 Jetpack Compose 与 `sing-box` 内核为基础，在保持低耗电与长时间稳定连接的同时，把连接状态、分流命中原因、单应用策略调整与多网络场景切换做成清晰直观的原生体验。

- **本机优先，零遥测**：不内置节点或账号，无广告与追踪器，所有配置、规则与流量汇总均仅存本地。
- **克制清晰的界面层级**：同时适配冰蓝浅色与纯 OLED 深黑模式，让关键状态与网络活动一目了然。
- **事务级配置保障**：规则、DNS、策略组与场景在写入前完成确定性校验，热重载失败自动回滚，不中断当前连接。

---

## 界面预览

<div align="center">
<table>
  <tr>
    <td align="center"><img src="docs/assets/home-light.png" width="205" alt="首页浅色" /><br /><sub><b>首页 · 浅色模式</b></sub></td>
    <td align="center"><img src="docs/assets/home-dark.png" width="205" alt="首页深色" /><br /><sub><b>首页 · OLED 深色</b></sub></td>
    <td align="center"><img src="docs/assets/proxy-dark.png" width="205" alt="策略组展开" /><br /><sub><b>策略组 · 原位展开</b></sub></td>
    <td align="center"><img src="docs/assets/nodes-light.png" width="205" alt="地区筛选" /><br /><sub><b>节点 · 地区快筛</b></sub></td>
  </tr>
</table>
</div>

---

## 功能特性

| 模块 | 说明 |
| :--- | :--- |
| **多订阅聚合与自主策略组** | 跨多个订阅按地区、协议、关键词、正则表达式与服务可达性动态聚合节点，支持策略组嵌套、纳入链式代理、智能优选选路侧重（均衡 / 稳定可用 / 低延迟 / 带宽优先）及延迟优选 / 故障转移 / 手动固定四种策略，订阅增删节点自动同步且绝不复制凭据 |
| **两跳可视化链式代理与拓扑** | 自由组合前置中转（支持节点或策略组自动优选）与最终落地，内置协议兼容守门、防循环与单链路防泄漏策略，并在链路、服务、诊断与连接详情中统一展示实时多跳路径 |
| **可视化组合规则与服务分流** | 按需展开 AND / OR / NOT 两层逻辑条件（应用、域名、IP、端口范围、TCP/UDP、应用协议与规则集），内置 4 类 18 项常用服务分流目录（支持 SHA-256 热更新）并可按需钉选首页 |
| **分层节点综合测试** | 轻量检测覆盖连续延迟抖动、丢包率、出口 IP / 地区 / ISP / ASN、IPv4/IPv6 双栈与服务可达性；按需深度检测支持限额（5 MB / 6 秒）下载测速与真实 SOCKS5 UDP 转发检测，结果自动用于智能选路 |
| **网络场景自动化** | 按指定 Wi-Fi、任意 Wi-Fi、移动数据或其他网络自动切换分流方案、路由模式、默认线路、应用例外与局域网共享；支持手动临时覆盖与离网自动恢复 |
| **跨配置附加节点与生命周期** | 在主力订阅下按需引用其他配置的单个节点（仅引用节点，不复制凭据、不引入对方规则与 DNS），支持随时无损换绑、单节点级防泄漏拒绝模式、反向引用查看与删除前影响预览。会使附加节点失效的更新需确认后应用 |
| **实时连接与改后验证闭环** | 按应用或按连接查看实时流量、近期结束短连接与命中规则；改完规则支持「保存并实测」或自动追踪验证条，清晰区分改后新连接与旧长连接残留并一键断开旧连接 |
| **按应用流量统计** | 提供今日、本周、本月应用流量排行，区分代理流量与直连流量占比；无法归属的系统或息屏差额单独如实展示，仅存汇总字节，不记录访问域名 |
| **分层个人分流与临时策略** | 支持智能分流、通用与单配置两层个人规则、广告拦截、自定义远程规则集，以及 15 分钟 / 1 小时 / 本次连接的临时应用策略 |
| **专业网络能力** | 支持 TUN 协议栈（gVisor / Mixed / System）、自定义 MTU、IPv6 与 Fake-IP IPv6 开关、局域网 HTTP / SOCKS5 混合代理共享、原生本地 Host 映射、直连 DoH / DoT 与远程 DoH 一键预设及出口查询 |
| **系统级快捷体验** | 提供小/中尺寸桌面小组件、长按桌面图标 4 项快捷操作、通知栏与快捷磁贴控制，以及 5 / 15 / 30 分钟临时暂停与到期自动恢复 |
| **订阅与多源导入** | 协议级完整订阅识别（标准响应头、自动命名、官网直达、结构化占位信息分离与失败原文透传），已连代理时自动经活动节点加速拉取订阅与规则集；支持按订阅关键词过滤节点、扫码 / 识图 / 剪贴板 / 文件 / 系统分享导入及不含敏感凭据的策略迁移 |
| **节点异常保护与数据热更新** | 多节点配置在网络恢复等事件后检测当前线路，连续失败时先验证备用节点，不切直连。可按组关闭自动切换。内置分流与广告规则支持 SHA-256 校验和 Wi-Fi 每周检查 |

---

## 协议支持

| 类别 | 支持范围 |
| :--- | :--- |
| **代理协议** | Shadowsocks · VMess · VLESS（REALITY / Vision / HTTPUpgrade）· Trojan · Hysteria2（原生端口跳跃）· TUIC · WireGuard · AnyTLS · SOCKS5 · HTTP(S) |
| **配置格式** | Clash / Clash Meta YAML（含 `dialer-proxy`）· sing-box JSON（含 `endpoints`、`route.rule_set` 二进制 `.srs` / `.json` 及核心逻辑路由规则）· Base64 订阅 · 标准单节点分享链接 |
| **策略模式** | 手动选择（`select`）· 自动测速优选（`url-test`）· 故障转移与自动恢复 |

---

## 下载安装

| 渠道 | 架构与系统要求 | 说明 |
| :--- | :--- | :--- |
| **[GitHub Releases](https://github.com/wispway/wisp/releases)** | Android 8.0+ · `arm64-v8a` / `armeabi-v7a` / `x86_64` | 正式 v2 / v3 签名分架构包（主流设备选 `arm64-v8a`），同证书版本可直接覆盖升级 |
| **应用内云更新** | 已安装正式签名版 | 默认自动静默检查新版本，支持在「设置 → 关于 → 检查更新」手动检查，已连代理时自动经当前活动节点加速下载并完成架构匹配、SHA-256 与签名校验 |

完整的各版本变更记录请查看 **[更新日志（CHANGELOG）](CHANGELOG.md)** 与 **[GitHub Releases](https://github.com/wispway/wisp/releases)**。

---

## 从源码构建

环境要求：**JDK 21**、**Android SDK 35** 与仓库自带的 Gradle Wrapper。

```bash
# 1. 获取并校验固定版本的 libbox.aar（sing-box 1.14.10）
bash scripts/fetch-libbox.sh

# 2. 运行测试、静态检查并构建安装包（追加 -PwispAbiSplits 可一次产出全架构分包）
./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleRelease
```

> Windows PowerShell 请将 `./gradlew` 替换为 `.\gradlew.bat`。关于模块结构、正式签名配置与代码贡献流程，请参阅 [贡献指南（CONTRIBUTING）](CONTRIBUTING.md)；安全漏洞反馈请参阅 [安全策略（SECURITY）](SECURITY.md)。

---

## 致谢与开源许可

- 核心网络引擎基于 [SagerNet/sing-box](https://github.com/SagerNet/sing-box)，感谢开源社区的持续贡献。
- 本项目基于 **[GNU General Public License v3.0](LICENSE)** 协议开源。
