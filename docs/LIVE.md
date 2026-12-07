# ニコニコ生放送（live.nicovideo.jp）調査メモ — 生放送とタイムシフトの視聴

NicoTV で生放送とタイムシフトを再生するための仕様メモ。調査日は 2026-12-06、**ゲスト（未ログイン）だけで確認**した。

- 表記: **確認済み (2026-12-06)** は実サービスで確かめた事実。**未確認（出典: …）** はソースコードなどから読み取ったもので、ログイン時の挙動はこちら。
- 実験コードは `app/src/test/java/com/example/nicotv/data/LiveProbeTest.kt`（`-PliveApi=true` のときだけ動く）。アプリ本体のクラスで同じ流れを確かめるのは `app/src/test/java/com/example/nicotv/data/live/LiveProductionProbeTest.kt`（同じく `-PliveApi=true`）。
  - 例: `./gradlew --offline testDebugUnitTest --rerun -PliveApi=true --tests '*LiveProbe*'`
  - 番組の指定: `NICOTV_LIVE_LV=lv…` / `NICOTV_TS_LV=lv…`（環境変数は Gradle のキャッシュ判定に入らないので `--rerun` を付ける）
- サンプル中のトークン・署名・ユーザー名は省略（`…`）またはダミーに置き換えてある。
- 参考にした実装
  - yt-dlp `yt_dlp/extractor/niconico.py`（`NiconicoLiveIE`）と `yt_dlp/downloader/niconico.py`（`NiconicoLiveFD`）
  - tsukumijima/NDGRClient（MIT。NDGR の Python 実装）
  - n-air-app/nicolive-comment-protobuf（MIT。.proto 定義）
  - tor4kichi/NiconicoToolkit（Hohoema の API 層。タイムシフト予約・フォロー通知）
  - **PC 版視聴ページ自身の JS**（`nicolive.cdn.nimg.jp/relive/program-watch/scripts/nicolib.*.js` など）。メッセージ名・切断理由・エラーコードの一覧はここから取った。

---

## 0. 結論（先に要点）

1. 視聴ページの HTML にある `embedded-data` から `site.relive.webSocketUrl` を取り、WebSocket で `startWatching` を送る。返ってくる `stream.uri` が HLS、`messageServer.viewUri` がコメント（NDGR）の入口になる。**ゲストでも視聴でき、生放送もタイムシフトも同じ流れ**。（確認済み）
2. 生放送の HLS は **LL-HLS（fMP4 / CMAF `.cmfv`）+ AES-128**。仕組みは動画（domand）とほぼ同じ。
   - **鍵 URL だけが Cookie `dlive_bid` を要求する**（無いと 403）。Cookie は WebSocket の `stream.cookies` で渡される。
   - プレイリストとセグメントは CloudFront の署名付き URL（有効 24 時間）で、Cookie は要らない。（確認済み）
3. タイムシフトの HLS は **VOD 型**（`#EXT-X-PLAYLIST-TYPE:VOD` + `#EXT-X-ENDLIST`、6 秒セグメント）。
   - 先頭の `EXT-X-PROGRAM-DATE-TIME` が `vposBaseTime` と一致する。つまり「再生位置 = コメントの vpos」になり、**今の CommentOverlay の時刻計算がそのまま使える**。（確認済み）
4. コメントは NDGR（HTTP の長期接続で protobuf を流す方式）。実際のコメントの取得と復号まで確認した（生放送・タイムシフトの両方）。
   - 使う protobuf メッセージは数個なので、**手書きの最小デコーダー（約 150 行）を勧める**。（確認済み）
5. 一覧
   - キーワード検索: `GET https://live.nicovideo.jp/front/api/pages/search/v1/programs`（JSON）
   - カテゴリ別: `GET https://live.nicovideo.jp/front/api/pages/recent/v1/programs`（JSON）
   - 人気ランキング: JSON API は見つからず、`/ranking` の HTML の `embedded-data` を読む
   - フォロー中の番組（ログイン必須）: `/front/api/pages/follow/v1/programs` か `papi.live.nicovideo.jp/api/relive/notifybox.content.php`。ゲストで 401 になることだけ確認した。

---

## 1. 視聴ページ（watch）

### 1.1 `GET https://live.nicovideo.jp/watch/{lvId}` — 確認済み (2026-12-06)

- HTML の `<script id="embedded-data" data-props="…">` に、HTML エスケープ（`&quot;` など）された JSON が入っている。
- `/ranking` ページも同じ `embedded-data` 形式。トップページだけは `<script id="DAT-csr-data" data-value="…">` で、中身は `props` の下にある。
- ヘッダーは通常のブラウザ UA と `Accept-Language: ja` でよい。
- 応答の `Set-Cookie` に `nicosid`、`audience_token`（ゲストは `anonymous-user-…`、`Max-Age=86400`）、`nicolivehistory` がある。

使う値（サンプルは整形・省略済み）:

```jsonc
{
  "program": {
    "nicoliveProgramId": "lv351955910",
    "title": "…",
    "description": "<b>…</b>",               // HTML
    "status": "ON_AIR",                     // RELEASED(開始前) | ON_AIR | ENDED
    "providerType": "community",           // community(ユーザー) | channel | official
    "supplier": { "name": "…", "programProviderId": "52053485" },
    "openTime": 1796518200, "beginTime": 1796518800,   // epoch 秒
    "endTime": 1796624400, "scheduledEndTime": 1796602800,
    "vposBaseTime": 1796518200,             // コメントの vpos=0 にあたる時刻（epoch 秒）
    "thumbnail": { "small": "…80x80", "large": "…192x144",
                   "huge": { "s1920x1080": "https://listing-thumbnail.live.nicovideo.jp?image=…&w=1920&h=1080&v=…",
                             "s1280x720": "…", "s640x360": "…", "s352x198": "…" } },
    "stream": { "maxQuality": "super_high" },
    "isFollowerOnly": false,
    "statistics": { "watchCount": 8037, "commentCount": 1069, "timeshiftReservationCount": 27 },
    "tag": { "list": [ … ] }
  },
  "socialGroup": { "type": "channel", "id": "ch2627923", "name": "…", "isPayChannel": false,
                   "thumbnailImageUrl": "…/128x128/ch2627923.jpg", "isFollowed": false, "isJoined": false },
  "site": {
    "frontendId": 9,
    "relive": {
      "webSocketUrl": "wss://a.live2.nicovideo.jp/wsapi/v2/watch/1350…?audience_token=anonymous-user-…",
      "audienceToken": "anonymous-user-…",
      "csrfToken": ""
    }
  },
  "user": { "isLoggedIn": false, "accountType": "non", "allowSensitiveContents": false },
  "player": { "audienceToken": "…", "streamAllocationType": "premiumHigh" },   // premiumHigh | allHigh | single
  "userProgramWatch": { "canWatch": true, "expireTime": null, "payment": { "hasTicket": false },
                        "isCountryRestrictionTarget": false, "country": "JP" },   // regionName もある（使わない）
  "programWatch": { "condition": { "needLogin": false } },          // 有料なら "payment": "Ticket" が付く
  "userProgramReservation": { "isReserved": false },
  "programTimeshift": { "watchLimit": "Unlimited",
                        "publication": { "status": "Open", "expireTime": 1812121200 },   // Before | Open | …
                        "reservation": { "expireTime": 1796518800 } },
  "programTimeshiftWatch": { "condition": { "needReservation": false } },
  "userProgramTimeshiftWatch": { "status": null },                  // ゲストで予約が要る番組は "NoPermission"
  "programAccessControl": { "visibilityType": "public" }
}
```

- `webSocketUrl` の形は 3 通り。
  - 公式・チャンネルの生放送: `wss://a.live2.nicovideo.jp/wsapi/v2/watch/{数字}?audience_token=…`
  - ユーザー生放送: `wss://a.live2.nicovideo.jp/unama/wsapi/v2/watch/{数字}?audience_token=…`
  - タイムシフト: `…/watch/{id}/timeshift?audience_token=…`
  - 視聴できないときは空文字。
- **接続するときは `&frontend_id=9` を付ける**（公式 JS も yt-dlp も付けている）。Origin は `https://live.nicovideo.jp`。
- ゲストの audience_token は `anonymous-user-{uuid}_{番組の数字}_{期限 epoch}_{署名}` の形。期限は約 24 時間。WebSocket の URL は毎回、視聴ページを取り直して得る（使い回さない）。

### 1.2 ゲストとログインの違い

- 確認済み (2026-12-06)
  - ゲスト: `user.isLoggedIn:false`、`accountType:"non"`、`messageServer.hashedUserId` なし。
  - 画質: `streamAllocationType:"premiumHigh"` の番組では、ゲストは `high` / `super_high` を選べない（§3.4）。
  - タイムシフト予約が要る番組は、ゲストには `webSocketUrl:""` が返る。
- 未確認（出典: NDGRClient、NiconicoToolkit、公式 JS）
  - ログイン時（Cookie `user_session`）は audience_token がユーザーに紐づき、`messageServer` に `hashedUserId` が付く。
  - プレミアム会員は高画質を選べる。
  - 同じアカウントで 2 か所から視聴すると、古い方に `disconnect` `TAKEOVER` が来る（公式 JS に理由として定義されている）。

### 1.3 HTML を読まずに済む JSON API はあるか

