package com.sonneto.naitoolandroid

import android.graphics.Bitmap
import com.google.gson.JsonParser
import java.io.*
import java.util.zip.CRC32
import kotlin.math.*

/** Import the subset of A1111's parameters that can be expressed without guessing a model. */
internal fun webUiData(raw: String): NaiData? {
    val input = raw.replace("\r\n", "\n").trim()
    val line = Regex("(?m)^Steps:\\s*\\d+\\s*,").findAll(input).lastOrNull() ?: return null
    val body = input.substring(0, line.range.first).trim()
    val fields = input.substring(line.range.first).lineSequence().first().split(Regex(",\\s*(?=[\\w .-]+:)"))
        .associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
    val tag = "\nNegative prompt:"
    val p = mutableMapOf<String,Any>("prompt" to body.substringBefore(tag).trim(),
        "uc" to body.substringAfter(tag, "").trim())
    fields["steps"]?.toIntOrNull()?.let { p["steps"] = it }
    fields["cfg scale"]?.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { p["scale"] = it }
    fields["seed"]?.takeIf { it.matches(Regex("[0-9]{1,20}")) }?.let { p["seed"] = it }
    fields["size"]?.let { size ->
        size.substringBefore('x').toIntOrNull()?.let { p["width"] = it }
        size.substringAfter('x', "").toIntOrNull()?.let { p["height"] = it }
    }
    val sampler = fields["sampler"].orEmpty().lowercase()
    p["sampler"] = when {
        sampler.startsWith("euler a") -> "k_euler_ancestral"
        sampler.startsWith("euler") -> "k_euler"
        sampler.startsWith("dpm++ 2m sde") -> "k_dpmpp_2m_sde"
        sampler.startsWith("dpm++ 2m") -> "k_dpmpp_2m"
        sampler.startsWith("dpm++ sde") -> "k_dpmpp_sde"
        else -> sampler
    }
    schedules.firstOrNull { (fields["schedule type"] ?: sampler).endsWith(it, true) }?.let { p["noise_schedule"] = it }
    return NaiData.read(mapOf("Comment" to json.toJson(p), "Source" to "SD WebUI"))
}

internal fun writePngComment(file: File, comment: String, output: OutputStream) {
    val payload = ("Comment\u0000\u0000\u0000\u0000\u0000" + comment).toByteArray()
    require(payload.size <= 2 * 1024 * 1024) { "元数据超过 2 MiB" }
    require(JsonParser.parseString(comment).isJsonObject) { "请输入 JSON 对象" }
    val out = DataOutputStream(output)
    val signature = 0x89504e470d0a1a0aUL.toLong()
    DataInputStream(file.inputStream().buffered()).use { src ->
        require(src.readLong() == signature) { "只支持 PNG" }
        out.writeLong(signature)
        var inserted = false
        val block = ByteArray(65536)
        repeat(8192) {
            val len = src.readInt()
            require(len >= 0 && len <= file.length())
            val type = ByteArray(4).also { src.readFully(it) }
            val name = String(type, Charsets.US_ASCII)
            if (!inserted && name == "IDAT") {
                val kind = "iTXt".toByteArray()
                out.writeInt(payload.size)
                out.write(kind)
                out.write(payload)
                out.writeInt(CRC32().apply { update(kind); update(payload) }.value.toInt())
                inserted = true
            }
            val head = ByteArray(min(len,8)).also { src.readFully(it) }
            val drop = name in listOf("iTXt","tEXt","zTXt") && head.contentEquals("Comment\u0000".toByteArray())
            if (!drop) { out.writeInt(len); out.write(type); out.write(head) }
            var left = len - head.size
            while (left > 0) {
                val n = min(left, block.size)
                src.readFully(block,0,n)
                if (!drop) out.write(block,0,n)
                left -= n
            }
            val check = src.readInt()
            if (!drop) out.writeInt(check)
            if (name == "IEND") {
                require(inserted)
                out.flush()
                return
            }
        }
        throw IOException("无效 PNG")
    }
}

// Same generalized Gilbert traversal and cyclic offset as the desktop image tool.
internal fun rearrangePixels(pixels: IntArray, width: Int, height: Int, restore: Boolean): IntArray {
    val n = pixels.size
    require(width > 0 && height > 0 && width.toLong() * height == n.toLong())
    val path = IntArray(n)
    var cursor = 0
    fun visit(x: Int, y: Int, ax: Int, ay: Int, bx: Int, by: Int) {
        val w = abs(ax + ay)
        val h = abs(bx + by)
        val ux = ax.sign
        val uy = ay.sign
        val vx = bx.sign
        val vy = by.sign
        if (h == 1 || w == 1) {
            val d = if (h == 1) ux + width * uy else vx + width * vy
            repeat(max(w,h)) { path[cursor++] = x + y * width + d * it }
            return
        }
        var a = ax shr 1
        var b = ay shr 1
        var c = bx shr 1
        var d = by shr 1
        if (2 * w > 3 * h) {
            if ((a + b) and 1 == 1 && w > 2) { a += ux; b += uy }
            visit(x,y,a,b,bx,by)
            visit(x+a,y+b,ax-a,ay-b,bx,by)
        } else {
            if ((c + d) and 1 == 1 && h > 2) { c += vx; d += vy }
            visit(x,y,c,d,a,b)
            visit(x+c,y+d,ax,ay,bx-c,by-d)
            visit(x+ax-ux+c-vx,y+ay-uy+d-vy,-c,-d,a-ax,b-ay)
        }
    }
    if (width >= height) visit(0,0,width,0,0,height) else visit(0,0,0,height,width,0)
    val offset = round((sqrt(5.0) - 1) * 0.5 * n).toInt()
    val shift = if (restore) n - offset else offset
    val result = IntArray(n)
    for (i in path.indices) result[path[(i+shift)%n]] = pixels[path[i]]
    return result
}

internal enum class ImageEdit(val title: String) {
    RAW("编辑原始 JSON"), CLEAN("清除元数据"), MIX("混淆图片"), RESTORE("还原图片")
}

internal fun exportEdit(image: Inspected, action: ImageEdit, comment: String, out: OutputStream) {
    if (action == ImageEdit.RAW) return writePngComment(image.file, comment, out)
    val pixels = image.width.toLong() * image.height
    require(pixels <= (if (action == ImageEdit.CLEAN) 24_000_000L else 8_000_000L)) { "图片过大，请先缩小图片" }
    val bmp = decodeSource(image.file, mutable = true)
    try {
        if (action == ImageEdit.CLEAN) clearHiddenParameters(bmp)
        else {
            val data = IntArray(pixels.toInt())
            bmp.getPixels(data, 0, bmp.width, 0, 0, bmp.width, bmp.height)
            bmp.setPixels(rearrangePixels(data,bmp.width,bmp.height,action == ImageEdit.RESTORE),
                0,bmp.width,0,0,bmp.width,bmp.height)
        }
        check(bmp.compress(Bitmap.CompressFormat.PNG,100,out))
    } finally { bmp.recycle() }
}
