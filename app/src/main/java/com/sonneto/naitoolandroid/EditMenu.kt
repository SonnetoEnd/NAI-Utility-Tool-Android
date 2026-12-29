@file:OptIn(ExperimentalMaterial3Api::class)

package com.sonneto.naitoolandroid

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage

import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.material.icons.automirrored.rounded.ShortText
import androidx.compose.runtime.saveable.listSaver

private enum class Panel { MENU, SIZE, NORMALIZE, WEIGHT, STYLE, CUSTOM_STYLE, SHORTCUTS, CLEAR, RESET }

@Composable fun EditMenu(
    vm: Studio, negativeTab: Boolean, close: () -> Unit,
    receivers: Map<Destination, ImageReceiver> = emptyMap()
) {
    var panel by rememberSaveable { mutableStateOf(Panel.MENU) }
    val o = vm.options
    when (panel) {
        Panel.MENU -> Sheet(localized("编辑"), close) {
            MenuGroup {
                MenuItem(Icons.Rounded.AspectRatio, localized("使用预设分辨率"), detail = "${o.width} × ${o.height}") { panel = Panel.SIZE }
                HorizontalDivider(color = colors.outlineVariant)
                MenuItem(Icons.Rounded.TextFormat, localized("规范化提示词")) { panel = Panel.NORMALIZE }
                MenuItem(Icons.Rounded.SwapHoriz, localized("权重转换"), detail = "NAI / SD") { panel = Panel.WEIGHT }
                MenuItem(Icons.Rounded.Shuffle, StyleSource.BUILTIN.title,
                    detail = if (vm.activeStyle == StyleSource.BUILTIN) localized("已开启") else "") { panel = Panel.STYLE }
                MenuItem(Icons.Rounded.Style, StyleSource.CUSTOM.title,
                    detail = if (vm.activeStyle == StyleSource.CUSTOM) localized("已开启") else "") { panel = Panel.CUSTOM_STYLE }
                MenuItem(Icons.AutoMirrored.Rounded.ShortText, localized("快捷提示词"), detail = "${vm.shortcuts.size} 条") { panel = Panel.SHORTCUTS }
            }
            MenuGroup {
                val image = vm.selected
                for (target in Destination.entries) {
                    val receiver = receivers[target]
                    val icon = when (target) {
                        Destination.REDRAW -> Icons.Rounded.Brush
                        Destination.POST -> Icons.Rounded.AutoFixHigh
                        Destination.UPSCALE -> Icons.Rounded.ZoomOutMap
                    }
                    val blocked = target == Destination.UPSCALE && vm.upscale.busy
                    MenuItem(icon, target.label, receiver != null && image != null && !blocked, detail = when {
                        receiver == null -> localized("暂未开放")
                        blocked -> localized("正在处理")
                        image == null -> localized("请先选择图片")
                        else -> ""
                    }) {
                        if (image != null && receiver != null) { close(); receiver(image) }
                    }
                }
            }
            MenuGroup {
                MenuItem(Icons.Rounded.DeleteOutline, localized("清空全部提示词"), !vm.importing, danger = true) { panel = Panel.CLEAR }
                MenuItem(Icons.Rounded.RestartAlt, localized("重置生成参数")) { panel = Panel.RESET }
            }
        }
        Panel.SIZE -> SizePresets(o, vm::updateControls, close)
        Panel.NORMALIZE -> NormalizeSheet(vm, close)
        Panel.WEIGHT -> WeightConverterSheet(vm, close)
        Panel.STYLE -> RandomStyleSheet(vm, StyleSource.BUILTIN, negativeTab, close)
        Panel.CUSTOM_STYLE -> RandomStyleSheet(vm, StyleSource.CUSTOM, negativeTab, close)
        Panel.SHORTCUTS -> ShortcutsSheet(vm, close)
        Panel.CLEAR, Panel.RESET -> {
            val clear = panel == Panel.CLEAR
            AlertDialog(
                onDismissRequest = close,
                title = { Text(if (clear) localized("清空全部提示词？") else localized("重置生成参数？")) },
                text = { Text(if (clear) localized("将清空风格、正负提示词并移除本次的所有角色和参考图。快捷提示词和历史记录会保留。")
                    else localized("模型将切回 V5 Full，种子、步数、采样器等恢复默认值。当前尺寸、提示词、角色和参考图会保留。")) },
                confirmButton = { TextButton({
                    vm.update(if (clear) o.clearPrompts() else o.resetParameters())
                    vm.notices.trySend(if (clear) "已清空全部提示词" else "生成参数已重置")
                    close()
                }) { Text(if (clear) localized("清空") else localized("重置"), color = if (clear) colors.error else colors.primary) } },
                dismissButton = { TextButton(close) { Text(localized("取消")) } }
            )
        }
    }
}

