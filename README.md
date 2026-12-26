# 猫の梦解析（DouyinParse-Android）

<p align="center">
  <img src="docs/icon.png" width="120" alt="猫の梦解析图标">
</p>

把 [DLWangSan/douyin_parse](https://github.com/DLWangSan/douyin_parse) 的 Python 解析核心移植成原生 Android 应用。
纯 Java + XML View，不依赖自建服务端；签名计算（a_bogus / X-Bogus）、取流、下载和保存相册都在手机本地完成。

> 本项目是第三方学习与技术研究项目，不是抖音官方客户端，与抖音官方无关。

[![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)](https://developer.android.com)
[![Java](https://img.shields.io/badge/Java-17-6C5CE7)](https://openjdk.org)
[![License](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)

公开 Release 当前版本 **1.4.0**（versionCode 20）。[下载 APK](https://github.com/FuckyouImfine/DouyinParse-Android/releases/latest) · [GitHub 仓库](https://github.com/FuckyouImfine/DouyinParse-Android)

> 开发分支 `feature/xhs-integration-phase2` 包含尚未正式发布的 Phase 2 改动：小红书解析接入、L1/L2 解析缓存和浅色 UI 重构。该分支尚未通过 P1 真机回归验收，不覆盖现有 v1.4.0 正式发布版本。

## 基于上游

本项目的解析协议、参数拼接顺序和签名算法来自 [DLWangSan/douyin_parse](https://github.com/DLWangSan/douyin_parse)，原项目以 MIT License 开源，感谢原作者的工作。Android 端重新实现了 UI、登录、下载、历史记录和本地 Cookie 管理，没有直接打包或调用 Python 代码。

| 上游 Python | Android 实现 |
| --- | --- |
| `abogus.py`：a_bogus（SM3 + RC4 + 自定义 Base64） | `core/Abogus.java` |
| `xbogus.py`：X-Bogus | `core/Xbogus.java` |
| `BASE_PARAMS`、`_apply_argus_context` | `core/DouyinApi.java` |
| `aweme/detail/` 单作品接口 | `DouyinApi#fetchDetail` |
| 清晰度分级、图集 / Live 图提取 | `DouyinParser` + `Quality` / `Album` |
| Qt 单窗口界面 | 解析 / 历史 / 设置三页 + 悬浮底栏 |
| Qt WebEngine 登录抓 Cookie | `LoginWebActivity`（WebView + CookieManager） |

## 功能

- **解析**：粘贴抖音分享文案或链接，自动提取作品信息；支持视频、图集和 Live 图。自动读取剪贴板与手动粘贴共用抖音官方域名白名单校验，非法链接、伪造域名和混入其他平台链接会在解析前拦截。
- **清晰度**：按接口返回的码率/分辨率生成清晰度分段，默认选择最高可用档位。
- **下载**：视频保存到 `Movies/猫の梦`，图片保存到 `Pictures/猫の梦`；下载任务以独立卡片展示，开始时从底部弹层直接弹出，支持多任务、实时进度、速度和失败原因。
- **图集多选**：长按进入多选，按选中张数批量保存。
- **全屏预览**：浅色主题界面，支持左右切换、缩放拖动、下滑关闭、页码指示和当前图片保存。
- **小红书支持（开发分支）**：自动识别小红书链接并复用统一解析、历史、下载和设置入口；小红书登录与 Cookie 保持独立管理。
- **解析缓存（开发分支）**：L1 内存缓存（最多 16 条）+ L2 SQLite 持久化缓存（最多 100 条、总容量上限 20MB），元数据 TTL 7 天、硬保留 30 天，参数集中在 `ParseCachePolicy`。
- **保存不打断浏览**：预览页点击「保存这张」后加入下载队列并弹出轻量提示，不关闭预览、不自动跳转下载页，可连续保存多张并继续浏览。
- **Live 图保存与预览**：预览 Live 内容时静音循环播放，轻点画面或「实况」徽标暂停 / 继续；保存时同时提交静态封面与实况视频下载任务，复用统一下载中心。
- **历史**：本地保存最近 50 条，按今天 / 昨天 / 更早分组，支持搜索、重新解析、单条删除和清空。
- **登录与 Cookie**：支持抖音网页扫码登录和短信登录，登录成功后自动保存 Cookie；也可以手动粘贴 Cookie。
- **Cookie 管理**：设置页只显示脱敏预览；状态分为未配置 / 检测中 / 正常 / 失效，并通过实际请求验证，不仅检查本地是否存在。
- **其他**：解析成功后自动清空输入框并保留结果与历史；解析文案复制时过滤 `#话题` 标签；支持系统分享入口；内置手动获取 Cookie 教程和免责声明。

## 截图

<p align="center">
  <img src="docs/screenshots/ui-video.png" width="230" alt="解析页">
  <img src="docs/screenshots/ui-download-sheet.png" width="230" alt="下载任务弹层">
  <img src="docs/screenshots/ui-settings.png" width="230" alt="设置页">
</p>

## 技术结构

```
app/src/main/java/com/douyinparse/app/
├── App.java                       # Application：偏好、下载中心
├── MainActivity.java              # 单 Activity + 三 Fragment + 悬浮底栏 + 分享入口
├── core/                          # 解析与签名核心
│   ├── Sm3.java  Rc4.java  UrlCodec.java
│   ├── Abogus.java  Xbogus.java
│   ├── DouyinApi.java             # 组参、签名、请求、风控诊断、账号资料
│   ├── DouyinParser.java          # 作品字段提取
│   └── Aweme.java  Quality.java  Album.java
├── cache/                         # L1/L2 解析缓存、SingleFlight 与缓存策略
├── douyin/  xhs/                  # 抖音 / 小红书独立解析适配层
├── download/                      # 下载任务工厂与文件命名策略
├── history/                       # 本地历史记录
├── ui/                            # 解析 / 历史 / 设置 / 登录 / Cookie 教程（仅浅色主题）
├── util/                          # Prefs、格式化、下载、剪贴板、二维码
└── verification/                  # JVM 对照程序（不参与打包）
```

- 语言：Java 17，XML View，ViewBinding
- 网络：OkHttp 4.12
- 图片：Glide 4.16
- 二维码：ZXing Core 3.5.3
- 测试：JUnit 4 + Robolectric 4.16

## 安装

1. 从 [GitHub Releases](https://github.com/FuckyouImfine/DouyinParse-Android/releases/latest) 下载最新版本 APK。
2. 在 Android 8.0（API 26）及以上设备上允许「安装未知来源应用」后点击安装。
3. 或使用 ADB 安装（需开启 USB 调试）：

```bash
adb install -r DouyinParse-v1.4.0-release.apk
```

## 构建

环境：JDK 17+、Android SDK Platform 36、Build Tools 36.x。

```bash
# Linux / macOS
export JAVA_HOME=/path/to/jdk-17
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
```

```bat
:: Windows
set JAVA_HOME=C:\Program Files\Android\Android Studio\jbr
gradlew.bat :app:testDebugUnitTest
gradlew.bat :app:assembleRelease
```

### Release 签名

仓库不包含签名证书和密码。先在项目根目录创建本地签名配置：

```bash
cp keystore.properties.example keystore.properties
```

填写 `storeFile`、`storePassword`、`keyAlias`、`keyPassword` 后执行：

```bash
./gradlew :app:assembleRelease
```

`keystore.properties`、`keystore/` 和 `local.properties` 已加入 `.gitignore`。没有签名配置时，Release 构建会产出未签名 APK，不会读取任何仓库内证书。

## 测试

当前共 **49 个测试套件 / 315 个用例**，全部通过：

- `UiSmokeTest`、`DesignSystemTest`、`Batch2LayoutGuardTest`：三页切换、浅色设计系统、布局与解析交互。
- `ParseCacheUiTest`、`cache/`：L1/L2 缓存、SingleFlight、缓存持久化与一致性测试。
- `Phase2XhsParsingTest`、`Phase2XhsUiTest`、`xhs/`：小红书解析、隔离与 UI 测试。
- `Phase2SecurityTest`、`Phase2DownloadNamingTest`、`download/`：安全校验与下载命名策略。
- `PreviewSaveBehaviorTest`、`LoginSmokeTest`、`DownloadCardTest`、`DownloadSheetTest`、`HistoryStoreTest`、`CaptionUtilsTest`、`CookieMaskTest`、`CookieTutorialTest`、`QrCodecTest`、`ScreenshotTest` 等。

`ScreenshotTest` 会用 Robolectric 把真实布局渲染到 `app/build/screenshots/`，用于没有模拟器时检查 UI。

## 已知限制

- 抖音接口和签名会变化，解析失败属于正常现象；失败时解析页会显示诊断信息。
- 抖音短链校验目前基于分享链接本身的 `hostname` 白名单；短链跳转后的最终目标地址二次校验尚未实现，因为现有 `DouyinApi` 不暴露跳转后的最终 URL，修改会触及解析与网络核心逻辑。
- 当前 Phase 2 开发分支尚未通过 P1 真机回归验收：C-05 短链别名强停后离线命中、F-02 刷新中清空输入保护为已知 FAIL，修复前不替换 v1.4.0 正式版。
- 开发机 IP 可能被风控，真实接口联调通常需要手机上的有效登录 Cookie。
- 未做模拟器安装测试；界面正确性主要由 Robolectric 和离线截图覆盖，装机后以真机为准。
- 本项目不提供批量抓取、去水印二次分发或商业使用能力。

## 免责声明

本项目仅用于个人学习与技术研究（签名算法、Android 移植实践）。请勿用于批量抓取、二次分发或任何商业用途。
下载内容的版权归原作者所有，请遵守抖音用户协议与当地法律法规。接口与签名随时可能变更，失效属正常现象。
本应用与抖音官方无关。

## License

[MIT](LICENSE)。上游 [DLWangSan/douyin_parse](https://github.com/DLWangSan/douyin_parse) 的版权归原作者所有；
Android 端新增代码由本项目贡献者维护。