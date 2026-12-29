package com.sonneto.naitoolandroid

import ai.onnxruntime.*
import android.app.ActivityManager
import android.app.Service
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Log
import java.io.Closeable
import java.io.File
import java.nio.FloatBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal object NativePixai {
    init { System.loadLibrary("MNN") }
    external fun open(plan: ByteArray, fd: Int): Long
    external fun score(handle: Long, input: FloatBuffer): FloatArray?
    external fun close(handle: Long)
}

private abstract class Classifier(val gpu: Boolean) : Closeable {
    abstract fun score(input: FloatBuffer): FloatArray
}

private class OpenCl(plan: ByteArray, model: ParcelFileDescriptor) : Classifier(true) {
    private val handle = NativePixai.open(plan,model.fd).also { check(it != 0L) }
    override fun score(input: FloatBuffer) = checkNotNull(NativePixai.score(handle,input))
    override fun close() = NativePixai.close(handle)
}

private class Cpu(model: ParcelFileDescriptor) : Classifier(false) {
    private val env = OrtEnvironment.getEnvironment()
    private val session = OrtSession.SessionOptions().use { opts ->
        opts.setIntraOpNumThreads(4)
        opts.setInterOpNumThreads(1)
        opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
        opts.addConfigEntry("session.disable_prepacking","1")
        opts.setCPUArenaAllocator(false)
        val path = "/proc/self/fd/${model.fd}"
        if (runCatching { File(path).inputStream().use { it.channel.size() == pixaiGraph.length } }.getOrDefault(false)) {
            env.createSession(path,opts)
        } else {
            ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(model.fileDescriptor)).use {
                env.createSession(it.channel.map(FileChannel.MapMode.READ_ONLY,0,pixaiGraph.length),opts)
            }
        }
    }
    override fun score(input: FloatBuffer): FloatArray =
        OnnxTensor.createTensor(env,input,longArrayOf(1,3,SIDE.toLong(),SIDE.toLong())).use { tensor ->
            session.run(mapOf("input" to tensor),setOf("prediction")).use {
                val scores = (it[0] as OnnxTensor).floatBuffer
                FloatArray(scores.remaining()).also { dst -> scores.get(dst) }
            }
        }
    override fun close() = session.close()
}

