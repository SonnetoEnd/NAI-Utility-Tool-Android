package com.sonneto.naitoolandroid

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.math.RoundingMode
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.round

// Match SeedValue.ToWildcardSeed and the seeded System.Random sequence used by Release132.
// Every field in a request consumes the same stream, including multi-draws and variable bindings.
private class WildcardRandom(text: String) {
    private val state = IntArray(56)
    private var a = 0
    private var b = 21

    init {
        val seed = text.trim().toIntOrNull() ?: run {
            val canonical = text.trim().toBigIntegerOrNull()?.toString() ?: text
            val hash = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray())
            ByteBuffer.wrap(hash).order(ByteOrder.LITTLE_ENDIAN).int
        }
        var previous = 161803398 - (if (seed == Int.MIN_VALUE) Int.MAX_VALUE else abs(seed))
        state[55] = previous
        var next = 1
        for (i in 1..54) {
            val j = 21 * i % 55
            state[j] = next
            next = previous - next
            if (next < 0) next += Int.MAX_VALUE
            previous = state[j]
        }
        repeat(4) {
            for (i in 1..55) {
                state[i] -= state[1 + (i + 30) % 55]
                if (state[i] < 0) state[i] += Int.MAX_VALUE
            }
        }
    }

    fun next(bound: Int): Int {
        a = a % 55 + 1
        b = b % 55 + 1
        var value = state[a] - state[b]
        if (value == Int.MAX_VALUE) value--
        if (value < 0) value += Int.MAX_VALUE
        state[a] = value
        return (value * (1.0 / Int.MAX_VALUE) * bound).toInt()
    }
}

private const val MAX_ENTRY_BYTES = 512 * 1024
private const val MAX_LIBRARY_BYTES = 4 * 1024 * 1024
private const val MAX_CHOICES = 20_000
private const val MAX_GENERATED = 65_536
internal const val WILDCARD_DRAW_LIMIT = 128

private fun keyOf(name: String) = name.trim().replace('\\','/').trim('/').replace("//","/").lowercase()

internal fun wildcardName(raw: String): String {
    val name = raw.trim().replace('\\', '/').removeSuffix(".txt")
    require(name.length in 1..160 && name.none { it.isISOControl() || it in ":*?\"<>|,@，" } &&
        "__" !in name && !name.endsWith('_') && !name.endsWith(".txt") &&
        name.split('/').all { it.isNotBlank() && it == it.trim() && it != "." && it != ".." }) {
        "请输入有效词库名，如 服饰/配色。不要使用路径跳转、逗号、@ 或双下划线。"
    }
    return name
}

internal fun wildcardToken(name: String, suffix: String): String {
    val tail = suffix.trim()
    if (tail.isEmpty()) return "__${name}__"
    if (tail.all { it.isDigit() } || tail.first() == '+' || tail.first() == '-') {
        require((tail.toIntOrNull() ?: 0) in 1..WILDCARD_DRAW_LIMIT) { "多抽次数须为 1–$WILDCARD_DRAW_LIMIT" }
    } else {
        require(tail.length <= 64 && tail.none { it.isISOControl() || it in "@,，" } &&
            "__" !in tail && !tail.endsWith('_')) { "变量名不能包含 @、逗号或双下划线" }
    }
    return "__${name}@${tail}__"
}

private data class WildcardChoice(val text: String, val weight: Double) {
    fun render(classic: Boolean): String {
        if (abs(weight - 1.0) < 0.001) return text
        if (!classic) {
            val value = weight.toBigDecimal().setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
            return "$value::$text::"
        }
        require(weight > 0.0) { "V3 经典权重须大于 0" }
        val count = round(abs(ln(weight) / ln(1.05))).toInt().coerceAtLeast(1)
        require(count <= 256) { "V3 经典权重超出范围" }
        return if (weight >= 1.0) "{".repeat(count) + text + "}".repeat(count)
            else "[".repeat(count) + text + "]".repeat(count)
    }
}

internal class WildcardEntry(val name: String, val source: String, val builtIn: Boolean, val edited: Boolean) {
    private val options = buildList<WildcardChoice> {
        source.lineSequence().forEachIndexed { index, raw ->
            require(raw.length <= 8192) { "每行最多 8192 字" }
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith('#')) return@forEachIndexed
            require(size < MAX_CHOICES) { "每个词库最多 $MAX_CHOICES 项" }
            // A numeric final suffix changes prompt emphasis, never selection probability.
            // Other vertical bars (including emoticons) are part of the tag.
            val separator = line.lastIndexOf('|')
            val weight = if (separator > 0) line.substring(separator + 1).trim().toDoubleOrNull() else null
            require(weight == null || weight.isFinite() && abs(weight) <= 10000) { "第 ${index+1} 行权重无效" }
            add(WildcardChoice(if (weight == null) line else line.take(separator).trim(), weight ?: 1.0))
        }
        require(isNotEmpty()) { "请至少填写一条非注释候选词" }
    }
    val count get() = options.size
    fun render(index: Int, classic: Boolean) = options[index].render(classic)
}

