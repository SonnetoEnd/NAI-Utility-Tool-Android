package com.sonneto.naitoolandroid

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64
import java.util.concurrent.TimeUnit

internal const val VIBE_ENCODE_COST = 2
private const val VIBE_ACTIVE_LIMIT = 16
private const val VIBE_INDEX_LIMIT = 2 * 1024 * 1024
private const val VIBE_PAYLOAD_LIMIT = 16 * 1024 * 1024
private val digestPattern = Regex("[0-9a-f]{64}")

@androidx.annotation.Keep
internal data class VibeAsset(
    val id: String,
    val name: String,
    val image: Boolean,
    val preview: Boolean,
    val slots: Map<VibeKey, String>,
    val extraction: Int,
    val strength: Int,
    val enabled: Boolean = false
) {
    init {
        require(id.matches(digestPattern) && slots.values.all { it.matches(digestPattern) })
        require(name.length <= 128 && extraction in 0..100 && strength in 0..100)
    }
    fun matches(model: String) = model in vibeModels && VibeKey(model, extraction) in slots
}

private fun File.readVerified(hash: String, limit: Int): ByteArray {
    val bytes = inputStream().use { it.readVibeBytes(limit) }
    require(bytes.vibeHash() == hash) { "氛围缓存已损坏，请重新导入" }
    return bytes
}

private fun File.writeVibe(bytes: ByteArray) {
    val temp = File.createTempFile("vibe-", ".tmp", parentFile)
    try {
        temp.outputStream().use { it.write(bytes); it.fd.sync() }
        Files.move(temp.toPath(), toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } finally { temp.delete() }
}

private fun vibeCost(model: String, count: Int) = if (model in vibeModels) (count - 4).coerceAtLeast(0) * 2 else 0

internal class VibePlan(private val model: String, private val sources: List<Source>) {
    internal class Source(val file: File, val hash: String, val strength: Int, val extraction: Int)
    val cost = vibeCost(model, sources.size)

    fun check(protection: Protection) {
        require(!protection.enabled || !protection.vibe || sources.size <= 4) { "额度保护已开启，最多可启用 4 份氛围迁移" }
    }

    // Only read the chosen version of each blob. Changes to the library during account selection
    // must not substitute a different image, model, or extraction level in a paid request.
    fun applyTo(root: JsonObject) {
        require(root["model"].asString == model) { "生成模型已更改，请重新生成" }
        val params = root.getAsJsonObject("parameters")
        require(!params.has("director_reference_descriptions")) { "不能同时使用精确参考与氛围迁移" }
        val images = JsonArray()
        val strengths = JsonArray()
        val extractions = JsonArray()
        val perItemLimit = if (model in vibeModels) VIBE_ENCODING_LIMIT else VIBE_IMAGE_LIMIT
        var remaining = VIBE_PAYLOAD_LIMIT
        for (source in sources) {
            require(source.file.isFile) { "氛围缓存不存在，请重新导入" }
            require(source.file.length() <= remaining) { "氛围数据合计超过 16 MB，请减少启用数量" }
            val bytes = source.file.readVerified(source.hash, perItemLimit)
            remaining -= bytes.size
            images.add(Base64.getEncoder().encodeToString(bytes))
            strengths.add(source.strength / 100.0)
            extractions.add(source.extraction / 100.0)
        }
        params.add("reference_image_multiple", images)
        params.add("reference_strength_multiple", strengths)
        params.add("reference_information_extracted_multiple", extractions)
    }
}

internal fun NovelApi.encodeVibe(token: String, image: ByteArray, key: VibeKey): ByteArray {
    require(image.size in 1..VIBE_IMAGE_LIMIT)
    val payload = json.toJson(mapOf("image" to Base64.getEncoder().encodeToString(image), "model" to key.model,
        "parameters" to mapOf("information_extracted" to key.extraction / 100.0)))
    val call = client.newCall(Request.Builder().url("$endpoint/ai/encode-vibe")
        .header("Authorization", "Bearer $token")
        .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType())).build())
    call.timeout().timeout(120, TimeUnit.SECONDS)
    return call.execute().use { response ->
        if (!response.isSuccessful) throw ApiFailure(response.code)
        val body = requireNotNull(response.body) { "编码响应为空" }
        val type = body.contentType()
        require(type?.type != "text" && type?.subtype != "json") { "服务未返回氛围编码" }
        body.byteStream().use { it.readVibeBytes(VIBE_ENCODING_LIMIT) }
    }
}

