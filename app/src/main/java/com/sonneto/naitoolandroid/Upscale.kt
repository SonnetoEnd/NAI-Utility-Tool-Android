package com.sonneto.naitoolandroid

import android.app.Application
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.ColorSpace
import android.net.Uri
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import java.io.File
import java.io.IOException
import java.util.UUID


data class SrSize(val width: Int, val height: Int) {
    val pixels get() = width.toLong() * height
    val cost get() = when (pixels) {
        in 1..1048576L -> 1
        in 1048577..1747627L -> 2
        in 1747628..2446678L -> 3
        in 2446679..3145728L -> 4
        else -> null
    }
    fun scaled(tenths: Int): SrSize {
        require(tenths in 10..40)
        fun scale(side: Int) = ((side.toLong() * tenths + 5) / 10).toInt()
        return SrSize(scale(width), scale(height))
    }
    override fun toString() = "$width × $height"
}

data class SrImage(val file: File, val size: SrSize)

internal object NativeSr {
    init { System.loadLibrary("nai_sr") }
    external fun open(assets: AssetManager, fast: Boolean, gpu: Boolean): Long
    external fun transparent(bitmap: Bitmap): Boolean
    external fun tile(handle: Long, source: Bitmap, dest: Bitmap, x: Int, y: Int, tile: Int, alpha: Boolean): Boolean
    external fun close(handle: Long)
}

internal fun inspect(file: File): SrImage {
    var dimensions: SrSize? = null
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { d, info, _ ->
        dimensions = SrSize(info.size.width, info.size.height)
        require(info.size.width <= 32768 && info.size.height <= 32768 && dimensions!!.pixels <= 64_000_000) {
            "图片过大，请使用 6400 万像素以内的图片"
        }
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        d.setTargetSampleSize(maxOf(1, maxOf(info.size.width, info.size.height) / 128))
    }.recycle()
    return SrImage(file, requireNotNull(dimensions))
}

internal fun decodeSource(file: File, mutable: Boolean = false): Bitmap =
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { d, _, _ ->
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        d.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        d.isUnpremultipliedRequired = true
        d.isMutableRequired = mutable
    }

class UpscaleState(private val app: Application, private val scope: CoroutineScope) {
    internal val custom = ExternalOnnx(app, scope, false)
    private val prefs = app.getSharedPreferences("upscale", 0)
    private val dir = File(app.filesDir, "upscale").apply { mkdirs() }
    var visible by mutableStateOf(false)
    var input by mutableStateOf<SrImage?>(null)
        private set
    var result by mutableStateOf<SrImage?>(null)
        private set
    var official by mutableStateOf(prefs.getBoolean("official", false))
    var fast by mutableStateOf(prefs.getBoolean("fast", false))
    var cpu by mutableStateOf(prefs.getBoolean("cpu", false))
    var scale by mutableIntStateOf(prefs.getInt("scale", 20).coerceIn(10,40))
    var message by mutableStateOf("")
    var progress by mutableFloatStateOf(0f)
    var running by mutableStateOf(false)
    var loading by mutableStateOf(false)
    var showResult by mutableStateOf(false)
    var cancelling by mutableStateOf(false)
    @Volatile private var cancelled = false
    val busy get() = running || loading || custom.busy
    val target get() = input?.size?.scaled(if (official) 20 else scale)
    val modelName get() = if (custom.enabled) custom.name else if (fast) "AnimeVideo v3" else "Anime6B"
    val sizeWarning: String? get() = input?.let {
        if (!official && custom.enabled && !custom.ready) "请选择 ONNX 超分模型目录"
        else sizeLimit(it.size, requireNotNull(target), official)
    }

    fun rememberOptions() {
        prefs.edit().putBoolean("official", official).putBoolean("fast", fast)
            .putBoolean("cpu", cpu).putInt("scale", scale).apply()
    }