- 確認済み (2026-12-06): **WebSocket の URL を返す JSON API は見つからなかった**。視聴ページの HTML を読むしかない。yt-dlp・NDGRClient・NiconicoToolkit もすべて HTML を読んでいる。
- 番組情報だけなら、ゲストで使える JSON がある。確認済み (2026-12-06):
  - `GET https://api.cas.nicovideo.jp/v1/services/live/programs/{lvId}` → `data.{id, title, description, onAirTime, showTime, viewers, comments, timeshiftReservedCount, thumbnailUrl, listingThumbnailUrl, liveCycle("on_air"…), providerType("user"…), isMemberOnly, isPayProgram, isDomesticOnly, tags, …}`
  - `GET https://live2.nicovideo.jp/watch/{lvId}/programinfo` はゲストだと 401 `UNAUTHORIZED`。

---

## 2. WebSocket（視聴セッション）

### 2.1 接続と `startWatching` — 確認済み (2026-12-06)

```
wss://a.live2.nicovideo.jp/…/watch/…?audience_token=…&frontend_id=9
Origin: https://live.nicovideo.jp
User-Agent: (ブラウザ UA)
```

送るメッセージ（公式 JS の encoder と同じ形。yt-dlp もほぼ同じ）:

```json
{"type":"startWatching","data":{
  "stream":{"quality":"abr","protocol":"hls","latency":"high","accessRightMethod":"single_cookie","chasePlay":false},
  "room":{"protocol":"webSocket","commentable":true},
  "reconnect":false}}
```

- `quality`
  - 値: `abr` | `super_high` | `high` | `normal` | `low` | `super_low` | `audio_high` | `audio_only`
  - 新しい名前もある: `8Mbps1080p60fps`、`6Mbps1080p30fps`、`4Mbps720p60fps`、`1.5Mbps480p30fps`、`480kbps288p30fps`
  - 番組によって使える値が違う（`stream.availableQualities` を見る）。**使えない値を指定すると、エラーではなく近い画質に置き換えられる**（確認済み: `super_high` → `normal`、`super_low` → `480kbps288p30fps`）。
- `protocol`: `hls`（公式 JS には `hls+fmp4`・`webrtc` なども定義されているが、`hls` で fMP4 が返る）。
- `latency`: `high` | `low`。
  - 返ってくるプレイリストは、どちらでも LL-HLS（`EXT-X-PART`・`PART-HOLD-BACK=1.0`）だった。違いはクライアント側の追従の仕方だけと見られる。
  - `stream` メッセージの `latency` は `null`。
- `accessRightMethod`: `single_cookie`。鍵用の Cookie（`dlive_bid`）が `stream.cookies` で渡される。
- `chasePlay`: 追っかけ再生。`false` にする。
- `reconnect`: 再接続のときだけ `true`。
- `room.commentable`
  - コメント投稿用の設定。閲覧だけなら `false` でも `messageServer` は来た（確認済み）。
  - NDGRClient は `{"reconnect":false}` だけを送ってコメントを取っている。

### 2.2 受け取るメッセージ — 確認済み (2026-12-06)

接続直後（0.1〜0.6 秒以内）にまとめて届く。

| type | data（サンプル） | 用途 |
|---|---|---|
| `serverTime` | `{"currentMs":"2026-12-06T11:42:02.689+09:00"}` | サーバー時刻（時計のずれの補正） |
| `seat` | `{"keepIntervalSec":30}` | keepSeat を送る間隔 |
| `stream` | 下を参照 | HLS の URL・Cookie・画質一覧 |
| `schedule` | `{"begin":"2026-12-06T10:00:00+09:00","end":"2026-12-06T13:30:00+09:00"}` | 開始・終了予定（延長されると再送される: 未確認） |
| `messageServer` | `{"viewUri":"https://mpn.live.nicovideo.jp/api/view/v4/BBwu…","vposBaseTime":"2026-12-06T10:00:00+09:00"}`（ログイン時は `hashedUserId` も付く: 未確認） | コメント（NDGR）の入口 |
| `akashicMessageServer` | `{"viewUri":"https://mpn.live.nicovideo.jp/api/view/v4/BBz3…"}` | ニコ生ゲーム（Akashic）用。使わない |
| `statistics` | `{"viewers":2933,"comments":5357,"adPoints":61800,"giftPoints":3350}` | 来場者数とコメント数。約 60 秒ごと |
| `ping` | なし | **`{"type":"pong"}` を返す**。約 30 秒ごと |

`stream` のサンプル:

```json
{"type":"stream","data":{
  "uri":"https://livedelivery.dlive.nicovideo.jp/hlsbid/playlists/6b14…/4766…/multivariant/variant.m3u8?Key-Pair-Id=K32J…&Policy=eyJT…&Signature=MEQC…",
  "syncUri":"https://livedelivery.dlive.nicovideo.jp/hlsbid/playlists/…/multivariant/stream…?…",
  "quality":"abr",
  "availableQualities":["abr","super_high","1.5Mbps480p30fps","480kbps288p30fps","audio_high","audio_only"],
  "protocol":"hls",
  "latency":null,
  "cookies":[{"name":"dlive_bid","value":"…","domain":"nicovideo.jp","path":"/","secure":true,"expires":"Sat, 06 Dec 2036 02:43:38 GMT"}]}}
```

- タイムシフトの `stream` には `beginTime` と `endTime` も付く（確認済み）。
- `syncUri` に GET すると 403 AccessDenied だった。使い道は不明で、無くても再生に支障はない。
- `room` メッセージは来ない（旧コメントサーバーの名残。今のコメントは `messageServer` の NDGR）。

公式 JS が扱っているほかの type（未確認。出典: `nicolib.*.js`）:

- `reconnect` `{audienceToken, waitTimeSec}`: 公式 JS は max(3 秒, waitTimeSec + 乱数) 待ってから、新しいトークンで再接続する。
- `postkey`、`postCommentResult`、`eventState`、`moderator`、`removeModerator`、`userFollow`、`storyboard`、`resume`、`rooms`、`actionComment`
- `disconnect` / `error`（§2.4）

### 2.3 送るもの — 確認済み (2026-12-06)

| 送るメッセージ | いつ |
|---|---|
| `{"type":"pong"}` | `ping` を受け取るたびに（公式 JS と同じ。yt-dlp は続けて keepSeat も送る） |
| `{"type":"keepSeat"}` | `seat.keepIntervalSec`（30 秒）ごと。公式 JS は seat を受け取ってからタイマーで送る |
| `{"type":"changeStream","data":{"quality":"super_low","protocol":"hls","latency":"low","accessRightMethod":"single_cookie","chasePlay":false}}` | 画質を変えるとき。**約 0.1 秒で新しい `stream` メッセージが来る**。URI もパスの一部（`…/playlists/{番組}/{ストリーム}/`）も変わるので、プレイヤーを準備し直す |
| `{"type":"getStream"}` | 未確認。公式 JS にある。stream を再送させる |

- **keepSeat を送らなかった場合**（確認済み）: pong だけを返して 90 秒待ったが、切断されなかった。ping は 30 秒ごとに届き続けた。
  - それより長く放置したときの動作は未確認。座席の解放や来場者数の扱いに関わると見られるので、**仕様どおり 30 秒ごとに送る**。
- **同じトークンで 2 本接続した場合**（確認済み、ゲスト）: 同じ `webSocketUrl` で 2 本開くと、両方に stream が来た。20 秒のあいだ、どちらも切断されなかった。
  - ログイン時に別の端末で視聴すると `disconnect` `TAKEOVER` が来るはずだが、これは未確認（公式 JS に定義あり）。

### 2.4 切断の理由とエラー — 未確認（出典: 公式 JS `nicolib.*.js` の定数）

`{"type":"disconnect","data":{"reason":"…"}}` の `reason`:

| reason | 表示する日本語の例 |
|---|---|
| `END_PROGRAM` | 番組が終了しました |
| `TAKEOVER` | 別の場所で視聴が始まったため、視聴を終了しました |
| `NO_PERMISSION` | この番組を視聴する権限がありません |
| `CROWDED` / `TEMPORARILY_CROWDED` | 混雑のため視聴できません。しばらくしてからお試しください |
| `TOO_MANY_WATCHINGS` / `TOO_MANY_CONNECTIONS` | 同時に視聴している番組が多すぎます |
| `PING_TIMEOUT` | 通信が途切れました（→ 再接続する） |
| `SERVICE_TEMPORARILY_UNAVAILABLE` / `MAINTENANCE_IN` | メンテナンス中または一時的に利用できません |
| `USER_BANNED` | このアカウントは視聴が制限されています |
| `TIMESHIFT_PERMISSION_EXPIRED` | タイムシフトの視聴期限が切れました |

`{"type":"error","data":{"code":"…"}}` の `code`:
`INVALID_MESSAGE`, `CONNECT_ERROR`, `BROADCAST_NOT_FOUND`, `INTERNAL_SERVERERROR`, `INVALID_STREAM_QUALITY`, `NO_THREAD_AVAILABLE`, `NO_ROOM_AVAILABLE`, `NO_PERMISSION`, `NOT_ON_AIR`, `COMMENT_LOCKED`, `NO_STREAM_AVAILABLE`, `CONTENT_NOT_READY`, `COMMENT_POST_*`。

