package com.sonneto.naitoolandroid

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import java.io.File
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

class RedrawTest {
    @Test fun pixelMaskUndoAndTools() {
        val empty = RedrawMask(SrSize(64, 64))
        val square = empty.rectangle(10, 10, 20, 20)
        assertEquals(0, empty.count)
        assertEquals(100, square.count)
        assertEquals(144, square.expand().count)
        assertEquals(64, square.shrink().count)
        assertEquals(3996, square.invert().count)
        assertEquals(50, square.translate(-15, 2).count)
        assertTrue(square.translate(-15, 2)[0, 12])
        assertEquals(0, square.rectangle(20, 20, 10, 10, erase = true).count)
        assertEquals(64 * 16, empty.fillMargins(8, 0, 48, 64).count)
        val line = listOf(5f to 5f, 44f to 5f)
        val stroke = empty.stroke(line, 8)
        assertTrue((5..44).all { stroke[it, 5] })
        assertTrue(stroke.stroke(line, 8, erase = true).empty)
        assertFalse(empty.rectangle(0, 0, 2, 2).hasRequestPixels)
        assertTrue(square.hasRequestPixels)
        val row = IntArray(64)
        square.drawRequestRow(8, row)
        assertArrayEquals(IntArray(64) { if (it in 8..15) -1 else 0xff000000.toInt() }, row)
    }

    @Test fun protectedImportsRemainWithinOpusDimensions() {
        assertEquals(SrSize(832, 1216), importCanvasSize(SrSize(832, 1216), true))
        assertEquals(SrSize(832, 1216), importCanvasSize(SrSize(832, 1800), true))
        assertEquals(SrSize(896, 1280), importCanvasSize(SrSize(861, 1234), false))
        for (w in listOf(1, 512, 640, 700, 832, 2048, 4608, 8192)) {
            for (h in listOf(320, 832, 1024, 1216, 2048, 3500)) {
                val size = importCanvasSize(SrSize(w, h), true)
                assertTrue(size.pixels <= 1_048_576)
                assertEquals(snap(size.width), size.width)
                assertEquals(snap(size.height), size.height)
            }
        }
    }

    @Test fun enhanceLimitsAndHints() {
        val portrait = SrSize(832, 1216)
        assertTrue(EnhanceScale.HALF_MORE.available(portrait, false))
        assertEquals(SrSize(1248, 1824), EnhanceScale.HALF_MORE.output(portrait))
        assertFalse(EnhanceScale.DOUBLE.available(portrait, true))
        assertFalse(EnhanceScale.MAX.available(portrait, false))
        assertTrue(EnhanceScale.MAX.available(portrait, true))
        assertTrue(EnhanceScale.MAX.output(portrait).pixels in 3_140_000..ENHANCE_PIXELS)
        assertFalse(EnhanceScale.SAME.available(SrSize(2048, 2048), true))
        assertEquals(EnhanceScale.SAME, EnhanceScale.preferred(SrSize(1472, 1472), false, EnhanceScale.HALF_MORE))
        assertEquals(20 to 0, enhanceValues(1))
        assertEquals(50 to 0, enhanceValues(3))
        assertEquals(70 to 10, enhanceValues(5))
        val hint = enhanceHint("a Text: x")
        assertTrue(hint.indexOf("upscaled") < hint.indexOf("Text:"))
        assertEquals(hint, enhanceHint(hint))
    }

