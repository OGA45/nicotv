# NicoTV

Android TV 向けのニコニコ動画クライアント（個人利用・サイドロード専用）。

- ランキング / 検索 / 動画詳細 / 再生（HLS・AES-128）/ コメントオーバーレイ
- ログイン（TV 上の WebView、または LAN 経由で `user_session` を送信）。複数のアカウントを登録して切り替えられる（8 件まで）
- 視聴履歴 / マイリスト / あとで見る
- ニコニコ生放送: 番組一覧（ニコ生ホーム: フォロー中 / 人気 / カテゴリ / 検索 / タイムシフト）と、生放送・タイムシフトの再生（コメント表示つき、閲覧のみ）。ログイン中はタイムシフトの予約と視聴開始（確認ダイアログつき）

非公式 API を利用しているため、予告なく動作しなくなる可能性があります。ダウンロード（保存）機能はありません。

## 使用している非公式 API

ニコニコが公式に公開している API は「スナップショット検索 API v2」だけです。**このアプリはそれを使っていません**。下の表はどれも、PC 版の Web サイトが内部で使っている非公開のエンドポイントです（2026-12-05 時点で確認）。
URL・ヘッダーの定義は [`NicoEndpoints.kt`](app/src/main/java/com/example/nicotv/data/remote/NicoEndpoints.kt) の 1 ファイルにまとめてあり、仕様が変わったときはそこと DTO を直します（生放送は [`LiveEndpoints.kt`](app/src/main/java/com/example/nicotv/data/live/LiveEndpoints.kt) と `data/live/` の各ファイル）。

