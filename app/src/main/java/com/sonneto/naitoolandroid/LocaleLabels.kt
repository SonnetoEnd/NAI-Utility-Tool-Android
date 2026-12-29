package com.sonneto.naitoolandroid

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Language
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import com.google.gson.JsonParser
import java.util.Locale

internal val localeNames = linkedMapOf(
    "zh_cn" to "简体中文", "zh_tw" to "繁體中文", "en_us" to "English",
    "ja_jp" to "日本語", "ko_kr" to "한국어", "ru_ru" to "Русский",
    "de_de" to "Deutsch", "fr_fr" to "Français", "es_es" to "Español", "la_001" to "Latina"
)

internal fun systemLocaleCode(locale: Locale): String = when (locale.language) {
    "zh" -> if (locale.script == "Hant" ||
        (locale.script != "Hans" && locale.country in listOf("TW", "HK", "MO"))) "zh_tw" else "zh_cn"
    else -> localeNames.keys.firstOrNull { it.startsWith(locale.language + "_") } ?: "zh_cn"
}

// Only UI labels are looked up. Do not translate a prompt, a user-entered
// preset name, a model ID, or a value stored in settings.
internal class LocaleLabels(private val app: Context) {
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    var choice by mutableStateOf(
        prefs.getString("uiLanguage", null)?.takeIf { it == "system" || it in localeNames } ?: "zh_cn"
    )
        private set
    private var loaded = ""
    private var labels: Map<String, String> = emptyMap()

    fun choose(code: String) {
        require(code == "system" || code in localeNames)
        choice = code
        prefs.edit().putString("uiLanguage", code).apply()
    }

    fun text(original: String, system: Locale): String {
        val code = if (choice == "system") systemLocaleCode(system) else choice
        if (code == "zh_cn" || original.isBlank()) return original
        if (loaded != code) {
            labels = runCatching {
                app.assets.open("i18n/$code.json").bufferedReader().use { input ->
                    JsonParser.parseReader(input).asJsonObject.entrySet().associate { it.key to it.value.asString }
                }
            }.getOrDefault(emptyMap())
            loaded = code
        }
        val key = original.trim()
        val label = labels[key]?.takeUnless { it.isBlank() } ?: return original
        return if (key.length == original.length) label else original.replaceFirst(key, label)
    }
}

@Composable private fun appLabels(): LocaleLabels {
    val app = LocalContext.current.applicationContext
    return remember(app) { (app as? NaiApp)?.labels ?: LocaleLabels(app) }
}

@Composable internal fun localized(text: String): String =
    appLabels().text(text, LocalConfiguration.current.locales[0] ?: Locale.getDefault())

@Suppress("UNUSED_PARAMETER")
@Composable internal fun LanguagePicker(vm: Studio) {
    val labels = appLabels()
    val system = localized("跟随系统")
    val names = listOf(system) + localeNames.values
    val selected = localeNames[labels.choice] ?: system
    Section {
        Heading(Icons.Rounded.Language, localized("语言"))
        Choice("Language", selected, names) { value ->
            labels.choose(localeNames.entries.firstOrNull { it.value == value }?.key ?: "system")
        }
    }
}
