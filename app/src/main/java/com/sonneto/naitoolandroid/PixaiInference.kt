package com.sonneto.naitoolandroid

import android.graphics.*
import com.google.gson.JsonParser
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class PixaiTag(val name: String, val character: Boolean, val series: List<String>)
internal data class Prediction(val tag: PixaiTag, val score: Float)
internal data class TagFilter(val general: Int = 70, val character: Int = 90, val includeCharacters: Boolean = true,
                              val includeSeries: Boolean = false, val spaces: Boolean = true)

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

internal fun List<Prediction>.tags(filter: TagFilter): List<String> {
    val characters = filter { it.tag.character && it.score >= filter.character/100f }
    val names = buildList {
        if (filter.includeCharacters) addAll(characters.map { it.tag.name })
        if (filter.includeSeries) addAll(characters.flatMap { it.tag.series })
        addAll(this@tags.filter { !it.tag.character && it.score >= filter.general/100f }.map { it.tag.name })
    }
    return names.map { if (filter.spaces) it.replace('_',' ') else it }.distinct()
}

internal const val SIDE = 448
internal fun pixels(image: File): java.nio.FloatBuffer {
    val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(image)) { decoder,_,_ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        decoder.setTargetSize(SIDE,SIDE)
    }
    val rgb = IntArray(SIDE*SIDE)
    val result = Bitmap.createBitmap(SIDE,SIDE,Bitmap.Config.ARGB_8888)
    Canvas(result).apply { drawColor(Color.WHITE); drawBitmap(bmp,0f,0f,null) }
    result.getPixels(rgb,0,SIDE,0,0,SIDE,SIDE)
    bmp.recycle()
    result.recycle()
    val data = ByteBuffer.allocateDirect(3*rgb.size*4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    for (shift in intArrayOf(16,8,0)) for (v in rgb) data.put(((v ushr shift) and 255)/127.5f-1f)
    data.rewind()
    return data
}