// This bound service runs in :tagger, never in the UI/automation process.
// Session creation, inference and disposal are serialized, including pressure callbacks.
class TaggerService : Service() {
    private val lock = Any()
    @Volatile private var current: Classifier? = null
    @Volatile private var external: OnnxWorker? = null
    @Volatile private var running: InferencePlan? = null
    private val active get() = running != null
    @Volatile private var discard = false
    private val manager by lazy { getSystemService(ActivityManager::class.java) }
    private fun memory() = ActivityManager.MemoryInfo().also { manager.getMemoryInfo(it) }
    private val budget by lazy { memory().let { MemoryBudget(it.totalMem,it.threshold) } }
    private val monitor = Executors.newSingleThreadScheduledExecutor()
    private fun clear() {
        val custom = external
        external = null
        custom?.close()
        val old = current
        current = null
        old?.close()
    }
    private fun pressure() {
        discard = true
        if (!active && !monitor.isShutdown) {
            try {
                monitor.execute { synchronized(lock) { if (discard) clear() } }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                // onDestroy already took responsibility for disposal.
            }
        }
    }
    private var previousPlan: InferencePlan? = null
    private var ticks = 0
    private var pressureHigh = false
    private fun guard() {
        val plan = running ?: return
        if (previousPlan !== plan) {
            previousPlan = plan
            ticks = 0
        }
        val proc = InferenceMemory.available()
        val rss = InferenceMemory.rss() ?: 0
        val checkSystem = ticks++ % 8 == 0
        if (checkSystem) pressureHigh = InferenceMemory.pressure()?.high == true
        val system = if (checkSystem || proc == null) runCatching { memory() }.getOrNull() else null
        val available = minOf(proc ?: Long.MAX_VALUE, system?.availMem ?: Long.MAX_VALUE)
        val floor = if (pressureHigh) budget.reserve + 128*MIB else plan.floor
        val stop = available == Long.MAX_VALUE || system?.lowMemory == true || budget.mustStop(available,rss,floor)
        // Native allocations are not interruptible. Only terminate our dedicated worker.
        if (stop && running === plan && android.app.Application.getProcessName() == "$packageName:tagger") {
            Log.w("NaiMemory","stop availMiB=${available/MIB} rssMiB=${rss/MIB} floorMiB=${floor/MIB} highPSI=$pressureHigh low=${system?.lowMemory}")
            Process.killProcess(Process.myPid())
        }
    }
    override fun onCreate() {
        super.onCreate()
        monitor.scheduleWithFixedDelay({ guard() },25,25,TimeUnit.MILLISECONDS)
        monitor.scheduleWithFixedDelay({
            if (!active && (current != null || external != null) && memory().let { it.lowMemory || it.availMem < budget.reserve+512*MIB })
                pressure()
        },3,3,TimeUnit.SECONDS)
    }
    @Deprecated("Android memory pressure callback")
    override fun onLowMemory() { super.onLowMemory(); pressure() }
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= 10 && level != 20) pressure()
    }
    private fun <T> runExternal(model: ParcelFileDescriptor, signature: String, retain: Boolean,
                                bitmapBytes: Long, infer: (OnnxWorker) -> T): T = model.use { fd ->
        synchronized(lock) {
            if (current != null || external?.signature != signature || discard) clear()
            discard = false
            val length = fd.statSize
            require(length in 1..MAX_ONNX_BYTES) { "模型文件大小无效" }
            val sample = InferenceMemory.sample(manager)
            val load = if (external == null) length + length / 4 else 0L
            val extra = (if (sample.pressure?.high == true) 512 else 256) * MIB
            val plan = InferencePlan(budget.reserve, budget.reserve + load + bitmapBytes + extra, false)
            if (!plan.accepts(sample)) {
                clear()
                throw IllegalArgumentException("可用内存不足，当前模型需要约 ${plan.requiredMiB} MiB 可用内存")
            }
            running = plan
            var success = false
            try {
                val worker = external ?: OnnxWorker(fd, signature).also { external = it }
                infer(worker).also { success = true }
            } catch (e: IllegalArgumentException) {
                throw e
            } catch (_: OutOfMemoryError) {
                throw IllegalArgumentException("ONNX 推理内存不足，请更换较小的模型")
            } catch (_: Throwable) {
                throw IllegalArgumentException("ONNX 推理失败，请检查输入输出格式、模型兼容性和图片")
            } finally {
                try { if (!success || !retain || discard) clear() } finally { running = null }
            }
        }
    }

    private val binder = object : ITagger.Stub() {
        override fun releaseModel() = synchronized(lock) { clear() }
        override fun classifyExternal(model: ParcelFileDescriptor, signature: String, image: String,
                                      count: Int, retain: Boolean): FloatArray =
            runExternal(model, signature, retain, 0L) { worker ->
                require(count in 1..MAX_TAG_COUNT)
                worker.classify(File(image), count)
            }

        override fun upscaleExternal(model: ParcelFileDescriptor, signature: String, image: String, output: String,
                                     width: Int, height: Int, retain: Boolean, progress: IOnnxProgress): Int =
            runExternal(model, signature, retain, width.toLong() * height * 8) { worker ->
                worker.upscale(File(image), File(output), SrSize(width, height)) { progress.report(it) }
            }

        override fun classify(model: ParcelFileDescriptor, image: String, gpu: Boolean, retain: Boolean): FloatArray =
            model.use { fd -> synchronized(lock) {
                if (external != null || current?.gpu != gpu || discard) clear()
                discard = false
                val warm = current != null
                val (sample, plan) = InferenceMemory.preflight(manager,budget,gpu,warm)
                val backend = if (gpu) "GPU" else "CPU"
                val canStart = plan.accepts(sample)
                Log.i("NaiMemory","backend=$backend warm=$warm mode=${sample.compression.name} source=${sample.compression.source} " +
                    "availMiB=${sample.available/MIB} needMiB=${plan.requiredMiB} floorMiB=${plan.floor/MIB} " +
                    "low=${sample.low} psi=${sample.pressure} adaptive=${plan.adaptive} start=$canStart")
                if (!canStart) {
                    clear()
                    val reason = if (sample.low) "系统报告低内存" else "可用内存不足"
                    throw IllegalStateException("$reason，已暂停 $backend 反推。可用 ${sample.available/MIB} MiB，需要 ${plan.requiredMiB} MiB。")
                }
                running = plan
                var success = false
                try {
                    val input = pixels(File(image))
                    val engine = current ?: (if (gpu) OpenCl(assets.open("pixai.graph").use { it.readBytes() },fd)
                        else Cpu(fd)).also { current=it }
                    val scores=engine.score(input)
                    check(scores.size==13461 && scores.all { it in 0f..1f })
                    success = true
                    scores
                } catch (_: OutOfMemoryError) {
                    throw IllegalStateException("反推内存不足，请稍后重试")
                } catch (e: Throwable) {
                    if (gpu) throw UnsupportedOperationException("本机 OpenCL 不可用")
                    throw IllegalStateException("CPU 推理失败，请检查模型与图片")
                } finally {
                    try { if (!success || !retain || discard) clear() } finally { running=null }
                }
            } }
    }
    override fun onBind(intent: Intent) = binder
    override fun onDestroy() {
        monitor.shutdownNow()
        synchronized(lock) { clear() }
        super.onDestroy()
    }
}

