package com.sonneto.naitoolandroid

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.*
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream
import kotlin.math.roundToInt

private const val TEXT_LIMIT = 2 * 1024 * 1024
private fun InputStream.limitedText(): String = use { input ->
    val out = ByteArrayOutputStream()
    val block = ByteArray(8192)
    while (true) {
        val n = input.read(block)
        if (n < 0) break
        require(out.size() + n <= TEXT_LIMIT)
        out.write(block, 0, n)
    }
    out.toString("UTF-8")
}

private fun textChunk(type: String, data: ByteArray): Pair<String,String>? {
    val input = data.inputStream()
    fun field(): String = buildString {
        while (true) {
            val ch = input.read()
            if (ch == 0) break
            require(ch > 0 && length < 1024)
            append(ch.toChar())
        }
    }
    val key = field()
    if (key !in listOf("Comment","Description","Source","Software","parameters")) return null
    val compressed = when (type) {
        "iTXt" -> {
            val flag = input.read()
            require(flag in 0..1 && input.read() == 0)
            field()
            field()
            flag == 1
        }
        "zTXt" -> { require(input.read() == 0); true }
        else -> false
    }
    return key to if (compressed) InflaterInputStream(input).limitedText() else {
        val bytes = input.readBytes()
        val text = bytes.toString(Charsets.UTF_8)
        if ('\uFFFD' in text && type=="tEXt") bytes.toString(Charsets.ISO_8859_1) else text
    }
}

internal fun pngFields(file: File): Map<String,String> {
    val fields = mutableMapOf<String,String>()
    DataInputStream(file.inputStream().buffered()).use { stream ->
        if (stream.readLong() != 0x89504e470d0a1a0aUL.toLong()) return fields
        var budget = TEXT_LIMIT * 2
        repeat(8192) {
            val size = stream.readInt()
            val raw = ByteArray(4).also { stream.readFully(it) }
            val type = raw.toString(Charsets.US_ASCII)
            if (type == "IEND" || size < 0 || size > file.length()) return fields
            if (type in listOf("iTXt","zTXt","tEXt") && size in 1..budget) {
                val bytes = ByteArray(size).also { stream.readFully(it) }
                val crc = CRC32().apply { update(raw); update(bytes) }
                if (stream.readInt() == crc.value.toInt()) {
                    val result = runCatching { textChunk(type, bytes) }.getOrNull()
                    if (result != null) fields[result.first] = result.second
                    budget -= maxOf(size,result?.second?.length ?: 0)
                }
            } else if (stream.skipBytes(size + 4) != size + 4) return fields
        }
    }
    return fields
}

// NovelAI writes the low alpha bit in column-major order, most significant bit first.
private fun hiddenHeader(pixelCount: Int,bit: (Int) -> Int): Pair<Int,Boolean>? {
    if (pixelCount < 152) return null
    var offset = 0
    fun byte(): Byte {
        var n = 0
        repeat(8) { n = (n shl 1) or (bit(offset++) and 1) }
        return n.toByte()
    }
    val magic = ByteArray(15) { byte() }.toString(Charsets.US_ASCII)
    if (magic != "stealth_pngcomp" && magic != "stealth_pnginfo") return null
    val count = DataInputStream(ByteArray(4) { byte() }.inputStream()).readInt()
    if (count !in 8..(pixelCount-offset) || count % 8 != 0) return null
    return count to magic.endsWith("comp")
}

internal fun clearHiddenParameters(bitmap: android.graphics.Bitmap) {
    if (!bitmap.hasAlpha()) return
    val h = bitmap.height
    val (count,_) = hiddenHeader(bitmap.width*h) { i -> bitmap.getPixel(i/h,i%h) ushr 24 } ?: return
    val column = IntArray(h)
    var left = count+152
    var x = 0
    while (left>0) {
        val n=minOf(h,left)
        bitmap.getPixels(column,0,1,x,0,1,n)
        for (i in 0 until n) {
            val pixel=column[i]
            // Restore nearly opaque pixels to opaque, preserve transparent backgrounds.
            column[i]=if (pixel ushr 24 >= 254) pixel or 0x01000000 else pixel and 0xfeffffff.toInt()
        }
        bitmap.setPixels(column,0,1,x++,0,1,n)
        left-=n
    }
}

internal fun stealthFields(pixelCount: Int, bit: (Int) -> Int): Map<String,String> {
    val (count,compressed) = hiddenHeader(pixelCount,bit) ?: return emptyMap()
    if (count > TEXT_LIMIT*8) return emptyMap()
    var offset=152
    val bytes = ByteArray(count / 8) {
        var n=0
        repeat(8) { n=(n shl 1) or (bit(offset++) and 1) }
        n.toByte()
    }.inputStream()
    val text = (if (compressed) GZIPInputStream(bytes) else bytes).limitedText()
    val obj = JsonParser.parseString(text).asJsonObject
    return if (obj.has("Comment")) obj.entrySet().associate { (k,v) ->
        k to if (v.isJsonPrimitive) v.asString else v.toString()
    } else mapOf("Comment" to text)
}

