package com.sonneto.naitoolandroid

import android.content.Context
import android.graphics.BitmapFactory
import androidx.exifinterface.media.ExifInterface
import android.net.Uri
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import java.io.File
import java.io.InputStream

internal data class Inspected(val file: File,val width: Int,val height: Int,val info: NaiData?,val description: String,
                              val webUi: String? = null, val png: Boolean = false, val comment: String? = null)

internal fun inspectMetadata(file: File): Inspected {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds=true }
    BitmapFactory.decodeFile(file.path,bounds)
    val w = bounds.outWidth
    val h = bounds.outHeight
    require(w>0 && h>0) { "无法识别图片，请选择 PNG、JPEG 或 WebP" }
    val png = bounds.outMimeType=="image/png"
    val fields = runCatching {
        if (png) pngFields(file) else {
            val exif = ExifInterface(file.path)
            listOf("Software" to ExifInterface.TAG_SOFTWARE,"Comment" to ExifInterface.TAG_USER_COMMENT,
                "Description" to ExifInterface.TAG_IMAGE_DESCRIPTION).mapNotNull { (key,tag) ->
                exif.getAttribute(tag)?.let { key to it }
            }.toMap()
        }
    }.getOrDefault(emptyMap())
    val direct = NaiData.read(fields)
    if (direct != null) return Inspected(file,w,h,direct,"NovelAI · " + if (png) "PNG 文本" else "EXIF",
        png = png, comment = fields["Comment"])
    val webUi = fields["parameters"]
    if (!webUi.isNullOrBlank()) webUiData(webUi)?.let {
        return Inspected(file,w,h,it,"SD WebUI · parameters",webUi,png,fields["Comment"])
    }
    if (png && w.toLong()*h in 152..24000000L) {
        val hidden = runCatching {
            val bitmap = requireNotNull(BitmapFactory.decodeFile(file.path))
            try {
                if (!bitmap.hasAlpha()) null else {
                    val column = IntArray(h)
                    val decoded = stealthFields(w*h) { i ->
                        if (i%h == 0) bitmap.getPixels(column,0,1,i/h,0,1,h)
                        column[i%h] ushr 24
                    }
                    NaiData.read(decoded)
                }
            } finally { bitmap.recycle() }
        }.getOrNull()
        if (hidden != null) return Inspected(file,w,h,hidden,"NovelAI · 透明通道",png = true, comment = hidden.raw)
    }
    val reason = when {
        png && w.toLong()*h>24000000L -> "图片过大，已跳过透明通道检查"
        fields.isNotEmpty() -> "未识别到有效的 NovelAI 参数"
        else -> "未找到生成元数据"
    }
    return Inspected(file,w,h,null,reason,webUi,png,fields["Comment"])
}

internal class Inspector(private val context: Context, private val scope: CoroutineScope, private val preferences: Preferences) {
    val models = PixaiFiles(context,scope)
    private val prefs = context.getSharedPreferences("tag-settings",0)
    var filter by mutableStateOf(TagFilter(prefs.getInt("general",70),prefs.getInt("character",90),
        prefs.getBoolean("characters",true),prefs.getBoolean("series",false),prefs.getBoolean("spaces",true),
        prefs.getBoolean("rating",false)))
        private set
    var visible by mutableStateOf(false)
    var image by mutableStateOf<Inspected?>(null)
        private set
    var status by mutableStateOf("")
        private set
    var error by mutableStateOf("")
        private set
    var predictions by mutableStateOf<List<Prediction>?>(null)
        private set
    var backend by mutableStateOf("")
        private set
    val busy get() = status.isNotEmpty()
    private val folder = File(context.cacheDir,"inspect").apply {
        mkdirs()
        listFiles()?.forEach { it.delete() }
    }

    fun settings(f: TagFilter) {
        filter = f
        prefs.edit().putInt("general",f.general).putInt("character",f.character)
            .putBoolean("characters",f.includeCharacters).putBoolean("series",f.includeSeries)
            .putBoolean("spaces",f.spaces).putBoolean("rating",f.includeRating).apply()
    }
    fun open(file: File? = null) {
        visible = true
        if (file != null) load { file.inputStream() }
    }
    fun select(uri: Uri) = load { requireNotNull(context.contentResolver.openInputStream(uri)) }
    fun clear() {
        if (busy) return
        image?.file?.delete()
        image=null
        error=""
        predictions=null
    }
    private fun load(source: () -> InputStream) {
        if (busy) return
        status="正在读取图片…"
        error=""
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val temp = File.createTempFile("inspect-", ".img",folder)
                    try {
                        source().buffered().use { input ->
                            temp.outputStream().use { output ->
                                val block=ByteArray(64*1024)
                                var size=0L
                                while (true) {
                                    val n=input.read(block)
                                    if (n<0) break
                                    size+=n
                                    require(size<=128L*1024*1024) { "图片文件超过 128 MB" }
                                    output.write(block,0,n)
                                }
                            }
                        }
                        inspectMetadata(temp)
                    } catch (e: Throwable) { temp.delete(); throw e }
                }
                image?.file?.delete()
                predictions=null
                image=result
            } catch (_: OutOfMemoryError) { error="图片太大，请先缩小尺寸" }
            catch (e: Exception) { error=if(e is IllegalArgumentException) e.message ?: "图片无效" else "图片读取失败，请重新选择" }
            finally { status="" }
        }
    }
    fun runTagger() {
        val source = image ?: return
        if (busy || models.busy || models.custom.busy || !models.configured) return
        error=""
        status="正在准备推理…"
        scope.launch {
            try {
                val result=LocalModels.predict(context,source.file,models,preferences) { status=it }
                predictions=result.predictions
                backend=result.backend
            } catch (_: OutOfMemoryError) { error="内存不足，请关闭其他应用后重试" }
            catch (_: LinkageError) { error="当前设备无法加载 ONNX 推理库" }
            catch (e: Exception) {
                error=when (e) {
                    is SecurityException -> "模型目录授权已失效，请重新选择"
                    is IllegalArgumentException, is IllegalStateException -> e.message ?: "请检查模型文件"
                    else -> "推理失败，请检查模型目录、可用内存和文件读取权限"
                }
            } finally { status="" }
        }
    }
}
