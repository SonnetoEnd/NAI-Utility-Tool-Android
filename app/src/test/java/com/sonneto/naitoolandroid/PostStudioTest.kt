package com.sonneto.naitoolandroid

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PostStudioTest {
    @Test fun presetSavedInEditorIsTheChainRenderedForAutomation() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val studio = PostStudio(app, this)
        studio.add(PostKind.BrightnessContrast)
        studio.edit(0, studio.effects.first().with(0, 100))
        studio.add(PostKind.SolidBlock)
        studio.savePreset("覆黑")
        studio.move(1, 0)
        studio.savePreset("覆白")
        studio.close()
        val restored = PostStudio(app, this)
        assertEquals(2, restored.presets.size)
        assertEquals(studio.effects, restored.effects)
        val source = File(app.cacheDir, "post-input.png")
        val output = File(app.cacheDir, "post-result.png")
        val bmp = Bitmap.createBitmap(20, 16, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(0xff00ff00.toInt())
        source.outputStream().use { assertTrue(bmp.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bmp.recycle()
        val original = source.readBytes()
        restored.apply(source, "覆黑", output)
        val first = BitmapFactory.decodeFile(output.absolutePath)
        assertEquals(20, first.width)
        assertEquals(16, first.height)
        assertEquals(0xff000000.toInt(), first.getPixel(10, 8))
        assertEquals(-1, first.getPixel(0, 0))
        first.recycle()
        restored.apply(source, "覆白", output)
        val second = BitmapFactory.decodeFile(output.absolutePath)
        assertEquals(-1, second.getPixel(10, 8))
        second.recycle()
        assertArrayEquals(original, source.readBytes())
        val saved = output.readBytes()
        restored.deletePreset("覆黑")
        assertTrue(runCatching { restored.apply(source, "覆黑", output) }.isFailure)
        assertTrue(runCatching { restored.apply(source, "覆白", source) }.isFailure)
        assertArrayEquals(original, source.readBytes())
        assertArrayEquals(saved, output.readBytes())
    }
}
