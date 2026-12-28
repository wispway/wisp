<div align="center">

<img src="docs/assets/wisp-logo.svg" width="84" height="84" alt="Wisp Logo" />

<h1>Wisp</h1>

<p><strong>轻盈、克制的多端网络引擎</strong></p>

<p>原生覆盖 Windows 桌面与 Android 移动设备，基于 <code>sing-box</code> 1.14 内核</p>

<p>
  <a href="https://wispway.github.io/wisp/">
    <img src="https://img.shields.io/badge/Website-wispway.github.io-0062FF?style=flat-square" alt="Website" />
  </a>
  <a href="https://github.com/wispway/wisp/releases/latest">
    <img src="https://img.shields.io/github/v/release/wispway/wisp?style=flat-square&color=0062FF&label=Release" alt="Release" />
  </a>
  <a href="https://github.com/wispway/wisp/actions/workflows/ci.yml">
    <img src="https://img.shields.io/github/actions/workflow/status/wispway/wisp/ci.yml?branch=main&style=flat-square&label=CI" alt="CI" />
  </a>
  <img src="https://img.shields.io/badge/Windows-10%2F11-111827?style=flat-square" alt="Windows 10/11" />
  <img src="https://img.shields.io/badge/Android-8.0%2B-111827?style=flat-square" alt="Android 8.0+" />
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-GPL--3.0-0062FF?style=flat-square" alt="GPL-3.0" />
  </a>
</p>

<p>
  <a href="#核心能力">核心能力</a> &nbsp;·&nbsp;
  <a href="#协议与格式">协议与格式</a> &nbsp;·&nbsp;
  <a href="#下载安装">下载安装</a> &nbsp;·&nbsp;
  <a href="#自建云同步">自建云同步</a> &nbsp;·&nbsp;
  <a href="#从源码构建">从源码构建</a> &nbsp;·&nbsp;
  <a href="CHANGELOG.md">更新日志</a>
</p>

</div>

---

## 为什么选择 Wisp

**Wisp** 是一款面向日常主力使用与进阶分流调优的开源多端代理客户端。Windows 与 Android 共享同一套路由与加密核心，在两端呈现一致、清晰、低开销的原生体验。

- **多端原生手感**：Windows 原生圆角与常驻零延迟托盘、Android 贴底实心导航与可编排概览，均支持浅色 / 深色与四套强调色、简体中文与 English 实时切换。
- **本机优先，零遥测**：不内置任何节点或广告；所有订阅、规则与流量统计默认保存在本地设备，按需才启用加密同步。
- **配置变更零中断**：调整规则、DNS、策略组或分流方案时自动校验与平滑热重载，异常自动回滚，不断开当前连接。

---

## 核心能力

### 1. 清晰可控的概览与切换
- **一屏掌控**：主状态区直显当前出口、延迟、上下行实时速率与波形；一键切换智能分流 / 全局代理 / 直连模式、系统代理与 TUN 虚拟网卡。
- **订阅与连通性**：自动识别订阅剩余流量与到期天数；内置 Google、GitHub、OpenAI、YouTube 等一键连通性测速。
- **桌面专属效率**：常驻托盘面板/菜单双样式、Windows 原生全局快捷键、按 Wi-Fi / 有线网络自动切换分流模式、规则命中测试器、订阅局部覆写、一键复制终端代理命令、TUN 一键管理员提权重启、开机自启与定时更新订阅。

### 2. 代理选路、自定义策略组与链式代理
- 支持按地区快筛、按延迟排序、隐藏超时节点与节点综合检测（延迟抖动、双栈出口、UDP 与下载测速）。
- 支持跨订阅聚合创建自定义策略组（智能优选 / 延迟优选 / 故障转移 / 手动固定）以及两跳链式代理（前置中转 → 最终落地）。

