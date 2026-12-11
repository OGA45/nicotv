package com.example.nicotv.data.model

/**
 * The single error type for the data layer. NicoApi, repositories and AuthRepository ONLY throw subclasses of this
 * (never raw IOException / SerializationException), except CancellationException which is always propagated.
 * [message] is always a short Japanese string that is safe to show in the UI.
 */
sealed class NicoException(message: String, cause: Throwable? = null) : Exception(message, cause) {

    /** No connectivity, timeout, TLS failure, ... */
    class Network(cause: Throwable) : NicoException("ネットワークに接続できません", cause)

    /** HTTP 401 / not logged in (or the session expired). */
    class Unauthorized : NicoException("ログインが必要です")

    /** The response could not be parsed (schema drift). */
    class Parse(cause: Throwable) : NicoException("データの形式が想定と異なります（APIが変更された可能性があります）", cause)

    /** Adding one more account would exceed the per-TV limit ([max]). */
    class AccountLimit(val max: Int) :
        NicoException("このテレビに登録できるアカウントは $max 件までです。不要なアカウントをログアウトしてから追加してください")

    /** The video cannot be played. [reasonCode] is niconico's code (PREMIUM_ONLY, PPV_VIDEO, ...). */
    class VideoUnavailable(val reasonCode: String) : NicoException(describeWatchReason(reasonCode))

    /** Any other non-2xx answer. */
    class Http(val status: Int, val errorCode: String?, val reasonCode: String? = null) :
        NicoException(
            when (status) {
                404 -> "見つかりません"
                403 -> "アクセスが拒否されました"
                429 -> "リクエストが多すぎます。しばらく待ってからやり直してください"
                in 500..599 -> "ニコニコ動画のサーバーでエラーが発生しました ($status)"
                else -> "通信エラー ($status${errorCode?.let { " $it" } ?: ""})"
            },
        )

    companion object {
        /** Maps niconico watch `reasonCode` values (data.reasonCode / okReason) to a readable Japanese message. */
        fun describeWatchReason(code: String): String = when (code) {
            "PREMIUM_ONLY" -> "この動画はプレミアム会員限定です"
            "PPV_VIDEO" -> "この動画は有料動画のため再生できません"
            "CHANNEL_MEMBER_ONLY" -> "この動画はチャンネル会員限定です"
            "HARMFUL_VIDEO" -> "この動画は年齢制限・センシティブ設定のため再生できません"
            "HIDDEN_VIDEO", "PRIVATE_VIDEO", "NOT_ALLOWED" -> "この動画は非公開です"
            "DOMESTIC_VIDEO", "NOT_ALLOWED_COUNTRY" -> "この動画は国内限定のため再生できません"
            "ADMINISTRATOR_DELETE_VIDEO" -> "この動画は運営により削除されました"
            "RIGHTHOLDER_DELETE_VIDEO" -> "この動画は権利者により削除されました"
            "USER_DELETE_VIDEO", "DELETED_VIDEO" -> "この動画は投稿者により削除されました"
            "VIDEO_NOT_FOUND", "NOT_FOUND" -> "動画が見つかりません"
            "LOGIN_REQUIRED", "REQUIRE_LOGIN", "UNAUTHORIZED" -> "ログインが必要です"
            "IN_ENCODING", "ENCODING" -> "この動画は変換中のため再生できません"
            "NO_STREAM", "NO_PLAYABLE_STREAM" -> "再生可能な映像がありません"
            else -> "この動画は再生できません（$code）"
        }
    }
}
