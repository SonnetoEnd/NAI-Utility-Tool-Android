package com.sonneto.naitoolandroid

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.time.Instant
import java.util.UUID
import kotlin.math.roundToInt

internal data class PostParam(
    val label: String, val range: IntRange, val initial: Int, val divisor: Int = 1,
    val step: Int = 1, val choices: List<String> = emptyList()
)
private val centerX = PostParam("中心 X", 0..100, 50)
private val centerY = PostParam("中心 Y", 0..100, 50)
private val areaWidth = PostParam("区域宽度", 1..100, 30)
private val areaHeight = PostParam("区域高度", 1..100, 30)

// Keep the same type IDs and value order as Release132's effects preset JSON.
internal enum class PostKind(val title: String, vararg val params: PostParam) {
    BrightnessContrast("亮度 / 对比度", PostParam("亮度", -100..100, 0), PostParam("对比度", -100..100, 0)),
    SaturationVibrance("饱和度 / 自然饱和度", PostParam("饱和度", -100..100, 0), PostParam("自然饱和度", -100..100, 0)),
    Temperature("色温", PostParam("色温（冷 / 暖）", -100..100, 0), PostParam("色调（绿 / 紫）", -100..100, 0)),
    Glow("泛光", PostParam("泛光尺寸", 1..500, 24), PostParam("泛光阈值", 0..100, 55),
        PostParam("泛光强度", 0..200, 70), PostParam("泛光纵横比", 5..800, 100, 100),
        PostParam("泛光饱和度", -100..100, 0), PostParam("泛光倾斜", -90..90, 0)),
    RadialBlur("径向模糊", PostParam("强度", 0..100, 18), centerX, centerY,
        PostParam("算法", 0..2, 0, choices = listOf("放射", "旋转", "渐进"))),
    Vignette("暗角", PostParam("暗角强度", 0..100, 35), PostParam("羽化", 0..100, 55)),
    ChromaticAberration("镜头色散", PostParam("色散强度", -200..200, -30, 10),
        PostParam("色散色组", 0..3, 0, choices = listOf("光谱", "青 / 红", "绿 / 紫", "黄 / 蓝")),
        PostParam("采样次数", 3..16, 3)),
    Noise("杂色", PostParam("单色杂色", 0..100, 0), PostParam("彩色杂色", 0..100, 0)),
    Gamma("Gamma", PostParam("Gamma", 20..300, 100, 100, 5)),
    Pixelate("像素化", PostParam("像素粒度", 1..64, 8), centerX, centerY, areaWidth, areaHeight),
    SolidBlock("实色遮挡", centerX, centerY, areaWidth, areaHeight),
    Scanline("扫描线", PostParam("线宽", 5..100, 20, 10), PostParam("间距", 5..200, 40, 10),
        PostParam("柔和度", 0..100, 30), PostParam("旋转角度", -90..90, 0), PostParam("透明度", 0..100, 50)),
    JpegLoss("JPEG 损耗", PostParam("JPEG 损耗", 0..100, 35), PostParam("迭代次数", 1..24, 3),
        PostParam("块大小", 4..24, 8), PostParam("色度渗色", 0..100, 45))
}

internal fun postColor(hex: String): Int? {
    val raw = hex.trim().removePrefix("#")
    if (raw.length !in listOf(6, 8) || raw.any { it.digitToIntOrNull(16) == null }) return null
    return (if (raw.length == 6) "ff$raw" else raw).toLongOrNull(16)?.toInt()
}

internal data class PostEffect(
    val kind: PostKind,
    val values: List<Int> = kind.params.map { it.initial },
    val color: String = "#000000"
) {
    init {
        require(values.size == kind.params.size && kind.params.indices.all { values[it] in kind.params[it].range })
        require(postColor(color) != null)
    }
    fun with(index: Int, value: Int) = copy(values = values.toMutableList().apply {
        set(index, value.coerceIn(kind.params[index].range))
    })
    operator fun get(i: Int) = values[i].toFloat() / kind.params[i].divisor
    val centerIndex get() = when (kind) {
        PostKind.SolidBlock -> 0
        PostKind.Pixelate, PostKind.RadialBlur -> 1
        else -> -1
    }
    val region get() = kind == PostKind.Pixelate || kind == PostKind.SolidBlock
    fun reposition(x: Int, y: Int): PostEffect {
        if (centerIndex < 0) return this
        return with(centerIndex, x).with(centerIndex + 1, y)
    }
}

internal data class PostPreset(val name: String, val effects: List<PostEffect>) {
    init {
        require(name.isNotBlank() && name.length <= 100 && name.none { it.isISOControl() }) { "请输入 1–100 字的预设名" }
        require(effects.isNotEmpty() && effects.size <= 128) { "预设需要 1–128 个效果" }
    }
    fun encode(): String {
        val chain = JsonArray()
        for (effect in effects) chain.add(JsonObject().apply {
            addProperty("Id", UUID.randomUUID().toString())
            addProperty("Type", effect.kind.ordinal)
            for (i in 0..5) addProperty("Value${i + 1}",
                if (i in effect.values.indices) effect.values[i].toDouble() / effect.kind.params[i].divisor else 0.0)
            addProperty("TextValue", if (effect.kind == PostKind.SolidBlock) effect.color else "")
        })
        return JsonObject().apply {
            addProperty("Name", name)
            addProperty("SavedAt", Instant.now().toString())
            add("Effects", chain)
        }.toString()
    }

    companion object {
        fun decode(raw: String): PostPreset {
            val data = JsonParser.parseString(raw.removePrefix("\uFEFF")).asJsonObject
            val array = data.getAsJsonArray("Effects")
            require(array.size() in 1..128)
            val effects = array.map { item ->
                val row = item.asJsonObject
                val type = row["Type"].asString
                val kind = type.toIntOrNull()?.let { PostKind.entries.getOrNull(it) }
                    ?: PostKind.entries.firstOrNull { it.name.equals(type, true) }
                    ?: throw IllegalArgumentException("无法识别预设中的效果")
                val fields = kind.params.mapIndexed { i, p ->
                    val number = row["Value${i + 1}"]?.asDouble ?: return@mapIndexed p.initial
                    require(number.isFinite())
                    val value = (number * p.divisor).roundToInt()
                    // Older desktop presets store zero for newly added nonzero controls.
                    if (value == 0 && 0 !in p.range) p.initial else value.coerceIn(p.range)
                }
                val color = if (kind == PostKind.SolidBlock) row["TextValue"]?.asString?.ifBlank { null } else null
                PostEffect(kind, fields, color ?: "#000000")
            }
            return PostPreset(data["Name"].asString.trim(), effects)
        }
    }
}
