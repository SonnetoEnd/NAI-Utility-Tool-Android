package com.sonneto.naitoolandroid

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract as Docs
import android.provider.DocumentsContract.Document
import androidx.annotation.Keep
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest

private const val TAG_FOLDER = "onnx-tagger"
private const val SR_FOLDER = "onnx-upscale"
internal const val MAX_ONNX_BYTES = 2_000_000_000L
private const val MAX_TABLE_BYTES = 8 * 1024 * 1024

internal fun Context.usesCustomOnnxTree(uri: Uri) = listOf(TAG_FOLDER, SR_FOLDER).any {
    getSharedPreferences(it, 0).getString("tree", null) == uri.toString()
}

@Keep
internal data class ExternalModel(val name: String, val graph: Uri, val labels: Uri?)

internal class ExternalOnnx(private val context: Context, private val scope: CoroutineScope, val tagger: Boolean) {
    private val resolver = context.contentResolver
    private val prefs = context.getSharedPreferences(if (tagger) TAG_FOLDER else SR_FOLDER, 0)
    private val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
    private fun uri(key: String) = prefs.getString(key, null)?.let(Uri::parse)
    var tree by mutableStateOf(uri("tree"))
        private set
    var name by mutableStateOf(prefs.getString("name", "").orEmpty())
        private set
    var enabled by mutableStateOf(prefs.getBoolean("enabled", false))
        private set
    var busy by mutableStateOf(false)
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    var status by mutableStateOf("")
        private set
    var error by mutableStateOf("")
        private set
    var candidates by mutableStateOf<List<ExternalModel>>(emptyList())
        private set
    private var pending: Uri? = null
    private var job: Job? = null
    val ready get() = name.isNotEmpty() && tree != null

    fun enable(value: Boolean) {
        if (busy || enabled == value) return
        enabled = value
        prefs.edit().putBoolean("enabled", value).apply()
        if (!value) dropPending()
        LocalModels.release()
    }

    private fun release(folder: Uri) {
        if (context.usesCustomOnnxTree(folder)) return
        if (listOf("destination", "pixai").any { context.getSharedPreferences(it, 0).getString("tree", null) == folder.toString() }) return
        runCatching { resolver.releasePersistableUriPermission(folder, read) }
    }

    fun dropPending() {
        if (busy) return
        candidates = emptyList()
        pending?.let(::release)
        pending = null
    }

