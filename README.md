# Wisp

Wisp 是一个面向个人用户的 Android 代理客户端：基于 sing-box 内核，提供订阅导入、规则分流、策略组、实时连接与日志观测。

- **状态**：P0 规格阶段（尚未开始编码）
- **许可证**：GPL-3.0（全文见 [LICENSE](LICENSE)）
- **平台**：Android 8.0+（minSdk 26），首期仅 arm64-v8a

## 文档

| 文档 | 内容 |
| --- | --- |
| [docs/PRD.md](docs/PRD.md) | 产品范围、MVP 定义、12 条验收清单、非目标 |
| [docs/ARCH.md](docs/ARCH.md) | 技术栈、模块划分、数据流、测试策略、风险 |
| [docs/CONTRACT.md](docs/CONTRACT.md) | IR schema、导入/编译/内核桥/状态机/持久化/错误码契约 |
| [docs/DECISIONS.md](docs/DECISIONS.md) | 决策记录（ADR），每条一行理由 |
| [docs/HANDOFF.md](docs/HANDOFF.md) | 当前进度、下一步、待审计确认点 |

## 原则

- **只做客户端**：不内置任何节点、订阅或代理服务，不运营任何网络服务。
- **本地优先**：无账号、无遥测、无第三方统计或崩溃上报 SDK；`allowBackup=false`。
- **MVP 只删不加**：MVP 池冻结，新增想法一律进 Backlog；12 条验收清单全过即冻结 `v0.1.0`。

## 目录（规划）

```
app/        Android 应用（Kotlin + Jetpack Compose）
core/       纯 JVM 模块：IR 模型、解析器、编译器、校验（可单测）
docs/       P0 文档
.local/     本地测试资料（订阅链接、测试节点等，已 gitignore，不入库）
```

## 许可与合规

本项目以 GPL-3.0 发布，分发安装包时须同时提供对应版本的完整源码。请仅将 Wisp 用于合法合规的网络用途；使用何种网络服务由使用者自行负责。
