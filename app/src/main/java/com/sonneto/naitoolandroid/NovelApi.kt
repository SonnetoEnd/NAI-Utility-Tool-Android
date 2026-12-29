package com.sonneto.naitoolandroid

import com.google.gson.stream.JsonWriter
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.*
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

class ApiFailure(val status: Int) : IOException(when (status) {
    401, 403 -> "密钥无效或没有访问权限"
    402 -> "点数或额度不足"
    429 -> "请求过于频繁，请稍后再试"
    400, 422 -> "请求未通过，请检查模型、尺寸和参考图"
    in 500..599 -> "NovelAI 服务暂时不可用"
    else -> "请求失败（HTTP $status）"
})

interface ImageApi {
    fun upscale(token: String, png: ByteArray): ByteArray
    fun balance(token: String): Balance
    fun generate(token: String, settings: Options, cache: File, beforeSend: () -> Unit = {}, encode: (Reference) -> String): ByteArray
}

class NovelApi(internal val endpoint: String = OFFICIAL, proxyPort: Int = 0, logger: okhttp3.Interceptor? = null) : ImageApi {
    internal val client = OkHttpClient.Builder()
        .apply {
            if (proxyPort in 1..65535) proxy(java.net.Proxy(java.net.Proxy.Type.HTTP,
                java.net.InetSocketAddress("127.0.0.1", proxyPort)))
            if (logger != null) addInterceptor(logger)
        }
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(150, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS).retryOnConnectionFailure(false)
        .followRedirects(false).build()

    private fun request(path: String, token: String) = Request.Builder()
        .url(endpoint + path).header("Authorization", "Bearer $token")

    override fun upscale(token: String, png: ByteArray): ByteArray {
        val payload = json.toJson(mapOf(
            "image" to java.util.Base64.getEncoder().encodeToString(png),
            "model" to "nai-diffusion-5-curated",
            "declared_blur_sigma" to 0
        ))
        val call = client.newCall(request("/ai/upscale", token)
            .header("Accept", "application/zip")
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType())).build())
        call.timeout().timeout(120, TimeUnit.SECONDS)
        return call.execute().use {
            if (!it.isSuccessful) throw ApiFailure(it.code)
            it.body!!.byteStream().buffered().readPicture(64 * 1024 * 1024)
        }
    }

    override fun balance(token: String): Balance {
        val call = client.newCall(request("/user/data", token).build())
        call.timeout().timeout(20, TimeUnit.SECONDS)
        return call.execute().use {
            if (!it.isSuccessful) throw ApiFailure(it.code)
            Balance.parse(it.body!!.string())
        }
    }

    override fun generate(token: String, settings: Options, cache: File, beforeSend: () -> Unit, encode: (Reference) -> String): ByteArray =
        render(token, settings, cache, settings.payload(), null, { beforeSend() }, encode)

    internal fun render(token: String, settings: Options, cache: File, root: com.google.gson.JsonObject,
                        preview: ((ByteArray) -> Unit)?, beforeSend: (String) -> Unit, encode: (Reference) -> String): ByteArray {
        val body = File.createTempFile("request-", ".json", cache)
        try {
            val params = root.remove("parameters").asJsonObject
            val hash = java.security.MessageDigest.getInstance("SHA-256")
            val stream = java.security.DigestOutputStream(body.outputStream(), hash)
            JsonWriter(stream.bufferedWriter()).use { out ->
                out.beginObject()
                for ((key, value) in root.entrySet()) json.toJson(value, out.name(key))
                out.name("parameters").beginObject()
                for ((key, value) in params.entrySet()) json.toJson(value, out.name(key))
                if (settings.activeRefs.isNotEmpty()) {
                    out.name("director_reference_images").beginArray()
                    for (ref in settings.activeRefs) out.value(encode(ref))
                    out.endArray()
                }
                // The transport preference must not change the duplicate-request signature.
                out.flush()
                stream.on(false)
                if (preview != null) out.name("stream").value("sse")
                out.endObject().endObject()
            }
            val req = request(if (preview != null) "/ai/generate-image-stream" else "/ai/generate-image", token)
                .header("Accept", if (preview != null) "text/event-stream" else "application/zip")
                .post(body.asRequestBody("application/json; charset=utf-8".toMediaType())).build()
            beforeSend(java.util.Base64.getEncoder().encodeToString(hash.digest()))
            return client.newCall(req).execute().use {
                if (!it.isSuccessful) throw ApiFailure(it.code)
                val response = it.body!!
                val input = response.source()
                val binary = input.request(2) && (input.buffer[0] == 0x89.toByte() || input.buffer[0] == 0xff.toByte() ||
                    input.buffer[0] == 'R'.code.toByte() || input.buffer[0] == 'P'.code.toByte())
                if (preview != null && !binary) input.readFrames(preview)
                else response.byteStream().buffered().readPicture()
            }
        } finally {
            body.delete()
        }
    }
}

