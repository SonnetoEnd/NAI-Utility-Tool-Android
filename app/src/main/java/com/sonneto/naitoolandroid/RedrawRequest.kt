package com.sonneto.naitoolandroid

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import com.google.gson.JsonObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.util.Base64
import kotlin.math.*

internal enum class RedrawMode(val title: String) {
    MASK("局部重绘"), DENOISE("整图降噪"), ENHANCE("增强")
}

internal val infillModels get() = models.filterNot { it == "nai-diffusion-5-curated" }

internal data class RedrawFrame(
    val image: Bitmap,
    val size: SrSize,
    val x: Int = (size.width - image.width) / 2,
    val y: Int = (size.height - image.height) / 2,
    val mask: RedrawMask = RedrawMask(size),
    val source: File? = null
) {
    val originalSize get() = SrSize(image.width, image.height)

    fun move(dx: Int, dy: Int) = copy(
        x = (x + dx).coerceIn(-image.width, size.width),
        y = (y + dy).coerceIn(-image.height, size.height)
    )

    fun resize(target: SrSize, trim: Boolean = false): RedrawFrame {
        require(target.width == snap(target.width) && target.height == snap(target.height))
        val dx = if (trim) (target.width - image.width) / 2 - x else (target.width - size.width) / 2
        val dy = if (trim) (target.height - image.height) / 2 - y else (target.height - size.height) / 2
        return copy(size = target, x = x + dx, y = y + dy, mask = mask.translate(dx, dy, target))
    }

    fun composite(): Bitmap {
        val bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawBitmap(image, x.toFloat(), y.toFloat(), null)
        return bitmap
    }

    // Keep pixels outside the working canvas when applying an outpaint or crop.
    fun applyResult(result: Bitmap, file: File): RedrawFrame {
        require(result.width == size.width && result.height == size.height) { "返回尺寸与画布不符，请检查历史图片" }
        val left = min(x, 0)
        val top = min(y, 0)
        val width = max(size.width, x + image.width) - left
        val height = max(size.height, y + image.height) - top
        if (width == size.width && height == size.height) return RedrawFrame(result, size, source = file)
        require(width.toLong() * height <= REDRAW_PIXELS && max(width, height) <= 8192) {
            "合并后图片过大，请先让底图适配画布，或从历史记录使用本次结果"
        }
        val merged = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(merged).apply {
            drawBitmap(image, (x - left).toFloat(), (y - top).toFloat(), null)
            drawBitmap(result, -left.toFloat(), -top.toFloat(), null)
        }
        return RedrawFrame(merged, size, left, top)
    }
}

internal const val REDRAW_PIXELS = 8_388_608L
internal const val ENHANCE_PIXELS = 3_145_728L

internal enum class EnhanceScale(val title: String, private val multiplier: Double) {
    SAME("1×", 1.0), HALF_MORE("1.5×", 1.5), DOUBLE("2×", 2.0), MAX("最大", 2.0);

    fun output(source: SrSize): SrSize {
        require(source.width > 0 && source.height > 0 && source.pixels <= ENHANCE_PIXELS) {
            "增强输入上限为 3,145,728 像素，请先缩小底图"
        }
        val scale = if (this == MAX) min(2.0, sqrt(ENHANCE_PIXELS.toDouble() / source.pixels)) else multiplier
        return SrSize((source.width * scale).toInt(), (source.height * scale).toInt())
    }

    fun available(source: SrSize, v5: Boolean): Boolean {
        if (source.width <= 0 || source.height <= 0 || source.pixels > ENHANCE_PIXELS) return false
        if (this == SAME) return true
        if (this == MAX) return v5 && source.pixels < ENHANCE_PIXELS * 0.8
        if (min(source.width, source.height) == 832 && max(source.width, source.height) == 1216)
            return this == HALF_MORE
        val target = output(source)
        return target.pixels <= ENHANCE_PIXELS && target.width % 64 == 0 && target.height % 64 == 0
    }

    companion object {
        fun preferred(source: SrSize, v5: Boolean, requested: EnhanceScale) =
            if (requested.available(source, v5)) requested else entries.filter { it != MAX && it.available(source, v5) }
                .minByOrNull { abs(it.multiplier - if (requested == MAX) 1.5 else requested.multiplier) } ?: SAME
    }
}

internal fun enhanceValues(magnitude: Int) = when (magnitude.coerceIn(1, 5)) {
    1 -> 20 to 0
    2 -> 40 to 0
    3 -> 50 to 0
    4 -> 60 to 0
    else -> 70 to 10
}

internal fun enhanceHint(prompt: String): String {
    if (prompt.contains("upscaled, blurry", ignoreCase = true)) return prompt
    val hint = ", -2::upscaled, blurry::,"
    val at = prompt.lastIndexOf("Text:", ignoreCase = true)
    return if (at < 0) prompt + hint else prompt.substring(0, at) + hint + " " + prompt.substring(at)
}

