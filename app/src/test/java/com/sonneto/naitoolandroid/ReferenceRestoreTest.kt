package com.sonneto.naitoolandroid

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.runBlocking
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
class ReferenceRestoreTest {
    private fun png(): ByteArray {
        val image = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        image.eraseColor(0xff229944.toInt())
        val stream = ByteArrayOutputStream()
        assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, stream))
        image.recycle()
        return stream.toByteArray()
    }

    private fun inspected(data: Map<String, Any>): Inspected {
        val raw = json.toJson(mapOf("model" to "nai-diffusion-5-full", "parameters" to data + ("prompt" to "test")))
        val info = NaiData.read(mapOf("Software" to "NovelAI", "Comment" to raw))
        return Inspected(File("never-read.png"), 16, 16, requireNotNull(info), "test", png = true)
    }

    @Test fun directorReferencesPreserveAlignedFieldsAcrossMissingImages() = runBlocking {
        val library = Library(RuntimeEnvironment.getApplication())
        val bytes = png()
        val encoded = Base64.getEncoder().encodeToString(bytes)
        val image = inspected(mapOf(
            "director_reference_images" to listOf("", encoded, "data:image/png;base64,$encoded"),
            "director_reference_strengths" to listOf(1, 2.7, 7),
            "director_reference_secondary_strength_values" to listOf(0.3, 0.23, 2),
            "director_reference_descriptions" to listOf("style", "character_mainoutfit", "character&style_anyoutfit")
                .map { mapOf("caption" to mapOf("base_caption" to it)) }
        ))
        assertTrue(canRestoreReferences(image))
        val restored = restoreReferences(image, library)
        assertEquals(2, restored.size)
        assertEquals("character_mainoutfit", restored[0].caption(true))
        assertEquals("character&style_anyoutfit", restored[1].caption(true))
        assertEquals(270, restored[0].strengthFor(true))
        assertEquals(100, restored[0].strengthFor(false))
        assertEquals(77, restored[0].fidelity)
        assertEquals(500, restored[1].strength)
        assertEquals(0, restored[1].fidelity)
        assertNotEquals(restored[0].file, restored[1].file)
        assertArrayEquals(bytes, library.source(restored[0]).readBytes())
    }

    @Test fun objectAndLegacyFieldsRestoreOnlyInlinePixels() = runBlocking {
        val library = Library(RuntimeEnvironment.getApplication())
        val encoded = Base64.getEncoder().encodeToString(png())
        val objectRef = inspected(mapOf("precise_references" to listOf(mapOf(
            "reference_image" to encoded, "fileName" to "../other-file.png", "type" to "character",
            "prefer_same_outfit" to true, "reference_strength" to .45, "fidelity" to .33
        ))))
        val result = restoreReferences(objectRef, library).single()
        assertEquals("character_mainoutfit", result.caption(true))
        assertEquals(45, result.v45Strength)
        assertEquals(33, result.fidelity)
        assertEquals(result.file, UUID.fromString(result.file).toString())
        val old = inspected(mapOf(
            "reference_image_multiple" to listOf(encoded), "reference_strength_multiple" to listOf(2),
            "reference_fidelity_multiple" to listOf(.2), "reference_type_multiple" to listOf("outfit")
        ))
        val legacy = restoreReferences(old, library).single()
        assertEquals(3, legacy.type)
        assertEquals(100, legacy.strength)
        assertEquals(20, legacy.fidelity)
    }

    @Test fun pathsUrlsAndVibesNeverBecomeReferences() = runBlocking {
        val library = Library(RuntimeEnvironment.getApplication())
        val invalid = inspected(mapOf("director_reference_images" to listOf("../file.png", "content://local/img",
            "https://example.invalid/picture.png", "file:///storage/image.png", "data:image/png;base64,AAAA")))
        assertFalse(canRestoreReferences(invalid))
        assertTrue(restoreReferences(invalid, library).isEmpty())
        val vibe = inspected(mapOf("reference_image_multiple" to listOf(Base64.getEncoder().encodeToString(png()))))
        assertFalse(canRestoreReferences(vibe))
        assertTrue(restoreReferences(vibe, library).isEmpty())
    }
}
