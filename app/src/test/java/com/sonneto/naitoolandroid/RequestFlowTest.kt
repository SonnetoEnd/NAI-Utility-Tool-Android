package com.sonneto.naitoolandroid

import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import java.util.Base64
import java.io.IOException

class RequestFlowTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun modesOnlyUseEligibleAccountsAndPreferFree() {
        val balances = listOf(Balance(40, 10, 3), Balance(1000, 99), null,
            Balance(45, 70, 3), Balance(1, 0, 3))
        val o = Options()
        fun selected(mode: Routing, after: Int = -1) = Quota(balances, o, mode, after, true).selected
        assertEquals(3, selected(Routing.MOST))
        assertEquals(0, selected(Routing.LEAST))
        assertEquals(3, selected(Routing.ROTATE, 0))
        assertEquals(0, selected(Routing.ROTATE, 3))
        repeat(12) { assertTrue(selected(Routing.RANDOM) in listOf(0,3)) }
        val paid = o.copy(steps = 50)
        assertEquals(1, Quota(balances, paid, Routing.LEAST).selected)
        assertEquals(3, Quota(balances, o.copy(model = models[2]), Routing.LEAST, 0).selected)
        assertEquals(5, Quota(balances, o, extra = 5).cost)
        assertTrue(paid.baseCostAt(.5) < paid.baseCost)
    }

    @Test fun dimensionProtectionFollowsEditedSideAndLimitsSteps() {
        val base = Options()
        val p = Protection(enabled = true)
        val wide = p.constrain(base, base.copy(width = 2048, steps = 45))
        assertEquals(2048, wide.width)
        assertEquals(512, wide.height)
        assertEquals(28, wide.steps)
        val tall = p.constrain(base, base.copy(height = 2048))
        assertEquals(512, tall.width)
        assertEquals(2048, tall.height)
        val selected = p.constrain(base, base.copy(width = 1472, height = 1472))
        p.check(selected)
        assertEquals(1024, selected.width)
        assertEquals(1024, selected.height)
        assertEquals(base.copy(width=2048), Protection().constrain(base,base.copy(width=2048)))
    }

    @Test fun oldDraftAndSeparatedStyleSendExactlyOnce() {
        val original = json.fromJson("""{"positive":"sky"}""", Options::class.java)
        assertEquals("", original.stylePrompt)
        val combined = original.copy(stylePrompt = "look", roles = listOf(Role("1girl, 11girl", "1other, 1boy"),
            Role("1boy", enabled = false))).expandShortcuts(listOf(Shortcut("look", "lineart")))
            .combinePromptFields().cleanRoleTags()
        assertEquals("lineart, sky", combined.positive)
        assertEquals(combined, combined.combinePromptFields())
        assertEquals(Role("girl, 11girl", "other, boy"), combined.roles.first())
        assertEquals("1boy", combined.roles.last().positive)
        assertEquals("sky", original.positive)
    }

    private val first = byteArrayOf(-119,80,78,71,13,10,26,10,0,0,0,0,1)
    private val last = first.copyOf().apply { this[lastIndex] = 2 }
    private fun data(bytes: ByteArray) = "data: {\"image\":\"${Base64.getEncoder().encodeToString(bytes)}\"}\r\n\r\n"

    @Test fun streamReportsPreviewAndReturnsOnlyTheLastImage() {
        MockWebServer().use { server ->
            val api = NovelApi(server.url("/").toString().trimEnd('/'))
            val frames = mutableListOf<ByteArray>()
            val o = Options(seed = "21", refs = listOf(Reference("test")))
            val signatures = mutableListOf<String>()
            val events = ": ping\n\ndata: bad\n\ndata: {\"image\":\"not-base64\"}\n\n" +
                data(first) + data(last) + "data: [DONE]\n\n" + data(first)
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setChunkedBody(events, 9))
            val result = api.render("test",o,temp.root,o.payload(),{ frames += it },{ signatures += it }) { "YWJj" }
            val request = server.takeRequest()
            assertEquals("/ai/generate-image-stream",request.path)
            assertEquals("text/event-stream",request.getHeader("Accept"))
            assertTrue(request.body.readUtf8().contains("\"stream\":\"sse\""))
            assertArrayEquals(last, result)
            assertArrayEquals(first, frames.first())
            server.enqueue(MockResponse().setBody(Buffer().write(last)))
            api.render("test",o,temp.root,o.payload(),null,{ signatures += it }) { "YWJj" }
            assertEquals(signatures[0], signatures[1])
            assertThrows(IllegalArgumentException::class.java) {
                api.render("test",o,temp.root,o.payload(),null,{ require(it != signatures.first()) }) { "YWJj" }
            }
            assertEquals(2,server.requestCount)
            assertTrue(temp.root.listFiles()!!.isEmpty())
        }
    }

    @Test fun emptyOrFailedStreamDoesNotBecomeSavedImage() {
        assertThrows(IOException::class.java) { Buffer().writeUtf8("data: [DONE]").readFrames {} }
        assertThrows(IOException::class.java) {
            Buffer().writeUtf8(data(first)+"data: {\"error\":\"failed\"}\n\n").readFrames {}
        }
    }
}
