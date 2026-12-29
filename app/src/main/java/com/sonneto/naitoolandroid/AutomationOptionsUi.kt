package com.sonneto.naitoolandroid

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun AutomationPresetSheet(
    settings: AutomationSettings, canSave: Boolean, apply: (AutomationSettings) -> Unit,
    onDeleted: (String) -> Unit, close: () -> Unit
) {
    val context = LocalContext.current
    val store = remember(context) { AutomationPresets(context) }
    var names by remember { mutableStateOf(store.names) }
    var selected by rememberSaveable {
        mutableStateOf(settings.presetName.takeIf { it in names } ?: names.firstOrNull().orEmpty())
    }
    var name by rememberSaveable { mutableStateOf("") }
    var action by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    fun save(overwrite: Boolean) {
        runCatching { store.save(if (overwrite) selected else name, settings, overwrite) }
            .onSuccess { apply(settings.copy(presetName = it)) }
            .onFailure { error = it.message }
    }
    Sheet(localized("自动化预设"), close) {
        Hint(localized("预设保存间隔、次数、重试、随机化和超分配置。运行时使用生成页的模型、提示词和参考图。"))
        if (names.isNotEmpty()) {
            Section {
                Choice(localized("已保存预设"), selected, names) { selected = it; error = null }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton({
                        runCatching { store.load(selected) }.onSuccess(apply).onFailure { error = it.message }
                    }, Modifier.weight(1f)) { Text(localized("载入")) }
                    OutlinedButton({ action = "覆盖" }, Modifier.weight(1f), enabled = canSave) { Text(localized("覆盖")) }
                    TextButton({ action = "删除" }) { Text(localized("删除"), color = colors.error) }
                }
            }
        }
        OutlinedTextField(name, { name = it; error = null }, Modifier.fillMaxWidth(), shape = fieldShape,
            singleLine = true, label = { Text(localized("新预设名称")) })
        if (!canSave) Hint(localized("当前配置有误。请先修正自动化参数，或载入已有预设。"))
        error?.let { Text(it, color = colors.error) }
        Button({ save(false) }, Modifier.fillMaxWidth(), enabled = canSave && name.isNotBlank()) {
            Text(localized("另存为预设"))
        }
    }
    if (action.isNotEmpty()) {
        val deleting = action == "删除"
        AlertDialog(onDismissRequest = { action = "" }, title = { Text("$action「$selected」？") },
            text = { Text(if (deleting) localized("删除后无法恢复。当前编辑的参数会保留。") else localized("将用当前自动化参数替换已有预设。")) },
            dismissButton = { TextButton({ action = "" }) { Text(localized("取消")) } },
            confirmButton = {
                TextButton({
                    action = ""
                    if (deleting) {
                        store.delete(selected)
                        onDeleted(selected)
                        names = store.names
                        selected = names.firstOrNull().orEmpty()
                        error = null
                    } else save(true)
                }) { Text("确认$action", color = if (deleting) colors.error else colors.primary) }
            })
    }
}

internal fun AutomationSettings.randomSummary(choices: Int): String = buildList {
    if (randomSize) add(if (sizePresets.isEmpty()) "当前尺寸" else "${sizePresets.size} 种尺寸")
    if (randomPrompt) add(if (choices == 0) "无快捷词，沿用正面" else "$choices 条快捷词")
    if (randomVibe) add("随机氛围")
    styleOverride?.let { add("抽 ${it.count} 个风格词") }
}.joinToString(" · ").ifEmpty { "沿用生成页" }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SizePool(options: Options, keys: List<String>, update: (List<String>) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val current = "${options.width}x${options.height}"
    val pool = (automationSizes + current + keys).distinct()
    TextButton({ expanded = !expanded }, Modifier.fillMaxWidth()) {
        Text("候选尺寸 · 已选 ${keys.size}/${pool.size}", Modifier.weight(1f))
        Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
    }
    if (expanded) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton({ update(AutomationSettings().sizePresets) }) { Text(localized("标准三种")) }
            TextButton({ update(pool) }) { Text(localized("全选")) }
            TextButton({ update(emptyList()) }) { Text(localized("清空")) }
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            pool.forEach { key ->
                val checked = key in keys
                FilterChip(selected = checked, onClick = { update(if (checked) keys - key else keys + key) },
                    label = { Text(automationSize(key).toString()) },
                    leadingIcon = if (checked) {
                        { Icon(Icons.Rounded.Check, null, Modifier.size(16.dp)) }
                    } else null)
            }
        }
    }
    if (keys.isEmpty()) Hint(localized("未选择候选尺寸，将沿用生成页尺寸。"))
    else if (keys.any { automationSize(it).pixels > 1048576 }) Hint(localized("含超过 1,048,576 像素的尺寸，可能额外消耗 Anlas。"))
}