- yt-dlp は `body.code` を読んでいる。公式 JS は `body` があれば `CONNECT_ERROR` として扱い、なければ `data.code` を読む。

---

## 3. HLS

### 3.1 生放送 — 確認済み (2026-12-06)

マスタープレイリスト（`livedelivery.dlive.nicovideo.jp/hlsbid/playlists/…/multivariant/variant.m3u8?Key-Pair-Id&Policy&Signature`）:

```
#EXTM3U
#EXT-X-VERSION:6
#EXT-X-INDEPENDENT-SEGMENTS
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="main-audio-192Kbps",NAME="Main Audio",DEFAULT=YES,URI="https://livedelivery…/media/main-audio-192Kbps.m3u8?…"
#EXT-X-STREAM-INF:BANDWIDTH=3280800,AVERAGE-BANDWIDTH=3000000,CODECS="avc1.640C1F,mp4a.40.2",RESOLUTION=1280x720,FRAME-RATE=30.000,AUDIO="main-audio-192Kbps"
https://livedelivery…/media/main-video-….m3u8?…
#EXT-X-STREAM-INF:BANDWIDTH=1630800,…,RESOLUTION=854x480,…
#EXT-X-STREAM-INF:BANDWIDTH=508800,…,RESOLUTION=512x288,…
```

メディアプレイリスト:

```
#EXT-X-VERSION:6
#EXT-X-TARGETDURATION:3
#EXT-X-MEDIA-SEQUENCE:2668
#EXT-X-PART-INF:PART-TARGET=0.50000
#EXT-X-SERVER-CONTROL:PART-HOLD-BACK=1.00000,CAN-BLOCK-RELOAD=YES
#EXT-X-KEY:METHOD=NONE
#EXT-X-MAP:URI="https://livedelivery…/hls/segments/…/init_….cmfv?…"        ← 初期化セグメントは暗号化なし
#EXT-X-KEY:METHOD=AES-128,URI="https://livedelivery…/hlsbid/keys/…?…",IV=0x9111…
#EXT-X-PROGRAM-DATE-TIME:2026-12-06T02:41:45.000Z                       ← セグメントごとに付く
#EXTINF:3.00000,
https://livedelivery…/hls/segments/…/2668.cmfv?…
…
#EXT-X-PART:URI="…/2680_1.cmfv?…",DURATION=0.50000
#EXT-X-PRELOAD-HINT:TYPE=PART,URI="…/2680_2.cmfv?…"
#EXT-X-RENDITION-REPORT:URI="main-audio-192Kbps.m3u8?…",LAST-MSN=2680,LAST-PART=1
```

- 映像は H.264（`avc1.4D4015`〜`avc1.640C1F`）、音声は AAC（`mp4a.40.2`）。CMAF fMP4（`.cmfv`、`Content-Type: video/mp4`）、映像と音声は別トラック。
- セグメントは 3 秒、パートは 0.5 秒。プレイリストには常に約 5 セグメント（15 秒）が載る。
- `EXT-X-PROGRAM-DATE-TIME` は実際の時刻。最新セグメントの終わりは、手元の時計とほぼ同じ（差 0.1 秒）。
- セグメント全体が AES-128 で暗号化されている（先頭バイトが `ftyp`/`moof` ではない）。初期化セグメント（`EXT-X-MAP`）は `METHOD=NONE` の範囲にある。
- **Cookie が要るもの**:

  | リクエスト | Cookie なし | `dlive_bid` あり |
  |---|---|---|
  | マスター・メディアプレイリスト | 200 | 200 |
  | セグメント | 200 | 200 |
  | 鍵（`/hlsbid/keys/…`） | **403** | 200（16 バイト） |

  `dlive_bid` は `stream.cookies` で渡される（`domain=nicovideo.jp`、`path=/`、`secure`、有効 10 年）。共有 OkHttpClient の CookieJar に入れれば、Media3 の OkHttpDataSource が自動で付ける（動画の `domand_bid` と同じ仕組み）。
- **署名付き URL の有効期限**: CloudFront の `Policy` に入っている `AWS:EpochTime` は**発行から 86400 秒（24 時間）**。リソースは `…/playlists/{番組}/{ストリーム}/*`。
  - 24 時間を超えて見続けるときや 403 が出たときは、`getStream` か `changeStream`（同じ画質）で取り直す（未確認）。
- 画質の例（ユーザー生放送、ゲスト）: abr のマスターには 720p 3Mbps、480p 1.5Mbps、288p 480kbps と音声 192k が載る。`changeStream` で 1 画質を選ぶと、マスターにはその画質だけが載る。

### 3.2 タイムシフト — 確認済み (2026-12-06)

`stream.uri` は `https://assetdelivery.dlive.nicovideo.jp/hlsbid/vod/{…}/playlists/variants/{…}?Policy=…&Signature=…&Key-Pair-Id=…`。

```
#EXT-X-VERSION:9
#EXT-X-TARGETDURATION:6
#EXT-X-MEDIA-SEQUENCE:1
#EXT-X-PLAYLIST-TYPE:VOD
#EXT-X-MAP:URI="https://asset1.dlive.nicovideo.jp/…/video/1/trial-…/init00….?…"
#EXT-X-KEY:METHOD=AES-128,URI="https://assetdelivery.dlive.nicovideo.jp/hlsbid/vod/…/keys/trial-…?…",IV=0x…
#EXT-X-PROGRAM-DATE-TIME:2026-12-06T10:30:00.000+09:00       ← = vposBaseTime
#EXTINF:6.0,
…
#EXT-X-ENDLIST
```

- 全体が載った **VOD プレイリスト**（スライドしない）。PDT は約 1 分おきに付く。
- 先頭の PDT が `vposBaseTime` と一致した（2 番組で確認）。
- 例: 77 分の番組は 776 セグメント・4652 秒。26 時間の番組（lv43004420）は 15790 セグメント・33,167 行。
  - URL 1 本ごとに署名が付くので、**長い番組ほどプレイリストが数 MB になる**。TV のメモリでの解析時間は実機で確認が要る。
- マスターに `&start=600` を付けても内容は変わらなかった（NiconicoToolkit の `MakeSeekedHLSUri` は付けているが、今は意味がない）。**シークは普通に `player.seekTo()` でよい**。
- 鍵の仕組みは生放送と同じ（`stream.cookies` に `dlive_bid`）。
- パスの `trial-` は、無料公開の公式番組でも付いていた。意味は不明。

### 3.3 Media3 で再生できるか

- 確認済み（構成から判断）: HLS・fMP4・セグメント全体の AES-128・LL-HLS（PART / PRELOAD-HINT / ブロッキングリロード）・VOD は、どれも Media3 1.11 の `HlsMediaSource` が対応している形式。特殊な点は「鍵だけ Cookie が要る」ことだけで、domand と同じ仕組みで解決できる。
- **未確認（実機で要確認）**: 生放送では、Media3 が LL-HLS の `PART-HOLD-BACK=1.0s` を目標遅延にして、ライブ端に貼り付こうとする。非力な TV ではバッファ不足になりやすい。
  - 生放送の `MediaItem` に `LiveConfiguration.Builder().setTargetOffsetMs(6_000)` などを指定して、余裕を持たせるのがよい（目安 4〜8 秒。実機で調整する）。
- 生放送のときは `Timeline.Window.windowStartTimeMs`（PDT から計算される）が使える。`windowStartTimeMs + player.currentPosition` が「いま画面に出ているフレームの実時刻」になる。これをコメントの同期に使う（§4.5）。

### 3.4 画質と会員種別 — 確認済み (2026-12-06、ゲスト)

| 番組 | `program.stream.maxQuality` | `player.streamAllocationType` | ゲストの `availableQualities` |
|---|---|---|---|
| ユーザー生放送 | super_high | （記録していない） | abr, super_high, 1.5Mbps480p30fps, 480kbps288p30fps, audio_high, audio_only |
| チャンネル（ニコニコ実況） | high | allHigh | abr, high, normal, low, super_low, audio_high, audio_only |
| 公式（馬房定点） | super_high | **premiumHigh** | abr, normal, low, super_low, audio_high（**high / super_high なし**） |

- `premiumHigh` は、高画質がプレミアム会員限定という意味と見られる。ゲストが `super_high` を指定すると `normal` が返る（エラーにはならない）。
- UI では、`availableQualities` にない画質を出さない。maxQuality より低ければ「プレミアム会員は高画質で視聴できます」と出せる。

---

## 4. コメント（NDGR）

### 4.1 流れ — 確認済み (2026-12-06)

```
messageServer.viewUri  =  https://mpn.live.nicovideo.jp/api/view/v4/{token}

GET {viewUri}?at=now          → ChunkedEntry の列。すぐ（約 60〜130ms）に next だけが返って閉じる
GET {viewUri}?at={next.at}    → backward, previous×2, segment… を返し、約 20 秒後に next を返して閉じる
   ├ segment.uri   (https://mpn.live.nicovideo.jp/data/segment/v4/…)  → ChunkedMessage の列
   ├ previous.uri  (同上の形式)：少し前の 16 秒ぶん
   └ backward.segment.uri (https://mpn.live.nicovideo.jp/data/backward/v4/…) → PackedSegment（過去ログ）
GET {viewUri}?at={次の next.at} … を繰り返す
```

