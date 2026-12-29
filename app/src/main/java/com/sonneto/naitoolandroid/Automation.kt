package com.sonneto.naitoolandroid

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

val defaultRetries = linkedMapOf(400 to 1, 401 to 1, 402 to 0, 403 to 1,
    429 to -1, 500 to 3, 502 to 3, 503 to 3)

data class AutomationSettings(
    val minMs: Long = 5000,
    val maxMs: Long = 15000,
    val limit: Int = 100,
    val retries: Map<Int, Int> = defaultRetries,
    val upscale: Boolean = false,
    val fastUpscale: Boolean = false,
    val upscaleTenths: Int = 20,
    val randomSize: Boolean = false,
    val sizePresets: List<String> = listOf("1024x1024", "1216x832", "832x1216"),
    val randomPrompt: Boolean = false,
    val styleOverride: StyleSettings? = null,
    val presetName: String = "",
    val postPreset: String = "",
    val randomVibe: Boolean = false
) {
    fun validate() {
        require(upscaleTenths in 10..40) { "超分倍率应为 1.0–4.0" }
        require(minMs in 500..3600000 && maxMs in minMs..3600000) { "等待时间应为 0.5–3600 秒，最大值不能小于最小值" }
        require(limit in 0..100000) { "请求次数应为 0–100000" }
        require(retries.values.all { it in -1..100000 }) { "重试次数应为 -1–100000" }
        require(sizePresets.distinct().size == sizePresets.size) { "候选尺寸重复" }
        sizePresets.forEach { automationSize(it) }
        styleOverride?.let {
            require(it.count in 1..10 && it.minimum >= 0) { "请检查风格词数量与最低出现次数" }
            require(!it.weighted || it.low <= it.high) { "请检查风格词权重范围" }
        }
    }

    fun nextDelay(random: Random = Random.Default) = random.nextLong(minMs, maxMs + 1)
    val countText get() = if (limit == 0) "不限次数" else "${limit.pretty()} 次"
    val delayText get() = if (minMs == maxMs) "${minMs / 1000.0} 秒" else "${minMs / 1000.0}–${maxMs / 1000.0} 秒"
}

data class AutoProgress(
    val limit: Int,
    val completed: Int = 0,
    val success: Int = 0,
    val waitUntil: Long? = null,
    val retryStatus: Int? = null,
    val stopping: Boolean = false,
    val upscaling: String? = null
) {
    val counter: String get() {
        val current = if (waitUntil == null) completed + 1 else completed
        return if (limit == 0) "$current/∞" else "${current.coerceAtMost(limit)}/$limit"
    }
    val remaining get() = if (limit > 0) (limit - completed).coerceAtLeast(0) else null
    val summary get() = "已请求 $completed 次 · 成功 $success 张 · 失败 ${completed - success} 次"
}

data class AutoResult(val state: AutoProgress, val error: Exception? = null)

// A stop interrupts the timer immediately. Once the POST is committed, finish saving its image.
class AutomationRun(val settings: AutomationSettings, shortcuts: List<Shortcut> = emptyList()) {
    // Freeze the pool for this run. Editing shortcuts must not silently change a paid batch.
    val shortcuts = shortcuts.filter { it.text.isNotBlank() }
    private val stopped = CompletableDeferred<Unit>()
    private var previousStatus: Int? = null
    private var consecutive = 0
    @Volatile private var submitted = false

    val stopping get() = stopped.isCompleted
    fun stop() { stopped.complete(Unit) }

    fun beforeSend() {
        if (stopped.isCompleted) throw CancellationException("已停止")
        submitted = true
    }

    private fun retry(status: Int): Boolean {
        consecutive = if (previousStatus == status) consecutive + 1 else 1
        previousStatus = status
        val allowed = settings.retries[status] ?: 0
        return allowed == -1 || consecutive <= allowed
    }

    suspend fun execute(progress: (AutoProgress) -> Unit, generate: suspend () -> Unit): AutoResult {
        settings.validate()
        var state = AutoProgress(settings.limit)
        while (!stopped.isCompleted) {
            currentCoroutineContext().ensureActive()
            submitted = false
            state = state.copy(waitUntil = null, retryStatus = null)
            progress(state)
            try {
                generate()
                state = state.copy(completed = state.completed + 1, success = state.success + 1)
                previousStatus = null
                consecutive = 0
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                if (!stopped.isCompleted) throw e
                break
            } catch (e: Exception) {
                if (submitted) state = state.copy(completed = state.completed + 1)
                if (!submitted || e !is ApiFailure || !retry(e.status)) return AutoResult(state, e)
                state = state.copy(retryStatus = e.status)
            }
            if (state.remaining == 0 || stopped.isCompleted) break
            val wait = settings.nextDelay()
            state = state.copy(waitUntil = System.nanoTime() / 1_000_000 + wait)
            progress(state)
            withTimeoutOrNull(wait) { stopped.await() }
        }
        return AutoResult(state.copy(stopping = stopped.isCompleted, waitUntil = null))
    }
}
