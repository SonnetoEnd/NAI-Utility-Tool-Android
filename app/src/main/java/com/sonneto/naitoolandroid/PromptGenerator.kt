package com.sonneto.naitoolandroid

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.google.gson.JsonParser
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSource

private const val OFFICIAL_TEXT_URL = "https://text.novelai.net/oa/v1/chat/completions"
private const val OPUS_MODEL = "xialong-v1"
private const val STANDARD_MODEL = "glm-4-6"

internal enum class PromptMode(val label: String, val rule: String) {
    TAGS("Booru Tag", "Use only short Booru tags separated by a comma and a space. Use spaces inside tags."),
    MIXED("Booru Tag + 自然语言", "Start with short Booru tags, then a short English description. " +
        "Separate all tags and the description by a comma and a space. Use spaces inside tags."),
    NATURAL("自然语言", "Write one concise English sentence or phrase without tag lists.")
}

// Preserve the account indices so the router can use the corresponding API keys.
internal fun List<Balance?>.promptAccounts(): List<Balance?> {
    val now = System.currentTimeMillis()
    val eligible = map { balance ->
        balance?.takeIf { it.active && it.tier > 0 && (it.expires == null || it.expires > now) }
    }
    return if (eligible.any { it?.opus == true }) eligible.map { it?.takeIf { b -> b.opus } } else eligible
}

internal fun buildPromptRequest(idea: String, mode: PromptMode, model: String): Request {
    require(model == OPUS_MODEL || model == STANDARD_MODEL)
    require(idea.isNotBlank() && idea.length <= 12000) { "请填写不超过 12000 字的画面描述" }
    val instruction = """
        Convert the visual idea inside <idea> into one English NovelAI image prompt.
        Preserve the subject, action, scene, mood and composition. Fill gaps only with useful visual details.
        Omit quality tags, negative prompts, ratings, artist and model names, explanations and Markdown.
        Return a single prompt with no trailing comma, wrapped on both sides in four asterisks.
        ${mode.rule}
        <idea>
    """.trimIndent() + "\n" + idea.trim() + "\n</idea>"
    val payload = json.toJson(mapOf(
        "model" to model, "messages" to listOf(mapOf("role" to "user", "content" to instruction)),
        "temperature" to .7, "top_p" to .95, "max_tokens" to 320, "stream" to true
    ))
    return Request.Builder().url(OFFICIAL_TEXT_URL).header("Accept", "text/event-stream")
        .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType())).build()
}

internal fun parseGeneratedPrompt(source: BufferedSource): String {
    val result = StringBuilder()
    val maxLine = 65536L
    var read = 0
    while (!source.exhausted()) {
        val end = source.indexOf(10.toByte(), 0, maxLine)
        if (end < 0 && source.buffer.size >= maxLine) throw IOException("回复行过长")
        val line = if (end < 0) source.readUtf8() else source.readUtf8LineStrict(maxLine)
        read += line.length + 1
        if (read > 1_000_000) throw IOException("回复过长")
        if (!line.startsWith("data:")) continue
        val raw = line.removePrefix("data:").trim()
        if (raw == "[DONE]") break
        val frame = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull() ?: continue
        if (frame.has("error")) throw IOException("提示词生成中断")
        val choice = frame["choices"]?.takeIf { it.isJsonArray }?.asJsonArray?.firstOrNull()
            ?.takeIf { it.isJsonObject }?.asJsonObject ?: continue
        val delta = choice["delta"]?.takeIf { it.isJsonObject }?.asJsonObject?.get("content")
        val text = (delta?.takeIf { it.isJsonPrimitive } ?: choice["text"])
            ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: continue
        result.append(text)
        if (result.length > 16384) throw IOException("回复过长")
    }
    val raw = result.toString()
    val prompt = Regex("""\*{4}(.*?)\*{4}""", RegexOption.DOT_MATCHES_ALL).find(raw)?.groupValues?.get(1) ?: raw
    return prompt.replace('_', ' ').replace(Regex("""\s+"""), " ").trim('"', '\'', '*', ',', ' ')
        .ifBlank { throw IOException("没有生成可用提示词") }
}

internal data class GeneratedPrompt(val model: String, val text: String)

internal fun requestGeneratedPrompt(
    endpoint: String, opus: Boolean, idea: String, mode: PromptMode, execute: (Request) -> String
): GeneratedPrompt {
    require(endpoint.trimEnd('/') == "https://image.novelai.net") { "提示词生成仅支持 NovelAI 官方接口" }
    fun generate(model: String) = GeneratedPrompt(model, execute(buildPromptRequest(idea, mode, model)))
    if (opus) try {
        return generate(OPUS_MODEL)
    } catch (e: IOException) {
        // A different model may be available, but don't retry an invalid key or rate limit.
        if (e is ApiFailure && e.status in listOf(401, 402, 429)) throw e
    }
    return generate(STANDARD_MODEL)
}

