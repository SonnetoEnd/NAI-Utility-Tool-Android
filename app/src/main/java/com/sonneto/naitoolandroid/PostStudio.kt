package com.sonneto.naitoolandroid

import android.app.Application
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.compose.runtime.*
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val MAX_PRESET_BYTES = 512 * 1024
private const val MAX_IMAGE_BYTES = 128 * 1024 * 1024

private fun Uri.document(): Uri {
    require(scheme == "content" && !authority.isNullOrBlank()) { "请使用系统文件选择器" }
    return this
}

// The workspace only needs the original for this process. Remove abandoned
// inputs on first use after a restart without touching exported or library files.
private object PostImports {
    private val initialized = mutableSetOf<File>()
    @Synchronized fun directory(app: Application): File {
        val dir = File(app.cacheDir, "post-inputs")
        check(dir.isDirectory || dir.mkdirs())
        if (initialized.add(dir)) dir.listFiles()?.forEach {
            if (it.isFile && it.name.startsWith("input-") && it.extension == "img") it.delete()
        }
        return dir
    }
}

private suspend fun InputStream.copyBounded(output: OutputStream, limit: Int) {
    val buffer = ByteArray(65536)
    var total = 0
    while (true) {
        currentCoroutineContext().ensureActive()
        val read = read(buffer)
        if (read < 0) break
        total += read
        require(total <= limit) { if (limit == MAX_IMAGE_BYTES) "图片超过 128 MB" else "预设文件超过 512 KB" }
        output.write(buffer, 0, read)
    }
}

internal data class PostSource(val file: File, val thumb: Bitmap, val width: Int, val height: Int) {
    val dimensions get() = "$width × $height"
    val scale get() = max(thumb.width, thumb.height).toFloat() / max(width, height)
}

private fun readPostSource(file: File, preview: Boolean): PostSource {
    var width = 0
    var height = 0
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        width = info.size.width
        height = info.size.height
        if (preview) {
            val ratio = min(1.0, 1280.0 / max(width, height))
            if (ratio < 1.0) decoder.setTargetSize(max(1, (width * ratio).roundToInt()), max(1, (height * ratio).roundToInt()))
        } else {
            // Leave room for a mutable bitmap and up to three ARGB planes. Never
            // silently downsample the user's final PNG to meet this budget.
            val limit = min(24_000_000L, Runtime.getRuntime().maxMemory() / 24)
            require(width.toLong() * height <= limit) { "原图过大，当前设备可处理约 ${limit / 10000} 万像素，请先缩小图片" }
            decoder.isMutableRequired = true
        }
    }
    return PostSource(file, bitmap, width, height)
}

private suspend fun PostSource.render(chain: List<PostEffect>, preview: Boolean): Bitmap {
    val w = thumb.width
    val h = thumb.height
    val data = IntArray(w * h)
    thumb.getPixels(data, 0, w, 0, 0, w, h)
    PostRenderer(w, h, data, scale, currentCoroutineContext().job).run(chain)
    currentCoroutineContext().ensureActive()
    return if (preview) Bitmap.createBitmap(data, w, h, Bitmap.Config.ARGB_8888)
        else thumb.apply { setPixels(data, 0, w, 0, 0, w, h) }
}

internal class PostStudio(private val app: Application, private val scope: CoroutineScope) {
    private val storage = app.getSharedPreferences("postPresets", 0)
    private val workspace = app.getSharedPreferences("postWorkspace", 0)
    private val renderLock = Mutex()
    private var previewJob: Job? = null
    private var exporting: Job? = null
    private var imported: File? = null
    private var lastSource: File? = null
    private val remembered = runCatching {
        workspace.getString("effects", null)?.let(PostPreset::decode)?.effects
    }.getOrNull().orEmpty()

    var visible by mutableStateOf(false)
    var input by mutableStateOf<PostSource?>(null)
        private set
    var preview by mutableStateOf<Bitmap?>(null)
        private set
    var effects by mutableStateOf(remembered)
        private set
    var selected by mutableIntStateOf(remembered.lastIndex)
        private set
    var preset by mutableStateOf("")
        private set
    var presets: List<String> by mutableStateOf(storage.all.keys.sortedWith(String.CASE_INSENSITIVE_ORDER))
        private set
    var busy by mutableStateOf(false)
        private set
    var rendering by mutableStateOf(false)
        private set
    var message by mutableStateOf("")
        private set
    var failure by mutableStateOf(false)
        private set

