package com.example.nicotv.ui.player.comment

import com.example.nicotv.data.model.Comment
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Pre-computed, immutable placement of every displayable comment for one overlay size + settings.
 *
 * Everything the draw loop needs lives in flat arrays indexed by `i` (sorted by [start] ascending), so the renderer
 * only does a binary search + a linear scan per frame and never allocates. Horizontal position is a pure function of
 * the player time `t`: naka `x = W - (t - start) * (W + w) / (end - start)`, ue/shita are centered. Vertical
 * position ([y]) is fixed at layout time (collision-free lane allocation), so pause / seek "just work".
 */
class CommentLayout(
    val width: Int,
    val height: Int,
    val count: Int,
    /** First ms the comment is on screen (naka: vpos - 1s, ue/shita: vpos). Sorted ascending. */
    val start: LongArray,
    /** Exclusive end ms. */
    val end: LongArray,
    val pos: ByteArray,
    /** Top of the box in px. */
    val y: FloatArray,
    /** Box width / height in px (incl. outline). */
    val w: FloatArray,
    val h: FloatArray,
    val fontPx: FloatArray,
    val lineHeight: FloatArray,
    /** Offset from box top to the first line's baseline. */
    val baseline0: FloatArray,
    val strokePx: FloatArray,
    /** ARGB fill color (alpha = per-comment alpha such as `_live`; the global opacity is applied by the renderer). */
    val color: IntArray,
    val outline: IntArray,
    val lines: Array<Array<String>>,
    /** Longest (end - start), for the binary-search window. */
    val maxDurationMs: Long,
    /** Diagnostics: how many comments were dropped because no lane was free / cap reached. */
    val dropped: Int,
) {
    /** Index of the first comment whose start >= [t]. */
    fun lowerBound(t: Long): Int {
        var lo = 0
        var hi = count
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (start[mid] < t) lo = mid + 1 else hi = mid
        }
        return lo
    }

    /** Pure function of player time. Only valid for start[i] <= t < end[i]. */
    fun xAt(i: Int, t: Long): Float =
        if (pos[i] == POS_NAKA) {
            val dur = (end[i] - start[i]).toFloat()
            width - (t - start[i]) * (width + w[i]) / dur
        } else {
            (width - w[i]) * 0.5f
        }

    companion object {
        const val POS_NAKA: Byte = 0
        const val POS_UE: Byte = 1
        const val POS_SHITA: Byte = 2

        /** Hard cap of simultaneously visible comments (enforced at layout time and again at draw time). */
        const val MAX_ON_SCREEN = 80

        val EMPTY = CommentLayout(
            0, 0, 0, LongArray(0), LongArray(0), ByteArray(0), FloatArray(0), FloatArray(0), FloatArray(0),
            FloatArray(0), FloatArray(0), FloatArray(0), FloatArray(0), IntArray(0), IntArray(0), emptyArray(), 0, 0,
        )
    }
}

/** Parsed mail commands of one comment. */
internal class CommentStyle(
    val pos: Byte,
    /** 0 = big, 1 = medium, 2 = small. */
    val size: Int,
    val color: Int,
    /** Display time from vpos (naka adds 1s of pre-roll), ms. */
    val durationMs: Long,
    val invisible: Boolean,
)

internal object CommentCommands {
    const val SIZE_BIG = 0
    const val SIZE_MEDIUM = 1
    const val SIZE_SMALL = 2

    private const val DEFAULT_DURATION_MS = 3_000L

    /** Niconico named colors (general + premium variants). */
    private val NAMED_COLORS: Map<String, Int> = mapOf(
        "white" to 0xFFFFFFFF.toInt(),
        "red" to 0xFFFF0000.toInt(),
        "pink" to 0xFFFF8080.toInt(),
        "orange" to 0xFFFFC000.toInt(),
        "yellow" to 0xFFFFFF00.toInt(),
        "green" to 0xFF00FF00.toInt(),
        "cyan" to 0xFF00FFFF.toInt(),
        "blue" to 0xFF0000FF.toInt(),
        "purple" to 0xFFC000FF.toInt(),
        "black" to 0xFF000000.toInt(),
        "white2" to 0xFFCCCC99.toInt(), "niconicowhite" to 0xFFCCCC99.toInt(),
        "red2" to 0xFFCC0033.toInt(), "truered" to 0xFFCC0033.toInt(),
        "pink2" to 0xFFFF33CC.toInt(),
        "orange2" to 0xFFFF6600.toInt(), "passionorange" to 0xFFFF6600.toInt(),
        "yellow2" to 0xFF999900.toInt(), "madyellow" to 0xFF999900.toInt(),
        "green2" to 0xFF00CC66.toInt(), "elementalgreen" to 0xFF00CC66.toInt(),
        "cyan2" to 0xFF00CCCC.toInt(),
        "blue2" to 0xFF3399FF.toInt(), "marineblue" to 0xFF3399FF.toInt(),
        "purple2" to 0xFF6633CC.toInt(), "nobleviolet" to 0xFF6633CC.toInt(),
        "black2" to 0xFF666666.toInt(),
    )

