package com.sonneto.naitoolandroid

import com.google.gson.JsonParser
import kotlin.math.exp

// Stay below Binder's result size limit even when several transactions are pending.
internal const val MAX_TAG_COUNT = 65_536

internal data class TagInput(val width: Int, val height: Int, val nhwc: Boolean) {
    init { require(width in 1..2048 && height in 1..2048) { "反推模型的输入尺寸超出范围" } }
    val shape get() = if (nhwc) longArrayOf(1, height.toLong(), width.toLong(), 3)
        else longArrayOf(1, 3, height.toLong(), width.toLong())

    companion object {
        fun resolve(shape: LongArray): TagInput {
            require(shape.size == 4 && shape[0] <= 1 && (shape[1] == 3L || shape[3] == 3L)) {
                "反推模型需要单张 RGB 图片输入，支持 NHWC 或 NCHW"
            }
            fun side(n: Long): Int {
                require(n <= 2048) { "反推模型的输入尺寸超出范围" }
                return if (n > 0) n.toInt() else SIDE
            }
            return if (shape[1] == 3L) TagInput(side(shape[3]), side(shape[2]), false)
                else TagInput(side(shape[2]), side(shape[1]), true)
        }
    }
}

internal fun predictionScores(scores: FloatArray, count: Int): FloatArray {
    require(count in 1..MAX_TAG_COUNT && count == scores.size) { "模型输出数量与标签表不一致" }
    require(scores.all { it.isFinite() }) { "模型输出包含无效数值" }
    if (scores.any { it !in 0f..1f }) {
        for (i in scores.indices) scores[i] = (1.0 / (1.0 + exp(-scores[i].toDouble()))).toFloat()
    }
    return scores
}

private fun csvFields(line: String): List<String> = buildList {
    require(line.length <= 16384) { "标签表单行过长" }
    var quoted = false
    val field = StringBuilder()
    var pos = 0
    while (pos < line.length) {
        val c = line[pos++]
        when {
            c == '"' && quoted && line.getOrNull(pos) == '"' -> { field.append('"'); pos++ }
            c == '"' -> quoted = !quoted
            c == ',' && !quoted -> { add(field.toString().trim()); field.clear() }
            else -> field.append(c)
        }
        require(size < 128) { "标签表列数过多" }
    }
    require(!quoted) { "标签表引号不匹配" }
    add(field.toString().trim())
}

internal fun parseOnnxTags(csv: String): List<PixaiTag> {
    val lines = csv.removePrefix("\uFEFF").lineSequence().filter { it.isNotBlank() }.iterator()
    require(lines.hasNext()) { "标签表为空" }
    val header = csvFields(lines.next()).map { it.lowercase() }
    fun column(vararg aliases: String) = header.indexOfFirst { it in aliases }
    val name = column("name", "tag", "tag_name")
    val category = column("category", "tag_category")
    val index = column("id", "index", "model_index", "output_index", "tag_index")
    val series = column("ips", "intellectual_properties", "intellectual_property", "copyrights", "copyright_tags")
    require(name >= 0 && category >= 0) { "标签表缺少 name 或 category 列" }
    val rows = mutableListOf<Pair<Int, PixaiTag>>()
    for (line in lines) {
        require(rows.size < MAX_TAG_COUNT) { "标签数量超过 $MAX_TAG_COUNT" }
        val fields = csvFields(line)
        val item = fields.getOrNull(name).orEmpty()
        val tagCategory = fields.getOrNull(category)?.toIntOrNull()
        require(item.length in 1..512 && tagCategory != null) { "标签表第 ${rows.size + 2} 行无效" }
        val number = if (index < 0) rows.size else requireNotNull(fields.getOrNull(index)?.toIntOrNull()) { "标签序号无效" }
        val ips = fields.getOrNull(series)?.takeIf { it.isNotEmpty() && it != "[]" }?.let { value ->
            runCatching {
                JsonParser.parseString(value).asJsonArray.mapNotNull {
                    if (it.isJsonPrimitive) it.asString.takeIf { name -> name.length in 1..512 } else null
                }.take(64)
            }.getOrNull()
        }.orEmpty()
        rows.add(number to PixaiTag(item, tagCategory == 4, ips, tagCategory))
    }
    require(rows.isNotEmpty()) { "标签表为空" }
    // Classic WD14 tag_id values are database IDs. Only a contiguous explicit model index
    // establishes tensor order. For non-contiguous indexes, Release132 uses CSV row order.
    val sorted = rows.sortedBy { it.first }
    val ordered = if (sorted.indices.all { sorted[it].first == it }) sorted else rows
    return ordered.map { it.second }
}
