package com.sonneto.naitoolandroid

import org.junit.Test

class InferenceMemoryTest {
    private val release = "6.6.144-android15-8-4k-Haruhi-26w51f"
    private val mem = "SwapTotal: 0 kB\nZswap: 0 kB\nZswapped: 16240 kB"
    private val budget = MemoryBudget(15459432L*1024,315*MIB)
    private val sample = MemorySample(2100*MIB,false,Compression("MemComp",true,"sysfs"),MemoryPressure(0.1,0.1))

    @Test fun kernelInterfacesAndSandboxFallbacks() {
        fun probe(file: String, value: String) = InferenceMemory.detect(release,mem) { if (it==file) value else null }
        check(probe("/sys/kernel/mm/memcomp/stat","16629760 3472892 3633152") == sample.compression)
        check(probe("/sys/kernel/mm/memcompress/stat","11565899776 2137843158 2200788992").name=="MemCompress")
        check(!probe("/sys/kernel/mm/memcomp/stat","0 0 0").active)
        check(!probe("/sys/kernel/mm/memcomp/stat","invalid").active)
        check(InferenceMemory.detect(release,mem) { null }.source=="Zswapped")
        check(!InferenceMemory.detect("6.6.144-android15",mem) { null }.active)
        check(!InferenceMemory.detect(release,mem.replace("Total: 0","Total: 30000")) { null }.active)
        check(!InferenceMemory.detect(release,null) { null }.active)
        val old = InferenceMemory.detect("6.6.142-android15-8-4k-Haruhi-26w37f","SwapTotal: 0 kB") {
            if (it=="/proc/self/status") "VmSwap: 19996 kB" else null
        }
        check(old.active && old.name=="MemCompress")
    }

    @Test fun psiRequiresBothMeasurements() {
        val raw = "some avg10=0.10 avg60=0.01 total=30\nfull avg10=0.05 avg60=0.00 total=20"
        check(InferenceMemory.parsePressure(raw)?.quiet==true)
        check(InferenceMemory.parsePressure(raw.replace("0.05","3.51"))?.high==true)
        check(InferenceMemory.parsePressure(raw.replace("0.10","NaN"))==null)
        check(InferenceMemory.parsePressure("some avg10=0.1")==null)
    }

    @Test fun stableCompressedGpuAndCpuHaveDifferentColdStarts() {
        val gpu=budget.plan(sample,true,false,sample)
        val cpu=budget.plan(sample,false,false,sample)
        check(gpu.adaptive && gpu.accepts(sample) && !cpu.accepts(sample))
        check(cpu.required-gpu.required==256*MIB)
        check(!gpu.accepts(sample.copy(low=true)))
        check(!gpu.accepts(sample.copy(available=gpu.required-1)))
        check(!budget.mustStop(gpu.floor,1500*MIB,gpu.floor))
        check(budget.mustStop(gpu.floor-1,1500*MIB,gpu.floor))
        check(budget.mustStop(3800*MIB,3600*MIB,gpu.floor))
        check(budget.plan(sample,true,true,sample).required==budget.reserve+128*MIB)
    }

    @Test fun uncertainOrPressuredMemoryKeepsSafetyMargin() {
        val normal=budget.plan(sample,true,false)
        check(!normal.adaptive && normal.required==budget.reserve+1536*MIB)
        val generic=sample.copy(compression=Compression.unknown)
        check(budget.plan(generic,true,false,generic)==normal)
        check(budget.plan(sample,true,false,sample.copy(available=2600*MIB))==normal)
        check(!budget.plan(sample,true,false,sample.copy(low=true)).adaptive)
        val busy=sample.copy(pressure=MemoryPressure(14.0,4.5))
        val strict=budget.plan(busy,true,false,busy)
        check(!strict.adaptive && strict.required>normal.required)
        val hidden=sample.copy(pressure=null)
        check(budget.plan(hidden,true,false,hidden).required>budget.plan(sample,true,false,sample).required)
        check(!MemoryBudget(4096*MIB,512*MIB).plan(sample,true,false,sample).adaptive)
    }
}
