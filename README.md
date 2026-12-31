# 猫の梦解析

<p align="center">
  <img src="docs/icon.png" width="128" alt="猫の梦解析">
</p>

<h3 align="center">一站式多平台媒体解析与本地保存工具</h3>

<p align="center">
  支持抖音、小红书、快手，原生 Android 实现，解析与下载均在本地完成。
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white" alt="Android">
  <img src="https://img.shields.io/badge/Java-17-6C5CE7?logo=openjdk&logoColor=white" alt="Java 17">
  <img src="https://img.shields.io/badge/Platform-3-5865F2" alt="Three Platforms">
  <img src="https://img.shields.io/badge/Theme-Light%20Only-F5C542" alt="Light Theme">
  <img src="https://img.shields.io/badge/License-MIT-yellow.svg" alt="MIT License">
</p>

<p align="center">
  <a href="#-功能特性">功能特性</a> ·
  <a href="#-支持平台">支持平台</a> ·
  <a href="#-快速开始">快速开始</a> ·
  <a href="#-技术架构">技术架构</a> ·
  <a href="#-安全与隐私">安全与隐私</a> ·
  <a href="#-开发与构建">开发与构建</a>
</p>

---

## 项目简介

**猫の梦解析（DouyinParse-Android）** 是一款面向 Android 的多平台媒体解析与本地保存工具，统一支持：

- **抖音（Douyin）**：视频、高清资源、图集及 Live 图。
- **小红书（Xiaohongshu）**：视频、图文及多图图集。
- **快手（Kuaishou）**：视频、单图及多图图集。

项目采用原生 **Java 17 + XML View** 开发，不依赖自建服务端。通过统一链接入口、独立平台解析引擎和共享下载中心，实现从作品识别、资源解析到本地保存的完整工作流程。

所有链接处理、解析缓存、Cookie 管理、下载队列及历史记录均在 Android 设备本地完成。

> 本项目为第三方个人学习与技术研究项目，与抖音、小红书、快手官方均无关联。

### 项目状态

| 项目 | 信息 |
| --- | --- |
| 当前版本 | **1.4.0** |
| Version Code | 20 |
| 应用包名 | `com.douyinparse.app` |
| 最低系统 | Android 8.0（API 26） |
| Target SDK | 36 |
| 开发语言 | Java 17 |
| UI 技术 | Android XML View |
| 主题 | 仅浅色主题 |
| 开源协议 | MIT |

<p align="center">
  <a href="https://github.com/FuckyouImfine/DouyinParse-Android">GitHub 仓库</a> ·
  <a href="https://github.com/FuckyouImfine/DouyinParse-Android/releases">下载最新版本</a> ·
  <a href="CHANGELOG.md">更新日志</a>
</p>

---

## ✨ 功能特性

### 01 · 多平台统一解析

- 统一链接输入入口，自动识别抖音、小红书和快手。
- 支持复制分享文案、直接粘贴链接及系统分享跳转。
- 支持抖音、小红书短链接重定向及最终目标校验。
- 平台独立解析引擎，通过统一调度接口处理解析任务。
- 对域名、重定向和媒体地址进行安全校验。

### 02 · 高清媒体资源解析

- 抖音视频多清晰度解析。
- 抖音图集及 Live 图解析。
- 小红书视频、图文和多图图集解析。
- 快手 PC 详情页与 App 分享页解析。
- 快手 H264 优先、HEVC 回退及备用媒体地址处理。
- 多清晰度候选资源独立校验，避免不安全地址进入下载流程。

### 03 · 统一下载管理

- 三个平台共用下载队列和任务管理系统。
- 实时显示下载进度、速度、文件大小及任务状态。
- 展示失败原因，支持失败任务识别与处理。
- 统一历史记录与下载任务管理。
- 使用 Android MediaStore 保存媒体文件。

默认保存目录：

| 文件类型 | 保存位置 |
| --- | --- |
| 视频 | `Movies/猫の梦/` |
| 图片 | `Pictures/猫の梦/` |

### 04 · 图集与沉浸式预览

- 图集瀑布流展示。
- 长按多选及批量下载。
- 全屏图片预览和左右切换。
- 双指缩放、双击还原。
- 实时页码显示。
- 支持保存当前图片。
- Live 图静音循环预览，保存时视频资源与图片资源一起加入下载队列。

### 05 · 本地解析缓存

采用两级缓存架构：

| 缓存层 | 实现 | 容量 |
| --- | --- | --- |
| L1 | 内存缓存 | 16 条 |
| L2 | SQLite 持久化缓存 | 100 条 |
| 总容量 | 持久化缓存 | 20 MB |
| 单条限制 | 缓存记录 | 5 MB |

