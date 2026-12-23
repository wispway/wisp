# HANDOFF

## 现状

- **阶段**：P0 规格完成，待外部审计；**尚未写任何代码**（仓库内没有 Gradle/Android 工程文件）。
- **仓库**：`D:\Code\Wisp`，已 `git init`，基线提交 `docs: P0 specification baseline`（见 `git log`）。
- **许可证**：GPL-3.0，`LICENSE` 为 gnu.org 官方全文（35149 字节）。

## 交付清单

| 文件 | 作用 | 要点 |
| --- | --- | --- |
| `README.md` | 入口 | 定位、原则、目录规划、许可声明 |
| `docs/PRD.md` | 产品范围与验收 | 16 条 FR、12 条 AC、NFR 8 条、Non-goals、相对早期基线的裁剪记录（§3.2） |
| `docs/ARCH.md` | 架构与实现约束 | 技术栈、`:core`/`:app` 双模块、数据流、资源缓存、libbox 集成边界、测试策略、7 项风险 |
| `docs/CONTRACT.md` | 可审计的机器契约 | IR v1 字段表与完整示例、Clash/分享链接映射表、编译规则表、CoreBridge 接口、状态机、持久化与设置键、错误码表、变更控制与 CT-01~08 |
| `docs/DECISIONS.md` | ADR | D-01 ~ D-15（含 Proposed 两项：D-05 内核版本、D-15 git 身份） |
| `.gitignore` | 忽略规则 | `.local/`、Android/Gradle 产物、签名文件 |
| `LICENSE` | GPL-3.0 | 官方全文 |

## 待审计重点（请逐条给结论）

1. **MVP 边界**：早期口头基线中的 fallback/load-balance 策略组、规则命中测试、规则/策略组图形化编辑、订阅与规则集自动更新、多订阅合并、按 Wi-Fi/网络切换、配置版本历史、桌面小组件全部延期到 v0.2（PRD §3.2/§3.3、D-06）。是否接受这一"v0.1.0 = 首 MVP"的范围。
2. **IR 方案变更**：早期口头讨论说"内部 IR 直接用 sing-box JSON"；文档改为"自有 `WispConfig` v1 + `Compiler` 生成 sing-box JSON"（D-04）。理由：内核 schema 变动不污染用户数据、UI 与体检需要语义模型。是否接受该变更。
3. **"直连"语义**：直连 = 停止内核并断开 VPN，而非隧道内全 direct（D-07）。是否接受。
4. **验收清单**：AC-01 ~ AC-12 是否覆盖"稳定、非 demo 的 MVP"；是否存在不可测、歧义或互相矛盾的条目。
5. **libbox 未回填项**：CONTRACT §4 字段名与 §5.3 附录 A 留到 P1 第 1 天随锁定版本回填（D-05）。是否接受为"带期限的未决项"，还是要求 P0 就写死。
6. **指标合理性**：APK ≤ 50 MB、常驻内存 ≤ 300 MB、冷启动 ≤ 3 s、连接 ≤ 5 s、切网恢复 ≤ 3 s、日志 2000 行、连接 200 条。

## 已知缺口 / 未决

- 内核版本未锁定（D-05，P1 首日完成）。
- libbox 的具体 API 签名与 sing-box 配置字段名未写死（见上）。
- UI 视觉规范、页面线框、文案未定义——有意留给实现阶段，不进 P0 文档。
- 测试订阅与 golden 夹具未入库；P1 用脱敏样本制作并置于 `core/src/test/resources/golden/`；真实订阅只放 `.local/`（gitignored）。
- 仓库内 git 身份为占位（D-15：`wisp-dev <wisp@localhost>`，仅本仓库）。
- 行情/外部资源（GEO 资源 URL）的长期可用性未验证；失败降级路径已在契约中定义。

## 后续路线（审计通过后）

**P1（约 1 周，"能连通"闸门）**

1. 初始化 Gradle 工程：`:core`（纯 JVM）+ `:app`（Android），CI 产出 debug APK。
2. 锁定 libbox 版本，回填 CONTRACT 附录 A；实现 `CoreBridge` + `WispVpnService` 最小连通（TUN fd → 内核）。
3. `:core` 最小闭环：IR model + Clash 解析（常见字段）+ Compiler（rule/global）+ Validator + CT 夹具。
4. 真机：装包 → 导入测试订阅 → 选节点 → 连接 → `myip` 验证出口 → 断开恢复。
5. P1 闸门：AC-01、AC-03、AC-04 通过（12 条全量在 P2 结束验收）。

**P2（2–3 周，首 MVP）**

策略组（select/url-test）、规则与规则集资源、DNS 与 fake-ip、分应用、连接列表、日志、设置、通知与磁贴 → 跑全量 AC-01~12 → 冻结 `v0.1.0`（PRD §6）。

**P3+**：按 Backlog（PRD §3.3）逐项迭代，每轮 1–2 项，3–5 天一个发布节奏；P4（抓包/重写/MITM）需重新评估。

## 接续方式

新会话发送：

```text
读 D:\Code\Wisp\docs\HANDOFF.md、PRD.md、CONTRACT.md、DECISIONS.md，从 HANDOFF 的下一步开始。
```

## 变更记录

- 2026-12-23：P0 文档创建，基线提交。