    private fun scan(folder: Uri, token: Job): List<ExternalModel> {
        val found = mutableListOf<ExternalModel>()
        val visited = mutableSetOf<String>()
        var visitedFiles = 0
        fun visit(id: String, prefix: String, inherited: Uri?, depth: Int) {
            if (!visited.add(id) || depth > 4) return
            val children = Docs.buildChildDocumentsUriUsingTree(folder, id)
            val fields = arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE)
            val graphs = mutableListOf<Pair<String, Uri>>()
            val subdirs = mutableListOf<Pair<String, String>>()
            var table: Uri? = null
            requireNotNull(resolver.query(children, fields, null, null, null)) { "无法读取模型目录" }.use { cursor ->
                while (cursor.moveToNext()) {
                    token.ensureActive()
                    require(++visitedFiles <= 4096 && visited.size <= 256) { "目录过大，请选择具体的模型文件夹" }
                    val file = cursor.getString(0)?.takeIf { it.length in 1..512 } ?: continue
                    val documentId = cursor.getString(1) ?: continue
                    val doc = Docs.buildDocumentUriUsingTree(folder, documentId)
                    when {
                        cursor.getString(2) == Document.MIME_TYPE_DIR -> subdirs.add(documentId to file)
                        file.endsWith(".onnx", true) -> graphs.add(file to doc)
                        file.equals("selected_tags.csv", true) -> table = doc
                    }
                }
            }
            val labels = table ?: inherited
            if (!tagger || labels != null) for ((file, doc) in graphs) {
                require(found.size < 128) { "模型超过 128 个，请选择更具体的目录" }
                found.add(ExternalModel(prefix + file, doc, if (tagger) labels else null))
            }
            for ((child, title) in subdirs) visit(child, "$prefix$title/", labels, depth + 1)
        }
        visit(Docs.getTreeDocumentId(folder), "", null, 0)
        require(found.isNotEmpty()) {
            if (tagger) "未找到 .onnx 及同目录或上级目录中的 selected_tags.csv" else "未找到 .onnx 模型"
        }
        return found.sortedBy { it.name.lowercase() }
    }

    // Pin both files on explicit selection. Verify the same descriptor passed to the worker,
    // so a different file at the saved URI can't silently replace the user's chosen model.
    private fun <T> open(model: ExternalModel, token: Job, selecting: Boolean, cancelled: () -> Boolean = { false },
                         action: (ParcelFileDescriptor, List<PixaiTag>, String) -> T): T {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(512 * 1024)
        val labels = model.labels?.let { table ->
            val output = ByteArrayOutputStream()
            requireNotNull(resolver.openInputStream(table)) { "无法读取 selected_tags.csv" }.use { input ->
                while (true) {
                    token.ensureActive()
                    val readBytes = input.read(buffer)
                    if (readBytes < 0) break
                    require(output.size() + readBytes <= MAX_TABLE_BYTES) { "标签表超过 8 MB" }
                    output.write(buffer, 0, readBytes)
                }
            }
            val bytes = output.toByteArray()
            digest.update(bytes)
            val tableHash = digest.digest()
            digest.update(tableHash)
            parseOnnxTags(bytes.decodeToString(throwOnInvalidSequence = true))
        }.orEmpty()
        require(!tagger || labels.isNotEmpty()) { "缺少标签表" }
        val fd = requireNotNull(resolver.openFileDescriptor(model.graph, "r")) { "无法打开模型文件" }
        return ParcelFileDescriptor.AutoCloseInputStream(fd).use { input ->
            val length = fd.statSize
            require(length in 1..MAX_ONNX_BYTES) { "需要本地单文件 ONNX，大小不超过 2 GB" }
            var size = 0L
            while (true) {
                token.ensureActive()
                if (cancelled()) throw CancellationException()
                val n = input.read(buffer)
                if (n < 0) break
                size += n
                require(size <= length) { "模型文件已变化" }
                digest.update(buffer, 0, n)
                if (selecting) progress = size.toFloat() / length
            }
            require(size == length) { "模型文件不完整" }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            require(selecting || hash == prefs.getString("sha", null)) { "模型或标签表已变化，请确认来源后重新选择" }
            input.channel.position(0)
            token.ensureActive()
            action(fd, labels, hash)
        }
    }

    private suspend fun select(folder: Uri, candidate: ExternalModel) {
        status = "正在校验 ${candidate.name}"
        val (hash, count) = withContext(Dispatchers.IO) {
            resolver.takePersistableUriPermission(folder, read)
            open(candidate, coroutineContext.job, true) { _, tags, signature -> signature to tags.size }
        }
        val previous = tree
        check(prefs.edit().putString("tree", folder.toString()).putString("name", candidate.name)
            .putString("graph", candidate.graph.toString()).putString("labels", candidate.labels?.toString())
            .putString("sha", hash).putBoolean("enabled", true).commit()) { "无法保存模型设置" }
        tree = folder
        name = candidate.name
        enabled = true
        pending = null
        candidates = emptyList()
        if (previous != null && previous != folder) release(previous)
        LocalModels.release()
        status = "已记录文件校验值" + if (tagger) " · $count 个标签" else ""
    }

    private fun start(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        status = "正在扫描模型目录"
        error = ""
        progress = 0f
        job = scope.launch {
            try { action() }
            catch (e: Exception) {
                status = ""
                error = when (e) {
                    is CancellationException -> "已取消"
                    is SecurityException -> "没有目录读取权限，请重新选择"
                    is IOException -> "无法读取模型，请选择可离线访问的本地目录"
                    else -> e.message?.take(128) ?: "无法使用此模型"
                }
                if (candidates.isEmpty()) { pending?.let(::release); pending = null }
            } finally { busy = false }
        }
    }

    fun browse(folder: Uri) {
        if (busy) return
        dropPending()
        start {
            pending = folder
            val options = withContext(Dispatchers.IO) {
                scan(folder, coroutineContext.job)
            }
            if (options.size == 1) select(folder, options.first()) else {
                candidates = options
                status = "找到 ${options.size} 个模型，请选择"
            }
        }
    }

    fun choose(model: ExternalModel) {
        val folder = pending ?: return
        if (model in candidates) start { select(folder, model) }
    }

    fun cancel() { job?.cancel() }

    fun <T> useModel(token: Job, cancelled: () -> Boolean = { false },
                     run: (ParcelFileDescriptor, List<PixaiTag>, String) -> T): T {
        val graph = requireNotNull(uri("graph")) { "请先选择模型目录" }
        require(!busy && enabled && ready) { "请等待模型配置完成" }
        return open(ExternalModel(name, graph, uri("labels")), token, false, cancelled, run)
    }
}
