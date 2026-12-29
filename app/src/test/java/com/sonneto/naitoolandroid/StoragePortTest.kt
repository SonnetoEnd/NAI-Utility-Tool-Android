package com.sonneto.naitoolandroid

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.snapshots.Snapshot
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StoragePortTest {
    private val app get() = RuntimeEnvironment.getApplication()
    @After fun settle() { Snapshot.sendApplyNotifications() }
    private val options = Options(positive = "sky",width = 64,height = 64)
    private fun png() = ByteArrayOutputStream().also { out ->
        val bmp = Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888)
        bmp.eraseColor(0xff1273c0.toInt())
        bmp.compress(Bitmap.CompressFormat.PNG,100,out)
        bmp.recycle()
    }.toByteArray()

    @Test fun privatePreviewNeverEntersHistoryOrTrashAndExpiresOnRestart() {
        val lib = Library(app)
        val file = lib.save(png(), options, privateMode = true)
        assertTrue(file.temporary)
        assertTrue(lib.image(file).exists())
        assertTrue(lib.load().isEmpty())
        assertTrue(lib.load(true).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { lib.move(file,true) }
        lib.cleanup(options,emptyList())
        assertFalse(lib.image(file).exists())
    }

    @Test fun trashSurvivesRestartAndKeepsReferencedFiles() {
        val lib = Library(app)
        val image = File(app.cacheDir, "photo.png").apply { writeBytes(png()) }
        val ref = lib.import(Uri.fromFile(image))
        val draft = options.copy(refs = listOf(ref))
        lib.saveDraft(draft)
        assertEquals(draft,lib.readDraft())
        lib.clearDraft()
        assertEquals(Options(),lib.readDraft())
        val record = lib.save(png(),draft,date=1234)
        lib.move(record,true)
        val other = Library(app)
        val bin = other.load(true)
        assertEquals(record, bin.single())
        assertTrue(other.load().isEmpty())
        other.cleanup(Options(), bin)
        assertTrue(other.source(ref).isFile)
        other.move(record,false)
        assertArrayEquals(png(),other.image(record).readBytes())
        assertEquals(record,other.load().single())
        other.move(record,true)
        other.delete(record, deleted=true)
        assertTrue(other.load(true).isEmpty())
    }

    @Test fun commentRoundTripThenStripGeneratedImage() {
        val first = File(app.cacheDir,"first.png").apply { writeBytes(png()) }
        val second = File(app.cacheDir,"second.png")
        val third = File(app.cacheDir,"third.png")
        fun data(seed: String) = options.copy(seed=seed).payload().toString()
        second.outputStream().use { writePngComment(first,data("17"),it) }
        assertEquals("17",inspectMetadata(second).info!!.seed)
        third.outputStream().use { writePngComment(second,data("90"),it) }
        assertEquals(data("90"),pngFields(third)["Comment"])
        assertEquals("90",inspectMetadata(third).info!!.seed)
        assertArrayEquals(png(),first.readBytes())
        val library = Library(app)
        val clean = library.save(third.readBytes(),options,clean=true)
        assertTrue(pngFields(library.image(clean)).isEmpty())
        assertNull(inspectMetadata(library.image(clean)).info)
        assertEquals(options, clean.options)
        assertThrows(IllegalArgumentException::class.java) { writePngComment(first,"[]",ByteArrayOutputStream()) }
    }

    @Test fun inspectSdWeightsAndOddSizedImageRoundTrip() {
        val meta = webUiData("(sky:1.3), cloud\nNegative prompt: rain\nSteps: 23, Sampler: Euler a, CFG scale: 4.5, Seed: 142, Size: 832x1216")!!
        val result = meta.apply(Options(),meta.parts,false,false)
        assertEquals("142",result.seed)
        assertEquals(45,result.scale)
        assertEquals("rain",result.negative)
        assertTrue(result.positive.contains("::sky::"))
        assertEquals("k_euler_ancestral",result.sampler)
        for ((w,h) in listOf(1 to 1,5 to 13,11 to 7,256 to 256,333 to 301)) {
            val data = IntArray(w*h) { it }
            val mixed = rearrangePixels(data,w,h,false)
            if (data.size > 1) assertFalse(mixed.contentEquals(data))
            assertArrayEquals(data,rearrangePixels(mixed,w,h,true))
        }
    }

    @Test fun sharedIntentRejectsFilesAndOtherContentTypes() {
        val i = Intent(Intent.ACTION_SEND).setType("image/png")
        assertNull(sharedImage(i.putExtra(Intent.EXTRA_STREAM,Uri.parse("file:///something"))))
        val uri = Uri.parse("content://test/image")
        assertEquals(uri,sharedImage(i.putExtra(Intent.EXTRA_STREAM,uri)))
        assertNull(sharedImage(i.setType("text/plain")))
    }

    @Test fun endpointsAndOptionalLoggingNeverPersistCredentialsOrRequestBodies() {
        for (bad in listOf("http://example.org","https://abc:xyz@example.org","https://test.org/?key=secret",
            "https://test.org/#private")) {
            assertThrows(IllegalArgumentException::class.java) { imageEndpoint(bad) }
        }
        assertEquals("https://test.org/app",imageEndpoint("https://test.org/app/ai/generate-image/"))
        val log = TransportLog(app)
        val client = OkHttpClient.Builder().addInterceptor(log).build()
        MockWebServer().use { server ->
            repeat(2) { i ->
                log.enable(i==1)
                server.enqueue(MockResponse().setResponseCode(204))
                client.newCall(Request.Builder().url(server.url("/secret?token=secret"))
                    .header("Authorization","Bearer secret").build()).execute().close()
            }
        }
        val entries = TransportLog(app).entries
        assertEquals(1,entries.size)
        assertFalse(entries.single().contains("secret"))
        assertTrue(entries.single().contains("204"))
        log.clear()
        assertTrue(TransportLog(app).entries.isEmpty())
    }
}
