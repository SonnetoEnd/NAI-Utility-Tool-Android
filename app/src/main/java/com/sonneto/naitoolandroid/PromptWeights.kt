package com.sonneto.naitoolandroid

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt

internal enum class WeightSyntax(val label: String) {
    SD("SD-WebUI"), CLASSIC("NAI 经典"), NUMERIC("NAI 4+ 数字")
}

internal val interactionPrefixes = listOf("source#", "target#", "mutual#")

internal fun insertInteraction(value: TextFieldValue, prefix: String): TextFieldValue {
    val range = value.selection
    return TextFieldValue(value.text.replaceRange(range.min, range.min, prefix),
        TextRange(range.start + prefix.length, range.end + prefix.length))
}

internal fun wrapWildcard(value: TextFieldValue): TextFieldValue {
    val range = value.selection
    val name = value.text.substring(range.min, range.max)
    return TextFieldValue(value.text.replaceRange(range.min, range.max, "__${name}__"),
        TextRange(range.min + 2, range.max + 2))
}

internal data class WeightRegion(
    val start: Int, val body: Int, val stop: Int, val end: Int, val weight: Double
)

private data class Opening(val start: Int, val body: Int, val close: Char, val factor: Double)
private val numberPrefix = Regex("""[+-]?(?:\d+(?:\.\d*)?|\.\d+)::""")

// Use a stack rather than recursive descent: pasted tags can have many nested
// brackets. Keep offsets in source coordinates for editing and highlighting.
internal fun weightRegions(
    text: String, format: WeightSyntax = WeightSyntax.NUMERIC, highlightIncomplete: Boolean = false
): List<WeightRegion> {
    val sd = format == WeightSyntax.SD
    val up = if (sd) '(' else '{'
    val step = if (sd) 1.1 else 1.05
    val stack = ArrayDeque<Opening>()
    val result = mutableListOf<WeightRegion>()
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        if (ch == '\\') {
            i += 2
            continue
        }
        val top = stack.lastOrNull()
        if (ch == up || ch == '[') {
            stack.addLast(Opening(i, i + 1, if (ch == '[') ']' else if (sd) ')' else '}',
                if (ch == '[') 1 / step else step))
        } else if (top != null && ch == top.close && (ch != ':' || text.getOrNull(i + 1) == ':')) {
            stack.removeLast()
            var stop = i
            var weight = top.factor
            if (sd) {
                var colon = i - 1
                while (colon >= top.body && (text[colon] in "0123456789+-.eE" || text[colon].isWhitespace())) colon--
                if (colon > top.body && text[colon] == ':') {
                    val explicit = text.substring(colon + 1, i).trim().toDoubleOrNull()
                    if (explicit != null && explicit.isFinite()) {
                        weight = explicit
                        stop = colon
                    }
                }
            }
            if (ch == ':') i++
            result += WeightRegion(top.start, top.body, stop, i + 1, weight)
        } else if (format == WeightSyntax.NUMERIC && top?.close != ':' && ch in "0123456789+-." &&
            (i == 0 || text[i - 1].isWhitespace() || text[i - 1] in ",，、{[(<:" )) {
            val prefix = numberPrefix.matchAt(text, i)
            if (prefix != null) {
                val weight = prefix.value.dropLast(2).toDoubleOrNull()
                if (weight != null && weight.isFinite()) {
                    val next = prefix.range.last + 1
                    stack.addLast(Opening(i, next, ':', weight))
                    i = next
                    continue
                }
            }
        }
        i++
    }
    if (highlightIncomplete) for (open in stack) {
        if (open.close == ':') result += WeightRegion(open.start, open.body, text.length, text.length, open.factor)
    }
    return result.sortedBy { it.start }
}

