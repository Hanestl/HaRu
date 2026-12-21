# HaRu Android 发布流程

## 1. 延用正式签名

正式发布必须使用已有密钥库和别名。不要重新生成密钥，不要提交 `android/key.properties` 或密钥文件。将已授权的签名配置放在本地 `android/key.properties`，其中 `storeFile` 相对 `android/app` 解析。

公开基准为 GitHub v2.6.2 ARM64 包（版本码 2051），其 APK SHA-256 为 `0ad49cfad0ab9fb954900d4e60b6e5e232e2b37b9f1adda4cfafcb662515a284`。旧开发版 2.7.0 的 ARM64 版本码为 2052。Android 按版本码判断覆盖安装，旧版应用内更新器另按版本名判断更新。

## 2. 本地原生构建

### 本机试装包（不公开发布）

用户要求打包供自己安装测试时，除非明确要求调试包或隔离包，否则执行以下规则：

1. 先核对 GitHub 最新正式版、预发布版、仓库版本及本地已交付的试装包（包括 `release/` 和 Gradle 输出）。用 `aapt dump badging` 读取同包名 APK 的实际版本，用 `apksigner verify --print-certs` 比对正式证书。
2. 在 `android/app/build.gradle.kts` 中使用三段式 `versionName`，通常将最高已用版本的末段加一；`versionCode` 高于全部同包名历史版本，通常加一。保留已使用的版本号，后续试装及正式发布均不得复用或回退。
3. 使用正式构建、原包名 `com.hanestl.flule34`、既有正式签名、正常更新通道和双架构；不加测试后缀、不改应用行为。按发布工作流执行本地检查和 `:app:assembleRelease`，禁止用 Debug、临时签名或未签名产物替代。
4. 运行第 3 节的正式校验，确认版本、包名、证书、架构与构建元数据，核对旧版覆盖条件。将同一 APK 和 `SHA256SUMS.txt` 保存在 `release/vX.Y.Z/`，文件名为 `HaRu-X.Y.Z.apk`，不覆盖旧试装包。报告未执行的设备验证。
5. 仅向用户交付本地文件。不因本地试装创建 Git 标签、推送、触发发布或创建 GitHub Release（含预发布）。不自动安装、卸载或清除手机数据。

### 构建环境与版本通道

两个更新通道共用包名和正式签名。稳定版只接收正式发布；预发布版在正式版和预发布版中选取比当前版本更新的最高版本。切回稳定版不会降级。

正式标签使用 `v2.8.0` 这样的三段版本号。测试标签可以使用 `v2.8.0-alpha.1`、`v2.8.0-beta.1` 或 `v2.8.0-rc.1`，末尾序号从 1 开始。发布流程将测试标签标为 GitHub Pre-release，并保留原 Latest。每次发版都要将 `versionName` 设为去掉 v 的完整标签，并在两个通道间持续递增 `versionCode`。转正时用新标签和新版本码重新构建。

在 Android Studio 中打开 `android`。使用 JDK 21 和 Android SDK 37.1，最低支持 API 24。调试版包名以 `.nativedebug` 结尾。

使用 AGP 9.5.3（内置 D8 9.5.29）处理 Coil 3.7.0 带入的 Kotlin 2.5.0 标准库。AGP 9.3.1 的 D8 9.3.16 只能读取到 2.4 元数据。以后调整工具链时，先用 `:app:dependencyInsight --configuration releaseRuntimeClasspath --dependency org.jetbrains.kotlin:kotlin-stdlib` 核对解析版本，再在独立 Gradle 用户目录用 `--no-build-cache --info :app:assembleRelease` 验证标准库实际执行了非增量 dexing；仅重新打包不能证明元数据警告已解决。

```powershell
cd android
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
.\gradlew.bat :app:connectedDebugAndroidTest
.\gradlew.bat :app:assembleRelease
```

推送与拉取请求只执行一组构建、单元测试、Debug Lint、原生包和升级规则检查。Release 工作流保留 Release Lint、签名与升级校验。需要完整设备回归时，在 GitHub Actions 手动运行 CI，使用 API 24、25、29、33、35、37 模拟器分批执行[离线回归用例](../tool/run_device_ci.sh)。该脚本专用于临时 Linux 运行器。本地完整设备测试请使用上面的 Gradle 命令和专用测试设备。

