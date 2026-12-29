package com.sonneto.naitoolandroid

import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.runtime.snapshots.Snapshot
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StudioPortTest {
    private fun await(vm: Studio) {
        repeat(1800) {
            shadowOf(Looper.getMainLooper()).idleFor(50,TimeUnit.MILLISECONDS)
            if (vm.ready && !vm.working && !vm.checking && !vm.vibes.busy) return
            Thread.sleep(5)
        }
        fail("Studio did not settle")
    }

    @Test fun fullFlowProtectsAgainstDoublePostsAndKeepsPrivateResultsTemporary() {
        val app = RuntimeEnvironment.getApplication()
        Preferences(app).rememberDraft = false
        val pixels = Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888)
        pixels.eraseColor(0xff122486.toInt())
        val png = ByteArrayOutputStream().also { pixels.compress(Bitmap.CompressFormat.PNG,100,it) }.toByteArray()
        val vault = object : Tokens {
            override fun read() = listOf("offline1","offline2")
            override fun save(tokens: List<String>) { error("unexpected save") }
        }
        val generated = CopyOnWriteArrayList<Pair<String, JsonObject>>()
        try {
            MockWebServer().use { local ->
                local.dispatcher = object: Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        if (request.path == "/user/data") return MockResponse().setBody(
                            """{"subscription":{"tier":3,"trainingStepsLeft":110,"usage":{"percent":90}}}""")
                        if (request.path != "/ai/generate-image-stream") return MockResponse().setResponseCode(404)
                        generated += requireNotNull(request.getHeader("Authorization")) to
                            JsonParser.parseString(request.body.readUtf8()).asJsonObject
                        return MockResponse().setHeader("Content-Type","text/event-stream").setBody(
                            "data: {\"image\":\"${Base64.getEncoder().encodeToString(png)}\"}\r\n\r\ndata: [DONE]\n\n")
                    }
                }
                val api = NovelApi(local.url("/").toString().trimEnd('/'))
                val vm = Studio(app, api, vault)
                vm.preferences.route(Routing.ROTATE)
                vm.preferences.streaming = true
                await(vm)
                vm.saveShortcuts(listOf(Shortcut("scene","__local/sky__")))
                runBlocking { vm.wildcards.save("local/sky","horizon",true) }
                val draft = Options(seed="39",width=64,height=64,positive="scene",stylePrompt="lineart",
                    roles = listOf(Role("1girl, smile")),quality=false)
                vm.update(draft)
                vm.generate()
                await(vm)
                assertEquals(1,generated.size)
                assertEquals("lineart, horizon",generated.single().second["input"].asString)
                assertEquals("girl, smile",vm.history.single().options.roles.single().positive)
                assertEquals("Bearer offline1",generated.single().first)
                assertEquals(draft,vm.options)
                vm.generate()
                await(vm)
                assertTrue(vm.duplicate)
                assertEquals(1,generated.size)
                vm.resolveDuplicate(false)
                vm.post.add(PostKind.BrightnessContrast)
                vm.post.savePreset("basic")
                vm.startAutomation(AutomationSettings(limit = 1,postPreset="basic"))
                await(vm)
                assertEquals("Bearer offline2",generated[1].first)
                assertTrue(vm.history.first().enlargedBy.orEmpty().contains("basic"))
                assertEquals(3,vm.history.size)
                vm.preferences.privateResults = true
                vm.quickRun(2)
                await(vm)
                assertEquals(4,generated.size)
                assertEquals(2,vm.temporary.size)
                assertEquals("39",vm.options.seed)
                assertEquals(3,vm.library.load().size)
                assertEquals("basic",vm.automation.postPreset)
                assertTrue(vm.temporary.all { it.temporary && vm.library.image(it).isFile })
                val frame = RedrawFrame(pixels,SrSize(64,64))
                vm.generateRedraw(RedrawRequest(frame,RedrawMode.DENOISE,draft,.7,.1))
                await(vm)
                assertEquals("img2img",generated.last().second["action"].asString)
                assertTrue(generated.last().second["parameters"].asJsonObject.has("image"))
                assertEquals(3,vm.temporary.size)
                assertNotNull(vm.redraw.selected)
                assertNull(vm.previewBytes)
                api.client.connectionPool.evictAll()
            }
        } finally {
            pixels.recycle()
            Snapshot.sendApplyNotifications()
        }
    }
}
