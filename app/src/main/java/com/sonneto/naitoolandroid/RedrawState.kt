package com.sonneto.naitoolandroid

import android.app.Application
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import java.io.File
import kotlin.math.*

internal enum class RedrawTool(val title: String) {
    BRUSH("画笔"), ERASER("橡皮"), RECT("矩形"), ERASE_RECT("矩形擦除"),
    MOVE_MASK("移动遮罩"), MOVE_IMAGE("移动底图"), PAN("平移视图")
}

internal data class RedrawResult(val record: Record, val file: File)

internal class RedrawState(private val app: Application, private val scope: CoroutineScope) {
    private val prefs = app.getSharedPreferences("redraw", 0)
    private val cache = File(app.cacheDir, "redraw")
    private val undo = ArrayDeque<RedrawFrame>()
    private val redo = ArrayDeque<RedrawFrame>()
    private val candidates = mutableStateListOf<RedrawResult>()
    private var pending: (() -> Unit)? by mutableStateOf(null)
    val replacing get() = pending != null
    var visible by mutableStateOf(false)
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
    var notice by mutableStateOf("")
    var dirty by mutableStateOf(false)
        private set
    var document by mutableStateOf<RedrawFrame?>(null)
        private set
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set
    var mode by mutableStateOf(RedrawMode.MASK)
        private set
    var tool by mutableStateOf(RedrawTool.BRUSH)
    var brush by mutableIntStateOf(prefs.getInt("brush", 20).coerceIn(1, 512))
    var overlay by mutableStateOf(true)
    var maskOnly by mutableStateOf(false)
    var axisLock by mutableStateOf(false)
    var imageLocked by mutableStateOf(false)
    var opacity by mutableIntStateOf(50)
    var resultIndex by mutableIntStateOf(0)
        private set
    val resultCount get() = candidates.size
    val selected get() = candidates.getOrNull(resultIndex)

    private var inpaint by mutableStateOf(saved("mask"))
    private var denoise by mutableStateOf(saved("denoise"))
    private var enhanceOptions by mutableStateOf<Options?>(null)
    private var prompt by mutableStateOf<Options?>(null)
    var maskStrength by mutableIntStateOf(prefs.getInt("maskStrength", 100).coerceIn(0, 100))
    var maskNoise by mutableIntStateOf(prefs.getInt("maskNoise", 0).coerceIn(0, 100))
    var denoiseStrength by mutableIntStateOf(prefs.getInt("denoiseStrength", 70).coerceIn(0, 100))
    var denoiseNoise by mutableIntStateOf(prefs.getInt("denoiseNoise", 0).coerceIn(0, 100))
    var magnitude by mutableIntStateOf(prefs.getInt("magnitude", 3).coerceIn(1, 5))
    var individual by mutableStateOf(prefs.getBoolean("individual", false))
    var enhanceStrength by mutableIntStateOf(prefs.getInt("enhanceStrength", 50).coerceIn(1, 99))
    var enhanceNoise by mutableIntStateOf(prefs.getInt("enhanceNoise", 0).coerceIn(0, 99))
    var amount by mutableStateOf(EnhanceScale.entries.getOrNull(prefs.getInt("amount", 1)) ?: EnhanceScale.HALF_MORE)

    private fun saved(key: String): Options {
        val defaults = Options(model = models[2])
        return runCatching {
            val raw = prefs.getString(key, null) ?: return defaults
            json.fromJson(raw, Options::class.java).also { it.validate() }
        }.getOrDefault(defaults)
    }

    private fun protectDimensions(): Boolean {
        val raw = app.getSharedPreferences("settings", 0).getString("protect", null) ?: return false
        val p = runCatching { json.fromJson(raw, Protection::class.java) }.getOrNull() ?: return false
        return p.enabled && p.dimensions
    }

    fun saveSettings() {
        prefs.edit().putInt("brush", brush)
            .putString("mask", json.toJson(inpaint)).putString("denoise", json.toJson(denoise))
            .putInt("maskStrength", maskStrength).putInt("maskNoise", maskNoise)
            .putInt("denoiseStrength", denoiseStrength).putInt("denoiseNoise", denoiseNoise)
            .putInt("magnitude", magnitude).putBoolean("individual", individual)
            .putInt("enhanceStrength", enhanceStrength).putInt("enhanceNoise", enhanceNoise)
            .putInt("amount", amount.ordinal).apply()
    }

    fun settings(base: Options): Options {
        val params = when (mode) {
            RedrawMode.MASK -> inpaint
            RedrawMode.DENOISE -> denoise
            RedrawMode.ENHANCE -> enhanceOptions ?: base
        }
        val text = prompt ?: base
        return params.copy(positive = text.positive, negative = text.negative, stylePrompt = text.stylePrompt,
            roles = text.roles, refs = base.refs, sm = false)
    }

