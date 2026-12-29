package com.sonneto.naitoolandroid

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.JsonWriter
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import kotlin.math.roundToInt

internal val vibeModels = linkedMapOf(
    "nai-diffusion-4-5-full" to "v4-5full",
    "nai-diffusion-4-5-curated" to "v4-5curated",
    "nai-diffusion-4-full" to "v4full",
    "nai-diffusion-4-curated-preview" to "v4curated"
)

internal const val VIBE_DOCUMENT_LIMIT = 20 * 1024 * 1024
internal const val VIBE_IMAGE_LIMIT = 10 * 1024 * 1024
internal const val VIBE_ENCODING_LIMIT = 512 * 1024

internal fun InputStream.readVibeBytes(limit: Int): ByteArray {
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(16384)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        require(bytes.size() + count <= limit) { "文件过大，上限为 ${limit / 1024} KB" }
        bytes.write(buffer, 0, count)
    }
    require(bytes.size() > 0) { "文件为空" }
    return bytes.toByteArray()
}

internal fun ByteArray.vibeHash(): String {
    val digits = "0123456789abcdef"
    return buildString(64) {
        for (byte in MessageDigest.getInstance("SHA-256").digest(this@vibeHash)) {
            append(digits[(byte.toInt() ushr 4) and 15])
            append(digits[byte.toInt() and 15])
        }
    }
}

@androidx.annotation.Keep
internal data class VibeKey(val model: String, val extraction: Int) {
    init { require(model in vibeModels && extraction in 0..100) { "不支持该模型或信息提取量" } }
}

internal class VibeDocument(
    val encodings: Map<VibeKey, ByteArray>,
    val image: ByteArray? = null,
    val thumbnail: ByteArray? = null,
    val preferred: VibeKey? = null,
    val strength: Int = 60
)

private fun Bitmap.vibePng(): ByteArray = ByteArrayOutputStream().also {
    check(compress(Bitmap.CompressFormat.PNG, 100, it))
    require(it.size() <= VIBE_IMAGE_LIMIT) { "转换为 PNG 后超过 10 MB，请调整图片尺寸" }
}.toByteArray()

