# NicoTV — Android TV 向け ニコニコ動画クライアント（個人利用・サイドロード専用）

目的: Android TV 単体でニコニコ動画を閲覧・再生できること（ログイン込み：視聴履歴・マイリスト・あとで見る）。
Google Play では公開しない。APK を adb で実機に直接インストールする。

## 動作確認機
- SHARP AQUOS TV J19（`tcmeruj`）、**Android 10 (API 29)**、**32bit ARM (armeabi-v7a)**、RAM 3GB、1920x1080 @ 320dpi
- Android System WebView 158（更新済み）
- adb は LAN 経由で接続する: `adb connect <TVのIPアドレス>:5555`（TV の開発者向けオプションでネットワーク / USB デバッグを有効にしておく）
- **非力な SoC** と考えて、描画負荷（特にコメント）とメモリ使用量に注意する

## 方針・制約
- **ダウンロード（保存）機能は作らない**（ニコニコ規約 第2条のソフトウェアによる動画データ保存の禁止に触れるため）。ストリーミング再生のみ。
- サーバー負荷に配慮：並列リクエストを乱発しない、ポーリングしない、ページングは必要時のみ。
- 非公式 API（nvapi / nvcomment / watch API）は予告なく変わる。エンドポイント・ヘッダー定義は `data/remote/NicoEndpoints.kt` に集約して、壊れたときの修正箇所を 1 か所にする。

## ビルド環境
- JDK 17 と Android SDK が必要（`JAVA_HOME` / `ANDROID_HOME` を設定し、adb に PATH を通す）。Android Studio はなくてもよい
- 必要な SDK パッケージ: `platforms;android-37.1`、`build-tools;36.0.0`、`platform-tools`
- Gradle Wrapper 9.9.3（リポジトリに同梱）
- AGP 9.5.x、Kotlin 2.5.0。compileSdk は 37.1（Compose 1.13 の要件）、targetSdk は 36、minSdk は 24
- シングルモジュール `:app`、パッケージ `com.example.nicotv`
- ビルド: `./gradlew assembleDebug`、APK: `app/build/outputs/apk/debug/app-debug.apk`
- **普段使うのはリリースビルド**: `scripts/install-release.sh [TV_HOST:PORT]` で、ビルド（R8 有効）→ `adb install -r` → 1 回起動 → `cmd package compile -m speed-profile` まで行う。
  - TV のアドレスと環境変数は `scripts/local.env` に書いておける（git 管理外。`scripts/local.env.example` をコピーする）。
  - 署名は debug 鍵なので、デバッグ版との上書きインストールでもログイン状態が残る。**アンインストールはしない**（ログインが消える）。
  - 起動時間（am start -W の TotalTime）: デバッグ版 約 7.1 秒 → リリース版 約 0.35 秒（2026-12-05、実機で計測）

## 技術スタック
| 用途 | ライブラリ |
|---|---|
| UI | Jetpack Compose (BOM 2026.12.00) + `androidx.tv:tv-material` 1.1.0。リストは通常の `LazyRow` / `LazyColumn` / `LazyVerticalGrid`（tv-foundation の Lazy は削除済み） |
| ナビゲーション | `androidx.navigation:navigation-compose`（最新安定版） |
| 通信 | OkHttp 5 + kotlinx.serialization（Retrofit は使わない） |
| 画像 | Coil 3（`coil-compose` + `coil-network-okhttp`、共有 OkHttpClient を使用） |
| 再生 | Media3 1.11.1: `media3-exoplayer`, `media3-exoplayer-hls`, `media3-ui`, `media3-datasource-okhttp` |
| DI | 手書きの `AppContainer`（Hilt/Koin は使わない） |
| 永続化 | `androidx.datastore:datastore-preferences`（Cookie・設定） |

## パッケージ構成とファイル所有権
並行作業のため、ディレクトリごとに担当を決める。**担当外のファイルは変更しない**。担当外で変更が必要なときは、最終報告に「必要な変更」として書く。

