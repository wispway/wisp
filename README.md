# Wisp

个人自用的 Android 代理客户端，基于 sing-box。导入自己的订阅或一条分享链接即可选节点、连接；从策略组、活动连接和日志查看流量实际走向。

- **开发入口**：[交接](docs/HANDOFF.md) → [PRD §3.8](docs/PRD.md) → [CONTRACT §13](docs/CONTRACT.md)。v0.6.0 已交付审计候选，待真机验收。
- **v0.6.0**：审计候选（构建 9），测速明细直选默认代理、跨来源收藏与单次确认快选；连接页按应用查看实际出口、按需搜索筛选；整套 UI 信息层级与材质精修。安装包见交接。
- **v0.5.0**：审计候选（构建 8），全来源连通性测试、按来源查看和重试；修复取消、换网及测速进程回收，精简规则、配置和设置页。安装包见交接，待真机验收。
- **v0.4.0**：审计候选（构建 6），修复切网误重载、节点回切和临时例外竞态；首页「全局路由」点选模式。
- **v0.3.0**：本地审计修复标签 `v0.3.0`（构建 4），修复开关闪退、方案切换和智能分流。模拟器验证范围与未测项见 `git show v0.3.0:docs/HANDOFF.md`，不代表已用官方 UU 远程完成真机复验。
- **v0.2.0**：已通过用户真机验收，本地标签 `v0.2.0`。[功能与界面基准](docs/PRD.md) §3.3–3.4 · [浏览器离线预览](docs/preview/index.html)（示例数据，不是安装包）。
- **首版平台**：Android 8.0+（minSdk 26），仅 `arm64-v8a`，简体中文；最终验收机为一加 Ace 5（ColorOS / Android 15）。
- **本地优先**：自备节点，不经营网络服务；无账号、遥测或第三方统计。真实订阅和节点凭据只放本地，不提交仓库。

## v0.1.0 做到什么程度

1. **导得进**：Clash 订阅、分享链接、Wisp JSON；报告说明导入了什么、跳过了什么。更新失败保留上次可用配置。
2. **用得顺**：手选或自动优选节点，支持规则、全局、直连和分应用代理。重连记住手选结果，切换网络自动恢复。
3. **看得懂**：首页显示当前状态和速率，能查单条连接的策略与出口、关闭连接、过滤和导出日志。

首版包含全部 16 项需求。2026-12-24，单链接和单节点订阅主流程通过用户真机验收，已用本地标签 `v0.1.0` 保存基线。验收包使用测试签名，未对外发布。已测与未测范围见 [CONTRACT §5](docs/CONTRACT.md)。

## 从哪里开始

| 文档 | 解决的问题 |
| --- | --- |
| [HANDOFF](docs/HANDOFF.md) | 现在从哪一步做起，做到什么程度交付 |
| [PRD](docs/PRD.md) | 当前迭代、界面基准和旧版验收场景 |
| [ARCH](docs/ARCH.md) | 模块职责、Android 集成、数据流与自测 |
| [CONTRACT](docs/CONTRACT.md) | 字段、导入转换、路由与 DNS、状态机、错误码、回归用例 |
| [DECISIONS](docs/DECISIONS.md) | 已选方案、理由和需要实测确认的内核能力 |

代码结构：`app/` 放 Android 应用，`core/` 放可在 JVM 单测的转换逻辑，`.local/` 放不入库的本地测试资料。

## 构建与安装

要求：JDK 21、Android SDK（compileSdk/targetSdk 35）、Gradle Wrapper（仓库自带）。验收包仅打包 `arm64-v8a`。

```bash
# 1. 获取并校验固定版本的第三方预编译 AAR（sing-box/libbox 1.14.10，来源见 CONTRACT §5）
bash scripts/fetch-libbox.sh

# 2. 测试、检查并打包（release 使用测试签名，尚未正式发布）
./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleRelease

# 3. 安装到已开启 USB 调试的 arm64 设备
adb install -r app/build/outputs/apk/release/app-release.apk
```

Windows PowerShell 用 `.\gradlew.bat` 代替 `./gradlew`。CI 执行相同的单测和 lint，打包 `:app:assembleDebug`。x86_64 模拟器用 `./gradlew -PwispEmulator :app:assembleDebug`，该参数不改变 release 的 ABI。候选包为 Android Debug 证书 v2 测试签名；当前候选包与校验值见 [交接](docs/HANDOFF.md)。

## AC-09 系统 DNS 查询检查方法

用于真机验收「规则模式 + Fake-IP」与「关闭 Fake-IP」的 DNS 行为。前提：设备已连接 Wisp 规则模式，当前配置含可用的 `geosite-cn`（缺失时编译会告警 `W-COMPILE-002` 并取消该直连例外）；分应用不要选“仅代理所选”而漏掉 `com.android.shell`。

1. 记下原设置，临时关闭系统私人 DNS 和浏览器自带的加密 DNS，验完恢复。每次切换开关或网络后先清缓存：可开关一次飞行模式，或执行 `adb shell cmd netd resolver flushdefaultif`（部分 ROM 不支持则以飞行模式为准）。
2. 在电脑执行（`ping` 由 `com.android.shell` 发起，其 DNS 查询经系统解析器进入 Wisp 的 TUN DNS；不要用 `ping` 目标 IP 的方式绕过 DNS）：
   ```bash
   # 命中 geosite-cn 的域名：A 应为真实地址（直连真实解析）
   adb shell ping -c 1 -W 3 www.baidu.com
   # 未命中的域名且 Fake-IP 开启：括号中的 A 应位于 198.18.0.0/15
   adb shell ping -c 1 -W 3 example.com
   # AAAA 应返回真实 IPv6；若不支持 -6 则改用 ping6
   adb shell ping -6 -c 1 -W 3 example.com
   ```
   读取第一行的解析地址，不以 ICMP 是否收到回复判断 DNS。AAAA 需选有 IPv6 记录的目标；`unknown host` 不能证明解析成功，改用其他已知双栈目标复测，无法确认则记未验证。
3. 在 Wisp「设置 → DNS」把 Fake-IP 设为“关闭”，点击“保存 DNS 设置”，确认“当前生效”已变化（未生效则断开重连），重复清缓存与 `adb shell ping -c 1 -W 3 example.com`：此时 A 应为真实地址（不在 198.18.0.0/15）。
4. 两种设置下分别打开测试网页应可访问；节点地址使用域名（非字面 IP）时应能在关闭/开启 Fake-IP 后冷启动连接。未命中的域名在 Fake-IP 开启时若仍拿到真实 A，先确认私人 DNS 已关闭、缓存已清且连接处于规则模式，再查看日志页的 DNS/规则告警。

交接与验收步骤见 [docs/HANDOFF.md](docs/HANDOFF.md)，能力核对证据见 [docs/CONTRACT.md](docs/CONTRACT.md) §5。

## 许可

[GPL-3.0](LICENSE)。分发安装包时提供对应版本的完整源码、依赖版本和构建说明。