private fun normalizeVibeImage(data: ByteArray, previewOnly: Boolean): ByteArray {
    val image = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(data))) { decoder, info, _ ->
        val width = info.size.width
        val height = info.size.height
        require(width in 1..32768 && height in 1..32768 && width.toLong() * height <= 64_000_000) { "图片尺寸过大" }
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        val side = if (previewOnly) 240 else 2048
        if (maxOf(width, height) > side) {
            val scale = side.toDouble() / maxOf(width, height)
            decoder.setTargetSize((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
        }
    }
    return try { image.vibePng() } finally { image.recycle() }
}

private fun readEncoded(value: String?, limit: Int): ByteArray? {
    if (value.isNullOrBlank() || value.length > 4 * ((limit + 2) / 3)) return null
    return try {
        Base64.getDecoder().decode(value).takeIf { it.size in 1..limit }
    } catch (_: IllegalArgumentException) { null }
}

private fun embeddedImage(value: String?, preview: Boolean): ByteArray? {
    if (value.isNullOrBlank()) return null
    val body = if (value.startsWith("data:image/", true)) {
        if (!value.substringBefore(',').endsWith(";base64", true)) return null
        value.substringAfter(',')
    } else value
    val data = readEncoded(body, VIBE_IMAGE_LIMIT) ?: return null
    return try { normalizeVibeImage(data, preview) } catch (_: Exception) { null }
}

// Parse only the fields we consume. Never use an imported name, id, or slot label as a path.
private inline fun JsonReader.fields(max: Int = 64, read: (String) -> Unit) {
    if (peek() != JsonToken.BEGIN_OBJECT) { skipValue(); return }
    beginObject()
    var count = 0
    while (hasNext()) {
        require(++count <= max) { "Vibe 文件中的字段过多" }
        read(nextName())
    }
    endObject()
}

private fun JsonReader.textOrNull() = if (peek() == JsonToken.STRING) nextString() else { skipValue(); null }

private fun JsonReader.percent(): Int? {
    if (peek() != JsonToken.NUMBER) { skipValue(); return null }
    return nextDouble().takeIf { it in 0.0..1.0 }?.let { (it * 100).roundToInt() }
}

internal object VibeFile {
    private data class Slot(val group: String, val extraction: Int?, val bytes: ByteArray)

    fun picture(bytes: ByteArray) = VibeDocument(emptyMap(), image = normalizeVibeImage(bytes, false))

    fun preview(image: ByteArray) = normalizeVibeImage(image, true)

    fun parse(input: InputStream): VibeDocument {
        val bytes = input.readVibeBytes(VIBE_DOCUMENT_LIMIT)
        val reader = JsonReader(bytes.inputStream().bufferedReader()).apply { strictness = Strictness.STRICT }
        val slots = mutableListOf<Slot>()
        var model: String? = null
        var extraction: Int? = null
        var strength = 60
        var image: ByteArray? = null
        var thumbnail: ByteArray? = null
        var groupCount = 0
        var total = 0
        reader.use { r ->
            r.fields { field ->
                when (field) {
                    "importInfo" -> r.fields {
                        when (it) {
                            "model" -> model = r.textOrNull()?.takeIf { key -> key in vibeModels }
                            "information_extracted" -> extraction = r.percent()
                            "strength" -> strength = r.percent() ?: 60
                            else -> r.skipValue()
                        }
                    }
                    "encodings" -> r.fields(16) { group ->
                        groupCount++
                        r.fields {
                            var data: ByteArray? = null
                            var ie: Int? = null
                            r.fields { key ->
                                when (key) {
                                    "encoding" -> data = readEncoded(r.textOrNull(), VIBE_ENCODING_LIMIT)
                                    "params" -> r.fields { if (it == "information_extracted") ie = r.percent() else r.skipValue() }
                                    else -> r.skipValue()
                                }
                            }
                            data?.let {
                                total += it.size
                                require(slots.size < 64 && total <= 4 * 1024 * 1024) { "单份 Vibe 的编码过多或过大" }
                                slots.add(Slot(group, ie, it))
                            }
                        }
                    }
                    "image" -> image = embeddedImage(r.textOrNull(), false)
                    "thumbnail" -> thumbnail = embeddedImage(r.textOrNull(), true)
                    else -> r.skipValue()
                }
            }
            require(r.peek() == JsonToken.END_DOCUMENT) { "Vibe 文件含多余数据" }
        }
        val encodings = linkedMapOf<VibeKey, ByteArray>()
        for (slot in slots) {
            // Older NAITool exports put every model in v4full and used importInfo.model instead.
            val groupModel = vibeModels.entries.firstOrNull { it.value == slot.group }?.key ?: continue
            val target = if (groupCount == 1 && slot.group == "v4full") model ?: groupModel else groupModel
            val key = VibeKey(target, slot.extraction ?: extraction ?: continue)
            encodings.putIfAbsent(key, slot.bytes)
        }
        require(encodings.isNotEmpty()) { "未找到支持的 V4 或 V4.5 氛围编码" }
        val preferred = encodings.keys.firstOrNull { it.model == model && it.extraction == extraction }
            ?: encodings.keys.firstOrNull { it.model == model }
            ?: encodings.keys.firstOrNull { it.extraction == extraction } ?: encodings.keys.first()
        return VibeDocument(encodings, image, thumbnail, preferred, strength)
    }

    fun write(output: OutputStream, document: VibeDocument) {
        val primary = requireNotNull(document.preferred)
        require(primary in document.encodings && document.strength in 0..100)
        val encoder = Base64.getEncoder()
        JsonWriter(output.bufferedWriter()).use { w ->
            w.beginObject().name("identifier").value("novelai-vibe-transfer").name("version").value(1L)
                .name("type").value(if (document.image == null) "encoding" else "image")
            w.name("encodings").beginObject()
            for ((model, slots) in document.encodings.entries.groupBy { it.key.model }) {
                w.name(vibeModels.getValue(model)).beginObject()
                slots.forEachIndexed { index, (key, bytes) ->
                    require(bytes.size in 1..VIBE_ENCODING_LIMIT)
                    w.name(index.toString()).beginObject().name("encoding").value(encoder.encodeToString(bytes))
                    w.name("params").beginObject().name("information_extracted").value(key.extraction / 100.0)
                        .endObject().endObject()
                }
                w.endObject()
            }
            w.endObject().name("importInfo").beginObject().name("model").value(primary.model)
                .name("information_extracted").value(primary.extraction / 100.0)
                .name("strength").value(document.strength / 100.0).endObject()
            document.image?.let {
                val id = it.vibeHash()
                w.name("image").value(encoder.encodeToString(it)).name("id").value(id)
                    .name("name").value("${id.take(6)}-${id.takeLast(6)}")
            }
            document.thumbnail?.let { w.name("thumbnail").value("data:image/png;base64," + encoder.encodeToString(it)) }
            w.name("createdAt").value(System.currentTimeMillis()).endObject()
        }
    }
}