- view も segment も**長期接続**で、本文は **length-delimited protobuf**（varint の長さ + メッセージ を繰り返す）。
  - 生放送の segment は 16 秒ぶん（`from`〜`until`）を受け持つ。`until` までコメントが届くたびに少しずつ流れてきて、`until` で閉じる。
  - 実測: 接続後に投稿されたコメントは、**`meta.at` から 36〜50ms で届いた**。view は最大約 20〜32 秒で閉じる。読み取りタイムアウトは 40 秒程度にする。
- `backward`（PackedSegment）は、length-delimited ではない普通の protobuf 1 個。中身は過去ログ約 400 件と、さらに過去への `next.uri`。
- ヘッダー: 普通のブラウザ UA、`Origin: https://live.nicovideo.jp`、`Referer: https://live.nicovideo.jp/`。Cookie や X-Frontend-Id は要らない（ゲストで確認）。
- 公式 JS の生放送での扱い
  - `at=now` の応答に segment があっても読まずに、`next.at` だけ使う。
  - 次の view で来た `segment` は、`from` まで待ってから（最大 30 秒）取りに行く。
  - NDGRClient は segment を見つけしだい取りに行く。どちらでも動く。

デコードした実例（生放送、確認済み。ユーザー ID は出力していない）:

```
segment(from=02:43:33Z, until=02:43:49Z) を受信
  signal=Flushed
  state statistics(viewers=2927, comments=5359, adPoints=61800, giftPoints=3350)
  chat no=5361 vpos=621314 pos=naka size=medium color=(なし) premium=false 184=true text='負け認めるんですね'
  chat no=5362 vpos=622085 pos=naka size=medium color=(なし) premium=false 184=true text='釣りしたいね'
  …
```

### 4.2 スキーマ — 確認済み (2026-12-06)

- 出典: <https://github.com/n-air-app/nicolive-comment-protobuf>（**MIT License**、Copyright (c) 2024 n-air-app、2026-12-02 更新）の `proto/dwango/nicolive/chat/…`。
  - 元はドワンゴの非公開リポジトリ `ndgr-edge-proto` で、これはその公開版。
- アプリに .proto を同梱する場合や、フィールド番号を写す場合は、MIT の著作権表示を `docs/` か `NOTICE` に書く。

使うのは次のフィールドだけ（フィールド番号: 名前）:

```
ChunkedEntry      oneof entry { 1: MessageSegment segment; 2: BackwardSegment backward; 3: MessageSegment previous; 4: ReadyForNext next }
  ReadyForNext    1: int64 at                      // 次の ?at= に渡す（epoch 秒）
MessageSegment    1: Timestamp from; 2: Timestamp until; 3: string uri
BackwardSegment   1: Timestamp until; 2: PackedSegment.Next segment{1: uri}; 3: PackedSegment.StateSnapshot snapshot{1: uri}
PackedSegment     1: repeated ChunkedMessage messages; 2: Next next{1: uri}; 3: StateSnapshot snapshot{1: uri}
ChunkedMessage    1: Meta meta{1: string id; 2: Timestamp at; 3: NicoliveOrigin origin}
                  oneof payload { 2: NicoliveMessage message; 4: NicoliveState state; 5: Signal signal(enum 0=Flushed) }
NicoliveMessage   oneof data { 1: Chat chat; 7: SimpleNotification; 8: Gift; 9: Nicoad; 17: TagUpdated; 20: Chat overflowed_chat;
                               22: ForwardedChat; 23: SimpleNotificationV2; … }
Chat              1: string content; 2: optional string name; 3: int32 vpos; 4: AccountStatus account_status(0 Standard,1 Premium);
                  5: optional int64 raw_user_id; 6: optional string hashed_user_id; 7: Modifier modifier; 8: int32 no
Chat.Modifier     1: Pos position(0 naka, 1 shita, 2 ue); 2: Size size(0 medium, 1 small, 2 big);
                  oneof color { 3: ColorName named_color; 4: FullColor full_color{1 r, 2 g, 3 b} };
                  5: Font font(0 defont, 1 mincho, 2 gothic); 6: Opacity opacity(0 Normal, 1 Translucent)
  ColorName       0 white,1 red,2 pink,3 orange,4 yellow,5 green,6 cyan,7 blue,8 purple,9 black,
                  10 white2,11 red2,12 pink2,13 orange2,14 yellow2,15 green2,16 cyan2,17 blue2,18 purple2,19 black2
NicoliveState     1: Statistics{1 viewers, 2 comments, 3 ad_points, 4 gift_points, 6 timeshift_reservations}; 4: Marquee(運営コメント);
                  5: CommentLock; 6: CommentMode; 9: ProgramStatus{1 state: 0 Unknown, 1 Ended}; 3: MoveOrder(Jump/Redirect) …
Timestamp         1: int64 seconds; 2: int32 nanos
```

- **本文** は `Chat.content`。**位置・サイズ・色** は `Chat.modifier`。
  - `named_color` も `full_color` も無ければ白（実データでは「色なし」と「white(0)」の両方があった）。
  - `*2` の色はプレミアム会員用の色: white2=#CCCC99、red2=#CC0033、pink2=#FF33CC、orange2=#FF6600、yellow2=#999900、green2=#00CC66、cyan2=#00CCCC、blue2=#3399FF、purple2=#6633CC、black2=#666666（未確認。出典: 旧コマンド niconicowhite/truered などの一般的な値）。
- **時刻** は 2 つある。
  - `meta.at`: サーバーが受け取った時刻。
  - `Chat.vpos`: 1/100 秒単位。**`vposBaseTime*1000 + vpos*10` = 投稿者が見ていた映像の時刻**。
  - 実測（生放送）: `meta.at − (vposBase + vpos×10)` は、多くが +0.1〜+8 秒（投稿者側の遅延）だった。まれに −0.7 秒や +16 秒もあった。
  - 公式 JS は、タイムシフトでは `vpos*10 + vposBaseTime*1000` を表示時刻に使う。
- `raw_user_id == 0` は匿名（184）。`overflowed_chat` は通常は表示しない（NDGRClient の注釈による）。
- 運営コメントは `NicoliveState.marquee` で来る。v1 では表示しなくてよい。
- 実データでは、コメント 1 件ごとに `state.statistics` も届いていた（来場者数とコメント数をリアルタイムに出せる）。

### 4.3 タイムシフトのコメント — 確認済み (2026-12-06)

`GET {viewUri}?at={epoch 秒}` に、**再生位置に対応する時刻**（`vposBaseTime + 再生位置`）を渡す。生放送と違い、**待たずにすぐ返って閉じる**（約 120ms）。

```
?at=1299825660 (= vposBase+60s) →
  backward(until=…06:40:16Z, segment=…/backward/v4/…, snapshot=…/snapshot/v4/…)
  previous(06:40:16–06:40:32), previous(06:40:32–06:40:48)
  segment (06:40:48–06:41:04), segment (06:41:04–06:41:20)
  next(at=1299825680)          ← 最後の segment の until。続きはこの at で取る
```

- segment の取得もすぐ終わる（0.5 秒前後、長期接続にならない）。
- 2011 年の番組（約 225 万コメント）でも 90 件取れた。`vpos`・`meta.at`・本文・色などは生放送と同じ形。
- 1 回の view で、指定時刻の約 44 秒前から 20 秒後までが返る。`next.at` を使って 20〜30 秒ずつ先読みする。
- **シークしたら** 今の取得を止め、表示用のリストを空にして、`?at={vposBase + 新しい位置}` から取り直す。
  - 公式 JS は、新規に開いたときだけ `backward` → `snapshot` → `previous` → `segment` の順に読み、その後は `next` で進めている。
  - 過去ログを遡る必要はない（再生位置の少し前の previous だけで足りる）。
- 生放送だった時間のコメントだけで、タイムシフトの視聴中に付いたコメントは無い（未確認。新しい番組で確かめられていない）。

### 4.4 protobuf の実装方法 — 推奨: 手書きの最小デコーダー

| 方式 | 長所 | 短所 |
|---|---|---|
| **手書き**（`LiveProbeTest` の `Pb` / `decodeEntry` / `decodeMessage` / `decodeChat` を移植。約 150 行） | 依存なし、APK 増分は数 KB。未知のフィールドは skip されるので、スキーマに追加があっても壊れにくい。R8 の keep ルールも不要 | フィールド番号を自分で管理する（§4.2 の表。必要なのは約 8 メッセージ） |
| Wire（Square） | 型安全で、.proto から生成できる | Gradle プラグインと .proto（import を含め 15 ファイル）の同梱が必要。runtime + 生成コードで、R8 後に約 100〜200KB 増える（推定・未計測） |
| protobuf-javalite | Google 公式 | プラグインと生成コードが大きい。R8 後に数百 KB（推定・未計測）。Kotlin から扱いにくい |

- protobuf の wire format（varint・length-delimited・skip）は安定している。使うのは文字列・varint・入れ子だけ。
- 実データで動くこと（生放送・タイムシフト・backward）は、Probe で確認した。
- テストを書くときは、`LiveProbeTest` で取った実際のバイト列をフィクスチャにすると堅い。そのときはユーザー ID などのフィールドを含まないよう加工する。

### 4.5 コメントと映像の同期（推奨）

前提: 既存の `CommentOverlay` / `CommentLayout` は「コメントの `vposMs`」と「プレイヤーの時刻」で位置を計算している。

