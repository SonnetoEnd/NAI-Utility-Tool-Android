package com.sonneto.naitoolandroid

import android.graphics.Bitmap
import com.google.gson.JsonParser
import kotlinx.coroutines.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.util.Base64

class VibeFileTest {
    @Test fun groupAndSlotRoundTrip() {
        val keys = vibeModels.keys.mapIndexed { index, model -> VibeKey(model, 20 * index) } + VibeKey(models[2], 77)
        val slots = keys.associateWith { it.model.toByteArray() }
        val data = ByteArrayOutputStream()
        VibeFile.write(data, VibeDocument(slots, preferred = keys.last(), strength = 49))
        val saved = JsonParser.parseString(data.toString("UTF-8")).asJsonObject
        assertEquals("novelai-vibe-transfer", saved["identifier"].asString)
        assertEquals("encoding", saved["type"].asString)
        assertEquals(4, saved["encodings"].asJsonObject.size())
        val parsed = VibeFile.parse(data.toByteArray().inputStream())
        assertEquals(keys.last(), parsed.preferred)
        assertEquals(49, parsed.strength)
        assertNull(parsed.image)
        assertEquals(keys.toSet(), parsed.encodings.keys)
        for (key in keys) assertArrayEquals(slots.getValue(key), parsed.encodings.getValue(key))
    }

    @Test fun legacyGroupAndInvalidFiles() {
        val sample = """{"encodings":{"v4full":{"0":{"encoding":"AQID"}}},
            "importInfo":{"model":"nai-diffusion-4-5-curated","information_extracted":0.67}}"""
        val result = VibeFile.parse(sample.byteInputStream())
        assertEquals(VibeKey(models[3], 67), result.preferred)
        assertEquals(60, result.strength)
        assertArrayEquals(byteArrayOf(1, 2, 3), result.encodings.values.single())
        for (invalid in listOf("{}", sample.replace("AQID","@@@"), sample.replace("0.67","1.5"),
            sample.replace("v4full", "../bad"), sample + "{}")) {
            assertTrue(runCatching { VibeFile.parse(invalid.byteInputStream()) }.isFailure)
        }
        assertThrows(IllegalArgumentException::class.java) { VibeKey(models[0], 100) }
        assertThrows(IllegalArgumentException::class.java) { VibeKey(models[2], 101) }
        assertThrows(IllegalArgumentException::class.java) { byteArrayOf(1, 2).inputStream().readVibeBytes(1) }
    }

