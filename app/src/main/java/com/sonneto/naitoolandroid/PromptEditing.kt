package com.sonneto.naitoolandroid

import java.math.BigDecimal
import kotlin.random.Random

enum class CleanRule(val label: String) {
    LOWER("转换为小写"), HALF("使用半角标点"), SPECIAL("移除【】符号"),
    UNDER("下划线转空格"), LINES("换行转逗号"), JUNK("去掉常用质量词和 artist: 前缀"),
    ASCII("移除非 ASCII 字符（含中文）"), WILD("保留 __通配符__")
}

// Keep normalization patterns out of the shared helpers used by the other editors.
private object PromptNormalizer {
    private val wildcard = Regex("__(.+?)__")
    private val slot = Regex("\\x01(\\d+)\\x01")
    private val junk = Regex("""\b(?:artist:|best quality|amazing quality|very aesthetic|absurdres)\b""", RegexOption.IGNORE_CASE)
    private val emptyWeight = Regex("""\[[\s_,，]*\]|\{[\s_,，]*\}|\([\s_,，]*\)|<[\s_,，]*>|(?:(?<!\d)-?\d+\.?\d*)?::[\s_,，]*::""")

    fun normalize(source: String, rules: Set<CleanRule>): String {
        val saved = mutableListOf<String>()
        var text = source.replace("\u0001", "")
        if (CleanRule.WILD in rules) {
            text = wildcard.replace(text) { match ->
                saved.add(match.value)
                "\u0001${saved.lastIndex}\u0001"
            }
        }
        if (CleanRule.LOWER in rules) text = text.lowercase()
        val half = CleanRule.HALF in rules
        text = if (half) text.replace('，', ',').replace('　', ' ').replace('（', '(')
            .replace('）', ')').replace('、', ',') else text.replace(',', '，').replace('(', '（').replace(')', '）')
        if (CleanRule.SPECIAL in rules) text = text.replace("【", "").replace("】", "")
        if (CleanRule.UNDER in rules) text = text.replace('_', ' ')
        if (CleanRule.LINES in rules) text = text.replace("\r\n", "\n").replace('\n', ',')
        if (CleanRule.JUNK in rules) text = junk.replace(text, "")
        if (CleanRule.ASCII in rules) text = text.filter { it.code < 128 || it == '，' }
        do {
            val before = text.length
            text = emptyWeight.replace(text, "")
        } while (before != text.length)
        val result = text.split(',', '，').asSequence().map { it.trim().replace("/", "") }
            .filter { it.isNotEmpty() }.distinct().joinToString(if (half) ", " else "，")
        return slot.replace(result) { saved[it.groupValues[1].toInt()] }
    }
}

fun normalizePrompt(source: String, rules: Set<CleanRule>) = PromptNormalizer.normalize(source, rules)

fun Options.mapPrompts(transform: (String) -> String) = copy(
    positive = transform(positive), negative = transform(negative), stylePrompt = transform(stylePrompt),
    roles = roles.map { it.copy(positive = transform(it.positive), negative = transform(it.negative)) }
)

fun Options.clearPrompts() = copy(positive = "", negative = "", stylePrompt = "", roles = emptyList(), refs = emptyList())
fun Options.resetParameters() = Options(width = width, height = height, positive = positive,
    negative = negative, stylePrompt = stylePrompt, roles = roles, refs = refs)

internal fun Options.combinePromptFields() = copy(
    positive = listOf(stylePrompt.trim(), positive.trim()).filter(String::isNotEmpty).joinToString(", "),
    stylePrompt = ""
)

internal fun <T> List<T>.movePromptItem(from: Int, to: Int): List<T> {
    if (from == to || from !in indices || to !in indices) return this
    return toMutableList().apply { add(to, removeAt(from)) }
}

data class Shortcut(val key: String = "", val text: String = "")

fun canonicalShortcuts(rows: List<Shortcut>) = rows.map { Shortcut(it.key.trim(), it.text.trim()) }
    .filter { it.key.isNotEmpty() && it.text.isNotEmpty() }
    .distinctBy { it.key.lowercase() }.sortedBy { it.key.lowercase() }

// Match the entire comma/newline-delimited tag once, without expanding nested aliases.
fun Options.expandShortcuts(rows: List<Shortcut>): Options {
    if (rows.isEmpty()) return this
    val dictionary = canonicalShortcuts(rows).associate { it.key.lowercase() to it.text }
    return mapPrompts { raw ->
        if (raw.isBlank()) raw else raw.split(',', '\r', '\n').map(String::trim).filter { it.isNotEmpty() }
            .joinToString(", ") { dictionary[it.lowercase()] ?: it }
    }
}

