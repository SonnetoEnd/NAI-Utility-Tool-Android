package com.sonneto.naitoolandroid

import org.junit.Test
import java.io.*
import java.util.zip.*

class InspectorTest {
    @Test fun memoryBudgetAccountsForDeviceAndCachedWeights() {
        val normal=MemoryBudget(15360*MIB,315*MIB)
        check(normal.reserve==960*MIB)
        val free = MemorySample(2600*MIB,false,Compression.unknown,null)
        val limited = free.copy(available = 1300*MIB)
        check(normal.plan(free,true,false).accepts(free))
        check(normal.plan(limited,true,true).accepts(limited) && !normal.plan(limited,true,false).accepts(limited))
        check(!normal.mustStop(1600*MIB,1600*MIB))
        check(normal.mustStop(920*MIB,1600*MIB))
        check(normal.mustStop(2100*MIB,3700*MIB))
        val small=MemoryBudget(4096*MIB,650*MIB)
        check(small.reserve==778*MIB && small.mustStop(770*MIB,100*MIB))
    }
    private val prompt = """{"prompt":"mountains, very aesthetic, masterpiece, no text","uc":"blur","seed":4102890912,
        "steps":28,"width":832,"height":1216,"cfg_rescale":0.25,"scale":4.5,"sampler":"k_euler",
        "noise_schedule":"karras","skip_cfg_above_sigma":2,"v4_prompt":{"use_coords":true,
        "caption":{"char_captions":[{"char_caption":"pilot","centers":[{"x":0.25,"y":0.6}]}]}},
        "v4_negative_prompt":{"caption":{"char_captions":[{"char_caption":"hat"}]}},
        "actual_prompts":{"prompt":"fog","negative_prompt":{"base_caption":"clouds","char_captions":[{"char_caption":"cap"}]}}}"""
    private val fields = mapOf("Software" to "NovelAI","Source" to "NovelAI Diffusion V4.5 Full 1234abcd","Comment" to prompt)
    @Test fun selectiveImport() {
        val meta=checkNotNull(NaiData.read(fields))
        val draft=Options(positive="draft",roles=listOf(Role("cat")),refs=listOf(Reference("ref")))
        val loaded=meta.apply(draft,meta.parts,false,false)
        check(loaded.model==models[2] && loaded.width==832 && loaded.height==1216 && loaded.scale==45)
        check(loaded.seed=="4102890912" && loaded.quality && loaded.positive=="mountains" && loaded.uc==2)
        check(loaded.roles.single()==Role("pilot","hat",true,25,60) && loaded.refs==draft.refs)
        check(loaded.variety && loaded.sampler=="k_euler" && loaded.rescale==25)
        val actual=meta.apply(draft,meta.parts,true,true)
        check(actual.positive=="fog" && actual.negative=="clouds" && actual.roles.size==2 && actual.roles.last().negative=="cap")
        check(meta.apply(draft,setOf(Part.SEED),true,false)==draft.copy(seed="4102890912"))
        check(meta.apply(draft,emptySet(),true,true)==draft)
    }
    @Test fun unknownOrDamaged() {
        check(NaiData.read(emptyMap())==null)
        check(NaiData.read(mapOf("Comment" to """{"prompt":"not nai","seed":1}"""))==null)
        check(NaiData.read(mapOf("parameters" to "Steps: 20, Sampler: Euler"))==null)
        check(NaiData.read(fields + ("Comment" to "{"))==null)
        check(NaiData.read(fields + ("Source" to "NovelAI Diffusion Furry V3"))?.model==models[7])
        check(NaiData.read(fields + ("Source" to "NovelAI Diffusion V4 Curated Preview"))?.model==models[5])
    }
    @Test fun pngTextFormats() {
        for (type in listOf("tEXt","zTXt","iTXt","iTXtZ")) {
            val file=File.createTempFile("metadata-", ".png")
            try {
                val text=prompt.replace("mountains","雪山")
                val raw=ByteArrayOutputStream()
                raw.write("Comment".toByteArray())
                raw.write(0)
                if(type.startsWith("i")) raw.write(byteArrayOf(if(type.endsWith("Z")) 1 else 0,0,0,0))
                if (type=="zTXt") raw.write(0)
                if(type=="zTXt" || type.endsWith("Z")) DeflaterOutputStream(raw).use { it.write(text.toByteArray()) }
                else raw.write(text.toByteArray())
                DataOutputStream(file.outputStream()).use { out ->
                    out.writeLong(0x89504e470d0a1a0aUL.toLong())
                    fun chunk(key: String, data: ByteArray) {
                        out.writeInt(data.size)
                        val bytes=key.toByteArray()+data
                        out.write(bytes)
                        out.writeInt(CRC32().apply { update(bytes) }.value.toInt())
                    }
                    chunk("IDAT",ByteArray(10000))
                    chunk(type.take(4),raw.toByteArray())
                    chunk("IEND",byteArrayOf())
                }
                check(NaiData.read(pngFields(file))?.positive?.startsWith("雪山")==true)
            } finally { file.delete() }
        }
    }
    @Test fun stealthRoundTrip() {
        for (compressed in listOf(true,false)) {
            val content=json.toJson(fields).toByteArray()
            val bytes=if (compressed) ByteArrayOutputStream().also { GZIPOutputStream(it).use { s->s.write(content) } }.toByteArray() else content
            val data=ByteArrayOutputStream().also { b ->
                DataOutputStream(b).use {
                    it.writeBytes(if (compressed) "stealth_pngcomp" else "stealth_pnginfo")
                    it.writeInt(bytes.size*8)
                    it.write(bytes)
                }
            }.toByteArray()
            fun read(n: Int) = stealthFields(n) { data[it/8].toInt() ushr (7-it%8) }
            check(read(data.size*8)==fields && read(data.size*8-1).isEmpty())
        }
    }
    @Test fun filterAndDownload() {
        val scores=listOf(Prediction(PixaiTag("red_hair",false,emptyList()),.92f),
            Prediction(PixaiTag("hero",true,listOf("series_a")),.91f),
            Prediction(PixaiTag("forest",false,emptyList()),.49f))
        check(scores.tags(TagFilter(includeSeries=true))==listOf("hero","series a","red hair"))
        check(scores.tags(TagFilter(includeCharacters=false,spaces=false))==listOf("red_hair"))
        check(checkRange(206,"bytes 60-99/100",60,100)==60L)
        check(checkRange(200,null,60,100)==0L)
        check(runCatching { checkRange(206,"bytes 50-99/100",60,100) }.isFailure)
        val spec=AssetSpec("fixture",3,"ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
        checkDigest("abc".byteInputStream(),spec)
        check(runCatching { checkDigest("abd".byteInputStream(),spec) }.isFailure)
        check(runCatching { checkDigest("ab".byteInputStream(),spec) }.isFailure)
    }
}