@Composable internal fun MenuGroup(content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = shape, color = colors.surfaceContainer) { Column(content = content) }
}

@Composable internal fun MenuItem(
    icon: ImageVector, label: String, enabled: Boolean = true,
    detail: String = "", danger: Boolean = false, click: () -> Unit
) {
    val tint = when {
        !enabled -> colors.onSurface.copy(alpha = .45f)
        danger -> colors.error
        else -> colors.onSurface
    }
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = click)
        .heightIn(min = 54.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, Modifier.size(22.dp), tint = if (enabled && !danger) colors.primary else tint)
        Text(label, Modifier.weight(1f), color = tint, fontSize = 15.sp)
        if (detail.isNotEmpty()) Text(detail, color = if (enabled) colors.onSurfaceVariant else tint, fontSize = 12.sp)
        if (enabled) Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
    }
}

@Composable private fun NormalizeSheet(vm: Studio, close: () -> Unit) {
    var mask by rememberSaveable { mutableIntStateOf((1 shl CleanRule.entries.size) - 1) }
    val o = vm.options
    val preview = remember(mask, o) {
        val rules = CleanRule.entries.filter { mask and (1 shl it.ordinal) != 0 }.toSet()
        o.mapPrompts { normalizePrompt(it, rules) }
    }
    Sheet(localized("规范化提示词"), close) {
        Hint(localized("同时处理风格、正面、负面和角色提示词。自动去重、移除斜杠和空权重。"))
        MenuGroup {
            for (rule in CleanRule.entries) {
                val bit = 1 shl rule.ordinal
                Row(Modifier.fillMaxWidth().clickable { mask = mask xor bit }.heightIn(min = 46.dp)
                    .padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = mask and bit != 0, onCheckedChange = null)
                    Text(localized(rule.label), Modifier.padding(start = 12.dp), fontSize = 14.sp)
                }
            }
        }
        if (o.stylePrompt.isNotBlank() || o.positive.isNotBlank() || o.negative.isNotBlank() || o.roles.isNotEmpty()) {
            Section {
                Heading(Icons.Rounded.Visibility, localized("处理后预览"))
                @Composable fun RowPreview(label: String, before: String, after: String) {
                    if (before.isNotBlank()) {
                        Hint(label)
                        Text(after.ifEmpty { "（空）" }, style = MaterialTheme.typography.bodyMedium,
                            color = if (after.isEmpty()) colors.error else colors.onSurface)
                    }
                }
                RowPreview(localized("风格"), o.stylePrompt, preview.stylePrompt)
                RowPreview(localized("正面"), o.positive, preview.positive)
                RowPreview(localized("负面"), o.negative, preview.negative)
                o.roles.forEachIndexed { i, r ->
                    RowPreview("角色 ${i + 1} · 正面", r.positive, preview.roles[i].positive)
                    RowPreview("角色 ${i + 1} · 负面", r.negative, preview.roles[i].negative)
                }
            }
        }
        Button({
            vm.update(preview)
            vm.notices.trySend("提示词已规范化")
            close()
        }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(localized("应用")) }
    }
}

private data class WeightDraft(val low: String, val high: String) {
    constructor(range: ArtistWeight) : this(weightText(range.low), weightText(range.high))
    val error = weightError(parseWeight(low), parseWeight(high))
    fun range(): ArtistWeight? {
        val lower = parseWeight(low) ?: return null
        val upper = parseWeight(high) ?: return null
        return if (lower <= upper) ArtistWeight(lower, upper) else null
    }
}

