package com.sonneto.naitoolandroid

import android.graphics.BitmapFactory
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.util.Base64
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val MAX_EMBEDDED_REFERENCES = 16
private const val MAX_REFERENCE_JSON = 16 * 1024 * 1024
private data class EmbeddedReference(val bytes: ByteArray, val settings: Reference)

private fun JsonElement?.stringValue(): String? =
    this?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

private fun JsonElement?.decimalValue(): Double? =
    this?.takeIf { it.isJsonPrimitive }?.asString?.toDoubleOrNull()?.takeIf { it.isFinite() }

private fun JsonObject.refString(vararg keys: String) =
    keys.firstNotNullOfOrNull { get(it).stringValue()?.takeIf(String::isNotBlank) }

private fun JsonObject.refArray(vararg keys: String): JsonArray? =
    keys.firstNotNullOfOrNull { name -> get(name)?.takeIf { it.isJsonArray && it.asJsonArray.size() > 0 }?.asJsonArray }

private fun JsonArray?.entry(index: Int): JsonElement? =
    if (this != null && index in 0 until size()) get(index) else null

// Only inline image data is accepted. In particular no field from the JSON is
// ever used as a path, URI, content provider, output filename or network target.
private fun inlinePixels(value: String?): ByteArray? {
    val raw = value?.trim() ?: return null
    val data = if (raw.startsWith("data:", ignoreCase = true)) {
        val type = raw.substringBefore(',').lowercase()
        if (type !in setOf("data:image/png;base64", "data:image/jpeg;base64", "data:image/webp;base64")) return null
        raw.substringAfter(',', "")
    } else raw
    if (data.length !in 16..MAX_REFERENCE_JSON) return null
    val clean = if (data.any { it.isWhitespace() }) data.filterNot { it.isWhitespace() } else data
    if (!clean.startsWith("iVBORw0KGgo") && !clean.startsWith("/9j/") && !clean.startsWith("UklGR")) return null
    val bytes = try { Base64.getDecoder().decode(clean) } catch (_: IllegalArgumentException) { return null }
    val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, info)
    if (info.outMimeType !in listOf("image/png", "image/jpeg", "image/webp") || info.outWidth <= 0 ||
        info.outHeight <= 0 || info.outWidth.toLong() * info.outHeight > 24_000_000L) return null
    return bytes
}

private fun candidate(
    encoded: String?, caption: String?, preference: Boolean?, strength: Double, fidelity: Double
): EmbeddedReference? {
    val bytes = inlinePixels(encoded) ?: return null
    val tag = caption?.trim()?.lowercase()
    val type = when (tag) {
        "character", "character_mainoutfit" -> 1
        "style" -> 2
        "costume", "outfit" -> 3
        else -> 0
    }
    val defaultOutfit = if (type == 0) tag != "character&style_anyoutfit" else tag == "character_mainoutfit"
    val amount = (strength.coerceIn(0.0, 5.0) * 100).roundToInt()
    return EmbeddedReference(bytes, Reference(file = "", type = type, strength = amount, v45Strength = minOf(100, amount),
        fidelity = (fidelity.coerceIn(0.0, 1.0) * 100).roundToInt(), sameOutfit = type < 2 && (preference ?: defaultOutfit)))
}

private fun JsonObject.embeddedReferences(): Sequence<EmbeddedReference> = sequence {
    val images = refArray("director_reference_images")
    val strengths = refArray("director_reference_strength_values", "director_reference_strengths")
    val secondary = refArray("director_reference_secondary_strength_values", "director_reference_secondary_strengths")
    val descriptions = refArray("director_reference_descriptions")
    var matched = false
    if (images != null) for (i in 0 until minOf(images.size(), MAX_EMBEDDED_REFERENCES)) {
        val caption = descriptions.entry(i)?.takeIf { it.isJsonObject }?.asJsonObject?.get("caption")
            ?.takeIf { it.isJsonObject }?.asJsonObject?.refString("base_caption")
        val ref = candidate(images[i].stringValue(), caption, null,
            strengths.entry(i).decimalValue() ?: 1.0, 1.0 - (secondary.entry(i).decimalValue() ?: 0.0)) ?: continue
        matched = true
        yield(ref)
    }
    if (matched) return@sequence
    val records = refArray("precise_references")
    if (records != null) for (i in 0 until minOf(records.size(), MAX_EMBEDDED_REFERENCES)) {
        val row = records[i].takeIf { it.isJsonObject }?.asJsonObject ?: continue
        val preference = (row["preferSameOutfit"] ?: row["prefer_same_outfit"])
            ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean
        val ref = candidate(row.refString("imageBase64", "image", "reference_image"),
            row.refString("referenceType", "reference_type", "type", "description"), preference,
            row["strength"].decimalValue() ?: row["reference_strength"].decimalValue() ?: 1.0,
            row["fidelity"].decimalValue() ?: row["reference_fidelity"].decimalValue() ?: 0.0) ?: continue
        matched = true
        yield(ref)
    }
    if (matched) return@sequence
    // reference_image_multiple is also used by Vibe. Only the legacy precise
    // reference schema carries a corresponding type or fidelity array.
    val types = refArray("reference_type_multiple")
    val fidelity = refArray("reference_fidelity_multiple")
    if (types == null && fidelity == null) return@sequence
    val legacy = refArray("reference_image_multiple") ?: return@sequence
    val values = refArray("reference_strength_multiple")
    for (i in 0 until minOf(legacy.size(), MAX_EMBEDDED_REFERENCES)) {
        val ref = candidate(legacy[i].stringValue(), types.entry(i).stringValue(), null,
            minOf(1.0, values.entry(i).decimalValue() ?: 1.0), fidelity.entry(i).decimalValue() ?: 0.0) ?: continue
        yield(ref)
    }
}

private fun Inspected.embeddedReferences(): Sequence<EmbeddedReference> {
    val raw = info?.raw ?: comment ?: return emptySequence()
    if (raw.length > MAX_REFERENCE_JSON || "reference" !in raw) return emptySequence()
    val root = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull() ?: return emptySequence()
    val params = root["parameters"]?.takeIf { it.isJsonObject }?.asJsonObject
    return params?.embeddedReferences()?.ifEmpty { root.embeddedReferences() } ?: root.embeddedReferences()
}

internal fun canRestoreReferences(image: Inspected): Boolean = try {
    image.embeddedReferences().any()
} catch (_: Exception) {
    false
} catch (_: OutOfMemoryError) {
    false
}

internal suspend fun restoreReferences(image: Inspected, library: Library): List<Reference> {
    val created = mutableListOf<File>()
    try {
        return withContext(Dispatchers.IO) {
            val restored = mutableListOf<Reference>()
            for (embedded in image.embeddedReferences()) {
                currentCoroutineContext().ensureActive()
                // Verify an actual decode before changing the workspace. Bounds
                // alone can also be read from a truncated image header.
                val probe = BitmapFactory.decodeByteArray(embedded.bytes, 0, embedded.bytes.size,
                    BitmapFactory.Options().apply { inSampleSize = 8 }) ?: continue
                probe.recycle()
                val ref = embedded.settings.copy(file = UUID.randomUUID().toString())
                val target = library.source(ref)
                check(target.createNewFile()) { "无法创建精确参考文件" }
                created += target
                target.writeBytes(embedded.bytes)
                restored += ref
            }
            restored
        }
    } catch (e: Throwable) {
        created.forEach { it.delete() }
        throw e
    }
}
