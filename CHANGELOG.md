# 更新日志

## v1.4.0（versionCode 20，2026-12-29）

本版本在既有视频、图集与 Live 图能力基础上，完成小红书与快手接入、统一解析缓存、浅色 UI 重构及安全策略统一。当前发布候选包为 G4-P1.5 真机验证通过的 1.4.0（20）构建。

### 新增与接入

- **快手平台接入**：支持快手分享短链、PC 详情页（`/short-video/`）与 App 分享页（`/fw/photo/`）链接识别；独立 `KuaishouHostPolicy`、页面解析器、网络客户端与数据模型，复用统一解析结果、缓存、历史、下载中心和 UI。
- **快手视频解析**：按 H264 优先、HEVC 回退提取多清晰度候选，支持 `videoResource.h264` / `hevc`、`photoUrl` / `photoH265Url`、`mainMvUrls` 及每档清晰度的 `backupUrl`（主地址 + 备用地址逐候选校验，主地址不可用时安全回退）。
- **快手单图与多图图集**：支持 `ext_params.single` / `singlePicture` 单图分支与 `atlas` / `ext_params.atlas` 图集分支；兼容 `atlas.cdn`、`cdnList` 字符串/对象结构；保留原始图片顺序，逐张校验图片媒体 Host，任一张缺少可信候选时整条 fail-closed。
- **小红书解析**：接入独立解析引擎与统一平台识别，复用解析页、历史、下载与设置入口；小红书登录与 Cookie 保持独立管理。
- **解析缓存**：L1 内存缓存（16 条）+ L2 SQLite 缓存（100 条、总容量上限 20 MB、单条上限 5 MB）；元数据 TTL 7 天、硬保留 30 天；支持 SingleFlight、短链别名解析、二次缓存复查、Refresh 强制刷新与取消隔离；仅成功结果写入缓存。
- **下载任务工厂**：三平台统一由 `DownloadTaskFactory` 从解析结果构建下载任务，命名和扩展名复用 `DownloadNamingPolicy`；支持图集多选、全屏预览保存与 Live 图联合下载。

### 修复

- **快手 App 分享页解析修复（Accept 头）**：`KuaishouNetworkClient` 仅对 App 落地页 Host 使用完整 Chrome `Accept` 请求头，修复因响应仅返回 `text/html` 导致页面缺少 `window.INIT_STATE`、单图解析失败的问题。
- **`HORIZONTAL_ATLAS` 图集解析修复**：真实图集页面 `atlas` 与 `photo` 同级且 `photo.singlePicture` 仍为 `true`；解析器改为先判断 `atlas` 再判断单图，避免把 29/30 张图集误判为单图并静默返回首张。
- **图集批量下载修复**：图集多选/批量任务逐张校验图片 Host 并提交统一下载中心，真机 29 张图集下载 29/29 完成；缓存旧单图记录可通过「刷新解析」纠正为完整图集。
- **精确媒体 Host 安全校验**：恢复快手 `P1-01/P1-02/P1-03`；`KuaishouHostPolicy` 按视频 / 图片 / 封面用途维护精确 Host 集合，新增不可变 `PRODUCTION_MEDIA_POLICY` 与 `checkMediaUrl`，解析、缓存、下载三处统一校验；禁止通配符、父域推导、`endsWith`/`contains` 宽松匹配。
- **D-01**：修复 `DownloadRedirectPolicy.normalize` 尾随点规范化不一致，统一拒绝带尾随点 Host。
- **D-02**：统一 `ParseCacheValidator` 与 Parser 的快手媒体路径安全检查，缓存命中、写入、恢复与下载均执行同一安全判定。
- **下载重定向安全**：快手初始地址及每一跳重定向均重新按用途校验；跨域重定向、相对路径、重定向循环、超限与异常均 fail-closed；旧无用途入口对快手拒绝放行。
- **安全与隔离加固**：统一桌面 Chrome 159 UA；加强 DNS/URL 校验、WebView Cookie 生命周期与三平台域名隔离；Cookie、签名参数日志脱敏。

### 界面与交互

- 仅保留浅色主题，采用原生 Java + XML View；设置页账号卡片合并三平台登录、平台状态与 Cookie 管理；底部悬浮胶囊导航保持现有布局与尺寸比例。
- 图集预览支持左右切换、缩放拖动、下滑关闭、页码指示、当前图片保存；Live 图静音循环播放，轻点暂停/继续，保存时静态封面与实况视频一起入队。
- 预览页点击「保存这张」后不关闭预览、不自动跳转下载页，加入下载队列并提示；支持连续保存多张。
- 解析成功后自动清空输入框并保留结果与历史；复制文案过滤 `#话题` 标签；支持系统分享入口与内置 Cookie 教程。

### 验证结果

- **自动化测试**：clean 构建后 `:app:testDebugUnitTest --console=plain --no-build-cache --rerun-tasks` 通过，**71 个测试套件 / 455 个用例，0 failures / 0 errors / 0 skipped**。
- **构建与静态检查**：`:app:assembleRelease`（含 `lintVitalRelease`）通过；`:app:lintRelease` 0 Error / 0 Fatal。
- **真机测试（vivo V2118A，Android 14 / OriginOS 4）**：使用 1.4.0（20）真机验证 APK，快手视频 2/2、真实单图 `3xxkqegxgaex5aw`、真实多图图集 `3xzpwa36ciwcb6i`（29 张，29/29 下载完成）与 `3xtvr4vf4ts5ze2`（30 张）解析及下载通过；D-01/D-02、缓存/历史、刷新纠正等专项验证通过。
- **用户手动 Cookie 验证（用户反馈）**：用户在应用内手动添加抖音、小红书、快手 Cookie 后，三平台「检测有效性」均通过且解析成功；该项为用户人工反馈，未采集截图或日志。

### 已知问题与限制

- 快手 Cookie 检测为本地登录凭据格式校验，不联网核验服务端登录态；实际能否解析以作品请求结果为准。
- 平台页面结构、签名与风控策略可能随时变化，接口失效时解析失败属于正常现象。
- 未逐一验证全部清晰度/编码在每款机型上的硬件解码兼容性；视频下载后播放效果受系统解码器影响。

## v1.3.15（versionCode 19）

- 发布版本 1.3.15。
- 包含视频 / 图集 / Live 图解析、清晰度选择、图集多选下载、本地历史、扫码 / 短信登录与 Cookie 管理。

## v1.4.0 早期构建（versionCode 20，2026-12-16，历史记录）

### 新增

- 图集预览界面重写：顶部关闭与计数胶囊、Live 徽标、底部操作舱、圆点页码窗口、缩放胶囊、加载与错误卡片。
- Live 图自动静音循环播放，支持轻点暂停/继续、翻页切换与后台释放播放器。

### 优化

- 解析页统一抖音分享链接校验，自动剪贴板与手动粘贴共用 `DouyinLinks.validate()`。
- 图集预览「保存这张」不关闭预览、不跳转下载页；新增 `PreviewSaveCoordinator` 处理防重复点击和 Live 图联合提交。
- 解析成功后自动清空输入框并保留结果与历史，解析失败保留输入便于重试。

### 验证

- JVM / Robolectric 单元测试 61 项全部通过；Release APK 在 vivo V2118A（Android 14）完成安装、解析、预览、实况播放与保存验证。