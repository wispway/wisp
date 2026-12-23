# Wisp ARCH（架构设计）

| 字段 | 值 |
| --- | --- |
| 文档版本 | 1.0（P0 冻结稿，待审计） |
| 日期 | 2026-12-23 |

---

## 1. 技术栈

| 层 | 选择 | 说明 |
| --- | --- | --- |
| 语言 / UI | Kotlin 2.x + Jetpack Compose + Material 3 | 原生 Android；不引入跨端 UI 框架（D-03） |
| 状态与异步 | ViewModel + StateFlow；Coroutines | 单向数据流（UDF） |
| 序列化 | kotlinx.serialization（JSON） | IR 与持久化统一 JSON |
| 网络（仅订阅/资源下载） | OkHttp | 拉取订阅、GEO/GEOSITE/RULE-SET 资源 |
| YAML | SnakeYAML | Clash YAML 解析 |
| 键值设置 | DataStore Preferences | 存放设置项 |
| 代理内核 | sing-box `libbox`（官方 gomobile 库，Android AAR） | GPL-3.0；版本 P1 首日锁定（D-05） |
| 测试 | kotlin.test/JUnit4（`:core` 纯 JVM）+ golden 夹具；真机手测验收 | 见 §10 |

## 2. 模块与依赖方向

```
D:\Code\Wisp\
  app/     Android 应用（:app）
  core/    纯 JVM 库（:core），不依赖 Android
  docs/    本文档所在
```

**依赖方向：`app → core`；`core` 不得依赖任何 Android API 或 libbox。**

### `:core`（纯 JVM，全部可单测）

| 包 | 职责 |
| --- | --- |
| `model` | IR 数据模型：`WispConfig`、`Node`、`Group`、`Rule`、`RuleSet`、`DnsConfig`、`ImportReport` 等（schema 见 CONTRACT §1） |
| `parse` | `ClashYamlParser`、`ShareLinkParser`、`WispJsonParser`（CONTRACT §3） |
| `convert` | 类型归一化与降级规则（如策略组类型降级、规则类型不支持告警） |
| `validate` | `Validator`：ID 引用、无环、MATCH 末位、成员存在性等（CONTRACT §1.6） |
| `compile` | `Compiler`（IR + Mode + 设置 → sing-box JSON）、`RuleSetCompiler`（资源 → 本地 rule_set 文件）、`DnsCompiler`、`CompileReport`（CONTRACT §4） |
| `resources` | GEO/GEOSITE 资源 URL 模板、默认 DNS/测速常量、内置最小规则模板 |

### `:app`（Android 壳）

| 包 | 职责 |
| --- | --- |
| `ui/` | Compose 页面：Home、Profiles/Import、Nodes、Policy（策略组/规则只读查看）、Connections、Logs、Settings |
| `vm/` | ViewModel 与 UiState；只调用 `core` 与 `CoreBridge` / 仓库接口 |
| `service/` | `WispVpnService`（VpnService + 前台通知）、Quick Settings Tile、`BootReceiver` |
| `corebridge/` | `CoreBridge`：**唯一**出现 `libbox.*` 类型的包；实现 CONTRACT §5 接口 |
| `data/` | `ProfileStore`（Profile/IR 文件）、`SettingsStore`（DataStore）、`LogRepository`、`ResourceCache` |

## 3. 分层与边界

```
UI (Compose)  ──  ViewModel / StateFlow
                     │
             ┌───────┴────────┐
        ProfileStore      CoreBridge（libbox 封装）
        SettingsStore          │          ▲
        ResourceCache      VpnService ────┘（建 TUN、传 fd、通知/磁贴）
             │
          :core（IR / parse / validate / compile）纯 JVM
```

**硬规则**

1. 共享业务逻辑（解析、校验、编译、IR）全部在 `:core`，`:app` 不含协议/规则/配置转换代码。
2. `:app` 中出现 `libbox` 包名的文件只能位于 `corebridge/`；其余层通过 `CoreBridge` 接口交互。
3. IR 只能经 `:core` 的模型定义与编解码；`ui` 不直接拼 sing-box JSON。
4. 平台差异（分应用、通知、磁贴、保活）只存在于 `:app`。

## 4. 数据流

### 4.1 导入 / 更新 Profile

1. 输入来源（URL / 本地文件 / 粘贴文本 / 分享链接文本）→ 取得原始文本。
2. `ResourceCache` 拉取并缓存规则资源（见 §5.2）：RULE-SET provider、GEOIP/GEOSITE `.srs`。
3. `parse` 识别格式 → `convert` 降级 → 得到 `WispConfig`（IR v1）+ 警告列表。
4. `validate` 校验；错误分两类：可继续（降级为警告）/ 不可继续（阻止导入并给出错误码）。
5. `ProfileStore` 落盘 `profiles/<profile_id>.json`；导入结束返回 `ImportReport` 给 UI 展示。

