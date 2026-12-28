# 测试报告

- 项目：猫の梦解析（DouyinParse-Android）
- 版本：1.4.0（versionCode 20）
- 报告日期：2026-12-29（UTC+8）
- 发布候选 APK：`172c06c2d345691e4d561f8fde4b9927729e625c02a803907aa53d9440c1c9f1`（6,798,219 bytes，G4-P1.5 真机验证包）

本文档严格区分**自动化测试**、**真实网络/真机验证**与**用户人工验证**结果；未执行的测试不标为通过。

## 1. 自动化测试（Agent 执行）

### 1.1 执行命令与结果

| 步骤 | 实际命令 | 退出码 | 结果 |
| --- | --- | --- | --- |
| 清理 | `gradlew.bat clean --console=plain --no-build-cache` | 0 | BUILD SUCCESSFUL in 6s |
| 全量单元测试 | `gradlew.bat :app:testDebugUnitTest --console=plain --no-build-cache --rerun-tasks` | 0 | BUILD SUCCESSFUL in 2m；**71 suites / 455 tests / 0 failures / 0 errors / 0 skipped** |
| Release 构建（保留构建日志） | `gradlew.bat :app:assembleRelease --console=plain --no-build-cache` | 0 | BUILD SUCCESSFUL in 40s；47 tasks（46 executed，1 up-to-date）；`lintVitalRelease` 通过 |
| Release Lint | `gradlew.bat :app:lintRelease --rerun-tasks --no-build-cache --console=plain` | 0 | BUILD SUCCESSFUL in 52s；311 Warning / 0 Error / 0 Fatal（主要为 `UnusedResources` 214、`HardcodedText` 29、`SetTextI18n` 11 等风格/资源提示） |

说明：以上命令执行于 G4-P1.5 源码基线（含测试夹具脱敏）的 clean 工作区；本轮 G5 仅新增/更新文档，不修改 `app/src` 生产代码。提交前 2026-12-29 再次执行 `:app:testDebugUnitTest --console=plain --no-build-cache --rerun-tasks`：exit 0，BUILD SUCCESSFUL in 2m 6s，71 suites / 455 tests / 0 failures / 0 errors / 0 skipped（日志 `g5-testDebugUnitTest.log`）。测试摘要日志：`delivery-v1.0-test-summary.txt`（`suites=71 tests=455 failures=0 errors=0 skipped=0`）。

### 1.2 专项覆盖矩阵（T01–T20）

对照 G4-P1.5 快手专项测试与安全测试要求（对应测试源码位于 `app/src/test/java/com/douyinparse/app/`）：

| 编号 | 测试项目 | 自动化结果 | 覆盖说明 |
| --- | --- | --- | --- |
| T01 | 快手真实视频解析 | PASS | Parser / Adapter 生产调用链测试，真实页面结构夹具与真机样本对照 |
| T02 | 快手单图解析 | PASS | App 分享页 `photo` / `coverCandidates` / `ext_params.single` 路径 |
| T03 | 快手多图图集解析 | PASS | `atlas` 同级结构与 `cdnList`、顺序、逐张校验、缺失即整条失败 |
| T04 | H264 地址选择 | PASS | 清晰度表示与 `photoUrl` 主链优先选择 |
| T05 | HEVC 地址选择 | PASS | H264 不可用时回退 HEVC |
| T06 | backupUrl 回退 | PASS | 主链不可信/无效时选取 `backupUrl` 可信候选 |
| T07 | 多候选地址选择 | PASS | 多清晰度/多 CDN 候选逐一校验并选首个可信项 |
| T08 | 未知 Host 拒绝 | PASS | 未在白名单的 Host 不被接受 |
| T09 | 相似域名拒绝 | PASS | 相似拼写/后缀域名拒绝 |
| T10 | 兄弟子域拒绝 | PASS | 不进行父域推导，兄弟子域不放行 |
| T11 | 非法端口拒绝 | PASS | 非默认端口拒绝 |
| T12 | 尾随点及 IDN 安全测试 | PASS | 尾随点、IDN/非法编码 Host 拒绝 |
| T13 | 缓存安全校验 | PASS | 不可信媒体 URL 不进入有效缓存 |
| T14 | 缓存策略变化后重新校验 | PASS | 策略快照变化后重新执行校验，不沿用旧信任 |
| T15 | 下载初始 Host 校验 | PASS | `DownloadRedirectPolicy.validateInitial` 校验 |
| T16 | 跨域重定向校验 | PASS | 快手与通用平台逐跳 Host 校验 |
| T17 | 重定向循环及异常处理 | PASS | `visited` 循环检测、次数上限与非法 Location 拒绝 |
| T18 | 解析、缓存、下载策略一致性 | PASS | 三处共用 `KuaishouHostPolicy` 与 `checkMediaUrl` |
| T19 | Cookie 与签名参数日志脱敏 | PASS | 日志/摘要/缓存不含明文 Cookie 或签名 query |
| T20 | 抖音和小红书回归 | PASS | 抖音、小红书解析/下载命名/登录 Cookie/UI 套件通过；用户人工验证见第 4 节 |

