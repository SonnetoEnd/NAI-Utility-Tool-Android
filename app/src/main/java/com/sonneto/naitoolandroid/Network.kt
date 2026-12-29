package com.sonneto.naitoolandroid

import android.content.Context
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

internal const val OFFICIAL = "https://image.novelai.net"

internal fun imageEndpoint(input: String): String {
    val url = input.trim().toHttpUrlOrNull()
    require(url != null && url.isHttps && url.username.isEmpty() && url.password.isEmpty() &&
        url.query == null && url.fragment == null) { "请输入 HTTPS 基础网址，不包含凭据、查询参数或片段" }
    return url.toString().trimEnd('/').removeSuffix("/ai/generate-image").trimEnd('/')
}

// Only record fixed operation labels and transport status. No account, URL path, prompts or bodies.
internal class TransportLog(context: Context) : Interceptor {
    private val storage = context.getSharedPreferences("network-log", 0)
    var enabled by mutableStateOf(storage.getBoolean("enabled", false))
        private set
    var entries by mutableStateOf(storage.getString("events", null)?.lines().orEmpty().filter { it.isNotBlank() })
        private set
    @Synchronized fun enable(next: Boolean) {
        enabled = next
        storage.edit().putBoolean("enabled", next).apply()
    }
    @Synchronized fun clear() {
        entries = emptyList()
        storage.edit().remove("events").apply()
    }
    @Synchronized private fun add(line: String) {
        if (!enabled) return
        val now = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"))
        entries = (listOf("$now  $line") + entries).take(100)
        storage.edit().putString("events",entries.joinToString("\n")).apply()
    }
    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        if (!enabled) return chain.proceed(req)
        val start = System.nanoTime()
        val op = when (req.url.pathSegments.last()) {
            "data" -> "额度"
            "generate-image" -> "生成"
            "generate-image-stream" -> "流式生成"
            "upscale" -> "超分"
            "encode-vibe" -> "氛围编码"
            else -> if (req.method == "HEAD") "连接测试" else "辅助请求"
        }
        var status = "连接失败"
        try {
            return chain.proceed(req).also { status = "HTTP ${it.code}" }
        } finally {
            add("$op · $status · ${(System.nanoTime()-start)/1_000_000} ms")
        }
    }
}

internal class NetworkConfig(context: Context) {
    private val store = context.getSharedPreferences("network", 0)
    private val vault = KeyVault(context,"custom-image-api")
    val log = TransportLog(context)
    private var credential: Pair<String,String>? = null
    var proxy by mutableIntStateOf(store.getInt("port",0))
        private set
    var custom by mutableStateOf(store.getBoolean("custom",false))
        private set
    var base by mutableStateOf("")
        private set
    var loading by mutableStateOf(false)
        private set
    var status by mutableStateOf("")
        private set
    var official = NovelApi(OFFICIAL, proxy, log)
        private set
    var remote: NovelApi? = null
        private set
    val token get() = credential?.takeIf { it.first == remote?.endpoint && custom }?.second
    suspend fun load() {
        val pair = withContext(Dispatchers.IO) {
            runCatching {
                val values = vault.read()
                if (values.size != 2) null else imageEndpoint(values.first()) to values.last()
            }.getOrNull()
        }
        credential = pair
        base = pair?.first.orEmpty()
        remote = if (custom && pair != null) NovelApi(pair.first, proxy, log) else null
        if (custom && pair == null) status = "无法读取自定义密钥，请重新设置或切回官方接口"
    }

    suspend fun configure(useCustom: Boolean, endpoint: String, secret: String, port: Int, test: Boolean) {
        if (loading) return
        loading = true
        status = ""
        try {
            require(port in 0..65535) { "请填写 1–65535 的端口，0 表示关闭" }
            val url = if (useCustom) imageEndpoint(endpoint) else OFFICIAL
            if (test) {
                status = withContext(Dispatchers.IO) {
                    val call = NovelApi(url,port,log).client.newCall(Request.Builder().url(url + "/").head().build())
                    call.timeout().timeout(12,TimeUnit.SECONDS)
                    call.execute().use { "可连接 · HTTP ${it.code}，未发送密钥或生成请求" }
                }
                return
            }
            val token = if (!useCustom) null else secret.trim().removePrefix("Bearer ").ifEmpty {
                credential?.takeIf { it.first == url }?.second.orEmpty()
            }
            if (token != null) require(token.isNotBlank() && token.all { it.code in 33..126 }) { "更换地址时请填写独立密钥" }
            withContext(NonCancellable + Dispatchers.IO) {
                if (token != null) vault.save(listOf(url,token)) else if (credential != null) vault.save(emptyList())
                check(store.edit().putInt("port",port).putBoolean("custom",useCustom).commit())
            }
            credential = token?.let { url to it }
            base = credential?.first.orEmpty()
            proxy = port
            official = NovelApi(OFFICIAL,proxy,log)
            remote = if (useCustom) NovelApi(url,proxy,log) else null
            custom = useCustom
            status = "网络设置已保存"
        } catch (e: CancellationException) { throw e }
        catch (e: IllegalArgumentException) { status = e.message ?: "设置无效" }
        catch (_: IOException) { status = "连接或存储失败，请检查地址和代理" }
        catch (_: Exception) { status = "无法保存配置，请检查本机密钥库" }
        finally { loading = false }
    }
}