    fun changeSettings(value: Options) {
        val safe = value.clearPrompts().copy(width = 832, height = 1216, sm = false)
        when (mode) {
            RedrawMode.MASK -> inpaint = if (safe.model in infillModels) safe else safe.withModel(models.first())
            RedrawMode.DENOISE -> denoise = safe
            RedrawMode.ENHANCE -> enhanceOptions = safe
        }
    }

    fun changePrompt(value: Options?) { prompt = value }
    val ownPrompt get() = prompt != null

    fun importParameters(base: Options) {
        val file = document?.source ?: return
        work {
            val info = withContext(Dispatchers.IO) { inspectMetadata(file).info }
            require(info != null) { "未识别到生成参数，可发送至检视页反推标签" }
            val imported = info.apply(base, info.parts - Part.SIZE, useActual = false, append = false)
            changeSettings(imported)
            changePrompt(imported.copy(stylePrompt = ""))
            notice = "已将底图参数导入当前重绘工作区，请检查提示词与种子。"
        }
    }

    fun switch(target: RedrawMode) {
        if (busy || selected != null) return
        mode = target
        tool = when (mode) {
            RedrawMode.MASK -> RedrawTool.BRUSH
            RedrawMode.DENOISE -> if (imageLocked) RedrawTool.PAN else RedrawTool.MOVE_IMAGE
            RedrawMode.ENHANCE -> RedrawTool.PAN
        }
        maskOnly = false
        overlay = true
        error = ""
    }

    fun request(base: Options, randomSeed: Boolean = false): RedrawRequest? {
        val doc = document ?: return null
        val current = settings(base)
        val (strength, noise) = when (mode) {
            RedrawMode.MASK -> maskStrength to maskNoise
            RedrawMode.DENOISE -> denoiseStrength to denoiseNoise
            RedrawMode.ENHANCE -> if (individual) enhanceStrength to enhanceNoise else enhanceValues(magnitude)
        }
        val scale = EnhanceScale.preferred(doc.originalSize, current.v5, amount)
        return RedrawRequest(doc, mode, if (randomSeed) current.copy(seed = "0") else current,
            strength / 100.0, noise / 100.0, scale)
    }

