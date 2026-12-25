package com.sonneto.naitoolandroid

import org.junit.*
import org.junit.Assert.*
import com.google.gson.JsonParser
import okhttp3.mockwebserver.*
import okio.Buffer
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.rules.TemporaryFolder

class GenerationTest {
    @get:Rule val temp = TemporaryFolder()
    private val opus = Balance(10008,100,3)

    @Test fun sizeAndSeed() {
        assertEquals(11, sizes.values.flatten().size)
        sizes.values.flatten().forEach { (w,h) -> Options(width = w,height = h).validate() }
        assertEquals(64, snap(0))
        assertEquals(2048, snap(4096))
        assertEquals(832, snap(840))
        assertEquals(896, snap(864))
        assertEquals(832 to 1216, bestSize(832,1216))
        assertEquals(4096 to 256, bestSize(1000,10))
        assertNotEquals("0", Options().resolved().seed)
        val seed = "18446744073709551616"
        assertEquals(seed, Options(seed = seed).resolved().payload().getAsJsonObject("parameters")["seed"].asString)
    }

    @Test fun quota() {
        val balance = Balance.parse("""{"subscription":{"tier":3,"trainingStepsLeft":{"fixedTrainingStepsLeft":10000,"purchasedTrainingSteps":8},"usage":{"percent":100}}}""")
        val q = Quota(listOf(balance), Options())
        assertEquals(10008L, q.points)
        assertEquals(1730L,q.v5Pictures)
        assertEquals("∞",q.anlasPictures)
        assertEquals("2,001",Quota(listOf(balance), Options(refs = listOf(Reference("x")))).anlasPictures)
        assertEquals(30, opus.cost(Options(steps = 29)))
        assertTrue(opus.copy(active = false).cost(Options()) > 0)
        val half = Balance.parse("""{"subscription":{"trainingStepsLeft":33,"usage":{"percent":55,"timeUntilNextPercent":121}}}""")
        assertEquals(91L,half.recoveryMinutes)
        val many = Quota(listOf(half,null,balance),Options())
        assertEquals(2,many.selected)
        assertEquals(10041L,many.points)
        assertEquals(2681L,many.v5Pictures)
        val over = Balance.parse("""{"subscription":{"usage":{"isNegative":true,"percent":22}}}""")
        assertNull(Quota(listOf(over), Options()).selected)
        assertEquals(0,over.percent)
    }

    @Test fun protection() {
        val p = Protection(enabled = true)
        p.check(Options())
        listOf(Options(steps = 29), Options(width = 1216), Options(refs = listOf(Reference("a")))).forEach {
            assertThrows(IllegalArgumentException::class.java) { p.check(it) }
        }
        assertThrows(IllegalArgumentException::class.java) { Options(width = 2048,height = 2048,steps = 50).validate() }
    }

    @Test fun modelsAndCaptions() {
        val o = Options(positive = "garden",negative = "blur",variety = true,
            roles = listOf(Role("traveler","hat",true,20,30),Role(enabled = false)),
            refs = listOf(Reference("a",1,200,20,true),Reference("b",3),Reference("c",enabled = false)))
        for (model in models) {
            val opt = o.withModel(model)
            val p = opt.payload().getAsJsonObject("parameters")
            assertTrue(p["variety"].asBoolean)
            assertEquals(opt.v5,p.has("straight_alpha"))
            assertEquals(opt.v3,p.has("sm"))
            assertEquals(opt.v5 || opt.v45,p.has("director_reference_descriptions"))
            if (!opt.v3) {
                val chars = p["v4_negative_prompt"].asJsonObject["caption"].asJsonObject["char_captions"].asJsonArray
                assertEquals(1, chars.size())
                assertEquals("hat", chars[0].asJsonObject["char_caption"].asString)
                assertEquals(.2, chars[0].asJsonObject["centers"].asJsonArray[0].asJsonObject["x"].asDouble, .0001)
            }
            if (opt.v45) {
                assertEquals("[1.0]",p["director_reference_strength_values"].toString())
                assertEquals("[0.8]",p["director_reference_secondary_strength_values"].toString())
            }
            if (opt.v5) {
                assertEquals("[2.0,1.0]",p["director_reference_strength_values"].toString())
                assertTrue(p.toString().contains("character_mainoutfit"))
                assertTrue(p.toString().contains("costume"))
            }
        }
        assertEquals(22,o.maxRoles)
        assertEquals(6,o.withModel(models[2]).maxRoles)
        assertTrue(o.withModel(models[2]).payload()["input"].asString.contains("masterpiece"))
    }

    @Test fun apiRawAndZip() {
        val data = byteArrayOf(-119,80,78,71,13,10,26,10,0,0,0,0,0)
        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z ->
                z.putNextEntry(ZipEntry("notes.txt")); z.write(1)
                z.putNextEntry(ZipEntry("0.png")); z.write(data)
            }
        }.toByteArray()
        MockWebServer().use { server ->
            val client = NovelApi(server.url("/").toString().trimEnd('/'))
            for (response in listOf(data,zip)) {
                server.enqueue(MockResponse().setBody(Buffer().write(response)))
                val o = Options(seed = "567", refs = listOf(Reference("sample")))
                assertArrayEquals(data,client.generate("demo",o,temp.root) { "YWJj" })
                val request = server.takeRequest()
                assertEquals("/ai/generate-image",request.path)
                assertEquals("Bearer demo",request.getHeader("Authorization"))
                val p = JsonParser.parseString(request.body.readUtf8()).asJsonObject["parameters"].asJsonObject
                assertEquals(567,p["seed"].asInt)
                assertTrue(p["skip_cfg_above_sigma"].isJsonNull)
                assertEquals("YWJj",p["director_reference_images"].asJsonArray[0].asString)
                assertEquals(0,temp.root.listFiles()!!.size)
            }
            server.enqueue(MockResponse().setResponseCode(401))
            assertEquals(401,assertThrows(ApiFailure::class.java) { client.balance("demo") }.status)
        }
    }
}
