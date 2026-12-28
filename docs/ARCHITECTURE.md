# 架构说明

本文档描述猫の梦解析 1.4.0 当前源码中实际存在的结构、调用链与安全边界。所有路径均相对于仓库根目录 `DouyinParse-Android/`。

## 1. 总体结构

- **客户端形态**：单 Activity + 三个主 Fragment（解析 / 历史 / 设置）+ 悬浮底部导航；仅浅色主题，原生 Java 17 + XML View + ViewBinding。
- **核心原则**：平台专属解析器只负责各自平台的链接识别、页面获取、字段解析与媒体候选提取；解析缓存、统一下载中心、下载命名、历史记录、预览、Cookie 仓储与 UI 全部复用既有实现。
- **数据流**：

```text
ParseFragment / HistoryFragment / 系统分享
        │
        ▼
ParseRepository（L1/L2 缓存、SingleFlight、submit/refresh/loadCached）
        │
        ▼
UnifiedParser（PlatformDetector → PlatformRedirectResolver → ParserAdapter）
        ├── DouyinParserAdapter  ──► DouyinApi / DouyinParser ──► Aweme / Quality / Album
        ├── XhsParserAdapter     ──► XhsNetworkClient / XhsHtmlParser ──► XhsWorkData
        └── KuaishouParserAdapter──► KuaishouNetworkClient / KuaishouHtmlParser ──► KuaishouWorkData
        │
        ▼
UnifiedParseResult（统一字段 + 平台扩展对象）
        ├── ParseCacheValidator / ParseCacheStore（仅成功且通过安全校验的结果入库）
        ├── HistoryStore（最近 50 条摘要）
        └── DownloadTaskFactory ──► DownloadCenter ──► Downloader（MediaStore）
```

## 2. 统一入口与调度

| 职责 | 源码位置 | 说明 |
| --- | --- | --- |
| 平台识别 | `app/src/main/java/com/douyinparse/app/core/platform/PlatformDetector.java` | 精确 Host 判断平台；抖音与小红书短链需要重定向核实；快手使用 `KuaishouHostPolicy` 页面精确 Host 集合 |
| 短链重定向 | `core/platform/PlatformRedirectResolver.java` | 最多 5 跳；每跳重新按平台规则校验目标 Host 与协议；返回规范化路由结果 |
| 统一调度 | `core/parser/UnifiedParser.java` | `inspect()` 只做本地校验；`parse()` 负责代数取消、可选重定向、Adapter 分发与回调隔离；快手路径要求外层传入共享 `RequestDeadline` |
| 适配器接口 | `core/parser/ParserAdapter.java` | 统一 `supports()` 与 `parse()`；Kuaishou 额外支持带 `RequestDeadline` 的重载 |
| 统一结果 | `core/model/UnifiedParseResult.java` | 统一标题、作者、封面、媒体项、清晰度，同时保留 `douyinAweme`、`xhsData`、`kuaishouData` 扩展对象，避免字段丢失 |

## 3. 平台解析模块

### 3.1 抖音

- **入口**：`douyin/adapter/DouyinParserAdapter.java`（由 `UnifiedParser` 调度）。
- **核心**：`core/DouyinApi.java` 负责参数拼接、风控签名（`core/Abogus.java`、`core/Xbogus.java`、`core/Sm3.java`、`core/Rc4.java`）与作品/账号资料请求；`core/DouyinParser.java` 将响应映射为 `Aweme`、`Quality`、`Album`。
- **链接校验**：`util/DouyinLinks.java` 对输入文本提取候选 URL，按精确域名集合校验并拦截多链接/伪装参数。
- **媒体能力**：视频清晰度分级、图集、Live 图（静态图与实况视频成对模型）；下载、预览复用统一下载中心与预览组件。

### 3.2 小红书

- **入口**：`xhs/adapter/XhsParserAdapter.java`（按实际包结构调度）。
- **网络与解析**：`xhs/network/XhsNetworkClient.java` 负责短链解析、页面抓取与统一 UA/Referer；`xhs/parser/XhsHtmlParser.java` 提取 `window.__INITIAL_STATE__` 并解析笔记数据，输出 `xhs/model/XhsWorkData.java` 及 `UnifiedMediaItem`。
- **Cookie 与登录**：`ui/XhsLoginWebActivity.java` 复用原生登录页 UI（二维码 / 网页登录 / 手动 Cookie）；`core/cookie/XhsCookieProvider.java` 将 Cookie 独立保存在 `xhs_platform_cookie` 偏好文件的 `xhs_cookie` 键；退出仅清理小红书域名会话。
- **信息边界**：解析器只读取页面实际字段，不伪造标题、作者或媒体地址；HTML 解析规则参考 MIT 上游，未复制其 Android 独立 UI 或下载流程。