| 用途 | メソッド / エンドポイント | ログイン |
|---|---|---|
| 動画情報（ゲスト） | `GET https://www.nicovideo.jp/api/watch/v3_guest/{videoId}?actionTrackId=…` | 不要 |
| 動画情報（ログイン時） | `GET https://www.nicovideo.jp/api/watch/v3/{videoId}?actionTrackId=…` | 必要 |
| 再生 URL の取得 | `POST https://nvapi.nicovideo.jp/v1/watch/{videoId}/access-rights/hls?actionTrackId=…` | 不要 |
| 動画の配信（HLS / AES-128） | `delivery.domand.nicovideo.jp`（プレイリスト・鍵）、`asset.domand.nicovideo.jp`（セグメント） | 不要 |
| コメント | `POST {nvComment.server}/v1/threads`（例: `https://public.nvcomment.nicovideo.jp`） | 不要 |
| ランキング | `GET https://nvapi.nicovideo.jp/v1/ranking/genre/{genre}?term=24h\|hour` | 不要 |
| 検索 | `GET https://nvapi.nicovideo.jp/v2/search/video?keyword=…&sortKey=…` | 不要 |
| タグ検索（完全一致） | `GET https://nvapi.nicovideo.jp/v2/search/video?tag=…&sortKey=…&sortOrder=…&page=…&pageSize=…`（応答はキーワード検索と同形） | 不要 |
| 投稿者（ユーザー）のプロフィール | `GET https://nvapi.nicovideo.jp/v1/users/{id}` | 不要 |
| 投稿者（ユーザー）の投稿動画 | `GET https://nvapi.nicovideo.jp/v3/users/{id}/videos?sortKey=registeredAt\|viewCount\|commentCount&sortOrder=desc&pageSize=…&page=…` | 不要 |
| チャンネルの動画一覧 | `GET https://ch.nicovideo.jp/{channelId}/video?page=…&sort=f\|v\|r&order=d`（HTML を解析。JSON API はゲストでは使えない） | 不要 |
| 自分の情報（ログイン確認） | `GET https://nvapi.nicovideo.jp/v1/users/me` | 必要 |
| 視聴履歴 | `GET https://nvapi.nicovideo.jp/v2/users/me/watch/history?limit=…&cursor=…` | 必要 |
| マイリスト一覧 | `GET https://nvapi.nicovideo.jp/v1/users/me/mylists` | 必要 |
| マイリストの中身 | `GET https://nvapi.nicovideo.jp/v1/users/me/mylists/{id}` | 必要 |
| あとで見る | `GET https://nvapi.nicovideo.jp/v1/users/me/watch-later` | 必要 |
| ログイン画面（WebView で表示） | `https://account.nicovideo.jp/login?site=niconico` | — |
| 生放送: 視聴ページ（HTML の `embedded-data` を読む） | `GET https://live.nicovideo.jp/watch/{lvId}` | 不要（ログイン時は権限が反映される） |
| 生放送: 視聴セッション（WebSocket） | `wss://a.live2.nicovideo.jp/…/watch/…?audience_token=…&frontend_id=9`（URL は視聴ページから。`startWatching` / `keepSeat` / `pong` / `changeStream`） | 不要 |
| 生放送: 配信（LL-HLS / VOD、AES-128） | `livedelivery.dlive.nicovideo.jp`（生放送）、`assetdelivery.dlive.nicovideo.jp` / `asset*.dlive.nicovideo.jp`（タイムシフト）。鍵だけ Cookie `dlive_bid` が必要 | 不要 |
| 生放送: コメント（NDGR、protobuf） | `GET https://mpn.live.nicovideo.jp/api/view/v4/{token}?at=now\|{epoch秒}`、`GET https://mpn.live.nicovideo.jp/data/segment/v4/…` | 不要 |
| タイムシフト予約 / 視聴開始（未確認） | `POST` / `PATCH https://live2.nicovideo.jp/api/v2/programs/{lvId}/timeshift/reservation`（`X-Frontend-Id: 9`。ユーザーが確認ダイアログで選んだときだけ） | 必要 |
| ニコ生: 人気（放送中ランキング。HTML の `embedded-data` を解析） | `GET https://live.nicovideo.jp/ranking` | 不要 |
| ニコ生: カテゴリ別の放送中 | `GET https://live.nicovideo.jp/front/api/pages/recent/v1/programs?tab=common\|try\|live\|req\|face\|totu\|vtuber&offset={0 始まりのページ番号}&sortOrder=recentDesc` | 不要 |
| ニコ生: 番組検索（放送中 / タイムシフト） | `GET https://live.nicovideo.jp/front/api/pages/search/v1/programs?keyword=…&status=onair&page=…`（タイムシフトは `status=past&timeshiftIsAvailable=true`） | 不要 |
| ニコ生: フォロー中の放送中番組（未確認） | `GET https://papi.live.nicovideo.jp/api/relive/notifybox.content.php?page=1&rows=100`（読めなければ `GET https://live.nicovideo.jp/front/api/pages/follow/v1/programs`） | 必要 |
| ニコ生: タイムシフト予約の一覧（未確認。HTML の `embedded-data` を解析） | `GET https://live.nicovideo.jp/embed/timeshift-reservations` | 必要 |

### 投稿者ページの注意

- 動画詳細の投稿者（アイコンと名前）から開く。ユーザー投稿動画の `data.owner` と、チャンネル動画（`so…`、公式アニメなど）の `data.channel` を区別している。
- ユーザーの動画一覧に `hasNext` はない。`totalCount` から次ページの有無を計算している。範囲外のページは 200 で空配列。
- チャンネルには、ゲストで使える JSON API がない（`/v1/channels/{id}/videos` は 401、`/v2`・`/v3` は 404）。そのため `ch.nicovideo.jp/{id}/video` の HTML（yt-dlp も同じ方法）から、ID・サムネイル・タイトル・再生数・コメント数・マイリスト数・長さ・投稿日を取り出している。HTML の構造が変わると壊れる（`ChannelPageParser` とそのテストを直す）。
  - 1 ページ 20 件固定。範囲外のページは 404。チャンネル ID は投稿者のスラッグ URL にリダイレクトされる。
  - 並び順は新しい順・再生数順・コメント数順のみ対応。
  - 会員限定・有料の動画も一覧には出る（再生はできない）。いいね数と、チャンネルのフォロワー数は取得できない。