    fun open() {
        visible = true
        if (busy) return
        val previous = lastSource
        if (input == null && previous != null) {
            request("原图已移除，请重新选择") { load(previous, owned = previous == imported) }
        } else if (input != null && preview == null) schedule()
    }

    fun open(file: File) {
        visible = true
        if (busy) {
            report("请等当前操作完成后重新发送图片", true)
            return
        }
        request("无法读取图片") { load(file, owned = false) }
    }

    fun open(uri: Uri) {
        visible = true
        request("无法读取图片，请重新选择") {
            val file = File.createTempFile("input-", ".img", PostImports.directory(app))
            try {
                withContext(Dispatchers.IO) {
                    requireNotNull(app.contentResolver.openInputStream(uri.document())).use { stream ->
                        file.outputStream().use { stream.copyBounded(it, MAX_IMAGE_BYTES) }
                    }
                }
                load(file, owned = true)
            } finally {
                if (file != imported) file.delete()
            }
        }
    }

    private suspend fun load(file: File, owned: Boolean) {
        val source = withContext(Dispatchers.IO) { readPostSource(file, preview = true) }
        val old = imported
        imported = if (owned) file else null
        lastSource = file
        input = source
        preview = null
        if (old != null && old != file) old.delete()
        schedule()
    }

    fun close() {
        visible = false
        releasePreview()
        val raw = if (effects.isEmpty()) null else PostPreset("工作区", effects).encode()
        workspace.edit().putString("effects", raw).apply()
    }

    private fun releasePreview() {
        previewJob?.cancel()
        previewJob = null
        rendering = false
        input = null
        preview = null
    }

    fun clearImage() {
        if (busy) return
        releasePreview()
        lastSource = null
        imported?.delete()
        imported = null
        report("")
    }

    private fun report(text: String, failed: Boolean = false) {
        message = text
        failure = failed
    }