```
app/src/main/java/com/example/nicotv/
  NicoTvApp.kt                 [A] Application。AppContainer を保持
  AppContainer.kt              [A] OkHttpClient, CookieStore, Repository を生成・保持
  MainActivity.kt              [A] setContent { NicoTvRoot() }
  data/
    remote/NicoEndpoints.kt    [A] URL・ヘッダー定数
    remote/NicoApi.kt          [A] HTTP 呼び出し（suspend 関数）
    remote/dto/*.kt            [A] JSON DTO
    model/*.kt                 [A] UI 向けドメインモデル（VideoSummary, WatchData, Comment など）
    auth/CookieStore.kt        [A] 永続 CookieJar（DataStore バックエンド）
    auth/AuthRepository.kt     [A] ログイン状態・user_session の保存/取得/ログアウト
    repo/*.kt                  [A] VideoRepository, UserRepository など
  ui/
    NicoTvRoot.kt, nav/, theme/, home/, search/, library/, detail/, uploader/, components/   [B1: UI]
    player/                    [B2: プレイヤー + コメント描画]
    login/                     [B3: ログイン画面]
```

## 担当間の契約（シグネチャ固定）
フェーズ A でスタブとして作成し、B1 がナビゲーションに組み込む。
```kotlin
// ui/player/PlayerScreen.kt   (B2 が実装)
@Composable fun PlayerScreen(videoId: String, onBack: () -> Unit)

// ui/login/LoginScreen.kt     (B3 が実装)
@Composable fun LoginScreen(onLoggedIn: () -> Unit, onBack: () -> Unit)
```
各画面は `LocalContext.current.applicationContext as NicoTvApp` から `container` を取得して Repository を使う（ViewModel の生成も各画面の中で行う）。

## ニコニコ API（2026-12-05 時点の調査結果。ゲストで実際にアクセスして確認済み）
共通ヘッダー（nvapi / watch API）: `X-Frontend-Id: 6`, `X-Frontend-Version: 0`。
User-Agent は一般的なブラウザ UA を使う。ログイン中は Cookie `user_session` を付ける（nicovideo.jp ドメインにのみ送る）。

1. **動画情報（watch）**
   - ゲスト: `GET https://www.nicovideo.jp/api/watch/v3_guest/{videoId}?actionTrackId={rand10}_{epochMs}`
   - ログイン: `GET https://www.nicovideo.jp/api/watch/v3/{videoId}?actionTrackId=...`
   - レスポンスで使う値: `data.video`（タイトル・説明・再生数など）、`data.media.domand.{videos[],audios[],accessRightKey}`、`data.client.watchTrackId`、`data.comment.nvComment.{server,threadKey,params}`
   - 再生できない動画は `reasonCode` などが返る（PREMIUM_ONLY, PPV_VIDEO, CHANNEL_MEMBER_ONLY, HARMFUL_VIDEO, HIDDEN_VIDEO, DOMESTIC_VIDEO …）。UI にエラーとして表示する。
2. **再生 URL（access-rights）**
   - `POST https://nvapi.nicovideo.jp/v1/watch/{videoId}/access-rights/hls?actionTrackId={watchTrackId}`
   - ヘッダー: `X-Access-Right-Key: {accessRightKey}`, `X-Request-With: https://www.nicovideo.jp`, `Content-Type: application/json`, 共通ヘッダー
   - Body: `{"outputs":[["video-h264-720p","audio-aac-192kbps"], ...]}`（`isAvailable==true` の video と最良の audio の組）
   - 201 で `data.contentUrl`（マスター m3u8）。**`Set-Cookie: domand_bid=...`** が返る。
3. **HLS 再生**: fMP4 / AES-128。**鍵 URL は `domand_bid` Cookie が無いと 403**。
   → Media3 は `OkHttpDataSource.Factory(共有OkHttpClient)` を使い、CookieJar 経由で `domand_bid` を自動で付ける。
   ゲストは 720p まで（1080p はプレミアムのみ）。
4. **コメント**: `POST {nvComment.server}/v1/threads` に Body `{"params":{...},"threadKey":"...","additionals":{}}`、共通ヘッダー付き。
   レスポンス `data.threads[].comments[]`: `body`, `vposMs`, `commands`（色・位置・サイズ。例: `ue`, `shita`, `big`, `small`, `red`, `#RRGGBB`）, `no`, `score`。
   `threadKey` は期限付きなので、watch の取得ごとに取り直す。
5. **ランキング**: `GET https://nvapi.nicovideo.jp/v1/ranking/genre/{genre}?term=24h|hour&_frontendId=6`（genre 例: `all`）
6. **検索**: `GET https://nvapi.nicovideo.jp/v2/search/video?keyword=...&page=1&pageSize=32&sortKey=hot|registeredAt|viewCount|commentCount&sortOrder=none|desc`
   - **タグ検索（完全一致）**: `keyword=` の代わりに `tag=...` を付ける（2026-12-06 ゲストで確認済み）。応答はキーワード検索と同形（`data.items`, `totalCount`, `hasNext`。`keyword: null`、`tag: "…"`）。ソートも同じ値。
   - コードでは `SearchQuery`（`Keyword` | `Tag`）を `NicoEndpoints.searchUrl` → `NicoApi.search` → `VideoRepository.search` に渡す。パラメータ名は `SearchQuery.param`。
