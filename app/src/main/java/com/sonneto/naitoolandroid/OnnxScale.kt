package com.sonneto.naitoolandroid

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.roundToInt

internal data class TileInput(val width: Int, val height: Int) {
    init { require(width in 16..512 && height in 16..512) { "固定输入的 ONNX 超分模型每边需在 16–512 之间" } }
    val pad = minOf(24, width / 4, height / 4)
    val dx = width - 2 * pad
    val dy = height - 2 * pad
    val shape get() = longArrayOf(1, 3, height.toLong(), width.toLong())

    fun scale(output: LongArray): Int {
        require(output.size == 4 && output[0] == 1L && output[1] == 3L &&
            output[2] in 1..height * 4L && output[3] in 1..width * 4L) { "超分输出必须为 NCHW 三通道图片" }
        val factor = output[2].toInt() / height
        require(factor in 1..4 && output[2] == height * factor.toLong() && output[3] == width * factor.toLong()) {
            "超分模型宽高倍率须为相同的 1–4 倍整数"
        }
        return factor
    }

    companion object {
        fun resolve(shape: LongArray): TileInput {
            require(shape.size == 4 && shape[0] <= 1 && shape[1] == 3L) { "超分输入需为 NCHW 三通道图片" }
            fun side(v: Long): Int {
                require(v <= 512) { "固定输入的 ONNX 超分模型每边最多 512 像素" }
                return if (v <= 0) 160 else v.toInt()
            }
            return TileInput(side(shape[3]), side(shape[2]))
        }
    }
}

internal class ScaledTile(val scale: Int, val pixels: FloatBuffer)

// Bound native allocations to one tile. A padded input lets each output block discard its
// convolution borders even for fixed-shape graphs and images smaller than the model input.
internal class OnnxTiler(private val input: TileInput, private val inference: (FloatBuffer) -> ScaledTile) {
    private val plane = input.width * input.height
    private val data = ByteBuffer.allocateDirect(plane * 3 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val colors = IntArray(plane)

    private fun readTile(src: Bitmap, x: Int, y: Int): Boolean {
        val left = x - input.pad
        val top = y - input.pad
        val l = left.coerceAtLeast(0)
        val t = top.coerceAtLeast(0)
        val w = minOf(src.width, left + input.width) - l
        val h = minOf(src.height, top + input.height) - t
        src.getPixels(colors, 0, input.width, l, t, w, h)
        var alpha = false
        // Copy backwards since the left/top padding shifts the fetched pixels down and right.
        for (j in input.height - 1 downTo 0) {
            val row = (j + top - t).coerceIn(0, h - 1) * input.width
            for (i in input.width - 1 downTo 0) {
                val pixel = colors[row + (i + left - l).coerceIn(0, w - 1)]
                colors[j * input.width + i] = pixel
                if (pixel ushr 24 < 255) alpha = true
            }
        }
        return alpha
    }

    private fun runTile(alpha: Boolean): ScaledTile {
        data.clear()
        for (shift in intArrayOf(16, 8, 0)) {
            val bits = if (alpha) 24 else shift
            for (color in colors) data.put(((color ushr bits) and 255) / 255f)
        }
        data.flip()
        val tile = inference(data)
        require(tile.scale in 1..4 && tile.pixels.remaining() == plane * 3 * tile.scale * tile.scale) {
            "超分模型输出尺寸异常"
        }
        return tile
    }

    private fun channel(value: Float): Int {
        require(value.isFinite()) { "超分模型输出无效" }
        return (value.coerceIn(0f, 1f) * 255f).roundToInt()
    }

    private fun drawTile(src: Bitmap, x: Int, y: Int, tile: ScaledTile, alpha: Boolean,
                      dest: Bitmap, canvas: Canvas, paint: Paint) {
        val width = input.width * tile.scale
        val height = input.height * tile.scale
        val area = width * height
        val pixels = IntArray(area)
        val rgb = tile.pixels
        for (i in pixels.indices) {
            pixels[i] = (255 shl 24) or (channel(rgb[i]) shl 16) or
                (channel(rgb[i + area]) shl 8) or channel(rgb[i + 2 * area])
        }
        if (alpha) {
            val opacity = runTile(true)
            require(opacity.scale == tile.scale)
            for (i in pixels.indices) pixels[i] = (channel(opacity.pixels[i]) shl 24) or (pixels[i] and 0xffffff)
        }
        val block = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        try {
            val sx = dest.width.toFloat() / src.width
            val sy = dest.height.toFloat() / src.height
            val left = x - input.pad
            val top = y - input.pad
            canvas.save()
            canvas.clipRect((x * sx).roundToInt(), (y * sy).roundToInt(),
                ((x + input.dx) * sx).roundToInt(), ((y + input.dy) * sy).roundToInt())
            canvas.drawBitmap(block, null, RectF(left * sx, top * sy, (left + input.width) * sx,
                (top + input.height) * sy), paint)
            canvas.restore()
        } finally { block.recycle() }
    }

    // Return zero on user cancellation. For a native 2x graph and a 3x target, run 2x twice
    // and resample only the final pass. Never allocate the whole native 4x output unnecessarily.
    fun run(source: File, target: SrSize, output: File, progress: (Float) -> Boolean): Int {
        val original = inspect(source).size
        require(target.width in original.width..original.width * 4 && target.height in original.height..original.height * 4)
        sizeLimit(original, target, false)?.let { throw IllegalArgumentException(it) }
        var src = decodeSource(source)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        var scale = 0
        try {
            for (pass in 0..1) {
                if (!progress(if (pass == 0) 0f else .25f)) return 0
                val initialAlpha = readTile(src, 0, 0)
                var first: ScaledTile? = runTile(false)
                val nativeScale = requireNotNull(first).scale
                if (pass == 0) scale = nativeScale else require(scale == nativeScale)
                val again = pass == 0 && scale > 1 && (src.width * scale < target.width || src.height * scale < target.height)
                val size = if (again) SrSize(src.width * scale, src.height * scale) else target
                sizeLimit(SrSize(src.width, src.height), size, false)?.let { throw IllegalArgumentException(it) }
                val dest = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
                try {
                    val canvas = Canvas(dest)
                    val count = ((src.width + input.dx - 1) / input.dx) * ((src.height + input.dy - 1) / input.dy)
                    var done = 0
                    for (y in 0 until src.height step input.dy) for (x in 0 until src.width step input.dx) {
                        val fraction = done.toFloat() / count
                        if (!progress(when { again -> fraction * .25f; pass > 0 -> .25f + fraction * .74f; else -> fraction * .99f })) return 0
                        val alpha = if (done == 0) initialAlpha else readTile(src, x, y)
                        val tile = first ?: runTile(false)
                        first = null // don't retain a large fixed-shape output throughout the pass
                        require(tile.scale == scale) { "分块倍率不一致" }
                        drawTile(src, x, y, tile, alpha, dest, canvas, paint)
                        done++
                    }
                    if (!again) {
                        if (!progress(.99f)) return 0
                        output.outputStream().buffered().use { require(dest.compress(Bitmap.CompressFormat.PNG, 100, it)) { "PNG 编码失败" } }
                        return scale
                    }
                    src.recycle()
                    src = dest
                } finally { if (dest !== src) dest.recycle() }
            }
            return scale
        } finally { src.recycle() }
    }
}