    @Test fun encodeHttpContractAndNoRetry() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(Buffer().write(byteArrayOf(55, 33, 11))))
            server.enqueue(MockResponse().setResponseCode(402))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("{}"))
            val api = NovelApi(server.url("").toString().trimEnd('/'))
            val key = VibeKey(models[2], 67)
            val result = api.encodeVibe("placeholder", byteArrayOf(1, 2, 3), key)
            assertArrayEquals(byteArrayOf(55, 33, 11), result)
            val request = server.takeRequest()
            assertEquals("/ai/encode-vibe", request.path)
            assertEquals("POST", request.method)
            assertEquals("Bearer placeholder", request.getHeader("Authorization"))
            val body = JsonParser.parseString(request.body.readUtf8()).asJsonObject
            assertEquals("AQID", body["image"].asString)
            assertEquals(key.model, body["model"].asString)
            assertEquals(0.67, body["parameters"].asJsonObject["information_extracted"].asDouble, 0.0001)
            assertThrows(ApiFailure::class.java) { api.encodeVibe("placeholder", byteArrayOf(1), key) }
            assertThrows(IllegalArgumentException::class.java) { api.encodeVibe("placeholder", byteArrayOf(1), key) }
            assertEquals(3, server.requestCount)
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VibeLibraryTest {
    private val v4 = Options(model = models[2], seed = "23")
    private val v3 = v4.withModel(models.last())
    private val key = VibeKey(v4.model, 68)
    private val free = Protection()
    private val guarded = Protection(enabled = true)

    private suspend fun CoroutineScope.library(): VibeLibrary {
        val lib = VibeLibrary(RuntimeEnvironment.getApplication(), this)
        withTimeout(15000) { while (lib.busy) delay(5) }
        assertTrue(lib.status, lib.ready)
        return lib
    }

    private fun sample(n: Int) = VibeDocument(mapOf(key to byteArrayOf(1, 2, n.toByte())), preferred = key)

    @Test fun snapshotAndCompatibility(): Unit = runBlocking {
        val lib = library()
        val item = lib.add("../../example", sample(3), v4.model)
        assertEquals("example", item.name)
        assertEquals(item.id, lib.add("same", sample(3), v4.model).id)
        assertNull(lib.prepare(v4, free))
        lib.configure(item.id, 43, 68, true)
        val plan = requireNotNull(lib.prepare(v4, guarded))
        assertEquals(0, plan.cost)
        assertNull(lib.prepare(Options(), free))
        assertThrows(IllegalArgumentException::class.java) { lib.prepare(v4.copy(refs = listOf(Reference("file"))), free) }
        assertThrows(IllegalArgumentException::class.java) { lib.prepare(v4.withModel(models[3]), free) }
        assertThrows(IllegalArgumentException::class.java) { lib.prepare(v3, free) }
        lib.configure(item.id, 77, 90, true)
        assertThrows(IllegalArgumentException::class.java) { lib.prepare(v4, free) }
        val root = v4.payload()
        plan.applyTo(root)
        val p = root["parameters"].asJsonObject
        assertEquals("""["AQID"]""", p["reference_image_multiple"].toString())
        assertEquals("[0.43]", p["reference_strength_multiple"].toString())
        assertEquals("[0.68]", p["reference_information_extracted_multiple"].toString())
        val restored = library()
        assertEquals(1, restored.items.size)
        assertEquals(77, restored.items.single().strength)
        assertEquals(0, restored.activeCount)
        restored.remove(item.id, key)
        restored.reload()
        assertTrue(restored.items.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { plan.applyTo(v4.payload()) }
    }

    @Test fun protectionAndSurcharge(): Unit = runBlocking {
        val lib = library()
        for (n in 1..6) {
            val item = lib.add("item$n", sample(n), key.model)
            lib.configure(item.id, 50, 68, true)
            val plan = requireNotNull(lib.prepare(v4, free))
            assertEquals(2 * (n - 4).coerceAtLeast(0), plan.cost)
            assertEquals(lib.estimate(v4), plan.cost)
            if (n > 4) {
                assertThrows(IllegalArgumentException::class.java) { lib.prepare(v4, guarded) }
                assertThrows(IllegalArgumentException::class.java) { plan.check(guarded) }
            } else plan.check(guarded)
        }
        lib.disableAll()
        assertNull(lib.prepare(v4, free))
        assertEquals(0, lib.estimate(v4))
    }

    @Test fun automationUsesOneEnabledReferenceWithoutChangingThePool(): Unit = runBlocking {
        val lib = library()
        assertNull(lib.prepare(v4, guarded, randomize = true))
        val allowed = mutableSetOf<String>()
        for (n in 1..6) {
            val item = lib.add("item$n", sample(n), key.model)
            lib.configure(item.id, n * 10, 68, n != 6)
            if (n != 6) allowed.add(Base64.getEncoder().encodeToString(sample(n).encodings.getValue(key)))
        }
        assertEquals(2, lib.estimate(v4))
        assertEquals(0, lib.estimate(v4, randomize = true))
        repeat(10) {
            val plan = requireNotNull(lib.prepare(v4, guarded, randomize = true))
            val p = v4.payload().also(plan::applyTo)["parameters"].asJsonObject
            val encoded = p["reference_image_multiple"].asJsonArray.single().asString
            assertTrue(encoded in allowed)
            val number = Base64.getDecoder().decode(encoded).last().toInt()
            assertEquals(number / 10.0, p["reference_strength_multiple"].asJsonArray.single().asDouble, .0001)
            assertEquals(0, plan.cost)
        }
        assertEquals(5, lib.activeCount)
    }

    @Test fun v3UsesSourceImageButV4RequiresEncoding(): Unit = runBlocking {
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val png = ByteArrayOutputStream()
        try {
            bitmap.eraseColor(0xff007f99.toInt())
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, png))
        } finally { bitmap.recycle() }
        val picture = VibeFile.picture(png.toByteArray())
        val lib = library()
        val entry = lib.add("photo", picture, v3.model)
        lib.configure(entry.id, 55, 68, true)
        assertThrows(IllegalArgumentException::class.java) { lib.prepare(v4, free) }
        val plan = requireNotNull(lib.prepare(v3, guarded))
        val payload = v3.payload()
        plan.applyTo(payload)
        val source = payload["parameters"].asJsonObject["reference_image_multiple"].asJsonArray[0].asString
        assertEquals(entry.id, Base64.getDecoder().decode(source).vibeHash())
        assertEquals(0, plan.cost)
        val data = ByteArrayOutputStream()
        VibeFile.write(data, VibeDocument(sample(2).encodings, picture.image, preferred = key))
        val imported = lib.add("photo.naiv4vibe", VibeFile.parse(data.toByteArray().inputStream()), key.model)
        assertEquals(entry.id, imported.id)
        assertEquals(1, lib.items.size)
        assertNotNull(lib.prepare(v4, guarded))
        lib.remove(entry.id, key)
        assertNotNull(lib.prepare(v3, free))
        assertThrows(IllegalArgumentException::class.java) { lib.prepare(v4, free) }
    }
}