7. **投稿者ページ**（2026-12-05 ゲストで確認済み。`UploaderRepository`）
   - 投稿者の判別: watch の `data.owner`（ユーザー: `id` は数字、`nickname`、`iconUrl`）と `data.channel`（チャンネル: `id` は `ch123…`、`name`、`thumbnail.url`）。チャンネル動画（`so…`）は `owner` が null。ランキングなどの一覧は `owner.ownerType` / `owner.type` が `user` | `channel`。
   - ユーザーのプロフィール: `GET https://nvapi.nicovideo.jp/v1/users/{id}` → `data.user.{id, nickname, icons.{small,large}, strippedDescription, description(HTML), followerCount}`。存在しない ID は 404。`/users/me` と同じ形なので DTO を共用。
   - ユーザーの投稿動画: `GET https://nvapi.nicovideo.jp/v3/users/{id}/videos?sortKey=registeredAt|viewCount|commentCount&sortOrder=desc&pageSize=32&page=1` → `data.{totalCount, items[{series, essential:{…動画…}}]}`。pageSize は 100 まで確認。`hasNext` はなく、`page*pageSize < totalCount` で判断。範囲外のページは 200 で `items: []`、存在しないユーザーは `totalCount: 0`。yt-dlp は `/v2/` を使っていて同形（totalCount が少し違う）。
   - チャンネルの動画: nvapi にゲスト向けの API はない（`/v1/channels/{id}/videos` は 401 UNAUTHORIZED、`/v1/channels/{id}` と `/v2`・`/v3` は 404）。`GET https://ch.nicovideo.jp/{channelId}/video?page=N&sort=f|v|r&order=d` の HTML を `ChannelPageParser` で解析する（yt-dlp の `NiconicoChannelIE` も同じ）。
     - `og:site_name` = チャンネル名、`og:description`、`og:image`、`<span class="count"><var>N</var>件`（総数）、`<li><a class="watchLink" href=".../watch/so…">` 内にサムネイル・タイトル・長さ・説明・再生/コメント/マイリスト数・投稿日（`2026/12/05(土) 00:00`、JST）。
     - 1 ページ 20 件固定。`page` が範囲外だと 404。`sort`: `f` 新しい順、`v` 再生数、`r` コメント数。
     - ログイン時は会員限定の一覧が変わる可能性があるが、未確認（ログインなしで確認）。フォロワー数・いいね数は取れない。
   - ユーザーが動画一覧を非公開にしている場合の挙動は確認できなかった（確認した 2 ユーザー・3 チャンネルはいずれも一覧を取得できた）。空なら「公開されている動画がありません」と表示する。
8. **ログイン必須**（実装前に yt-dlp `yt_dlp/extractor/niconico.py` / kongyo2 `niconicojs` / tor4kichi `Hohoema` のソースで確認すること）
   - 視聴履歴: `GET https://nvapi.nicovideo.jp/v1/users/me/watch/history?page=1&pageSize=100`
   - マイリスト一覧: `GET https://nvapi.nicovideo.jp/v1/users/me/mylists`、中身: `GET .../v1/users/me/mylists/{id}?pageSize=100&page=1`（または `/v2/mylists/{id}`）
   - あとで見る: `GET https://nvapi.nicovideo.jp/v1/users/me/watch-later?pageSize=100&page=1`
   - 自分の情報（ログイン確認）: `GET https://nvapi.nicovideo.jp/v1/users/me`

## ログイン方式（B3）
メールアドレスとパスワードを直接 POST する方式は **Cloudflare Turnstile のため使えない**。
1. **主方式（TV 単体で完結）**: TV 上の WebView で `https://account.nicovideo.jp/login?site=niconico` を開く。D-pad と画面キーボードで入力し、2 段階認証にも対応する。
   ページが `www.nicovideo.jp` に遷移したら `CookieManager.getInstance().getCookie("https://www.nicovideo.jp")` から `user_session` を取り出し、AuthRepository に保存する。
2. **予備方式**: TV のアプリが LAN 内で小さな HTTP サーバー（`ServerSocket`、ポート 8080 前後）を立て、TV 画面に `http://<TVのIP>:8080` と QR コードを表示する。
   スマホや PC のブラウザから `user_session` を貼り付けて送信する。