internal class VibeLibrary(app: Application, private val scope: CoroutineScope) {
    private val resolver = app.contentResolver
    private val folder = File(app.filesDir, "vibes")
    private val index = File(folder, "index.json")
    private val lock = Mutex()
    var items by mutableStateOf<List<VibeAsset>>(emptyList())
        private set
    var status by mutableStateOf("")
        private set
    var busy by mutableStateOf(false)
        private set
    var ready by mutableStateOf(false)
        private set
    val activeCount get() = items.count { it.enabled }

    init { perform("正在读取缓存") { reload(); "" } }

    // Use the application scope so dismissing a sheet never discards a purchased encoding.
    fun perform(label: String, task: suspend () -> String) {
        if (busy) return
        busy = true
        status = label
        scope.launch {
            try { status = task() }
            catch (e: CancellationException) { throw e }
            catch (_: OutOfMemoryError) { status = "可用内存不足，请缩小图片或分批导入" }
            catch (e: Exception) {
                status = when (e) {
                    is ApiFailure, is IllegalArgumentException -> e.message?.take(150) ?: "请检查输入"
                    is IOException -> "操作失败，请检查网络、文件格式和存储空间"
                    else -> "氛围操作失败，请检查文件与缓存"
                }
            } finally { busy = false }
        }
    }

    private fun source(id: String) = File(folder, "$id.png")
    private fun thumb(id: String) = File(folder, "$id-thumb.png")
    private fun encoded(id: String, hash: String) = File(folder, "$id-$hash.bin")
    fun thumbnail(item: VibeAsset) = if (item.preview) thumb(item.id) else null

    fun estimate(o: Options, randomize: Boolean = false): Int =
        if (randomize || o.activeRefs.isNotEmpty()) 0 else vibeCost(o.model, activeCount)

    fun prepare(o: Options, protection: Protection, randomize: Boolean = false): VibePlan? {
        val selected = items.filter { it.enabled }
        if (selected.isEmpty() || o.v5 || o.model !in models) return null
        require(o.activeRefs.isEmpty()) { "请先停用精确参考或氛围迁移，两者无法同时使用" }
        require(selected.size <= VIBE_ACTIVE_LIMIT) { "最多可启用 16 份氛围迁移" }
        val sources = selected.map { item ->
            if (o.v3) {
                require(item.image) { "V3 需要原图，${item.name} 只有编码" }
                VibePlan.Source(source(item.id), item.id, item.strength, item.extraction)
            } else {
                val hash = requireNotNull(item.slots[VibeKey(o.model, item.extraction)]) {
                    "${item.name} 缺少当前模型和提取量的编码，请在氛围迁移中选择已有编码或手动预编码"
                }
                VibePlan.Source(encoded(item.id, hash), hash, item.strength, item.extraction)
            }
        }
        // PC automation draws exactly one enabled item per iteration, with replacement and
        // independently of the image seed. Validate the entire pool before the first paid call.
        val used = if (randomize) listOf(sources.random()) else sources
        return VibePlan(o.model, used).also { it.check(protection) }
    }