    fun parse(commands: List<String>): CommentStyle {
        var pos = CommentLayout.POS_NAKA
        var size = SIZE_MEDIUM
        var color = 0xFFFFFFFF.toInt()
        var alpha = 255
        var duration = DEFAULT_DURATION_MS
        var invisible = false
        var colorSet = false
        for (raw in commands) {
            val c = raw.trim().lowercase()
            when {
                c == "ue" -> pos = CommentLayout.POS_UE
                c == "shita" -> pos = CommentLayout.POS_SHITA
                c == "naka" -> pos = CommentLayout.POS_NAKA
                c == "big" -> size = SIZE_BIG
                c == "small" -> size = SIZE_SMALL
                c == "medium" -> size = SIZE_MEDIUM
                c == "invisible" -> invisible = true
                c == "_live" -> alpha = 128
                c.length == 7 && c[0] == '#' -> if (!colorSet) {
                    c.substring(1).toIntOrNull(16)?.let { color = 0xFF000000.toInt() or it; colorSet = true }
                }
                (c.startsWith("@") || c.startsWith("＠")) && c.length > 1 ->
                    c.substring(1).toFloatOrNull()?.let { s -> duration = (s.coerceIn(0.5f, 30f) * 1000).toLong() }
                else -> if (!colorSet) NAMED_COLORS[c]?.let { color = it; colorSet = true }
            }
        }
        color = (color and 0x00FFFFFF) or (alpha shl 24)
        return CommentStyle(pos, size, color, duration, invisible)
    }
}

/**
 * Builds [CommentLayout]s. Pure (apart from the injected text measurer) so it can run on a background thread.
 *
 * Sizing follows the classic player: in the 384px-tall reference frame the font is 39 / 27 / 18 px
 * (big / medium / small) and a line is 1.29x the font, i.e. ~11 medium lines fill the frame.
 */
object CommentLayoutBuilder {
    private const val REF_HEIGHT = 384f
    private val REF_FONT = floatArrayOf(39f, 27f, 18f)
    private const val LINE_FACTOR = 1.29f
    /** Multi-line comments with at least this many lines are drawn at half size (niconico "resize"). */
    private val RESIZE_LINES = intArrayOf(3, 5, 7)
    private const val NAKA_PREROLL_MS = 1_000L
    private const val MAX_LINES = 40

