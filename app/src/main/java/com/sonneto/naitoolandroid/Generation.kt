package com.sonneto.naitoolandroid

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlin.math.ceil
import kotlin.math.round
import kotlin.random.Random

val json = GsonBuilder().disableHtmlEscaping().serializeNulls().create()
val models = listOf("5-full", "5-curated", "4-5-full", "4-5-curated", "4-full",
    "4-curated-preview", "3", "furry-3").map { "nai-diffusion-$it" }
val schedules = listOf("native", "karras", "exponential", "polyexponential")
val negativeModes = listOf("全面", "轻度", "无")
val refTypes = listOf("角色与风格", "角色", "风格", "服装")
val sizes = linkedMapOf(
    "标准" to listOf(832 to 1216, 1216 to 832, 1024 to 1024),
    "大图" to listOf(1024 to 1536, 1536 to 1024, 1472 to 1472),
    "壁纸" to listOf(1088 to 1920, 1920 to 1088),
    "小图" to listOf(512 to 768, 768 to 512, 640 to 640)
)
fun snap(n: Int) = round(n.coerceIn(64, 2048) / 64.0).toInt() * 64
fun randomSeed() = Random.nextInt(1, Int.MAX_VALUE).toString()

data class Role(val positive: String = "", val negative: String = "", val custom: Boolean = false,
                val x: Int = 50, val y: Int = 50, val enabled: Boolean = true)
data class Reference(val file: String, val type: Int = 0, val strength: Int = 100,
                     val fidelity: Int = 0, val sameOutfit: Boolean = true, val enabled: Boolean = true,
                     val v45Strength: Int = 100) {
    fun strengthFor(v5: Boolean) = if (v5) strength.coerceIn(0, 500) else v45Strength.coerceIn(0, 100)
    fun caption(v5: Boolean) = when (type) {
        0 -> if (v5 && !sameOutfit) "character&style_anyoutfit" else "character&style"
        1 -> if (v5 && sameOutfit) "character_mainoutfit" else "character"
        2 -> "style"
        else -> "costume"
    }
}
data class Options(
    val model: String = models.first(), val positive: String = "", val negative: String = "",
    val width: Int = 832, val height: Int = 1216, val seed: String = "0",
    val variety: Boolean = false, val steps: Int = 28, val scale: Int = 30, val rescale: Int = 0,
    val quality: Boolean = true, val uc: Int = 0, val sampler: String = "k_euler_ancestral",
    val schedule: String = "karras", val transparent: Boolean = true, val straight: Boolean = false,
    val sm: Boolean = false, val roles: List<Role> = emptyList(), val refs: List<Reference> = emptyList(),
    val stylePrompt: String = ""
) {
    val v5 get() = model in models.take(2)
    val v45 get() = model in models.slice(2..3)
    val v3 get() = model.endsWith("-3")
    val maxRoles get() = when { v3 -> 0; v5 -> 22; else -> 6 }
    val activeRoles get() = roles.filter { it.enabled && !v3 }
    val activeRefs get() = refs.filter { it.enabled && (v5 || (v45 && it.type != 3)) }
    val samplers get() = listOf("k_euler_ancestral", "k_euler", "k_dpmpp_2m", "k_dpmpp_sde",
        "k_dpmpp_2s_ancestral", "k_dpm_2") + if (v3) listOf("k_dpm_fast", "ddim_v3") else listOf("k_dpmpp_2m_sde")
    fun withModel(name: String): Options {
        val next = copy(model = name)
        return if (sampler in next.samplers) next else next.copy(sampler = next.samplers.first())
    }
    fun resolved() = copy(seed = seed.toBigIntegerOrNull()?.takeUnless { it.signum() == 0 }?.toString() ?: randomSeed())
    val baseCost: Int get() = baseCostAt(1.0)
    fun baseCostAt(strength: Double): Int {
        val base = ceil(width * height * (2.951823174884865e-6 + 5.753298233447344e-7 * steps))
        val factor = when { v5 -> 1.5; v3 && sm -> 1.2; else -> 1.0 }
        return ceil(base * factor * strength.coerceIn(0.0, 1.0)).toInt().coerceAtLeast(2)
    }
    fun validate(strength: Double = 1.0, enhance: Boolean = false) {
        if (enhance) require(width > 0 && height > 0 && width.toLong() * height <= 3145728) { "增强尺寸超过 3,145,728 像素" }
        else require(width == snap(width) && height == snap(height)) { "宽高须为 64 的倍数" }
        require(strength in 0.0..1.0) { "请检查重绘强度" }
        require(steps in 1..50 && scale in 0..100 && rescale in 0..100 && uc in 0..2) { "请检查高级参数" }
        require(model in models && sampler in samplers && schedule in schedules) { "模型或采样设置不兼容" }
        require(activeRoles.size <= maxRoles) { "当前模型最多支持 $maxRoles 个角色，请停用多余角色" }
        require(activeRefs.size <= 16) { "最多支持 16 张精确参考图" }
        require(baseCostAt(strength) <= 140) { "基础消耗超过 140 点，请降低尺寸或步数" }
    }
}