private val artistWeightsSaver = listSaver<Map<String, WeightDraft>, String>(
    save = { ranges -> ranges.flatMap { (name, range) -> listOf(name, range.low, range.high) } },
    restore = { data -> data.chunked(3).associate { it[0] to WeightDraft(it[1], it[2]) } }
)

private fun weightError(lower: Int?, upper: Int?) = when {
    lower == null || upper == null -> "请输入有效权重，最多两位小数"
    lower > upper -> "权重下限不能高于上限"
    else -> null
}

@Composable private fun WeightFields(
    low: String, high: String, error: String?, changeLow: (String) -> Unit, changeHigh: (String) -> Unit,
    prefix: String = "权重"
) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        @Composable fun RowScope.Bound(label: String, value: String, edit: (String) -> Unit) {
            OutlinedTextField(value, edit, Modifier.weight(1f), singleLine = true, shape = fieldShape,
                label = { Text(prefix + label) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                isError = error != null)
        }
        Bound(localized("下限"), low, changeLow)
        Bound(localized("上限"), high, changeHigh)
    }
    if (error != null) Text(error, color = colors.error)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun ArtistWeights(
    tags: List<StyleTag>, settings: StyleSettings, drafts: Map<String, WeightDraft>,
    change: (String, WeightDraft?) -> Unit
) {
    val focus = LocalFocusManager.current
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    Column {
        Text(localized("单独设置画师权重"), style = MaterialTheme.typography.titleSmall)
        Hint(localized("点画师名修改范围，未设置的沿用上方权重。"))
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (tag in tags) {
                val name = tag.tag
                val draft = drafts[name.artistKey()]
                FilterChip(selected = draft != null || editing == name, onClick = {
                    focus.clearFocus()
                    editing = if (editing == name) null else name
                },
                    label = {
                        Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (draft != null) Text(draft.range()?.label ?: "检查范围",
                            Modifier.padding(start = 6.dp), fontWeight = FontWeight.Bold)
                    })
            }
        }
    }
    val name = tags.firstOrNull { it.tag == editing }?.tag ?: return
    val key = name.artistKey()
    val draft = drafts[key] ?: WeightDraft(ArtistWeight(settings.low, settings.high))
    Section {
        Text(name, fontWeight = FontWeight.Bold)
        Hint(localized("仅在抽到这位画师时生效。上下限相同可固定权重。"))
        WeightFields(draft.low, draft.high, draft.error,
            { change(key, draft.copy(low = it)) }, { change(key, draft.copy(high = it)) }, "单独")
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton({ focus.clearFocus(); change(key, null); editing = null }) {
                Icon(Icons.Rounded.RestartAlt, null, Modifier.size(18.dp))
                Text(localized("恢复全局范围"), Modifier.padding(start = 4.dp))
            }
            Spacer(Modifier.weight(1f))
            FilledTonalButton({
                focus.clearFocus()
                change(key, draft)
                editing = null
            }, enabled = draft.error == null) { Text(localized("确定")) }
        }
    }
}

