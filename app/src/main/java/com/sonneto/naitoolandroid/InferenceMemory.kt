package com.sonneto.naitoolandroid

import android.app.ActivityManager
import android.system.Os
import java.io.File

internal const val MIB = 1024L * 1024

internal data class MemoryPressure(val some: Double, val full: Double) {
    val quiet get() = some < 2.0 && full < 0.5
    val high get() = some >= 10.0 || full >= 3.0
}

internal data class Compression(val name: String, val active: Boolean, val source: String) {
    companion object {
        val unknown = Compression("未检测到 MemComp", false, "none")
    }
}

internal data class MemorySample(
    val available: Long, val low: Boolean, val compression: Compression, val pressure: MemoryPressure?
)

internal data class InferencePlan(val floor: Long, val required: Long, val adaptive: Boolean) {
    fun accepts(sample: MemorySample) = !sample.low && sample.available >= required
    val requiredMiB get() = (required + MIB - 1) / MIB
}

internal data class MemoryBudget(val total: Long, val threshold: Long) {
    val reserve = maxOf(threshold + 128*MIB, (total/16).coerceIn(512*MIB,1280*MIB))
    fun mustStop(available: Long, rss: Long, floor: Long = reserve) =
        available < floor || rss > (total/4).coerceIn(2400*MIB, 3584*MIB)

    // Compressed pages are already accounted for. Never add their original size to free RAM.
    fun plan(sample: MemorySample, gpu: Boolean, warm: Boolean, previous: MemorySample? = null): InferencePlan {
        val stable = previous != null && !previous.low && previous.compression == sample.compression &&
            sample.available >= previous.available - 64*MIB && previous.pressure?.quiet != false
        val adaptive = !warm && !sample.low && total >= 8*1024*MIB && sample.compression.active &&
            sample.pressure?.quiet != false && stable
        // Keep at least 256 MiB above Android's warning level in adaptive mode.
        val floor = if (adaptive) minOf(reserve, maxOf(threshold + 256*MIB,
            (total/20).coerceIn(704*MIB, 1024*MIB))) else reserve
        val extra = when {
            warm -> 128
            adaptive && gpu -> 1280
            else -> 1536
        }
        val caution = when {
            sample.pressure?.high == true -> 256
            adaptive && sample.pressure == null -> 96
            else -> 0
        }
        return InferencePlan(floor, floor + (extra + caution)*MIB, adaptive)
    }
}

internal object InferenceMemory {
    private fun read(path: String): String? = runCatching {
        File(path).bufferedReader().use { it.readText().trim() }
    }.getOrNull()

    private fun field(text: String?, key: String): Long? = text?.lineSequence()
        ?.firstOrNull { it.startsWith("$key:") }?.substringAfter(':')?.trim()?.substringBefore(' ')
        ?.toLongOrNull()?.takeIf { it in 0..Long.MAX_VALUE/1024 }?.times(1024)

    fun parsePressure(text: String?): MemoryPressure? {
        fun avg(type: String) = text?.lineSequence()?.firstOrNull { it.startsWith("$type ") }
            ?.substringAfter("avg10=", "")?.substringBefore(' ')?.toDoubleOrNull()?.takeIf { it in 0.0..100.0 }
        return MemoryPressure(avg("some") ?: return null, avg("full") ?: return null)
    }

    // sysfs may be readable by adb but denied to an ordinary app under SELinux.
    fun detect(release: String, meminfo: String?, readNode: (String) -> String?): Compression {
        for ((node, name) in listOf("memcomp" to "MemComp", "memcompress" to "MemCompress")) {
            val raw = readNode("/sys/kernel/mm/$node/stat") ?: continue
            val data = raw.trim().split(Regex("\\s+")).map { it.toLongOrNull() ?: return Compression.unknown }
            if (data.size != 3 || data.any { it < 0 }) return Compression.unknown
            return Compression(name, data.first() > 0 && data.last() > 0, "sysfs")
        }
        if (!release.contains("-Haruhi-")) return Compression.unknown
        if (field(meminfo, "SwapTotal") == 0L && (field(meminfo, "Zswapped") ?: 0) > 0L)
            return Compression("MemComp", true, "Zswapped")
        if (release.endsWith("-Haruhi-26w37f") && field(meminfo, "SwapTotal") == 0L &&
            (field(readNode("/proc/self/status"), "VmSwap") ?: 0) > 0L)
            return Compression("MemCompress", true, "VmSwap")
        return Compression("Haruhi · 压缩状态未确认", false, "uname")
    }

    fun pressure() = parsePressure(read("/proc/pressure/memory"))
    fun available() = field(read("/proc/meminfo"), "MemAvailable")
    fun rss() = field(read("/proc/self/status"), "VmRSS")

    fun sample(manager: ActivityManager): MemorySample {
        val android = ActivityManager.MemoryInfo().also { manager.getMemoryInfo(it) }
        val info = read("/proc/meminfo")
        val release = runCatching { Os.uname().release }.getOrNull().orEmpty()
        return MemorySample(minOf(android.availMem, field(info, "MemAvailable") ?: Long.MAX_VALUE),
            android.lowMemory, detect(release, info, ::read), pressure())
    }

    // Called off the main thread at cold start and for a settings snapshot.
    fun preflight(manager: ActivityManager, budget: MemoryBudget, gpu: Boolean, warm: Boolean): Pair<MemorySample, InferencePlan> {
        val first = sample(manager)
        if (warm || first.low || !first.compression.active || first.pressure?.quiet == false)
            return first to budget.plan(first, gpu, warm)
        Thread.sleep(150)
        val next = sample(manager)
        return next to budget.plan(next, gpu, warm, first)
    }
}
