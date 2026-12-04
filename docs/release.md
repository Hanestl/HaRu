# HaRu Android 发布流程

## 1. 一次性准备签名密钥

正式发布必须始终使用同一把私钥。密钥库、密码和 `android/key.properties` 不得提交到 Git，也不要通过聊天、Issue 或构建日志传递。

```powershell
New-Item -ItemType Directory -Force -Path 'D:\work\HaRu\secure' | Out-Null
keytool -genkeypair `
  -keystore 'D:\work\HaRu\secure\HaRu-release.jks' `
  -alias flule34 `
  -keyalg RSA `
  -keysize 4096 `
  -validity 10000
```

使用项目根目录下本地未跟踪的 `secure\HaRu-release.jks`，再从 `android\key.properties.example` 创建未跟踪的 `android\key.properties`，其中 `storeFile` 指向该密钥库。发布前至少保留两份加密离线备份；丢失私钥后，已安装用户将无法无缝升级到新签名。

## 2. 本地 Release 构建

使用 Flutter 3.50.1 和 Temurin JDK 21。将 `JAVA_HOME` 指向 JDK 21，再执行与 CI 一致的检查。

```powershell
& 'D:\Programs\sdks\flutter-3.50.1\bin\dart.bat' format --output=none --set-exit-if-changed lib test tool
& 'D:\Programs\sdks\flutter-3.50.1\bin\flutter.bat' analyze --no-pub
& 'D:\Programs\sdks\flutter-3.50.1\bin\flutter.bat' test --no-pub
& 'D:\Programs\sdks\flutter-3.50.1\bin\dart.bat' run tool\check_sensitive_files.dart
$cronetDefine = [Convert]::ToBase64String(
  [Text.Encoding]::UTF8.GetBytes('cronetHttpNoPlay=true')
)
Set-Location android
.\gradlew.bat :app:lintDebug --no-daemon "-Pdart-defines=$cronetDefine"
Set-Location ..
```

以下示例使用 2.7.0 和构建号 52。每次发布时，从 `pubspec.yaml` 读取版本号和递增后的原始构建号。
更新版本号时同步 `lib/core/config/app_build_config.dart` 中的 `AppBuildConfig.appUserAgent`。

```powershell
$flutter = 'D:\Programs\sdks\flutter-3.50.1\bin\flutter.bat'
$version = '2.7.0'
$buildNumber = '52'
$commit = git rev-parse HEAD
$buildTime = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ')

& $flutter build apk `
  --release `
  --split-per-abi `
  --target-platform android-arm64 `
  --obfuscate `
  --dart-define=cronetHttpNoPlay=true `
  --split-debug-info=build\symbols `
  --build-name=$version `
  --build-number=$buildNumber `
  --dart-define=FLULE34_UPDATE_API_URL=https://api.github.com/repos/Hanestl/HaRu/releases `
  --dart-define=FLULE34_REPOSITORY_URL=https://github.com/Hanestl/HaRu `
  --dart-define=FLULE34_FLUTTER_VERSION=3.50.1 `
  --dart-define=GIT_COMMIT=$commit `
  --dart-define=BUILD_TIME=$buildTime
```

只输出 `arm64-v8a` APK。项目不再构建或发布 `armeabi-v7a` 与 `x86_64` 版本。

## 3. 签名与完整性校验

```powershell
$buildTools = Get-ChildItem 'D:\Programs\Android\android-sdk\build-tools' -Directory |
  Sort-Object Name -Descending |
  Select-Object -First 1

& (Join-Path $buildTools.FullName 'apksigner.bat') verify `
  --verbose `
  --print-certs `
  'build\app\outputs\flutter-apk\app-arm64-v8a-release.apk'

Get-ChildItem 'build\app\outputs\flutter-apk\*-release.apk' |
  Get-FileHash -Algorithm SHA256

# 一次检查签名、包名、ABI、ELF 调试 section 和 SHA256
.\tool\verify_release.ps1
```

首次公开发布后，把证书 SHA256 指纹记录在 GitHub Release 说明中。后续版本必须核对指纹完全一致。

## 4. GitHub Actions Secrets

Release 工作流需要以下仓库 Secrets：

- `ANDROID_KEYSTORE_BASE64`：JKS 文件的 Base64 文本；
- `ANDROID_KEYSTORE_PASSWORD`；
- `ANDROID_KEY_ALIAS`；
- `ANDROID_KEY_PASSWORD`。

Windows 生成单行 Base64：

```powershell
[Convert]::ToBase64String(
  [IO.File]::ReadAllBytes('D:\work\HaRu\secure\HaRu-release.jks')
) | Set-Clipboard
```

推送形如 `v2.7.0` 的已审核标签后，工作流会先校验标签版本与 `pubspec.yaml` 一致，再使用其中显式维护的构建号运行测试、只构建 arm64 APK、生成 SHA256、生成公开仓库构建证明并创建 GitHub Release。每次发布必须递增构建号，确保已安装用户可以覆盖升级。若 `docs/releases/<标签>.md` 存在，工作流会把它作为逐条 Release 说明。符号文件只作为 Actions artifact 保存，不上传到公开 Release。

## 5. 发布前验收

1. `dart format`、`flutter analyze` 和全部测试通过；
2. Drift 生成文件与仓库一致；
3. arm64 Release APK 通过 `apksigner verify`，且包内只含 `arm64-v8a` 原生库；
4. 在 Android 10、12、14、16 至少各完成一次安装/升级、登录、播放、公共目录下载和退出回归；
5. 从旧版本覆盖安装后数据库迁移成功，账号数据没有串用；
6. 更新页指向当前仓库，Release APK、SHA256、版本号和签名指纹一致；
7. 检查 Release 中不包含密钥库、`key.properties`、Cookie、真实账号或符号文件。