@Composable internal fun RandomStyleSheet(vm: Studio, source: StyleSource, negativeTab: Boolean, close: () -> Unit) {
    val custom = source == StyleSource.CUSTOM
    val active = source == vm.activeStyle
    val initial = vm.settingsFor(source)
    var count by rememberSaveable { mutableIntStateOf(initial.count) }
    var minimum by rememberSaveable { mutableStateOf(initial.minimum.toString()) }
    var artists by rememberSaveable { mutableStateOf(initial.artists) }
    var ranges by rememberSaveable(stateSaver = artistWeightsSaver) {
        mutableStateOf(initial.artistWeights.mapValues { WeightDraft(it.value) })
    }
    var weighted by rememberSaveable { mutableStateOf(initial.weighted) }
    var low by rememberSaveable { mutableStateOf(weightText(initial.low)) }
    var high by rememberSaveable { mutableStateOf(weightText(initial.high)) }
    var negative by rememberSaveable { mutableStateOf(if (active) initial.negative else negativeTab) }
    var builtIn by remember { mutableStateOf<List<StyleTag>?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(source) {
        if (!custom) runCatching { vm.loadStyles() }.onSuccess { builtIn = it }.onFailure { failed = true }
    }
    val tags = if (custom) remember(artists) { artistDeck(artists) } else builtIn
    val threshold = if (custom) 0 else minimum.toIntOrNull() ?: 0
    val available = tags?.eligible(threshold) ?: 0
    val lower = remember(low) { parseWeight(low) }
    val upper = remember(high) { parseWeight(high) }
    val weightError = if (weighted) weightError(lower, upper) else null
    val deckError = when {
        custom && "::" in artists -> "请只填写画师名，权重在下方设置"
        custom && available !in 2..10 -> "已识别 $available 位，请填写 2–10 位不同的画师"
        failed -> "无法读取本地风格标签表"
        tags != null && available == 0 -> "没有符合条件的标签，请降低最低出现次数"
        else -> null
    }
    val amount = minOf(count, available.coerceAtLeast(1))
    val drafts = remember(tags, ranges) {
        if (custom) {
            val names = tags.orEmpty().map { it.tag.artistKey() }.toSet()
            ranges.filterKeys { it in names }
        } else emptyMap()
    }
    val currentWeights = drafts.mapNotNull { (name, draft) ->
        (draft.range() ?: initial.artistWeights[name])?.let { name to it }
    }.toMap()
    val settings = initial.copy(count = amount, minimum = threshold, weighted = weighted,
        artists = artists, negative = negative, artistWeights = currentWeights).let {
        if (lower != null && upper != null && lower <= upper) it.copy(low = lower, high = upper) else it
    }
    val valid = tags != null && weightError == null && deckError == null &&
        (!weighted || drafts.values.none { it.error != null })
    var preview by remember(tags, settings.copy(negative = false), valid) {
        mutableStateOf(if (valid) tags!!.drawStyle(settings) else "")
    }
    Sheet(source.title, close) {
        if (custom) {
            OutlinedTextField(artists, { artists = it }, Modifier.fillMaxWidth(), shape = fieldShape,
                minLines = 2, maxLines = 5, label = { Text(localized("画师牌库")) },
                placeholder = { Text(localized("输入 2–10 位画师，用逗号或换行分隔")) },
                isError = artists.isNotBlank() && deckError != null,
                supportingText = {
                    if (deckError != null) Text(if (artists.isBlank()) localized("用逗号或换行分隔，自动去重") else deckError)
                    else if (weighted) Text("已识别 $available 位 · ${currentWeights.size} 位单独设置权重")
                    else Text("已识别 $available 位 · " + tags.orEmpty().joinToString(" / ") { it.tag })
                })
        } else {
            OutlinedTextField(minimum, { s ->
                if (s.isEmpty() || (s.all(Char::isDigit) && s.toIntOrNull() != null)) minimum = s
            }, Modifier.fillMaxWidth(), singleLine = true, shape = fieldShape, label = { Text(localized("最低 Danbooru 出现次数")) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), placeholder = { Text("0") })
        }
        val max = if (available in 2..10) available else 10
        if (available == 1 && !custom) Hint(localized("符合条件的标签只有 1 个，每张抽 1 个"))
        else Slide(localized("每张抽取数量"), count.coerceAtMost(max), 1..max) { count = it }
        Toggle(localized("随机权重"), weighted) { weighted = it }
        if (weighted) {
            WeightFields(low, high, weightError, { low = it }, { high = it })
            if (custom && deckError == null) {
                ArtistWeights(tags.orEmpty(), settings, drafts) { key, value ->
                    ranges = if (value == null) ranges - key else ranges + (key to value)
                }
            }
        }
        val split by separateStyle(vm.options)
        PairControl(if (split) localized("风格开头") else localized("正面开头"), localized("负面开头"), negative) { negative = it }
        Section {
            Heading(Icons.Rounded.Palette, localized("风格预览")) {
                TextButton({ preview = tags!!.drawStyle(settings, previous = preview) }, enabled = valid) {
                    Icon(Icons.Rounded.Shuffle, null, Modifier.size(17.dp))
                    Text(localized("换一组"), Modifier.padding(start = 6.dp))
                }
            }
            when {
                !custom && deckError != null -> Text(deckError, color = colors.error)
                tags == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                !valid -> Hint(if (deckError != null) localized("填写画师牌库后即可预览") else localized("请检查权重范围"))
                else -> {
                    Text(preview, style = MaterialTheme.typography.bodyLarge)
                    Hint("从 ${available.pretty()} 个标签中抽取 $amount 个，组内不重复。")
                }
            }
        }
        OutlinedButton({
            vm.update(vm.options.insertSingleStyle(preview, negative, split))
            if (vm.activeStyle != null) vm.disableStyle()
            close()
        }, Modifier.fillMaxWidth(), enabled = valid && preview.isNotBlank()) {
            Text(if (vm.activeStyle == null) localized("仅写入本组") else localized("写入本组并关闭持续抽卡"))
        }
        Hint(localized("开启持续抽卡后，单次和自动化生成均逐张重抽，保留原提示词。"))
        val action = when {
            active -> "保存抽卡设置"
            vm.activeStyle != null -> "切换到${source.label}"
            else -> "开启持续抽卡"
        }
        Button({ vm.enableStyle(source, settings); close() },
            Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = valid) { Text(action) }
        if (active) TextButton({ vm.disableStyle(); close() }, Modifier.fillMaxWidth()) { Text(localized("关闭持续抽卡")) }
    }
}

@Composable private fun ShortcutsSheet(vm: Studio, close: () -> Unit) {
    val focus = LocalFocusManager.current
    val saver = listSaver<List<Shortcut>, String>(
        save = { rows -> rows.flatMap { listOf(it.key, it.text) } },
        restore = { values -> values.chunked(2).map { Shortcut(it[0], it[1]) } }
    )
    var rows by rememberSaveable(stateSaver = saver) { mutableStateOf(vm.shortcuts.ifEmpty { listOf(Shortcut()) }) }
    val normalized = canonicalShortcuts(rows)
    val incomplete = rows.any { it.key.isBlank() != it.text.isBlank() }
    val duplicate = normalized.size < rows.count { it.key.isNotBlank() && it.text.isNotBlank() }
    val invalid = rows.any { it.key.contains(',') }
    Sheet(localized("快捷提示词"), close) {
        Hint(localized("发送时按英文逗号或换行匹配完整简写，忽略大小写。风格、主提示词和角色的正负提示词都生效。"))
        Hint(localized("例如将 sky 设为 blue sky, clouds，输入 sky, lake 即可展开。"))
        rows.forEachIndexed { i, item ->
            fun change(value: Shortcut) { rows = rows.toMutableList().apply { set(i, value) } }
            Section {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(item.key, { change(item.copy(key = it)) }, Modifier.weight(1f),
                        singleLine = true, label = { Text(localized("简写")) }, shape = fieldShape)
                    IconButton({
                        focus.clearFocus()
                        rows = rows.filterIndexed { j, _ -> j != i }
                    }) { Icon(Icons.Rounded.DeleteOutline, "删除第 ${i+1} 条") }
                }
                OutlinedTextField(item.text, { change(item.copy(text = it)) }, Modifier.fillMaxWidth(),
                    label = { Text(localized("展开后的提示词")) }, minLines = 2, maxLines = 6, shape = fieldShape)
            }
        }
        if (invalid || incomplete) Text(if (invalid) localized("简写不能包含英文逗号。") else localized("请补全或删除未填完整的条目。"), color = colors.error)
        if (duplicate) Hint(localized("简写重复时只保存第一条。"))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton({ rows = rows + Shortcut() }, Modifier.weight(1f)) { Text(localized("添加一条")) }
            Button({ vm.saveShortcuts(rows); close() }, Modifier.weight(1f), enabled = !invalid && !incomplete) {
                Text(localized("保存"))
            }
        }
    }
}
