# 猫の梦解析（DouyinParse-Android）

<p align="center">
  <img src="docs/icon.png" width="120" alt="猫の梦解析图标">
</p>

面向 Android 的多平台解析与本地保存工具，支持**抖音、小红书、快手**。应用使用原生 Java 17 + XML View，仅提供浅色主题，不依赖自建服务端；链接识别、解析、下载队列、历史记录和 Cookie 管理都在手机本地完成。

> 本项目为第三方个人学习与技术研究项目，与抖音、小红书、快手官方均无关。

[![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)](https://developer.android.com)
[![Java](https://img.shields.io/badge/Java-17-6C5CE7)](https://openjdk.org)
[![License](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)

- 当前版本：**1.4.0**（versionCode 20）
- 应用包名：`com.douyinparse.app`
- 最低系统：Android 8.0（API 26）；targetSdk 36
- GitHub 仓库：<https://github.com/FuckyouImfine/DouyinParse-Android>
- GitHub Releases：<https://github.com/FuckyouImfine/DouyinParse-Android/releases>

## 核心功能

- **统一链接入口**：粘贴或从系统分享进入抖音、小红书、快手分享文案/链接，自动识别平台并校验域名；支持抖音、小红书的短链有向重定向校验。
- **抖音解析**：视频多清晰度、图集与 Live 图；支持应用内扫码登录、短信登录及手动导入 Cookie。
- **小红书解析**：视频、图文与图集；独立解析引擎与独立 Cookie 管理，支持原生登录页扫码/手机号登录及手动导入 Cookie。
- **快手解析**：PC 详情页与 App 分享页；支持视频、单图和多图图集（含 `HORIZONTAL_ATLAS` 页面）；视频按 H264 优先、HEVC 回退，并处理 `backupUrl` 与多清晰度候选；每个候选地址独立通过精确媒体 Host 策略校验。
- **解析缓存**：L1 内存缓存（16 条）+ L2 SQLite 持久化缓存（100 条、总容量上限 20 MB、单条上限 5 MB）；元数据 TTL 7 天、硬保留 30 天，缓存恢复、强制刷新与 SingleFlight 并发合并均在本地完成。
- **统一下载中心**：三平台共用下载队列、任务卡片、进度/速度/大小/失败原因展示、历史记录与 Android MediaStore 保存；视频保存到 `Movies/猫の梦`，图片保存到 `Pictures/猫の梦`。下载失败/401/403/410 仅标记缓存媒体 URL 可能失效，不删除作品元数据。
- **图集与预览**：图集瀑布流、多选批量下载；全屏预览支持左右切换、双指缩放、双击还原、实时页码、保存当前图；Live 图静音循环预览，保存时与实况视频一起入队。
- **历史与设置**：最近 50 条解析历史（搜索、分组、重新解析、单条删除、清空）；设置页统一管理三平台账号、Cookie、存储、自动读取剪贴板等选项。
- **安全与隔离**：仅浅色主题；`usesCleartextTraffic=false`；三平台 Cookie 独立存储、独立退出；快手媒体 Host 采用精确集合校验，不使用通配符、父域推导、`endsWith`/`contains` 匹配。

## 支持平台与 Cookie 配置

三个平台的 Cookie 分别保存、分别清除，互不影响。设置页仅展示脱敏预览，不会在日志或界面输出完整 Cookie。

| 平台 | 登录 / 导入方式 | 「检测有效性」实际行为 | Cookie 存储 |
| --- | --- | --- | --- |
| 抖音 | 设置 → 账号 → 抖音：应用内网页扫码登录、短信登录，或手动粘贴 Cookie | 使用隔离 `DouyinApi` 请求账号资料，联网验证登录态 | `DouyinCookieProvider`，独立偏好文件 |
| 小红书 | 设置 → 账号 → 小红书：原生登录页（二维码/手机号）或手动粘贴 Cookie | 独立 `XhsNetworkClient` 请求 `https://www.xiaohongshu.com/`，按登录跳转/401/403 判断 | `XhsCookieProvider`（`xhs_platform_cookie`），独立偏好文件 |
| 快手 | 设置 → 账号 → 「导入快手 Cookie」，手动粘贴并确认脱敏预览 | **本地凭据校验**：仅检查主站登录 Cookie 字段与格式，不联网核验登录态（界面有明确提示）；实际可用性以解析结果为准 | `KuaishouCookieProvider`（`kuaishou_platform_cookie`），独立偏好文件 |

**使用提示**

1. 首次使用先配置对应平台 Cookie；Cookie 过期或触发风控时解析会失败，请重新登录或重新导入。
2. Cookie 属于账号凭据，请勿提交到 Git、截图分享或写入 Issue。
3. 快手网页接口需要页面脚本生成的签名，当前 Cookie 检测仅做本地格式校验，不代表服务端登录态一定有效。
4. 退出某平台只清除该平台 Cookie 与本地账号资料，不影响其他平台。

## 使用方法

1. 打开「设置 → 账号」，为需要的平台登录或导入 Cookie，并按需点击「检测有效性」。
2. 在抖音 / 小红书 / 快手复制分享文案或作品链接，回到 App 自动填入，或手动粘贴。
3. 在解析页点击解析；应用自动识别平台并展示作品信息、清晰度或图集。
4. 视频可选择清晰度后下载；图集可长按多选批量下载，或在全屏预览中点击「保存这张」。
5. 下载任务会在底部任务面板中实时展示进度、速度、大小与完成状态；历史页可找回最近 50 条记录。

## 下载与安装

从 [GitHub Releases](https://github.com/FuckyouImfine/DouyinParse-Android/releases) 下载正式 APK；发布页同时提供 APK 与对应的 `.sha256` 校验文件。

- 系统要求：Android 8.0（API 26）及以上；Android 14 真机已覆盖视频、单图、多图图集解析及下载。
- 安装前请核对下载 APK 的 SHA-256 与发布页一致。
- ADB 安装示例：`adb install -r DouyinParse-v1.4.0-release.apk`

## 环境要求与构建

**环境要求**

- JDK 17 或更高版本（项目字节码目标为 Java 17；Android Studio 自带 JBR 可直接使用）
- Gradle Wrapper 9.9.4（仓库自带 `gradlew` / `gradlew.bat`）
- Android SDK Platform 36、Build Tools 36.1.0
- Android Gradle Plugin 9.5.3

**常用命令（Windows / macOS / Linux）**

```bat
:: Windows
gradlew.bat :app:testDebugUnitTest --console=plain --no-build-cache --rerun-tasks
gradlew.bat :app:assembleDebug
gradlew.bat :app:assembleRelease
```

```bash
# macOS / Linux
./gradlew :app:testDebugUnitTest --console=plain --no-build-cache --rerun-tasks
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
```

Release 签名通过项目根目录的本地 `keystore.properties` 配置（`keystore.properties.example` 为模板）；`keystore.properties`、`keystore/`、`local.properties`、`*.jks` 和 `*.keystore` 均已加入 `.gitignore`，不得提交。未配置签名时 Release 产物为未签名 APK。详细步骤见 [docs/BUILD_GUIDE.md](docs/BUILD_GUIDE.md)。

## 测试

当前测试基线：**71 个测试套件 / 455 个用例**，`0 failures / 0 errors / 0 skipped`（`gradlew :app:testDebugUnitTest --console=plain --no-build-cache --rerun-tasks`，clean 构建后执行）。

覆盖范围包括三平台解析与统一入口、缓存 L1/L2 与 SingleFlight、快手媒体精确 Host 策略与候选回退、下载重定向/路径校验、Cookie 校验与脱敏、历史记录、图集预览保存及 UI。详见 [docs/TEST_REPORT.md](docs/TEST_REPORT.md)。

## 技术架构

```
app/src/main/java/com/douyinparse/app/
├── MainActivity.java         # 单 Activity + 解析/历史/设置三 Fragment + 悬浮底部导航
├── account/                  # 三平台 Cookie 仓储、校验服务、登录资料管理
├── cache/                    # ParseRepository、SingleFlight、L1/L2 缓存与策略
├── core/                     # 统一解析调度、平台识别与重定向、抖音协议/签名/模型、Cookie 抽象、网络安全策略
├── douyin/                   # 抖音 ParserAdapter
├── kuaishou/                 # 快手链接识别、Host 策略、网络客户端、页面解析、模型
├── xhs/                      # 小红书独立解析引擎、网络客户端、模型
├── download/                 # 下载任务工厂、命名策略、下载重定向策略
├── history/                  # 本地历史记录
├── ui/                       # 解析、历史、设置、登录、Cookie 管理等页面
└── util/                     # 下载中心、剪贴板、偏好、格式化等工具
```

详细模块职责、解析流程与安全边界见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)。

## 安全与隐私说明

- **本地存储**：Cookie 仅保存在应用私有 SharedPreferences 中；应用关闭 `allowBackup`，不导出备份；历史记录和缓存保存在应用本地目录。
- **无自建服务器**：应用直接访问平台公开页面 / 接口和媒体 CDN，不向第三方自建服务上传 Cookie 或账号信息。
- **精确 Host 校验**：页面 Host 与媒体 Host 分离；快手视频与图片媒体 Host 按用途分别校验，逐候选校验；禁止通配符、父域自动推导和宽松后缀匹配。
- **下载逐跳校验**：初始地址、每一跳重定向均重新校验；拒绝非 HTTPS、userinfo、非默认端口、尾随点、IDN 混淆、非法路径及未知 Host；重定向循环和超限 fail-closed。
- **日志与界面脱敏**：Cookie、Token、签名参数不写入日志或文档；设置页仅展示脱敏摘要。
- **隐私边界**：剪贴板自动识别可关闭；应用不收集或上传用户作品数据。

## 已知限制

- 平台页面结构、接口签名或风控策略随时可能变化，解析或 Cookie 验证失败可能由平台侧变化导致。
- 快手 Cookie 检测为本地凭据校验，不联网核验登录态；是否能解析成功仍取决于 Cookie 实际有效性。
- 部分失效 CDN 地址会过期或被平台回收；若解析结果缓存过期或下载返回 401/403/410，请点击「刷新解析」或重新解析。
- 快手真机与自动化测试覆盖了 H264/HEVC 候选选择、`backupUrl` 回退、单图与真实多图图集；未逐一验证每种清晰度/编码在全部机型上的硬件解码兼容性。
- 本项目不提供批量抓取或商业分发能力；下载内容的版权归原作者所有，请遵守平台协议和当地法律法规。

## 相关文档

- [更新日志](CHANGELOG.md)
- [架构说明](docs/ARCHITECTURE.md)
- [构建指南](docs/BUILD_GUIDE.md)
- [测试报告](docs/TEST_REPORT.md)
- [发布记录](docs/RELEASE_REPORT.md)
- [第三方声明](THIRD_PARTY_NOTICES.md)
- [MIT License](LICENSE)

## 基于上游与致谢

- 抖音解析协议、参数拼接顺序与签名算法参考 [DLWangSan/douyin_parse](https://github.com/DLWangSan/douyin_parse)（MIT License），Android 端以 Java 独立实现 UI、登录、下载、历史和 Cookie 管理，不打包或调用 Python 代码。
- 小红书公开页面解析规则参考 MIT 上游 [Andy-SoulShell/xhs-downloader](https://github.com/Andy-SoulShell/xhs-downloader)，未复制其 Android 独立 UI、下载中心或历史页面；详见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
- 快手解析为独立 Java 实现，复用项目统一解析、缓存、下载、历史与 UI 结构，不引入外部 Python 运行时。

## 免责声明

本项目仅用于个人学习与技术研究（协议分析、Android 工程实践）。请勿用于批量抓取、二次分发或商业用途。下载内容的版权归原作者所有，接口与签名随时可能变更，失效属正常现象。本应用与各平台官方无关。

## License

[MIT](LICENSE)。