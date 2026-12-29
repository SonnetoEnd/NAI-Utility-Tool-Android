package com.sonneto.naitoolandroid

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import org.junit.Assert.*
import org.junit.Test

class PostEffectsTest {
    private val pixels = IntArray(63 * 39) { i ->
        (0xff shl 24) or ((i * 11 and 255) shl 16) or ((i * 83 and 255) shl 8) or (i * 23 and 255)
    }
    private fun render(vararg effects: PostEffect) = PostRenderer(63, 39, pixels.copyOf()).run(effects.toList())

    @Test fun supportedEffectsMatchDesktopIdsAndPresetRoundTrips() {
        val chain = PostKind.entries.map { PostEffect(it) }
        assertEquals(13, chain.size)
        assertEquals(10, PostKind.SolidBlock.ordinal)
        val preset = PostPreset("整组效果", chain + PostEffect(PostKind.SolidBlock, color = "#80224466"))
        assertEquals(preset, PostPreset.decode(preset.encode()))
        val legacy = PostPreset.decode("""{"Name":"旧版","Effects":[{"Type":6,"Value1":-1.5,"Value2":2,"Value3":0}]}""")
        assertEquals(listOf(-15, 2, 3), legacy.effects.single().values)
        assertThrows(IllegalArgumentException::class.java) {
            PostPreset.decode("""{"Name":"无效","Effects":[{"Type":45}]}""")
        }
        assertThrows(IllegalArgumentException::class.java) { PostEffect(PostKind.SolidBlock, color = "#zz5566") }
    }

    @Test fun regionUsesClippedCoordinatesDoesNotTouchOtherPixels() {
        val input = IntArray(8 * 4) { -1 }
        val region = PostEffect(PostKind.SolidBlock, listOf(50, 50, 50, 50), "#ff123456")
        val data = PostRenderer(8, 4, input).run(listOf(region))
        for (y in 0..3) for (x in 0..7) {
            assertEquals(if (y in 1..2 && x in 2..5) 0xff123456.toInt() else -1, data[y * 8 + x])
        }
        assertEquals(listOf(0, 100, 50, 50), region.reposition(-20, 120).values)
        val src = intArrayOf(0xff000000.toInt(), -1, -1, 0xff000000.toInt())
        val result = PostRenderer(2, 2, src).run(listOf(PostEffect(PostKind.Pixelate, listOf(2, 50, 50, 100, 100))))
        assertTrue(result.all { it == 0xff7f7f7f.toInt() })
    }

    @Test fun defaultsAndEffectOrder() {
        val neutral = listOf(PostKind.BrightnessContrast, PostKind.Gamma, PostKind.Noise,
            PostKind.Temperature, PostKind.SaturationVibrance).map { PostEffect(it) }
        assertArrayEquals(pixels, PostRenderer(63, 39, pixels.copyOf()).run(neutral))
        val bright = PostEffect(PostKind.BrightnessContrast, listOf(100, 0))
        val dark = PostEffect(PostKind.BrightnessContrast, listOf(-100, 0))
        assertTrue(render(bright, dark).all { it == 0xff000000.toInt() })
        assertTrue(render(dark, bright).all { it == -1 })
        val mono = render(PostEffect(PostKind.SaturationVibrance, listOf(-100, 0)))
        assertTrue(mono.all { it and 255 == (it ushr 8 and 255) && it and 255 == (it ushr 16 and 255) })
    }

    @Test fun allEffectsRenderDeterministicallyAndRespectCancellation() {
        for (kind in PostKind.entries) {
            val effect = PostEffect(kind, kind.params.map { it.range.last })
            val result = render(effect)
            assertArrayEquals(kind.title, result, render(effect))
            assertTrue(result.all { it ushr 24 == 255 })
            for (size in listOf(1 to 1, 1 to 7, 50 to 1)) {
                val small = IntArray(size.first * size.second) { -1 }
                PostRenderer(size.first, size.second, small, .15f).run(listOf(effect))
            }
        }
        val glow = PostEffect(PostKind.Glow).with(5, -35)
        val noise = PostEffect(PostKind.Noise).with(1, 50)
        assertFalse(render(glow).contentEquals(pixels))
        assertFalse(render(noise).contentEquals(pixels))
        val cancelled = Job().also { it.cancel() }
        assertThrows(CancellationException::class.java) {
            PostRenderer(63, 39, pixels.copyOf(), job = cancelled).run(listOf(glow))
        }
    }

    @Test fun radialModesChromaticPairsAndScanlinesAreDistinct() {
        val blur = PostEffect(PostKind.RadialBlur).with(0, 100)
        val lens = PostEffect(PostKind.ChromaticAberration).with(0, 180)
        assertEquals(3, (0..2).map { render(blur.with(3, it)).contentHashCode() }.distinct().size)
        assertEquals(4, (0..3).map { render(lens.with(1, it)).contentHashCode() }.distinct().size)
        val lines = PostEffect(PostKind.Scanline)
        assertFalse(render(lines).contentEquals(render(lines.with(3, 90))))
    }
}
