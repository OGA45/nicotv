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
    auth/CookieStore.kt        [A] CookieJar（アカウントごとの保存先に切り替える。ログアウト中はメモリだけ）
    auth/AccountStore.kt       [A] アカウント一覧の保存・旧版からの移行（SharedPreferences）
    auth/AuthRepository.kt     [A] ログイン状態・アカウントの追加/切り替え/削除・セッションの確認
    repo/*.kt                  [A] VideoRepository, UserRepository など
    live/                      [L] ニコニコ生放送（Android に依存しない純粋な JVM コード）
      LiveEndpoints.kt             URL・ヘッダー（frontend_id 9）・ライブ用ホストの判定
      LiveModels.kt                LiveWatchInfo / LiveAvailability（視聴できない理由と日本語）/ LiveQualities / LiveTime
      LiveWatchPageParser.kt       視聴ページの embedded-data → LiveWatchInfo
      LiveRepository.kt            視聴ページの取得、タイムシフト予約（POST）・視聴開始（PATCH）
      LiveProtocol.kt              WebSocket メッセージの解析・送信文、状態機械 LiveSocketMachine（I/O なし）
      LiveWatchSession.kt          OkHttp WebSocket の実行役（keepSeat・pong・再接続・90 秒無通信の検知）
      NdgrProto.kt / NdgrClient.kt コメント（NDGR）の手書き protobuf デコーダーと取得（生放送の長期接続、タイムシフトの先読み）
  diag/                        [D] 再生診断ジャーナル（外部ストレージの追記テキスト）と、システムログ（logcat）の保存。`Diag.log(…)` は純 JVM（`data/live` からも使える）
  ui/
    NicoTvRoot.kt, nav/, theme/, home/, search/, library/, detail/, uploader/, components/   [B1: UI]
    accounts/                  「アカウント」画面（一覧・切り替え・追加・ログアウト）
    player/                    [B2: プレイヤー + コメント描画]
    live/player/               [L] 生放送・タイムシフトのプレイヤー（LiveWatchScreen, LivePlayerSession, LiveClock）
    login/                     [B3: ログイン画面]
```

## 担当間の契約（シグネチャ固定）
フェーズ A でスタブとして作成し、B1 がナビゲーションに組み込む。
```kotlin
// ui/player/PlayerScreen.kt   (B2 が実装)
@Composable fun PlayerScreen(videoId: String, onBack: () -> Unit)

// ui/login/LoginScreen.kt     (B3 が実装)
@Composable fun LoginScreen(onLoggedIn: () -> Unit, onBack: () -> Unit)

// ui/live/player/LiveWatchScreen.kt   (生放送の再生。番組一覧からは Routes.live(programId) で開く)
@Composable fun LiveWatchScreen(programId: String, onBack: () -> Unit)
```

ルート（`ui/nav/Routes.kt`）: `accountPicker`（起動時。下記） / `home` / `search` / `history` / `mylists` / `mylist/{id}` / `watchLater` / `settings` / `accounts` / `detail/{videoId}` / `player/{videoId}` / `login` / `uploader/{type}/{id}` / `tag/{tag}` / **`live/{programId}`**（`lv…`。`LiveEndpoints.isValidProgramId` で検査）。
番組は「ニコ生」ホームの一覧から開く（外部から番組を開く入口は設けない）。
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
3. ログアウト: そのアカウントの Cookie を削除し、WebView の CookieManager もクリアする（「アカウント」画面。下記）。

## アカウント（複数ログイン）
TV 1 台に最大 8 アカウント（`AccountStore.MAX_ACCOUNTS`）。
- **保存**（すべて SharedPreferences）
  - `nicotv_accounts` の `accounts_v1`: JSON `{"accounts":[{localId, userId, nickname, isPremium, iconUrl, needsLogin}], "activeId"}`。`localId` は端末で生成する ID（保存がネットワークに依存しない）。プロフィールは最後に成功した `/users/me` のキャッシュ（不明なら空）。
  - `nicotv_cookies` の `cookies_acct_<localId>`: アカウントごとの Cookie（`CookieStore` の保存形式そのまま）。メタデータが正で、どのアカウントからも参照されない `cookies_acct_*` は次の読み込みで消す（Cookie → メタデータの順に書くので、途中で落ちたときの残骸）。メタデータが読めない・ないときは捨てずに、残っている Cookie から一覧を作り直す。
  - ログアウト中（`activeId` なし）はメモリだけのゲスト用 Cookie。
- **旧版からの移行**（`AccountStore.load`。初回のアクセス時に IO スレッドで。通信なし）: メタデータがなく、旧キー `nicotv_cookies` / `cookies_v1` に期限内の `user_session` があれば、1. `cookies_acct_legacy` へコピー（commit）→ 2. そのアカウント（`localId = legacy`、ユーザー ID・名前は空）を `activeId` にしたメタデータを書く（commit）→ 3. その後で `cookies_v1` を消す（commit）。どこで落ちても次の起動で収束する（2 の前ならコピーからやり直す。ID が固定なので同じキーに上書き。2 の後なら残った `cookies_v1` を消すだけ）。セッションのない旧データは消すだけ。プロフィールは起動時の `refresh()` で埋まる。
  - 旧版を上書きインストールしてログインし、また新版に戻したとき（メタデータがあるのに `cookies_v1` に、どのアカウントも持っていないセッションがある）: 1. `legacy` アカウント（あれば置き換え、なければ追加。プロフィールは不明に戻す）を使用中にしたメタデータ（commit）→ 2. `cookies_acct_legacy`（commit）→ 3. `cookies_v1` を消す（commit）。途中で落ちたら次の起動でやり直す。8 件埋まっていれば `cookies_v1` は消さずに残す。同じユーザーの重複は `refresh()` でまとめる。
- **CookieStore**: インスタンスは 1 つ（OkHttpClient・Media3・Coil が共有）。`switchTo(保存先 | null)` でロックの中で切り替え、メモリ上の Cookie と `sessionCookies`（`dlive_bid`）を捨てて新しい保存先から読み直す。`switchTo` のたびに `generation` が増える。共有クライアントの `CookieGenerationGuard`（アプリケーションインターセプターでリクエストに世代を付け、ネットワークインターセプターで比べる）は、切り替え前に出したリクエストの応答から `Set-Cookie` を外す（新しいアカウントの Cookie に入らないように。WebSocket はネットワークインターセプターを通らないので対象外）。最初の保存先は `resolveInitial`（アカウント一覧の読み込み＝移行を含む）で決まり、起動時の `preload()`（IO）で走る。
- **ログイン（追加）**: `AuthRepository.login(userSession)`。使用中の Cookie には触らず、その `user_session` だけを入れた一時的な `CookieStore` と `okHttpClient.newBuilder().cookieJar(一時)` で `/users/me` を確認する（`fetchProfile` として注入。テストではネットワークなし）。失敗（401 など）は例外を投げるだけで、使用中のアカウントは変わらない。成功したら、同じ userId のアカウントがあればその Cookie を確認済みのもので置き換えて `needsLogin` を消し、なければ追加（9 件目は `NicoException.AccountLimit`）。そのアカウントを使用中にする。応答が読めず userId が空なら新しいアカウント扱い。
- **切り替え**: `activeId` を書いて（commit）CookieStore を切り替え、キャッシュのプロフィールからすぐ `LoggedIn` を出す（`needsLogin` なら `LoggedOut`）。そのあと裏で `refresh()` し、成功したらプロフィールを更新する。通信に失敗したら `LoggedIn` のまま。
- **確認（`refresh`）**: 送るのは確認対象の `user_session` だけ（一時 CookieStore）。結果を反映するのは、使用中のアカウントとセッションがその間に変わっていないときだけ。401 なら使用中の Cookie から `user_session` を消し、アカウントに `needsLogin` を付けて `LoggedOut`（一覧には残す）。`onUnauthorized()`（ログイン必須 API の 401）は何も消さず、`appScope` で `refresh()` するだけ（切り替え前のアカウントで出したリクエストの遅れた 401 で、新しいアカウントが消えないように）。ほかのアカウントと同じ userId だと分かったら、重複したほうを消す。
- **削除**（各アカウントの「ログアウト」）: Cookie とメタデータを消す。使用中だったらゲストの Cookie に切り替えて `LoggedOut`（ほかのアカウントには自動で切り替えない）。UI は WebView の CookieManager も消す。
- **画面**: ルート `accounts`（`ui/accounts/AccountsScreen.kt`、MainScaffold の中、タイトル「アカウント」）。1 行に アイコン（`Avatar`）・名前（不明なら「確認中…」）・「プレミアム会員」/「一般会員」・状態（「使用中」/「再ログインが必要」）と、行とは別の「ログアウト」ボタン（確認ダイアログ「<名前> をこのテレビからログアウトしますか？」、初期フォーカスはキャンセル）。使用中でない行を選ぶと切り替え、`needsLogin` の行はログイン画面へ。一覧の下に「アカウントを追加」（→ `login`）。初期フォーカスは使用中のアカウントの行（ログアウトボタンには置かない）。アカウントがなければ「ログインしていません」と「ログイン」。
  - ドロワーのいちばん上に今のアカウント（アイコンと名前、ログアウト中は人のアイコンと「ログイン」）。選ぶと `accounts`。
  - 設定は「アカウント: <名前>」（または「ログインしていません」）と「アカウントの切り替え・追加」（アカウントがなければ「ログイン」）ボタン 1 つ。初期フォーカスはこのボタン。
  - 切り替えたあと、または別のアカウントでログインして使用中のアカウントが変わったあとは、`popUpTo(nav.graph.id) { inclusive = true }` でバックスタックを空にしてホームから始める（前のアカウントのデータを持つ ViewModel を残さない）。比べるのは認証状態ではなく使用中のアカウント（期限切れ・未確認のアカウントでも、前の画面がそのデータを持っているため）。使用中のアカウントがなかったときのログインは従来どおり元の画面へ戻る（`LoginGate` が描き直す）。
- **起動時の選択画面**（ルート `accountPicker`、`ui/accounts/AccountPickerScreen.kt`、ドロワーなしの全画面）: `MainActivity.onCreate` で `savedInstanceState == null`（コールドスタート、または Back で終了したあとの起動）のときだけ `NicoNavGraph(showPicker = true)` の開始ルートにする。Home から戻っただけ（再開）や状態の復元では出ない（復元ではバックスタックが保存されたまま戻るので、通過済みの選択画面は現れない）。一覧は IO で読むので、`accounts` が null の間は何も描かない（スピナーなし）。読めたあと、0 件なら `popUpTo(accountPicker) { inclusive = true }` でホームへ、1 件以上なら「アカウントを選んでください」と大きなカードの横並び（`LazyRow`。アイコン 120dp・名前（不明なら「確認中…」）・「プレミアム会員」/「一般会員」、`needsLogin` は「再ログインが必要」）と最後の「アカウントを追加」カード。初期フォーカスは使用中のアカウント、なければ先頭。使用中を選ぶ → ホーム、別のアカウント → `switchTo` のあとホーム（どちらも `popUpTo(accountPicker) { inclusive = true }` なので、ホームで Back するとアプリが終わる）、`needsLogin` と「アカウントを追加」→ `login`。選択画面で Back するとアプリが終わる（開始ルートなのでそのまま Activity が終了）。選択画面から開いたログインは、成功すると（同じアカウント・前のアカウントなしでも）必ずホームへ（`login` の直前のバックスタックが `accountPicker` かで判定）。
- 検索履歴とプレイヤーの設定はアカウント間で共通。リポジトリにアカウントごとのキャッシュはない。
- 診断ジャーナルには `ACCOUNT_MIGRATED` / `ACCOUNT_ADD` / `ACCOUNT_RELOGIN` / `ACCOUNT_SWITCH` / `ACCOUNT_REMOVE` / `ACCOUNT_EXPIRED` だけを書く（ID・名前・Cookie は書かない）。

## UI（B1）
- 左側にナビゲーションドロワー（tv-material `NavigationDrawer`）: 今のアカウント（→ アカウント画面）/ ホーム / 検索 / ニコ生 / 履歴 / マイリスト / あとで見る / 設定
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

## 生放送・タイムシフト（`data/live/`, `ui/live/player/`）
仕様と確認状況は [LIVE.md](LIVE.md)。ここは実装の要点だけ。
- 流れ: 視聴ページ `live.nicovideo.jp/watch/{lv}` の `embedded-data`（共有 OkHttpClient なので、ログイン中は `user_session` が付く）→ `LiveAvailability` で判定 → WebSocket（`LiveWatchSession`）で `startWatching` → `stream` で ExoPlayer、`messageServer` で NDGR コメント。
- 視聴できないとき（放送前・タイムシフトなし／公開前／期限切れ・予約が必要・有料・会員限定・フォロワー限定・ログイン必須・地域制限）は理由と「戻る」を出す。ログイン中に予約が必要なら「タイムシフト予約する」、予約済みなら「視聴を開始する」。**どちらも確認ダイアログ（初期フォーカスはキャンセル）で明示的に選んだときだけ** API を呼ぶ（自動では呼ばない）。
- WebSocket: `ping` に `pong`、`seat.keepIntervalSec` ごとに `keepSeat`。`reconnect` は新しいトークンで再接続、切断・失敗は 2 → 5 → 10 秒で最大 3 回（視聴ページを読み直して URL を取り直す）、だめなら「再試行」。`disconnect` は理由を日本語で出して止める。90 秒何も届かなければ切れたとみなす。プロトコルの判断は `LiveSocketMachine`（I/O なし、単体テストあり）。
- ライフサイクル: 画面を離れる・`ON_STOP` で WebSocket を閉じ（1000）、コメントの長期接続をキャンセルし、プレイヤーを `stop()`。`ON_START` で視聴ページから取り直す。タイムシフトは同じ位置から再開。
- 再生: `HlsMediaSource` + 共有 OkHttpClient（`PlayerSession` と同じ）。生放送は `MediaItem.LiveConfiguration` の目標遅延 `LIVE_TARGET_OFFSET_MS`（`LiveClock.kt`、10 秒）。LL-HLS のタグはプレイリストから除き、完成したセグメントだけを読む（鍵の切り替え時に先読みパートが古い鍵で復号されるため。docs/LIVE.md §9）。再生中のソースエラーは 5 分に 3 回まで自動で取り直す。タイムシフトは VOD としてシーク（`SeekController` とプログレスバーを流用）。画質は `stream.availableQualities` と「自動」（abr）を設定メニュー（`PlayerMenu`、ループ行は非表示）に出し、`changeStream` で切り替える。初期値は使える最高画質（動画と同じ方針）。署名付き URL・鍵が 401/403/404/410 なら、同じ画質の `changeStream` で取り直す（1 分に 1 回まで）。
- コメント: `CommentOverlay` は時計（`CommentTimeSource`）と、増えていくコメント列（`CommentStream` / `CommentFeed`）も受け取れる。増分レイアウト `CommentLayoutBuilder.extend` は新しいコメントだけを計測・配置し、表示中のコメントはレーンと RenderNode（安定 ID で引き継ぐ）を保つ。画面から消えたものは捨てる（フィードは最新 1000 件まで）。動画のコメント（`CommentOverlay(player, comments, …)` と `build`）の動作は変えていない。
  - 時計: `windowStartTimeMs`（EXT-X-PROGRAM-DATE-TIME）+ `currentPosition` − `vposBaseTime`。生放送の新着は「自分の映像が投稿時の映像に追いつくまで待つ（最大 10 秒）」、8 秒以上古いものは出さない。
  - タイムシフト: 再生位置の `?at=` で取得し、30 秒先まで先読み。シークしたら表示を空にして新しい位置から取り直す。`meta.id` で重複を除く。
- Cookie: `stream.cookies` の `dlive_bid`（鍵の取得に必要）は `CookieStore.addSessionCookies` でメモリにだけ入れる（永続化しない。`nicovideo.jp` 宛てのものだけ受け付ける）。ライブ用ホスト（`*.live.nicovideo.jp`, `*.live2.nicovideo.jp`, `*.dlive.nicovideo.jp`）には動画サイト用の `X-Frontend-Id: 6` を付けない（予約 API には `X-Frontend-Id: 9` を個別に付ける）。

## ニコ生ホーム（番組一覧。`ui/live/list/`, `data/live/LiveProgram*.kt`）
- ルート `liveHome`（ナビの「ニコ生」、検索の次）。番組を選ぶと `Routes.live(lv…)`（`live/{programId}` → `LiveWatchScreen`）へ進む。
- タブ（チップ）: **フォロー中**（要ログイン）/ **人気** / **カテゴリ** / **検索** / **タイムシフト**（要ログイン）。既定のタブは、ログイン中ならフォロー中、そうでなければ人気（保存済みセッションがあれば先に確認してから決める）。未ログインでログイン専用タブを開くと `LoginGate`（「ログインが必要です」+ ボタン。フォーカスはチップに残す）。
  - 人気: `/ranking` の HTML（`LiveProgramListParser.parseRanking`、公式・チャンネル → ユーザーの順）。ページなし。
  - カテゴリ: 一般 / やってみた / ゲーム（`tab=live`）/ 動画紹介 / 顔出し / 凸待ち / VTuber のチップ。`recent` API を 70 件ずつ（`offset` は 0 始まりのページ番号）。
  - 検索: キーワード欄（`ui/components/SearchBox`。動画検索と共用）+ 「放送中」「タイムシフト」の切り替え（`timeshiftIsAvailable=true`）。40 件ずつ。履歴は持たない。
  - フォロー中: `notifybox.content.php`（公式ヘッダーと同じ）、読めなければ `front/api/pages/follow/v1/programs`。タイムシフト: `/embed/timeshift-reservations`（各カードに「視聴可 ・ 〇月〇日 まで」「視聴期限切れ」など）。どちらもログイン時の応答は未確認なので、読めなければ「一覧を読み込めませんでした」+ 再試行。
- 読み込みは選んだタブだけ・1 リクエストずつ（`LiveHomeViewModel.ensureLoaded`）。先読みも自動更新もなし。読み込み済みのタブは保持し、選び直したとき・画面に戻ったときに 5 分以上たっていれば読み直す。タブを離れるときは読み込み中のリクエストをキャンセルする。
- カード（`ProgramCard`、`VideoCard` と同じ作り）: サムネイル + バッジ（LIVE=放送中 / TS=放送終了・タイムシフト / 予定=放送前）、タイトル（2 行）、提供者、視聴数・コメント数、経過時間（放送中）または開始日時。
- フォーカス: 一覧が最初に読めたとき、または再生画面から戻ったときは、グリッドの最後にフォーカスしていたカード（`PagedPrograms.lastFocusIndex`）にフォーカスする。タブ・カテゴリ・検索欄を触ったあとは、読み込みが終わってもフォーカスを奪わない（`UploaderScreen` と同じ方針）。

## 診断ログ（`diag/`）
TV のハードウェア映像デコーダー（`OMX.MTK.VIDEO.DECODER.AVC`）が端末全体で固まる（`error 0xfffffff4`、再起動するまで直らない）ことがあり、原因が NicoTV かどうか分からない。ログは RAM 上（main バッファは既定 256K で約 2 分）にあり、再起動で消える。そこで NicoTV の動きをストレージに残し、失敗時・必要時にシステムログも保存する。利用者向けの手順は README の「診断ログ」。
- **ジャーナル**（`Journal`、`AppContainer.journal`、`Diag.sink` に設定）: `context.getExternalFilesDir(null)/diag/journal.txt`（`/sdcard/Android/data/com.example.nicotv/files/diag/`。非 debuggable のリリース版でも `adb pull` できる）。約 1 MB で `journal.1.txt` に回し、古いのは 1 世代だけ残す（`JournalFile`）。
  - 行: `2026-12-07T15:15:22.769+09:00 pid=1234 EVENT key=value …`（`DiagFormat`）。値は 1 行に収まるようにエスケープ（`\n \r \t \" \\ \uXXXX`）し、空・空白・`=` を含むときは `"…"` で囲み、200 文字で切る。`scheme://…` の形のものは `<url>` に置き換える。**URL・Cookie・トークン・アカウント情報は書かない**（動画 ID・番組 ID・タイトルは書いてよい）。
  - 書き込み: 呼び出し側は 1 行を組み立てて単一の低優先度スレッド（`diag-journal`）のキューに入れるだけ（UI スレッドでディスクに触らない。キュー 2000 件超は捨てて `JOURNAL_DROPPED` を残す）。1 行ごとに `write()`（プロセス内にバッファしない）。fsync は 10 秒に 1 回まで（その間に書いた行は遅延 fsync で拾う）、エラー系（名前に `ERROR` / `FAIL` / `CRASH` を含む）・`PROC_START`・`SNAPSHOT_*`・`DECODER_*`（デコーダーの確保と解放。1 回の再生で数回だけ）は即 fsync（`SyncGate`）。I/O の失敗は握りつぶして `Log.w`（アプリは落とさない）。
  - 起動時に前回プロセスの最後の 1 行を `PREV_RUN_LAST` として残す（前回が何をして終わったかが分かる。正常終了のマーカーは Android にフックがないので作らない）。未捕捉例外は `CRASH` を 500ms まで待って書いてから元のハンドラーへ渡す。
  - 低頻度のイベントだけ: アプリ（`PROC_START` / `ACTIVITY_START` / `ACTIVITY_STOP` / `TRIM_MEMORY`）、動画（`VIDEO_OPEN` / `WATCH_OK` / `PREPARE` / `READY`（prepare ごとの最初の 1 回）/ `PLAY_WHEN_READY` / `QUALITY` / `LOOP` / `ENDED` / `ERROR` / `LOAD_FAIL` / `RELEASE`）、生放送（`LIVE_OPEN` / `INFO` / `BLOCKED` / `START` / `STOP` / `STREAM` / `PREPARE` / `READY` / `QUALITY` / `RECOVER` / `ERROR` / `RETRY` / `RELEASE` / `SESSION_STOPPED`）、WebSocket（`data/live/LiveWatchSession`: `LIVE_SOCKET_CONNECT` / `OPEN` / `CLOSING` / `FAIL` / `SILENT`、`LIVE_SEAT_CONNECTED`、`LIVE_CHANGE_STREAM`、`LIVE_RECONNECT`、`LIVE_STREAM_TIMEOUT`、`LIVE_DISCONNECT`）。フレーム単位・セグメント単位のイベントはない。シークと再バッファでは書かない。
  - **デコーダー**（最重要。`PlayerDiagListener`。`PlayerSession` と `LivePlayerSession` の ExoPlayer に `addAnalyticsListener`、外さない）: `DECODER_INIT kind=video|audio name= init_ms= open=v1a1 player=video|live`、`DECODER_RELEASE`、`VIDEO_FORMAT mime= codecs= size=`（変わったときだけ）、`CODEC_ERROR`、`DROPPED_FRAMES`（1 分に 1 回まで・デコーダー解放時・セッション解放時にまとめて 1 行）。`open=` はそのプレイヤーで「初期化されて解放が来ていないデコーダー」（`v1a1` = 映像 1・音声 1）。`*_RELEASE` / `*_STOP` の `open_decoders=` が `v0a0` でなく、その後に `DECODER_RELEASE` も来ないまま次の `PROC_START` が来たら、デコーダーを持ったままプロセスが消えたと読める。
- **システムログの保存**（`LogSnapshotter`、`AppContainer.logSnapshots`）: `READ_LOGS` が付与済みのとき `logcat -d -v threadtime -b main,system,crash,events` を ProcessBuilder（IO）で実行し、`diag/logcat-<yyyyMMdd-HHmmss>.txt.gz` に gzip で流し込む（先頭にメタ情報の行、続けて logcat のセクション、`DUMP` が付与済みならさらに `dumpsys media.resource_manager` のセクション。`DUMP` がなければ黙って飛ばす）。新しい 3 つだけ残す（`SnapshotFiles`）。logcat は 20 秒・16 MiB、dumpsys は 10 秒・2 MiB で打ち切る（ウォッチドッグがプロセスを kill して読み取りを解除。途中までのものも有効な gzip として保存し、末尾に `[snapshot truncated: …]`）。一時ファイルに書いて rename し、fsync する。
  - 自動: どちらのプレイヤーでも `isDecoderInitFailure` のとき `captureAuto`（10 分に 1 回まで = `MinIntervalGate`、実行中なら見送り、許可がなければ何もしない）。保存できたら、エラー画面の文言に `DIAG_SAVED_SUFFIX`（「（診断ログを保存しました）」）を付ける。
  - 手動: 設定画面の「診断」の「今のログを保存」（`captureNow`。間隔制限なし）。結果、保存先のパス、最後の保存時刻を出す。
  - 許可の付与は PC から 1 回: `adb shell pm grant com.example.nicotv android.permission.READ_LOGS`（と `…DUMP`）。マニフェストには `tools:ignore="ProtectedPermissions"` で宣言してある（インストール時には付与されない）。
- 端末内だけ。送信しない。保存したログは他アプリのログも含むので、人に渡すときは中身を確かめる。