internal fun okio.BufferedSource.readFrames(preview: (ByteArray) -> Unit): ByteArray {
    var latest: ByteArray? = null
    var events = 0
    var lastUpdate = 0L
    val maxLine = 45L * 1024 * 1024
    while (!exhausted()) {
        val end = indexOf(10.toByte(), 0, maxLine)
        if (end < 0 && buffer.size >= maxLine) throw IOException("预览帧过大")
        val line = if (end < 0) readUtf8() else readUtf8LineStrict(maxLine)
        if (!line.startsWith("data:")) continue
        val raw = line.substring(5).trim()
        if (raw == "[DONE]") break
        if (raw.isEmpty()) continue
        if (++events > 512) throw IOException("预览帧过多")
        val obj = runCatching { com.google.gson.JsonParser.parseString(raw).asJsonObject }.getOrNull() ?: continue
        if (obj.has("error") || obj["type"]?.toString() == "\"error\"") throw IOException("流式请求中断")
        val frame = obj.entrySet().find { it.key.equals("image", true) }?.value ?: continue
        if (!frame.isJsonPrimitive || !frame.asJsonPrimitive.isString) continue
        val bytes = try { java.util.Base64.getDecoder().decode(frame.asString.substringAfter("base64,")) }
            catch (_: IllegalArgumentException) { continue }
        if (bytes.size > 32 * 1024 * 1024 || !bytes.isPicture()) continue
        val now = System.nanoTime()
        if (latest == null || now - lastUpdate >= 120_000_000L) {
            preview(bytes)
            lastUpdate = now
        }
        latest = bytes
    }
    return latest ?: throw IOException("未返回有效图像")
}

private fun BufferedInputStream.readPicture(limit: Int = 32 * 1024 * 1024): ByteArray {
    mark(4)
    val zip = read() == 80 && read() == 75
    reset()
    if (!zip) return limitedBytes(limit)
    ZipInputStream(this).use { input ->
        while (true) {
            val entry = input.nextEntry ?: throw IOException("没有找到生成图片")
            if (!entry.isDirectory && entry.name.substringAfterLast('.').lowercase() in listOf("png","webp","jpg","jpeg")) {
                return input.limitedBytes(limit)
            }
        }
    }
}

private fun InputStream.limitedBytes(limit: Int): ByteArray {
    val result = ByteArrayOutputStream()
    val block = ByteArray(16384)
    while (true) {
        val count = read(block)
        if (count < 0) break
        if (result.size() + count > limit) throw IOException("返回图片过大")
        result.write(block, 0, count)
    }
    val data = result.toByteArray()
    if (!data.isPicture()) throw IOException("返回内容不是图片")
    return data
}

private fun ByteArray.isPicture() = size >= 12 && (this[0] == 0x89.toByte() && String(this, 1, 3) == "PNG" ||
    String(this, 8, 4) == "WEBP" || this[0] == (-1).toByte() && this[1] == 0xd8.toByte())