private fun JsonObject.obj(key: String) = get(key)?.takeIf { it.isJsonObject }?.asJsonObject
private fun JsonObject.text(vararg keys: String): String? =
    keys.firstNotNullOfOrNull { get(it)?.takeIf { value -> value.isJsonPrimitive }?.asString }
private fun JsonObject.flag(vararg keys: String) = text(*keys)?.toBooleanStrictOrNull()
private fun JsonObject.num(key: String) = text(key)?.toDoubleOrNull()?.takeIf { it.isFinite() }
private fun JsonObject.objects(key: String) = get(key)?.takeIf { it.isJsonArray }?.asJsonArray
    ?.take(23)?.map { if (it.isJsonObject) it.asJsonObject else JsonObject() }.orEmpty()

private fun modelId(raw: String?): String? {
    val name = raw?.lowercase()?.trim()?.removeSuffix("-inpainting") ?: return null
    if (name in models) return name
    if (name == "nai-diffusion-4-curated") return models[5]
    val parts = Regex("""^(?:novelai|nai) diffusion (?:anime |furry )?v(4\.5|[345])\b""").find(name) ?: return null
    val version = parts.groupValues[1].replace('.','-')
    if (version == "3") return if ("furry" in name) models[7] else models[6]
    val kind = if ("curated" in name) "curated" else "full"
    return models.find { it.startsWith("nai-diffusion-$version-$kind") }
}

internal enum class Part(val title: String) {
    POS("正面提示词"), NEG("负面提示词"), ROLES("角色与位置"), MODEL("模型"),
    SIZE("尺寸"), SEED("种子"), SETTINGS("高级参数")
}