- **タイムシフト**: 先頭の PDT が `vposBaseTime` なので、`player.currentPosition` がそのまま `vposMs`（= `vpos*10`）の時計になる。動画と同じ計算でよい。
  - 念のため `offsetMs = 先頭の PDT − vposBaseTime*1000` を求めて、0 でなければ足す。
- **生放送**:
  1. 映像の時刻: `pictureWallMs = window.windowStartTimeMs + player.currentPosition`（Media3 が PDT から計算する）。
  2. オーバーレイ用の時計: `liveVposNowMs = pictureWallMs − vposBaseTime*1000`。
  3. 届いたコメントの表示時刻: `effectiveVposMs = clamp(vpos*10, liveVposNowMs, liveVposNowMs + 10_000)`
     - 投稿者より自分の映像が遅れていれば、その映像になるまで待つ（最大 10 秒）。
     - 自分の方が新しい映像なら、すぐ出す。
     - vpos がおかしいコメントは、上限 10 秒で抑える。
  4. `CommentOverlay` には `player` の代わりに「時計関数」を渡す（`() -> Long`。タイムシフトは `currentPosition`、生放送は `liveVposNowMs`）。
  - 公式 PC 版は、生放送では届いたらすぐ表示している（遅延の補正はしていない）。上の方法なら、自分が遅れているときに先出しになるのを防げる。
  - 実測では投稿者の遅延が数秒あり、手元の映像遅延（目標 4〜8 秒）とほぼ同じなので、ほとんどのコメントはすぐ表示になる。
- `Timeline.Window.windowStartTimeMs` が `C.TIME_UNSET` のとき（PDT が取れないとき）は、届いたらすぐ表示にする。

---

## 5. 番組一覧（TV のリスト）

共通: ゲストで動くものはすべて普通のブラウザ UA だけで取れる（X-Frontend-Id は要らない）。サムネイルは `listingThumbnail`（352x198）。

### (a) フォロー中のユーザー・チャンネルの放送中番組 — 未確認（ログイン必須）

1. `GET https://live.nicovideo.jp/front/api/pages/follow/v1/programs?…`
   - 確認済み: ゲストは 401 `{"meta":{"statusCode":401,"errorCode":"UNAUTHORIZED"}}`。適当なパスは 404 になるので、このエンドポイントは存在する。
   - パラメーターと応答の形は未確認。PC の `/follow` ページ（`?status=closed` で放送終了分）が使っていると見られる。recent API と同じ `{meta:{totalCount}, data:[…]}` 形式と推定。
2. `GET https://papi.live.nicovideo.jp/api/relive/notifybox.content.php?page=1&rows=100`
   - 公式 JS のフォロー通知パネルと NiconicoToolkit が使っている。
   - 確認済み: ゲストは HTTP 401（本文は `{"meta":{"status":404,"errorCode":"NOT_FOUND"}}`）。
   - 未確認の応答（出典: NiconicoToolkit `LiveNotifyClient.cs`）: `data.notifybox_content[{id, title, thumbnail_url, thumbnail_link_url, community_name, elapsed_time, provider_type}]`、`data.total_page`。
   - 件数だけなら `…/notifybox.unread.php` → `data.{count, is_unread}`。
   - **TV で実際に叩いて、どちらを使うか決める**。
   - 追記 (2026-12-06): 公式の共通ヘッダー JS（`relive/ranking/scripts/nico.*.js`）は、フォロー通知パネルを開くたびに `fetchNotifyContent({rows:100}, {withCredential:true})`（= 2. の `notifybox.content.php`）を呼び、`thumbnail_url` / `provider_type` / `supporter_only` / `community_name` / `title` / `thumbnail_link_url` / `elapsed_time`（`Math.abs` で表示）を使っている。**アプリは 2. を先に呼び、応答が読めなかったときだけ 1. を呼ぶ**（`LiveProgramRepository.followed`）。どちらもログイン時の応答は未確認。

### (b) 人気・ランキング（放送中）— 確認済み (2026-12-06)

- `GET https://live.nicovideo.jp/ranking` の HTML の `embedded-data` → `ranking.{statusCategory:"onair", officialAndChannelPrograms[19〜20], userPrograms[50]}`。各要素は `{type:"seed", value:{…}}`。
- `?type=comingsoon` で放送予定（未確認。トップページのリンクより）。
- **JSON API は見つからなかった**。公式 JS の ranking バンドルに API 呼び出しがない。
- 検索 API で `keyword` を空にすると 0 件。公式の「コンテンツ検索 API v2（`api.search.nicovideo.jp/api/v2/live/contents/search`）」は CloudFront 403 で使えなかった。

```jsonc
{ "type":"seed", "value":{
  "nicoliveProgramId":"lv351955910", "title":"…", "providerType":"community",
  "listingThumbnail":"https://asset2.dlive.nicovideo.jp/…/thumbnail-352x198/screenshot.jpg",
  "watchPageUrl":"https://live.nicovideo.jp/watch/lv351955910?ref=…",
  "status":"ON_AIR", "beginTime":1796518800, "endTime":1796531400,
  "payment":false, "isFollowerOnly":false, "isSensitive":false,
  "timeshift":{"isPlayable":false,"isReservable":true},
  "supplier":{"name":"…","programProviderId":"5205…","icons":{…}},
  "socialGroup":{"id":"ch…","name":"…","thumbnailUrl":"…"},       // チャンネル・公式のとき
  "statistics":{"watchCount":2759,"commentCount":5123,"timeshiftReservationCount":52} } }
```

### (c) カテゴリ別（放送中のユーザー生放送）— 確認済み (2026-12-06)

`GET https://live.nicovideo.jp/front/api/pages/recent/v1/programs?tab={tab}&offset={n}&sortOrder={sort}`

- `tab`: `common`(一般) | `try`(やってみた) | `live`(ゲーム) | `req`(動画紹介) | `face`(顔出し) | `totu`(凸待ち) | `vtuber`
  - 存在しない値（例 `game`）でもエラーにならない（`common` 相当になると見られる）。
- `sortOrder`: `recentDesc` | `recentAsc` | `viewCountDesc` | `viewCountAsc` | `commentCountDesc` | `commentCountAsc` | `userLevelDesc` | `userLevelAsc`
- ページング: 1 回 70 件（`limit` は付けても無視される）。**`offset` は項目数ではなく 0 始まりのページ番号**（確認済み 2026-12-06: `offset=1` が 2 ブロック目、`offset=3` で 48 件、`offset=4` と `offset=70` は 0 件）。`(offset+1)*70 < totalCount` なら次がある。放送中の一覧は順序が動くので、重複は ID で除く。

```jsonc
{ "meta":{"statusCode":200,"errorCode":"OK","totalCount":236},
  "data":[ { "id":"lv351951325", "title":"…", "listingThumbnail":"https://asset2.dlive.nicovideo.jp/…/thumbnail-352x198/screenshot.jpg",
             "watchPageUrl":"…", "providerType":"community", "liveCycle":"ON_AIR",
             "beginAt":1796456611000, "endAt":1796525011000,            // ミリ秒（検索 API は秒なので注意）
             "isFollowerOnly":false, "isPayProgram":false,
             "programProvider":{"id":"1437…","name":"…","icon":"https://img.nicoprofile.nimg.jp/usericon/…"},
             "statistics":{"watchCount":12484,"commentCount":11846},
             "timeshift":{"isPlayable":false,"isReservable":false} } ] }
```

### (d) キーワード検索 — 確認済み (2026-12-06)

`GET https://live.nicovideo.jp/front/api/pages/search/v1/programs?keyword=…&status=onair&sortOrder=recentDesc&page=1`

- `status`: `onair` | `reserved` | `past`
- `sortOrder`: `recentDesc` | `recentAsc` | `timeshiftCountDesc` | `timeshiftCountAsc` | `viewCountDesc` | `viewCountAsc` | `commentCountDesc` | `commentCountAsc` | `userLevelDesc` | `userLevelAsc`
- `providerTypes`: `official` | `channel` | `community`（複数指定するときはパラメーターを繰り返す）
- `isTagSearch=true`: タグ検索（完全一致）
- `timeshiftIsAvailable=true`: 視聴できるタイムシフトだけ（`past` で 36233 件 → 12704 件、全件が `isPlayable:true` になった）
- `disableGrouping`、`userId`、`channelId` もある（未確認）
- ページング: 1 ページ 40 件。`page*40 < totalCount` なら次がある。大きすぎる page は 400 `{"meta":{"errorCode":"PAGE_LIMIT_EXCEEDED"},"data":{"meta":{"errorType":"pageLimit"}}}`。
- `keyword` は必須（空にすると 0 件）。

```jsonc
{ "meta":{"statusCode":200,"errorCode":"OK"},
  "data":{ "totalCount":…, "programs":[ {
      "nicoliveProgramId":"lv351957393", "title":"…", "description":"…",
      "listingThumbnail":"https://listing-thumbnail.live.nicovideo.jp?image=…&w=352&h=198&v=…",
      "flippedListingThumbnail":"https://asset2.dlive.nicovideo.jp/…/thumbnail-352x198/screenshot.jpg",
      "watchPageUrl":"…", "providerType":"community", "status":"ON_AIR",   // RELEASED | ON_AIR | ENDED
      "beginTime":1796524615, "endTime":1796526415, "openTime":null, "scheduledEndTime":1796526415,  // 秒
      "payment":false, "isFollowerOnly":false, "otherProgramCount":0,
      "timeshift":{"isPlayable":false,"isReservable":false},
      "supplier":{"name":"…","programProviderId":"7596…","icons":{"uri150x150":"…"}},
      "statistics":{"watchCount":0,"commentCount":0,"timeshiftReservationCount":null} } ] } }
```