3. ログアウト: Cookie を削除し、WebView の CookieManager もクリアする。

## UI（B1）
- 左側にナビゲーションドロワー（tv-material `NavigationDrawer`）: ホーム / 検索 / 履歴 / マイリスト / あとで見る / 設定（ログイン・ログアウト）
- ホーム: ランキング（総合 24 時間、総合毎時、主要ジャンル数個）をジャンルごとに横スクロールの行で表示
- 動画カード: サムネイル、タイトル、再生数、コメント数、長さ、投稿日
- 動画詳細: タイトル、投稿者（アイコン＋名前のボタン → 投稿者ページ。投稿者不明ならボタンなし）、説明文（HTML を除去）、統計、「再生」ボタン（初期フォーカス）→ PlayerScreen、タグ（全件を横スクロールの `LazyRow` のフォーカス可能なチップにして、再生ボタンの下に置く。決定でタグ検索へ）。別画面から戻ったときは、直前にフォーカスしていた要素（再生 / 投稿者 / タグ）にフォーカスを戻す。
- タグ検索（`ui/search/TagSearchScreen.kt`、ルート `tag/{tag}`、tag は `Uri.encode`。`/ ? # 空白` や全角も通る）: 「タグ: 〇〇」と件数、`SearchSort` のチップ（人気順 / 新しい順 / 再生数順 / コメント数順）、`PagedVideos` / `PagedVideoContent` による動画グリッド。動画を選ぶと詳細へ進み、戻るとグリッドのフォーカスを復元する（`UploaderScreen` と同じ方式）。結果が空ならフォーカスは最初のチップ。キーワード検索履歴（`SearchHistory`）には記録しない。
- 投稿者ページ（`ui/uploader/`、ルート `uploader/{type}/{id}`、type は `user` | `channel`、id は `Uri.encode`）: アイコン・名前・フォロワー数・動画数・説明（最大 2 行）、並び替えチップ（新しい順 / 再生数順 / コメント数順）、`VideoGrid` / `PagedVideos` による動画グリッド。動画を選ぶと詳細へ進み、そこからまた別の投稿者ページへ進める（戻るは通常のバックスタック）。初期フォーカスは最初の動画、動画がなければ最初のチップ。並び替え後はフォーカスをチップに残す。ユーザーはプロフィール取得 → 動画一覧の順に直列で取得する。
- 履歴・マイリスト・あとで見る: 未ログイン時は「ログインしてください」と LoginScreen への導線を表示
- フォーカス時の拡大・枠線は tv-material に任せ、`focusRestorer` で行ごとにフォーカス位置を記憶する

## プレイヤー（B2）
- 全画面再生。D-pad: 決定 = 再生/一時停止 とコントロール表示、左右 = ±10 秒シーク（長押しで加速）、上 = コメント ON/OFF・画質メニュー、戻る = コントロールを閉じる → 画面を閉じる
- コメント描画: 1 枚の Canvas オーバーレイで、`withFrameNanos` とプレイヤーの `currentPosition` に同期させる。レーン割り当て、テキスト計測結果のキャッシュ、同時表示数の上限（約 80）、フォーカスは奪わない
  - naka（右から左へ流れる、表示 4 秒）、ue（上部に固定、3 秒）、shita（下部に固定、3 秒）、big / small、色コマンド
- ループ再生: 設定メニュー（上キー）の「ループ再生」ON/OFF（`PlayerSettingsStore`、SharedPreferences `nicotv_player` の `loop_enabled`。動画をまたいで・再起動後も保持）。ON のときは ExoPlayer の `repeatMode = REPEAT_MODE_ONE`（`PlayerSession.prepare` のたびに再設定するので、画質変更・再試行・自動更新でも失われない）。このとき `STATE_ENDED` は来ない（OFF のときの動作は従来どおり）。終了→先頭への戻りは `onPositionDiscontinuity`（AUTO_TRANSITION）で `positionVersion` が増え、コメントの時刻（`CommentClock.step`）は 250ms を超える差を後ろ向きでも即追従するので、2 周目も頭からコメントが流れる。操作表示の右下のステータス行に「ループ」と出る。
- 画質: 利用可能な最高画質を初期値にし（プレミアム会員なら 1080p、それ以外は 720p まで）、メニューで切り替える（access-rights を取り直す）
- 一時停止・シーク時にコメントの位置が破綻しないこと（位置はプレイヤー時刻から純関数で計算する）