    // Persist the library and its slider values, not the decision to upload a picture.
    // Relaunching the app always starts with all groups inactive.
    private fun persist(next: List<VibeAsset>) {
        require(ready && next.size <= 512) { "氛围缓存尚未就绪或已达 512 组上限" }
        val data = JsonArray()
        for (item in next) {
            val row = JsonObject()
            row.addProperty("id", item.id)
            row.addProperty("name", item.name)
            row.addProperty("ie", item.extraction)
            row.addProperty("strength", item.strength)
            val slots = JsonArray()
            for ((key, hash) in item.slots) {
                slots.add(JsonObject().apply {
                    addProperty("model", key.model)
                    addProperty("ie", key.extraction)
                    addProperty("hash", hash)
                })
            }
            row.add("slots", slots)
            data.add(row)
        }
        val bytes = data.toString().toByteArray()
        require(bytes.size <= VIBE_INDEX_LIMIT) { "缓存索引过大，请先删除不再使用的编码" }
        index.writeVibe(bytes)
        items = next
    }

    suspend fun reload() = lock.withLock {
        val snapshot = withContext(Dispatchers.IO) {
            check(folder.isDirectory || folder.mkdirs())
            val loaded = if (!index.exists()) emptyList() else {
                val text = index.inputStream().use { it.readVibeBytes(VIBE_INDEX_LIMIT).decodeToString(throwOnInvalidSequence = true) }
                val enabled = items.filter { it.enabled }.mapTo(mutableSetOf()) { it.id }
                JsonParser.parseString(text).asJsonArray.mapNotNull { row ->
                    val obj = row.asJsonObject
                    val id = obj["id"].asString
                    require(id.matches(digestPattern)) { "缓存标识无效" }
                    val slots = mutableMapOf<VibeKey, String>()
                    for (entry in obj.getAsJsonArray("slots")) {
                        val slot = entry.asJsonObject
                        val hash = slot["hash"].asString
                        require(hash.matches(digestPattern)) { "编码标识无效" }
                        if (encoded(id, hash).isFile)
                            slots[VibeKey(slot["model"].asString, slot["ie"].asInt)] = hash
                    }
                    val image = source(id).isFile
                    if (!image && slots.isEmpty()) null else VibeAsset(id, obj["name"].asString,
                        image, thumb(id).isFile, slots, obj["ie"].asInt, obj["strength"].asInt, id in enabled)
                }
            }
            require(loaded.size <= 512 && loaded.distinctBy { it.id }.size == loaded.size)
            loaded
        }
        items = snapshot
        ready = true
    }

    suspend fun importFile(uri: Uri, isVibe: Boolean, model: String): VibeAsset = withContext(Dispatchers.IO) {
        val name = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull().orEmpty()
        val document = requireNotNull(resolver.openInputStream(uri)) { "无法打开文件" }.use {
            if (isVibe) VibeFile.parse(it) else VibeFile.picture(it.readVibeBytes(VIBE_DOCUMENT_LIMIT))
        }
        add(name, document, model)
    }

    suspend fun add(name: String, document: VibeDocument, model: String): VibeAsset = withContext(Dispatchers.IO) {
        lock.withLock {
            require(ready && (document.image != null || document.encodings.isNotEmpty())) { "请先读取缓存并检查导入内容" }
            val id = document.image?.vibeHash() ?: document.encodings.entries
                .map { (key, bytes) -> "${key.model}:${key.extraction}:${bytes.vibeHash()}" }
                .sorted().joinToString().toByteArray().vibeHash()
            val previous = items.find { it.id == id }
            require(previous != null || items.size < 512) { "氛围缓存已达 512 组上限" }
            val label = name.substringAfterLast('/').substringAfterLast('\\').filterNot { it.isISOControl() }
                .trim().take(128).ifBlank { "氛围 ${id.take(8)}" }
            val slots = previous?.slots.orEmpty().toMutableMap()
            for ((key, bytes) in document.encodings) {
                require(bytes.size in 1..VIBE_ENCODING_LIMIT)
                val hash = bytes.vibeHash()
                require(key !in slots || slots[key] == hash) { "已有同模型、同提取量的不同编码，已保留现有编码" }
                slots[key] = hash
            }
            val preferred = document.preferred?.takeIf { it.model == model }
                ?: slots.keys.firstOrNull { it.model == model } ?: document.preferred
            val preview = document.image?.let(VibeFile::preview) ?: document.thumbnail
            val item = VibeAsset(id, previous?.name ?: label, document.image != null || previous?.image == true,
                preview != null || previous?.preview == true, slots,
                previous?.extraction ?: preferred?.extraction ?: 100,
                previous?.strength ?: document.strength, previous?.enabled == true)
            document.image?.let { source(id).writeVibe(it) }
            preview?.let { thumb(id).writeVibe(it) }
            for ((key, bytes) in document.encodings) encoded(id, slots.getValue(key)).writeVibe(bytes)
            persist(if (previous == null) listOf(item) + items else items.map { if (it.id == id) item else it })
            item
        }
    }