缓存策略：

- 元数据 TTL：7 天。
- 硬保留时间：30 天。
- 支持缓存恢复与强制刷新。
- 使用 SingleFlight 合并相同请求的并发解析。
- 下载失败、401、403、410 仅标记媒体 URL 可能失效，不删除作品元数据。

### 06 · 账号与 Cookie 管理

- 三个平台 Cookie 独立存储。
- 各平台支持独立登录、导入及退出。
- 设置页统一管理账号状态。
- Cookie 脱敏预览。
- 不在日志或界面输出完整 Cookie。
- 支持平台对应的登录态检测或本地凭据格式检查。

### 07 · 历史记录与设置

- 最近 50 条解析历史。
- 历史搜索与分组。
- 支持重新解析。
- 支持单条删除和全部清空。
- 统一管理三平台账号、Cookie、存储和剪贴板读取选项。

---

## 🌐 支持平台

| 平台 | 视频 | 图文 / 图片 | 图集 | 登录方式 |
| --- | :---: | :---: | :---: | --- |
| 抖音 | ✓ | ✓ | ✓ | 扫码 / 短信 / Cookie |
| 小红书 | ✓ | ✓ | ✓ | 扫码 / 手机号 / Cookie |
| 快手 | ✓ | ✓ | ✓ | 手动导入 Cookie |

### 抖音

- 视频多清晰度解析。
- 图集和 Live 图解析。
- 应用内扫码登录。
- 短信登录。
- 手动导入 Cookie。

### 小红书

- 视频解析。
- 图文及多图图集解析。
- 独立解析引擎和网络客户端。
- 原生登录页扫码及手机号登录。
- 手动导入 Cookie。
- 独立 Cookie 存储与验证。

### 快手

- 支持 PC 详情页和 App 分享页。
- 支持普通视频、单图和多图图集。
- 支持 `HORIZONTAL_ATLAS` 页面。
- H264 优先、HEVC 回退。
- 支持 `backupUrl` 备用地址。
- 多清晰度候选资源处理。
- 每个候选媒体地址均通过精确 Host 策略校验。

---

## 🔐 Cookie 配置说明

三个平台的 Cookie 使用独立存储机制，互不覆盖、互不影响。

| 平台 | 管理组件 | 存储标识 | 检测机制 |
| --- | --- | --- | --- |
| 抖音 | `DouyinCookieProvider` | 独立偏好文件 | 通过隔离的 `DouyinApi` 请求账号资料 |
| 小红书 | `XhsCookieProvider` | `xhs_platform_cookie` | 独立网络客户端请求主站，结合登录跳转、401、403 判断 |
| 快手 | `KuaishouCookieProvider` | `kuaishou_platform_cookie` | 本地检查主站登录 Cookie 字段及格式 |

**特别说明：**

- 抖音和小红书通过联网请求检查登录状态。
- 快手目前仅执行本地凭据格式校验，不联网确认服务端登录态。
- Cookie 检测通过不代表后续解析一定成功。
- 快手网页接口依赖页面脚本生成签名，实际解析仍取决于平台接口和登录凭据状态。

### Cookie 使用建议

1. 首次使用时，先配置对应平台 Cookie。
2. Cookie 过期或触发平台风控后，请重新登录或导入。
3. 请勿将 Cookie 提交到 Git、Issue 或公开截图。
4. 退出平台只清除该平台的 Cookie 和本地账号资料，不影响其他平台。

---

## 🚀 快速开始

### 1. 下载应用

前往 GitHub Releases 获取正式版本：

