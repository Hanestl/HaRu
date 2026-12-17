<p align="center">
  <img src="assets/branding/haru_icon.svg" width="104" alt="HaRu">
</p>

<h1 align="center">HaRu</h1>

<p align="center">在 Android 上浏览 Rule34Video 和 Hanime，管理播放列表与本地收藏。</p>

<p align="center">
  <a href="https://github.com/Hanestl/HaRu/releases/latest"><strong>下载最新版 APK</strong></a> · <a href="CHANGELOG.md">更新日志</a> · <a href="https://github.com/Hanestl/HaRu/issues">反馈问题</a>
</p>

<p align="center"><strong>简体中文</strong> · <a href="README_EN.md">English</a> · <a href="README_JA.md">日本語</a> · <a href="README_KO.md">한국어</a></p>

> [!IMPORTANT]
> HaRu 是独立开发的非官方客户端，仅供已达到所在地法定成年年龄且可合法访问相关内容的用户使用。

## 安装

在[最新发布页](https://github.com/Hanestl/HaRu/releases/latest)的 **Assets** 中下载 `HaRu-版本号.apk`，在设备上打开即可安装。需要 Android 7.0 或更高版本，`arm64-v8a` 和 `x86_64` 设备使用同一个安装包。

## 浏览与播放

- **找视频**：在 R34V 或 Hanime 中搜索、按标签筛选。打开详情再返回时，列表会保留筛选条件和滚动位置。
- **接着看**：从上次暂停的位置继续播放。可以切换清晰度、调整倍速，或让播放列表连续播放。
- **边看边读**：暂停后折叠播放器，查看简介和评论。切到其他应用时，也可以开启后台播放。
- **看懂标签**：界面支持简体中文、英语、日语和韩语。标题和标签可以单独翻译，常用译文可以自己修改、导入或导出。

## 媒体库里的三个入口

想把两个站点的视频放进同一个分类？选 **本机**。想编辑网站上的播放列表？选对应的站点。

| 入口 | 可以做什么 |
| --- | --- |
| 本机 | 整理本地分类、查看播放进度、管理下载。切换网站账号不影响这些记录。 |
| R34V | 查看账号收藏，创建和编辑公开或私密播放列表。 |
| Hanime | 查看稍后观看、作者订阅和播放列表。 |

两个站点分别登录，退出其中一个不会影响另一个。你可以在设置中调整底部导航和媒体库入口的顺序。

## 隐私

HaRu 不集成广告或分析 SDK。搜索历史按站点和账号分开保存，可以在隐私设置中关闭记录或清除历史。自动翻译默认关闭；使用在线翻译时，待翻译的文本会发送到你选择的服务。详见[隐私说明](PRIVACY.md)。

<details>
<summary>从源码构建</summary>

Kotlin · Jetpack Compose · JDK 21 · Android SDK Platform 37.1

```powershell
cd android
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

Debug APK: `android/app/build/outputs/apk/debug/app-debug.apk`

[签名与发布指南](docs/release.md)

</details>

---

[MIT](LICENSE) · [第三方许可](THIRD_PARTY_NOTICES.md) · [LINUX DO](https://linux.do/)
