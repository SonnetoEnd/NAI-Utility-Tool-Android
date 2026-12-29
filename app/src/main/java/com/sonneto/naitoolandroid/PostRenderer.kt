package com.sonneto.naitoolandroid

import kotlin.math.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive

private val Int.a get() = this ushr 24
private val Int.r get() = this ushr 16 and 255
private val Int.g get() = this ushr 8 and 255
private val Int.b get() = this and 255
private fun chan(v: Float) = v.roundToInt().coerceIn(0, 255)
private fun pack(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b
private fun Int.rgb(r: Float, g: Float, b: Float) = pack(a, chan(r), chan(g), chan(b))
private fun Int.scale(k: Float) = rgb(r * k, g * k, b * k)
private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t
private fun sq(v: Float) = v * v
private fun smooth(v: Float): Float {
    val t = v.coerceIn(0f, 1f)
    return t * t * (3 - 2 * t)
}
private fun noise(x: Int, y: Int, salt: Int): Float {
    var n = (x * 73856093) xor (y * 19349663) xor (salt * 83492791)
    n = (n xor (n ushr 13)) * 1274126177
    return ((n xor (n ushr 16)) and 0xffffff) / 16777215f - .5f
}

// The caller owns pixels. All passes operate on straight ARGB, reusing a scratch
// plane for spatial filters. Preview and full-size exports run the same chain.
internal class PostRenderer(
    private val width: Int, private val height: Int, private val pixels: IntArray,
    private val scale: Float = 1f, private val job: Job? = null
) {
    init {
        require(width > 0 && height > 0 && width.toLong() * height == pixels.size.toLong())
        require(scale in 0f..1f && scale > 0)
    }
    private val scratch by lazy { IntArray(pixels.size) }
    private val cx = (width - 1) / 2f
    private val cy = (height - 1) / 2f

    private inline fun map(transform: (p: Int, x: Int, y: Int) -> Int) {
        var i = 0
        for (y in 0 until height) {
            if (y % 8 == 0) job?.ensureActive()
            for (x in 0 until width) {
                pixels[i] = transform(pixels[i], x, y)
                i++
            }
        }
    }

    private fun sample(src: IntArray, x: Float, y: Float): Int =
        src[y.roundToInt().coerceIn(0, height - 1) * width + x.roundToInt().coerceIn(0, width - 1)]

    fun run(effects: List<PostEffect>): IntArray {
        for (e in effects) {
            job?.ensureActive()
            when (e.kind) {
                PostKind.BrightnessContrast -> {
                    val factor = 1 + e[1] / 100
                    val shift = 128 + e[0] * 2.55f - 128 * factor
                    map { p, _, _ -> p.rgb(p.r * factor + shift, p.g * factor + shift, p.b * factor + shift) }
                }
                PostKind.SaturationVibrance -> {
                    val sat = 1 + e[0] / 100
                    val vibrance = e[1] / 100
                    map { p, _, _ ->
                        val gray = p.r * .299f + p.g * .587f + p.b * .114f
                        val r = mix(gray, p.r.toFloat(), sat)
                        val g = mix(gray, p.g.toFloat(), sat)
                        val b = mix(gray, p.b.toFloat(), sat)
                        val avg = (r + g + b) / 3
                        val amount = vibrance * (1 - abs(maxOf(r, g, b) - avg) / 255)
                        p.rgb(r + (r - avg) * amount, g + (g - avg) * amount, b + (b - avg) * amount)
                    }
                }
                PostKind.Temperature -> {
                    val temp = e[0] * .45f
                    val tint = e[1] * .35f
                    map { p, _, _ ->
                        p.rgb(p.r + temp + tint * .55f, p.g + temp * .15f - tint, p.b - temp + tint * .55f)
                    }
                }
                PostKind.Glow -> glow(e)
                PostKind.RadialBlur -> radial(e)
                PostKind.Vignette -> {
                    val softness = .15f + e[1] * .0075f
                    val strength = e[0] / 100
                    val maxDist = hypot(cx, cy).coerceAtLeast(.001f)
                    map { p, x, y ->
                        val t = ((sqrt(sq(x - cx) + sq(y - cy)) / maxDist - 1 + softness) / softness).coerceIn(0f, 1f)
                        p.scale(1 - strength * t * t)
                    }
                }
                PostKind.ChromaticAberration -> chromatic(e)
                PostKind.Noise -> {
                    val mono = e[0] * 1.28f
                    val color = e[1] * 1.28f
                    map { p, x, y ->
                        val delta = noise(x, y, 0) * mono
                        p.rgb(p.r + delta + noise(x, y, 1) * color, p.g + delta + noise(x, y, 2) * color,
                            p.b + delta + noise(x, y, 3) * color)
                    }
                }
                PostKind.Gamma -> {
                    val inverse = 1 / e[0]
                    val lut = IntArray(256) { chan((it / 255f).pow(inverse) * 255) }
                    map { p, _, _ -> pack(p.a, lut[p.r], lut[p.g], lut[p.b]) }
                }
                PostKind.Pixelate, PostKind.SolidBlock -> region(e)
                PostKind.Scanline -> scanline(e)
                PostKind.JpegLoss -> jpegLoss(e)
            }
        }
        return pixels
    }

    private fun region(e: PostEffect) {
        val i = e.centerIndex
        val centerX = e[i] * width / 100
        val centerY = e[i + 1] * height / 100
        val halfW = e[i + 2] * width / 200
        val halfH = e[i + 3] * height / 200
        val left = round(centerX - halfW).toInt().coerceIn(0, width - 1)
        val top = round(centerY - halfH).toInt().coerceIn(0, height - 1)
        val right = round(centerX + halfW).toInt().coerceIn(left + 1, width)
        val bottom = round(centerY + halfH).toInt().coerceIn(top + 1, height)
        if (e.kind == PostKind.SolidBlock) {
            val color = requireNotNull(postColor(e.color))
            for (y in top until bottom) pixels.fill(color, y * width + left, y * width + right)
            return
        }
        val step = max(1, (e[0] * scale).roundToInt())
        for (y in top until bottom step step) {
            job?.ensureActive()
            for (x in left until right step step) {
                val endX = min(x + step, right)
                val endY = min(y + step, bottom)
                val count = (endX - x) * (endY - y)
                var r = 0
                var g = 0
                var b = 0
                var a = 0
                for (yy in y until endY) for (xx in x until endX) {
                    val p = pixels[yy * width + xx]
                    r += p.r; g += p.g; b += p.b; a += p.a
                }
                val avg = pack(a / count, r / count, g / count, b / count)
                for (yy in y until endY) pixels.fill(avg, yy * width + x, yy * width + endX)
            }
        }
    }

    private fun scanline(e: PostEffect) {
        val line = e[0] * scale
        val period = (e[0] + e[1]) * scale
        val blur = e[2] * period / 200
        val angle = e[3] * PI.toFloat() / 180
        val sin = sin(angle)
        val cos = cos(angle)
        val alpha = e[4] / 100
        map { p, x, y ->
            val proj = -x * sin + y * cos
            val pos = proj - floor(proj / period) * period
            val dist = if (pos <= line) min(pos, line - pos) else -min(pos - line, period - pos)
            val band = if (blur > .01f) ((dist + blur) / (2 * blur)).coerceIn(0f, 1f)
                else if (dist >= 0) 1f else 0f
            p.scale(1 - alpha * band)
        }
    }

    private fun radial(e: PostEffect) {
        val raw = e[0] / 100
        if (raw == 0f) return
        val mode = e.values[3]
        val ox = e[1] * (width - 1) / 100
        val oy = e[2] * (height - 1) / 100
        val samples = if (mode == 0) 10 + 2 * (raw * 8).roundToInt() else 20 + 2 * (raw * 14).roundToInt()
        val shaped = sq(log2(1f + raw))
        val zoom = .0025f + raw * .075f
        val maxDist = hypot(max(ox, width - 1 - ox), max(oy, height - 1 - oy)).coerceAtLeast(1f)
        val growth = (.5f + shaped * 14f) * scale / maxDist
        val sin = FloatArray(samples)
        val cos = FloatArray(samples)
        val weights = FloatArray(samples)
        for (i in 0 until samples) {
            val t = 2f * i / (samples - 1) - 1
            val angle = if (mode == 1) t * shaped * .22f else i * (2 * PI / samples).toFloat()
            sin[i] = kotlin.math.sin(angle)
            cos[i] = if (mode == 0) t * zoom else kotlin.math.cos(angle)
            weights[i] = if (mode == 1) 1 - abs(t) * .5f else 1f
        }
        val total = weights.sum()
        val src = pixels.copyInto(scratch)
        map { p, x, y ->
            val dx = x - ox
            val dy = y - oy
            val radius = if (mode == 2) sqrt(dx * dx + dy * dy) * growth else 0f
            if (mode == 2 && radius < .75f) return@map p
            var a = 0f
            var r = 0f
            var g = 0f
            var b = 0f
            for (i in 0 until samples) {
                val c = cos[i]
                val s = sin[i]
                val point = when (mode) {
                    1 -> sample(src, ox + dx * c - dy * s, oy + dx * s + dy * c)
                    2 -> sample(src, x + c * radius, y + s * radius)
                    else -> sample(src, x - dx * c, y - dy * c)
                }
                val w = weights[i]
                a += w * point.a; r += w * point.r; g += w * point.g; b += w * point.b
            }
            pack(chan(a / total), chan(r / total), chan(g / total), chan(b / total))
        }
    }

    private fun chromatic(e: PostEffect) {
        val shift = -e[0] * .3f * scale
        if (abs(shift) < .01f) return
        val count = e.values[2]
        val pair = e.values[1]
        val band = max(2.7f / (count - 1), .42f)
        val t = FloatArray(count) { -1f + 2f * it / (count - 1) }
        fun weights(target: Float): FloatArray {
            val weights = FloatArray(count) { smooth(1f - abs(t[it] - target) / band) }
            val total = weights.sum().coerceAtLeast(.0001f)
            for (i in weights.indices) weights[i] /= total
            return weights
        }
        val wr = weights(if (pair == 0 || pair == 3) 1f else -1f)
        val wg = weights(if (pair == 0) 0f else 1f)
        val wb = weights(if (pair == 1) 1f else -1f)
        val src = pixels.copyInto(scratch)
        map { p, x, y ->
            val dx = x - cx
            val dy = y - cy
            val amount = shift / sqrt(dx * dx + dy * dy).coerceAtLeast(.001f)
            var r = p.r.toFloat()
            var g = p.g.toFloat()
            var b = p.b.toFloat()
            for (i in 0 until count) {
                val sx = x + dx * amount * t[i]
                val sy = y + dy * amount * t[i]
                val edge = smooth(sx + 1) * smooth(sy + 1) * smooth(width - sx) * smooth(height - sy)
                val c = sample(src, sx, sy)
                r += (c.r - p.r) * wr[i] * edge
                g += (c.g - p.g) * wg[i] * edge
                b += (c.b - p.b) * wb[i] * edge
            }
            p.rgb(r, g, b)
        }
    }

    private fun glow(e: PostEffect) {
        val strength = e[2] / 100
        if (strength == 0f) return
        val threshold = e[1] * 2.55f
        val knee = max(1f, threshold * .15f)
        val ratio = e[3].pow(1.25f)
        val saturation = 4f.pow(e[4] / 100)
        val tilt = -e[5] * PI.toFloat() / 180
        var bright = scratch
        for (i in pixels.indices) {
            if (i % 16384 == 0) job?.ensureActive()
            val p = pixels[i]
            val peak = maxOf(p.r, p.g, p.b)
            val soft = sq((peak - threshold + knee).coerceIn(0f, 2 * knee)) / (4 * knee)
            bright[i] = p.scale(if (peak == 0) 0f else max(soft, peak - threshold) / peak)
        }
        var work = IntArray(pixels.size)
        // Three sliding box filters approximate a Gaussian on each tilted axis.
        // Projecting the scan lines avoids allocating a padded, rotated bitmap.
        fun blur(sigma: Float, angle: Float) {
            val x = cos(angle)
            val y = sin(angle)
            val variance = sq(sigma * max(abs(x), abs(y)))
            val small = ((sqrt(4 * variance + 1) - 1) / 2).toInt()
            val extra = ((3 * variance - small * (small + 1)) * 1.5f / (small + 1)).roundToInt()
            repeat(3) { pass ->
                val radius = small + if (pass < extra) 1 else 0
                if (radius > 0) {
                    blurAxis(bright, work, radius, x, y)
                    val swap = bright
                    bright = work
                    work = swap
                }
            }
        }
        blur(e[0] * scale * ratio / 3, tilt)
        blur(e[0] * scale / max(.05f, ratio) / 3, tilt + PI.toFloat() / 2)
        map { p, x, y ->
            val glow = bright[y * width + x]
            val gray = .299f * glow.r + .587f * glow.g + .114f * glow.b
            val r = mix(gray, glow.r.toFloat(), saturation)
            val g = mix(gray, glow.g.toFloat(), saturation)
            val b = mix(gray, glow.b.toFloat(), saturation)
            val factor = strength * maxOf(glow.r, glow.g, glow.b) / max(.001f, maxOf(r, g, b))
            p.rgb(p.r + max(0f, factor * r), p.g + max(0f, factor * g), p.b + max(0f, factor * b))
        }
    }

    private fun blurAxis(src: IntArray, dst: IntArray, radius: Int, dx: Float, dy: Float) {
        val horizontal = abs(dx) >= abs(dy)
        val count = if (horizontal) width else height
        val cross = if (horizontal) height else width
        val slope = if (horizontal) dy / dx else dx / dy
        val shear = IntArray(count) { (it * abs(slope)).roundToInt() }
        val division = 2 * radius + 1
        // The line bounds move monotonically, even on a very wide panorama.
        // Visit only the part inside the image, without searching from zero per row.
        var first = count
        var end = count
        for (base in -shear.last() until cross) {
            if (base % 8 == 0) job?.ensureActive()
            while (first > 0 && base + shear[first - 1] >= 0) first--
            while (end > first && base + shear[end - 1] >= cross) end--
            fun index(i: Int): Int {
                val side = if (slope < 0) cross - 1 - base - shear[i] else base + shear[i]
                return if (horizontal) side * width + i else i * width + side
            }
            var r = 0
            var g = 0
            var b = 0
            for (j in first until min(end, first + radius)) {
                val p = src[index(j)]
                r += p.r; g += p.g; b += p.b
            }
            for (j in first until end) {
                if (j + radius < end) {
                    val p = src[index(j + radius)]
                    r += p.r; g += p.g; b += p.b
                }
                dst[index(j)] = pack(255, (r + radius) / division, (g + radius) / division, (b + radius) / division)
                if (j - radius >= first) {
                    val p = src[index(j - radius)]
                    r -= p.r; g -= p.g; b -= p.b
                }
            }
        }
    }

    private fun jpegLoss(e: PostEffect) {
        val loss = e[0] / 100
        if (loss <= 0) return
        val block = max(1, (e[2] * scale).roundToInt())
        val cumulative = 1 - (1 - loss * .82f).pow(e[1] * .32f)
        val severe = sq(cumulative)
        val bleed = e[3] / 100 * cumulative
        val yLevels = mix(220f, 12f, severe)
        val cLevels = mix(160f, 7f, severe)
        val amount = min(1f, cumulative * 1.18f)
        val src = pixels.copyInto(scratch)
        val ringing = FloatArray(block) { cos((it.toFloat() / block - .5f) * (2 * PI).toFloat()) }
        val bounds = FloatArray(block) { smooth(1 - min(it, block - it) / (block * .16f)) }
        fun quantize(v: Float, levels: Float) = floor(v * levels + .5f) / levels
        for (top in 0 until height step block) {
            job?.ensureActive()
            for (left in 0 until width step block) {
                var mr = 0f
                var mg = 0f
                var mb = 0f
                for (dy in -1..1) for (dx in -1..1) {
                    val p = sample(src, left + block * (.5f + dx * .28f), top + block * (.5f + dy * .28f))
                    mr += p.r; mg += p.g; mb += p.b
                }
                mr /= 9f; mg /= 9f; mb /= 9f
                val my = (.299f * mr + .587f * mg + .114f * mb) / 255
                val mcb = .5f + (-.168736f * mr - .331264f * mg + .5f * mb) / 255
                val mcr = .5f + (.5f * mr - .418688f * mg - .081312f * mb) / 255
                for (y in top until min(height, top + block)) for (x in left until min(width, left + block)) {
                    val i = y * width + x
                    val p = src[i]
                    val luma = (.299f * p.r + .587f * p.g + .114f * p.b) / 255
                    val cb = .5f + (-.168736f * p.r - .331264f * p.g + .5f * p.b) / 255
                    val cr = .5f + (.5f * p.r - .418688f * p.g - .081312f * p.b) / 255
                    val tone = quantize(mix(luma, my, severe * .45f), yLevels)
                    val blue = quantize(mix(cb, mcb, bleed), cLevels) - .5f
                    val red = quantize(mix(cr, mcr, bleed), cLevels) - .5f
                    val a = src[if (x == 0) i else i - 1]
                    val b = src[if (x == width - 1) i else i + 1]
                    val c = src[if (y == 0) i else i - width]
                    val d = src[if (y == height - 1) i else i + width]
                    val edge = min(1f, sqrt(sq(p.r - (a.r + b.r + c.r + d.r) * .25f) +
                        sq(p.g - (a.g + b.g + c.g + d.g) * .25f) + sq(p.b - (a.b + b.b + c.b + d.b) * .25f)) * 4 / 255)
                    val ring = (ringing[x - left] * ringing[y - top] * .06f + noise(x, y, e.values[1] + 11) * .12f) * edge * cumulative
                    val boundary = max(bounds[x - left], bounds[y - top]) * severe * .18f
                    pixels[i] = p.rgb(
                        mix(p.r.toFloat(), mix((tone + 1.402f * red + ring) * 255, mr, boundary), amount),
                        mix(p.g.toFloat(), mix((tone - .344136f * blue - .714136f * red + ring) * 255, mg, boundary), amount),
                        mix(p.b.toFloat(), mix((tone + 1.772f * blue + ring) * 255, mb, boundary), amount))
                }
            }
        }
    }
}
