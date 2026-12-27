<div align="center">

<img src="docs/assets/wisp-logo.svg" width="88" height="88" alt="Wisp Logo" />

<h1>Wisp</h1>

<p><strong>清晰、克制、省心的现代网络代理客户端</strong></p>

<p>基于 <code>sing-box</code> 1.14 内核 · 原生 Kotlin 与 Jetpack Compose 构建</p>

<p>
  <a href="https://github.com/wispway/wisp/releases/latest">
    <img src="https://img.shields.io/github/v/release/wispway/wisp?style=flat-square&color=0A66E6&label=Release" alt="Release" />
  </a>
  <a href="https://github.com/wispway/wisp/actions/workflows/ci.yml">
    <img src="https://img.shields.io/github/actions/workflow/status/wispway/wisp/ci.yml?branch=main&style=flat-square&label=CI" alt="CI" />
  </a>
  <img src="https://img.shields.io/badge/Android-8.0%2B-0A66E6?style=flat-square" alt="Android 8.0+" />
  <img src="https://img.shields.io/badge/Core-sing--box%201.14.10-1C1C1E?style=flat-square" alt="sing-box 1.14.10" />
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-GPL--3.0-0A66E6?style=flat-square" alt="GPL-3.0" />
  </a>
</p>

<p>
  <a href="#核心特性">核心特性</a> ·
  <a href="#协议与格式">协议与格式</a> ·
  <a href="#下载安装">下载安装</a> ·
  <a href="#从源码构建">从源码构建</a> ·
  <a href="CHANGELOG.md">更新日志</a>
</p>

</div>

---

## 为什么做 Wisp

**Wisp** 是一款面向日常主力使用与进阶分流调优的开源 Android 网络代理客户端。以原生界面质感与低后台开销为出发点，把节点调度、服务分流、流量观测与故障诊断整合成直观可控的日常工具。

- **本机优先，零遥测**：不内置任何节点或广告，配置、规则与流量统计完全保存在本地。
- **纯净原生设计**：适配浅色与纯 OLED 深黑模式，提供四套强调色与自由编排的概览仪表盘。
- **热重载与安全回滚**：修改规则、DNS、策略组或场景时自动校验，异常时安全回滚而不中断当前连接。

---

## 核心特性

### 概览与快捷控制
- 首页状态主卡集成实时出口 IP、地区、延迟与启停控制，支持自由拖动编排与按需隐藏仪表盘卡片。
- 内置实时上传/下载速率波形、出站模式（规则 / 全局 / 直连）直切、一键连通性测速、常用服务探活与局域网共享扫码。
- 配套桌面小组件、快捷磁贴、长按图标快捷操作及 5 / 15 / 30 分钟临时暂停。

### 节点、策略组与链式代理
- 支持双列卡片与紧凑列表双视图切换，按地区、收藏与延迟快速筛选和排序。
- 跨多订阅聚合创建自定义策略组（智能优选 / 延迟优选 / 故障转移 / 手动固定），支持两跳链式代理（前置中转 → 最终落地）及防泄漏保护。
- 内置分层节点综合检测：延迟与抖动、出口归属与 ASN、IPv4/IPv6 双栈、服务可达性，以及按需下载测速与 UDP 转发检测。

### 服务分流与可视化规则
- 独立「分流」工作区，内置常用 AI、影音、开发与社交服务目录，支持自定义分组排序、筛选与钉选首页。
- 支持通用与单配置两层个人规则、可视化 AND / OR / NOT 组合条件、广告拦截、远程 `.srs` / `.json` 规则集与按应用分流。
- 订阅支持更新通道选择（自动 / 仅代理 / 仅直连）、自定义 User-Agent、过滤套餐信息节点、正则排除与批量节点重命名。

### 活动观测与网络诊断
- 一站式「活动」中心整合 **连接 / DNS / 统计 / 日志** 四大视图：按应用或按流查看实时去向，支持一键将单条连接写入永久规则。
- 内置 DNS 解析记录观测与指定网站端到端诊断（分流走向、DNS 解析与实际连通性实测）。
- 支持按 Wi-Fi / 蜂窝网络自动切换分流与出站场景，开放 TUN 协议栈、MTU、IPv6、Fake-IP、加密 DNS 与本地 Hosts 配置。

---

## 协议与格式

| 类别 | 支持范围 |
| :--- | :--- |
| **代理协议** | Shadowsocks · VMess · VLESS（REALITY / Vision / HTTPUpgrade）· Trojan · Hysteria2（多端口跳跃）· TUIC · WireGuard · AnyTLS · SOCKS5 · HTTP(S) |
| **配置格式** | Clash / Mihomo YAML（含 `dialer-proxy`）· sing-box JSON（含 `endpoints` 与 `.srs` / `.json` 规则集）· Base64 订阅 · 标准分享链接 |
| **导入方式** | 订阅链接 · 扫码与相册识图 · 剪贴板 · 本地文件 · 系统分享 |

---

## 下载安装

- **直接下载**：前往 [GitHub Releases](https://github.com/wispway/wisp/releases/latest) 下载对应架构的安装包（主流手机选择 `arm64-v8a`，旧 32 位设备选 `armeabi-v7a`，模拟器选 `x86_64`），附带 `SHA256SUMS.txt` 供校验。
- **应用内更新**：已安装版本支持在「设置 → 关于 → 检查更新」直接获取新版并完成完整性与签名校验。

---

## 从源码构建

需要 **JDK 21** 与 **Android SDK 35**。

```bash
# 1. 下载并校验 sing-box libbox.aar
bash scripts/fetch-libbox.sh

# 2. 运行单元测试、静态检查并构建正式包（追加 -PwispAbiSplits 产出全架构分包）
./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleRelease
```

> Windows PowerShell 请使用 `.\gradlew.bat`。贡献方式请参阅 [CONTRIBUTING.md](CONTRIBUTING.md)，安全问题反馈请参阅 [SECURITY.md](SECURITY.md)。

---

## 致谢与许可

- 核心网络引擎基于 [SagerNet/sing-box](https://github.com/SagerNet/sing-box)。
- 本项目基于 [GNU General Public License v3.0](LICENSE) 开源。
