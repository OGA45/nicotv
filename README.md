# NicoTV

Android TV 向けのニコニコ動画クライアント（個人利用・サイドロード専用）。

- ランキング / 検索 / 動画詳細 / 再生（HLS・AES-128）/ コメントオーバーレイ
- ログイン（TV 上の WebView、または LAN 経由で `user_session` を送信）
- 視聴履歴 / マイリスト / あとで見る

非公式 API を利用しているため、予告なく動作しなくなる可能性があります。ダウンロード（保存）機能はありません。

## 使用している非公式 API

ニコニコが公式に公開している API は「スナップショット検索 API v2」だけです。**このアプリはそれを使っていません**。下の表はどれも、PC 版の Web サイトが内部で使っている非公開のエンドポイントです（2026-12-05 時点で確認）。
URL・ヘッダーの定義は [`NicoEndpoints.kt`](app/src/main/java/com/example/nicotv/data/remote/NicoEndpoints.kt) の 1 ファイルにまとめてあり、仕様が変わったときはそこと DTO を直します。

| 用途 | メソッド / エンドポイント | ログイン |
|---|---|---|
| 動画情報（ゲスト） | `GET https://www.nicovideo.jp/api/watch/v3_guest/{videoId}?actionTrackId=…` | 不要 |
| 動画情報（ログイン時） | `GET https://www.nicovideo.jp/api/watch/v3/{videoId}?actionTrackId=…` | 必要 |
| 再生 URL の取得 | `POST https://nvapi.nicovideo.jp/v1/watch/{videoId}/access-rights/hls?actionTrackId=…` | 不要 |
| 動画の配信（HLS / AES-128） | `delivery.domand.nicovideo.jp`（プレイリスト・鍵）、`asset.domand.nicovideo.jp`（セグメント） | 不要 |
| コメント | `POST {nvComment.server}/v1/threads`（例: `https://public.nvcomment.nicovideo.jp`） | 不要 |
| ランキング | `GET https://nvapi.nicovideo.jp/v1/ranking/genre/{genre}?term=24h\|hour` | 不要 |
| 検索 | `GET https://nvapi.nicovideo.jp/v2/search/video?keyword=…&sortKey=…` | 不要 |
| 自分の情報（ログイン確認） | `GET https://nvapi.nicovideo.jp/v1/users/me` | 必要 |
| 視聴履歴 | `GET https://nvapi.nicovideo.jp/v2/users/me/watch/history?limit=…&cursor=…` | 必要 |
| マイリスト一覧 | `GET https://nvapi.nicovideo.jp/v1/users/me/mylists` | 必要 |
| マイリストの中身 | `GET https://nvapi.nicovideo.jp/v1/users/me/mylists/{id}` | 必要 |
| あとで見る | `GET https://nvapi.nicovideo.jp/v1/users/me/watch-later` | 必要 |
| ログイン画面（WebView で表示） | `https://account.nicovideo.jp/login?site=niconico` | — |

### 再生の流れ

1. 動画情報（watch API）から `accessRightKey`、`watchTrackId`、画質一覧、コメント取得用のパラメータを受け取る。
2. access-rights API に、選んだ映像と音声の組を `X-Access-Right-Key` 付きで POST する。マスタープレイリストの URL と、Cookie `domand_bid` が返ってくる。
3. Media3（ExoPlayer）で HLS を再生する。AES-128 の鍵の取得には `domand_bid` が必要。Cookie なしでは 403 になる。

### 送っているヘッダーと Cookie

- `X-Frontend-Id: 6` と `X-Frontend-Version: 0`。PC 版 Web クライアントの識別値で、ニコニコの API ホストにだけ付けている。
- `X-Access-Right-Key` と `X-Request-With: https://www.nicovideo.jp`。access-rights API にだけ付けている。
- User-Agent はブラウザ相当。
- Cookie:
  - `user_session`：ログイン用。`nicovideo.jp` 以外には送らない。
  - `domand_bid`：配信の鍵を取得するため。

### 参考にした実装

- [yt-dlp](https://github.com/yt-dlp/yt-dlp) の `yt_dlp/extractor/niconico.py`
- [kongyo2/niconicojs](https://github.com/kongyo2/niconicojs)
- [tor4kichi/Hohoema](https://github.com/tor4kichi/Hohoema)

### 注意

- どれも非公開の API なので、予告なく変更・停止される可能性があります。
- ニコニコ規約の「サーバーに過度の負担を及ぼす行為」に当たらないよう、リクエストを並列で大量に送らない作りにしています（例: ホームのランキングは 1 行ずつ順番に読み込む）。

## ビルドとインストール

必要なもの: JDK 17、Android SDK（`platforms;android-37.1`、`build-tools;36.0.0`、`platform-tools`）、開発者向けオプションで adb デバッグを有効にした Android TV。

```sh
cp scripts/local.env.example scripts/local.env   # TV のアドレス（NICOTV_TV）と JDK / SDK のパスを書く
./scripts/install-release.sh                     # リリースビルド → adb install -r → speed-profile コンパイル
# または: ./scripts/install-release.sh 192.168.0.10:5555
```

TV で NicoTV が再生中のときは、インストールを中止します。

設計とAPIのメモは [docs/DESIGN.md](docs/DESIGN.md) にあります。