SAF 测试使用应用私有目录及受控 DocumentsProvider，模拟权限撤销、空间不足、返回旧 ID、管道短读、未知尺寸和中断恢复。它不代表所有云盘或可移除介质。发布前另用空白测试目录检查实际提供者；对于无法核实的旧文档，不覆盖、不删除，保留本地副本，待恢复授权或更换目录后重试。

正式签名文件仅放在本机 `android/key.properties` 或由 CI 密钥注入，不得提交。缺少签名时不能分发未签名 APK。Gradle 签名产物为 `android/app/build/outputs/apk/release/app-release.apk`，校验通过后以 `HaRu-X.Y.Z.apk` 发布（版本号不带 `v`）。

在 `android` 目录按需运行匿名公开列表检查：

```powershell
.\gradlew.bat -PharuLiveChecks=true :app:testDebugUnitTest --tests "com.hanestl.flule34.network.LiveFeedTest"
```

普通构建不包含这些联网用例。检查读取两站公开首页、各一条公开详情和 `3D` 搜索前两页，要求详情与列表 ID 一致、播放器在默认、移动网络、省流量及最高画质策略下选中的地址均为 HTTPS 且不含用户名和密码，且搜索第二页有新增条目。测试不使用登录状态、不请求媒体文件、不保存页面或播放地址。遇到验证页或网络错误时检查会失败。地址解析通过不代表媒体可播放，也不替代真机登录验收。

另在 `android` 目录显式开启媒体头检查。每站使用匿名首页首条详情的默认 Wi-Fi 选源，向 HTTPS 地址请求前 512 字节，媒体请求只跟随不含用户名和密码的 HTTPS 重定向，只检查 MP4、HLS 或 DASH 文件头，不落盘、不输出媒体地址。服务端忽略 Range 时也仅读取响应前缀。两项测试都必须实际执行，跳过不算通过。文件头可读不代表已解码或完成真机播放。

```powershell
$previous = $env:HARU_CHECK_MEDIA
try {
    $env:HARU_CHECK_MEDIA = "1"
    .\gradlew.bat -PharuLiveChecks=true :app:testDebugUnitTest --tests "com.hanestl.flule34.network.LiveMediaTest"
    if ($LASTEXITCODE -ne 0) { throw "媒体头检查未通过" }
} finally { $env:HARU_CHECK_MEDIA = $previous }
```

已安装独立 Debug 和仪器测试包时，可以指定测试设备，额外静音播放 MDN 的 CC0 花卉短片（约 1.1 MB）。仅显式传入 `haruLivePlayback=true` 才会请求该 HTTPS 视频。检查视频轨道、进度、暂停、跳转和恢复，不验证双站媒体或账号。

```powershell
$serial = Read-Host "一加测试设备序列号"
if ([string]::IsNullOrWhiteSpace($serial)) { throw "请指定独立测试设备" }
$result = adb -s $serial shell am instrument -w -e haruLivePlayback true -e class "com.hanestl.flule34.player.PlaybackServiceTest#playSwitchPauseAndResume" com.hanestl.flule34.nativedebug.test/androidx.test.runner.AndroidJUnitRunner
$passed = ($LASTEXITCODE -eq 0) -and ($result -like '*HTTPS video: ready, playback, pause, seek and resume passed*') -and ($result -contains 'OK (1 test)')
$result
if (-not $passed) { throw "未确认 HTTPS 播放、暂停、跳转和恢复全部通过" }
```

仅有 `OK (1 test)` 不能证明联网分支已执行。上面的命令还会检查播放器在跳转后恢复播放才输出的成功标记。若设备停在桌面且测试迟迟没有输出，请先确认设备控制权，再将独立调试包切回前台，不要重复启动测试。

### 智能预加载：滑动隐私说明后打开订阅（手动）

仅在已登录 R34V 测试账号、启用「智能预加载」且无痕关闭的隔离包运行。使用 `-PharuIsolatedTests=true` 构建并安装应用和测试 APK。此检查读取真实订阅列表，不需要提供密码，不会自动登录。测试过程中不要切出应用。

```powershell
$result = adb -s $serial shell am instrument -w -e haruSmartPreload true -e class com.hanestl.flule34.SmartPreloadDeviceTest com.hanestl.flule34.regression.nativedebug.test/androidx.test.runner.AndroidJUnitRunner
$result
if ($LASTEXITCODE -ne 0 -or -not ($result -match "first-page-reused=true") -or -not ($result -match "OK [(]1 test[)]")) { throw "Smart preload check failed" }
```

