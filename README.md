<div align="center">

<h1>Wisp</h1>

<p><strong>清晰、可控的现代 Android 网络代理客户端</strong></p>

<p>基于 <code>sing-box</code> 1.14 内核 · 原生 Kotlin &amp; Jetpack Compose · 兼顾日常省心自动化与进阶网络掌控</p>

<p>
  <a href="https://github.com/wispway/wisp/releases/latest">
    <img src="https://img.shields.io/github/v/release/wispway/wisp?style=flat-square&color=007AFF&label=Release" alt="Latest Release" />
  </a>
  <img src="https://img.shields.io/badge/Android-8.0%2B%20(ARM64)-30D158?style=flat-square" alt="Android 8.0+ ARM64" />
  <img src="https://img.shields.io/badge/Core-sing--box%201.14.10-1C1C1E?style=flat-square" alt="sing-box 1.14.10" />
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-GPL--3.0-007AFF?style=flat-square" alt="License GPL-3.0" />
  </a>
</p>

<p>
  <a href="#核心能力">核心能力</a> ·
  <a href="#界面预览">界面预览</a> ·
  <a href="#下载与更新">下载与更新</a> ·
  <a href="#协议与配置支持">协议支持</a> ·
  <a href="#从源码构建">从源码构建</a>
</p>

</div>

---

## 简介

**Wisp** 是一款面向日常主力使用与进阶网络调优的开源 Android 代理客户端，底层采用 `sing-box`（`libbox`），界面以原生 Jetpack Compose 构建，在保持低耗电与稳定长连的同时，把「看得懂当前连接、改得了单应用分流、切网自动省心」做成开箱即用的体验。

- **本机优先，零遥测**：不内置任何节点、账号或广告，不收集也不上传用户配置、凭据与流量历史。
- **高阶空间质感**：浅色冰蓝冷灰与纯 OLED 深黑分层，液态玻璃克制用于悬浮导航、状态胶囊与浮层，信息清晰不杂乱。
- **确定性内核编译**：所有规则、DNS、策略组与场景在纯 JVM 核心层（`:core`）确定性编译，修改前先校验、失败自动回滚不中断现网。

---

## 界面预览

<div align="center">
<table>
  <tr>
    <td align="center"><img src="docs/assets/home-light.png" width="210" alt="首页浅色" /><br /><sub><b>首页 · 蓄力滑动启动（浅色）</b></sub></td>
    <td align="center"><img src="docs/assets/home-dark.png" width="210" alt="首页深色" /><br /><sub><b>首页 · 纯 OLED 深色与上次会话</b></sub></td>
    <td align="center"><img src="docs/assets/proxy-dark.png" width="210" alt="策略组原位展开" /><br /><sub><b>代理 · 双列策略组原位展开</b></sub></td>
    <td align="center"><img src="docs/assets/nodes-light.png" width="210" alt="节点地区筛选" /><br /><sub><b>代理 · 地区快筛与双列节点磁贴</b></sub></td>
  </tr>
</table>
</div>

---

## 核心能力

| 模块 | 能力说明 |
| :--- | :--- |
| **网络场景自动化** | 按指定 Wi-Fi（SSID）、任意 Wi-Fi（零权限兜底）、移动数据与其他网络自动切换分流方案、路由模式、默认线路、场景应用例外与局域网共享；支持手动临时覆盖、离开网络自动恢复及节点改名参数指纹保活 |
| **实时连接与专项排查** | 按应用/按连接实时查看活动流、命中规则中文解释与批量断开；提供纯内存「应用专项排查」，短时汇总目标分布、就地调分流并对比调整前后出口，关闭即清空 |
| **按应用流量分析** | 今日 / 本周 / 本月周期统计，双色展示代理与直连占比及应用排行；系统进程与息屏区间差额诚实归入未归属流量，不猜测不虚报，磁盘仅存汇总字节不留域名 |
| **多层次个人分流** | 支持智能分流、通用与单配置两层个人规则、广告拦截、自定义远程规则集，以及 **15 分钟 / 1 小时 / 本次连接** 的临时应用策略（到期自动恢复，支持一键转永久） |
| **专业网络工具** | 局域网 HTTP / SOCKS5 混合代理共享（支持场景自动开关）、原生 `sing-box` 本地 Host 映射、国内外加密 DNS（DoH）一键预设、按需公网出口 IP 与地区查询 |
| **系统级快捷体验** | 小/中尺寸磨砂玻璃桌面小组件、桌面图标长按 4 项动态快捷操作、通知栏与快捷磁贴控制、5 / 15 / 30 分钟定时暂停与到期自动恢复 |
| **订阅与策略迁移** | 支持扫码、相册识图、订阅链接、剪贴板、本地文件与系统分享统一导入；单节点生成分享链接与二维码；独立个人策略导出与智能冲突检查恢复 |