enum class StyleSource(val title: String, val label: String) {
    BUILTIN("随机风格提示词", "内置牌库"),
    CUSTOM("随机风格提示词（指定）", "指定画师")
}

data class StyleSettings(
    val count: Int = 3, val minimum: Int = 80, val weighted: Boolean = false,
    val low: Int = 50, val high: Int = 200, val artists: String = "", val negative: Boolean = false,
    val artistWeights: Map<String, ArtistWeight> = emptyMap()
) {
    val target get() = if (negative) "负面" else "正面"
}
data class ArtistWeight(val low: Int, val high: Int) {
    val label get() = if (low == high) weightText(low) else "${weightText(low)}–${weightText(high)}"
}
data class StyleTag(val frequency: Int, val tag: String)

private val artistSpaces = Regex("[_\\s]+")
fun String.artistKey() = replace(artistSpaces, " ").trim().lowercase()
fun artistDeck(text: String): List<StyleTag> = text.split(',', '，', '、', '\n', '\r')
    .map { it.replace(artistSpaces, " ").trim() }
    .filter { it.isNotEmpty() }
    .distinctBy { it.artistKey() }
    .map { StyleTag(0, it) }

// Store hundredths so either endpoint (including a fixed weight) is reachable.
fun parseWeight(text: String): Int? {
    val value = text.trim().replace('。', '.').replace(',', '.')
    if (!value.matches(Regex("-?(?:[0-9]+(?:\\.[0-9]{0,2})?|\\.[0-9]{1,2})"))) return null
    return runCatching { BigDecimal(value).movePointRight(2).intValueExact() }.getOrNull()
}
fun weightText(value: Int): String = BigDecimal.valueOf(value.toLong(), 2)
    .setScale(if (value % 10 == 0) 1 else 2).toPlainString()

// The bundled category-1 tags are sorted by frequency, descending.
fun List<StyleTag>.eligible(minimum: Int): Int {
    var start = 0
    var end = size
    while (start < end) {
        val mid = (start + end) / 2
        if (this[mid].frequency >= minimum) start = mid + 1 else end = mid
    }
    return start
}

fun List<StyleTag>.drawStyle(settings: StyleSettings, random: Random = Random.Default, previous: String? = null): String {
    val limit = eligible(settings.minimum)
    val indices = mutableListOf<Int>()
    repeat(minOf(limit, settings.count.coerceIn(1, 10))) {
        var index = random.nextInt(limit - it)
        for (used in indices.sorted()) if (index >= used) index++
        indices.add(index)
    }
    fun render(i: Int): String {
        val name = this[i].tag.replace('_', ' ')
        if (!settings.weighted) return name
        val range = settings.artistWeights[name.artistKey()]
        val low = range?.low ?: settings.low
        val high = range?.high ?: settings.high
        val weight = weightText(random.nextLong(low.toLong(), high + 1L).toInt())
        val safeName = if (name.removeSuffix(".").lastOrNull()?.isDigit() == true) "$name " else name
        return "$weight::$safeName::"
    }
    val cards = indices.map(::render)
    val result = cards.joinToString(", ")
    if (result != previous || limit < 2) return result
    // Even a two-card deck with fixed weights can give consecutive requests different prefixes.
    if (cards.size == limit) return (cards.drop(1) + cards.first()).joinToString(", ")
    val next = (indices.first() + 1..indices.first() + limit).first { it % limit !in indices }
    return (listOf(render(next % limit)) + cards.drop(1)).joinToString(", ")
}

fun Options.prependStyle(style: String, negativeTab: Boolean): Options {
    if (style.isBlank()) return this
    fun prefix(tail: String) = if (tail.isEmpty()) style else "$style, $tail"
    return if (negativeTab) copy(negative = prefix(negative)) else copy(positive = prefix(positive))
}

internal fun Options.insertSingleStyle(style: String, negativeTab: Boolean, split: Boolean): Options {
    if (!split || negativeTab) return prependStyle(style, negativeTab)
    return copy(stylePrompt = listOf(style, stylePrompt).filter { it.isNotBlank() }.joinToString(", "))
}

enum class Destination(val label: String) {
    REDRAW("发送到重绘"), POST("发送到后期"), UPSCALE("发送到超分")
}

// Bind a receiver for each destination when its page is implemented.
typealias ImageReceiver = (Record) -> Unit
