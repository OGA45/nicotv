package com.example.nicotv.diag

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.analytics.AnalyticsListener

/**
 * Journals the decoder lifecycle of one ExoPlayer: which hardware decoder was allocated (and how long that took) and
 * when it was released, plus the video input format and a coarse dropped-frames summary. Attach it to the player and
 * never remove it (the release callbacks of `player.release()` must still arrive). [player] is "video" or "live".
 *
 * Events: DECODER_INIT, DECODER_RELEASE, VIDEO_FORMAT, CODEC_ERROR, DROPPED_FRAMES (at most once a minute, plus on
 * decoder release and [flushDropped]). No per-frame or per-segment events.
 */
@OptIn(UnstableApi::class)
class PlayerDiagListener(private val player: String) : AnalyticsListener {
    private var openVideo = 0
    private var openAudio = 0
    private var droppedFrames = 0L
    private var droppedWindows = 0
    private var droppedSinceMs = 0L
    private var lastDroppedEmitNs = System.nanoTime()
    private var lastFormat: String? = null

    /** "v1a1": decoders this listener has seen initialized but not yet released. */
    fun openDecoders(): String = "v${openVideo}a$openAudio"

    override fun onVideoDecoderInitialized(
        eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long,
    ) {
        openVideo++
        Diag.log("DECODER_INIT", "kind" to "video", "name" to decoderName, "init_ms" to initializationDurationMs, "open" to openDecoders(), "player" to player)
    }

    override fun onVideoDecoderReleased(eventTime: AnalyticsListener.EventTime, decoderName: String) {
        if (openVideo > 0) openVideo--
        flushDropped()
        Diag.log("DECODER_RELEASE", "kind" to "video", "name" to decoderName, "open" to openDecoders(), "player" to player)
    }

    override fun onAudioDecoderInitialized(
        eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long,
    ) {
        openAudio++
        Diag.log("DECODER_INIT", "kind" to "audio", "name" to decoderName, "init_ms" to initializationDurationMs, "open" to openDecoders(), "player" to player)
    }

    override fun onAudioDecoderReleased(eventTime: AnalyticsListener.EventTime, decoderName: String) {
        if (openAudio > 0) openAudio--
        Diag.log("DECODER_RELEASE", "kind" to "audio", "name" to decoderName, "open" to openDecoders(), "player" to player)
    }

    override fun onVideoInputFormatChanged(
        eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?,
    ) {
        val size = if (format.width > 0) "${format.width}x${format.height}" else null
        val key = "${format.sampleMimeType}|${format.codecs}|$size"
        if (key == lastFormat) return
        lastFormat = key
        Diag.log("VIDEO_FORMAT", "mime" to format.sampleMimeType, "codecs" to format.codecs, "size" to size, "player" to player)
    }

    override fun onVideoCodecError(eventTime: AnalyticsListener.EventTime, videoCodecError: Exception) {
        Diag.log("CODEC_ERROR", "kind" to "video", "exc" to videoCodecError.javaClass.simpleName, "msg" to videoCodecError.message, "player" to player)
    }

    override fun onAudioCodecError(eventTime: AnalyticsListener.EventTime, audioCodecError: Exception) {
        Diag.log("CODEC_ERROR", "kind" to "audio", "exc" to audioCodecError.javaClass.simpleName, "msg" to audioCodecError.message, "player" to player)
    }

    override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
        this.droppedFrames += droppedFrames
        droppedWindows++
        droppedSinceMs += elapsedMs
        if (System.nanoTime() - lastDroppedEmitNs >= DROPPED_EMIT_NS) flushDropped()
    }

    /** Emits the accumulated dropped-frame count (if any). */
    fun flushDropped() {
        if (droppedFrames > 0) {
            Diag.log("DROPPED_FRAMES", "frames" to droppedFrames, "windows" to droppedWindows, "over_ms" to droppedSinceMs, "player" to player)
        }
        droppedFrames = 0
        droppedWindows = 0
        droppedSinceMs = 0
        lastDroppedEmitNs = System.nanoTime()
    }

    private companion object {
        const val DROPPED_EMIT_NS = 60_000_000_000L
    }
}
