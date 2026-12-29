package com.sonneto.naitoolandroid

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WildcardTest {
    private fun library() = WildcardLibrary(RuntimeEnvironment.getApplication())

    @Test fun releaseAssetsAndEditsRoundTrip() = runBlocking {
        val original = library()
        original.reload()
        assertEquals("", original.error)
        assertEquals(506, original.names.size)
        assertEquals(18512, original.total)
        val colors = original.entry("colors")!!.source
        val large = original.names.maxBy { original.entry(it)!!.source.length }
        val source = original.entry(large)!!.source
        assertTrue(wildcardPages(source).size > 1)
        assertEquals(source, wildcardPages(source).joinToString("\n"))
        original.save("colors", "pink", create = false)
        original.save("自建\\我的.txt", "\uFEFF# 注释\r\n海蓝\r\n紫色", create = true)
        val loaded = library()
        loaded.reload()
        assertEquals(507, loaded.names.size)
        assertEquals("pink", loaded.entry("Colors")!!.source)
        assertTrue(loaded.entry("colors")!!.edited)
        assertEquals(2, loaded.entry("自建/我的")!!.count)
        loaded.reset("Colors")
        loaded.reset("自建/我的")
        original.reload()
        assertEquals(colors, original.entry("colors")!!.source)
        assertNull(original.entry("自建/我的"))
    }

    @Test fun matchesDesktopRandomOrderAndPoolRecycling() = runBlocking {
        val lib = library()
        lib.save("deck", "0\n1\n2\n3\n4", true)
        // System.Random.Next(pool.Count) followed by RemoveAt, with the desktop seed conversion.
        val fixtures = mapOf(
            "123" to "4, 3, 2, 1, 0, 0, 1, 2",
            "42" to "3, 0, 1, 4, 2, 1, 3, 2",
            "-2147483648" to "3, 4, 2, 1, 0, 2, 4, 1",
            "2147483647" to "3, 4, 2, 1, 0, 2, 4, 1",
            "004294967295" to "0, 4, 1, 3, 2, 4, 2, 0",
            "中文种子" to "1, 2, 4, 0, 3, 1, 2, 4"
        )
        for ((seed, expected) in fixtures) {
            val input = Options(seed = seed, positive = "[__DECK@8__]")
            assertEquals(seed, "[$expected]", lib.expand(input, true).positive)
        }
    }

    @Test fun fieldsShareVariablesAndRandomStream() = runBlocking {
        val lib = library()
        lib.save("deck", (0..9).joinToString("\n"), true)
        val skipped = Role("__missing__", enabled = false)
        val opts = Options(positive = "__Deck@A__, __deck__", negative = "__@a__, __deck__",
            seed = "42", roles = listOf(skipped, Role("__deck@B__, __@a__", "__@B__, __deck__")))
        assertEquals(opts.copy(positive = "6, 1", negative = "6, 1", roles = listOf(skipped, Role("5, 6", "5, 1"))),
            lib.expand(opts, true))
        val plain = Options(positive = "example")
        assertSame(plain, lib.expand(plain, true))
    }

    @Test fun syntaxAndWeights() = runBlocking {
        val lib = library()
        lib.save("demo", "# test\nblue|1.05", true)
        lib.save("nested", "__demo__", true)
        val input = Options(positive = "demo, DEMO,x demo,__demo__,__nested__")
        assertEquals("demo, DEMO,x demo,1.05::blue::,__demo__", lib.expand(input, true).positive)
        assertEquals("1.05::blue::,1.05::blue::,x demo,1.05::blue::,__demo__", lib.expand(input, false).positive)
        assertEquals("{blue}", lib.expand(Options(model = models.last(), positive = "__demo__"), true).positive)
        assertEquals("a|b", WildcardEntry("x","a|b",false,true).render(0, false))
        assertEquals("[blue]", WildcardEntry("x","blue|0.95",false,true).render(0, true))
        assertEquals("1.2::red::", WildcardEntry("x","red|1.2",false,true).render(0, false))
        assertTrue(runCatching { WildcardEntry("x","red|0",false,true).render(0, true) }.isFailure)
    }

    @Test fun malformedAndOversizedInputsFailWithoutOverwriting() = runBlocking {
        val lib = library()
        lib.save("demo", "safe", true)
        for (badName in listOf("../demo", "\\demo", "a//b", "c:/file", "a@2", "a__b", "a.txt.txt", "Demo")) {
            assertTrue(badName, runCatching { lib.save(badName, "oops", true) }.isFailure)
        }
        for (badText in listOf("", "# nothing", "bad|NaN", "a".repeat(8193), "b\n".repeat(20001))) {
            assertTrue(runCatching { lib.save("demo", badText, false) }.isFailure)
        }
        val tokens = listOf("__demo@0__", "__demo@129__", "__@undefined__", "__demo@__", "__missing__", "__demo@128__".repeat(5))
        for (bad in tokens) assertTrue(bad, runCatching { lib.expand(Options(positive = bad), true) }.isFailure)
        lib.reload()
        assertEquals("safe", lib.entry("demo")!!.source)
    }
}
