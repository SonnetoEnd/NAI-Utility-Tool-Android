package com.sonneto.naitoolandroid

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Base64
import kotlinx.coroutines.*

internal const val HISTORY_BATCH = 200
internal const val HISTORY_IMAGE_BYTES = 32L * 1024 * 1024
private const val SCAN_DIRECTORIES = 366
private const val SCAN_ROWS = 12000
private const val SCAN_IMAGES = 3000
private const val HISTORY_BATCH_BYTES = 512L * 1024 * 1024
private val outputStamp = Regex("""^NAI(?:-SR)?-(\d{8}-\d{6}-\d{3})-""", RegexOption.IGNORE_CASE)
private val stampFormat = DateTimeFormatter.ofPattern("uuuuMMdd-HHmmss-SSS").withResolverStyle(ResolverStyle.STRICT)

internal data class HistoryNode(
    val id: String, val name: String, val folder: Boolean, val size: Long = -1, val modified: Long = 0
)
internal data class HistoryListing(val files: List<HistoryNode>, val truncated: Boolean = false)
internal data class HistoryItem(val doc: HistoryNode, val day: LocalDate, val timestamp: Long) {
    val allowed get() = doc.size <= HISTORY_IMAGE_BYTES && doc.size != 0L
}
internal data class HistoryCatalog(val pictures: List<HistoryItem>, val clipped: Boolean, val failed: Int)

internal fun historyDay(raw: String): LocalDate? {
    if (raw.length != 10) return null
    return runCatching { LocalDate.parse(raw) }.getOrNull()?.takeIf { it.year in 1..9999 }
}

internal fun HistoryNode.timed(folderDay: LocalDate?, zone: ZoneId = ZoneId.systemDefault()): HistoryItem {
    val named = outputStamp.find(name)?.groupValues?.get(1)?.let {
        runCatching { LocalDateTime.parse(it, stampFormat) }.getOrNull()
    }
    val modification = modified.takeIf { it in 1..253402300799999L }
        ?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDateTime() }
    val actual = named ?: modification
    val day = folderDay ?: actual?.toLocalDate() ?: LocalDate.now(zone)
    val time = actual?.toLocalTime() ?: LocalTime.NOON
    return HistoryItem(this, day, day.atTime(time).atZone(zone).toInstant().toEpochMilli())
}

// Traverse exactly the selected directory and its yyyy-MM-dd children. A provider
// can report cyclic trees or an unbounded cursor, so cap rows as well as images.
internal suspend fun scanHistory(
    root: String, rootDay: LocalDate? = null, children: (String, Int) -> HistoryListing
): HistoryCatalog {
    val pictures = mutableListOf<HistoryItem>()
    val seen = mutableSetOf(root)
    val dates = mutableListOf<Pair<LocalDate, String>>()
    var budget = SCAN_ROWS
    var clipped = false
    var failed = 0
    suspend fun visit(parent: String, day: LocalDate?, rootLevel: Boolean) {
        currentCoroutineContext().ensureActive()
        val listing = children(parent, budget)
        if (listing.truncated) clipped = true
        for (node in listing.files) {
            currentCoroutineContext().ensureActive()
            if (budget <= 0 || pictures.size >= SCAN_IMAGES) {
                clipped = true
                return
            }
            budget--
            if (!seen.add(node.id)) continue
            if (node.folder) {
                if (rootLevel) historyDay(node.name)?.let { dates.add(it to node.id) }
            } else if (node.name.endsWith(".png", true)) pictures += node.timed(day)
        }
    }
    visit(root, rootDay, true)
    if (dates.size > SCAN_DIRECTORIES) clipped = true
    for ((day, id) in dates.sortedByDescending { it.first }.take(SCAN_DIRECTORIES)) {
        if (budget <= 0 || pictures.size >= SCAN_IMAGES) {
            clipped = true
            break
        }
        try { visit(id, day, false) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed++ }
    }
    val order = compareByDescending<HistoryItem> { it.timestamp }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.doc.name }
    return HistoryCatalog(pictures.sortedWith(order), clipped, failed)
}

internal suspend fun ContentResolver.scanHistoryFolder(tree: Uri): HistoryCatalog {
    require(tree.scheme == "content" && !tree.authority.isNullOrBlank() && DocumentsContract.isTreeUri(tree))
    val root = DocumentsContract.getTreeDocumentId(tree)
    val rootDay = runCatching {
        query(treeRoot(tree), arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) historyDay(c.getString(0).orEmpty()) else null
        }
    }.getOrNull()
    val cols = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
        Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
    val job = currentCoroutineContext().job
    return scanHistory(root, rootDay) { id, max ->
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
        requireNotNull(query(uri, cols, null, null, null)).use { cursor ->
            val files = mutableListOf<HistoryNode>()
            var rows = 0
            while (rows < max && cursor.moveToNext()) {
                job.ensureActive()
                rows++
                val key = cursor.getString(0) ?: continue
                files += HistoryNode(key, cursor.getString(1).orEmpty(), cursor.getString(2) == Document.MIME_TYPE_DIR,
                    if (cursor.isNull(3)) -1 else cursor.getLong(3), if (cursor.isNull(4)) 0 else cursor.getLong(4))
            }
            HistoryListing(files, rows == max && cursor.moveToNext())
        }
    }
}

internal fun historyUri(tree: Uri, item: HistoryItem): Uri =
    DocumentsContract.buildDocumentUriUsingTree(tree, item.doc.id)

