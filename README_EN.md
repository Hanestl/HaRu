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

**Local** works without an account. Both sites share one library on this device. Switching accounts or signing out leaves it intact.

| View | What you can do |
| --- | --- |
| Local | Swipe between history, favorites, videos saved for later and downloads. |
| R34V | Browse favorites and create or edit public and private playlists. |
| Hanime | Find your Watch Later list, creator subscriptions and playlists. |

**Save a favorite on this device.** On the video details page or in the **⋮** menu at the top right of a video card, choose the favorite action under **Local**. Search, create or rename folders, select one or more, then tap **Done**. For a new favorite, HaRu preselects the default folder, which cannot be deleted. Local changes never sync to a site. Use the R34V or Hanime section for site actions.

**Why is a video already a favorite?** Existing and built-in collections are now folders. The favorite icon stays on while the video belongs to any folder. Saving a video for later does not make it a favorite. You can filter that list to unfinished videos or clear finished ones.

**Queue playback.** Select **Play all** in a local folder or Watch later, or start from a video’s menu. Choose a mode next to Previous and Next. Repeat list is the default. No repeat stops at the end of this video. Repeat one replays it. Shuffle leaves the list in place and Previous follows playback history.

**Playback cache.** Change the limit or turn caching off in Playback settings. Clearing video cache under Privacy and data keeps your downloads.

**Unavailable videos.** If a visible thumbnail fails in a local folder, HaRu may recheck the public page and refresh the cover. An image error alone never marks a video unavailable. The unavailable item menu lets you copy its title, manage membership or recheck it. Use the folder menu to check the entire folder and confirm removal.

**Search by translation.** Use the original name or a title, tag or category already translated into your current target language. Select a suggestion to narrow the search to a specific tag. No online translation service is needed.

Smart preloading can fetch account details for signed-in sites while the app is in the foreground and the network is idle. Names and statistics refresh separately.

## Privacy

R34V supports multiple saved accounts. HaRu encrypts and stores a password only if you choose **Remember password**. Hanime opens its official sign-in page in the app. HaRu does not fill or read your password and uses the session while it remains valid.

Signing out of either site clears its session in HaRu on this device and disables automatic sign-in. Other devices and saved passwords are unaffected. On a shared device, remove saved accounts separately.

On a cold start, HaRu checks whether Hanime requires verification and opens the official page if needed. Complete the check yourself. Verification may fail on Japanese IP addresses. Private browsing skips this startup check.

Local browsing history and search history while signed out are off by default. Private browsing pauses local recording of visits, searches and playback progress. It does not erase existing data or stop sites from recording activity.

HaRu includes no advertising or analytics SDKs. Automatic translation is off by default. Online translation sends the selected text to your chosen provider. See the [privacy policy](PRIVACY.md).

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