    private var initialized = false
    fun open(source: File? = null) {
        visible = true
        if (busy) return
        if (source != null) importImage { source.inputStream() }
        else if (!initialized) {
            initialized = true
            loading = true
            scope.launch {
                try {
                    val files = withContext(Dispatchers.IO) {
                        fun last(key: String) = prefs.getString(key, null)?.let {
                            runCatching { inspect(File(dir, it)) }.getOrNull()
                        }
                        last("source") to last("result")
                    }
                    input = files.first
                    result = files.second
                    showResult = result != null
                } finally { loading = false }
            }
        }
    }

    fun importUri(uri: Uri) = importImage { app.contentResolver.openInputStream(uri) ?: throw IOException() }

    private fun importImage(stream: () -> java.io.InputStream) {
        if (busy) return
        loading = true
        message = ""
        scope.launch {
            val file = File(dir, "${UUID.randomUUID()}.img")
            try {
                val src = withContext(Dispatchers.IO) {
                    stream().use { reader ->
                        file.outputStream().use { writer ->
                            val buf = ByteArray(65536)
                            var sum = 0L
                            while (true) {
                                val count = reader.read(buf)
                                if (count < 0) break
                                sum += count
                                require(sum <= 128L * 1024 * 1024) { "图片文件超过 128 MB" }
                                writer.write(buf,0,count)
                            }
                        }
                    }
                    inspect(file)
                }
                initialized = true
                replace(src, null)
            } catch (e: Exception) {
                file.delete()
                message = (e as? IllegalArgumentException)?.message ?: "图片无法读取，请选择其他文件"
            } finally { loading = false }
        }
    }

    fun replace(src: SrImage?, output: SrImage?) {
        input = src
        result = output
        showResult = output != null
        prefs.edit().putString("source", src?.file?.name).putString("result", output?.file?.name).apply()
        val unused = dir.listFiles().orEmpty().filter { it != src?.file && it != output?.file }
        scope.launch(Dispatchers.IO) { unused.forEach { it.delete() } }
    }

