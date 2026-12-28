# 构建指南

本文档对应当前仓库 1.4.0（versionCode 20）的真实 Gradle 配置，用于本地开发、单元测试和 Release 构建。

## 1. 环境要求

| 项目 | 版本 / 路径 |
| --- | --- |
| JDK | 17 或更高（`compileOptions` 为 Java 17；验证环境使用 Android Studio 自带 JBR OpenJDK 25.0.4.1） |
| Gradle | Wrapper 9.9.4（仓库自带 `gradlew` / `gradlew.bat`，无需全局安装） |
| Android Gradle Plugin | 9.5.3 |
| Android SDK Platform | 36（`compileSdk 36`、`targetSdk 36`） |
| Android Build Tools | 36.1.0（`apksigner`、`aapt2`、`zipalign`） |
| 最低运行系统 | Android 8.0（API 26） |
| 应用 ID / 版本 | `com.douyinparse.app` / `1.4.0`（versionCode `20`） |

本地 SDK 路径通过 `local.properties` 的 `sdk.dir` 指定，或使用环境变量 `ANDROID_HOME` / `ANDROID_SDK_ROOT`。`local.properties` 已被 `.gitignore` 忽略，不得提交。

## 2. 项目结构

```text
DouyinParse-Android/
├── app/
│   ├── build.gradle              # applicationId、SDK、版本、依赖、签名配置
│   └── src/
│       ├── main/java/com/douyinparse/app/  # 主源码（Java 17）
│       ├── main/res/                       # XML 布局、Drawable、String 等资源
│       └── test/java/com/douyinparse/app/  # JVM + Robolectric 单元测试
├── gradle/wrapper/               # Gradle Wrapper 9.9.4
├── build.gradle
├── settings.gradle
├── gradle.properties
├── keystore.properties.example   # 本地签名配置模板（无真实密钥）
├── local.properties              # 本地 SDK 路径（被忽略，不入库）
└── docs/                         # 项目文档与截图
```

## 3. 常用构建与测试命令

Windows（PowerShell / CMD）：

```bat
:: 设置 JDK（如未配置 JAVA_HOME；以 Android Studio 自带 JBR 为例）
set JAVA_HOME=C:\Program Files\Android\Android Studio\jbr

:: 清理后运行全部单元测试
gradlew.bat clean
gradlew.bat :app:testDebugUnitTest --console=plain --no-build-cache --rerun-tasks

:: Debug / Release 构建
gradlew.bat :app:assembleDebug
gradlew.bat :app:assembleRelease

:: Release 静态检查
gradlew.bat :app:lintRelease
```

macOS / Linux：

```bash
export JAVA_HOME=/path/to/jdk-17
./gradlew clean
./gradlew :app:testDebugUnitTest --console=plain --no-build-cache --rerun-tasks
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
./gradlew :app:lintRelease
```

说明：

- `:app:assembleRelease` 会触发 `lintVitalRelease`；`app/build.gradle` 配置 `lint.abortOnError = true`、`checkReleaseBuilds = true`。
- 单元测试配置 `includeAndroidResources = true`，堆上限 `2048m`；Robolectric 测试无需真机或模拟器。
- 测试结果与日志位于 `app/build/test-results/testDebugUnitTest/` 与 `app/build/reports/tests/testDebugUnitTest/`。
- 当前验证基线：71 个测试套件 / 455 个用例全部通过，详见 `docs/TEST_REPORT.md`。

## 4. Release 签名配置

仓库**不包含**签名证书、私钥或密码。首次构建签名 Release 时：

1. 复制模板：

   ```bash
   cp keystore.properties.example keystore.properties
   ```

2. 在本地 `keystore.properties` 中填写（只保存在本机，禁止提交）：

   ```properties
   storeFile=keystore/your-release.jks
   storePassword=<本地密码>
   keyAlias=<本地别名>
   keyPassword=<本地密码>
   ```

3. 如尚未创建证书，可用本机 `keytool` 生成（示例，实际参数自行保管）：

   ```bash
   keytool -genkeypair -v -keystore keystore/your-release.jks -alias <alias> \
     -keyalg RSA -keysize 2048 -validity 10000 \
     -dname "CN=DouyinParse, OU=App, O=Personal, L=Fuzhou, ST=Fujian, C=CN"
   ```

4. 执行 `gradlew.bat :app:assembleRelease`。未配置 `keystore.properties` 时，Release 构建为未签名 APK。

以下文件已被 `.gitignore` 排除：`keystore.properties`、`keystore/`、`*.jks`、`*.keystore`、`local.properties`、`*.apk`、`build/`、`app/build/`、`.gradle/`、`*.log`。请勿强制跟踪。

## 5. APK 产物与校验

构建产物路径：

```text
app/build/outputs/apk/release/app-release.apk
```

使用 Android SDK Build Tools 36.1.0 校验：

```bat
:: Windows（路径示例，按本机 SDK 位置调整）
set BT=%LOCALAPPDATA%\Android\Sdk\build-tools\36.1.0
certutil -hashfile app\build\outputs\apk\release\app-release.apk SHA256
"%BT%\apksigner.bat" verify --verbose --print-certs app\build\outputs\apk\release\app-release.apk
"%BT%\aapt2.exe" dump badging app\build\outputs\apk\release\app-release.apk
"%BT%\zipalign.exe" -c -v 4 app\build\outputs\apk\release\app-release.apk
```

```bash
# macOS / Linux
BT="$ANDROID_HOME/build-tools/36.1.0"
shasum -a 256 app/build/outputs/apk/release/app-release.apk
"$BT/apksigner" verify --verbose --print-certs app/build/outputs/apk/release/app-release.apk
"$BT/aapt2" dump badging app/build/outputs/apk/release/app-release.apk
"$BT/zipalign" -c -v 4 app/build/outputs/apk/release/app-release.apk
```

预期关键信息（1.4.0 发布候选）：

- `package: name='com.douyinparse.app' versionCode='20' versionName='1.4.0'`
- `sdkVersion:'26'`、`targetSdkVersion:'36'`
- `apksigner`：APK Signature Scheme v2 校验通过
- `zipalign -c -v 4`：Verification successful

## 6. 发布注意事项

- 版本号只在正式发布决策后修改 `app/build.gradle` 的 `versionCode` / `versionName`；不得同时修改签名证书或包名。
- 发布前必须执行完整测试、`assembleRelease`、`lintRelease` 与 APK 签名/哈希/对齐校验。
- 发布提交不得包含 Cookie、Token、API Key、密码、JKS、`local.properties`、`keystore.properties`、构建目录或本地缓存。
- 详细测试记录见 `docs/TEST_REPORT.md`，发布记录见 `docs/RELEASE_REPORT.md`。