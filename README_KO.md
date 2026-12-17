<p align="center">
  <img src="assets/branding/haru_icon.svg" width="104" alt="HaRu">
</p>

<h1 align="center">HaRu</h1>

<p align="center">Android에서 Rule34Video와 Hanime을 탐색하고 재생목록과 기기 내 컬렉션을 관리하세요.</p>

<p align="center">
  <a href="https://github.com/Hanestl/HaRu/releases/latest"><strong>최신 APK 다운로드</strong></a> · <a href="CHANGELOG.md">변경 내역</a> · <a href="https://github.com/Hanestl/HaRu/issues">문제 신고</a>
</p>

<p align="center"><a href="README.md">简体中文</a> · <a href="README_EN.md">English</a> · <a href="README_JA.md">日本語</a> · <strong>한국어</strong></p>

> [!IMPORTANT]
> HaRu는 독립적으로 개발한 비공식 클라이언트입니다. 거주 지역에서 법적 성인이며 해당 콘텐츠에 합법적으로 접근할 수 있는 분만 이용하세요.

## 설치

[최신 릴리스](https://github.com/Hanestl/HaRu/releases/latest)의 **Assets**에서 `HaRu-X.Y.Z.apk`를 다운로드한 뒤 기기에서 열어 설치하세요. Android 7.0 이상이 필요하며 `arm64-v8a`와 `x86_64` 기기에서 같은 APK를 사용합니다.

## 동영상 탐색과 재생

- **검색과 필터**: R34V 또는 Hanime에서 검색하고 태그로 결과를 좁혀 보세요. 상세 화면에서 목록으로 돌아와도 필터와 스크롤 위치가 유지됩니다.
- **이어보기**: 마지막으로 멈춘 지점부터 재생하세요. 화질과 속도를 바꾸거나 재생목록을 순서대로 감상할 수 있습니다.
- **설명과 댓글**: 일시 정지한 뒤 플레이어를 접으면 설명과 댓글을 읽을 수 있습니다. 백그라운드 재생을 켜면 다른 앱을 사용하는 동안에도 소리가 이어집니다.
- **제목과 태그 번역**: 번역을 직접 수정하거나 번역 사전을 가져오고 내보낼 수 있습니다. 화면 언어는 중국어 간체, 영어, 일본어, 한국어를 지원합니다.

## 보관함 사용법

두 사이트의 동영상을 같은 카테고리에 모으려면 **로컬**을 선택하세요. 사이트에 저장한 재생목록을 편집하려면 해당 사이트를 선택하세요.

| 구분 | 주요 기능 |
| --- | --- |
| 로컬 | 카테고리 정리, 재생 위치 확인, 다운로드 관리. 계정을 바꿔도 기록은 기기에 남습니다. |
| R34V | 즐겨찾기 확인, 공개 및 비공개 재생목록 만들기와 편집. |
| Hanime | 나중에 볼 동영상, 구독 중인 제작자, 재생목록 확인. |

두 사이트에는 각각 로그인합니다. 한 곳에서 로그아웃해도 다른 곳은 로그인 상태를 유지합니다. 설정에서 하단 탐색 메뉴와 보관함의 표시 순서를 바꿀 수 있습니다.

## 개인정보 보호

HaRu는 광고나 분석 SDK를 사용하지 않습니다. 검색 기록은 사이트와 계정별로 저장되며 개인정보 설정에서 기록을 끄거나 삭제할 수 있습니다. 자동 번역은 기본적으로 꺼져 있습니다. 온라인 번역을 사용하면 번역할 텍스트가 선택한 서비스로 전송됩니다. 자세한 내용은 [개인정보 처리방침](PRIVACY.md)을 참고하세요.

<details>
<summary>소스에서 빌드하기</summary>

Kotlin · Jetpack Compose · JDK 21 · Android SDK Platform 37.1

```powershell
cd android
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

Debug APK: `android/app/build/outputs/apk/debug/app-debug.apk`

[서명 및 배포 안내](docs/release.md)

</details>

---

[MIT](LICENSE) · [제3자 라이선스](THIRD_PARTY_NOTICES.md) · [LINUX DO](https://linux.do/)