data class Balance(val points: Long?, val percent: Int?, val tier: Int = 0,
                   val active: Boolean = true, val expires: Long? = null,
                   val nextPercent: Long? = null, val overdrawn: Boolean = false) {
    val opus get() = active && tier >= 3 && (expires == null || expires > System.currentTimeMillis())
    val recoveryMinutes get() = if (percent != null && nextPercent != null && percent < 100)
        ((100 - percent) * nextPercent.coerceAtLeast(0) + 59) / 60 else null
    fun cost(o: Options, strength: Double = 1.0, extra: Int = 0): Int {
        val free = opus && o.steps <= 28 && o.width * o.height <= 1048576 && !(o.v5 && overdrawn)
        return (if (free) 0 else o.baseCostAt(strength)) + o.activeRefs.size * 5 + extra
    }
    companion object {
        fun parse(body: String): Balance {
            val sub = JsonParser.parseString(body).asJsonObject.getAsJsonObject("subscription")
                ?: error("没有订阅数据")
            val credit = sub.get("trainingStepsLeft")
            val points = when {
                credit == null || credit.isJsonNull -> null
                credit.isJsonPrimitive -> credit.asLong
                else -> listOf("fixedTrainingStepsLeft", "purchasedTrainingSteps")
                    .mapNotNull { credit.asJsonObject.long(it) }.takeIf { it.isNotEmpty() }?.sum()
            }
            val usage = sub.get("usage")?.takeIf { it.isJsonObject }?.asJsonObject
            val percent = if (usage?.get("isNegative")?.toString() == "true") 0
                else usage?.long("percent")?.toInt()?.coerceAtLeast(0)
            val expiry = sub.long("expiresAt")?.let { if (it > 10_000_000_000L) it else it * 1000 }
            return Balance(points, percent, sub.long("tier")?.toInt() ?: 0,
                sub.get("active")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: true, expiry,
                usage?.long("timeUntilNextPercent"), usage?.get("isNegative")?.toString() == "true")
        }
        private fun JsonObject.long(key: String) = get(key)?.takeIf { it.isJsonPrimitive }?.asString?.toLongOrNull()
    }
}

private val roleCount = Regex("""\b1(girl|boy|other)\b""", RegexOption.IGNORE_CASE)

internal fun Options.cleanRoleTags() = copy(roles = roles.map {
    if (it.enabled) it.copy(positive = it.positive.replace(roleCount, "$1"),
        negative = it.negative.replace(roleCount, "$1")) else it
})

private fun String.merge(suffix: String): String = if (suffix.isBlank()) this else
    "$this,$suffix".split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }.joinToString(", ")

// Reference images are written separately so a batch of 16 never lives in memory as JSON.
fun Options.payload(strength: Double = 1.0, enhance: Boolean = false): JsonObject {
    validate(strength, enhance)
    val tags = promptTags[model]
    val prompt = positive.merge(if (quality) tags?.get(0).orEmpty() else "")
    val neg = negative.merge(tags?.getOrNull(uc + 1).orEmpty())
    val p = linkedMapOf<String, Any?>(
        "params_version" to 3, "width" to width, "height" to height, "scale" to scale / 10.0,
        "sampler" to sampler, "steps" to steps, "n_samples" to 1, "seed" to seed.toBigInteger(),
        "noise_schedule" to schedule, "uc" to neg, "negative_prompt" to neg, "ucPreset" to uc,
        "uc_preset" to uc, "cfg_rescale" to rescale / 100.0, "legacy" to false,
        "legacy_v3_extend" to false, "dynamic_thresholding" to (rescale > 0),
        "skip_cfg_above_sigma" to null, "qualityToggle" to quality, "quality_toggle" to quality
    )
    if (v5) {
        p["tag_hint_transparent_background"] = transparent
        p["straight_alpha"] = straight
        p["image_format"] = "png"
    }
    if (variety) p["variety"] = true
    if (sampler == "k_euler_ancestral" && schedule != "native") {
        p["deliberate_euler_ancestral_bug"] = false
        p["prefer_brownian"] = true
    }
    if (v3) {
        p["sm"] = sm
        p["sm_dyn"] = false
    } else {
        val roles = activeRoles
        val coords = roles.any { it.custom }
        fun caption(base: String, positive: Boolean) = mapOf("base_caption" to base,
            "char_captions" to roles.map {
                mapOf("char_caption" to if (positive) it.positive else it.negative,
                    "centers" to listOf(mapOf("x" to if (it.custom) it.x / 100.0 else 0.5,
                        "y" to if (it.custom) it.y / 100.0 else 0.5)))
            })
        p["use_coords"] = coords
        p["v4_prompt"] = mapOf("caption" to caption(prompt, true), "use_coords" to coords, "use_order" to true)
        p["v4_negative_prompt"] = mapOf("caption" to caption(neg, false), "use_coords" to coords,
            "use_order" to false, "legacy_uc" to !v45)
    }
    val images = activeRefs
    if (images.isNotEmpty()) {
        p["director_reference_strength_values"] = images.map { it.strengthFor(v5) / 100.0 }
        p["director_reference_secondary_strength_values"] = images.map { if (v5) 0.0 else (100 - it.fidelity) / 100.0 }
        p["director_reference_information_extracted"] = images.map { 1.0 }
        p["director_reference_descriptions"] = images.map {
            mapOf("caption" to mapOf("base_caption" to it.caption(v5), "char_captions" to emptyList<String>()), "legacy_uc" to false)
        }
    }
    return json.toJsonTree(mapOf("input" to prompt, "model" to model, "action" to "generate", "parameters" to p)).asJsonObject
}
