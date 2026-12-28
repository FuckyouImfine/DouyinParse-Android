# 发布记录（1.4.0 / versionCode 20）

- 记录日期：2026-12-29（UTC+8）
- 发布候选基线：G4-P1.5
- 版本：`1.4.0`（versionCode `20`），包名 `com.douyinparse.app`
- 仓库：<https://github.com/FuckyouImfine/DouyinParse-Android>
- 目标标签：`v1.4.0`
- 目标 Release 标题：`猫の梦解析 v1.4.0`

## 1. 发布候选 APK

| 项目 | 值 |
| --- | --- |
| 文件名 | `DouyinParse-v1.4.0-release.apk` |
| 大小 | 6,798,219 bytes |
| SHA-256 | `172c06c2d345691e4d561f8fde4b9927729e625c02a803907aa53d9440c1c9f1` |
| 包名 / 版本 | `com.douyinparse.app` / `1.4.0`（versionCode 20） |
| compileSdk / targetSdk / minSdk | 36 / 36 / 26 |
| 签名方案 | APK Signature Scheme v2 验证通过（v1/v3 未启用） |
| 签名证书 DN | `CN=DouyinParse, OU=App, O=Personal, L=Fuzhou, ST=Fujian, C=CN` |
| 签名证书 SHA-256 | `da88ecc3702d1971b763d41f8c4ad2ad68da960d64ac07996418bbf5b273fd3e` |
| 签名证书 SHA-1 | `1a83fddce78322617ec1caff1654dcee2fc49708` |
| 公钥 SHA-256 | `3c454d0b554619dd2cf10c47c4fb2f35f036bc5b9c4ebf9d4fabb3c6f290d98d` |
| zipalign | 4 字节对齐验证通过 |
| 校验文件 | `DouyinParse-v1.4.0-release.apk.sha256`（与 APK 同目录发布） |

该 APK 为 G4-P1.5 真机验证通过版本（vivo V2118A / Android 14），本次标准化交付优先复用，不重新构建替换。验证命令：

```text
certutil -hashfile DouyinParse-v1.4.0-release.apk SHA256
apksigner.bat verify --verbose --print-certs DouyinParse-v1.4.0-release.apk
aapt2.exe dump badging DouyinParse-v1.4.0-release.apk
zipalign.exe -c -v 4 DouyinParse-v1.4.0-release.apk
```

## 2. 本次验证摘要

- 自动化测试：clean 后 `:app:testDebugUnitTest --console=plain --no-build-cache --rerun-tasks` exit 0，**71 suites / 455 tests / 0 failures / 0 errors / 0 skipped**。
- 构建：`:app:assembleRelease` exit 0，`lintVitalRelease` 通过；`:app:lintRelease` exit 0，311 Warning / 0 Error / 0 Fatal。
- 真机：快手视频 2/2、单图 1 条、真实多图图集 2 条（29/30 张）、29 张批量下载、缓存刷新、历史恢复通过。
- 用户人工验证：手动添加抖音、小红书、快手 Cookie 后三平台检测有效性通过且解析成功（用户反馈，无 Agent 截图/日志）。
- 详细测试边界见 `docs/TEST_REPORT.md`。

## 3. GitHub 标签与 Release 现状（发布前核验）

发布前通过 `gh` API / `git ls-remote` 核验：

| 项目 | 现状 |
| --- | --- |
| 现有标签 `v1.4.0`（本地/远端） | annotated tag 对象 `9095e3daa7731f4e830b4a518a078e99e04374a2`，指向提交 `728446c44d69039118f22c60bd76621689e19246` |
| 现有 GitHub Release | 已存在 `猫の梦解析 v1.4.0`，标记 Latest，`publishedAt=2026-12-16T10:57:05Z`，`targetCommitish=728446c44d69039118f22c60bd76621689e19246` |
| 现有 Release 地址 | <https://github.com/FuckyouImfine/DouyinParse-Android/releases/tag/v1.4.0> |
| 现有资产 | `DouyinParse-v1.4.0-release.apk`，6,507,753 bytes，SHA-256 `7dca598245a5b6f7c054b43ae4ecf72c77243b714629a502dd70016beea365d7` |

**冲突与处理原则**：

- 既有 `v1.4.0` 标签和 Release 指向旧提交 `728446c`，不包含本次快手接入、缓存、UI 与文档更新。
- 交付规范与本轮授权明确要求：**标签已存在必须核对其指向，禁止覆盖已有正式标签**；禁止强推（force push）。
- 因此本次**不移动、不删除、不重建** `v1.4.0` 标签，也不擅自覆盖既有 Release 的正式资产/正文。
- 本次交付同步经过审核的完整源码与文档到仓库默认分支 `main` 与功能分支 `feature/xhs-integration-phase2`；新版 APK 作为发布候选保留在本地交付目录。
- 如需将新版 1.4.0 作为正式 Release 对外发布，需要用户明确决策以下之一：使用新的版本号/标签（例如后续补丁版本），或明确授权修改既有 `v1.4.0` 标签/Release 的处理方案。未获授权前不自行选择。

## 4. 本次不执行事项

- 不修改 `versionName` / `versionCode` 或包名、签名证书；
- 不覆盖/移动既有 `v1.4.0` 标签；
- 不执行 `git push --force`、不重写已发布历史；
- 不在仓库提交 APK、JKS、`keystore.properties`、`local.properties`、Cookie/Token 或构建缓存。

## 5. 交付状态

- 源码与文档同步：按交付流程推送至 GitHub 仓库；详见最终《Android 项目标准化交付报告》中的 Commit SHA 与推送结果。
- 新版 GitHub Release：**未发布（受既有 `v1.4.0` 标签冲突阻塞）**；最终状态以交付报告为准。