private fun weightNumber(weight: Double, decimals: Int = 3) =
    BigDecimal.valueOf(weight).setScale(decimals, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

private fun renderWeight(content: String, weight: Double, target: WeightSyntax): String {
    if (abs(weight - 1) < 0.0001 || content.isBlank() || !weight.isFinite()) return content
    val first = content.indexOfFirst { !it.isWhitespace() }
    val end = content.indexOfLast { !it.isWhitespace() } + 1
    val core = content.substring(first, end)
    val converted = when {
        target == WeightSyntax.SD -> {
            val number = weightNumber(weight)
            if (weight in 0.0..1.0) "[$core:$number]" else "($core:$number)"
        }
        target == WeightSyntax.CLASSIC && weight > 0 -> {
            val layers = (ln(weight) / ln(1.05)).roundToInt()
            if (layers > 0) "{".repeat(layers) + core + "}".repeat(layers)
            else "[".repeat(-layers) + core + "]".repeat(-layers)
        }
        else -> "${weightNumber(weight)}::$core::"
    }
    return content.replaceRange(first, end, converted)
}

internal fun convertPromptWeights(text: String, source: WeightSyntax, target: WeightSyntax): String {
    if (text.isBlank() || source == target) return text
    val regions = weightRegions(text, source)
    if (regions.isEmpty()) return text
    val result = StringBuilder()
    val part = StringBuilder()
    var factor = 1.0
    var previous = factor
    var cursor = 0
    val active = ArrayDeque<Pair<WeightRegion, Double>>()
    fun flush() {
        if (part.isNotEmpty()) result.append(renderWeight(part.toString(), previous, target))
        part.clear()
    }
    fun appendTo(end: Int) {
        if (cursor >= end) return
        if (abs(previous - factor) >= 0.0001) flush()
        part.append(text, cursor, end)
        previous = factor
    }
    fun closeUntil(index: Int) {
        while (active.isNotEmpty() && active.last().first.end <= index) {
            val (region, original) = active.removeLast()
            appendTo(region.stop)
            factor = original
            cursor = region.end
        }
    }
    for (region in regions) {
        closeUntil(region.start)
        appendTo(region.start)
        active.addLast(region to factor)
        factor *= region.weight
        if (!factor.isFinite()) return text
        cursor = region.body
    }
    closeUntil(text.length)
    appendTo(text.length)
    flush()
    return result.toString()
}

internal fun adjustPromptWeight(value: TextFieldValue, increase: Boolean, classic: Boolean): TextFieldValue {
    val text = value.text
    val range = value.selection
    if (text.isBlank()) return value
    val caret = range.min
    var start = range.min
    var end = range.max
    if (range.collapsed) {
        while (start > 0 && text[start - 1] !in ",，、\n\r") start--
        while (end < text.length && text[end] !in ",，、\n\r") end++
    }
    while (start < end && text[start].isWhitespace()) start++
    while (end > start && text[end - 1].isWhitespace()) end--
    val region = weightRegions(text).lastOrNull {
        if (range.collapsed) caret in it.start..it.end
        else (it.start == start && it.end == end) || (it.body == start && it.stop == end)
    }
    val prefix: String
    val suffix: String
    if (region != null) {
        start = region.start
        end = region.end
        val open = text[start]
        if (open != '{' && open != '[') {
            val number = weightNumber(region.weight + if (increase) 0.1 else -0.1, 1)
            if (number != "1") {
                val numberEnd = region.body - 2
                val offset = if (caret <= numberEnd) start + number.length
                    else caret + number.length - (numberEnd - start)
                return TextFieldValue(text.replaceRange(start, numberEnd, number), TextRange(offset))
            }
        }
        if ((open != '{' && open != '[') || (open == '{') != increase) {
            val body = text.substring(region.body, region.stop)
            return TextFieldValue(text.replaceRange(start, end, body),
                TextRange(start + (caret - region.body).coerceIn(0, body.length)))
        }
    }
    if (end <= start) return value
    if (classic || region != null) {
        prefix = if (increase) "{" else "["
        suffix = if (increase) "}" else "]"
    } else {
        prefix = if (increase) "1.1::" else "0.9::"
        suffix = "::"
    }
    return TextFieldValue(text.replaceRange(start, end, prefix + text.substring(start, end) + suffix),
        TextRange(caret.coerceIn(start, end) + prefix.length))
}