---

## 协议与配置支持

- **代理协议**：Shadowsocks · VMess · VLESS（含 REALITY / Vision）· Trojan · Hysteria2 · TUIC · WireGuard · SOCKS · HTTP
- **配置格式**：Clash / Clash Meta YAML · sing-box JSON · Base64 订阅 · 标准单节点分享链接
- **策略组模式**：手动选择（`select`）· 自动测速优选（`url-test`）· 故障转移与自动恢复

---

## 下载与更新

- **直接安装**：前往 [GitHub Releases](https://github.com/wispway/wisp/releases/latest) 下载最新的 `arm64-v8a` 正式签名安装包（支持 Android 8.0+）。
- **应用内云更新**：已安装正式签名版的用户可在 App 内进入 **「设置 → 关于 → 检查更新」**，直接获取最新版本更新日志，下载后自动校验 **SHA-256 哈希与同证书签名** 并拉起系统无缝覆盖升级。
- **签名一致性**：正式包采用 APK Signature Scheme v2 + v3 固定证书签名，同签名版本覆盖安装保留全部本地配置与个人策略。

---

## 项目架构

```text
Wisp
├── core/          纯 JVM 核心层：配置解析、规范化、策略引擎、规则查询与 sing-box 确定性编译器
├── app/           Android 客户端：Jetpack Compose 界面、libbox 桥接、VPN 生命周期、网络场景、小组件与云更新
├── scripts/       固定版本 libbox.aar 获取与校验脚本
└── docs/          产品规格、验收契约、工程约定与发布指南
```

更多工程文档见 [交接与验收记录](docs/HANDOFF.md) · [正式发布与签名指南](docs/RELEASE.md) · [需求文档](docs/PRD.md) · [工程约定](docs/ARCH.md)。

---

## 从源码构建

构建环境要求 **JDK 21**、**Android SDK（compileSdk / targetSdk 35）** 以及仓库自带的 Gradle Wrapper。

```bash
# 1. 拉取并校验固定版本的 libbox.aar（sing-box 1.14.10）
bash scripts/fetch-libbox.sh

# 2. 运行全部单元测试、Lint 检查并构建正式签名 Release 包
#    （需已配置 keystore.properties 或 WISP_* 签名环境变量）
./gradlew -PwispRequireReleaseSigning :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleRelease
```

- Windows PowerShell 请将 `./gradlew` 替换为 `.\gradlew.bat`。
- 本地无正式签名密钥库时，去掉 `-PwispRequireReleaseSigning` 即可使用本地签名构建；调试 x86_64 模拟器请使用 `-PwispEmulator :app:assembleDebug`（不影响正式包仅保留 `arm64-v8a`）。

---

## 致谢与开源许可

- 核心网络引擎基于 [SagerNet/sing-box](https://github.com/SagerNet/sing-box) 构建，感谢上游开源社区的持续贡献。
- 本项目以 **[GNU General Public License v3.0](LICENSE)** 开源发布。分发二进制安装包时请遵守 GPL-3.0 协议并同步提供对应源码与构建说明。
