package com.sonneto.naitoolandroid

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract as Docs
import android.provider.DocumentsContract.Document
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal const val PIXAI_ID = "pixai-tagger-v0.9-onnx"
internal const val PIXAI_BASE = "https://huggingface.co/deepghs/$PIXAI_ID/resolve/d8cf666911a2c3d10d586d7823259192313c7eb7/"
internal data class AssetSpec(val name: String, val length: Long, val sha256: String)
internal val pixaiGraph = AssetSpec("model.onnx",1271365854L,"a8d479098b5e23f253543c93df42391736abbb77c21c2efd3a513b9cda7b3657")
internal val pixaiTable = AssetSpec("selected_tags.csv",596868L,"76b5dd39354a7a4d9baefb94d63b44a09a4934ee15303b7eb86c38f2128eb68a")
private val downloadClient by lazy {
    OkHttpClient.Builder().connectTimeout(20,TimeUnit.SECONDS).readTimeout(60,TimeUnit.SECONDS)
        .followSslRedirects(false).build()
}

internal fun checkDigest(data: InputStream, spec: AssetSpec, progress: (Long)->Unit = {}) {
    val hash = MessageDigest.getInstance("SHA-256")
    val block = ByteArray(512*1024)
    var size = 0L
    while (true) {
        val count = data.read(block)
        if (count == -1) break
        size += count
        require(size <= spec.length) { "${spec.name} 大小不匹配" }
        hash.update(block,0,count)
        progress(size)
    }
    require(size == spec.length) { "${spec.name} 文件不完整" }
    check(hash.digest().joinToString("") { "%02x".format(it) } == spec.sha256) {
        "${spec.name} 校验失败，请选择原版 v0.9 文件"
    }
}

internal fun checkRange(code: Int, contentRange: String?, from: Long, size: Long): Long {
    if (code == 200) return 0
    require(code == 206 && contentRange == "bytes $from-${size-1}/$size") { "下载范围不匹配，请重试" }
    return from
}

