<p align="center">
  <img src="assets/branding/haru_icon.svg" width="104" alt="HaRu">
</p>

<h1 align="center">HaRu</h1>

<p align="center">Browse Rule34Video and Hanime on Android and organize your playlists and local collections.</p>

<p align="center">
  <a href="https://github.com/Hanestl/HaRu/releases/latest"><strong>Download the latest APK</strong></a> · <a href="CHANGELOG.md">Changelog</a> · <a href="https://github.com/Hanestl/HaRu/issues">Report an issue</a>
</p>

<p align="center"><a href="README.md">简体中文</a> · <strong>English</strong> · <a href="README_JA.md">日本語</a> · <a href="README_KO.md">한국어</a></p>

> [!IMPORTANT]
> HaRu is an independent, unofficial client for adults who can legally access this content where they live.

## Install

Download `HaRu-X.Y.Z.apk` from **Assets** on the [latest release page](https://github.com/Hanestl/HaRu/releases/latest) and open it on your device. The same APK runs on `arm64-v8a` and `x86_64` devices with Android 7.0 or later.

## Browse and watch

- **Find a video.** Search R34V or Hanime and filter by tag. When you return from a video, your filters and scroll position are still there.
- **Pick up where you left off.** Resume playback, change quality or speed, or play a whole playlist in sequence.
- **Read the discussion.** Pause and collapse the player to read the description and comments. Enable background playback to keep listening in another app.
- **Translate titles and tags.** Edit individual translations or import and export your glossary. The interface supports Simplified Chinese, English, Japanese and Korean.

## Your library

Use **Local** to group videos from both sites in a single collection. To edit a playlist on a website, choose that site instead.

| View | What you can do |
| --- | --- |
| Local | Organize collections, check playback progress and manage downloads. These stay on your device when you switch accounts. |
| R34V | Browse favorites and create or edit public and private playlists. |
| Hanime | Find your Watch Later list, creator subscriptions and playlists. |

Each site has its own sign-in session. Signing out of one leaves the other signed in. You can reorder the library views and bottom navigation in Settings.

## Privacy

HaRu includes no advertising or analytics SDKs. Search history is separate for each site and account. You can disable recording or clear past searches in privacy settings. Automatic translation is off by default. Online translation sends the selected text to your chosen provider. See the [privacy policy](PRIVACY.md).

<details>
<summary>Build from source</summary>

Kotlin · Jetpack Compose · JDK 21 · Android SDK Platform 37.1

```powershell
cd android
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

Debug APK: `android/app/build/outputs/apk/debug/app-debug.apk`

[Signing and publishing](docs/release.md)

</details>

---

[MIT](LICENSE) · [Third-party notices](THIRD_PARTY_NOTICES.md) · [LINUX DO](https://linux.do/)