测试将网络繁忙标志保持到隐私说明已显示，记录初始缓存状态，有效快照可直接复用，再解除标志并重复滑动。通过条件：页面确实移动，离开说明前已有 R34V 订阅首屏，切到订阅后显示列表或合法空状态，且原缓存发布时间未变。只输出耗时、手势数和结果。默认跳过，不能用跳过代替通过。

### 缓存和账号重启回归

使用隔离测试包，每个阶段单独执行一次 `am instrument -w`。前后两个进程之间勿卸载、清除数据或并行运行其他测试。以下类名均相对 `com.hanestl.flule34`。

| 类和方法 | 第一次参数 | 第二次参数 |
| --- | --- | --- |
| `account.LoginRestartTest` | `-e haruLoginRestart seed` | `-e haruLoginRestart verify` |
| `ProfileSnapshotDeviceTest#coldStartShowsNameBeforeNetwork` | `-e haruProfileStage seed` | `-e haruProfileStage restore` |
| `player.PlaybackCacheExperiment#crossProcess` | `-e haruVideoCache seed` | `-e haruVideoCache verify` |

登录和资料测试使用独立的虚构数据。联网检查 `player.PlaybackCacheExperiment#publicMedia` 需显式传入 `-e haruVideoCache live`，只读两站的匿名公开媒体。分别检查两次读取的正文流量和相同区间的内容一致性。第二次正文为零仍可能有版本校验请求。若不允许缓存或无法核对版本，应安全回退并报告实际字节数。

### 双站离屏解码

仅在允许访问双站公开媒体的 Android 8 以上独立调试设备上按需执行，建议使用 Wi-Fi。测试会产生真实流量，使用不带 Cookie 的独立客户端，不显示画面、不启用音轨、不保存媒体或播放历史。每站按默认 Wi-Fi 画质选源，用 Media3 离屏输出首帧并检查进度及暂停，不验证登录、可见画面或后台服务。

```powershell
$serial = Read-Host "一加测试设备序列号"
if ([string]::IsNullOrWhiteSpace($serial)) { throw "请指定独立测试设备" }
$result = adb -s $serial shell am instrument -w -e haruSiteDecode true -e class com.hanestl.flule34.player.SiteDecodeTest com.hanestl.flule34.nativedebug.test/androidx.test.runner.AndroidJUnitRunner
$exitCode = $LASTEXITCODE
$result
if ($exitCode -ne 0 -or $result -notcontains "OK (2 tests)") { throw "双站解码未通过" }
foreach ($site in "R34", "HANIME") {
    if (-not ($result -like "*${site}: offscreen frame, progress and pause passed*")) { throw "缺少解码证据：$site" }
}
```

如需排查一加上 Hanime 首页握手中断，可在上面的 `am instrument` 命令中额外传入 `-e haruCompareHttps true`。仅当匿名首页出现 `SSLHandshakeException` 时，测试才用系统 `HttpsURLConnection` 对同一首页做一次对照，不跟随跳转、不解析响应正文、不修改证书校验；存在全局 Cookie 处理器时跳过。失败信息中的 `Android HTTPS` 只报告 HTTP 状态码、异常类型或跳过原因，不代表视频解码通过。

### 队列预读与网站观看历史（仅手动、可能新增真实观看记录）

仅在已获授权且已登录对应测试账号的 `.regression.nativedebug` 隔离包中按需运行 `player.QueueHistoryExperiment`。测试默认跳过。不要在日常账号上运行，不写入任何凭据或站点内容。

- `haruHistoryExperiment=consented`：从网站历史页取基线，分组检查列表/封面、登录态详情、片头、匿名详情和片头，以及切换后真正播放。A/J 是列表对照，B/C 是登录态详情，D/E 是匿名详情和匿名片头，F 是正向播放对照，G/H 是未打开候选，I 用公开地址测试普通媒体请求。
- 另加 `checkPublicPreload=true`：使用生产匿名预读路径，对两个样本按相反顺序测量从正常详情请求至首帧的耗时和播放进度。G 及随机选中的候选只预读不打开。另加 `historyOnly=true` 时缩小为 C 只开详情、F 实际播放的历史对照。
- 只查看分组结果，不能仅看 JUnit 是否成功。`prefix=false`、`hit=false` 或超时不是有效的预读提速证据。若实际播放样本在延迟复查后也不可见，网站历史的负结果没有判别力。只比较观察窗口内的账号历史，不推断服务器日志。