### 3.3 快手

快手能力集中在 `kuaishou/` 与 `core/cookie/KuaishouCookieProvider.java`，不新建独立下载/缓存/历史/UI 子系统。

| 职责 | 源码位置 | 关键实现 |
| --- | --- | --- |
| 链接识别 | `kuaishou/link/KuaishouLinkResolver.java` | 仅 HTTPS、拒绝 userinfo/非默认端口/点段路径；支持 `v.kuaishou.com` 短链、`/short-video/{id}`、App 分享页 `/fw/photo/{token}` |
| 安全策略 | `kuaishou/security/KuaishouHostPolicy.java` | 页面/视频/图片/封面分开精确 Host 集合；`PRODUCTION_MEDIA_POLICY` 不可变快照；`checkMediaUrl(raw, purpose, policy)` 统一协议、端口、尾随点、IDN、路径与用途校验 |
| 网络客户端 | `kuaishou/network/KuaishouNetworkClient.java` | 解析 PC 页与 App 分享页；仅对 App 落地页 Host 使用完整 Chrome `Accept`；限制 HTML 最大 4 MiB，处理超时与取消 |
| 页面解析 | `kuaishou/parser/KuaishouHtmlParser.java` | PC：解析 `__APOLLO_STATE__`；App：定位 `window.INIT_STATE` 含 `photo` 的容器；视频、图集、单图分支分明 |
| 适配器 | `kuaishou/adapter/KuaishouParserAdapter.java` | 单 worker + 有界队列（容量 1）；共享 `RequestDeadline`；一次瞬时重试/回退；旧 generation 取消后不再发 Call；callback 在锁外执行 |
| 数据模型 | `kuaishou/model/KuaishouWorkData.java` | 保存作品字段、`parserVariant`（`pc-html`/`app-html`）、归一化摘要 `detailJson`，不写原始 HTML/Cookie/敏感 query |

**快手媒体解析顺序**

- **视频**：`videoResource.h264` / `mainMvUrls` 等 H264 清晰度表示（主地址 + `backupUrl`）→ `photoUrl` 主链/备用链 → `videoResource.hevc`（主地址 + `backupUrl`）→ `photoH265Url` 主链/备用链；逐候选调用 `checkMediaUrl(..., MediaPurpose.VIDEO, policy)`，选择首个可信地址。
- **图集**：App 容器优先读取与 `photo` 同级的 `atlas`，回退 `ext_params.atlas`；`atlas.list` 保留原始顺序，`atlas.cdn`/`cdnList` 兼容字符串与对象，逐项以 `MediaPurpose.IMAGE` 校验；任一项 `UNTRUSTED` 直接抛出 `KUAISHOU_MEDIA_UNTRUSTED` 整条 fail-closed，不返回不完整图集；上限 `MAX_GALLERY_ITEMS = 100`。
- **单图**：`ext_params.single`（对象或布尔）或 `photo.singlePicture` 为真时，从 `coverUrls` / 原图候选中逐个按 `MediaPurpose.IMAGE` 校验；不把封面 Host 或视频 Host 当作图片 Host 放行。
- **封面**：独立使用 `MediaPurpose.COVER` 校验，可信封面写入 `coverUrl`，否则留空，不影响主媒体判定。

## 4. 快手精确媒体 Host 策略

`KuaishouHostPolicy` 生产常量（全部精确匹配，无通配符、无父域推导）：

- `PAGE_TRUSTED`（8）：`kuaishou.com`、`www.kuaishou.com`、`v.kuaishou.com`、`kuaishou.cn`、`www.kuaishou.cn`、`v.kuaishou.cn`、`v.m.chenzhongtech.com`、`v.m.chenzhongtech.cn`
- `VIDEO_MEDIA_TRUSTED`（4）：`k0u3by39ycy17zw240ex964xea00x71bxx17z.djvod.ndcimgs.com`、`k0u3by39ycy16zw240ex964xea00x71bxx16z.djvod.ndcimgs.com`、`v1.kwaicdn.com`、`v23-3.kwaicdn.com`
- `IMAGE_MEDIA_TRUSTED`（2）：`p2.a.yximgs.com`、`p23.a.yximgs.com`
- `COVER_MEDIA_TRUSTED`（2）：同图片媒体集合

