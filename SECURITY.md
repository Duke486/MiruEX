# 安全策略（Security Policy）

## 隐私与零泄露承诺

MiruEX 坚持 **Zero-Leak（零泄露）** 设计原则：

1. **纯本地加密存储**：所有服务器地址、账密、Token、TMDB API Key、AI API Key、豆包语音密钥及隐私 PIN 均仅通过本机 Android Keystore（AES-256-GCM）加密存储于头显本地，无任何遥测、统计或云端同步。
2. **公开发版零内置密钥**：所有公开构建与 GitHub Releases 产物均强制以 `-PpersonalBuild=false` 编译，并在构建脚本与 CI 中校验 `BuildConfig` 与 APK 二进制不含任何个人密钥。
3. **跨源 302 鉴权头隔离**：当播放链路跨域名 302/307 跳转至网盘 CDN 时，自动剥离 `Authorization`、`X-Emby-Token`、`Cookie` 等敏感请求头，防止源站凭据泄露给第三方 CDN。
4. **全链路脱敏日志**：内置诊断日志导出器自动对域名、IP、Token、密码、检索词及文件路径执行别名化与打码脱敏。

## 报告安全漏洞

如果您发现任何潜在安全问题或隐私泄露风险，请勿在公开 Issue 中直接贴出可利用细节或真实凭据，请通过 GitHub Security Advisories 或联系维护者私下反馈，我们将在第一时间响应修复。