### 4.2 连接 / 断连（状态机见 CONTRACT §6）

1. 用户开启连接（首页开关 / 磁贴 / 开机广播）。
2. `WispVpnService` 进入前台（常驻通知），读取当前 Profile + 设置 + 模式。
3. `:core` 的 `Compiler` 编译：`WispConfig + Mode + RuntimeSettings → sing-box JSON`，并把需要的 rule_set 源文件写入 `filesDir/work/`。
4. `CoreBridge.start(configJson, workDir)`：libbox 启动；同时 `VpnService.Builder` 建立 TUN（地址、路由、MTU、分应用白名单/黑名单、排除 Wisp 自身），将 TUN fd 交给 libbox 平台接口。
5. 内核把状态、流量、连接事件、日志通过 `CoreBridge` 的回调/Flow 回传；UI 订阅这些 Flow。
6. 断开：`CoreBridge.stop()` → 关闭 TUN 与通知 → 状态回到未连接。

### 4.3 模式切换

- 规则 ⇄ 全局：已连接 → 重新编译（仅 `route.final` / 规则集不同）+ 重启内核（不重建通知）；未连接无事发生。
- → 直连：停止内核并断开 VPN。
- 直连 → 规则/全局：若"切模式自动重连"开启则走 4.2 连接流程。

### 4.4 测速

- `CoreBridge.urlTest(targetTag, timeoutMs)`：对单节点或策略组成员发起 HTTP 测速并返回 ms 或失败；并发上限 4，不阻塞 UI。
- 存储：延迟仅保存在内存（按节点 ID），不做持久化。

### 4.5 连接列表 / 日志 / 流量

- 连接事件流：连接建立/关闭/更新 → 聚合为活动连接列表（上限 200）。
- 流量：内核上报总上/下行字节 → 计算实时速率（1 s 窗口）。
- 日志：内核日志接口 → `LogRepository` 环形缓冲（2000 行）→ 日志页；导出写文件后走系统分享面板。

## 5. IR 与编译设计

### 5.1 为什么是"自有 IR + 编译"

- IR（`WispConfig`）是 Wisp 的稳定内部模型：节点、策略组、规则、规则集、DNS，独立于 sing-box 配置格式；UI、体检报告、导入导出都只依赖 IR。
- sing-box JSON 属于"每次连接生成的运行时产物"，写入 `filesDir/work/`，不持久化、不对外导出。
- 优点：sing-box 配置字段变更不污染用户数据；降级/校验逻辑独立可测；导出文件跨内核版本可复用。

### 5.2 规则资源缓存

- `ResourceCache` 目录：`filesDir/rule_cache/`，文件名 = `sha1(url)` + 扩展名。
- GEO 资源 URL 模板（内置常量，可审计）：
  - `geosite,<code>` → `https://raw.githubusercontent.com/SagerNet/sing-geosite/rule-set/geosite-<code>.srs`
  - `geoip,<code>` → `https://raw.githubusercontent.com/SagerNet/sing-geoip/rule-set/geoip-<code>.srs`
- RULE-SET provider：Clash 格式文本（YAML/文本，behavior=domain/ipcidr/classical）在导入/更新时拉取并**编译为 sing-box 本地 rule_set 源文件**（JSON），存 `filesDir/rule_cache/<id>.json`。
- 下载失败/超时（默认 8 s）：该资源标记缺失，相关规则在编译时跳过并在 `CompileReport` / 体检报告中给出警告；不阻断导入与连接（FR-07、FR-09）。
- 缓存无自动刷新（刷新随"更新 Profile"或手动重新导入触发；定时自动更新属于 B-04）。

### 5.3 编译输出（详见 CONTRACT §4）

- outbound：每节点一个，tag = 节点 ID；每个策略组一个 `selector` 或 `urltest`，tag = 策略组 ID；内置 `direct`。
- 规则：IR 规则按顺序映射为 `route.rules`；`MATCH` 映射为 `route.final`。
- 模式：规则 = 编译全部规则；全局 = `route.rules` 为空，`route.final` = MATCH 目标组。
- DNS：见 CONTRACT §4.4；Inbound：`tun`（auto_route）。

## 6. 内核集成（libbox）

