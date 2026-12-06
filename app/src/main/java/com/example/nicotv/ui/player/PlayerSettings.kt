package com.example.nicotv.ui.player

import android.content.Context
import androidx.media3.common.Player

/** Player-wide (not comment) settings, in the same SharedPreferences file as CommentSettingsStore. */
class PlayerSettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("nicotv_player", Context.MODE_PRIVATE)

    /** Loop playback (ループ再生). Survives across videos and app restarts. */
    var loop: Boolean
        get() = prefs.getBoolean(KEY_LOOP, false)
        set(value) { prefs.edit().putBoolean(KEY_LOOP, value).apply() }

    private companion object {
        const val KEY_LOOP = "loop_enabled"
    }
}

/** ExoPlayer repeat mode for the loop setting. */
internal fun repeatModeFor(loop: Boolean): Int = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF

/** Right-hand status text of the controls overlay, e.g. `1080p  ·  コメント ON  ·  ループ`. */
internal fun playerStatusLine(qualityLabel: String?, commentsOn: Boolean, loop: Boolean): String =
    listOfNotNull(
        qualityLabel,
        if (commentsOn) "コメント ON" else "コメント OFF",
        if (loop) "ループ" else null,
    ).joinToString("  ·  ")