### (e) タイムシフト用の一覧

- **視聴できるタイムシフト（ゲストでも可）**: 上の検索 API に `status=past&timeshiftIsAvailable=true` を付ける（確認済み）。
  - ただし `timeshift.isPlayable:true` でも、予約が要る番組はゲストでは見られない（§6）。
  - 公式・チャンネルに絞る（`providerTypes=official&providerTypes=channel`）と、予約不要のものが多い。
- **自分のタイムシフト予約一覧**（ログイン必須）
  - 確認済み: `GET https://live.nicovideo.jp/embed/timeshift-reservations` は、ゲストだと HTTP 401。ただし HTML の `embedded-data` は返り、`reservations.reservations: []`、`view.resultInformation.informationCode:"userAuthenticationFailed"` になる。
  - 未確認の要素（出典: NiconicoToolkit `TimeshiftReservationsResponse.cs`）: `{id, isActive, features.enabled[MEMBER_ONLY|PAY_PROGRAM…], payProgram, program{title, schedule{status, openTime, beginTime, endTime}, provider}, programProvider{name, icons}, statistics, thumbnail{huge{s1280x720…}}, timeshiftSetting{watchLimit, requirement(NONE|PAYMENT|RESERVATION), status(OPENED|CLOSED|ENDED), endTime, reservationDeadline}, timeshiftTicket{reserveTime, expireTime}}`
- **予約したがまだ見ていないもの**（ログイン必須）
  - 確認済み: `GET https://api.live2.nicovideo.jp/api/v1/user/unwatch-timeshift-reservations` は、ゲストだと 401 `{"meta":{"status":401,"errorCode":"UNAUTHORIZED"}}`。
  - 公式 JS はこれを使って「期限が近いタイムシフト」の通知を出している。応答の形は未確認。
- **フォロー中の放送終了番組**（ログイン必須）: (a) の follow API の放送終了版（PC の `/follow?status=closed`）。未確認。

---

## 6. タイムシフト

### 6.1 視聴の流れ — 確認済み (2026-12-06、ゲスト)

ENDED の番組でも、視聴ページの `site.relive.webSocketUrl` が空でなければ、**生放送とまったく同じ手順**で見られる。

1. URL が `…/watch/{id}/timeshift?audience_token=…` になる。
2. `startWatching` の内容は同じ。
3. 届くメッセージは生放送と同じ: `serverTime`、`seat`、`stream`（VOD の URL + `beginTime`/`endTime`）、`schedule`、`messageServer`、`statistics`、`ping`。

ゲストで視聴できた例（どちらも `programTimeshiftWatch.condition.needReservation:false`）:

- 公式 lv43004420（2011 年の特番）: `publication.status:"Open"`、`expireTime:null`
- 有料チャンネルの番組（`programWatch.condition.payment:"Ticket"`）: `canWatch:true`、`publication.status:"Open"`
  - ゲストでもストリームを受け取れた（`trial-` パスのお試し版の可能性があるが、未確認）。

### 6.2 見られるかの判定（embedded-data）— 確認済み (2026-12-06)

| 状態 | 値 | ゲストで webSocketUrl | 表示する日本語の例 |
|---|---|---|---|
| タイムシフトなし／終了 | `program.status:"ENDED"`、`programTimeshift:null` | 空 | この番組はタイムシフトがありません（または公開が終了しました） |
| 予約が必要 | `programTimeshiftWatch.condition.needReservation:true`、`userProgramTimeshiftWatch.status:"NoPermission"`、`userProgramReservation.isReserved:false` | 空 | タイムシフト予約が必要です（ログインして予約してください） |
| 予約不要で公開中 | `needReservation:false`、`publication.status:"Open"`、`userProgramWatch.canWatch:true` | **あり** | — |
| 公開前（放送前・放送中） | `publication.status:"Before"` | — | タイムシフトは放送終了後に公開されます |
| 公開期限 | `publication.expireTime`（epoch 秒、null は無期限） | — | 〇月〇日まで視聴できます |
| 予約の締め切り | `programTimeshift.reservation.expireTime` | — | — |
| ログインが必要 | `programWatch.condition.needLogin:true`（2014 年の公式番組で見た） | 空 | ログインが必要です |

- 視聴期限が切れたときは `disconnect` `TIMESHIFT_PERMISSION_EXPIRED`（未確認。公式 JS）。
- `publication.status` の値で確認できたのは `Before` と `Open` だけ。公開終了の値は見つけられなかった（未確認）。

### 6.3 予約と視聴権 — 未確認（ログイン必須。出典: NDGRClient、公式 JS、NiconicoToolkit）

| 操作 | メソッドと URL | ヘッダー | ゲストの応答（確認済み） |
|---|---|---|---|
| 予約する | `POST https://live2.nicovideo.jp/api/v2/programs/{lvId}/timeshift/reservation` | `X-Frontend-Id: 9`、Cookie `user_session` | 401 `{"meta":{"status":401,"errorCode":"NOT_LOGGED_IN"}}` |
| 視聴を開始する（チケットを使う） | `PATCH` 同じ URL | 同上 | 403 `{"meta":{"status":403,"errorCode":"FORBIDDEN"}}` |
| 予約を取り消す | `DELETE` 同じ URL | 同上 | （未実行） |

- NDGRClient の手順: POST（予約済みなら `meta.errorCode:"DUPLICATED"` なので無視）→ PATCH → 視聴ページを取り直すと `webSocketUrl` が入る。
- NDGRClient のコメント: 放送終了後に予約できるのはプレミアム会員だけ。視聴期限（`watchLimit`）が「1 回だけ」の番組は、PATCH した時点から期限が始まる（未確認）。
- **アプリでは、ユーザーが明示的に「視聴する」を選んだときだけ PATCH する**（PATCH で視聴権を消費する可能性がある）。

### 6.4 シーク・位置・長さ（Media3）— 確認済み (2026-12-06、構成から判断)

- VOD プレイリストなので、Media3 では普通の VOD（`isCurrentMediaItemSeekable == true`、`duration` は確定値）として扱われる。動画と同じ `seekTo` と ±10 秒シークがそのまま使える。
- `duration` は `stream.endTime − beginTime` とほぼ同じ（77 分番組: EXTINF 合計 4652 秒）。
- 再生位置 0 = `vposBaseTime`（= 先頭の PDT）。コメントの vposMs と同じ時計になる。
- 長い番組（数時間〜1 日）はプレイリストが大きい（26 時間で 33,000 行）。Media3 は読み込み時に全体を解析する。開始が遅い・メモリ不足のときは実機で計測する。

### 6.5 対応の手間（目安）

生放送の実装ができていれば、追加で 1〜2 日程度。

- 視聴ページの判定（§6.2）
- VOD としてシーク可能な UI にする（既存の `PlayerControls` を流用）
- NDGR の `?at=` で先読みし、シークしたら取り直す
- （ログイン時）予約・視聴開始の API

---

## 7. 制限ごとの応答（日本語メッセージ用）

| 制限 | どこで分かるか | 確認 | 表示例 |
|---|---|---|---|
| 有料・チケット | `programWatch.condition.payment:"Ticket"`、`userProgramWatch.payment.hasTicket`、`canWatch:false`、`webSocketUrl:""`。検索 API は `payment:true`、recent API は `isPayProgram:true`、cas API は `isPayProgram` | 確認済み（放送前の有料番組で `canWatch:false`、`webSocketUrl:""`）。放送中の有料番組の視聴不可はまだ見ていない | 有料番組のため視聴できません（チケットが必要です） |
| チャンネル会員限定 | `socialGroup.isPayChannel`、`isJoined`、cas API の `isMemberOnly`、予約一覧の `features.enabled` の `MEMBER_ONLY` | 未確認（出典: NiconicoToolkit、cas API の項目名） | チャンネル会員限定の番組です |
| フォロワー限定 | `program.isFollowerOnly` / 一覧の `isFollowerOnly` | 未確認（該当番組が見つからなかった） | フォロワー限定の番組です |
| 年齢制限 | 視聴ページが `age_auth` を含む URL にリダイレクトされる。`user.allowSensitiveContents`。ランキングの `isSensitive` | 未確認（出典: yt-dlp。ゲストではログインを求められ、ログイン時は `https://www.nicovideo.jp/my` の設定 `allowSensitiveContents` が要る） | 年齢制限のある番組です（ニコニコの設定でセンシティブな内容の表示を有効にしてください） |
| ゲスト不可・人数制限 | `programWatch.condition.needLogin:true`。WebSocket の `disconnect` `CROWDED`/`TEMPORARILY_CROWDED`/`NO_PERMISSION`、`error` `NO_STREAM_AVAILABLE` | needLogin は確認済み。切断は未確認 | ログインが必要です／混雑のため視聴できません |
| プレミアム限定の画質 | `player.streamAllocationType:"premiumHigh"`、`stream.availableQualities` に high 系がない | **確認済み** | 高画質はプレミアム会員のみ |
| 地域制限 | `userProgramWatch.isCountryRestrictionTarget`、`country`、cas API の `isDomesticOnly` | 項目があることは確認済み、海外からの動作は未確認 | この番組は日本国内でのみ視聴できます |
| 放送前 | `program.status:"RELEASED"`、`webSocketUrl:""` | 確認済み | 放送開始前です（〇時〇分開始） |
| 放送終了 | `status:"ENDED"`、視聴中は `disconnect` `END_PROGRAM` | ENDED は確認済み | 番組は終了しました |

