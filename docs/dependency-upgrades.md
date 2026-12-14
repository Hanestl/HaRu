# Android 原生依赖维护

当前工程位于 [android](../android)。依赖声明见 [应用构建配置](../android/app/build.gradle.kts)，工具链版本见 [项目构建配置](../android/build.gradle.kts) 和 [Gradle Wrapper](../android/gradle/wrapper/gradle-wrapper.properties)。CI 使用 JDK 21，构建不依赖 Flutter 或 Dart。

每次只升级一组相关依赖，先比较运行时依赖树，再执行与 CI 一致的检查及 Release 构建：

```powershell
cd android
.\gradlew.bat :app:dependencies --configuration releaseRuntimeClasspath
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease
```

播放器、下载、存储或登录相关改动还需在专用设备上跑 `:app:connectedDebugAndroidTest`，复测后台播放、断点续传、旧数据升级与双站隔离。检查 [第三方声明](../THIRD_PARTY_NOTICES.md) 及应用内许可页。签名和版本码检查见 [发布流程](release.md)。

## 历史归档：Flutter 3.47 迁移

以下内容仅记录原 `chore/flutter-3.47` 分支的决策和当时的命令，不适用于当前原生工程。


> 本文最初是审查报告 P3-7 的落地物（2026-10-25，Flutter 3.44.8 基线）。2026-11-06 已在分支
> `chore/flutter-3.47` 上完成 Flutter 3.47.9 升级与一批主版本迁移，本文随之改写为“已执行记录 +
> 仍受限项 + 发布前回归清单”。新的候选版本请重新执行 `flutter pub outdated` 后补充。

## 0. 基本判断规则

- 同一批只动**一个主版本**依赖；每次升级后必须跑：
  ```bash
  flutter pub get
  dart run build_runner build
  dart format --output=none --set-exit-if-changed lib test tool
  flutter analyze --no-pub
  flutter test --no-pub
  dart run tool/generate_ui_localizations.dart --check
  ```
- 涉及原生插件（播放器、下载、存储、WebView、ML Kit）的升级，除了测试还要真机冒烟：登录 → 播放（含 HLS）
  → 下载（含后台与恢复）→ WebView 挑战页 → 语言识别 → 数据库读写。
- **不要**把 `drift` 和 `drift_dev` 升到不同版本，也不要只改一个。
- 升级原生插件后同步更新 `THIRD_PARTY_NOTICES.md` 的版本表，并确认 App 内许可证页仍能打开。

## 1. 2026-11-06 已完成（分支 chore/flutter-3.47）

工具链：Flutter 3.44.8 / Dart 3.12.2 → **Flutter 3.47.9 / Dart 3.13.7**（CI 与 release workflow 的
`FLUTTER_VERSION` 同步改为 3.47.9）。Android 工具链同批跟到 Flutter 3.47 官方矩阵：AGP 9.0.1 →
**9.1.0**、Gradle 9.1.0 → **9.3.1**（wrapper 的 `distributionSha256Sum` 同步更新）、KGP 2.3.20 →
**2.4.0**；JDK 保持 25，CI 保持 17。

`pubspec.yaml` 的 `environment.sdk` 从 `^3.12.2` 收紧到 `^3.13.0`（material_ui 1.x 的实际要求）。
包语言版本随之变为 3.13，`dart format` 的输出与 3.12 不同，本次一次性重排了 69 个文件（含生成物；
是 formatter 随语言版本变化的机械结果，不是手改）。`native_dio_adapter` 的精确锁改为 `^1.8.0`，
共享池约束见第 2 节。

设计库拆包（3.47 的强制迁移，无兼容桥）：

| 项 | 变化 | 说明 |
| --- | --- | --- |
| material_ui | 新增 ^1.10.0 | Material 组件改为独立 pub 包；`lib` 内 64 个文件只改 import，`dart fix --apply --code=migrate_design_widgets` 完成 |
| cupertino_ui | 新增 ^1.1.6 | Cupertino 组件同理 |
| 本地化 | 代理换成 `appLocalizationsDelegates`（`lib/l10n/ui_localization.dart`） | SDK 版 `GlobalMaterialLocalizations` 实现的是 SDK 类型，material_ui 控件读不到，必须用 material_ui / cupertino_ui 的代理 |

主版本迁移：