internal fun List<HistoryItem>.filterHistory(day: LocalDate?, search: String): List<HistoryItem> {
    val key = search.trim()
    return filter { entry ->
        (day == null || entry.day == day) && (entry.doc.name.contains(key, true) || entry.day.toString().contains(key))
    }
}

internal suspend fun InputStream.historyHash(
    output: OutputStream? = null, limit: Long = HISTORY_IMAGE_BYTES, consume: (Int) -> Unit = {}
): String {
    val hash = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    var bytes = 0L
    while (true) {
        currentCoroutineContext().ensureActive()
        val n = read(buffer)
        if (n < 0) break
        bytes += n
        consume(n)
        require(bytes <= limit)
        hash.update(buffer, 0, n)
        output?.write(buffer, 0, n)
    }
    return Base64.getEncoder().encodeToString(hash.digest())
}

internal class HistoryDedup(files: List<File>, known: Collection<String>) {
    private val existing = files.filter { it.isFile }.groupBy { it.length() }.toMutableMap()
    private val digests = known.toMutableSet()
    suspend fun duplicate(size: Long, hash: String): Boolean {
        if (hash in digests) return true
        // Hash local images only for lengths actually observed in the selection.
        for (candidate in existing.remove(size).orEmpty()) {
            try { digests += candidate.inputStream().use { it.historyHash() } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* A record may have been removed concurrently. */ }
        }
        return hash in digests
    }
    fun remember(hash: String) { digests.add(hash) }
}

internal fun Inspected.historyOptions(): Options {
    val base = Options(width = snap(width), height = snap(height))
    val metadata = info ?: return base
    return metadata.apply(base, metadata.parts, useActual = false, append = false)
}

internal data class HistoryImportResult(
    val saved: MutableList<Record> = mutableListOf(), val done: MutableSet<String> = mutableSetOf(),
    var failed: Int = 0, var duplicates: Int = 0, var noMetadata: Int = 0, var capped: Boolean = false
) {
    fun summary(): String = buildString {
        append("已导入 ${saved.size} 张，跳过重复 $duplicates 张，失败 $failed 张。")
        if (noMetadata > 0) append(" $noMetadata 张未识别到生成参数。")
        if (capped) append(" 已达本批 512 MiB 上限，请分批继续。")
    }
}

internal suspend fun importHistory(
    context: Context, vm: Studio, tree: Uri, entries: List<HistoryItem>,
    progress: (Int) -> Unit
): HistoryImportResult {
    require(entries.size in 1..HISTORY_BATCH)
    require(vm.ready && !vm.preferences.privateResults)
    val result = HistoryImportResult()
    val history = vm.history
    val bin = vm.recycled
    val library = vm.library
    val clean = vm.preferences.cleanImages
    try {
        withContext(Dispatchers.IO) {
            val files = history.map(library::image) + bin.map(library::recycled)
            val markers = context.getSharedPreferences("historyImportHashes", 0)
            val remembered = markers.all
            val ids = files.mapTo(mutableSetOf()) { it.name }
            val stale = remembered.keys - ids
            if (stale.isNotEmpty()) markers.edit().apply { stale.forEach { remove(it) } }.apply()
            val dedup = HistoryDedup(files, remembered.filterKeys { it in ids }.values.filterIsInstance<String>())
            var bytes = 0L
            for ((index, entry) in entries.withIndex()) {
                ensureActive()
                if (bytes >= HISTORY_BATCH_BYTES) { result.capped = true; break }
                progress(index + 1)
                val file = File.createTempFile("history-read-", ".png", context.cacheDir)
                try {
                    require(entry.allowed)
                    val uri = historyUri(tree, entry)
                    val digest = requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                        file.outputStream().buffered().use { out ->
                            input.historyHash(out, minOf(HISTORY_IMAGE_BYTES, HISTORY_BATCH_BYTES - bytes)) { bytes += it }
                        }
                    }
                    if (dedup.duplicate(file.length(), digest)) {
                        result.duplicates++
                        result.done += entry.doc.id
                        continue
                    }
                    val metadata = inspectMetadata(file)
                    require(metadata.png && metadata.width.toLong() * metadata.height <= 24_000_000)
                    val label = when {
                        metadata.info == null -> "导入 · 无生成参数"
                        metadata.webUi != null -> "导入 · SD WebUI"
                        else -> "导入 · NovelAI"
                    }
                    ensureActive()
                    val record = library.save(file.readBytes(), metadata.historyOptions(), clean = clean, label = label, date = entry.timestamp)
                    result.saved += record
                    result.done += entry.doc.id
                    dedup.remember(digest)
                    if (metadata.info == null) result.noMetadata++
                    // Re-encoding strips metadata and changes the file hash. Retain
                    // the source digest only for these records, never the SAF URI.
                    if (clean) markers.edit().putString(record.image, digest).apply()
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    if (bytes > HISTORY_BATCH_BYTES) { result.capped = true; break }
                    result.failed++
                } catch (_: OutOfMemoryError) { result.failed++; break }
                finally { file.delete() }
            }
        }
    } finally {
        // A cancelled batch still contains committed files. Publish those records
        // once and skip the normal output-folder copy to avoid a feedback loop.
        if (result.saved.isNotEmpty()) withContext(NonCancellable + Dispatchers.Main.immediate) {
            vm.mergeHistory(result.saved)
        }
    }
    return result
}
