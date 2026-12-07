package com.example.nicotv.ui.player

import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer

/**
 * The TV's hardware video decoder (OMX.MTK.VIDEO.DECODER.AVC) sometimes hangs for the whole system:
 * every app then fails with "Decoder init failed … error 0xfffffff4" until the TV is restarted.
 * Shared by the video and live players so both show the same advice instead of a raw error code.
 */
const val DECODER_STUCK_MESSAGE =
    "テレビの映像機能が応答していません。\nテレビを再起動してください（電源プラグを抜いて数秒待ってから差し直すと確実です）。"

/** Appended to [DECODER_STUCK_MESSAGE] when a system-log snapshot was saved automatically (docs/DESIGN.md, `diag/`). */
const val DIAG_SAVED_SUFFIX = "\n（診断ログを保存しました）"

@androidx.annotation.OptIn(UnstableApi::class)
fun isDecoderInitFailure(error: PlaybackException): Boolean =
    error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
        generateSequence<Throwable>(error) { it.cause }.any { it is MediaCodecRenderer.DecoderInitializationException }