private val explicitTokens = Regex("""__([^\r\n]+?)__""")
private val plainTokens = Regex("""[^,\r\n]+""")

private class WildcardDraw(private val entries: Map<String, WildcardEntry>, seed: String, private val classic: Boolean) {
    private val random = WildcardRandom(seed)
    private val variables = mutableMapOf<String, String>()
    private var charsLeft = MAX_GENERATED
    private var drawsLeft = 512

    private fun reserve(text: String): String {
        charsLeft -= text.length
        require(charsLeft >= 0) { "抽卡结果过长，请减少抽取次数或缩短候选词" }
        return text
    }

    fun resolve(body: String): String {
        if (body.startsWith('@')) {
            val variable = body.drop(1).trim().lowercase()
            return reserve(variables[variable] ?: throw IllegalArgumentException("请先定义抽卡变量 @${variable.take(64)}"))
        }
        val name = body.substringBeforeLast('@').trim()
        val entry = entries[keyOf(name)] ?: throw IllegalArgumentException("未找到词库 ${name.take(160)}")
        val suffix = body.substringAfterLast('@', "").trim()
        require('@' !in body || suffix.isNotEmpty()) { "请在 @ 后填写抽取次数或变量名" }
        wildcardToken(name, suffix)
        val count = suffix.toIntOrNull() ?: 1
        drawsLeft -= count
        require(drawsLeft >= 0) { "单次请求最多抽取 512 项" }

        // Use ranks among remaining entries to reproduce RemoveAt without copying a large deck.
        val selected = mutableListOf<Int>()
        val result = buildString {
            repeat(count) {
                if (selected.size == entry.count) selected.clear()
                var rank = random.next(entry.count - selected.size)
                var slot = 0
                while (slot < selected.size && selected[slot] <= rank) { rank++; slot++ }
                selected.add(slot, rank)
                if (it > 0) append(reserve(", "))
                append(reserve(entry.render(rank, classic)))
            }
        }
        if (suffix.isNotEmpty() && suffix.toIntOrNull() == null) variables[suffix.lowercase()] = result
        return result
    }

    fun expand(text: String, explicit: Boolean): String {
        if (text.isBlank() || explicit && "__" !in text) return text
        if (explicit) return explicitTokens.replace(text) { resolve(it.groupValues[1].trim()) }
        return plainTokens.replace(text) { match ->
            val token = match.value.trim()
            when {
                token.length > 4 && token.startsWith("__") && token.endsWith("__") ->
                    resolve(token.substring(2, token.length - 2).trim())
                keyOf(token) in entries -> resolve(token)
                else -> match.value
            }
        }
    }
}

private fun InputStream.wildcardText(limit: Int): String {
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        require(bytes.size() + count <= limit) { "词库文件过大" }
        bytes.write(buffer, 0, count)
    }
    return bytes.toByteArray().decodeToString(throwOnInvalidSequence = true)
        .removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
}

private class WildcardIndex(val entries: Map<String, WildcardEntry>) {
    val names = entries.values.map { it.name }.sortedWith(String.CASE_INSENSITIVE_ORDER)
    val total = entries.values.sumOf { it.count }
    init {
        require(names.size <= 1024 && total <= 100_000) { "词库总量超出限制，最多 1024 个词库、10 万项" }
    }
}

internal class WildcardLibrary(context: Context) {
    private val assets = context.applicationContext.assets
    private val resolver = context.applicationContext.contentResolver
    // User-facing folder/name keys never become filesystem paths. Ship defaults read-only,
    // atomically persist only user-created entries and edits to individual built-ins.
    private val storage = File(context.filesDir, "wildcards.json")
    private val lock = Mutex()
    private var index by mutableStateOf<WildcardIndex?>(null)
    var error by mutableStateOf("")
        private set
    val names get() = index?.names.orEmpty()
    val total get() = index?.total ?: 0
    fun entry(name: String) = index?.entries?.get(keyOf(name))

