package com.sonneto.naitoolandroid

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class PromptEditingTest {
    private val all = CleanRule.entries.toSet()
    @Test fun normalizeAllFields() {
        assertEquals("blue，sky", normalizePrompt("blue, sky", all - CleanRule.HALF))
        val source = Options(positive = "Sky， SKY、blue_hair, 中文, __My_风格__, artist:TEST\nBest Quality, [[_]], 0.5:: ::",
            negative = "【BLUR】, /jpeg_artifacts", roles = listOf(Role("RED_HAIR","BAD\nBad",enabled = false)))
        val clean = source.mapPrompts { normalizePrompt(it, all) }
        assertEquals("sky, blue hair, __My_风格__, test",clean.positive)
        assertEquals("blur, jpeg artifacts",clean.negative)
        assertEquals(Role("red hair","bad",enabled = false),clean.roles.single())
        assertEquals("Sky，中文，（Test）",normalizePrompt("Sky,中文,(Test)", emptySet()))
        assertEquals("blue_hair, Cloud",normalizePrompt("blue_hair\nCloud",setOf(CleanRule.LINES,CleanRule.HALF)))
        assertEquals("1.3::garden::",normalizePrompt("1.3::garden::, {}, -0.2::_,_::",all))
    }

    @Test fun emptyWeightsAndNestedBrackets() {
        val input = "cat, { }, [__ ], ( ), < >, -1.2::  ::, {[()]}, {dog}, [fox], 1.3::lake::"
        assertEquals("cat, {dog}, [fox], 1.3::lake::", normalizePrompt(input, all - CleanRule.WILD))
        assertEquals("sun, __Sky_Blue__", normalizePrompt("SUN, __Sky_Blue__, {,}, [,]", all))
    }

    @Test fun clearAndResetHaveSeparateScopes() {
        val o = Options(model = models[3], width = 512, height = 768, positive = "x",negative = "n",
            steps = 46, seed = "999", variety = true, sampler = "k_euler",
            refs = listOf(Reference("a")), roles = listOf(Role("one")))
        assertEquals(Options(width = 512,height = 768,positive = "x",negative = "n",
            roles = o.roles,refs = o.refs),o.resetParameters())
        assertEquals(o.copy(positive = "",negative = "",roles = emptyList(), refs = emptyList()),o.clearPrompts())
    }

    @Test fun substituteOnlyFullTagsOnce() {
        val keys = listOf(Shortcut(" SKY ", "Clouds, sun"),Shortcut("sky","ignored"),Shortcut("sun","orange"),Shortcut())
        assertEquals(2,canonicalShortcuts(keys).size)
        val o = Options(positive = "SKY, sky blue\nSun",negative = "sky",roles = listOf(Role("sky","SUN")))
        val result = o.expandShortcuts(keys)
        assertEquals("Clouds, sun, sky blue, orange",result.positive)
        assertEquals("Clouds, sun",result.negative)
        assertEquals(Role("Clouds, sun","orange"),result.roles.single())
        assertEquals("SKY, sky blue\nSun",o.positive)
        assertEquals(o,o.expandShortcuts(emptyList()))
    }

    @Test fun styleFrequencyWeightsAndTarget() {
        val tags = listOf(StyleTag(100,"style_123"),StyleTag(81,"tag_two"),StyleTag(80,"third"),StyleTag(3,"excluded"))
        assertEquals(3,tags.eligible(80))
        val style = tags.drawStyle(StyleSettings(10,80,false),Random(9))
        assertEquals(setOf("style 123","tag two","third"),style.split(", ").toSet())
        assertEquals("",tags.drawStyle(StyleSettings(4,101,true)))
        val weighted = tags.drawStyle(StyleSettings(1,100,true),Random(2))
        assertTrue(weighted.endsWith("::style 123 ::"))
        assertTrue(weighted.substringBefore("::").toDouble() in .5..2.0)
        assertEquals(Options(positive="x",negative="style, y"),Options(positive="x",negative="y").prependStyle("style",true))
    }

    @Test fun recognizeArtistNamesAndWeightBounds() {
        val deck = artistDeck("whate=3r, shirasu uni，wakeme yogurt、hanahiyo (hoimin)\r\nSHIRASU_uni, ,")
        assertEquals(listOf("whate=3r", "shirasu uni", "wakeme yogurt", "hanahiyo (hoimin)"), deck.map { it.tag })
        assertEquals(75, parseWeight(".75"))
        assertEquals(200, parseWeight("2.0"))
        assertEquals(-25, parseWeight("-0.25"))
        listOf("", "1.234", "2e5", "NaN", "99999999999999999").forEach { assertNull(parseWeight(it)) }
        val settings = StyleSettings(3, 0, true, 73, 98)
        repeat(100) {
            val cards = deck.drawStyle(settings, Random(it)).split(", ")
            assertEquals(3, cards.map { it.split("::")[1] }.distinct().size)
            assertTrue(cards.all { it.substringBefore("::").toDouble() in 0.73..0.98 })
        }
        val fixed = settings.copy(count = 1, low = 125, high = 125)
        val one = deck.drawStyle(fixed, Random(9))
        assertTrue(one.startsWith("1.25::"))
        assertNotEquals(one, deck.drawStyle(fixed, Random(9), one))
        assertEquals(one, Options().prependStyle(one, false).positive)
    }

    @Test fun oldStyleSettingsKeepDefaultBounds() {
        val old = json.fromJson("""{"count":2,"minimum":90,"weighted":true}""", StyleSettings::class.java)
        assertEquals(StyleSettings(2, 90, true), old)
    }

    @Test fun artistOverridesFollowNamesAndRespectGlobalToggle() {
        val names = "hanahiyo (hoimin), SHIRASU_uni, whate=3r, wakeme yogurt"
        val deck = artistDeck(names)
        val settings = StyleSettings(4, 0, true, 25, 45, names, artistWeights = mapOf(
            "whate=3r" to ArtistWeight(110, 110), "shirasu uni" to ArtistWeight(65, 80)))
        assertEquals(settings, json.fromJson(json.toJson(settings), StyleSettings::class.java))
        repeat(50) { seed ->
            val draw = deck.drawStyle(settings, Random(seed))
            val cards = draw.split(", ").associate {
                it.split("::")[1] to parseWeight(it.substringBefore("::"))!!
            }
            assertEquals(110, cards.getValue("whate=3r"))
            assertTrue(cards.getValue("SHIRASU uni") in 65..80)
            assertTrue(cards.getValue("wakeme yogurt") in 25..45)
            assertTrue(cards.getValue("hanahiyo (hoimin)") in 25..45)
            val single = settings.copy(count = 1)
            val pick = deck.drawStyle(single, Random(seed))
            val second = deck.drawStyle(single, Random(seed), previous = pick)
            assertNotEquals(pick, second)
            assertEquals(deck.drawStyle(single.copy(artistWeights = emptyMap()), Random(seed)).split("::")[1],
                pick.split("::")[1])
        }
        assertFalse(deck.drawStyle(settings.copy(weighted = false)).contains("::"))
    }
}
