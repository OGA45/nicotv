package com.example.nicotv.ui.player.comment

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RenderNode
import android.graphics.Typeface
import android.os.Build
import androidx.annotation.RequiresApi
import kotlin.math.roundToInt

/** Typeface + metrics shared by the layout builder (measuring) and the renderer (drawing). */
object CommentFont {
    val typeface: Typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)

    fun newPaint(): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = this@CommentFont.typeface
        textAlign = Paint.Align.LEFT
    }
}

/**
 * Draws a [CommentLayout] at a given player time. Call only from the UI thread.
 *
 * Hot path ([draw]) does not allocate: a binary search finds the first comment that can be visible, then a linear scan
 * draws until `start > t`. On API 29+ with a hardware canvas each visible comment's glyphs (outline + fill) are
 * recorded ONCE into a pooled [RenderNode] when it enters the screen, and the node is just re-positioned every frame;
 * it is discarded (back to the pool) the first frame the comment is no longer visible. Elsewhere, text is drawn
 * directly. Layouts with stable ids (streamed comments) keep their nodes across layout updates.
 */
@SuppressLint("NewApi") // NodeCache is only instantiated on API 29+ (nodes == null otherwise)
class CommentRenderer {
    private val fill = CommentFont.newPaint().apply { style = Paint.Style.FILL }
    private val stroke = CommentFont.newPaint().apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    private var layout: CommentLayout? = null
    private var opacity = 1f
    private val nodes: NodeCache? = if (Build.VERSION.SDK_INT >= 29) NodeCache() else null

    /** Number of comments drawn by the last [draw] (diagnostics). */
    var lastDrawn = 0
        private set

    fun draw(canvas: Canvas, layout: CommentLayout, t: Long, opacity: Float) {
        if (layout !== this.layout || opacity != this.opacity) {
            val old = this.layout
            if (old != null && opacity == this.opacity && old.ids != null && layout.ids != null &&
                old.width == layout.width && old.height == layout.height
            ) {
                // Incremental update (streamed comments): keep the nodes of comments that are still placed.
                nodes?.remap(old, layout)
            } else {
                nodes?.reset(layout.count)
            }
            this.layout = layout
            this.opacity = opacity
        }
        val useNodes = nodes != null && canvas.isHardwareAccelerated
        nodes?.beginFrame()
        var drawn = 0
        var i = layout.lowerBound(t - layout.maxDurationMs)
        val n = layout.count
        while (i < n) {
            if (layout.start[i] > t) break
            if (layout.end[i] > t) {
                if (drawn >= CommentLayout.MAX_ON_SCREEN) break
                val x = layout.xAt(i, t).roundToInt().toFloat()
                val y = layout.y[i]
                if (useNodes) nodes!!.draw(canvas, i, x, y) else drawComment(canvas, layout, i, x, y)
                drawn++
            }
            i++
        }
        nodes?.endFrame()
        lastDrawn = drawn
    }

    fun release() {
        nodes?.reset(0)
        layout = null
    }

    /** Outline then fill, every line of comment [i] with its box top-left at ([x], [y]). */
    private fun drawComment(canvas: Canvas, l: CommentLayout, i: Int, x: Float, y: Float) {
        val font = l.fontPx[i]
        val sw = l.strokePx[i]
        stroke.textSize = font
        stroke.strokeWidth = sw
        stroke.color = withAlpha(l.outline[i], opacity)
        fill.textSize = font
        fill.color = withAlpha(l.color[i], opacity)
        val lines = l.lines[i]
        val lh = l.lineHeight[i]
        val tx = x + sw * 0.5f
        var baseline = y + l.baseline0[i]
        for (k in lines.indices) {
            val s = lines[k]
            canvas.drawText(s, tx, baseline, stroke)
            canvas.drawText(s, tx, baseline, fill)
            baseline += lh
        }
    }

    private fun withAlpha(argb: Int, mul: Float): Int {
        val a = (((argb ushr 24) and 0xFF) * mul).roundToInt().coerceIn(0, 255)
        return (argb and 0x00FFFFFF) or (a shl 24)
    }

    @RequiresApi(29)
    private inner class NodeCache {
        private var nodeOf: Array<RenderNode?> = arrayOfNulls(0)
        private var stamp = IntArray(0)
        private var frame = 0
        private val live = IntArray(CommentLayout.MAX_ON_SCREEN * 2)
        private var liveCount = 0
        private val pool = ArrayList<RenderNode>(CommentLayout.MAX_ON_SCREEN + 8)

        fun reset(count: Int) {
            for (k in 0 until liveCount) {
                val idx = live[k]
                nodeOf.getOrNull(idx)?.let { recycle(it) }
            }
            liveCount = 0
            if (nodeOf.size != count) {
                nodeOf = arrayOfNulls(count)
                stamp = IntArray(count)
            } else {
                nodeOf.fill(null)
                stamp.fill(0)
            }
            frame = 0
        }

        /**
         * Moves the recorded nodes from [old]'s indices to [new]'s (matched by stable id); nodes of comments that are
         * gone are recycled. Runs once per layout update (a few times per second at most), never per frame.
         */
        fun remap(old: CommentLayout, new: CommentLayout) {
            val oldIds = old.ids ?: return reset(new.count)
            val newNodeOf = arrayOfNulls<RenderNode>(new.count)
            val newStamp = IntArray(new.count)
            var kept = 0
            for (k in 0 until liveCount) {
                val oi = live[k]
                val node = nodeOf.getOrNull(oi) ?: continue
                val ni = new.indexOfId(oldIds[oi], old.start[oi])
                if (ni >= 0 && newNodeOf[ni] == null) {
                    newNodeOf[ni] = node
                    newStamp[ni] = stamp[oi]
                    live[kept++] = ni
                } else {
                    recycle(node)
                }
            }
            liveCount = kept
            nodeOf = newNodeOf
            stamp = newStamp
        }

        fun beginFrame() {
            frame++
        }

        fun draw(canvas: Canvas, i: Int, x: Float, y: Float) {
            val l = layout!!
            var node = nodeOf[i]
            if (node == null) {
                if (liveCount >= live.size) { // never expected (draw is capped); fall back to direct drawing
                    drawComment(canvas, l, i, x, y)
                    return
                }
                node = if (pool.isEmpty()) RenderNode("comment") else pool.removeAt(pool.size - 1)
                val pad = l.strokePx[i]
                val w = (l.w[i] + pad * 2).roundToInt() + 1
                val h = (l.h[i] + pad * 2).roundToInt() + 1
                node.setPosition(0, 0, w, h)
                node.setClipToBounds(false)
                val rc = node.beginRecording(w, h)
                drawComment(rc, l, i, pad, pad)
                node.endRecording()
                nodeOf[i] = node
                live[liveCount++] = i
            }
            stamp[i] = frame
            node.setTranslationX(x - l.strokePx[i])
            node.setTranslationY(y - l.strokePx[i])
            canvas.drawRenderNode(node)
        }

        /** Evicts nodes of comments that were not drawn this frame. */
        fun endFrame() {
            var k = 0
            while (k < liveCount) {
                val idx = live[k]
                if (stamp[idx] != frame) {
                    nodeOf[idx]?.let { recycle(it) }
                    nodeOf[idx] = null
                    live[k] = live[--liveCount]
                } else {
                    k++
                }
            }
        }

        private fun recycle(node: RenderNode) {
            node.discardDisplayList()
            if (pool.size < CommentLayout.MAX_ON_SCREEN + 8) pool.add(node)
        }
    }
}
