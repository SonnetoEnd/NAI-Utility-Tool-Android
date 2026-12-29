package com.sonneto.naitoolandroid

import android.content.Context
import kotlin.random.Random

// The desktop automation dialog uses the canvas ratios, not just generation presets.
internal val canvasPresets = listOf(
    "1024x1024", "1088x960", "1152x896", "1216x832", "1344x768", "1472x704", "1600x640",
    "960x1088", "896x1152", "832x1216", "768x1344", "704x1472", "640x1600"
)
internal val automationSizes = (canvasPresets + sizes.values.flatten().map { (w, h) -> "${w}x$h" }).distinct()

internal fun automationSize(key: String): SrSize {
    val w = key.substringBefore('x').toIntOrNull()
    val h = key.substringAfter('x').toIntOrNull()
    require(w != null && h != null && key == "${w}x$h" && w == snap(w) && h == snap(h)) { "候选尺寸无效" }
    return SrSize(w, h)
}

private fun Options.withAutomationSize(key: String): Options {
    val size = automationSize(key)
    return copy(width = size.width, height = size.height)
}

// Apply temporary overrides before normal shortcut expansion. Never edit the generation draft.
internal fun AutomationSettings.randomize(
    options: Options, shortcuts: List<Shortcut>, random: Random = Random.Default
): Options {
    var result = options
    if (randomSize) sizePresets.randomOrNull(random)?.let { result = result.withAutomationSize(it) }
    if (randomPrompt) {
        shortcuts.filter { it.text.isNotBlank() }.randomOrNull(random)?.let { result = result.copy(positive = it.text) }
    }
    return result
}

// Check every possible size before issuing the first request, including the local upscale.
internal fun AutomationSettings.checkCandidates(options: Options, protection: Protection): List<Options> {
    validate()
    val candidates = if (randomSize && sizePresets.isNotEmpty()) sizePresets.map { options.withAutomationSize(it) }
        else listOf(options)
    for (candidate in candidates) {
        val size = SrSize(candidate.width, candidate.height)
        try {
            candidate.validate()
            protection.check(candidate)
            if (upscale) {
                val problem = sizeLimit(size, size.scaled(upscaleTenths), false)
                require(problem == null) { "自动超分$problem" }
            }
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("$size · ${e.message}", e)
        }
    }
    return candidates
}

internal fun List<Options>.automationCosts(accounts: List<Balance?>): IntRange? {
    val costs = map { Quota(accounts, it).cost ?: return null }
    return if (costs.isEmpty()) null else costs.min()..costs.max()
}

// Each entry is the same Gson type as the existing, R8-kept settings. No API keys or
// image/prompt contents are copied from the current draft into a named preset.
internal class AutomationPresets(context: Context) {
    private val store = context.getSharedPreferences("automation_presets", Context.MODE_PRIVATE)
    val names: List<String> get() = store.all.keys.sortedWith(String.CASE_INSENSITIVE_ORDER)

    fun save(name: String, settings: AutomationSettings, overwrite: Boolean = false): String {
        settings.validate()
        val key = name.trim()
        require(key.isNotEmpty() && key.none(Char::isISOControl)) { "请填写有效的预设名称" }
        val existing = names.firstOrNull { it.equals(key, ignoreCase = true) }
        if (overwrite) require(existing != null) { "找不到要覆盖的预设" }
        else require(existing == null) { "已有同名预设，请更名或选择覆盖" }
        val actual = existing ?: key
        store.edit().putString(actual, json.toJson(settings.copy(presetName = actual))).apply()
        return actual
    }

    fun load(name: String): AutomationSettings {
        val raw = requireNotNull(store.getString(name, null)) { "找不到预设" }
        return runCatching {
            json.fromJson(raw, AutomationSettings::class.java).copy(presetName = name).also { it.validate() }
        }.getOrElse { throw IllegalArgumentException("预设数据损坏，请覆盖或删除", it) }
    }

    fun delete(name: String) {
        store.edit().remove(name).apply()
    }
}