    suspend fun configure(id: String, strength: Int, extraction: Int, enabled: Boolean) = withContext(Dispatchers.IO) {
        lock.withLock {
            require(items.any { it.id == id }) { "缓存已移除" }
            val next = items.map { if (it.id == id) it.copy(strength = strength, extraction = extraction, enabled = enabled) else it }
            require(next.count { it.enabled } <= VIBE_ACTIVE_LIMIT) { "最多可启用 16 份氛围迁移" }
            persist(next)
        }
    }

    suspend fun disableAll() = lock.withLock { items = items.map { it.copy(enabled = false) } }

    suspend fun remove(id: String, key: VibeKey?) = withContext(Dispatchers.IO) {
        lock.withLock {
            val item = items.firstOrNull { it.id == id } ?: return@withLock
            val keep = if (key != null) item.slots - key else emptyMap()
            val removeGroup = key == null || (!item.image && keep.isEmpty())
            val next = if (removeGroup) items.filterNot { it.id == id }
                else items.map { if (it.id == id) it.copy(slots = keep) else it }
            persist(next)
            for (hash in item.slots.values.toSet() - keep.values.toSet()) encoded(id, hash).delete()
            if (removeGroup) { source(id).delete(); thumb(id).delete() }
        }
    }

    suspend fun export(uri: Uri, id: String, key: VibeKey, includeImage: Boolean) = withContext(Dispatchers.IO) {
        lock.withLock {
            val item = requireNotNull(items.find { it.id == id }) { "缓存已移除" }
            val hash = requireNotNull(item.slots[key]) { "编码已移除" }
            val bytes = encoded(id, hash).readVerified(hash, VIBE_ENCODING_LIMIT)
            val image = if (includeImage && item.image) source(id).readVerified(id, VIBE_IMAGE_LIMIT) else null
            val thumbnail = if (includeImage && item.preview) thumb(id).inputStream().use { it.readVibeBytes(VIBE_ENCODING_LIMIT) } else null
            val doc = VibeDocument(mapOf(key to bytes), image, thumbnail, key, item.strength)
            requireNotNull(resolver.openOutputStream(uri, "wt")) { "无法写入目标文件" }.use { VibeFile.write(it, doc) }
        }
    }

    suspend fun encode(vm: Studio, id: String, key: VibeKey): String = lock.withLock {
        val item = requireNotNull(items.find { it.id == id && it.image }) { "找不到原图" }
        if (key in item.slots) return@withLock "已命中缓存，无需付费"
        fun checkProtection() {
            require(!vm.protection.enabled || !vm.protection.vibe) { "额度保护已拦截付费预编码" }
        }
        checkProtection()
        val input = withContext(Dispatchers.IO) { source(id).readVerified(id, VIBE_IMAGE_LIMIT) }
        val bytes = vm.paidOperation(VIBE_ENCODE_COST) { api, token ->
            checkProtection()
            api.encodeVibe(token, input, key)
        }
        withContext(Dispatchers.IO) {
            val hash = bytes.vibeHash()
            try {
                encoded(id, hash).writeVibe(bytes)
                persist(items.map { if (it.id == id) it.copy(slots = it.slots + (key to hash)) else it })
            } catch (e: Exception) {
                throw IllegalArgumentException("服务已完成编码，但缓存保存失败。请检查存储和余额，避免重复付费。", e)
            }
        }
        "预编码完成，已存入本机缓存"
    }
}