| 包 | 原 | 现 | 迁移要点 |
| --- | --- | --- | --- |
| better_player_plus（本地固定 1.3.4） | — | 移除 | 改用上游 `better_player ^1.33.0`（Media3 1.11.0、内置 Kotlin）；删除 `third_party/better_player_plus` 与 P-1/P-2/P-3 三个补丁 |
| better_player | — | 1.33.0 | API 改名由包内 `lib/fix_data.yaml` 提供；`videoPlayerController` 已移除，播放页改用 `controller.playerValue` + `addVideoListener`/`removeVideoListener`；`customControlsBuilder` 只接收 `(controller, onVisibilityChanged)` 两个参数 |
| cupertino_icons | 1.0.9 | 2.0.0 | 仅图标改名 |
| go_router | 17.3.0 | 18.1.3 | 18.0.0 迁移到 material_ui / cupertino_ui，API 未变；路由表无需改动 |
| cached_network_image | 3.4.1 | 4.0.6 | 4.x 依赖 material_ui，API 未变 |
| flutter_secure_storage | 10.3.1 | 11.2.0 | v11 移除 v10 已弃用的 RSA/AES-CBC 与 EncryptedSharedPreferences；v10 已自动迁移过数据，从 2.6.x 升级不会丢登录态，从更早版本直跳会丢，需要重新登录 |
| drift / drift_dev | 2.34.0（精确锁） | 2.35.3 / 2.35.2 | 重跑 build_runner 后生成物只有 `$_getPrefetchedData` 弃用告警消失 |
| build_runner | 2.15.1（精确锁） | 2.17.1 | 取消精确锁定，改为 caret |
| google_mlkit_language_id | 0.14.0 | 1.0.0 | Android 侧改为 AGP 内置 Kotlin；iOS 侧迁移到 Swift Package Manager |
| background_downloader | 9.5.7 | 9.6.6 | 9.6 新增 Transfer API，向后兼容；任务恢复与数据库行为需真机回归 |
| dio | 5.10.0 | 5.11.1 | 5.11 只修 backpressure / 空响应 / 共享 Future 问题，重试语义未变 |
| flutter_riverpod | 3.3.2 | 3.4.3 | 3.x 内小版本 |
| video_player | 2.13.0 | 2.14.1 | 仅悬停预览使用 |
| sqlite3 | 3.5.0 | 3.9.0 | 仍在 `^3.5.0` 约束内；drift 测试通过 |
| 其余 | — | — | `flutter pub outdated` 显示直接依赖全部为最新 |

配套代码改动：

- `flutter.test` 引入的 `unawaited_return_in_try_block`（Dart 3.13 新增）修复 1 处（`lib/core/api/hanime1_api.dart`）；
- better_player 1.33 拆成联邦插件后测试环境没有平台实现，新增
  `test/helpers/fake_better_player_platform.dart` 与 `test/flutter_test_config.dart` 统一安装假平台，
  否则 `BetterPlayerPlatform` 的占位实现会抛 `UnimplementedError: create() has not been implemented.`；
- `analysis_options.yaml` 增加 `analyzer.exclude`（`build/**`、`android/**`），由 `flutter pub get` 自动注入后整理过位置。

后台播放前台服务（应用侧补回）：

better_player 1.33 只用 media3 `PlayerNotificationManager` 发媒体通知，包内不再有前台服务，也没有
`FOREGROUND_SERVICE_MEDIA_PLAYBACK` 声明；直接升级会让后台播放失去进程常驻与 WiFi/唤醒锁保障。因此不 fork
插件，而是在应用侧补回：

- `android/app/src/main/kotlin/com/hanestl/flule34/PlaybackForegroundService.kt`：`startForeground` 复用
  已创建的 `better_player_channel` 渠道，`foregroundServiceType=mediaPlayback`，只在未持有时获取
  `PARTIAL_WAKE_LOCK`（20 分钟租约、每 10 分钟续租）与 `WIFI_MODE_FULL_HIGH_PERF`，`START_NOT_STICKY`，
  `onDestroy` 释放；
- `MainActivity` 新增 `com.hanestl.flule34/playback_service` 通道（`start` 带视频标题、`stop`），
  `AndroidManifest.xml` 声明服务与 `FOREGROUND_SERVICE_MEDIA_PLAYBACK` / `WAKE_LOCK` / `ACCESS_WIFI_STATE`；
- `lib/core/services/playback_foreground_service.dart` 封装通道调用，非 Android 与测试环境静默降级；
- 播放页在 `play` 且设置项“后台播放”开启时启动，`pause` / `finished` / `exception` / `dispose` 时停止。

通知权限（应用侧补回）：

Android 13（API 33）起发送通知需要运行时授权。targetSdk 36 下未授权时，下载进度通知与后台播放前台服务的
通知都会被系统隐藏；应用此前只在清单里声明了 `POST_NOTIFICATIONS`，从未申请。现在补上：