視聴ページのエラー表示: yt-dlp は HTML の `class="message"` 要素の文言をそのまま例外にしている（例: 番組が見つからないとき。HTTP 404 も来る）。未確認。

---

## 8. 実装計画（NicoTV、生放送とタイムシフト共通）

### 8.1 追加するファイル（DESIGN.md の担当分けに従う）

```
data/                                   [A]
  remote/NicoEndpoints.kt   (+)         LIVE_WATCH_URL, liveRankingUrl, liveSearchUrl, liveRecentUrl, liveFollowUrl,
                                        notifyboxUrl, timeshiftReservationUrl, LIVE_ORIGIN, LIVE_FRONTEND_ID = "9"
  remote/LiveApi.kt         (新)        視聴ページ / ランキング HTML の embedded-data 取得、search / recent / follow の JSON
  remote/dto/LiveDtos.kt    (新)        embedded-data（必要な項目だけ）、一覧の DTO、WebSocket メッセージの DTO
  live/LiveWatchSession.kt  (新)        WebSocket（OkHttp）: startWatching / pong / keepSeat / changeStream / 再接続。
                                        StateFlow<LiveSessionState>（stream URI、qualities、messageServer、statistics、error）
  live/NdgrClient.kt        (新)        view / segment の長期接続、生放送ループ、タイムシフトの ?at= 先読み、dedupe(meta.id)
  live/NdgrProto.kt         (新)        手書きの protobuf デコーダー（LiveProbeTest から移植）+ Chat → Comment の変換
  model/LiveModels.kt       (新)        LiveProgram(一覧カード), LiveWatchInfo(判定結果), LiveRestriction(sealed、日本語メッセージ付き)
  repo/LiveRepository.kt    (新)        一覧、視聴ページの判定、（ログイン時）予約・PATCH
  auth/CookieStore.kt       (変更)      stream.cookies（name/value/domain/path/secure/expires）を入れる公開メソッド
                                        （今の add() は private）
ui/                                     [B1]
  live/LiveHomeScreen.kt    (新)        ランキング（公式・チャンネル / ユーザー）、カテゴリ、フォロー中（ログイン時）の行
  live/LiveSearchScreen.kt  (新)        キーワード検索（放送中 / タイムシフト の切り替え）
  live/LiveDetailScreen.kt  (新)        番組の詳細と制限メッセージ、「視聴」ボタン
  nav/…                     (変更)      ドロワーに「生放送」、ルート live/{lvId}、live/play/{lvId}
ui/player/                              [B2]
  LivePlayerScreen.kt       (新)        @Composable fun LivePlayerScreen(programId: String, onBack: () -> Unit)
  LivePlayerSession.kt      (新)        ExoPlayer + LiveWatchSession + NdgrClient を束ねる
  comment/CommentOverlay.kt (変更)      Player の代わりに時計関数を受け取れるようにする。コメントの追記に対応
  comment/CommentLayout.kt  (変更)      増分レイアウト（追記したコメントだけレーンを割り当てる）
```

### 8.2 プレイヤーは分けるか

- **`PlayerSession` は流用せず、`LivePlayerSession` を新しく作る**。理由:
  - 取得の流れが違う（watch API + access-rights ではなく、WebSocket の状態で動く）。
  - コメントが静的なリストではなく、ストリームで届く。
  - 生放送ではシーク・ループ・「再生終了」が無い。
- 共通にするもの
  - ExoPlayer の構築（AudioAttributes など）
  - `HlsMediaSource.Factory(OkHttpDataSource.Factory(共有 OkHttpClient))`（`dlive_bid` が CookieJar 経由で付く）
  - `PlayerControls` の見た目（タイムシフトだけシークバーと ±10 秒を有効にする）
  - `CommentOverlay` / `CommentRenderer` / `CommentSettings`
- 生放送の MediaItem には `LiveConfiguration.setTargetOffsetMs(6000)`（実機で調整）。
- 画質の変更: `changeStream` を送る → 新しい `stream` が来たら、その URI で準備し直す（タイムシフトは位置を保つ）。

### 8.3 ライフサイクル

1. 画面に入る。
2. `LiveRepository.watchInfo(lvId)` で視聴ページを取得して判定する（§6.2 / §7）。webSocketUrl が空ならメッセージを出して終わる。
3. `LiveWatchSession.open(webSocketUrl + "&frontend_id=9")` → `startWatching` を送る（quality = 前回の設定か `abr`、latency `high`、`reconnect:false`）。
4. 受け取ったメッセージごとの処理:
   - `seat`: keepSeat のタイマーを開始する（`keepIntervalSec` ごと）。
   - `ping`: すぐに `pong` を返す。
   - `stream`: Cookie を CookieStore に入れ、プレイヤーを準備する。画質一覧を UI に出す。
   - `messageServer`: `NdgrClient` を開始する（生放送: `at=now` → ループ、タイムシフト: `at = vposBase + 位置`）。
   - `statistics`、`schedule`: 来場者数・コメント数と終了予定を更新する。
   - `disconnect`: §2.4 の日本語メッセージを出す。`END_PROGRAM` なら「番組は終了しました」と出して再生を止める。
   - `reconnect`: 指定の秒数待ち、新しい audienceToken で `reconnect:true` を付けて再接続する。
5. 接続が切れた（onFailure / onClosed）とき
   - 3 秒 → 10 秒 → 30 秒と間隔を空けて、最大 3 回まで、視聴ページを取り直して再接続する（`reconnect:true`）。
   - 再生中の HLS は署名付き URL が 24 時間有効なので、再接続中も続けてよい。
6. 画面を離れる、または `ON_STOP`
   - WebSocket を `close(1000)` する。
   - NDGR の取得をキャンセルする（長期接続の Call を `cancel()`）。
   - プレイヤーを release する。
   - 戻ってきたら最初からやり直す（座席を保持し続けない）。
7. NDGR の失敗
   - 3 秒待って最大 5 回まで再試行し、だめなら `at=now`（生放送）や現在位置（タイムシフト）からやり直す。
   - 90 秒何も届かなければやり直す（NDGRClient と同じ考え方）。

### 8.4 コメント

- **v1 で実現できる**。取得と復号の確認は済んでいる。残る作業は既存オーバーレイの増分化（§4.5）だけ。
- 表示するもの: `chat` のみ。`overflowed_chat`・ギフト・ニコニ広告・運営コメント（marquee）は v1 では出さない。
- 変換: `Chat` → 既存の `Comment(no, vposMs=effectiveVposMs, body=content, commands=[position, size, color/#RRGGBB], …)`。
- 保持量の上限: 生放送は直近 2 分ぶん、タイムシフトは現在位置の ±2 分ぶんだけ残す（TV のメモリ対策）。同時表示数の上限（約 80）は今のまま。
- 生放送の過去ログ（backward）は使わない。最初の数十秒は空でもよい。

### 8.5 v1 で省くもの

- コメント投稿、postkey、ニコニ広告・ギフト・アンケート・Akashic（`akashicMessageServer`）・運営コメント・タグ更新
- 追っかけ再生（`chasePlay`）、低遅延モード（`latency:"low"`）の UI
- タイムシフト予約・予約一覧・フォロー中の一覧（ログイン時の機能。API を実機で確認してから）
  - ただし、ゲストで見られるタイムシフト（予約不要・公開中）の再生は v1 に入れる。
- 年齢制限番組への対応（メッセージを出すだけ）、有料チケットの購入
- `syncUri`、`storyboard`（シークのプレビュー画像）

### 8.6 実機（TV）で確認すること

1. ログイン状態で `/front/api/pages/follow/v1/programs` と `notifybox.content.php` の応答の形とパラメーターを確かめる。
2. ログイン状態の webSocketUrl・`hashedUserId`・プレミアム会員の画質一覧を確かめる。
3. 同じアカウントでの 2 か所視聴（TAKEOVER）を確かめる。
4. Media3 の LL-HLS で targetOffset を何秒にするか、`super_high`（今回は 720p 3Mbps。番組によっては `8Mbps1080p60fps` もある）がその TV で滑らかに再生できるか。
5. 26 時間クラスのタイムシフトの VOD プレイリストの読み込み時間とメモリ。
6. keepSeat を送り続けたまま 30 分以上視聴して、切断・再接続が起きないか。

---

## 9. 実装メモ（§8 の計画との違い。2026-12-06）

実装は `data/live/`（純粋な JVM コード）と `ui/live/player/`。要点は DESIGN.md の「生放送・タイムシフト」。計画と違うところ:

- **ファイル構成**: URL は `NicoEndpoints` に足さず `data/live/LiveEndpoints.kt` に分けた（frontend id が 9 で、動画サイト用の `X-Frontend-Id: 6` をライブ用ホストに付けないため。`AppContainer` のインターセプターが `LiveEndpoints.isLiveHost` で除外する）。DTO は作らず、`embedded-data` と WebSocket の JSON は `JsonObject` から必要な値だけを防御的に読む（`LiveWatchPageParser`, `LiveProtocol`）。プレイヤーは `ui/live/player/LiveWatchScreen.kt` / `LivePlayerSession.kt`。
- **ルート**: `live/{programId}` → `LiveWatchScreen(programId, onBack)`。番組の詳細画面はまだなく、視聴できない理由（§6.2 / §7）はプレイヤー画面の手前に出す。
- **WebSocket**: 判断は I/O なしの `LiveSocketMachine` に寄せた（単体テストあり）。`startWatching` は公式と同じ `commentable: true`。失敗時の再接続は 2 → 5 → 10 秒で最大 3 回（計画は 3 → 10 → 30 秒）。`stream` を受け取ると回数を戻す。90 秒何も届かなければ切断とみなす（ping は約 30 秒ごと）。`disconnect` `PING_TIMEOUT` は再接続、`END_PROGRAM` と `TIMESHIFT_PERMISSION_EXPIRED` は「戻る」だけ、そのほかは「再試行」つきで止める。`changeStream` は、その接続で `stream` を受け取ったあとにだけ送る（それより前は `startWatching` の画質として使う）。`changeStream` の直後の `error`（`INVALID_STREAM_QUALITY` など）は元の画質に戻して続ける。`startWatching` / `changeStream` のあと 20 秒 `stream` が来なければ「映像を取得できませんでした」で止める。失敗後の再接続で視聴ページの `webSocketUrl` が生放送からタイムシフトに変わっていたら（番組が終わった）、「番組が終了しました」で止める。
- **確認済み (2026-12-06, `LiveProductionProbeTest`)**: 同じ画質で `changeStream` を送っても新しい `stream` が届く。これを署名付き URL・鍵が 401/403/404/410 になったときの取り直しに使う（`getStream` は使っていない）。`stream.cookies` の `dlive_bid` を `CookieStore.addSessionCookies` で入れると、鍵が 200 で取れる。同じ名前とドメインの保存済み Cookie（Set-Cookie で来た古い `dlive_bid`）は、そのあいだ送らない。
- **画質**: 最初に `super_high` を要求し（使えない値は近い画質に置き換えられる）、`availableQualities` の最高画質と違えば 1 回だけ `changeStream` してからプレイヤーを準備する。ユーザーが選んだ画質は、その画面のあいだ再接続後も使う。
- **ON_STOP**: 計画どおり座席を返す。プレイヤーは `release` ではなく `stop()` + `clearMediaItems()`（デコーダーとネットワークは解放される。`PlayerView` との紐づけはそのまま）。戻ったら視聴ページから取り直し、タイムシフトは同じ位置から再開。
- **NDGR の再試行**: 3, 6, 12, 24, 48, 60 秒の間隔で再試行し、生放送は 3 回続けて失敗したら `at=now` からやり直す（計画は 3 秒 × 5 回）。90 秒無通信での作り直しは入れていない（view / segment の読み取りタイムアウト 45 秒で代わりになる）。
- **生放送のコメントの表示時刻**: `clamp(vpos, 今の映像 + 1 秒, 今の映像 + 10 秒)`（+1 秒は naka が右端から入るため）。今の映像より 8 秒以上前のコメントは出さない（直前の segment の溜まった分がまとめて流れるのを防ぐ）。`previous` は読まない。
- **保持量**: 計画の「直近 2 分」ではなく件数で制限した。フィードは最新 1000 件、オーバーレイは画面から消えて 2 秒たったコメントを増分レイアウトのたびに捨てる。
- **タイムシフトのコメント**: 再生位置の `?at=`（最初は `previous` も読む）→ `next.at` で 30 秒先まで先読み、2 秒ごとに位置を確認。シーク（`DISCONTINUITY_REASON_SEEK`、0.4 秒まとめる）で表示を空にして取り直す。取得を止めるのは番組の終了時刻に届いたときだけ。それより前に `next.at` が進まない応答は、5 秒ずつ延ばして最大 30 秒待ち、同じ位置から取り直す。
- **予約と視聴開始**（計画では v1 で省く予定だった）: ログイン中だけ、確認ダイアログで選んだときだけ `POST` / `PATCH` する。`DUPLICATED` は成功扱い。リダイレクトは追わない（期限切れのログインで 302 → ログインページの 200 を成功と取り違えないため）。成功は live2 からの 2xx で、JSON の `meta.status` が 2xx のときだけ。失敗時はサーバーの `errorCode`（あれば `errorMessage`）を出す。成功したら視聴ページを読み直して判定し直す。**「予約済みで未視聴」の判定（`needReservation && userProgramReservation.isReserved`）と、ログイン時の応答の形は未確認**。
- **LL-HLS は使わない（2026-12-06 に TV で約 40 秒後に `ParserException: Skipping atom with length > 2147483647` で止まった件の対策）**: 生放送のメディアプレイリストはパート（0.5 秒、`BYTERANGE` ではなく別 URI）、`PRELOAD-HINT`（`TYPE=PART`）、`RENDITION-REPORT`、`SERVER-CONTROL:PART-HOLD-BACK=1.0,CAN-BLOCK-RELOAD=YES` を持つ。パートもセグメントも、それぞれ単独で `EXT-X-KEY` の鍵と IV で復号できる（AES-128、パートは末尾に `free` 箱で 6000 バイト + パディング）。原因は**鍵の切り替え（約 50 秒ごと）**: 新しい `EXT-X-KEY` 行は新しいセグメントが始まってから出るので、その直前のプレイリストでは新セグメントの最初のパートを指す `PRELOAD-HINT` が古い鍵と IV の下にある。Media3 はそれを古い鍵で先読みして壊れたデータを読む。完成したセグメントは必ず正しい鍵の下にある。そこで生放送のソースだけ `PlainHlsPlaylistParserFactory`（`ui/live/player/LivePlayback.kt` の `LlHlsFilter`）でパート・ヒント・レンディションレポート・`PART-INF` を除き、`SERVER-CONTROL` から `PART-HOLD-BACK` / `CAN-BLOCK-RELOAD` / `CAN-SKIP-*` を外し、末尾の書きかけセグメントのタグ（PDT・新しい鍵）も落とす。Media3 は 3 秒のセグメントだけを読み、プレイリストを 3 秒ごとに取り直す。目標遅延は 10 秒（`LIVE_TARGET_OFFSET_MS`）。タイムシフトは通常の HLS なので元のパーサーのまま。再生中のソースエラー（401/403/404/410 以外）は、5 分に 3 回まで `changeStream` で取り直してライブの位置から準備し直す。

---

## 10. 番組一覧の実装メモ（ニコ生ホーム。2026-12-06）

`data/live/LiveProgramRepository.kt`、`LiveProgramListParser.kt`、`LiveProgramModels.kt`、`ui/live/list/`。画面とタブは DESIGN.md の「ニコ生ホーム」。

| タブ | エンドポイント | 確認 |
|---|---|---|
| 人気 | `/ranking` の HTML（`embedded-data` の `ranking.officialAndChannelPrograms` → `userPrograms`、70 件前後、ページなし） | 確認済み（ゲスト） |
| カテゴリ | `/front/api/pages/recent/v1/programs?tab=…&offset={ページ番号}&sortOrder=recentDesc` | 確認済み（ゲスト） |
| 検索 | `/front/api/pages/search/v1/programs?keyword=…&status=onair` または `status=past&timeshiftIsAvailable=true` | 確認済み（ゲスト） |
| フォロー中 | `papi.live.nicovideo.jp/api/relive/notifybox.content.php?page=1&rows=100`、だめなら `/front/api/pages/follow/v1/programs` | ゲストは 401 だけ確認。**ログイン時の応答は未確認** |
| タイムシフト | `/embed/timeshift-reservations` の HTML（`embedded-data.reservations.reservations[]`） | ゲストは 401 と空配列だけ確認。**ログイン時の要素は未確認** |

- 一覧の取得は 1 回に 1 リクエスト。選んだタブだけ読み、ほかのタブは先読みしない。タイマーによる自動更新はなく、タブを選び直したとき（または画面に戻ったとき）に 5 分以上たっていれば読み直す。
- ログに残すのは HTTP ステータスと最上位のキー名だけ（タグ `NicoLive`。Cookie・トークン・検索語は出さない）。ログイン時の実際の形は、TV で `adb logcat -s NicoLive` を見れば分かる。
- ログイン専用の 2 つは、読めない形が返ったら「一覧を読み込めませんでした」＋再試行。要素の読み取りは、ID（`lv…`）・タイトル・サムネイル・提供者・時刻を複数のキー名から探す（時刻は秒・ミリ秒・ISO 文字列のどれでも読む）。
- タイムシフト予約の各要素の状態は `timeshiftSetting.status`（OPENED=視聴可 / CLOSED=公開前 / ENDED=期限切れ）と `timeshiftTicket.expireTime` から「視聴可 ・ 12月10日(木) 23:59 まで」のように出す。「未視聴」は別 API（`unwatch-timeshift-reservations`）にしかないと見ていて、まだ使っていない。
- 検索履歴は動画検索とは別にも持たず、記録しない。