    private fun work(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        notice = ""
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (_: OutOfMemoryError) { error = "图片过大，请先缩小尺寸再试" }
            catch (e: IllegalArgumentException) { error = e.message ?: "图片或参数无效" }
            catch (_: Exception) { error = "图片处理失败，请检查文件格式与存储空间" }
            finally { busy = false }
        }
    }

    private fun replace(action: () -> Unit) {
        if (busy) return
        visible = true
        if (dirty || selected != null) pending = action else action()
    }

    fun confirmReplace(confirm: Boolean) {
        val action = pending
        pending = null
        if (confirm) action?.invoke()
    }

    fun open() { visible = true }
    fun open(file: File) = replace { load(file, RedrawMode.MASK) }
    fun openEnhance(file: File) = replace { load(file, RedrawMode.ENHANCE) }
    fun openImported(file: File, params: Options) = replace { load(file, RedrawMode.MASK, imported = params) }
    fun open(uri: Uri) = replace { load(null, RedrawMode.MASK, uri) }

    fun clear() = replace {
        reset()
        document = null
        notice = ""
        error = ""
        cache.listFiles()?.forEach { it.delete() }
    }

    private fun reset() {
        undo.clear()
        redo.clear()
        discard()
        dirty = false
        canUndo = false
        canRedo = false
        enhanceOptions = null
        prompt = null
        imageLocked = false
    }

    private fun read(uri: Uri): File {
        cache.mkdirs()
        val file = File.createTempFile("source-", ".img", cache)
        try {
            requireNotNull(app.contentResolver.openInputStream(uri)) { "无法读取图片" }.buffered().use { input ->
                file.outputStream().buffered().use { output ->
                    val buffer = ByteArray(65536)
                    var total = 0
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        require(total <= 128 * 1024 * 1024) { "图片文件超过 128 MB" }
                        output.write(buffer, 0, n)
                    }
                }
            }
            return file
        } catch (e: Throwable) {
            file.delete()
            throw e
        }
    }

    private fun decode(file: File): Bitmap {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            require(w in 1..8192 && h in 1..8192 && w.toLong() * h <= REDRAW_PIXELS) {
                "底图过大，请先缩小到 8,388,608 像素以内，单边不超过 8192"
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        }.also { it.density = Bitmap.DENSITY_NONE }
    }

    private fun load(file: File?, target: RedrawMode, uri: Uri? = null, imported: Options? = null) {
        work {
            val next = withContext(Dispatchers.IO) {
                val source = file ?: read(requireNotNull(uri))
                try {
                    val image = decode(source)
                    val size = importCanvasSize(SrSize(image.width, image.height), protectDimensions())
                    RedrawFrame(image, size, source = source)
                } catch (e: Throwable) {
                    if (file == null) source.delete()
                    throw e
                }
            }
            reset()
            document = next
            // switch() is intentionally locked while a file is loading.
            mode = target
            if (imported != null) {
                changeSettings(imported)
                changePrompt(imported)
            }
            tool = if (target == RedrawMode.MASK) RedrawTool.BRUSH else RedrawTool.PAN
            maskOnly = false
            overlay = true
            if (next.originalSize != next.size && target != RedrawMode.ENHANCE) {
                notice = "底图 ${next.originalSize} 已居中，提交画布内区域。可调整画布或适配底图。"
            }
            withContext(Dispatchers.IO) { cache.listFiles()?.filter { it != next.source }?.forEach { it.delete() } }
        }
    }

    private fun trimHistory() {
        val retained = mutableSetOf<Bitmap>()
        document?.image?.let(retained::add)
        var bytes = 0L
        var count = 0
        for (index in undo.indices.reversed()) {
            val frame = undo[index]
            if (retained.add(frame.image)) bytes += frame.image.allocationByteCount
            bytes += frame.size.pixels / 8
            if (++count > 32 || bytes > 48 * 1024 * 1024) {
                repeat(index + 1) { undo.removeFirst() }
                break
            }
        }
        canUndo = undo.isNotEmpty()
        canRedo = redo.isNotEmpty()
    }

    fun commit(next: RedrawFrame) {
        val old = document ?: return
        if (old == next) return
        undo.addLast(old)
        redo.clear()
        document = next
        dirty = true
        error = ""
        notice = ""
        trimHistory()
    }

    fun undo() {
        if (busy || selected != null || undo.isEmpty()) return
        document?.let(redo::addLast)
        document = undo.removeLast()
        dirty = true
        trimHistory()
    }

    fun redo() {
        if (busy || selected != null || redo.isEmpty()) return
        document?.let(undo::addLast)
        document = redo.removeLast()
        dirty = true
        trimHistory()
    }

    fun fitImage() {
        val doc = document ?: return
        work {
            val image = withContext(Dispatchers.Default) {
                val fit = min(doc.size.width.toDouble() / doc.image.width, doc.size.height.toDouble() / doc.image.height)
                Bitmap.createScaledBitmap(doc.image, max(1, (doc.image.width * fit).roundToInt()),
                    max(1, (doc.image.height * fit).roundToInt()), true)
            }
            commit(RedrawFrame(image, doc.size, mask = doc.mask))
        }
    }

    fun result(record: Record, file: File) {
        candidates.add(RedrawResult(record, file))
        resultIndex = candidates.lastIndex
        notice = ""
        error = ""
    }

    fun stepResult(delta: Int) {
        if (!busy && candidates.isNotEmpty()) resultIndex = (resultIndex + delta).mod(candidates.size)
    }

    fun discard() {
        candidates.clear()
        resultIndex = 0
    }

    fun applyResult() {
        val item = selected ?: return
        val doc = document ?: return
        work {
            val updated = withContext(Dispatchers.Default) {
                val image = decode(item.file)
                if (mode == RedrawMode.ENHANCE) {
                    val size = importCanvasSize(SrSize(image.width, image.height), protectDimensions())
                    RedrawFrame(image, size, source = item.file)
                } else doc.applyResult(image, item.file)
            }
            discard()
            commit(updated)
            notice = "结果已应用到底图，可撤销。原始结果保留在历史记录中。"
        }
    }

    fun inspect(send: (File) -> Unit) {
        val doc = document ?: return
        val current = selected?.file ?: doc.source
        if (current != null && current.isFile) {
            visible = false
            send(current)
            return
        }
        work {
            val source = withContext(Dispatchers.IO) {
                cache.mkdirs()
                File.createTempFile("composite-", ".png", cache).also { file ->
                    file.outputStream().buffered().use { require(doc.image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                }
            }
            visible = false
            send(source)
        }
    }

    fun export(uri: Uri, mask: Boolean) {
        val doc = document ?: return
        work {
            withContext(Dispatchers.IO) {
                val image = if (mask) doc.mask.requestBitmap() else doc.composite()
                try {
                    requireNotNull(app.contentResolver.openOutputStream(uri)) { "无法写入目标文件" }.use {
                        require(image.compress(Bitmap.CompressFormat.PNG, 100, it)) { "编码失败" }
                    }
                } finally { image.recycle() }
            }
            notice = if (mask) "已保存请求遮罩" else "已保存画布"
        }
    }
}
