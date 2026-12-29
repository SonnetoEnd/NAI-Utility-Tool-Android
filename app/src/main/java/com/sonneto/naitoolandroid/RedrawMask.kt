package com.sonneto.naitoolandroid

import java.util.BitSet
import kotlin.math.*

// Canvas coordinates always refer to pixels, independent of the display zoom.
// One bit per pixel keeps a 32-step history practical even on 2048² canvases.
internal class RedrawMask(val size: SrSize, private val bits: BitSet = BitSet()) {
    private val width get() = size.width
    private val height get() = size.height
    val empty get() = bits.isEmpty
    val count get() = bits.cardinality()
    operator fun get(x: Int, y: Int): Boolean = x in 0 until width && y in 0 until height && bits[y * width + x]

    private fun edit(block: (BitSet) -> Unit) = RedrawMask(size, (bits.clone() as BitSet).also(block))
    private fun BitSet.span(y: Int, from: Int, until: Int, fill: Boolean) {
        if (y !in 0 until height) return
        val x1 = max(0, from)
        val x2 = min(width, until)
        if (x1 < x2) set(y * width + x1, y * width + x2, fill)
    }

    fun rectangle(x1: Int, y1: Int, x2: Int, y2: Int, erase: Boolean = false) = edit { out ->
        for (y in max(0, min(y1, y2)) until min(height, max(y1, y2)))
            out.span(y, min(x1, x2), max(x1, x2), !erase)
    }

    fun stroke(points: List<Pair<Float, Float>>, diameter: Int, erase: Boolean = false) = edit { out ->
        val radius = diameter.coerceIn(1, 512) / 2f
        fun stamp(cx: Float, cy: Float) {
            val top = max(0, ceil(cy - radius).toInt())
            val bottom = min(height - 1, floor(cy + radius).toInt())
            for (y in top..bottom) {
                val dy = y - cy
                val dx = sqrt(max(0f, radius * radius - dy * dy))
                out.span(y, ceil(cx - dx).toInt(), floor(cx + dx).toInt() + 1, !erase)
            }
        }
        points.firstOrNull()?.let { stamp(it.first, it.second) }
        for (i in 1 until points.size) {
            val (x, y) = points[i - 1]
            val dx = points[i].first - x
            val dy = points[i].second - y
            val n = max(1, ceil(hypot(dx, dy) / max(1f, radius / 3f)).toInt())
            for (j in 1..n) stamp(x + dx * j / n, y + dy * j / n)
        }
    }

    private inline fun runs(block: (Int, Int, Int) -> Unit) {
        var start = bits.nextSetBit(0)
        while (start >= 0) {
            val y = start / width
            val end = min(bits.nextClearBit(start), (y + 1) * width)
            block(y, start - y * width, end - y * width)
            start = bits.nextSetBit(end)
        }
    }

    fun translate(dx: Int, dy: Int, target: SrSize = size): RedrawMask {
        val dest = RedrawMask(target)
        runs { y, left, right ->
            with(dest) { dest.bits.span(y + dy, left + dx, right + dx, true) }
        }
        return dest
    }

    fun fillMargins(x: Int, y: Int, w: Int, h: Int) = edit { out ->
        for (row in 0 until height) {
            if (row !in y until y + h) out.span(row, 0, width, true)
            else {
                out.span(row, 0, x, true)
                out.span(row, x + w, width, true)
            }
        }
    }

    fun invert() = edit { it.flip(0, width * height) }
    fun expand() = edit { out ->
        runs { y, left, right ->
            for (row in y - 1..y + 1) out.span(row, left - 1, right + 1, true)
        }
    }
    fun shrink() = invert().expand().invert()

    // Desktop uses nearest-neighbor sampling at 1/8 and returns a full-size
    // opaque black/white image. Refuse marks too fine to survive that step.
    val hasRequestPixels: Boolean by lazy {
        (4 until height step 8).any { y -> (4 until width step 8).any { x -> get(x, y) } }
    }

    fun drawRequestRow(y: Int, row: IntArray) {
        val sy = y / 8 * 8 + 4
        for (x in 0 until width step 8) {
            val color = if (get(x + 4, sy)) -1 else 0xff000000.toInt()
            row.fill(color, x, min(x + 8, width))
        }
    }

    fun alpha(): ByteArray {
        val pixels = ByteArray(width * height)
        runs { y, left, right -> pixels.fill(-1, y * width + left, y * width + right) }
        return pixels
    }
}

private const val FREE_PIXELS = 1_048_576
private fun canvasSide(side: Int) = ((side.coerceIn(1, 2048) + 63) / 64) * 64

internal fun importCanvasSize(image: SrSize, protectDimensions: Boolean): SrSize {
    val w = image.width
    val h = image.height
    val rounded = SrSize(canvasSide(w), canvasSide(h))
    if (!protectDimensions) return rounded
    val ratios = canvasPresets.map(::automationSize)
    if (image in ratios) return image
    val ratio = w.toDouble() / h
    fun distance(it: SrSize) = abs(ln(it.width.toDouble() / it.height / ratio))
    val balanced = compareBy<SrSize> { (abs(ln(it.width.toDouble() / it.height)) * 1e6).roundToInt() }
        .thenBy { distance(it) }
    fun matches(n: Int) = n in 512..2048 && n % 64 == 0
    fun other(side: Int, value: Int) = min(canvasSide(value), FREE_PIXELS / side / 64 * 64)
    val matched = buildList {
        if (matches(w)) add(SrSize(w, other(w, h)))
        if (matches(h)) add(SrSize(other(h, w), h))
    }
    matched.minWithOrNull(balanced)?.let { return it }
    val contained = ratios.filter { it.width < w && it.height < h }.minWithOrNull(balanced)
    if (image.pixels > FREE_PIXELS && contained != null) return contained
    ratios.filter { it.width >= w && it.height >= h }.minWithOrNull(
        compareBy<SrSize> { distance(it) }.thenBy { (it.width - w) * (it.height - h) }
    )?.let { return it }
    if (contained != null) return contained
    if (rounded.pixels <= FREE_PIXELS) return rounded
    val factor = minOf(sqrt(FREE_PIXELS.toDouble() / image.pixels), 2048.0 / max(w, h))
    fun scaled(n: Int) = max(64, (n * factor).toInt() / 64 * 64)
    return SrSize(scaled(w), scaled(h))
}
