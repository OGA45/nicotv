# NicoTV

Android TV 向けのニコニコ動画クライアント（個人利用・サイドロード専用）。

- ランキング / 検索 / 動画詳細 / 再生（HLS・AES-128）/ コメントオーバーレイ
- ログイン（TV 上の WebView、または LAN 経由で `user_session` を送信）
- 視聴履歴 / マイリスト / あとで見る

非公式 API を利用しているため、予告なく動作しなくなる可能性があります。ダウンロード（保存）機能はありません。

## ビルドとインストール

```sh
source ~/Android/env.sh          # JDK 17 + Android SDK
./scripts/install-release.sh     # リリースビルド → adb install -r → speed-profile コンパイル
```

設計とAPIのメモは [docs/DESIGN.md](docs/DESIGN.md) にあります。
