package com.sonneto.naitoolandroid

import org.junit.Test
import java.time.*

class AlbumTest {
    private val current = Options(positive="one",seed="3")
    private val saved = Options(positive="two",seed="7",variety=true)
    @Test fun reuseModes() {
        check(Reuse.ALL.apply(current,saved) == saved)
        check(Reuse.KEEP_SEED.apply(current,saved) == saved.copy(seed="3"))
        check(Reuse.SEED.apply(current,saved) == current.copy(seed="7"))
    }

    @Test fun groupingAndNamesAtMidnight() {
        val midnight = LocalDate.of(2026,12,25).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val early = Record("11111111-id.png",midnight-1,saved)
        val late = Record("22222222-id.png",midnight,saved,"local")
        val both = listOf(early,late)
        check(early.day().toString() == "2026-12-24" && late.day().toString() == "2026-12-25")
        check(early.outputName()=="NAI-20261224-235959-999-11111111.png")
        check(late.outputName()=="NAI-SR-20261225-000000-000-22222222.png")
        check(albumGroups(both,null,null).values.flatten() == both.reversed())
        check(albumGroups(both,"2026-12-24",null).values.flatten() == listOf(early))
        check(albumGroups(both,null,setOf(late.image)).values.flatten()==listOf(late))
        check(albumGroups(both,"2026-12-24",setOf(late.image)).isEmpty())
    }
    @Test fun themeOverride() {
        for (system in listOf(true,false)) {
            check(Appearance.SYSTEM.isDark(system)==system)
            check(Appearance.DARK.isDark(system))
            check(!Appearance.LIGHT.isDark(system))
        }
    }
}