### 一加相册外部播放

仅在安装了一加相册（`com.oneplus.gallery.VideoPlayerActivity`）的 Android 10 及以上独立测试机上运行。保持屏幕解锁，测试期间不要切换应用。用例将测试包中的 10 秒无声红蓝短片临时写入 `Download/Flule34/`，调用下载列表使用的只读播放 Intent，指定交给一加相册。只在该相册位于前台时采样画面颜色，不保存截图。测试结束时关闭播放器并删除本次创建的媒体记录。此项不验证系统应用选择器或其他播放器。

```powershell
$serial = Read-Host "一加测试设备序列号"
if ([string]::IsNullOrWhiteSpace($serial)) { throw "请指定独立测试设备" }
$result = adb -s $serial shell am instrument -w -e haruExternalPlayback true -e class com.hanestl.flule34.downloads.ExternalPlaybackTest com.hanestl.flule34.nativedebug.test/androidx.test.runner.AndroidJUnitRunner
$passed = ($LASTEXITCODE -eq 0) -and ($result -like "*OnePlus Gallery: read-only handoff, red to blue and cleanup passed*") -and ($result -contains "OK (1 test)")
$result
if (-not $passed) { throw "未确认一加相册播放和测试文件清理均成功" }
```

### 订阅排序跨进程恢复

安装同一次构建的独立 Debug 和仪器测试包后，在 5 分钟缓存有效期内连续运行两阶段。第一阶段写入两条合成时间戳，第二阶段在新进程中切到“最近更新”，检查排序反转且未调用订阅详情查询。普通测试默认在同一进程中运行，不覆盖这项验收。