    private fun request(error: String, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        report("")
        exporting = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                report("已取消")
                throw e
            } catch (_: OutOfMemoryError) {
                report("可用内存不足，请先缩小图片", true)
            } catch (e: Exception) {
                report((e as? IllegalArgumentException)?.message?.takeIf { it.startsWith("原图过大") } ?: error, true)
            } finally {
                busy = false
                if (!visible) releasePreview()
            }
        }
    }

    fun cancel() { exporting?.cancel() }

    private fun schedule() {
        previewJob?.cancel()
        val source = input ?: return
        val chain = effects
        if (chain.isEmpty()) {
            rendering = false
            preview = source.thumb
            return
        }
        rendering = true
        previewJob = scope.launch {
            try {
                delay(90)
                preview = withContext(Dispatchers.Default) {
                    renderLock.withLock { source.render(chain, preview = true) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                report("效果预览失败，请调整参数", true)
            } catch (_: OutOfMemoryError) {
                report("可用内存不足，无法生成预览", true)
            } finally {
                if (isActive) rendering = false
            }
        }
    }

    fun select(index: Int) {
        selected = if (index in effects.indices) index else -1
    }

    private fun replace(chain: List<PostEffect>, index: Int, name: String = "") {
        if (busy) return
        require(chain.size <= 128)
        effects = chain
        selected = index.coerceIn(-1, chain.lastIndex)
        preset = name
        report("")
        schedule()
    }

    fun add(kind: PostKind) {
        if (effects.size == 128) return report("最多可以添加 128 个效果", true)
        replace(effects + PostEffect(kind), effects.size)
    }

    fun edit(index: Int, value: PostEffect) {
        if (index !in effects.indices || effects[index] == value) return
        replace(effects.toMutableList().apply { set(index, value) }, index)
    }

    fun move(index: Int, to: Int) {
        if (index !in effects.indices || to !in effects.indices) return
        replace(effects.toMutableList().apply { add(to, removeAt(index)) }, to)
    }

    fun remove(index: Int) {
        if (index !in effects.indices) return
        replace(effects.toMutableList().apply { removeAt(index) }, index)
    }

    fun reset() = replace(emptyList(), -1)

    private fun save(value: PostPreset) {
        storage.edit().putString(value.name, value.encode()).apply()
        presets = storage.all.keys.sortedWith(String.CASE_INSENSITIVE_ORDER)
        preset = value.name
        report("已保存预设「$preset」")
    }

    fun savePreset(name: String) {
        if (busy || effects.isEmpty()) return
        val next = runCatching { PostPreset(name.trim(), effects) }.getOrNull()
            ?: return report("请输入有效的预设名", true)
        save(next)
    }

    fun deletePreset(name: String) {
        if (busy) return
        storage.edit().remove(name).apply()
        presets = presets - name
        if (preset == name) preset = ""
        report("已删除预设「$name」")
    }

    private fun read(name: String) = PostPreset.decode(
        requireNotNull(storage.getString(name, null)) { "找不到后期预设「$name」" }
    )

    fun usePreset(name: String) {
        val next = runCatching { read(name) }.getOrNull() ?: return report("无法读取该预设", true)
        replace(next.effects, next.effects.lastIndex, next.name)
    }

    fun importPreset(uri: Uri) = request("无法导入，请选择有效的后期预设 JSON") {
        val value = withContext(Dispatchers.IO) {
            val bytes = java.io.ByteArrayOutputStream()
            requireNotNull(app.contentResolver.openInputStream(uri.document())).use { it.copyBounded(bytes, MAX_PRESET_BYTES) }
            PostPreset.decode(bytes.toString("UTF-8"))
        }
        var name = value.name
        var i = 2
        while (name in presets) name = value.name.take(88) + " (${i++})"
        save(value.copy(name = name))
        effects = value.effects
        selected = effects.lastIndex
        schedule()
    }

    fun exportPreset(uri: Uri) {
        val chain = effects
        if (chain.isEmpty()) return
        val name = preset.ifEmpty { "后期预设" }
        request("无法保存预设文件") {
            withContext(Dispatchers.IO) {
                val data = PostPreset(name, chain).encode()
                requireNotNull(app.contentResolver.openOutputStream(uri.document(), "wt")).use { it.write(data.toByteArray()) }
            }
            report("已导出预设 JSON")
        }
    }

    // Automation reads the named preset, never the in-progress editor draft.
    suspend fun apply(source: File, preset: String, target: File) {
        renderTo(source, read(preset).effects, target)
    }

    private suspend fun renderTo(file: File, chain: List<PostEffect>, target: File) {
        withContext(Dispatchers.IO) {
            require(file.canonicalFile != target.canonicalFile) { "请为后期结果指定独立文件" }
            val temp = File.createTempFile("post-render-", ".png", target.absoluteFile.parentFile)
            try {
                renderLock.withLock {
                    val source = readPostSource(file, preview = false)
                    try {
                        withContext(Dispatchers.Default) { source.render(chain, preview = false) }
                        currentCoroutineContext().ensureActive()
                        temp.outputStream().buffered().use { out ->
                            check(source.thumb.compress(Bitmap.CompressFormat.PNG, 100, out))
                        }
                    } finally { source.thumb.recycle() }
                }
                currentCoroutineContext().ensureActive()
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } catch (_: OutOfMemoryError) {
                throw IllegalArgumentException("原图过大，设备可用内存不足")
            } finally { temp.delete() }
        }
    }

    fun export(uri: Uri) {
        val source = input ?: return
        val chain = effects
        request("无法导出 PNG，请检查存储空间和文件权限") {
            val file = File.createTempFile("post-export-", ".png", app.cacheDir)
            try {
                renderTo(source.file, chain, file)
                withContext(Dispatchers.IO) {
                    requireNotNull(app.contentResolver.openOutputStream(uri.document(), "wt")).use { out ->
                        file.inputStream().use { it.copyTo(out) }
                    }
                }
                report("已导出 ${source.dimensions} PNG")
            } finally { file.delete() }
        }
    }

    fun saveToLibrary(save: (File, String) -> Unit) {
        val source = input ?: return
        val chain = effects
        val label = preset.ifEmpty { chain.joinToString(" · ") { it.kind.title }.take(80) }.ifEmpty { "后期" }
        request("无法将后期图片保存到图库") {
            val file = File.createTempFile("post-result-", ".png", app.cacheDir)
            try {
                renderTo(source.file, chain, file)
                save(file, label)
            } catch (e: Throwable) {
                file.delete()
                throw e
            }
            close()
        }
    }
}
