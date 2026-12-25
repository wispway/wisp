# 贡献指南

感谢你关注并愿意参与 Wisp 的开发。提交 Issue 或 Pull Request 前，请先阅读以下约定。

## 项目结构

```text
Wisp/
├── core/       纯 JVM 核心层（配置解析、规则引擎、策略迁移与 sing-box 确定性编译器）
├── app/        Android 客户端（Jetpack Compose 界面、VPN 服务、网络场景与数据持久化）
├── scripts/    固定版本 libbox.aar 拉取与校验脚本
└── docs/       架构与发布文档
```

## 本地开发环境

- **JDK**：21
- **Android SDK**：`compileSdk 35` / `targetSdk 35` / `minSdk 26`
- **构建工具**：直接使用仓库自带的 Gradle Wrapper（`./gradlew` 或 `.\gradlew.bat`）

### 初始化与测试

```bash
# 1. 拉取并校验固定版本 libbox.aar
bash scripts/fetch-libbox.sh

# 2. 运行全部单元测试与静态检查
./gradlew :core:test :app:testDebugUnitTest :app:lintDebug

# 3. 如需在 x86_64 模拟器调试 Debug 包
./gradlew -PwispEmulator :app:assembleDebug
```

## 提交规范

1. **核心逻辑优先留在 `:core`**：解析、分流裁决、配置编译等纯逻辑放在 `:core`，确保无需 Android 环境即可高速单测。
2. **改动附带回归测试**：新增功能或修复缺陷时，请补充对应的单元测试并确保 `:core:test`、`:app:testDebugUnitTest` 与 `:app:lintDebug` 全通过。
3. **保护隐私与签名凭据**：切勿在提交中包含真实订阅链接、节点密码、密钥库文件（`*.jks` / `keystore.properties`）或构建产物（`*.apk` / `*.aar`）。
4. **保持界面与交互克制**：避免无意义的常驻说明、重复入口或无关开关，保持与现有深浅色设计体系一致。
