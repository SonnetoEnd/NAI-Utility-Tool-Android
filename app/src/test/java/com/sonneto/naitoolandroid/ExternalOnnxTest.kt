package com.sonneto.naitoolandroid

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.nio.FloatBuffer

class ExternalOnnxTest {
    @Test fun wd14UsesRowOrderAndOneHighestRating() {
        val csv = "\uFEFF" + """
            tag_id,name,category,count
            900,general,9,0
            910,rating:sensitive,9,0
            51,"green,hair",0,3000
            49,sample_character,4,200
            32,artist,1,55
            44,another_tag,0,50
        """.trimIndent()
        val labels = parseOnnxTags(csv)
        assertEquals("green,hair", labels[2].name)
        val predictions = labels.zip(listOf(.2f,.8f,.9f,.95f,.99f,.3f)) { tag, score -> Prediction(tag, score) }
        assertEquals(listOf("sample character", "green,hair"), predictions.tags(TagFilter()))
        assertEquals(listOf("rating:sensitive", "sample character", "green,hair"),
            predictions.tags(TagFilter(includeRating = true)))
        assertEquals(listOf("sample character") to true, predictions.selectTags(TagFilter(), 16))
    }

    @Test fun explicitIndexAndQuotedSeries() {
        val csv = "output_index,tag_name,tag_category,copyrights\n" +
            "1,character_a,4,\"[\"\"first_series\"\",\"\"second_series\"\"]\"\n" +
            "0,\"a\"\"b\",0,[]\n"
        val labels = parseOnnxTags(csv)
        assertEquals("a\"b", labels.first().name)
        assertEquals(listOf("first_series", "second_series"), labels.last().series)
        assertEquals("character_a", parseOnnxTags(csv.replace("1,character","99,character")).first().name)
        for (bad in listOf("", "id,title\n0,none", "name,category\nbad,none", "name,category\n\"unknown,0")) {
            assertTrue(runCatching { parseOnnxTags(bad) }.isFailure)
        }
    }

    @Test fun layoutsChannelOrderAndLogits() {
        val nhwc = TagInput.resolve(longArrayOf(-1, 320, 448, 3))
        assertEquals(TagInput(448, 320, true), nhwc)
        assertArrayEquals(longArrayOf(1,320,448,3), nhwc.shape)
        assertEquals(TagInput(448,448,false), TagInput.resolve(longArrayOf(1,3,-1,-1)))
        assertThrows(IllegalArgumentException::class.java) { TagInput.resolve(longArrayOf(2,3,224,224)) }
        val colors = intArrayOf(0xffff0000.toInt(), 0xff0000ff.toInt())
        val bgr = tagPixels(colors, true)
        val rgb = tagPixels(colors, false)
        assertArrayEquals(floatArrayOf(0f,0f,255f,255f,0f,0f), FloatArray(6).also { bgr.get(it) }, .001f)
        assertArrayEquals(floatArrayOf(1f,-1f,-1f,-1f,-1f,1f), FloatArray(6).also { rgb.get(it) }, .001f)
        val normalized = predictionScores(floatArrayOf(-100f, 0f, 100f), 3)
        assertArrayEquals(floatArrayOf(0f, .5f, 1f), normalized, .0001f)
        assertThrows(IllegalArgumentException::class.java) { predictionScores(floatArrayOf(Float.NaN), 1) }
        assertThrows(IllegalArgumentException::class.java) { predictionScores(floatArrayOf(.1f), 2) }
    }

    @Test fun fixedAndDynamicTiles() {
        val tile = TileInput.resolve(longArrayOf(1,3,64,128))
        assertEquals(2, tile.scale(longArrayOf(1,3,128,256)))
        assertEquals(160, TileInput.resolve(longArrayOf(-1,3,-1,-1)).width)
        assertThrows(IllegalArgumentException::class.java) { tile.scale(longArrayOf(1,3,128,128)) }
        assertThrows(IllegalArgumentException::class.java) { tile.scale(longArrayOf(1,1,128,256)) }
        assertThrows(IllegalArgumentException::class.java) { TileInput.resolve(longArrayOf(1,128,128,3)) }
        assertThrows(IllegalArgumentException::class.java) { TileInput.resolve(longArrayOf(1,3,8192,8192)) }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OnnxTilerTest {
    @get:Rule val temp = TemporaryFolder()

    // Exercise the actual padding, alpha pass, border stitching, and cancellation without an
    // Android native ORT library on the host JVM. The test kernel is a planar nearest 2x.
    @Test fun tileEdgesAlphaSecondPassAndCancel() {
        val source = temp.newFile("source.png")
        val output = temp.newFile("output.png")
        val bitmap = Bitmap.createBitmap(25, 19, Bitmap.Config.ARGB_8888)
        for (y in 0 until 19) for (x in 0 until 25) bitmap.setPixel(x, y,
            if (x < 11 || y == 18) 0x8000ff00.toInt() else 0xffff0000.toInt())
        source.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        val spec = TileInput(16,16)
        val engine = OnnxTiler(spec) { input ->
            val data = FloatBuffer.allocate(3 * 32 * 32)
            for (c in 0..2) for (y in 0..31) for (x in 0..31)
                data.put(input[c * 256 + y / 2 * 16 + x / 2])
            data.flip()
            ScaledTile(2, data)
        }
        assertEquals(2, engine.run(source, SrSize(50,38), output) { true })
        val result = BitmapFactory.decodeFile(output.path)
        for (y in 0 until 38) for (x in 0 until 50) {
            assertEquals("pixel $x,$y", bitmap.getPixel(x / 2, y / 2), result.getPixel(x,y))
        }
        result.recycle()
        bitmap.recycle()
        var previous = 0f
        assertEquals(2, engine.run(source, SrSize(75,57), output) {
            assertTrue(it >= previous)
            previous = it
            true
        })
        assertEquals(SrSize(75,57), inspect(output).size)
        val partial = temp.newFile("cancel.png")
        assertEquals(0, engine.run(source, SrSize(50,38), partial) { it < .1f })
        assertEquals(0L, partial.length())
    }
}
