# Wisp · 交接

**v0.7.0 · 构建 12**｜代码 `cc510ca`，本地审计和回归通过，待 ARM64 真机验收。需求与验收见 [PRD §3.9](PRD.md) 和 [契约 §14](CONTRACT.md)。

## 安装

- 本机安装包：`.local/candidates/Wisp-0.7.0-cc510ca-arm64-v8a.apk`（38,320,672 字节，不入库）。`com.wisp.app`，Android 8.0+，仅 `arm64-v8a`。
- APK SHA-256：`f71df6671bd2db71fdc196fb9bb278ad679b2264cfa1c165b9a08401be3a7ff5`。
- v2 测试签名，证书 SHA-256：`2661cd01fa0b0e794c776f682b5d271d995a117a6edc7a0932d9f4bd078d5c26`。已核对与构建 10、11 相同，直接覆盖安装，不必卸载或使用 ADB。

## 本轮修复

- 改分流后只用新请求核对实际出口。旧连接和重复上报的已结束连接不能作为新证据；同名节点按标识区分，未知不算第二个出口，指定组不凭成员关系推断命中。
- 应用分流保存与运行状态切换串行，核对来源和目标，运行中规则模式重载成功再写入。失败回退不覆盖其他应用的修改。
- 从「全部应用」排除一个应用时不启用旧排除名单；「仅代理」不能移除最后一个有效应用。重载失败不报成功。
- 搜索与出口筛选匹配同一条连接。从详情点「只看此应用」直接返回筛选列表；合并重复的等待提示。

## 验证记录

JDK 21、SDK 35，执行：

```powershell
.\gradlew.bat --offline --no-daemon --max-workers=4 -PwispEmulator :core:clean :app:clean :core:test :app:testDebugUnitTest :app:assembleDebug :app:lintDebug :app:assembleRelease
```

- core 65 + app 252 = 317 项单测通过，零跳过。本次新增 12 项，其中 6 项先在构建 11 复现失败。Lint 0 错误，保留原有 `OldTargetApi`、`ChromeOsAbiSupport` 两条警告。已核验 release 包名、版本、架构及签名。
- Android 14 x86_64 模拟器从 debug 构建 11 覆盖至 12。用本地双出口和直连请求对照服务端记录：默认 A → 指定 B → 直连 → 恢复跟随 A；核对混合出口、修改前后连接区分及「只看此应用」。确认排除后测试应用请求仍成功且不再出现在 Wisp，恢复全部应用与跟随规则后再次命中 A。未发现 Wisp 崩溃记录。
- 未实测 ARM64 真机、外部订阅、Android 8–9、厂商后台限制及长时负载。真机可优先用现有单节点或订阅，在规则模式下给 UU 远程设直连，重新发起请求并核对新出口，再恢复跟随。应用自身的地区判定与 Wisp 记录的出口分开判断。