- `MainActivity` 新增 `com.hanestl.flule34/notifications` 通道（`requestPermission`），用 `requestPermissions`
  弹系统授权框，`onRequestPermissionsResult` 把结果回传 Dart；已有请求挂起时直接返回 `false`，
  `onDestroy` 会结束挂起请求，避免 Dart 侧 Future 永远不完成；
- `lib/core/services/notification_permission_service.dart`：仅 Android 调用，按
  `flule34.notifications.permission_prompted` 标记保证每个安装只询问一次，异常静默降级；
- `lib/app/app.dart` 在首帧后触发一次。媒体会话通知本身豁免该权限，但前台服务通知需要它。

验证结果（Flutter 3.47.9 / AGP 9.1.0 / Gradle 9.3.1）：`flutter pub get` 通过；`flutter analyze` 0 issue；
`dart format --set-exit-if-changed lib test tool` 无变更；`flutter test` 611 通过 1 跳过；
`build_runner build` 生成物与提交一致；`tool/generate_ui_localizations.dart --check` 通过（989 条文案）；
`flutter gen-l10n` 无额外变更；`flutter build apk --debug` 与
`--release --split-per-abi --target-platform android-arm64` 均成功（release 38,082,844 字节）；
`gradlew :app:lintDebug` 通过。

注意：在 `android/` 下直接跑 `gradlew lintDebug` 会 lint 所有插件模块，`flutter_secure_storage` 的
Java 源会因 `MissingPermission USE_BIOMETRIC` 失败，必须只跑 `:app:lintDebug`。若 release 构建在
`:better_player_android:lintVitalAnalyzeRelease` 报 lint-cache jar 被占用，是升级前遗留的 Gradle 9.1.0
daemon 仍持有句柄，结束该 daemon 后重试即可。

## 2. 2026-12-04 跟进 #20

- Flutter 3.50.1 / Dart 3.14.0，Android 使用 Flutter 模板的 AGP 9.3.1 / Gradle 9.5.0 / Kotlin 2.4.20，CI 与发行构建统一使用 Temurin JDK 21。
- `better_player` 1.39.0 / `better_player_android` 1.14.0 修复释放顺序、JNI 回调和 R8 保留规则，并转发系统媒体操作触发的播放状态变化。
- 应用的前台服务通知不接收视频元数据。播放器按播放状态去重并串行启停服务。首次下载或启用后台播放时请求通知授权，划走系统弹窗后可再次请求，播放和下载设置均提供系统通知设置入口。
- `cronet_http` 1.10.2 已切换至内置 Kotlin，同时更新 `jni` 1.2.1 和 `jni_flutter` 1.1.0。

## 3. 仍受限的项

| 包 | 现状 | 原因 |
| --- | --- | --- |
| native_dio_adapter | 1.8.0（`^1.8.0`） | 与 Cronet 引擎共享池绑定（`lib/core/api/http_adapter_factory.dart`），升级需回归“共享适配器不重复创建/不互相 close” |
| intl | 0.20.3 | 被 `flutter_localizations`（SDK）精确约束，只能随 Flutter 一起升 |
| video_player_platform_interface | 6.9.0（dev 精确锁） | widget 测试用它实现平台替身（见 `docs/decisions/0012-fullscreen-player-lifecycle.md`），必须与 video_player 匹配 |

## 4. 发布前必须做的真机回归

1. 登录 → 会话保持（覆盖 flutter_secure_storage 11 的 Keystore 读取）；
2. 播放：用签名 arm64 Release APK 验证 MP4、HLS 切清晰度、切集、退出重进、系统媒体面板暂停和恢复。检查前台服务随播放启停，且通知不显示视频标题、作者或封面；
3. 下载：后台下载、杀进程后恢复、下载完成通知（覆盖 background_downloader 9.6）；
4. WebView 挑战页与 Cookie 传递（覆盖 webview_flutter / cronet_http）；
5. 语言识别（覆盖 google_mlkit_language_id 1.0.0 的模型下载）；
6. 数据库：升级安装后本地库可读、历史/收藏/播放进度正常（覆盖 drift 2.35）；
7. 封面/头像加载与失败重试（覆盖 cached_network_image 4.x）。

发布准备时还要：在 `CHANGELOG.md` 补记本次升级，按 `docs/release.md` 重新生成发布说明。

## 4. 不要动

| 包 | 原因 |
| --- | --- |
| intl | 见第 2 节，被 SDK 钉住 |
| native_dio_adapter | 见第 2 节 |
| drift / drift_dev | 必须成对升级，且重跑 build_runner |
| video_player_platform_interface | dev 依赖精确锁定，测试替身依赖它 |
