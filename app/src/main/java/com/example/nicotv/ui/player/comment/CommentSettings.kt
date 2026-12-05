package com.example.nicotv.ui.player.comment

import android.content.Context
import androidx.compose.runtime.Immutable

@Immutable
data class CommentSettings(
    val enabled: Boolean = true,
    /** Global comment opacity, one of [OPACITIES]. */
    val opacity: Float = 1f,
    /** Font scale, one of [SCALES]. */
    val scale: Float = 1f,
) {
    companion object {
        val OPACITIES = floatArrayOf(1f, 0.75f, 0.5f)
        val SCALES = floatArrayOf(0.8f, 1f, 1.2f)
        fun scaleLabel(s: Float) = when {
            s < 0.9f -> "小"
            s > 1.1f -> "大"
            else -> "標準"
        }
        fun opacityLabel(o: Float) = "${(o * 100).toInt()}%"
    }
}

/** SharedPreferences file owned by ui/player. */
class CommentSettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("nicotv_player", Context.MODE_PRIVATE)

    fun load(): CommentSettings = CommentSettings(
        enabled = prefs.getBoolean(KEY_ENABLED, true),
        opacity = prefs.getFloat(KEY_OPACITY, 1f).takeIf { it in 0.1f..1f } ?: 1f,
        scale = prefs.getFloat(KEY_SCALE, 1f).takeIf { it in 0.5f..2f } ?: 1f,
    )

    fun save(s: CommentSettings) {
        prefs.edit()
            .putBoolean(KEY_ENABLED, s.enabled)
            .putFloat(KEY_OPACITY, s.opacity)
            .putFloat(KEY_SCALE, s.scale)
            .apply()
    }

    private companion object {
        const val KEY_ENABLED = "comments_enabled"
        const val KEY_OPACITY = "comments_opacity"
        const val KEY_SCALE = "comments_scale"
    }
}