    fun export(uri: Uri) {
        val file = result?.file ?: return
        if (busy) return
        loading = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val out = app.contentResolver.openOutputStream(uri, "wt") ?: throw IOException()
                    out.use { dst -> file.inputStream().use { it.copyTo(dst) } }
                }
                message = "已保存 PNG 图片"
            } catch (_: Exception) { message = "保存失败，请检查目标位置" }
            finally { loading = false }
        }
    }

    fun prepare() {
        rememberOptions()
        progress = 0f
        message = if (official) "正在查询额度…" else "正在加载 $modelName…"
        cancelled = false
        cancelling = false
        running = true
    }

    fun cancel() { cancelled = true; cancelling = true }

    private suspend fun checkActive() {
        currentCoroutineContext().ensureActive()
        if (cancelled) throw CancellationException("超分已取消")
    }

    suspend fun execute(upload: suspend (SrImage) -> ByteArray) {
        val src = requireNotNull(input)
        val dest = requireNotNull(target)
        val file = File(dir, "${UUID.randomUUID()}.png")
        var saved = false
        try {
            val backend = if (official) {
                val bytes = upload(src)
                withContext(Dispatchers.IO) {
                    file.writeBytes(bytes)
                    if (bytes[0] != 0x89.toByte()) {
                        require(inspect(file).size == dest) { "返回的图片尺寸异常" }
                        val decoded = decodeSource(file)
                        try {
                            file.outputStream().buffered().use { check(decoded.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                        } finally { decoded.recycle() }
                    }
                }
                "NovelAI"
            } else if (custom.enabled) {
                LocalModels.externalUpscale(app, custom, src, dest, file, { cancelled }) { status, fraction ->
                    message = status
                    progress = fraction
                }
            } else {
                val engine = LocalUpscaler(app, fast, cpu, { cancelled }) { status, fraction ->
                    message = status
                    progress = fraction
                }
                withContext(Dispatchers.Default) { engine.run(src, dest, file) }
            }
            checkActive()
            val output = withContext(Dispatchers.IO) { inspect(file) }
            require(output.size == dest) { "返回的图片尺寸异常" }
            replace(src, output)
            saved = true
            progress = 1f
            message = "已完成 · $backend · ${output.size}"
        } finally {
            if (!saved) file.delete()
        }
    }

}
internal fun sizeLimit(source: SrSize, dest: SrSize, official: Boolean): String? {
    if (official) return if (source.cost == null) "官方超分输入上限为 3,145,728 像素" else null
    if (dest.width > 32768 || dest.height > 32768 || dest.pixels > 64_000_000 ||
        (dest.pixels + source.pixels) * 4 > Runtime.getRuntime().maxMemory() * 0.60)
        return "输出过大，请降低倍率或选择尺寸更小的原图"
    return null
}

internal class LocalUpscaler(
    private val app: Application, private val fast: Boolean, private val cpu: Boolean,
    private val cancelled: () -> Boolean, private val report: (String, Float) -> Unit
) {
    private val modelName get() = if (fast) "AnimeVideo v3" else "Anime6B"
    private suspend fun checkActive() {
        currentCoroutineContext().ensureActive()
        if (cancelled()) throw CancellationException("超分已取消")
    }

    suspend fun run(src: SrImage, dest: SrSize, file: File): String {
        checkActive()
        sizeLimit(src.size, dest, false)?.let { throw IllegalArgumentException(it) }
        return LocalModels.withUpscaler(app,(src.size.pixels+dest.pixels)*4) {
            render(src,dest,file)
        }
    }

    private suspend fun render(src: SrImage, dest: SrSize, file: File): String {
        val bitmap = decodeSource(src.file)
        try {
            require(bitmap.config == Bitmap.Config.ARGB_8888) { "图片颜色格式不支持，请转换为 RGB 图片" }
            val transparent = bitmap.hasAlpha() && NativeSr.transparent(bitmap)
            val out = Bitmap.createBitmap(dest.width, dest.height, Bitmap.Config.ARGB_8888)
            out.setPremultiplied(false)
            try {
                for (gpu in if (cpu) listOf(false) else listOf(true, false)) {
                    checkActive()
                    val backend = if (gpu) "Vulkan" else "CPU"
                    val done = LocalModels.upscale(app,fast,gpu) { handle ->
                        tiles(handle, bitmap, out, transparent, backend)
                    }
                    if (!done) continue
                    checkActive()
                    withContext(Dispatchers.Main) { report("正在编码 PNG…", .99f) }
                    file.outputStream().buffered().use { require(out.compress(Bitmap.CompressFormat.PNG, 100, it)) { "PNG 编码失败" } }
                    return "$modelName · $backend"
                }
                throw IllegalArgumentException("本机推理失败，请尝试 CPU 模式或更小的图片")
            } finally { out.recycle() }
        } finally { bitmap.recycle() }
    }

    private suspend fun tiles(handle: Long, src: Bitmap, dest: Bitmap, transparent: Boolean, backend: String): Boolean {
        val step = if (fast) 192 else 128
        val cols = (src.width + step - 1) / step
        val rows = (src.height + step - 1) / step
        val passes = if (transparent) 2 else 1
        var count = 0
        val total = rows * cols * passes
        for (pass in 0 until passes) {
            for (y in 0 until src.height step step) for (x in 0 until src.width step step) {
                checkActive()
                if (count%4==0) LocalModels.checkSrMemory(app)
                withContext(Dispatchers.Main) {
                    report("$backend · " + (if (pass == 1) "透明度" else "颜色") + " · ${count + 1}/$total",
                        count.toFloat() / total)
                }
                if (!NativeSr.tile(handle, src, dest, x, y, step, pass == 1)) return false
                count++
            }
        }
        return true
    }
}