    /**
     * @param measure width of a single line at font size 100px (scaled linearly for other sizes).
     * @param ascentPer100 / descentPer100 font metrics at 100px (ascent negative, as in Paint.FontMetrics).
     */
    fun build(
        comments: List<Comment>,
        width: Int,
        height: Int,
        scale: Float,
        measure: (String) -> Float,
        ascentPer100: Float,
        descentPer100: Float,
    ): CommentLayout {
        if (width <= 0 || height <= 0 || comments.isEmpty()) return CommentLayout.EMPTY
        val W = width.toFloat()
        val H = height.toFloat()

        class Item(
            val start: Long, val end: Long, val pos: Byte, val color: Int, val lines: Array<String>,
            val fontPx: Float, val lineH: Float, val w: Float, val h: Float, val stroke: Float, val owner: Boolean,
        ) {
            var y = 0f
        }

        val items = ArrayList<Item>(comments.size)
        for (c in comments) {
            if (c.fork == "owner" && c.body.startsWith("/")) continue // legacy owner scripts
            val st = CommentCommands.parse(c.commands)
            if (st.invisible) continue
            val text = c.body.replace("\r\n", "\n").replace('\r', '\n').replace('\t', ' ').trim('\n')
            if (text.isBlank()) continue
            var lines = text.split('\n')
            if (lines.size > MAX_LINES) lines = lines.subList(0, MAX_LINES)
            val lineArr = lines.toTypedArray()

            var font = H * REF_FONT[st.size] / REF_HEIGHT * scale
            if (lineArr.size >= RESIZE_LINES[st.size]) font *= 0.5f
            var maxW100 = 0f
            for (l in lineArr) maxW100 = max(maxW100, measure(l))
            fun widthFor(f: Float) = maxW100 * f / 100f + strokeFor(f)
            fun heightFor(f: Float) = lineArr.size * f * LINE_FACTOR
            // Fixed comments wider than the screen shrink to fit; anything taller than the screen shrinks too.
            if (st.pos != CommentLayout.POS_NAKA && widthFor(font) > W) font *= W / widthFor(font)
            if (heightFor(font) > H) font *= H / heightFor(font)

            val start: Long
            val end: Long
            if (st.pos == CommentLayout.POS_NAKA) {
                start = c.vposMs - NAKA_PREROLL_MS
                end = c.vposMs + st.durationMs
            } else {
                start = c.vposMs
                end = c.vposMs + st.durationMs
            }
            items += Item(
                start, end, st.pos, st.color, lineArr, font, font * LINE_FACTOR,
                widthFor(font), heightFor(font), strokeFor(font), c.fork == "owner",
            )
        }
        // Stable sort by start; owner comments win ties so they get lanes first.
        items.sortWith(compareBy<Item> { it.start }.thenBy { if (it.owner) 0 else 1 })

        val placed = ArrayList<Item>(items.size)
        val activeNaka = ArrayList<Item>()
        val activeUe = ArrayList<Item>()
        val activeShita = ArrayList<Item>()
        var dropped = 0

        for (c in items) {
            activeNaka.removeAll { it.end <= c.start }
            activeUe.removeAll { it.end <= c.start }
            activeShita.removeAll { it.end <= c.start }
            if (activeNaka.size + activeUe.size + activeShita.size >= CommentLayout.MAX_ON_SCREEN) {
                dropped++; continue
            }
            val ok = when (c.pos) {
                CommentLayout.POS_NAKA -> placeTopDown(c.h, H, activeNaka, { it.y }, { it.h }) { p -> nakaCollide(p.start, p.end, p.w, c.start, c.end, c.w, W) }
                    ?.also { c.y = it }
                CommentLayout.POS_UE -> placeTopDown(c.h, H, activeUe, { it.y }, { it.h }) { true }?.also { c.y = it }
                else -> placeBottomUp(c.h, H, activeShita, { it.y }, { it.h })?.also { c.y = it }
            }
            if (ok == null) { dropped++; continue }
            when (c.pos) {
                CommentLayout.POS_NAKA -> activeNaka += c
                CommentLayout.POS_UE -> activeUe += c
                else -> activeShita += c
            }
            placed += c
        }

        val n = placed.size
        val start = LongArray(n)
        val end = LongArray(n)
        val pos = ByteArray(n)
        val y = FloatArray(n)
        val w = FloatArray(n)
        val h = FloatArray(n)
        val font = FloatArray(n)
        val lineH = FloatArray(n)
        val base0 = FloatArray(n)
        val stroke = FloatArray(n)
        val color = IntArray(n)
        val outline = IntArray(n)
        val lines = arrayOfNulls<Array<String>>(n)
        var maxDur = 0L
        val textH100 = descentPer100 - ascentPer100
        for ((i, c) in placed.withIndex()) {
            start[i] = c.start; end[i] = c.end; pos[i] = c.pos; y[i] = c.y; w[i] = c.w; h[i] = c.h
            font[i] = c.fontPx; lineH[i] = c.lineH; stroke[i] = c.stroke; color[i] = c.color
            outline[i] = outlineFor(c.color)
            lines[i] = c.lines
            val k = c.fontPx / 100f
            base0[i] = (c.lineH - textH100 * k) / 2f - ascentPer100 * k
            maxDur = max(maxDur, c.end - c.start)
        }
        @Suppress("UNCHECKED_CAST")
        return CommentLayout(
            width, height, n, start, end, pos, y, w, h, font, lineH, base0, stroke, color, outline,
            lines as Array<Array<String>>, maxDur, dropped,
        )
    }

    /** Thin outline: ~4.5% of the font size, at least 2px. */
    fun strokeFor(fontPx: Float): Float = ceil(max(2f, fontPx * 0.045f))

    /** Dark outline for light text, light outline for very dark text. */
    private fun outlineFor(color: Int): Int {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        val lum = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
        return if (lum < 0.2f) 0xB0FFFFFF.toInt() else 0xC0000000.toInt()
    }

    /**
     * naka collision between an earlier comment `p` and a new comment `c` (p.start <= c.start), both moving at
     * (W + w) / duration. The horizontal gap is linear in time, so checking both ends of the shared window suffices.
     */
    private fun nakaCollide(pStart: Long, pEnd: Long, pW: Float, cStart: Long, cEnd: Long, cW: Float, W: Float): Boolean {
        if (cStart >= pEnd) return false
        val vp = (W + pW) / (pEnd - pStart)
        val vc = (W + cW) / (cEnd - cStart)
        fun gap(t: Long): Float {
            val xp = W - (t - pStart) * vp
            val xc = W - (t - cStart) * vc
            return xc - (xp + pW)
        }
        val t2 = min(pEnd, cEnd)
        return gap(cStart) < 0f || gap(t2) < 0f
    }

    private inline fun <T> placeTopDown(
        h: Float, H: Float, active: List<T>, yOf: (T) -> Float, hOf: (T) -> Float, collides: (T) -> Boolean,
    ): Float? {
        var y = 0f
        var moved = true
        while (moved) {
            moved = false
            if (y + h > H + 0.5f) return null
            for (p in active) {
                val py = yOf(p)
                val ph = hOf(p)
                if (y < py + ph && py < y + h && collides(p)) {
                    y = py + ph
                    moved = true
                    break
                }
            }
        }
        return y
    }

    private inline fun <T> placeBottomUp(
        h: Float, H: Float, active: List<T>, yOf: (T) -> Float, hOf: (T) -> Float,
    ): Float? {
        var y = H - h
        var moved = true
        while (moved) {
            moved = false
            if (y < -0.5f) return null
            for (p in active) {
                val py = yOf(p)
                val ph = hOf(p)
                if (y < py + ph && py < y + h) {
                    y = py - h
                    moved = true
                    break
                }
            }
        }
        return y
    }
}