internal fun RedrawMask.requestBitmap(): Bitmap {
    require(hasRequestPixels) { "请先涂抹重绘区域。细于 8 像素的笔画可能无法生效。" }
    val bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
    val row = IntArray(size.width)
    for (y in 0 until size.height) {
        if (y % 8 == 0) drawRequestRow(y, row)
        bitmap.setPixels(row, 0, size.width, 0, y, size.width, 1)
    }
    return bitmap
}

private fun Bitmap.encoded(): String {
    val out = ByteArrayOutputStream()
    val type = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSLESS else Bitmap.CompressFormat.PNG
    require(compress(type, 75, out)) { "图片编码失败" }
    return Base64.getEncoder().encodeToString(out.toByteArray())
}

// Snapshot references are immutable. Encoding and large bitmap work happen on
// Studio's IO dispatcher, after checking the output dimensions and quota.
internal class RedrawRequest(
    val frame: RedrawFrame,
    val mode: RedrawMode,
    private val settings: Options,
    value: Double,
    noiseValue: Double,
    val amount: EnhanceScale = EnhanceScale.SAME
) {
    val enhance get() = mode == RedrawMode.ENHANCE
    private val infill get() = mode == RedrawMode.MASK
    val action get() = if (infill) "infill" else "img2img"
    val strength = when {
        infill && settings.v3 -> 1.0
        enhance -> value.coerceIn(0.01, 0.99)
        else -> value.coerceIn(0.0, 1.0)
    }
    val noise = if (infill && settings.v3) 0.0 else noiseValue.coerceIn(0.0, if (enhance) 0.99 else 1.0)

    fun options(base: Options): Options {
        require(!infill || settings.model in infillModels) { "该模型不支持局部重绘，请换用完整模型" }
        val size = if (enhance) {
            require(amount.available(frame.originalSize, settings.v5)) { "当前底图尺寸或模型不支持此增强倍率" }
            amount.output(frame.originalSize)
        } else frame.size
        return base.copy(
            model = settings.model, sampler = settings.sampler, schedule = settings.schedule,
            positive = settings.positive, negative = settings.negative, stylePrompt = settings.stylePrompt,
            roles = settings.roles, refs = if (infill && settings.v5) emptyList() else base.refs,
            width = size.width, height = size.height, seed = settings.seed, scale = settings.scale,
            rescale = settings.rescale, steps = settings.steps, quality = settings.quality,
            transparent = settings.transparent, straight = settings.straight, variety = settings.variety,
            uc = settings.uc, sm = false
        )
    }

    fun payload(o: Options): JsonObject {
        require(!infill || frame.mask.hasRequestPixels) { "请先涂抹重绘区域" }
        require(o.model == settings.model && noise.isFinite()) { "重绘参数异常" }
        val data = o.payload(strength, enhance)
        val p = data.getAsJsonObject("parameters")
        data.addProperty("action", action)
        p.addProperty("strength", strength)
        p.addProperty("noise", noise)
        if (infill) {
            data.addProperty("model", o.model.removeSuffix("-preview") + "-inpainting")
            p.addProperty("add_original_image", true)
            if (!o.v3) {
                p.addProperty("inpaintImg2ImgStrength", strength)
                if (strength < 1.0) p.add("img2img", JsonObject().apply {
                    addProperty("strength", strength)
                    addProperty("color_correct", true)
                })
            }
            val mask = frame.mask.requestBitmap()
            try { p.addProperty("mask", mask.encoded()) } finally { mask.recycle() }
        }
        val max = enhance && amount == EnhanceScale.MAX
        val input = if (max) frame.originalSize else SrSize(o.width, o.height)
        if (enhance) {
            p.addProperty("width", input.width)
            p.addProperty("height", input.height)
            p.addProperty("params_version", 4)
            p.addProperty("add_original_image", true)
            p.addProperty("color_correct", false)
            p.addProperty("sm", false)
            p.addProperty("sm_dyn", false)
            p.addProperty("extra_noise_seed", o.seed.toBigInteger() - BigInteger.ONE)
            if (max) p.addProperty("upscaled_enhance", true)
            if (o.v5) p.getAsJsonObject("v4_negative_prompt").addProperty("legacy_uc", false)
            if (!max && (o.v45 || o.v5)) {
                val hint = enhanceHint(data["input"].asString)
                data.addProperty("input", hint)
                p.getAsJsonObject("v4_prompt").getAsJsonObject("caption").addProperty("base_caption", hint)
            }
        }
        val image = if (enhance) Bitmap.createScaledBitmap(frame.image, input.width, input.height, true)
            else frame.composite()
        try { p.addProperty("image", image.encoded()) } finally { if (image !== frame.image) image.recycle() }
        return data
    }
}