```powershell
$serial = Read-Host "一加测试设备序列号"
if ([string]::IsNullOrWhiteSpace($serial)) { throw "请指定独立测试设备" }
$runner = "com.hanestl.flule34.nativedebug.test/androidx.test.runner.AndroidJUnitRunner"
$case = "com.hanestl.flule34.NativeUiTest#subscriptionSortRestoresWithoutFetching"
foreach ($phase in "seed", "restore") {
    $result = adb -s $serial shell am instrument -w -e haruCachePhase $phase -e class $case $runner
    $exitCode = $LASTEXITCODE
    $result
    if ($exitCode -ne 0 -or $result -notcontains "OK (1 test)") { throw "测试失败：$phase" }
    $log = $result -join "`n"
    if ($phase -eq "seed") {
        if ($log -notmatch 'Cache seed: writer=([1-9][0-9]*)\b') { throw "没有写入进程号" }
        $writer = $Matches[1]
    } else {
        if ($log -notmatch 'Cache restore: writer=([1-9][0-9]*) reader=([1-9][0-9]*) requests=0\b') { throw "没有恢复证据" }
        if ($Matches[1] -ne $writer -or $Matches[2] -eq $writer) { throw "进程号不符合预期" }
    }
}
```

## 3. 升级与发布

在仓库根目录执行 `pwsh -NoProfile -File tool/verify_native_apk.ps1 -Apk android/app/build/outputs/apk/debug/app-debug.apk` 可单独检查双架构（仅 `arm64-v8a` 和 `x86_64`）、原生组件、必需资源、Flutter 残留及升级演练入口。调试 CI 和正式升级校验共用这一步。内容检查不验证签名，不能作为发布凭据。

- 修改 `android/app/build.gradle.kts` 的 versionName 和 versionCode。versionCode 必须大于已发布 arm64 拆分包中的实际值，不能直接使用旧工程的原始构建号。
- 在仓库根目录执行 `pwsh -File tool/verify_release.ps1`。发布工作流同样执行 `tool/verify_upgrade.ps1`，验证包名、版本、最低系统、目标 SDK（至少 36）、架构及公开签名指纹。拒绝仅供测试的安装包和限制最高系统版本的应用，权限本身的版本限制不受影响。该检查只保证超过旧框架基线，后续发布还要对比上一版的版本码和版本名。
- 本地和 CI 均要求 Gradle 的 `output-metadata.json` 只声明一个 `app-release.apk`，且包名、版本名和版本码与 APK 一致。未签名构建后残留的旧包不会通过该检查。缺少 NDK 时仅跳过额外的 ELF 符号检查，仍须验证签名。
- 在专用设备上用合成数据测试签名覆盖安装，不在用户设备上卸载正式版。
- 复核双站验证、离线下载、后台播放和四语言。独立调试包通过不代表签名升级通过。
- 经审核后推送与版本名一致的 `vX.Y.Z` 标签。工作流只发布一个双架构 APK `HaRu-X.Y.Z.apk`，并生成 `SHA256SUMS.txt` 及公开仓库构建证明。

旧版 v2.6.2 更新器在找不到架构名和 `universal` 时会选择首个 APK，因此同一 Release 不要混放其他 APK。原生更新器优先选择通用文件名，仅在首选 ABI 为 `arm64-v8a` 时兼容旧名 `HaRu-X.Y.Z-arm64-v8a.apk`。若使用只识别旧名的原生开发版，请从 Release 页面手动下载并覆盖安装。

## 4. 隔离覆盖升级演练

仅用于空白测试设备，要求设备此前没有安装 `com.hanestl.flule34.upgradecheck`。演练使用调试证书，不能证明正式签名兼容。先确认 adb 只有一台授权测试设备，不要替换正式版包名。

在 `android` 目录中依次执行：

```powershell
.\gradlew.bat -PharuUpgradeProbe=seed :app:assembleDebug
.\gradlew.bat -PharuUpgradeProbe=verify :app:assembleDebug
adb install app/build/probe-seed/outputs/apk/debug/app-debug.apk
adb shell am start -W -n com.hanestl.flule34.upgradecheck/com.hanestl.flule34.UpgradeProbeActivity
```

确认界面显示 `SEEDED` 后再覆盖安装，中途不清空数据、不卸载。

```powershell
adb install -r app/build/probe-verify/outputs/apk/debug/app-debug.apk
adb shell am start -W -n com.hanestl.flule34.upgradecheck/com.hanestl.flule34.UpgradeProbeActivity
```

`PASS` 表示原生应用启动后读取了合成的 SQLite v1 和 DataStore 样本，数据库已升级到 v16，本机浏览历史和稍后再看为空，两条播放进度、下载记录、语言、下载清晰度和外键检查通过。此演练不含真实登录状态或下载文件，也不验证 v15 独立收藏的迁移。默认构建不注册演练入口。

另用隔离的 v15 测试数据库检查迁移：保留原有分类库、预置库和成员关系，独立收藏并入唯一的默认收藏夹，稍后再看和浏览历史保持独立。用两站同 ID 的视频检查收藏状态不会串站；再次启动不得重复添加默认夹或成员。

### 真实 Flutter 插件覆盖升级（独立手工验收）

1. 从旧 Flutter 工作树复制源码、资源、锁文件和构建脚本到忽略目录，排除密钥与本机配置。使用原工程记录的 Flutter SDK。在两份临时工程中设置相同、设备上未占用的 applicationId 和同一调试签名，保留原 namespace；核对最终 APK 的包名、证书、Activity 和版本码。
2. 在 Flutter 2.7.0 的临时入口调用 `AppDatabase.defaults()`、`DriftLocalLibraryRepository`、`PlaybackRepository` 和 `SharedPreferencesAppSettingsStore` 写入双站同 ID、分账号搜索、覆盖翻译、分类关联、播放进度、下载记录与私有测试文件，并设置非默认排序、清晰度及显式 false。强停后用 Flutter 再次读取并对比，不能用手写 SQL 替代这一步。
3. 停止旧进程，不卸载、不清数据，用 `adb -s <serial> install -r <native-debug.apk>` 覆盖安装版本码更高的原生验证包。经 `HaruApp` 初始化及队列恢复后，核对 v16 数据库中的原有分类和成员关系、唯一默认收藏夹、外键、业务层读数和文件内容。稍后再看和浏览历史应为空，不从既有进度推导浏览记录；未完成旧任务应暂停而非自动重新下载。
4. 修改原生语言和自动播放设置，冷启动检查新值保留、数据未重复。只清理本次创建的测试包。此验证使用真实插件与测试数据，不代表生产账号或所有历史库版本。