未删除或弱化既有 fail-closed 断言；合法地址放行与非法地址拒绝均由成对用例验证。

### 1.3 主要测试套件类别

- 统一解析与平台识别：`PlatformDetector`、短链重定向、统一结果模型、UI 入口。
- 快手：链接解析、Host 策略、HTML 解析、网络请求头、Adapter 并发与取消、缓存/下载一致性。
- 小红书：网页解析、Cookie 存储与校验、平台隔离、UI 回归。
- 缓存：L1/L2、SQLite 分片、SingleFlight 并发、刷新/取消、安全校验。
- 下载：命名策略、重定向策略、MediaStore 落盘校验、任务工厂、预览联合保存。
- 历史、Cookie 脱敏、登录 UI、浅色主题与布局约束。

## 2. 构建与 APK 验证（Agent 执行）

| 项目 | 结果 | 证据 / 说明 |
| --- | --- | --- |
| clean 后全量测试 | PASS | 71 suites / 455 tests（见 1.1） |
| `assembleRelease` | PASS | exit 0；`lintVitalRelease` 通过 |
| `lintRelease` | PASS（0 Error / 0 Fatal） | 311 Warning，未发现阻断发布错误 |
| `apksigner verify --verbose --print-certs` | PASS | exit 0；APK Signature Scheme v2 = true；证书 SHA-256 `da88ecc3702d1971b763d41f8c4ad2ad68da960d64ac07996418bbf5b273fd3e` |
| `aapt2 dump badging` | PASS | `package: name='com.douyinparse.app' versionCode='20' versionName='1.4.0'`；minSdk 26；targetSdk 36 |
| `zipalign -c -v 4` | PASS | Verification successful |

**APK 复用说明**：G4-P1.5 真机验证通过的 APK（SHA-256 `172c06c2...0c1c9f1`，6,798,219 bytes）与后一轮重建 APK 生产源码一致；后续重建差异仅来自测试夹具脱敏与构建时间戳。按交付规范优先复用真机验证包，发布候选使用 `172c...`，并重新执行哈希、签名、包名版本与对齐校验。后一轮重建包哈希 `aaf29fe6...9f7b` 仅作为构建日志留痕，不作为发布资产。

## 3. 真机测试（Agent 执行，真实网络样本）

- 设备：vivo V2118A，Android 14 / OriginOS 4。
- 测试包：1.4.0（20），APK SHA-256 `172c06c2d345691e4d561f8fde4b9927729e625c02a803907aa53d9440c1c9f1`，6,798,219 bytes；设备安装后包内哈希与本地一致。
- 证据目录（工作区外）：`g4p1.5-device-evidence-20261229\`；真机阶段备份：`g4p1.5-device-backup-20261229\`。

### 3.1 快手核心流程

| 项目 | 真实样本 | 解析结果 | 下载/保存结果 |
| --- | --- | --- | --- |
| 视频 1 | `https://www.kuaishou.com/short-video/3xgazs48yvdbytc` | 成功：视频 · 2:44 / 鲸鱼电影 | 100%；`Movies/猫の梦/IMG_96430.mp4`，28,177,320 bytes，960×720 |
| 视频 2 | `https://www.kuaishou.com/short-video/3xgcpnkzc7gmai6` | 成功：视频 · 2:43 / 老丈人说车；缓存命中后「刷新解析」成功刷新 | 100%；`Movies/猫の梦/IMG_39874.mp4`，52,687,106 bytes，720×1280 |
| 单图 | `https://v.m.chenzhongtech.com/fw/photo/3xxkqegxgaex5aw?photoId=3xxkqegxgaex5aw` | Accept 头修复后成功：图片 / 白羊王 | 100%；`Pictures/猫の梦/IMG_01410.jpg`，1,949,943 bytes，3024×4032 |
| 真实图集 1 | `https://v.m.chenzhongtech.com/fw/photo/3xzpwa36ciwcb6i?photoId=3xzpwa36ciwcb6i` | `HORIZONTAL_ATLAS` 修复后成功：图集 · 29 张 | 多选全量下载 29/29 完成，MediaStore 新增 29 张 |
| 真实图集 2 | `https://v.m.chenzhongtech.com/fw/photo/3xtvr4vf4ts5ze2?photoId=3xtvr4vf4ts5ze2` | 修复前误判单图；修复后命中旧缓存仍显示旧结果，点击「刷新解析」后成功更新为图集 · 30 张 | 未对 30 张全部再次落盘（29 张样本已完整落盘） |

