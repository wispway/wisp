# Wisp 开发入口 · v0.1.0

**从当前断点连续推进，完成 FR-01～16 并交付可安装的候选 APK。** 分阶段自测和提交，不等逐阶段确认。审计修复后用户真机验收，此前不发版、不打正式标签。

## 当前断点（交接时覆盖，不追加历史）

- **进度**：P1～P4 全部实现，已产出可安装的 MVP 候选 APK（测试签名）；**未做真机验收，未打 `v0.1.0` 标签**。已提交 Git（b832234，含实现与文档）。
- **关键入口**：`core/`（IR、解析、校验、编译与 9 项单测，含 CT-03～06 golden）；`app/corebridge/`（唯一引用 libbox：`CoreBridge`、`PlatformBridge`）；`app/data/`（`ProfileRepository`、`ResourceService`、`ProfileStore`、`SettingsStore`、`SettingsResolver`、`SpeedTester`、`LogStore`）；`app/service/`（`RunController` 状态机、`WispVpnService`、`ConnectionNotification`、`WispTileService`、`BootReceiver`）；`app/feature/`（home/profiles/proxy/connections/settings 页面）；`app/src/test/`（4 项逻辑单测）；`.github/workflows/ci.yml`；`scripts/fetch-libbox.sh`。
- **构建与验证结果**（命令均在仓库根目录，JDK 21）：
  - `./gradlew :core:test :app:testDebugUnitTest :app:assembleRelease` → BUILD SUCCESSFUL；`:core:test` 9 tests passed，`:app:testDebugUnitTest` 4 tests passed。
  - `./gradlew :app:lintDebug` → BUILD SUCCESSFUL，0 error / 26 warning（依赖版本提示等）。
  - 真实内核配置检查：sing-box 1.14.10 windows-amd64 `sing-box check -c` 对 RULE / GLOBAL / ALLOW 分应用 / 关闭 Fake-IP 四份编译配置连同规则文件全部 EXIT 0（CLI 与样例不入库）。
  - 候选 APK：`D://Code//Wisp//app//build//outputs//apk//release//app-release.apk`，35.7 MB（arm64-v8a，v2 测试签名 CN=Android Debug），SHA-256 `13f5a2ea73f3174fa07424fc3187e657aaef3f9e8699b881f8ea296b3369463b`；包名 `com.wisp.app`，versionName `0.1.0`/versionCode 1，targetSdk 35。
- **未测项与原因**：无真机/模拟器，AC-01～AC-12 全部未验证；内核服务启动、TUN 建立、VPN 授权、前台服务与通知、磁贴、开机入口、切网恢复、真实节点连通、测速结果、活动连接事件与 DNS 行为（README 已写 AC-09 检查方法）均仅完成编译与 CLI 配置检查，未在设备运行。`libbox` 单节点 URLTest 是否支持自定义测速地址需真机确认（设置页已注明范围）。
- **下一步第一件事**：按 PRD §5 在真机安装 `app-release.apk` 执行 AC-01～AC-12（先 AC-01/AC-03/AC-04 验证授权与连接，再 AC-09 DNS 方法），记录实测结果与问题；审计修复后重新出包，用户确认后才打 `v0.1.0` 标签。

## 按需读，不要每次通读仓库

先查 `git status --short --branch` 与 `git log -3 --oneline`，核对断点、相关代码和测试。保留无关改动。每个会话读 [ARCH §1](ARCH.md) 一次，再按标题、FR/CT 编号取当前任务相关段落。跨阶段只补读差异。

[PRD](PRD.md) 管行为与验收，[CONTRACT](CONTRACT.md) 管字段和运行语义，[ARCH](ARCH.md) 管工程职责与验证。只有变更选型时查 [DECISIONS](DECISIONS.md)。小的实现选择自行决定，规范有冲突就修对应原文，不另写一份。

| 阶段 | 阅读索引（按任务取段落） | 阶段结果 |
| --- | --- | --- |
| P1 内核连通 | PRD FR-10/11、NFR-01/07；ARCH §2/5；CONTRACT §1.4、§5、§6.1 | 能构建 APK，配置 CI。接通授权、前台服务、TUN、首页启停；真实内核接受测试配置，回填能力表。 |
| P2 配置管理 | PRD FR-01～04、16；ARCH §3；CONTRACT §1～3、§4.1～4.2、§7 | 三种来源可导入，单链接接上 P1。可管理多份配置、选节点、测速、导出还原，坏更新保留旧版。 |
| P3 策略分流 | PRD FR-05～09、§3.2；ARCH §2～3；CONTRACT §4、§6、§7.2 | 三种模式、策略组、规则、DNS、分应用全部接通。手选可恢复，实际编译结果通过内核检查。 |
| P4 日常使用 | PRD FR-10～16、§4～6；ARCH §4～5；CONTRACT §5～6 | 完成首页、通知、磁贴、开机与切网恢复、连接、日志、设置。逐项核对 16 个 FR，跑全量回归并出包。 |

## 交接与收尾

1. 每阶段补 CONTRACT §9 对应用例（诊断码查 §8），按 ARCH §5 测试和构建，修复失败。无可用设备时继续非设备项，标明未测；不把配置校验当联网成功，不用假实现代替正式功能。
2. 更新上方断点，十行左右写清 **完成到哪｜关键文件｜实际命令与结果｜未测项和原因｜下一步第一件事**。仅提交相关实现、测试和交接记录，再直接继续。中途必须停时也要标明未提交改动；新会话核对现场后续做，不重开项目。
3. P4 后将断点改成审计入口：代码提交、APK 绝对路径、签名类型与 SHA-256、构建和测试结果、已知问题与未测项。README 写明构建安装命令和 AC-09 的检查方法。无正式签名可用测试签名。交付候选包后停止，转入审计。