internal class NaiData private constructor(
    private val p: JsonObject, val raw: String, val source: String?, val model: String?,
    val positive: String?, val negative: String?
) {
    companion object {
        fun read(fields: Map<String,String>): NaiData? = try {
            parse(fields)
        } catch (_: Exception) { null } catch (_: StackOverflowError) { null }

        private fun parse(fields: Map<String,String>): NaiData? {
            val raw = fields["Comment"] ?: return null
            val root = JsonParser.parseString(raw).asJsonObject
            val p = root.obj("parameters") ?: root
            val source = fields["Source"] ?: root.text("Source","source")
            val model = modelId(root.text("model","model_name","Model")) ?: modelId(source)
            val signed = model != null || fields["Software"]?.startsWith("NovelAI",true) == true ||
                source?.startsWith("NovelAI Diffusion",true) == true
            val schema = p.obj("v4_prompt")?.obj("caption") != null ||
                (p.has("uc") && p.has("prompt") && p.has("seed") && p.has("sampler") && p.has("steps"))
            if (!signed && !schema) return null
            val pos = p.text("prompt") ?: p.obj("v4_prompt")?.obj("caption")?.text("base_caption")
                ?: root.text("input") ?: fields["Description"]
            val neg = p.text("uc","negative_prompt") ?: p.obj("v4_negative_prompt")?.obj("caption")?.text("base_caption")
            if (pos == null && neg == null && p.obj("actual_prompts")==null) return null
            return NaiData(p,raw,source,model,pos,neg)
        }
    }
    private val v4 = p.obj("v4_prompt")
    private val actual = p.obj("actual_prompts")
    private fun actualCaption(key: String) = actual?.obj(key)?.let { it.obj("caption") ?: it }
    val actualPos = actual?.text("prompt") ?: actualCaption("prompt")?.text("base_caption")
    val actualNeg = actual?.text("negative_prompt") ?: actualCaption("negative_prompt")?.text("base_caption")
    val hasActual = actualPos != null || actualNeg != null || actualCaption("prompt")?.has("char_captions") == true
    val seed = p.text("seed")?.takeIf { it.matches(Regex("[0-9]{1,20}")) }
    val width = p.text("width")?.toIntOrNull()?.takeIf { it > 0 }
    val height = p.text("height")?.toIntOrNull()?.takeIf { it > 0 }
    val hasReferences = listOf("director_reference_images","reference_image_multiple","precise_references",
        "director_reference_descriptions","reference_image").any { p.has(it) && p[it].toString() !in listOf("[]","null") }
    val summary = listOfNotNull(p.text("steps")?.let { "$it 步" }, p.text("scale")?.let { "CFG $it" },
        p.text("cfg_rescale")?.let { "再缩放 $it" }, p.text("sampler"), p.text("noise_schedule"),
        if (variety()) "Variety+" else null).joinToString(" · ")
    private fun variety() = p.flag("variety","variety_plus") ?: ((p.num("skip_cfg_above_sigma") ?: 0.0) > 0)
    fun roles(useActual: Boolean): List<Role> {
        val pos = v4?.obj("caption")?.objects("char_captions").orEmpty()
        val neg = p.obj("v4_negative_prompt")?.obj("caption")?.objects("char_captions").orEmpty()
        val ap = if (useActual) actualCaption("prompt")?.objects("char_captions").orEmpty() else emptyList()
        val an = if (useActual) actualCaption("negative_prompt")?.objects("char_captions").orEmpty() else emptyList()
        return List(maxOf(pos.size,neg.size,ap.size,an.size)) { i ->
            val center = pos.getOrNull(i)?.objects("centers")?.firstOrNull()
            fun coordinate(key: String) = ((center?.num(key) ?: .5).coerceIn(0.0,1.0)*100).roundToInt()
            Role(ap.getOrNull(i)?.text("char_caption") ?: pos.getOrNull(i)?.text("char_caption").orEmpty(),
                an.getOrNull(i)?.text("char_caption") ?: neg.getOrNull(i)?.text("char_caption").orEmpty(),
                v4?.flag("use_coords") ?: p.flag("use_coords") ?: false, coordinate("x"),coordinate("y"))
        }
    }
    val parts = buildSet {
        if (positive!=null || actualPos!=null) add(Part.POS)
        if (negative!=null || actualNeg!=null) add(Part.NEG)
        if (roles(true).isNotEmpty() || roles(false).isNotEmpty()) add(Part.ROLES)
        if (model!=null) add(Part.MODEL)
        if (width!=null && height!=null) add(Part.SIZE)
        if (seed!=null) add(Part.SEED)
        if (summary.isNotEmpty() || p.has("quality_toggle") || p.has("straight_alpha")) add(Part.SETTINGS)
    }

    fun apply(base: Options, selection: Set<Part>, useActual: Boolean, append: Boolean): Options {
        var o = if (Part.MODEL in selection && model != null) base.withModel(model) else base
        var pos = if (useActual) actualPos ?: positive else positive ?: actualPos
        var neg = if (useActual) actualNeg ?: negative else negative ?: actualNeg
        if (Part.SIZE in selection && width != null && height != null) o = o.copy(width=snap(width),height=snap(height))
        if (Part.SEED in selection && seed != null) o = o.copy(seed=seed)
        if (Part.SETTINGS in selection) {
            val presets = promptTags[o.model].orEmpty()
            fun matches(text: String?, suffix: String) = !suffix.isBlank() && (text == suffix || text?.endsWith(", $suffix") == true)
            val q = presets.firstOrNull()?.takeIf { matches(pos,it) }
            val uc = (1..2).firstOrNull { presets.getOrNull(it)?.let { s -> matches(neg,s) } == true }
            if (q != null) pos = pos?.removeSuffix(q)?.removeSuffix(", ")
            if (uc != null) neg = neg?.removeSuffix(presets[uc])?.removeSuffix(", ")
            o = o.copy(steps=p.text("steps")?.toIntOrNull()?.takeIf { it in 1..50 } ?: o.steps,
                scale=p.num("scale")?.takeIf { it in 0.0..10.0 }?.let { (it*10).roundToInt() } ?: o.scale,
                rescale=p.num("cfg_rescale")?.takeIf { it in 0.0..1.0 }?.let { (it*100).roundToInt() } ?: o.rescale,
                sampler=p.text("sampler")?.takeIf { it in o.samplers } ?: o.sampler,
                schedule=p.text("noise_schedule")?.takeIf { it in schedules } ?: o.schedule,
                variety=variety(), sm=p.flag("sm") ?: false,
                quality=q!=null || p.flag("quality_toggle","qualityToggle")==true,
                uc=uc?.minus(1) ?: p.text("ucPreset","uc_preset")?.toIntOrNull()?.takeIf { it in 0..2 } ?: 2,
                transparent=p.flag("tag_hint_transparent_background") ?: o.transparent,
                straight=p.flag("straight_alpha") ?: o.straight)
        }
        if (source == "SD WebUI") {
            val syntax = if (o.v3) WeightSyntax.CLASSIC else WeightSyntax.NUMERIC
            pos = pos?.let { convertPromptWeights(it, WeightSyntax.SD, syntax) }
            neg = neg?.let { convertPromptWeights(it, WeightSyntax.SD, syntax) }
        }
        if (Part.POS in selection && pos!=null) o = o.copy(positive=pos, stylePrompt="")
        if (Part.NEG in selection && neg!=null) o = o.copy(negative=neg)
        if (Part.ROLES in selection) {
            val roles = (if (append) o.roles else emptyList()) + roles(useActual)
            require(roles.size <= o.maxRoles) { "当前模型最多支持 ${o.maxRoles} 个角色，请调整导入选项" }
            o = o.copy(roles=roles)
        }
        return o
    }
}