- 版本策略：`gradle/libs.versions.toml` 记录 libbox 版本，升级需在 DECISIONS 新增 ADR。P1 首日把锁定版本的 libbox 实际 API 映射回填到 CONTRACT 附录 A。
- 边界：所有 `libbox` 调用集中在 `corebridge/`；对外只暴露 `CoreBridge` 的领域接口（start/stop/state/connections/logs/traffic/urlTest）与错误码。
- TUN：由 `WispVpnService` 用 `VpnService.Builder` 建立，`addDisallowedApplication(packageName)` 排除自身，按 FR-08 配置 allow/disallow；MTU 与路由按 libbox 平台接口要求设置。libbox 通过平台接口取得 TUN fd 并处理出站 socket 的 `protect()`。
- 生命周期：`WispVpnService` 与内核同生共死；`onRevoke`（用户/系统在系统设置里撤销 VPN）与 `onDestroy` 必须停内核、清状态。崩溃/被强停时依赖系统回收 TUN；应用重开后状态为未连接。
- 日志与连接：内核产生的事件在 `CoreBridge` 内转换为 `Flow<CoreEvent>`；UI 不直接持有 libbox 对象。

## 7. 数据持久化（详见 CONTRACT §7）

| 位置 | 内容 |
| --- | --- |
| `filesDir/profiles/<id>.json` | 单个 Profile（IR + 元数据 + 原始来源摘要），明文，仅应用私有目录 |
| `filesDir/profiles/index.json` | Profile 列表与当前激活 ID |
| `filesDir/rule_cache/` | 规则资源缓存（见 §5.2） |
| `filesDir/work/` | 运行时编译产物（sing-box JSON、rule_set 源文件），每次连接覆盖 |
| `filesDir/exports/` | 用户触发的导出（IR/日志），导出后可清理 |
| DataStore Preferences | 设置项：mode、per_app_mode、app_lists、dns_direct、dns_remote、fake_ip、boot_connect、auto_reconnect、speedtest_url、log_level |

## 8. 错误处理与降级

- **导入期**：不支持的字段/类型 → `ImportReport.warnings`（不失败）；格式不可解析或 IR 版本过高 → 错误码并终止导入。
- **校验期**：结构性错误（无节点、无 MATCH、循环引用、目标不存在）→ `E-VALIDATE-*`，阻止连接并指明位置。
- **连接期**：`E-CORE-*` / TUN 失败 → 状态转错误，首页显示可读原因，保留 Profile 不被破坏。
- **资源期**：下载失败 → 警告 + 跳过规则 → 连接仍可成功（除非编译后无任何节点/策略组）。
- 任何层不得静默吞错：所有降级都必须在体检报告/日志/UI 三处之一可见。

## 9. 安全与隐私

- 无遥测、无账号、无第三方 SDK；`allowBackup=false`。
- 订阅 URL 在 UI 中默认打码（显示协议 + 域名，隐藏路径与参数）；日志中不打印订阅 URL 完整值。
- IR、节点凭据仅存应用私有目录（明文，依赖 Android 应用沙箱；文档明示此取舍，见 D-09）。
- 日志导出前提示"可能包含域名与节点地址"；分享面板由用户自行选择目标。

## 10. 测试策略

| 层 | 方式 | 何时跑 |
| --- | --- | --- |
| `:core` 解析/转换/校验/编译 | JVM 单测 + golden 夹具（输入 Clash/links → 期望 IR；IR → 期望 sing-box JSON 片段） | 每次提交；CI |
| 设置/仓库 | JVM 单测（临时目录） | 每次提交；CI |
| 端到端连通 | 本机运行 sing-box 测试服务端（PC）+ Android 模拟器经 `10.0.2.2` 连接；验证"连上 → 访问探测地址 → 断开" | P1 起，`scripts/e2e` 手动/CI 可选 |
| 真机验收 | AC-01 ~ AC-12 手工清单（PRD §5） | 里程碑与每次冻结前 |

- 真机不作为 CI 依赖；验收证据（截图/操作记录）由验收人确认后写入 HANDOFF。

## 11. 风险与缓解

| 风险 | 影响 | 缓解 |
| --- | --- | --- |
| libbox API 随版本变动、不同步 | P1 集成失败/返工 | 锁定版本；`corebridge` 单点隔离；P1 首日回填 CONTRACT 附录 A 并冻结 |
| Clash 订阅字段长尾 | 体检报告全是警告、体验差 | MVP 覆盖常见字段；全部降级规则入 CONTRACT §3；用真实订阅做回归夹具 |
| GEO/GEOSITE 资源依赖外网 | 首次导入/更新失败导致规则缺失 | 缓存复用；失败降级跳过；`geosite-cn` 缺失自动退回全量远程 DNS |
| ColorOS 后台策略 | 息屏/切网后断开 | 前台服务 + 引导关闭电池优化 + 自启动说明；AC-12 验证；深度适配放 B-09 |
| 包体超 50 MB | 不满足 NFR-03 | 仅 arm64-v8a、开启 R8、资源仅必要文件；P1 实测后决定是否调整上限（写 DECISIONS） |
| 同一账号/多端同时测速/下载被风控 | 导入失败 | 超时、重试一次、缓存；错误进报告 |
| 团队仅 1 人 + AI | 返工 | 契约先行；`:core` 纯 JVM 单测；每阶段冻结 tag |
