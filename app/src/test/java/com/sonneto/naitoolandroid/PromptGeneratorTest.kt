package com.sonneto.naitoolandroid

import com.google.gson.JsonParser
import java.io.IOException
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class PromptGeneratorTest {
    @Test fun requestModelsAndWireFormat() {
        val instructions = PromptMode.entries.map { mode ->
            val req = buildPromptRequest("雪山湖泊", mode, "glm-4-6")
            assertEquals("https://text.novelai.net/oa/v1/chat/completions", req.url.toString())
            assertEquals("text/event-stream", req.header("Accept"))
            assertNull(req.header("Authorization"))
            val buf = Buffer()
            req.body!!.writeTo(buf)
            val payload = JsonParser.parseString(buf.readUtf8()).asJsonObject
            assertEquals("glm-4-6", payload["model"].asString)
            assertEquals(320, payload["max_tokens"].asInt)
            assertTrue(payload["stream"].asBoolean)
            val instruction = payload["messages"].asJsonArray.single().asJsonObject["content"].asString
            assertTrue(instruction.contains("<idea>\n雪山湖泊\n</idea>"))
            assertTrue(instruction.contains(mode.rule))
            instruction
        }
        assertEquals(3, instructions.distinct().size)
    }

    @Test fun opusFallsBackOnlyWhenAppropriate() {
        val seen = mutableListOf<String>()
        val result = requestGeneratedPrompt("https://image.novelai.net", true, "lighthouse", PromptMode.MIXED) { request ->
            val buffer = Buffer()
            request.body!!.writeTo(buffer)
            seen += JsonParser.parseString(buffer.readUtf8()).asJsonObject["model"].asString
            if (seen.size == 1) throw ApiFailure(403)
            "lighthouse"
        }
        assertEquals(listOf("xialong-v1", "glm-4-6"), seen)
        assertEquals(GeneratedPrompt("glm-4-6", "lighthouse"), result)
        var tries = 0
        assertThrows(ApiFailure::class.java) {
            requestGeneratedPrompt("https://image.novelai.net", true, "idea", PromptMode.TAGS) {
                tries++
                throw ApiFailure(429)
            }
        }
        assertEquals(1, tries)
        assertThrows(IllegalArgumentException::class.java) {
            requestGeneratedPrompt("https://image.novelai.net.example.org", false, "idea", PromptMode.TAGS) {
                error("Custom endpoint must be rejected before sending anything")
            }
        }
    }

    @Test fun onlyActiveSubscriptionsQualifyAndOriginalIndicesArePreserved() {
        val empty = Balance(null, null, tier = 0)
        val basic = empty.copy(tier = 1)
        val opus = empty.copy(tier = 3)
        val stale = opus.copy(expires = 0)
        val off = opus.copy(active = false)
        assertEquals(listOf(null, null, basic, null, null), listOf(null, empty, basic, stale, off).promptAccounts())
        assertEquals(listOf(null, opus, null, null, opus), listOf(basic, opus, stale, off, opus).promptAccounts())
    }

    @Test fun streamParsesFencesBothFieldTypesAndStop() {
        val buffer = Buffer().writeUtf8("""
            : ping
            data: {bad}
            data: {"choices":[{"delta":{"content":"note ****  blue_"}}]}
            data: {"choices":[{"text":"sky,\n clouds, **** more"}]}
            data: [DONE]
            data: {"error":"unexpected"}
        """.trimIndent())
        assertEquals("blue sky, clouds", parseGeneratedPrompt(buffer))
        assertThrows(IOException::class.java) { parseGeneratedPrompt(Buffer().writeUtf8("data: [DONE]\n")) }
        assertThrows(IOException::class.java) { parseGeneratedPrompt(Buffer().writeUtf8("data: {\"error\":\"failed\"}")) }
    }

    @Test fun guideSearchFindsCommandsAndMatchesDescriptions() {
        assertEquals(helpArticles, matchingHelp("  "))
        assertTrue(matchingHelp("  vIbE  ").any { it.first.contains("氛围迁移") })
        assertTrue(matchingHelp("音量上键").any { it.first.contains("伪息屏") })
        assertTrue(matchingHelp("找不到该词条").isEmpty())
    }
}