@Composable internal fun PromptGeneratorSheet(vm: Studio, close: () -> Unit) {
    var input by rememberSaveable { mutableStateOf("") }
    var output by rememberSaveable { mutableStateOf("") }
    var mode by rememberSaveable { mutableStateOf(PromptMode.TAGS) }
    var status by remember { mutableStateOf("") }
    var failure by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    val running = job != null
    val activeCall = remember { AtomicReference<Call?>(null) }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    fun cancel() {
        job?.cancel()
        activeCall.getAndSet(null)?.cancel()
    }
    DisposableEffect(Unit) { onDispose { cancel() } }
    fun generate() {
        if (running) return
        failure = false
        status = "正在检查订阅…"
        val idea = input
        val selected = mode
        val task = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val parent = currentCoroutineContext().job
                val result = vm.paidOperation(0) { api, token ->
                    val eligible = vm.accounts.promptAccounts()
                    require(eligible.any { it != null }) { "提示词生成需要有效的 NovelAI 订阅" }
                    requestGeneratedPrompt(api.endpoint, eligible.any { it?.opus == true }, idea, selected) { req ->
                        parent.ensureActive()
                        val call = api.client.newCall(req.newBuilder().header("Authorization", "Bearer $token").build())
                        call.timeout().timeout(90, TimeUnit.SECONDS)
                        activeCall.set(call)
                        try {
                            parent.ensureActive()
                            status = "正在生成英文提示词…"
                            call.execute().use { response ->
                                if (!response.isSuccessful) throw ApiFailure(response.code)
                                parseGeneratedPrompt(requireNotNull(response.body).source())
                            }
                        } finally { activeCall.compareAndSet(call, null) }
                    }
                }
                output = result.text
                status = "已使用 ${result.model} 生成，可编辑后再写入。"
            } catch (e: CancellationException) {
                status = "已取消生成"
                throw e
            } catch (e: Exception) {
                failure = true
                status = when (e) {
                    is ApiFailure, is IllegalArgumentException -> e.message ?: "请检查订阅和账号"
                    else -> "未取得可用的提示词，请检查网络或稍后重试。"
                }
            } finally { job = null }
        }
        job = task
        task.start()
    }
    Sheet(localized("提示词生成"), close) {
        Hint(localized("需要有效的 NovelAI 订阅。点击生成后只会向官方文本服务发送本页的画面描述和写作要求。"))
        if (!running) Choice(localized("输出形式"), mode.label, PromptMode.entries.map { it.label }) { label ->
            mode = PromptMode.entries.first { it.label == label }
        } else Hint(mode.label)
        OutlinedTextField(input, { input = it }, Modifier.fillMaxWidth(), shape = fieldShape, minLines = 3, maxLines = 7,
            label = { Text(localized("画面描述")) }, placeholder = { Text(localized("输入角色、场景或想法…")) },
            isError = input.length > 12000, enabled = !running)
        if (input.length > 12000) Text(localized("画面描述最多 12000 字"), color = colors.error)
        if (running) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            OutlinedButton(::cancel, Modifier.fillMaxWidth()) { Text(localized("取消生成")) }
        } else Button(::generate, Modifier.fillMaxWidth(), enabled = input.isNotBlank() && input.length <= 12000 &&
            vm.ready && vm.accounts.isNotEmpty() && !vm.network.custom && !vm.working && !vm.checking) { Text(localized("生成提示词")) }
        if (status.isNotEmpty()) Text(status, color = if (failure) colors.error else colors.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall)
        if (vm.network.custom) Hint(localized("提示词生成仅支持 NovelAI 官方接口，请先在网络设置中切换。"))
        else if (vm.accounts.isEmpty()) Hint(localized("请先在生成页接入 NovelAI 账号。"))
        OutlinedTextField(output, { output = it }, Modifier.fillMaxWidth(), shape = fieldShape, minLines = 3, maxLines = 8,
            label = { Text(localized("生成结果")) }, enabled = !running)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton({
                clipboard.setText(AnnotatedString(output.trim()))
                status = "已复制结果"
                failure = false
            }, Modifier.weight(1f), enabled = !running && output.isNotBlank()) { Text(localized("复制结果")) }
            Button({
                vm.update(vm.options.copy(positive = output.trim()))
                close()
            }, Modifier.weight(1f), enabled = !running && output.isNotBlank()) { Text(localized("替换正面提示词")) }
        }
    }
}