### 3. 服务分流与精细化规则
- 内置常用 AI、影音、开发与社交服务目录，支持按需隐藏、拖动排序与钉选首页。
- 支持通用与单配置个人规则、可视化 AND / OR / NOT 组合条件、广告拦截、远程 `.srs` / `.json` 规则集、Android 按应用分流与 Windows 按进程一键分流。

### 4. 全链路活动观测与诊断
- 整合实时连接、DNS 解析日志、按应用/域名流量排行与网站端到端诊断；点击任意进程或域名即可一键生成直连或代理规则。

### 5. 零知识云同步与离线加密备份
- **离线快照（`.wisp`）**：使用本机口令以 AES-256-GCM 加密导出规则与订阅配置，随时离线迁移或恢复。
- **自建云同步**：支持跨设备静默同步分流规则、策略组、场景与端到端加密配置库（口令仅在本机使用，服务端无法解密）。

---

## 协议与格式

| 类别 | 支持范围 |
| :--- | :--- |
| **代理协议** | VLESS（REALITY / Vision / HTTPUpgrade）、Hysteria2（多端口跳跃）、WireGuard、Trojan、AnyTLS、TUIC、VMess、Shadowsocks、SOCKS5、HTTP(S) |
| **配置格式** | Clash / Mihomo YAML（含 `dialer-proxy`）、sing-box JSON（含 `endpoints` 与 `.srs` / `.json` 规则集）、Base64 订阅、标准分享链接 |
| **导入方式** | 订阅链接、批量订阅导入、手动粘贴、本地文件、扫码与相册识图（Android） |

---

## 下载安装

访问 [官网](https://wispway.github.io/wisp/) 或 [GitHub Releases](https://github.com/wispway/wisp/releases/latest) 获取最新版本：

| 平台 | 推荐安装包 | 说明 |
| :--- | :--- | :--- |
| **Windows 10 / 11 (x64)** | `Wisp-*-windows-x64-setup.exe` / `*-portable.zip` | 提供支持简体中文 / English 自动适配的标准安装版与解压即用的绿色便携版，内置 `sing-box` 内核 |
| **Android 8.0+** | `Wisp-arm64-v8a-release.apk` | 主流设备选 `arm64-v8a`（另提供 `armeabi-v7a`、`x86_64` 分包） |

所有发行包均附带 `SHA256SUMS.txt` 校验文件；双端均支持在「设置 → 关于 → 检查更新」完成校验并直接升级。

---

## 自建云同步

`server/` 提供轻量的 Go + PostgreSQL 单容器云同步服务与内置 Web 管理后台（支持邮箱与 GitHub / Google OAuth 登录、邀请码控制、用户与设备管理、服务公告、版本分发及 Nginx Proxy Manager 直接反代）：

```bash
git clone https://github.com/wispway/wisp.git
cd wisp/server && cp .env.example .env
# 在 .env 中填写 POSTGRES_PASSWORD、WISP_JWT_SECRET（32位以上）与初始管理员配置
docker compose up -d --build
```

接口说明详见 [docs/api/cloud-sync-api.md](docs/api/cloud-sync-api.md)。

---

## 从源码构建

需要 **JDK 21**；构建 Android 需 **Android SDK 35**，构建服务端需 **Go 1.24+**。

```bash
# 下载并校验 Android 所需的 sing-box libbox.aar
bash scripts/fetch-libbox.sh

# 运行共享核心、桌面端与 Android 单元测试
./gradlew :core:test :desktop:test :app:testDebugUnitTest

# 构建 Windows 安装包 / 便携版 与 Android 正式包
./gradlew :desktop:packageMsi :desktop:createDistributable :app:assembleRelease
```

> Windows PowerShell 请使用 `.\gradlew.bat`。贡献指南见 [CONTRIBUTING.md](CONTRIBUTING.md)，安全问题反馈见 [SECURITY.md](SECURITY.md)。

---

## 致谢与许可

- 核心网络引擎基于 [SagerNet/sing-box](https://github.com/SagerNet/sing-box)。
- 本项目遵循 [GNU General Public License v3.0](LICENSE) 开源协议。