安全约束：

1. 页面作用域只能使用 `PAGE_TRUSTED`；媒体/下载作用域不能读取页面白名单。
2. 视频、图片、封面用途分别校验，跨用途不放行。
3. 每个候选地址（包括 `backupUrl`、清晰度候选、图集 CDN 候选）独立校验。
4. 仅 HTTPS；拒绝 userinfo、非默认端口、尾随点 Host、非法 IDN/编码、点段/危险路径。
5. `MEDIA_TRUSTED` 仅作为兼容旧接口的诊断并集，生产解析、缓存、下载统一消费 `PRODUCTION_MEDIA_POLICY` 与 `checkMediaUrl`。
6. 解析、`ParseCacheValidator`、`DownloadRedirectPolicy` 共用同一策略入口，避免三处清单漂移；策略变化后缓存恢复会重新执行当前策略校验，不沿用旧信任结果。

## 5. Cookie 管理

| 组件 | 源码位置 | 职责 |
| --- | --- | --- |
| 平台 Cookie 仓储 | `account/PlatformCookieRepository.java` | 注册 `DouyinCookieProvider` / `XhsCookieProvider` / `KuaishouCookieProvider`；隔离读写、指纹、revision、脱敏快照、退出时仅清理对应平台 |
| Cookie 校验服务 | `account/CookieValidationService.java` | 线程池串行校验；Cookie 变更时递增 generation 使在途校验失效，写回前校验 revision/指纹，主线程按 token 回调 |
| 抖音探测 | `CookieValidationService.DouyinProbe` | 隔离 `DouyinApi.getSelfProfile(cookie)` 联网验证并读取昵称头像 |
| 小红书探测 | `CookieValidationService.XhsProbe` | 独立 `XhsNetworkClient` 请求主页，按登录跳转/401/403/未登录状态判断 |
| 快手探测 | `CookieValidationService.KuaishouProbe` | 调用 `KuaishouCookieInspector.inspect(cookie)` 做本地主站登录凭据格式校验，明确提示“未联网核验登录态” |

Cookie 存储键：

- 抖音：`DouyinCookieProvider`（兼容既有抖音偏好键）
- 小红书：`xhs_platform_cookie` → `xhs_cookie`
- 快手：`kuaishou_platform_cookie` → `kuaishou_cookie`

Cookie 不写入日志、缓存 `detailJson`、文档或下载请求头（下载 `buildDownloadRequest` 仅带 UA 与平台自有域名 Referer，绝不带 Cookie/Authorization）。

## 6. 解析缓存

| 组件 | 源码位置 | 说明 |
| --- | --- | --- |
| 策略 | `cache/ParseCachePolicy.java` | `CACHE_TTL_MS = 7 天`、`HARD_RETENTION_MS = 30 天`、`L1_MAX_ENTRIES = 16`、`L2_MAX_ENTRIES = 100`、`L2_MAX_TOTAL_BYTES = 20 MB`、`L2_MAX_SINGLE_BYTES = 5 MB`、`MEDIA_URL_SOFT_WARN_MS = 24h`、payload 分块 32 KiB 字符、`SCHEMA_VERSION = 1`、`DATA_VERSION = 1` |
| 仓储 | `cache/ParseRepository.java` | `loadCached()` 纯本地只读；`submit()` 查 L1→L2，未命中才解析；`refresh()` 绕过新鲜度检查但复用 SingleFlight；失败保留旧缓存 |
| 并发合并 | `cache/ParseSingleFlight.java` | 同一缓存键合并并发请求；父子 Flight 隔离取消，普通提交不能提前完成强制刷新 |
| 持久化 | `cache/ParseCacheStore.java` | SQLite 存储 L2 分块 payload 与元数据；容量/条数淘汰；仅有成功结果可写入 |
| 一致性校验 | `cache/ParseCacheValidator.java` | 反序列化后校验平台、链接、媒体 URL 当前安全策略（快手逐用途重新校验），不可信内容不得命中有效缓存 |

缓存与历史独立：删除单条历史只删历史摘要；清空历史不清缓存。TTL 到期仅标记过期，不立即删除作品数据或自动联网重解析；用户主动刷新或解析才更新。

## 7. 下载、命名与保存