- ユーザーのプロフィールにある説明は、`strippedDescription`（HTML なし）を使う。

### 再生の流れ

1. 動画情報（watch API）から `accessRightKey`、`watchTrackId`、画質一覧、コメント取得用のパラメータを受け取る。
2. access-rights API に、選んだ映像と音声の組を `X-Access-Right-Key` 付きで POST する。マスタープレイリストの URL と、Cookie `domand_bid` が返ってくる。
3. Media3（ExoPlayer）で HLS を再生する。AES-128 の鍵の取得には `domand_bid` が必要。Cookie なしでは 403 になる。
4. プレイヤーの設定メニュー（上キー）に「ループ再生」の ON/OFF がある。ON のあいだは `REPEAT_MODE_ONE` で、再生終了後に先頭へ戻って繰り返す（コメントも頭から流れ直す）。設定は保存され、動画をまたいでアプリ再起動後も残る。ON のときは操作表示の右下に「ループ」と出る。

### 生放送とタイムシフト

- 調査結果は [docs/LIVE.md](docs/LIVE.md)。視聴ページの `embedded-data` から WebSocket の URL を取り、`startWatching` で HLS の URL とコメントサーバーの URL を受け取る。生放送とタイムシフトは同じ流れ。
- 生放送は目標遅延 10 秒で、完成した 3 秒のセグメントだけを読む通常の HLS として再生する（LL-HLS のパートは鍵の切り替え時に壊れるため。`LiveClock.kt` の `LIVE_TARGET_OFFSET_MS`）。操作表示には「LIVE」、経過時間、来場者数・コメント数を出す。シークはない。決定で一時停止、もう一度押すとライブの位置に戻る。
- タイムシフトは動画と同じようにシークできる。長い番組ほどプレイリストが大きい（26 時間の番組で約 33,000 行）ので、プレイヤーを準備し直すのは開始・画質変更・URL の期限切れのときだけ。
- 画質は使える最高画質が初期値。設定メニュー（上キー）で「自動」やほかの画質に切り替えられる。
- コメントは NDGR（protobuf）を手書きの最小デコーダーで読む。フィールド番号は [n-air-app/nicolive-comment-protobuf](https://github.com/n-air-app/nicolive-comment-protobuf)（MIT License, Copyright (c) 2024 n-air-app）による。生放送は自分の映像が投稿時の映像に追いつくまで待ってから流す（最大 10 秒）。
- 視聴できない番組（放送前、タイムシフトなし・公開前・期限切れ、予約が必要、有料、会員限定など）は理由を表示する。タイムシフトの予約と視聴開始はログイン中だけ、確認ダイアログで選んだときだけ行う（自動では呼ばない）。
- ホームに戻る（アプリが裏に回る）と、視聴セッション（座席）とコメントの接続を閉じ、戻ったときに接続し直す。
- 番組はサイドメニューの「ニコ生」（フォロー中・人気・カテゴリ・検索・タイムシフト予約）から開く。

### 動画詳細からのタグ検索

- 動画詳細のタグは、横スクロールするチップ（再生ボタンの下）になっていて、決定でそのタグの完全一致検索（`tag=`）を開く。結果は並び替え付きのグリッドで、動画を選ぶと詳細へ進む。タグ検索はキーワードの検索履歴には残らない。

### 複数アカウント

- ドロワーのいちばん上（今のアカウントのアイコンと名前。ログアウト中は「ログイン」）か、設定 →「アカウントの切り替え・追加」で「アカウント」画面を開く。アカウントを選ぶと切り替わり、ホームからやり直す。「アカウントを追加」でログイン画面へ進む。同じアカウントでログインし直すと、登録済みのものが更新される。
- アプリを起動するたびに（アカウントが 1 つ以上あるとき）最初に「アカウントの選択画面」が出る。選んだアカウントでホームが開き、「アカウントを追加」からログインもできる。
- 各アカウントの「ログアウト」は、確認のあと、そのアカウントの Cookie をこのテレビから消す（もう一度使うにはログインし直す）。使用中のアカウントを消すと、ほかのアカウントには切り替えず、ログアウトした状態になる。
- ログインの期限が切れたアカウントは一覧に残り、「再ログインが必要」と出る。選ぶとログイン画面が開く。
- Cookie はアカウントごとに分けて保存する。検索履歴と再生の設定はアカウント間で共通。
- 以前の版（アカウント 1 つ）から上書きインストールすると、保存されていたログインはそのまま 1 つめのアカウントになる（通信は不要。名前とアイコンは次の起動確認のときに取得する）。

### 送っているヘッダーと Cookie

- `X-Frontend-Id: 6` と `X-Frontend-Version: 0`。PC 版 Web クライアントの識別値で、ニコニコの API ホストにだけ付けている。
- `X-Access-Right-Key` と `X-Request-With: https://www.nicovideo.jp`。access-rights API にだけ付けている。
- User-Agent はブラウザ相当。
- Cookie:
  - `user_session`：ログイン用。`nicovideo.jp` 以外には送らない。
  - `domand_bid`：配信の鍵を取得するため。
  - `dlive_bid`：生放送の配信の鍵を取得するため。WebSocket の `stream` メッセージで受け取り、メモリにだけ持つ（保存しない）。
- 生放送のホスト（`live.nicovideo.jp`、`*.live2.nicovideo.jp`、`*.dlive.nicovideo.jp` など）には `X-Frontend-Id: 6` を付けない。予約 API にだけ `X-Frontend-Id: 9` を付ける。WebSocket とコメントの取得には `Origin: https://live.nicovideo.jp` を付ける。

### 参考にした実装

- [yt-dlp](https://github.com/yt-dlp/yt-dlp) の `yt_dlp/extractor/niconico.py`
- [kongyo2/niconicojs](https://github.com/kongyo2/niconicojs)
- [tor4kichi/Hohoema](https://github.com/tor4kichi/Hohoema)（生放送の予約 API は同じ作者の NiconicoToolkit）
- 生放送: [tsukumijima/NDGRClient](https://github.com/tsukumijima/NDGRClient)、[n-air-app/nicolive-comment-protobuf](https://github.com/n-air-app/nicolive-comment-protobuf)、PC 版視聴ページの JS

### 注意

- どれも非公開の API なので、予告なく変更・停止される可能性があります。
- ニコニコ規約の「サーバーに過度の負担を及ぼす行為」に当たらないよう、リクエストを並列で大量に送らない作りにしています（例: ホームのランキングは 1 行ずつ順番に読み込む）。

## 診断ログ

TV の映像デコーダー（`OMX.MTK.VIDEO.DECODER.AVC`）が端末全体で固まり、どのアプリでも `error 0xfffffff4` になって、再起動するまで直らないことがあります。原因を調べるため、NicoTV の動きを TV のストレージに残し、必要なときはシステムログも保存できます。**ログは TV の中だけに保存され、どこにも送信しません。**

### 何を記録するか

保存先: `/sdcard/Android/data/com.example.nicotv/files/diag/`（アプリのアンインストールで消えます）

| ファイル | 内容 |
|---|---|
| `journal.txt` / `journal.1.txt` | NicoTV の動きの記録（テキスト 1 行 1 イベント）。約 1 MB でいっぱいになると `journal.1.txt` に回し、古い方は 1 つだけ残す |
| `logcat-<yyyyMMdd-HHmmss>.txt.gz` | システムログ（logcat）のスナップショット。新しい 3 つだけ残す。`dumpsys media.resource_manager`（デコーダーの割り当て状況）も同じファイルの後ろに入る（`DUMP` を許可したとき） |

ジャーナルの 1 行: `2026-12-07T15:15:22.769+09:00 pid=1234 DECODER_INIT kind=video name=OMX.MTK.VIDEO.DECODER.AVC init_ms=38 open=v1a0 player=video`
（時刻はタイムゾーン付きで、システムログの時刻と突き合わせられます。値に空白などがあれば `"…"` で囲み、改行は `\n` にします。）

記録するもの（動画・番組の ID とタイトルは書きますが、URL・Cookie・トークン・アカウント情報は書きません）:
- アプリ: プロセス開始（バージョン・ビルド種別）、前回プロセスが最後に書いた 1 行、画面の表示・非表示、メモリ逼迫（`TRIM_MEMORY`）、未捕捉例外、アカウントの追加・切り替え・ログアウト・期限切れ（どのアカウントかは書かない）
- 動画の再生: 開く・視聴情報の取得（画質）・準備（画質・再開位置）・再生/一時停止・画質変更・ループ・終了・エラー（エラー名・HTTP コード・デコーダー失敗か）・プレイヤーの解放
- 生放送・タイムシフト: 開く・視聴開始/停止・座席の接続・ストリーム受信（画質）・再接続・切断の理由・ストリームのタイムアウト・復旧・エラー・解放
- **デコーダー**: 映像・音声のデコーダーを確保した（名前・初期化にかかった時間）/ 解放した、入力フォーマット（mime・codecs・解像度）、コーデックのエラー、コマ落ちの集計（1 分に 1 回まで）。フレームごと・セグメントごとの記録はありません。

システムログのスナップショットは、デコーダーの初期化に失敗したとき（動画・生放送どちらでも。10 分に 1 回まで）に自動で、また 設定 → 診断 →「今のログを保存」で好きなときに保存します（再起動の前に押してください）。自動で保存できたときは、エラー画面に「（診断ログを保存しました）」と出ます。

### 最初に 1 回だけ（PC から許可する）

システムログを読むには、PC から次を実行して許可します（アプリを再インストールしても残りますが、アンインストールすると消えます）。`DUMP` は任意です。

```sh
adb shell pm grant com.example.nicotv android.permission.READ_LOGS
adb shell pm grant com.example.nicotv android.permission.DUMP
```

許可がないと、ジャーナルは書かれますが、システムログは保存されません（設定画面には「ログを読む許可がありません（PC から許可が必要です）」と出ます）。確認: 設定 →「今のログを保存」で「保存しました（logcat-….txt.gz）」と出れば成功です。

### ファイルを取り出す

```sh
adb pull /sdcard/Android/data/com.example.nicotv/files/diag/
zcat diag/logcat-*.txt.gz | less      # スナップショットを読む
grep -h DECODER diag/journal*.txt     # デコーダーの確保・解放だけを見る
```

### ログバッファを大きくしておく

システムログは RAM 上のリングバッファで、既定の 256K では約 2 分しか残りません。TV の「開発者向けオプション」→「ログバッファのサイズ」を大きい値（たとえば 4M や 16M）にしておくと、保存されるログが長くなります（再起動すると中身は消えます）。

## ビルドとインストール

必要なもの: JDK 17、Android SDK（`platforms;android-37.1`、`build-tools;36.0.0`、`platform-tools`）、開発者向けオプションで adb デバッグを有効にした Android TV。

```sh
cp scripts/local.env.example scripts/local.env   # TV のアドレス（NICOTV_TV）と JDK / SDK のパスを書く
./scripts/install-release.sh                     # リリースビルド → adb install -r → speed-profile コンパイル
# または: ./scripts/install-release.sh 192.168.0.10:5555
```

TV で NicoTV が再生中のときは、インストールを中止します。

設計とAPIのメモは [docs/DESIGN.md](docs/DESIGN.md) にあります。
