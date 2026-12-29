package com.sonneto.naitoolandroid

import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.runtime.snapshots.Snapshot
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class VibeIntegrationTest {
    private val main get() = shadowOf(Looper.getMainLooper())

    private fun await(vm: Studio) {
        repeat(2000) {
            main.idleFor(50, TimeUnit.MILLISECONDS)
            if (vm.ready && !vm.checking && !vm.working && !vm.vibes.busy) return
            Thread.sleep(5)
        }
        fail("Studio did not finish · ${vm.accountMessage} · ${vm.vibes.status}")
    }

    @Test fun encodeProtectAndDrawOnePerAutomatedRequest() {
        val image = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val png = try {
            image.eraseColor(0xff397571.toInt())
            ByteArrayOutputStream().also { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { image.recycle() }
        val encodes = CopyOnWriteArrayList<JsonObject>()
        val renders = CopyOnWriteArrayList<JsonObject>()
        val vault = object : Tokens {
            override fun read() = listOf("offline-fixture")
            override fun save(tokens: List<String>) { error("The fixture must never store credentials") }
        }
        val app = RuntimeEnvironment.getApplication()
        Preferences(app).rememberDraft = false
        val key = VibeKey(models[2], 67)
        val output = byteArrayOf(11, 12, 13)
        try {
            MockWebServer().use { local ->
                local.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        if (request.getHeader("Authorization") != "Bearer offline-fixture") return MockResponse().setResponseCode(401)
                        return when (request.path) {
                            "/user/data" -> MockResponse().setBody(
                                """{"subscription":{"tier":3,"trainingStepsLeft":100,"usage":{"percent":99}}}""")
                            "/ai/encode-vibe" -> {
                                encodes.add(JsonParser.parseString(request.body.readUtf8()).asJsonObject)
                                MockResponse().setBody(Buffer().write(output))
                            }
                            "/ai/generate-image" -> {
                                renders.add(JsonParser.parseString(request.body.readUtf8()).asJsonObject)
                                MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(png))
                            }
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                }
                val api = NovelApi(local.url("/").toString().trimEnd('/'))
                val vm = Studio(app, api, vault)
                val lib = vm.vibes
                try {
                    await(vm)
                    assertTrue(lib.status, lib.ready)
                    assertEquals(100L, vm.accounts.single()?.points)
                    vm.update(Options(model = key.model, positive = "sunlit garden", seed = "123"))
                    val photo = runBlocking { lib.add("source.png", VibeFile.picture(png), key.model) }
                    val guarded = Protection(enabled = true)
                    vm.protect(guarded)
                    val before = local.requestCount
                    fun encode() {
                        lib.perform("test") { lib.encode(vm, photo.id, key) }
                        await(vm)
                    }
                    encode()
                    assertTrue(lib.status, "额度保护" in lib.status)
                    assertEquals(before, local.requestCount)
                    vm.protect(Protection())
                    encode()
                    assertTrue(lib.status, key in lib.items.single().slots)
                    assertEquals(key.model, encodes.single()["model"].asString)
                    assertEquals(photo.id, Base64.getDecoder().decode(encodes.single()["image"].asString).vibeHash())
                    encode()
                    assertEquals(1, encodes.size)

                    val strengths = mutableMapOf(Base64.getEncoder().encodeToString(output) to 0.61)
                    runBlocking {
                        lib.configure(photo.id, 61, key.extraction, true)
                        for (n in 1..4) {
                            val data = byteArrayOf(1, 2, n.toByte())
                            val doc = VibeDocument(mapOf(key to data), preferred = key)
                            val entry = lib.add("fixture$n", doc, key.model)
                            lib.configure(entry.id, n * 10, key.extraction, true)
                            strengths[Base64.getEncoder().encodeToString(data)] = n / 10.0
                        }
                    }
                    assertEquals(2, vm.quota.cost)
                    vm.protect(guarded)
                    val protectedCount = local.requestCount
                    vm.generate()
                    await(vm)
                    assertEquals(protectedCount, local.requestCount)
                    assertTrue("额度保护" in vm.notices.tryReceive().getOrNull().orEmpty())
                    vm.protect(Protection())
                    vm.generate()
                    await(vm)
                    assertEquals(1, vm.history.size)
                    val params = renders.single()["parameters"].asJsonObject
                    assertEquals(strengths.keys, params["reference_image_multiple"].asJsonArray.map { it.asString }.toSet())
                    assertArrayEquals(png, vm.library.image(vm.history.single()).readBytes())

                    vm.protect(guarded)
                    vm.startAutomation(AutomationSettings(minMs = 500, maxMs = 500, limit = 2,
                        retries = emptyMap(), randomVibe = true))
                    await(vm)
                    assertEquals(3, vm.history.size)
                    assertEquals(3, renders.size)
                    for (root in renders.drop(1)) {
                        val p = root["parameters"].asJsonObject
                        val encoded = p["reference_image_multiple"].asJsonArray.single().asString
                        assertEquals(strengths.getValue(encoded), p["reference_strength_multiple"].asJsonArray.single().asDouble, .0001)
                        assertEquals(.67, p["reference_information_extracted_multiple"].asJsonArray.single().asDouble, .0001)
                    }
                    assertEquals(5, lib.activeCount)
                    assertEquals(1, encodes.size)
                } finally {
                    if (vm.working) vm.stopAutomation()
                    await(vm)
                    api.client.connectionPool.evictAll()
                    api.client.dispatcher.executorService.shutdown()
                }
            }
        } finally {
            main.idle()
            Snapshot.sendApplyNotifications()
        }
    }
}