    @Test fun pinchKeepsFingerAnchor() {
        val view = RedrawViewport(SrSize(1024, 1024))
        view.window = IntSize(512, 1024)
        val anchor = Offset(120f, 290f)
        val point = view.point(anchor)
        view.move(Offset.Zero, 2f, anchor)
        assertEquals(point, view.point(anchor))
        view.move(Offset(10f, -10f))
        assertEquals(point, view.point(anchor + Offset(10f, -10f)))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RedrawPayloadTest {
    private fun image(side: Int, color: Int): Bitmap =
        Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
    private val size = SrSize(64, 64)
    private val options = Options(seed = "10", positive = "draft", refs = listOf(Reference("source")))
    private fun picture(text: String): Bitmap {
        val bytes = Base64.getDecoder().decode(text)
        return requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
    }

    @Test fun inpaintBuildsFullSizeBinaryMaskAndDisablesUnsupportedReferences() {
        val frame = RedrawFrame(image(64, Color.RED), size, mask = RedrawMask(size).rectangle(0, 0, 8, 8))
        val req = RedrawRequest(frame, RedrawMode.MASK, options, .55, .1)
        val o = req.options(options)
        assertTrue(o.activeRefs.isEmpty())
        val data = req.payload(o)
        assertEquals("infill", data["action"].asString)
        assertEquals("nai-diffusion-5-full-inpainting", data["model"].asString)
        val p = data.getAsJsonObject("parameters")
        assertFalse(p.has("director_reference_descriptions"))
        assertTrue(p.getAsJsonObject("img2img")["color_correct"].asBoolean)
        assertEquals(.55, p["inpaintImg2ImgStrength"].asDouble, 0.00001)
        val mask = picture(p["mask"].asString)
        assertEquals(64, mask.width)
        assertEquals(Color.WHITE, mask.getPixel(7, 7))
        assertEquals(Color.BLACK, mask.getPixel(8, 7))
        assertEquals(Color.RED, picture(p["image"].asString).getPixel(0, 0))
        val v45 = RedrawRequest(frame, RedrawMode.MASK, options.withModel(models[2]), 1.0, .25)
        val p45 = v45.payload(v45.options(options)).getAsJsonObject("parameters")
        assertFalse(p45.has("img2img"))
        assertTrue(p45.has("director_reference_descriptions"))
        val v3 = RedrawRequest(frame, RedrawMode.MASK, options.withModel(models[6]), .5, .8)
        assertEquals(1.0, v3.strength, 0.0)
        assertEquals(0.0, v3.noise, 0.0)
        val p3 = v3.payload(v3.options(options)).getAsJsonObject("parameters")
        assertFalse(p3.has("inpaintImg2ImgStrength"))
        assertFalse(p3["sm"].asBoolean)
    }

    @Test fun denoiseAndEnhanceSendDifferentParameters() {
        val frame = RedrawFrame(image(64, Color.BLUE), size)
        val empty = RedrawRequest(frame, RedrawMode.MASK, options, 1.0, 0.0)
        assertThrows(IllegalArgumentException::class.java) { empty.payload(empty.options(options)) }
        val whole = RedrawRequest(frame, RedrawMode.DENOISE, options, .7, .2)
        val p = whole.payload(whole.options(options)).getAsJsonObject("parameters")
        assertFalse(p.has("mask"))
        assertFalse(p.has("extra_noise_seed"))
        assertEquals(.7, p["strength"].asDouble, 0.0)
        val enhanced = RedrawRequest(frame, RedrawMode.ENHANCE, options, .5, 0.0, EnhanceScale.DOUBLE)
        val body = enhanced.payload(enhanced.options(options))
        val e = body.getAsJsonObject("parameters")
        assertEquals("img2img", body["action"].asString)
        assertEquals(4, e["params_version"].asInt)
        assertEquals(9, e["extra_noise_seed"].asInt)
        assertEquals(128, picture(e["image"].asString).width)
        assertTrue(body["input"].asString.contains("upscaled, blurry"))
        assertEquals(body["input"], e.getAsJsonObject("v4_prompt").getAsJsonObject("caption")["base_caption"])
        val max = RedrawRequest(frame, RedrawMode.ENHANCE, options, .5, 0.0, EnhanceScale.MAX)
        val priced = max.options(options)
        val sent = max.payload(priced).getAsJsonObject("parameters")
        assertEquals(128, priced.width)
        assertEquals(64, sent["width"].asInt)
        assertTrue(sent["upscaled_enhance"].asBoolean)
        assertFalse(frame.image.isRecycled)
    }

    @Test fun applyingResultRetainsPixelsOutsideWorkingArea() {
        val original = RedrawFrame(image(64, Color.RED), size, x = 12, y = 0,
            mask = RedrawMask(size).invert())
        val result = original.applyResult(image(64, Color.BLUE), File("result.png"))
        assertEquals(76, result.image.width)
        assertEquals(Color.RED, result.image.getPixel(70, 20))
        assertEquals(Color.BLUE, result.image.getPixel(2, 20))
        assertTrue(result.mask.empty)
        assertEquals(64, original.image.width)
        assertEquals(4096, original.mask.count)
    }
}
