package com.sonneto.naitoolandroid

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class PromptAssistTest {
    private val numeric = WeightSyntax.NUMERIC
    private val classic = WeightSyntax.CLASSIC
    private val sd = WeightSyntax.SD

    @Test fun suggestionsUsePackagedDataAndRespectSourceOrder() {
        val csv = listOf("src/main/assets/tagsheet/danbooru.csv", "app/src/main/assets/tagsheet/danbooru.csv")
            .map(::File).first { it.isFile }.readText()
        val catalog = TagCatalog(csv)
        assertEquals("highres", catalog.search("high res", TagScope.ALL).first().text)
        assertEquals("blue hair", catalog.search("/blueh", TagScope.SUBJECT).first().text)
        assertEquals(626517, catalog.search("BLUE HAI", TagScope.SUBJECT).first().count)
        val artists = catalog.search("a", TagScope.ARTISTS)
        assertTrue(artists.isNotEmpty() && artists.all { it.category == 1 })
        assertTrue(artists.zipWithNext().all { (a, b) -> a.count >= b.count })
    }

    @Test fun aliasesNeverDuplicateCanonicalTagOrBleedIntoNextRow() {
        val catalog = TagCatalog("blue_hair,0,123,\"blue_hair_color,bluehaired\"\r\nblue_sky,1,20,blue_s")
        val choices = catalog.search("blue", TagScope.ALL)
        assertEquals(listOf("blue hair", "blue sky"), choices.map { it.text })
        assertEquals("bluehaired", catalog.search("bluehai", TagScope.SUBJECT).single().alias)
        assertEquals("blue sky", catalog.search("blue", TagScope.ARTISTS).single().text)
        assertTrue(catalog.search("bluehairedblue", TagScope.ALL).isEmpty())
    }

    @Test fun suggestionsKeepDelimitersAndPrefixOutsideReplacement() {
        val input = "red, 1.4::source#bluerr::, sky"
        val value = TextFieldValue(input, TextRange(input.indexOf("err")))
        val token = completionToken(value)!!
        assertEquals("blu", token.query)
        assertEquals("red, 1.4::source#blue eyes::, sky", token.insert(value, "blue eyes").text)
        val last = TextFieldValue("cloud", TextRange(5))
        assertEquals("clouds, ", completionToken(last)!!.insert(last, "clouds").text)
        assertNull(completionToken(last.copy(selection = TextRange(1, 3))))
        assertEquals("__天空/云朵__", wildcardCandidates("__云", listOf("天空/云朵", "草")).single().text)
    }

    @Test fun editingRespectsSelectionAndCaret() {
        val raw = TextFieldValue("sky, red hair", TextRange(5, 8))
        val weighted = adjustPromptWeight(raw, true, false)
        assertEquals("sky, 1.1::red:: hair", weighted.text)
        assertEquals(raw.text, adjustPromptWeight(weighted, false, false).text)
        val caret = raw.copy(selection = TextRange(7))
        val classic = adjustPromptWeight(caret, false, true)
        assertEquals("sky, [red hair]", classic.text)
        assertEquals(raw.text, adjustPromptWeight(classic, true, true).text)
        assertEquals("sky, target#red hair", insertInteraction(raw, "target#").text)
        assertEquals("sky, __red__ hair", wrapWildcard(raw).text)
        assertEquals(TextRange(9), wrapWildcard(caret).selection)
    }

    @Test fun nestedConversionAndUnfinishedInput() {
        assertEquals("1.103::sky::", convertPromptWeights("{{sky}}", classic, numeric))
        assertEquals("{{sky}}", convertPromptWeights("1.103::sky::", numeric, classic))
        assertEquals("sky", convertPromptWeights("{[sky]}", classic, sd))
        assertEquals("1.2::sky::", convertPromptWeights("(sky:1.2)", sd, numeric))
        assertEquals("[sky:0.5]", convertPromptWeights("0.5::sky::", numeric, sd))
        assertEquals("0.5::sky::", convertPromptWeights("[sky:0.5]", sd, numeric))
        assertEquals("(sky 3:-2)", convertPromptWeights("-2::sky 3::", numeric, sd))
        assertEquals("-2::sky::", convertPromptWeights("-2::sky::", numeric, classic))
        assertEquals("\\(x\\), (y", convertPromptWeights("\\(x\\), (y", sd, numeric))
        assertTrue(weightRegions("-1::sky").isEmpty())
        assertEquals(7, weightRegions("-1::sky", highlightIncomplete = true).single().end)
    }

    @Test fun styleIsMergedOnceAndUsesSameEditingRulesAsPrompts() {
        val options = Options(positive = "sky", stylePrompt = "ink", negative = "noise", roles = listOf(Role("a"), Role("b")))
        val updated = options.insertSingleStyle("brush", false, true)
        assertEquals("brush, ink", updated.stylePrompt)
        val merged = updated.expandShortcuts(listOf(Shortcut("ink", "black ink"))).combinePromptFields()
        assertEquals("brush, black ink, sky", merged.positive)
        assertEquals(merged, merged.combinePromptFields())
        assertEquals("brush, noise", options.insertSingleStyle("brush", true, true).negative)
        assertEquals("", options.clearPrompts().stylePrompt)
        assertEquals("ink", options.resetParameters().stylePrompt)
        assertEquals("b", options.roles.movePromptItem(1, 0).first().positive)
        assertSame(options.roles, options.roles.movePromptItem(0, -1))
    }
}
