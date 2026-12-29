package com.sonneto.naitoolandroid

import android.graphics.*
import androidx.annotation.Keep
import com.google.gson.JsonParser
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class PixaiTag(val name: String, val character: Boolean, val series: List<String>,
                             val category: Int = if (character) 4 else 0) {
    val rating get() = category == 9 || name.startsWith("rating:", true)
    val ratingName get() = if (name.startsWith("rating:", true)) name else "rating:$name"
}
internal data class Prediction(val tag: PixaiTag, val score: Float)
@Keep
internal data class TagFilter(val general: Int = 70, val character: Int = 90, val includeCharacters: Boolean = true,
                              val includeSeries: Boolean = false, val spaces: Boolean = true, val includeRating: Boolean = false)

// The file hash is pinned. Its CSV quotes names containing double quotes and JSON arrays of series.
internal fun parseTags(csv: String): List<PixaiTag> {
    fun unquote(s: String) = s.removeSurrounding("\"").replace("\"\"","\"")
    val tags = csv.lineSequence().drop(1).filter(String::isNotBlank).mapIndexed { index,line ->
        val row = line.split(',',limit=6)
        require(row.size == 6 && row[0].toInt()==index && row[3] in listOf("0","4"))
        val ips = if (row[5]=="[]") emptyList() else JsonParser.parseString(unquote(row[5])).asJsonArray.map { it.asString }
        PixaiTag(unquote(row[2]),row[3]=="4",ips)
    }.toList()
    require(tags.size == 13461)
    return tags
}

internal fun List<Prediction>.tags(filter: TagFilter): List<String> = selectTags(filter, Int.MAX_VALUE).first

// A broad threshold or an incompatible model can return thousands of tags. Bound the
// editable preview and clipboard before expanding every character's optional series list.
internal fun List<Prediction>.selectTags(filter: TagFilter, charLimit: Int): Pair<List<String>, Boolean> {
    val characters = filter { it.tag.character && !it.tag.rating && it.score >= filter.character/100f }
    val names = sequence {
        if (filter.includeRating) this@selectTags.filter { it.tag.rating }.maxByOrNull { it.score }?.let { yield(it.tag.ratingName) }
        if (filter.includeCharacters) for (entry in characters) yield(entry.tag.name)
        if (filter.includeSeries) for (entry in characters) yieldAll(entry.tag.series)
        for (entry in this@selectTags) if (entry.tag.category == 0 && !entry.tag.rating && entry.score >= filter.general/100f)
            yield(entry.tag.name)
    }
    val result = mutableListOf<String>()
    var remaining = charLimit
    for (name in names.map { if (filter.spaces) it.replace('_', ' ') else it }.distinctBy { it.lowercase() }) {
        remaining -= name.length + if (result.isEmpty()) 0 else 2
        if (remaining < 0) return result to true
        result.add(name)
    }
    return result to false
}

internal const val SIDE = 448
internal fun pixels(image: File, spec: TagInput = TagInput(SIDE, SIDE, false)): java.nio.FloatBuffer {
    val (width, height, nhwc) = spec
    val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(image)) { decoder,info,_ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        if (nhwc) {
            val ratio = minOf(width.toDouble() / info.size.width, height.toDouble() / info.size.height)
            decoder.setTargetSize(kotlin.math.round(info.size.width * ratio).toInt().coerceIn(1, width),
                kotlin.math.round(info.size.height * ratio).toInt().coerceIn(1, height))
        } else decoder.setTargetSize(width, height)
    }
    val rgb = IntArray(width * height)
    try {
        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val left = (width - bmp.width) / 2
            val top = (height - bmp.height) / 2
            Canvas(result).apply {
                drawColor(Color.WHITE)
                drawBitmap(bmp, null, Rect(left, top, left + bmp.width, top + bmp.height), null)
            }
            result.getPixels(rgb, 0, width, 0, 0, width, height)
        } finally { result.recycle() }
    } finally { bmp.recycle() }
    return tagPixels(rgb, nhwc)
}

internal fun tagPixels(rgb: IntArray, nhwc: Boolean): java.nio.FloatBuffer {
    val data = ByteBuffer.allocateDirect(3*rgb.size*4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    if (nhwc) {
        // WD14 expects interleaved, unnormalized BGR. PixAI-style models use planar RGB.
        for (v in rgb) data.put((v and 255).toFloat()).put(((v ushr 8) and 255).toFloat()).put(((v ushr 16) and 255).toFloat())
    } else for (shift in intArrayOf(16,8,0)) for (v in rgb) data.put(((v ushr shift) and 255)/127.5f-1f)
    data.rewind()
    return data
}