- **任务构建**：`download/DownloadTaskFactory.java`
  - `createForSelected(result, qualityIndex, selectionMode, selectedIndexes, cacheKey)`：结果页整批/选中下载；
  - `createForPreview(result, url, index, cacheKey)`：预览页「保存这张」，抖音 Live 图同时提交图片与实况视频；快手按 `UnifiedMediaItem` 原始 URL 匹配下载任务。
- **命名与目录**：`download/DownloadNamingPolicy.java` 三平台共用目录 `猫の梦`；按媒体类型由系统归入 `Movies/猫の梦` 或 `Pictures/猫の梦`；文件名清洗与冲突由 `DownloadNamingPolicy` / `Downloader` 处理。
- **重定向策略**：`download/DownloadRedirectPolicy.java`
  - 快手：初始地址和每一跳都先按原始字符串执行 `checkMediaUrl`/安全路径校验；相对 Location 仅允许安全相对路径；缺少 `MediaPurpose` 拒绝放行；
  - 抖音/小红书：可信域名精确集合 + `upgradeToHttpsIfTrusted` + `validate`；`MAX_REDIRECTS = 5`；拒绝尾随点、非法端口、userinfo 与未知 Host；
  - `visited` 集合检测循环，超限抛出 `REDIRECT_TOO_MANY`。
- **下载执行**：`util/DownloadCenter.java` `openStream()` 逐跳调用 `DownloadRedirectPolicy.resolveRedirect`；每跳重新构造请求头，不携带 Cookie；`DownloadCenter` 单次任务序列执行，已有任务时返回忙碌提示。
- **媒体库落盘**：`util/Downloader.java` 在 Android 10+ 使用 MediaStore `IS_PENDING=1` 插入并回查 `DISPLAY_NAME` / `RELATIVE_PATH`（Android 11+ `setIncludePending` 查询 pending 行），写完置 `IS_PENDING=0` 并校验可见性；Android 8/9 使用公共目录与传统存储权限（`maxSdkVersion=28`）。

## 8. 安全与隐私边界

- `core/security/NetworkAddressPolicy.java`：`SafeDns` 在 DNS 解析阶段拒绝回环、私网、链路本地、组播、保留等非公网地址，降低 SSRF 风险。
- `app/src/main/AndroidManifest.xml`：仅申请 `INTERNET`、`ACCESS_NETWORK_STATE` 与 Android 9 及以下写外部存储权限；`usesCleartextTraffic="false"`；`allowBackup="false"`；无导出业务 Activity（仅 `MainActivity` 启动与文本分享入口）。
- 日志脱敏：下载/解析错误只记录异常类型与安全诊断；Cookie、签名参数、完整 URL query 不写入文档、历史摘要或缓存 `detailJson`。
- 平台隔离：三平台 Cookie、WebView 会话、解析器与缓存类型分别隔离；退出某一平台不影响其他平台。

## 9. UI 与页面结构

- `MainActivity.java`：单 Activity，管理解析 / 历史 / 设置三页与底部悬浮胶囊导航，处理 `ACTION_SEND` 文本分享入口；仅浅色主题。
- `ui/ParseFragment.java`：链接输入、自动剪贴板、平台识别提示、解析结果/清晰度/图集展示、缓存状态、刷新解析、下载入口。
- `ui/HistoryFragment.java`：本地 50 条历史分组、搜索、恢复/重新解析、单条删除和清空。
- `ui/SettingsFragment.java`：账号卡片（三平台登录/Cookie 管理）、存储目录、自动剪贴板、教程等设置。
- 预览与下载：`ui/ImagePreviewDialogFragment.java`、`ui/LivePhotoView.java`、`ui/PreviewSaveCoordinator.java` 与下载任务弹层复用统一下载中心。

## 10. 构建与版本配置

- `app/build.gradle`：`namespace` / `applicationId = com.douyinparse.app`，`compileSdk 36`、`targetSdk 36`、`minSdk 26`，`versionCode 20`、`versionName "1.4.0"`；Java 17；Release 从本地 `keystore.properties` 读取签名配置；`lint { abortOnError true; checkReleaseBuilds true }`。
- 依赖：AppCompat 1.7.1、Material 1.12.0、ConstraintLayout 2.2.1、RecyclerView 1.4.0、OkHttp 4.12.0、Glide 4.16.0、ZXing Core 3.5.3；测试 JUnit 4.13.2、Robolectric 4.16.1、androidx.test:core 1.6.1。
- 详细环境与命令见 `docs/BUILD_GUIDE.md`；测试结果见 `docs/TEST_REPORT.md`。