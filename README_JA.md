<p align="center">
  <img src="assets/branding/haru_icon.svg" width="104" alt="HaRu">
</p>

<h1 align="center">HaRu</h1>

<p align="center">Android で Rule34Video と Hanime を閲覧し、再生リストや端末のお気に入りを整理できます。</p>

<p align="center">
  <a href="https://github.com/Hanestl/HaRu/releases/latest"><strong>最新版 APK をダウンロード</strong></a> · <a href="CHANGELOG.md">変更履歴</a> · <a href="https://github.com/Hanestl/HaRu/issues">問題を報告</a>
</p>

<p align="center"><a href="README.md">简体中文</a> · <a href="README_EN.md">English</a> · <strong>日本語</strong> · <a href="README_KO.md">한국어</a></p>

> [!IMPORTANT]
> HaRu は非公式の独立したクライアントです。お住まいの地域で成人に達し、対象のコンテンツを合法的に閲覧できる方のみご利用ください。

## インストール

[最新リリース](https://github.com/Hanestl/HaRu/releases/latest)の **Assets** から `HaRu-X.Y.Z.apk` をダウンロードし、端末で開きます。Android 7.0 以上が必要です。`arm64-v8a` と `x86_64` で同じ APK を使用できます。

## 動画を探して再生する

- **検索と絞り込み**：R34V または Hanime で検索し、タグで絞り込めます。動画の詳細から一覧に戻っても、検索条件とスクロール位置が残ります。
- **続きから再生**：前回の停止位置から再開できます。画質や再生速度の変更、再生リストの連続再生にも対応しています。
- **説明やコメントを読む**：一時停止してプレーヤーを折りたためます。別のアプリを使いながら音声を聴くには、バックグラウンド再生を有効にしてください。
- **タイトルとタグの翻訳**：訳語の編集や辞書のインポート・エクスポートができます。表示言語は簡体字中国語、英語、日本語、韓国語から選べます。

## ライブラリの使い分け

両サイトの動画を同じカテゴリにまとめるには **ローカル** を、サイト上の再生リストを編集するには該当するサイトを選びます。

| 表示先 | できること |
| --- | --- |
| ローカル | カテゴリの整理、再生位置の確認、ダウンロードの管理。アカウントを切り替えても端末に残ります。 |
| R34V | お気に入りの閲覧、公開・非公開の再生リストの作成と編集。 |
| Hanime | 「後で見る」、登録した投稿者、再生リストの確認。 |

ログイン状態はサイトごとに独立しています。一方からログアウトしても、もう一方には影響しません。下部のナビゲーションとライブラリの表示順は設定で変更できます。

## プライバシー

広告やアクセス解析の SDK は使用していません。検索履歴はサイトとアカウントごとに保存されます。プライバシー設定で記録の停止や履歴の削除ができます。自動翻訳は初期設定でオフです。オンライン翻訳では対象のテキストが選択したサービスに送信されます。詳しくは[プライバシーポリシー](PRIVACY.md)をご覧ください。

<details>
<summary>ソースからビルド</summary>

Kotlin · Jetpack Compose · JDK 21 · Android SDK Platform 37.1

```powershell
cd android
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

Debug APK: `android/app/build/outputs/apk/debug/app-debug.apk`

[署名とリリースの手順](docs/release.md)

</details>

---

[MIT](LICENSE) · [サードパーティのライセンス](THIRD_PARTY_NOTICES.md) · [LINUX DO](https://linux.do/)
