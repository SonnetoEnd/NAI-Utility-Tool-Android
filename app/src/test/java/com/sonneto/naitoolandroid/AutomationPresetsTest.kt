package com.sonneto.naitoolandroid

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

class AutomationPresetsTest {
    @Test fun legacyJsonKeepsOldBehavior() {
        val old = json.fromJson("""{"minMs":500,"maxMs":7500,"limit":2,"upscale":true}""",
            AutomationSettings::class.java)
        assertEquals(AutomationSettings(500, 7500, 2, upscale = true), old)
        old.validate()
        val options = Options(positive = "draft")
        assertEquals(options, old.randomize(options, listOf(Shortcut("a", "other"))))
        val custom = old.copy(styleOverride = StyleSettings(count = 4, weighted = true), randomSize = true,
            sizePresets = automationSizes, randomPrompt = true, presetName = "Test")
        custom.validate()
        assertEquals(custom, json.fromJson(json.toJson(custom), AutomationSettings::class.java))
    }

    @Test fun eachDrawUsesOneWholeShortcutAndLeavesDraftIntact() {
        val options = Options(positive = "draft", negative = "negative", roles = listOf(Role("a")), stylePrompt = "style")
        val settings = AutomationSettings(randomSize = true, randomPrompt = true)
        val pool = mutableListOf(Shortcut("a", "sun, rain"), Shortcut("b", "night, clouds"), Shortcut("c", " "))
        val batch = AutomationRun(settings, pool)
        pool.clear()
        val random = Random(10)
        val draws = List(100) { settings.randomize(options, batch.shortcuts, random) }
        assertEquals(setOf("sun, rain", "night, clouds"), draws.map { it.positive }.toSet())
        assertEquals(settings.sizePresets.toSet(), draws.map { "${it.width}x${it.height}" }.toSet())
        draws.forEach { assertEquals(options.copy(positive = it.positive, width = it.width, height = it.height), it) }
        assertEquals(options, settings.copy(sizePresets = emptyList()).randomize(options, listOf(Shortcut("", " "))))
    }

    @Test fun checkAllPossibleSizesAndCostsBeforeStarting() {
        val settings = AutomationSettings(randomSize = true, sizePresets = listOf("1024x1024", "1024x1536"))
        val options = Options()
        val plan = settings.checkCandidates(options, Protection())
        assertEquals(0..plan.last().baseCost, plan.automationCosts(listOf(Balance(10000, 100, tier = 3))))
        assertNull(plan.automationCosts(listOf(null)))
        assertTrue(assertThrows(IllegalArgumentException::class.java) {
            settings.checkCandidates(options, Protection(enabled = true))
        }.message.orEmpty().contains("1024 × 1536"))
        val large = settings.copy(sizePresets = listOf("1024x1024", "2048x2048"))
        assertThrows(IllegalArgumentException::class.java) { large.checkCandidates(options.copy(steps = 50), Protection()) }
        assertThrows(IllegalArgumentException::class.java) {
            large.copy(upscale = true, upscaleTenths = 40).checkCandidates(options, Protection())
        }
        listOf("0x0", "1024x1025", "1024", "512x512x512", "4096x4096").forEach {
            assertThrows(IllegalArgumentException::class.java) { settings.copy(sizePresets = listOf(it)).validate() }
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AutomationPresetStorageTest {
    @Test fun namedPresetsRequireExplicitOverwrite() {
        val store = AutomationPresets(RuntimeEnvironment.getApplication())
        val first = AutomationSettings(randomPrompt = true, limit = 8)
        val second = first.copy(limit = 3)
        assertEquals("Test", store.save(" Test ", first))
        store.save("夜间", second)
        assertThrows(IllegalArgumentException::class.java) { store.save("test", second) }
        assertEquals(first.copy(presetName = "Test"), store.load("Test"))
        store.save("Test", second, overwrite = true)
        assertEquals(second.copy(presetName = "Test"), store.load("Test"))
        store.delete("Test")
        assertEquals(listOf("夜间"), store.names)
        assertThrows(IllegalArgumentException::class.java) { store.load("Test") }
    }
}