internal class PixaiFiles(private val context: Context, private val scope: CoroutineScope,
                          private val client: OkHttpClient = downloadClient) {
    val custom = ExternalOnnx(context, scope, true)
    val configured get() = if (custom.enabled) custom.ready else tree != null
    val displayName get() = if (custom.enabled) "自定义 ONNX 反推" else "PixAI Tagger v0.9"
    private val resolver = context.contentResolver
    private val prefs = context.getSharedPreferences("pixai",0)
    private val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
    private val write = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    private val local = context.getExternalFilesDir("models")?.let { File(it,PIXAI_ID) }
    private val localLabel = "Android/data/${context.packageName}/files/models/$PIXAI_ID"
    val localAvailable get() = local?.let { dir ->
        listOf(pixaiGraph,pixaiTable).all { File(dir,it.name).length()==it.length }
    } == true
    private val defaultFolder get() = local?.takeIf { localAvailable }?.let(Uri::fromFile)
    var tree by mutableStateOf(prefs.getString("tree",null)?.let(Uri::parse) ?: defaultFolder)
        private set
    var location by mutableStateOf(if (tree?.scheme=="file") localLabel else prefs.getString("label","").orEmpty())
        private set
    var status by mutableStateOf("")
        private set
    var error by mutableStateOf("")
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    var busy by mutableStateOf(false)
        private set
    private var job: Job? = null
    @Volatile private var activeCall: okhttp3.Call? = null

    private fun list(folder: Uri): Map<String,Uri> {
        if (folder.scheme=="file") {
            require(folder==defaultFolder) { "应用模型目录文件缺失，请检查模型" }
            return listOf(pixaiGraph,pixaiTable).associate { it.name to Uri.fromFile(File(local,it.name)) }
        }
        val children = Docs.buildChildDocumentsUriUsingTree(folder,Docs.getTreeDocumentId(folder))
        val projection = arrayOf(Document.COLUMN_DISPLAY_NAME,Document.COLUMN_DOCUMENT_ID)
        return buildMap {
            requireNotNull(resolver.query(children,projection,null,null,null)) { "目录不可用，请重新选择" }.use { cursor ->
                while (cursor.moveToNext()) {
                    val name = cursor.getString(0) ?: continue
                    if (name in names) put(name,Docs.buildDocumentUriUsingTree(folder,cursor.getString(1)))
                }
            }
        }
    }
    private val names = listOf(pixaiGraph,pixaiTable).flatMap { listOf(it.name,partial(it)) }
    private fun partial(spec: AssetSpec) = "nai-pixai-v09-${spec.name}.part"
    private fun stream(uri: Uri) = ParcelFileDescriptor.AutoCloseInputStream(
        requireNotNull(resolver.openFileDescriptor(uri,"r")) { "无法打开模型文件" })
    private fun fetch(folder: Uri, spec: AssetSpec, token: Job): Uri {
        val part = list(folder)[partial(spec)] ?: requireNotNull(
            Docs.createDocument(resolver,treeRoot(folder),"application/octet-stream",partial(spec))
        ) { "无法创建下载文件，请选择可写的本地目录" }
        val fd = requireNotNull(resolver.openFileDescriptor(part,"rw"))
        ParcelFileDescriptor.AutoCloseOutputStream(fd).use { output ->
            val channel = output.channel
            if (channel.size() > spec.length) channel.truncate(0)
            val from = channel.size()
            if (from < spec.length) {
                status = "下载 ${spec.name}"
                progress = from.toFloat()/spec.length
                val request = Request.Builder().url(PIXAI_BASE+spec.name).header("Accept-Encoding","identity")
                    .apply { if (from > 0) header("Range","bytes=$from-") }.build()
                val call = client.newCall(request)
                activeCall = call
                try {
                    token.ensureActive()
                    call.execute().use { response ->
                        if (!response.isSuccessful) throw IOException("下载失败，HTTP ${response.code}")
                        val start = checkRange(response.code,response.header("Content-Range"),from,spec.length)
                        if (start == 0L) channel.truncate(0)
                        channel.position(start)
                        val input = requireNotNull(response.body).byteStream()
                        val bytes = ByteArray(256 * 1024)
                        var written = start
                        while (true) {
                            token.ensureActive()
                            val n = input.read(bytes)
                            if (n == -1) break
                            written += n
                            require(written <= spec.length) { "下载文件过大" }
                            output.write(bytes,0,n)
                            progress = written.toFloat()/spec.length
                        }
                        if (written != spec.length) throw IOException("下载未完成，请选择同一目录继续")
                        channel.force(true)
                    }
                } finally { activeCall = null }
            }
        }
        return part
    }
    private fun verify(folder: Uri, spec: AssetSpec, download: Boolean, token: Job) {
        token.ensureActive()
        val original = list(folder)[spec.name]
        require(original != null || download) { "所选文件夹中缺少 ${spec.name}" }
        val file = original ?: fetch(folder,spec,token)
        status = "校验 ${spec.name}"
        progress = 0f
        try {
            stream(file).use { input ->
                checkDigest(input,spec) { token.ensureActive(); progress = it.toFloat()/spec.length }
            }
        } catch (e: IllegalStateException) {
            if (original == null && token.isActive) runCatching { Docs.deleteDocument(resolver,file) }
            throw e
        }
        if (original == null) {
            token.ensureActive()
            check(list(folder)[spec.name] == null && Docs.renameDocument(resolver,file,spec.name) != null &&
                list(folder).containsKey(spec.name)) { "无法完成文件重命名，请选择支持重命名的本地目录" }
        }
    }
    fun useLocal() {
        if (busy) return
        val current = tree
        tree = defaultFolder ?: return
        location = localLabel
        prefs.edit().remove("tree").remove("label").apply()
        if (current!=null) release(current)
        status = "已切换到应用模型目录，推理前会校验文件"
        error = ""
    }
    private fun release(uri: Uri) {
        if (uri.scheme=="file") return
        if (context.getSharedPreferences("destination",0).getString("tree",null) != uri.toString() &&
            !context.usesCustomOnnxTree(uri))
            runCatching { resolver.releasePersistableUriPermission(uri,read or write) }
    }
    fun configure(folder: Uri, download: Boolean) {
        if (busy) return
        val previous = tree
        busy = true
        progress = 0f
        error = ""
        status = "检查文件夹"
        job = scope.launch {
            try {
                val label = withContext(Dispatchers.IO) {
                    resolver.takePersistableUriPermission(folder, if (download) read or write else read)
                    val id = Docs.getTreeDocumentId(folder)
                    val name = if (folder.authority == "com.android.externalstorage.documents")
                        id.replace("primary:","内部存储/") else id
                    verify(folder,pixaiTable,download,coroutineContext.job)
                    verify(folder,pixaiGraph,download,coroutineContext.job)
                    name
                }
                check(prefs.edit().putString("tree",folder.toString()).putString("label",label).commit())
                tree = folder
                location = label
                if (previous != null && previous != folder) release(previous)
                status = "两个文件均已校验，可离线使用"
            } catch (e: Exception) {
                if (folder != previous) release(folder)
                status = ""
                error = when {
                    !isActive -> "已暂停。再次下载到同一目录可继续。"
                    e is SecurityException -> "目录授权失败，请重新选择本地文件夹"
                    e is IOException && e.message?.contains("HTTP") != true ->
                        "未能完成读写，请检查网络、目录权限和空间。重新选择同一目录可继续下载。"
                    else -> e.message?.take(160) ?: "无法使用该模型目录"
                }
            } finally { busy=false }
        }
    }
    fun cancel() { job?.cancel(); activeCall?.cancel() }

    // Revalidate before passing external data to the native runtime. No private model copy.
    fun <T> withInputs(token: Job, run: (ParcelFileDescriptor, List<PixaiTag>) -> T): T {
        val folder = requireNotNull(tree) { "请先配置模型目录" }
        val files = list(folder)
        fun uri(asset: AssetSpec) = requireNotNull(files[asset.name]) {
            "缺少 ${asset.name}，请重新选择模型目录"
        }
        val labels = stream(uri(pixaiTable)).use { input ->
            checkDigest(input,pixaiTable) { token.ensureActive() }
            input.channel.position(0)
            parseTags(input.bufferedReader().readText())
        }
        val fd = requireNotNull(resolver.openFileDescriptor(uri(pixaiGraph),"r"))
        return ParcelFileDescriptor.AutoCloseInputStream(fd).use { input ->
            checkDigest(input,pixaiGraph) { token.ensureActive() }
            input.channel.position(0)
            run(fd,labels)
        }
    }
}
