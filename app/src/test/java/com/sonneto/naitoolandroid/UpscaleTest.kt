package com.sonneto.naitoolandroid

import org.junit.Assert.*
import org.junit.Test

class UpscaleTest {
    @Test fun roundAndLimit() {
        assertEquals(SrSize(95,98), SrSize(63,65).scaled(15))
        assertEquals(SrSize(1414,2067), SrSize(832,1216).scaled(17))
        assertEquals(SrSize(3328,4864), SrSize(832,1216).scaled(40))
        assertThrows(IllegalArgumentException::class.java) { SrSize(1,1).scaled(41) }
        assertThrows(IllegalArgumentException::class.java) { SrSize(1,1).scaled(9) }
    }
    @Test fun olderAutomationSettingsKeepDefaults() {
        val old = json.fromJson("""{"minMs":1000,"maxMs":2000,"limit":2}""",AutomationSettings::class.java)
        old.validate()
        assertFalse(old.upscale)
        assertEquals(20,old.upscaleTenths)
        assertThrows(IllegalArgumentException::class.java) { old.copy(upscaleTenths=50).validate() }
    }
    @Test fun anlasByInputPixels() {
        listOf(1048576,1747627,2446678,3145728).forEachIndexed { i, n ->
            assertEquals(i+1, SrSize(1,n).cost)
            assertEquals(i+1, SrSize(1,n-1).cost)
            assertEquals(if (i==3) null else i+2, SrSize(1,n+1).cost)
        }
        assertNull(SrSize(0,1).cost)
        assertTrue(json.fromJson("""{"enabled":true}""", Protection::class.java).paidUpscale)
    }
}
