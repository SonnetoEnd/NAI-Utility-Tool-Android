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

class NovelApi(private val endpoint: String = "https://image.novelai.net") : ImageApi {
    private val client = OkHttpClient.Builder()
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

    override fun generate(token: String, settings: Options, cache: File, beforeSend: () -> Unit, encode: (Reference) -> String): ByteArray {
        val body = File.createTempFile("request-", ".json", cache)
        try {
            val root = settings.payload()
            val params = root.remove("parameters").asJsonObject
            JsonWriter(body.bufferedWriter()).use { out ->
                out.beginObject()
                for ((key, value) in root.entrySet()) json.toJson(value, out.name(key))
                out.name("parameters").beginObject()
                for ((key, value) in params.entrySet()) json.toJson(value, out.name(key))
                if (settings.activeRefs.isNotEmpty()) {
                    out.name("director_reference_images").beginArray()
                    for (ref in settings.activeRefs) out.value(encode(ref))
                    out.endArray()
                }
                out.endObject().endObject()
            }
            val req = request("/ai/generate-image", token)
                .post(body.asRequestBody("application/json; charset=utf-8".toMediaType())).build()
            beforeSend()
            return client.newCall(req).execute().use {
                if (!it.isSuccessful) throw ApiFailure(it.code)
                it.body!!.byteStream().buffered().readPicture()
            }
        } finally {
            body.delete()
        }
    }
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
    if (data.size < 12 || !(data[0] == 0x89.toByte() && String(data, 1, 3) == "PNG" ||
        String(data, 8, 4) == "WEBP" || data[0] == (-1).toByte() && data[1] == 0xd8.toByte()))
        throw IOException("返回内容不是图片")
    return data
}