**[下载猫の梦解析 v1.4.0](https://github.com/FuckyouImfine/DouyinParse-Android/releases)**

发布页面提供 APK 及对应的 `.sha256` 文件。

### 2. 安装应用

系统要求：

- Android 8.0（API 26）及以上。
- 建议使用 Android 14 及以上版本获得更好的兼容性。

ADB 安装示例：

```bash
adb install -r DouyinParse-v1.4.0-release.apk
```

安装前建议核对 APK 的 SHA-256 与发布页提供的校验文件一致。

### 3. 配置平台账号

进入：

`设置 → 账号`

根据使用的平台完成登录或 Cookie 导入。

### 4. 解析作品

1. 在抖音、小红书或快手复制作品分享文案。
2. 返回应用，自动读取剪贴板或手动粘贴。
3. 点击解析，等待作品信息及媒体资源加载。
4. 根据作品类型选择视频、图片或图集资源。

### 5. 保存媒体

- 视频：选择清晰度后下载。
- 图片：直接保存。
- 图集：支持多选批量下载。
- Live 图：预览并将图片与实况视频一起加入下载队列。

下载状态可在底部任务面板中查看，历史记录页面可管理最近 50 条解析记录。

---

## 🏗️ 技术架构

### 技术栈

| 技术 | 说明 |
| --- | --- |
| Java | Java 17 |
| Android SDK | API 26+ |
| UI | 原生 XML View |
| 数据持久化 | SQLite、SharedPreferences |
| 缓存 | L1 内存 + L2 SQLite |
| 网络 | 平台独立网络客户端 |
| 媒体保存 | Android MediaStore |
| 构建系统 | Gradle Wrapper |
| 构建插件 | Android Gradle Plugin |

### 项目结构

```text
app/src/main/java/com/douyinparse/app/
│
├── MainActivity.java
│
├── account/              # 平台账号及 Cookie 管理
│   ├── Cookie Provider
│   ├── Cookie 校验服务
│   └── 登录资料管理
│
├── cache/                # 解析缓存
│   ├── ParseRepository
│   ├── SingleFlight
│   ├── L1 / L2 缓存
│   └── 缓存策略
│
├── core/                 # 核心调度与公共能力
│   ├── 统一解析调度
│   ├── 平台识别与重定向
│   ├── 抖音协议与签名
│   ├── 公共数据模型
│   └── 网络安全策略
│
├── douyin/               # 抖音解析模块
│
├── xhs/                  # 小红书解析模块
│
├── kuaishou/             # 快手解析模块
│   ├── 链接识别
│   ├── Host 校验
│   ├── 网络客户端
│   ├── 页面解析
│   └── 数据模型
│
├── download/             # 统一下载模块
│   ├── 下载任务工厂
│   ├── 文件命名策略
│   └── 下载重定向策略
│
├── history/              # 历史记录
│
├── ui/                   # 用户界面
│   ├── 解析页面
│   ├── 历史页面
│   ├── 设置页面
│   ├── 登录页面
│   └── Cookie 管理页面
│
└── util/                 # 公共工具
    ├── 下载中心
    ├── 剪贴板
    ├── 偏好设置
    └── 格式化工具
```

应用采用单 Activity 架构，通过三个主要 Fragment 组织解析、历史和设置页面。

三平台解析引擎保持独立，通过统一解析调度和共享下载体系完成模块协作。

更多设计细节：

- [架构说明](docs/ARCHITECTURE.md)
- [构建指南](docs/BUILD_GUIDE.md)

---

## 🛡️ 安全与隐私

项目在账号凭据、网络请求和媒体下载环节设置了相应的安全边界。

### 本地数据保护

- Cookie 保存在应用私有 SharedPreferences 中。
- 关闭 Android 应用备份。
- 历史记录及缓存保存在应用本地目录。
- Cookie、Token 和签名参数不写入日志。
- 设置界面仅展示脱敏摘要。

### 网络安全

- `usesCleartextTraffic=false`，禁止明文 HTTP 流量。
- 页面 Host 与媒体 Host 分离管理。
- 快手媒体 Host 使用精确集合校验。
- 不使用通配符、父域自动推导或宽松后缀匹配。
- 每个媒体候选地址独立校验。

### 下载重定向安全

下载过程中对初始地址和每一跳重定向重新执行校验。

拒绝以下情况：

- 非 HTTPS 地址。
- 包含 userinfo 的 URL。
- 非默认端口。
- 尾随点及 IDN 混淆域名。
- 非法路径。
- 未知媒体 Host。
- 重定向循环或超过限制的重定向链。

无法确认安全性的地址采用 fail-closed 策略拒绝继续处理。

### 隐私边界

- 剪贴板自动识别功能可以关闭。
- 不向第三方自建服务上传 Cookie 或账号信息。
- 不收集或上传用户作品数据。
- 不提供批量抓取或商业分发能力。

---

## 🧪 测试与质量验证

当前项目测试基线：

<p align="center">
  <strong>71 个测试套件</strong>
  &nbsp;·&nbsp;
  <strong>455 个测试用例</strong>
  &nbsp;·&nbsp;
  <strong>0 Failures</strong>
  &nbsp;·&nbsp;
  <strong>0 Errors</strong>
  &nbsp;·&nbsp;
  <strong>0 Skipped</strong>
</p>

测试执行命令：

```bash
gradlew :app:testDebugUnitTest --console=plain --no-build-cache --rerun-tasks
```

主要覆盖范围：

| 测试模块 | 覆盖内容 |
| --- | --- |
| 平台解析 | 三平台解析与统一入口 |
| 缓存系统 | L1、L2、SingleFlight |
| 快手解析 | 精确 Host 策略、媒体候选回退 |
| 下载模块 | 重定向校验、路径校验 |
| Cookie | 凭据校验、脱敏 |
| 历史记录 | 本地记录管理 |
| 图集 | 预览与保存 |
| UI | 页面及交互逻辑 |

此外，Android 14 真机已覆盖视频、单图、多图图集的解析与下载流程。

完整测试结果见：

[docs/TEST_REPORT.md](docs/TEST_REPORT.md)

---

## 🔧 开发与构建

### 环境要求

| 环境 | 版本 |
| --- | --- |
| JDK | 17 或更高 |
| Gradle Wrapper | 9.9.4 |
| Android Gradle Plugin | 9.5.3 |
| Android SDK Platform | 36 |
| Android Build Tools | 36.1.0 |

Android Studio 自带的 JBR 可直接使用。

### 获取源码

```bash
git clone https://github.com/FuckyouImfine/DouyinParse-Android.git
cd DouyinParse-Android
```

### 执行测试

Windows：

```bat
gradlew.bat :app:testDebugUnitTest --console=plain --no-build-cache --rerun-tasks
```

macOS / Linux：

```bash
./gradlew :app:testDebugUnitTest --console=plain --no-build-cache --rerun-tasks
```

### 构建 APK

Windows：

```bat
gradlew.bat :app:assembleDebug
gradlew.bat :app:assembleRelease
```

macOS / Linux：

```bash
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
```

### Release 签名配置

Release 签名通过项目根目录的本地 `keystore.properties` 配置。

项目提供：

- `keystore.properties.example`：签名配置模板。
- `keystore/`：本地签名文件目录。

以下内容已加入 `.gitignore`，禁止提交到仓库：

- `keystore.properties`
- `keystore/`
- `local.properties`
- `*.jks`
- `*.keystore`

未配置签名时，Release 产物为未签名 APK。

详细构建步骤：

[docs/BUILD_GUIDE.md](docs/BUILD_GUIDE.md)

---

## ⚠️ 已知限制

1. **平台接口变化**：平台可能随时调整页面结构、接口协议、签名算法及风控策略，可能导致解析失败。
2. **快手 Cookie 检测**：目前仅执行本地凭据格式校验，不代表服务端登录状态有效。
3. **CDN 地址有效期**：部分媒体地址可能过期或被平台回收，下载返回 401、403 或 410 时建议刷新解析。
4. **硬件解码兼容性**：已覆盖 H264/HEVC 候选选择及回退逻辑，但未逐一验证全部清晰度和编码组合在所有机型上的硬件解码兼容性。
5. **平台限制**：实际解析结果取决于平台接口、账号权限、Cookie 有效性及网络环境。

---

## 📚 项目文档

| 文档 | 内容 |
| --- | --- |
| [CHANGELOG.md](CHANGELOG.md) | 版本更新记录 |
| [ARCHITECTURE.md](docs/ARCHITECTURE.md) | 系统架构及模块职责 |
| [BUILD_GUIDE.md](docs/BUILD_GUIDE.md) | 环境配置与构建指南 |
| [TEST_REPORT.md](docs/TEST_REPORT.md) | 自动化测试与质量报告 |
| [RELEASE_REPORT.md](docs/RELEASE_REPORT.md) | 版本发布记录 |
| [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) | 第三方组件与上游声明 |
| [LICENSE](LICENSE) | MIT 开源协议 |

---

## 🙏 上游项目与致谢

本项目在开发过程中参考了以下开源项目：

### 抖音解析

[DLWangSan/douyin_parse](https://github.com/DLWangSan/douyin_parse)

采用 MIT License。

参考其抖音解析协议、参数拼接顺序及签名算法。Android 端使用 Java 独立实现 UI、登录、下载、历史记录和 Cookie 管理，不打包或调用 Python 代码。

### 小红书解析

[Andy-SoulShell/xhs-downloader](https://github.com/Andy-SoulShell/xhs-downloader)

参考其公开页面解析规则。未复制其 Android 独立 UI、下载中心或历史页面。

详细第三方声明见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

### 快手解析

快手解析模块采用独立 Java 实现，复用项目现有的统一解析调度、缓存、下载、历史和 UI 体系，不引入外部 Python 运行时。

感谢所有上游项目作者及开源社区贡献者。

---

## ⚖️ 免责声明

本项目仅用于个人学习与技术研究，包括协议分析和 Android 工程实践。

- 请勿将本项目用于批量抓取、未经授权的二次分发或商业用途。
- 下载内容的版权归原作者所有。
- 使用者应遵守相关平台服务协议及所在地法律法规。
- 平台接口、签名及风控策略可能随时发生变化。
- 本项目与抖音、小红书、快手官方均无关联。

---

## 📄 License

本项目采用 [MIT License](LICENSE) 开源。

Copyright © DouyinParse-Android Contributors.