真机阶段发现并修复的真实缺陷：

1. App 分享页 `Accept` 过窄导致返回空 `window.INIT_STATE`；
2. 真实 `HORIZONTAL_ATLAS` 页面 `atlas` 与 `photo` 同级且 `singlePicture=true` 导致误判单图。

### 3.2 缓存、历史与边界

- 缓存命中后展示“已使用本地解析结果”；点击「刷新解析」走网络并显示“已刷新解析结果”。
- 历史页保留最近 50 条上限；冷启动后从历史恢复 29 张图集正常显示。
- 已知 UI 观察：错误页之后立即点历史单图曾同屏残留旧错误卡片；冷启动后恢复图集正常。该问题不影响解析/缓存正确性，本轮未修改 UI。
- 第三方悬浮窗 `com.phoenix.read` 曾遮挡下载按钮，强停该第三方应用后测试继续；非本应用缺陷。

### 3.3 真机未单独触发项

- HEVC-only 真实样本、主地址失败时 `backupUrl` 回退、逐清晰度强制切换：真机未单独注入/触发，由自动化 T04–T07 覆盖。
- 图集分页/分段字段：已观测真实页面为单页 `atlas.list`，未观测到分页字段；保留 100 项上限保护，未虚构分页实现。
- 抖音、小红书在 G4-P1.5 真机阶段仅验证链接识别与未登录门禁；随后由用户人工补充验证见第 4 节。

## 4. 用户人工验证（非 Agent 采集）

2026-12-29，用户在真机 App 内**手动添加抖音、小红书、快手 Cookie** 后反馈：

1. 三个平台的 Cookie「检测有效性」均验证通过；
2. 三个平台的作品解析均成功。

边界说明：

- 该项属于用户人工操作反馈，Agent 未采集对应的真机截图、日志或解析样本；
- 不能扩大表述为三平台下载、预览、图集全链路由 Agent 在本轮逐一验证；
- 快手「检测有效性」按实现仅为本地登录凭据格式校验（界面明确提示未联网核验登录态）；用户反馈解析成功进一步佐证所填写 Cookie 在实际请求中可用；
- 抖音与小红书 Cookie 检测为联网探测。

## 5. 结论与未覆盖边界

| 类别 | 结论 |
| --- | --- |
| 自动化测试（Agent） | **PASS**：71 suites / 455 tests，0 failures |
| 安全边界测试（T08–T19） | **PASS**（自动化） |
| 快手真实网络样本（Agent） | **PASS**：2 视频、1 单图、2 真实图集（29/30 张）；29 张图集与视频/单图落盘 |
| 三平台手动 Cookie 校验与解析（用户） | **用户反馈通过**，无 Agent 侧截图/日志 |
| 真机全量矩阵逐项触发 | **未完全执行**：HEVC-only、`backupUrl` 故障注入、图集分页未在真机单独触发 |
| 真机安装/卸载/静态全量回归（G5 轮次） | 未在本轮重新执行（依据用户禁止事项，仅复用已验证 APK 与既有真机结果） |

完整真机过程、命令与证据索引见此前 `G4-P1.5_真机测试报告.md`（工作区外审计文档）。