@Composable
internal fun AutomationRandomSheet(
    vm: Studio, settings: AutomationSettings, tags: List<StyleTag>?, problem: String?,
    update: (AutomationSettings) -> Unit, close: () -> Unit
) {
    val style = settings.styleOverride
    val shortcuts = vm.shortcuts
    val options = vm.options
    var sample by rememberSaveable { mutableIntStateOf(0) }
    Sheet(localized("随机化"), close) {
        Section {
            Toggle(localized("随机尺寸"), settings.randomSize) { update(settings.copy(randomSize = it)) }
            if (settings.randomSize) SizePool(options, settings.sizePresets) {
                update(settings.copy(sizePresets = it))
            }
            HorizontalDivider()
            Toggle(localized("随机氛围迁移"), settings.randomVibe) { update(settings.copy(randomVibe = it)) }
            if (settings.randomVibe) Hint("支持氛围迁移的模型每轮从已启用的 ${vm.vibes.activeCount} 份参考中抽取 1 份。")
            Toggle(localized("随机快捷提示词"), settings.randomPrompt) { update(settings.copy(randomPrompt = it)) }
            if (settings.randomPrompt) {
                Hint(if (shortcuts.isEmpty()) localized("没有可用快捷提示词，本次沿用生成页正面提示词。")
                    else "每次从启动时的 ${shortcuts.size} 条快捷提示词中抽一整条，替换本次正面提示词。负面和角色保持不变。")
            }
        }
        Section {
            Toggle(localized("独立随机风格词"), style != null) {
                update(settings.copy(styleOverride = if (it) StyleSettings() else null))
            }
            if (style == null) {
                Hint(vm.styleSummary?.let { "沿用持续抽卡 · $it" } ?: "沿用生成页的抽卡设置。")
            } else {
                Hint(localized("本次自动化改用内置牌库，逐张抽取并放在正面开头。保留生成页的指定画师和权重设置。"))
                Slide(localized("每次抽取数量"), style.count, 1..10) {
                    update(settings.copy(styleOverride = style.copy(count = it)))
                }
                var minimum by rememberSaveable { mutableStateOf(style.minimum.toString()) }
                OutlinedTextField(minimum, { raw ->
                    if (raw.isEmpty() || raw.all(Char::isDigit) && raw.toIntOrNull() != null) {
                        minimum = raw
                        update(settings.copy(styleOverride = style.copy(minimum = raw.toIntOrNull() ?: 0)))
                    }
                }, Modifier.fillMaxWidth(), label = { Text(localized("最低 Danbooru 出现次数")) }, singleLine = true,
                    placeholder = { Text("0") }, shape = fieldShape, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                Toggle(localized("随机权重 · 0.5–2.0"), style.weighted) {
                    update(settings.copy(styleOverride = style.copy(weighted = it)))
                }
                if (tags == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else {
                    val available = tags.eligible(style.minimum)
                    if (available > 0) Hint("可用 ${available.pretty()} 个标签，每次抽取 ${minOf(style.count, available)} 个。")
                }
            }
        }
        if (settings.randomPrompt || settings.randomSize || style != null) {
            Section {
                Heading(Icons.Rounded.Shuffle, localized("试抽预览")) {
                    TextButton({ sample++ }) { Text(localized("再抽一次")) }
                }
                val pick = remember(settings, options, shortcuts, sample) { settings.randomize(options, shortcuts) }
                val prefix = remember(style, tags, sample) {
                    if (style != null) tags?.drawStyle(style).orEmpty() else ""
                }
                val prompt = pick.prependStyle(prefix, false).positive
                Text("${pick.width} × ${pick.height}  ·  ${pick.steps} 步")
                if (prompt.isNotBlank()) Text(prompt, maxLines = 4, overflow = TextOverflow.Ellipsis)
                Hint(localized("仅预览本页的随机项，不发起请求，也不会改写草稿。"))
            }
        }
        problem?.let { Text(it, color = colors.error) }
        Button(close, Modifier.fillMaxWidth()) { Text(localized("完成")) }
    }
}
