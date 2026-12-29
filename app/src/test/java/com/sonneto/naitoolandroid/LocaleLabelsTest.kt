package com.sonneto.naitoolandroid

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocaleLabelsTest {
    @Test fun allPcLanguagesAvailableOffline() {
        val labels = LocaleLabels(RuntimeEnvironment.getApplication())
        assertEquals(10, localeNames.size)
        assertEquals("zh_cn", labels.choice)
        for (code in localeNames.keys) {
            labels.choose(code)
            val name = labels.text("语言", Locale.CHINA)
            assertTrue(name.isNotBlank())
            if (code != "zh_cn") assertNotEquals(code, "语言", name)
            assertEquals("my prompt, 工具, 設定", labels.text("my prompt, 工具, 設定", Locale.CHINA))
        }
        labels.choose("en_us")
        assertEquals("  Settings", labels.text("  设置", Locale.CHINA))
        assertEquals("Tools", labels.text("工具", Locale.CHINA))
        assertEquals("Redraw & enhance", labels.text("重绘与增强", Locale.CHINA))
        assertEquals("en_us", LocaleLabels(RuntimeEnvironment.getApplication()).choice)
        assertThrows(IllegalArgumentException::class.java) { labels.choose("not-a-locale") }
    }

    @Test fun followsSystemIncludingTraditionalChinese() {
        val labels = LocaleLabels(RuntimeEnvironment.getApplication())
        labels.choose("system")
        assertEquals("Settings", labels.text("设置", Locale.UK))
        assertEquals("zh_tw", systemLocaleCode(Locale.forLanguageTag("zh-Hant")))
        assertEquals("zh_tw", systemLocaleCode(Locale.forLanguageTag("zh-HK")))
        assertEquals("zh_cn", systemLocaleCode(Locale.forLanguageTag("zh-Hans-HK")))
        assertEquals("zh_cn", systemLocaleCode(Locale.forLanguageTag("it-IT")))
        assertEquals("設定", labels.text("设置", Locale.TAIWAN))
        assertEquals("设置", labels.text("设置", Locale.ITALY))
    }
}
