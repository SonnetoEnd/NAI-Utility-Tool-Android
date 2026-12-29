package com.sonneto.naitoolandroid

import android.content.*
import android.app.Application
import android.app.ActivityManager
import android.os.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal data class TagResult(val predictions: List<Prediction>, val backend: String)

// Never overlap the tagger and local upscaler. A retained model has an explicit
// owner and is evicted on backend change, pressure, failure or switch to another task.
internal object LocalModels {
    private val gate = Mutex()
    private val cleanup = CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private var connection: TagConnection? = null
    private var sr: SrSession? = null

    private class TagConnection(private val context: Application) : ServiceConnection {
        private val ready = CountDownLatch(1)
        @Volatile var remote: ITagger? = null
        private var bound=false
        fun connect(): ITagger {
            bound=context.bindService(Intent(context,TaggerService::class.java),this,Context.BIND_AUTO_CREATE)
            check(bound && ready.await(12,TimeUnit.SECONDS)) { "反推服务启动超时" }
            return checkNotNull(remote) { "无法启动反推服务" }
        }
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            remote=ITagger.Stub.asInterface(service)
            ready.countDown()
        }
        override fun onServiceDisconnected(name: ComponentName) { remote=null }
        override fun onBindingDied(name: ComponentName) { remote=null; ready.countDown() }
        override fun onNullBinding(name: ComponentName) { ready.countDown() }
        fun close() {
            try { remote?.releaseModel() } catch (_: RemoteException) {}
            finally { if (bound) context.unbindService(this) }
        }
    }

    private fun dropTagger() {
        val old=connection
        connection=null
        old?.close()
    }
    private fun dropSr() {
        val old=sr
        sr=null
        if (old!=null) NativeSr.close(old.handle)
    }
    fun release() {
        cleanup.launch { gate.withLock { dropSr(); dropTagger() } }
    }
    private fun service(app: Context): ITagger {
        connection?.remote?.takeIf { it.asBinder().isBinderAlive }?.let { return it }
        dropTagger()
        return TagConnection(app.applicationContext as Application).also { connection=it }.connect()
    }

    suspend fun predict(context: Context, image: File, files: PixaiFiles, prefs: Preferences,
                        progress: (String)->Unit): TagResult = withContext(Dispatchers.IO) {
        gate.withLock {
            dropSr()
            val custom = files.custom.enabled
            val gpu=prefs.taggerGpu && !custom
            val keep=!prefs.unloadModels
            var success=false
            try {
                progress("正在校验模型和标签表…")
                if (custom) return@withLock files.custom.useModel(coroutineContext.job) { fd, labels, hash ->
                    progress("ONNX Runtime · CPU 正在反推…")
                    val scores = service(context).classifyExternal(fd, hash, image.absolutePath, labels.size, keep)
                    require(scores.size == labels.size) { "模型与标签表不匹配" }
                    val result = labels.mapIndexed { i, t -> Prediction(t, scores[i]) }.sortedByDescending { it.score }
                    success = true
                    TagResult(result, "ONNX CPU · ${files.custom.name}")
                }
                files.withInputs(coroutineContext.job) { fd, labels ->
                    val worker=service(context)
                    fun score(useGpu: Boolean) = worker.classify(fd,image.absolutePath,useGpu,keep)
                    progress(if (gpu) "GPU · OpenCL 正在反推…" else "CPU 正在反推…")
                    var backend=if (gpu) "GPU · OpenCL" else "CPU"
                    val scores=try { score(gpu) } catch (e: UnsupportedOperationException) {
                        if (!gpu) throw e
                        backend="CPU · GPU 不可用"
                        progress("OpenCL 不可用，正在使用 CPU 反推…")
                        score(false)
                    }
                    check(scores.size==labels.size)
                    val result=labels.mapIndexed { i,t -> Prediction(t,scores[i]) }.sortedByDescending { it.score }
                    success=true
                    TagResult(result,backend)
                }
            } catch (_: RemoteException) {
                throw IllegalStateException("反推进程因内存压力或驱动异常中止，请稍后重试或切换到 CPU")
            } finally {
                if (!success || !keep || prefs.unloadModels || !custom && gpu!=prefs.taggerGpu) dropTagger()
            }
        }
    }

    suspend fun externalUpscale(app: Application, model: ExternalOnnx, src: SrImage, dest: SrSize, file: File,
                                cancelled: () -> Boolean, report: (String, Float) -> Unit): String =
        withContext(Dispatchers.IO) {
            gate.withLock {
                dropSr()
                val prefs = app.getSharedPreferences("preferences", 0)
                val keep = !prefs.getBoolean("unloadModels", true)
                val token = coroutineContext.job
                var success = false
                try {
                    sizeLimit(src.size, dest, false)?.let { throw IllegalArgumentException(it) }
                    checkSrMemory(app, (src.size.pixels + dest.pixels) * 4)
                    report("正在校验 ONNX 模型…", 0f)
                    model.useModel(token, cancelled) { fd, _, hash ->
                        if (cancelled()) throw CancellationException()
                        report("正在加载 ONNX 模型…", 0f)
                        val update = report
                        val progress = object : IOnnxProgress.Stub() {
                            override fun report(fraction: Float): Boolean {
                                if (!token.isActive || cancelled()) return false
                                update(if (fraction >= .99f) "正在编码 PNG…" else "ONNX · CPU · ${(fraction * 100).toInt()}%", fraction)
                                return true
                            }
                        }
                        val scale = service(app).upscaleExternal(fd, hash, src.file.absolutePath, file.absolutePath,
                            dest.width, dest.height, keep, progress)
                        if (scale == 0 || cancelled()) throw CancellationException()
                        success = true
                        "${model.name} · 原生 ${scale}× · CPU"
                    }
                } catch (_: RemoteException) {
                    throw IllegalArgumentException("ONNX 进程因内存压力或模型异常中止，请尝试更小的模型")
                } finally {
                    if (!success || !keep || prefs.getBoolean("unloadModels", true)) dropTagger()
                }
            }
        }

    private data class SrSession(val fast: Boolean, val gpu: Boolean, val handle: Long)
    suspend fun hasRetainedUpscaler() = gate.withLock { sr!=null }

    suspend fun <T> withUpscaler(context: Context, bitmapBytes: Long, work: suspend ()->T): T = gate.withLock {
        dropTagger()
        try {
            checkSrMemory(context, bitmapBytes+128*MIB)
            work()
        } catch (e: Throwable) {
            dropSr()
            throw e
        }
    }

    fun checkSrMemory(context: Context, extra: Long=0) {
        val mem=ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(mem)
        require(!mem.lowMemory && mem.availMem >= MemoryBudget(mem.totalMem,mem.threshold).reserve+extra) {
            "可用内存不足，已停止本地超分。请稍后重试。"
        }
    }

    // Called only inside withUpscaler, after the source and destination are allocated.
    suspend fun upscale(context: Context, fast: Boolean, gpu: Boolean,
                        run: suspend (Long)->Boolean): Boolean {
        if (sr?.fast!=fast || sr?.gpu!=gpu) dropSr()
        val handle=sr?.handle ?: NativeSr.open(context.assets,fast,gpu)
        if (handle==0L) return false
        sr=SrSession(fast,gpu,handle)
        var success=false
        try {
            success=run(handle)
            return success
        } finally {
            if (!success || context.getSharedPreferences("preferences",0).getBoolean("unloadModels",true)) dropSr()
        }
    }
}