    suspend fun readDocument(uri: Uri): Pair<String, String> = withContext(Dispatchers.IO) {
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }.orEmpty().substringBeforeLast('.').take(160)
        val text = resolver.openInputStream(uri)?.use { it.wildcardText(MAX_ENTRY_BYTES) }
            ?: error("无法读取文件，请重新选择 UTF-8 文本")
        WildcardEntry("导入", text, false, true)
        name to text
    }

    private val defaults by lazy {
        val result = mutableMapOf<String, WildcardEntry>()
        var size = 0
        ZipInputStream(assets.open("wildcards.zip").buffered()).use { zip ->
            while (true) {
                val item = zip.nextEntry ?: break
                if (item.isDirectory || !item.name.endsWith(".txt")) continue
                val name = wildcardName(item.name)
                val text = zip.wildcardText(MAX_ENTRY_BYTES)
                size += text.length
                require(size <= MAX_LIBRARY_BYTES && result.size < 1024) { "内置词库超出限制" }
                require(result.put(keyOf(name), WildcardEntry(name, text, true, false)) == null) { "内置词库重名" }
            }
        }
        require(result.isNotEmpty()) { "未找到内置词库" }
        result
    }

    private fun load(): WildcardIndex {
        val data = try {
            storage.inputStream().use { it.wildcardText(MAX_LIBRARY_BYTES) }
        } catch (_: FileNotFoundException) { "{}" }
        val entries = defaults.toMutableMap()
        for ((name, value) in JsonParser.parseString(data).asJsonObject.entrySet()) {
            require(wildcardName(name) == name && value.isJsonPrimitive && value.asJsonPrimitive.isString)
            val key = keyOf(name)
            require(entries[key]?.edited != true && value.asString.toByteArray().size <= MAX_ENTRY_BYTES)
            entries[key] = WildcardEntry(name, value.asString, key in defaults, true)
        }
        return WildcardIndex(entries)
    }

    private suspend fun snapshot(refresh: Boolean = false): WildcardIndex = lock.withLock {
        if (!refresh) index?.let { return@withLock it }
        withContext(Dispatchers.IO) { load() }.also { index = it; error = "" }
    }

    suspend fun reload() {
        try { snapshot(refresh = true) }
        catch (cancel: CancellationException) { throw cancel }
        catch (e: Exception) { error = "无法加载词库，请重新扫描。${e.message.orEmpty().take(100)}" }
    }

    suspend fun expand(options: Options, explicit: Boolean): Options {
        if (explicit && "__" !in options.positive && "__" !in options.negative &&
            options.roles.none { "__" in it.positive || "__" in it.negative }) return options
        val entries = snapshot().entries
        return withContext(Dispatchers.Default) {
            val draw = WildcardDraw(entries, options.seed, options.v3)
            fun fill(text: String) = draw.expand(text, explicit)
            options.copy(positive = fill(options.positive), negative = fill(options.negative),
                roles = options.roles.map {
                    if (!it.enabled || options.v3) it else it.copy(positive = fill(it.positive), negative = fill(it.negative))
                })
        }
    }

    private suspend fun change(key: String, replacement: (WildcardEntry?) -> WildcardEntry?) = withContext(Dispatchers.IO) {
        lock.withLock {
            check(error.isEmpty()) { error }
            val entries = (index ?: load()).entries.toMutableMap()
            val next = replacement(entries[key])
            if (next == null) entries.remove(key) else entries[key] = next
            val updated = WildcardIndex(entries)
            val data = JsonObject()
            for (item in entries.values) if (item.edited) data.addProperty(item.name, item.source)
            val bytes = data.toString().toByteArray()
            require(bytes.size <= MAX_LIBRARY_BYTES) { "自建和修改的词库总大小不能超过 4 MB" }
            // AtomicFile.finishWrite silently ignores failed replacements on Windows.
            // Move a synced sibling file and surface any filesystem error before publishing.
            val temporary = File.createTempFile("wildcards-", ".tmp", storage.parentFile)
            try {
                temporary.outputStream().use { it.write(bytes); it.fd.sync() }
                Files.move(temporary.toPath(), storage.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                temporary.delete()
            }
            index = updated
        }
    }

    suspend fun save(name: String, source: String, create: Boolean) {
        val label = wildcardName(name)
        val key = keyOf(label)
        change(key) { old ->
            require(if (create) old == null else old != null) { if (create) "已有同名词库" else "词库不存在，请重新扫描" }
            require(source.length <= MAX_ENTRY_BYTES && source.toByteArray().size <= MAX_ENTRY_BYTES) { "单个词库上限为 512 KB" }
            val text = source.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
            defaults[key]?.takeIf { it.source == text } ?: WildcardEntry(old?.name ?: label, text, key in defaults, true)
        }
    }

    suspend fun reset(name: String) {
        val key = keyOf(wildcardName(name))
        change(key) { old ->
            require(old?.edited == true) { "未修改的内置词库不能删除" }
            defaults[key]
        }
    }
}
