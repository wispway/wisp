# 安全策略

## 支持的版本

我们仅为最新的正式版本提供安全更新与修复。

| 版本 | 安全维护 |
| :--- | :--- |
| 最新正式版（`main`） | 支持 |
| 历史旧版本 | 不再维护，请升级至最新版 |

## 正式包签名验证

Wisp 官方发布的正式 `arm64-v8a` APK 使用固定证书签名（APK Signature Scheme v2 + v3）：

- **Signer DN**：`CN=Wisp Release, OU=Mobile, O=Wisp, L=Shanghai, C=CN`
- **证书 SHA-256**：`3ceafd53380c7be917ad60bf959a01367d500dfdd3ef7f4dae65b5f9a88c65e6`

你可以通过 `apksigner verify --print-certs <apk>` 核对安装包签名，应用内云更新也会在拉起系统安装器前自动完成同证书与哈希校验。

## 报告安全漏洞

如果你发现了可能影响用户隐私、密钥安全、代理分流泄露或安装包校验机制的漏洞，请**不要直接发布公开 Issue**。

请通过 GitHub 仓库的 **Security Advisories（私密安全报告）** 提交详情，建议包含：
- 影响版本与复现步骤；
- 预期行为与实际行为；
- 可能的修复建议（可选）。

我们会在确认问题后尽快响应并发布修复版本。
