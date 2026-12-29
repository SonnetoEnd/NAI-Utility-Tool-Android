package com.sonneto.naitoolandroid

import android.content.Context
import android.content.SharedPreferences
import android.view.KeyEvent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

private fun Context.heights() = getSharedPreferences("promptHeights", Context.MODE_PRIVATE)
internal fun resetPromptHeights(context: Context) {
    val prefs = context.heights()
    // Explicit removes also notify registered listeners on Android 10 and below.
    prefs.edit().apply { prefs.all.keys.forEach { remove(it) } }.apply()
}

@Composable internal fun separateStyle(options: Options): MutableState<Boolean> {
    val prefs = LocalContext.current.getSharedPreferences("promptView", Context.MODE_PRIVATE)
    val split = remember { mutableStateOf(prefs.getBoolean("split", false)) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "split") split.value = prefs.getBoolean("split", false)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    LaunchedEffect(options.stylePrompt.isNotEmpty()) {
        if (options.stylePrompt.isNotEmpty()) split.value = true
    }
    LaunchedEffect(split.value) { prefs.edit().putBoolean("split", split.value).apply() }
    return split
}

private val explicitWord = Regex("""__([^\r\n,]+?)__""")
private val looseWord = Regex("""[^,\r\n，、{}\[\]:]+""")

private class PromptColoring(
    val highlight: Boolean, val names: Set<String>, val explicit: Boolean, val dark: Boolean, val accent: Color
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        // Large imported metadata must remain editable even on low-memory devices.
        if (text.length > 32768) return TransformedText(text, OffsetMapping.Identity)
        val marked = buildAnnotatedString {
            append(text)
            if (highlight) for (r in weightRegions(text.text, highlightIncomplete = true)) {
                val color = when {
                    r.weight > 1 -> if (dark) Color(0xFF83DEA5) else Color(0xFF086638)
                    r.weight < 0 -> if (dark) Color(0xFFFFA5A0) else Color(0xFFAD2825)
                    r.weight < 1 -> if (dark) Color(0xFFFFCB86) else Color(0xFF975200)
                    else -> continue
                }
                addStyle(SpanStyle(color = color), r.start, r.end)
            }
            if (names.isNotEmpty()) {
                fun mark(match: MatchResult, value: String) {
                    val key = value.trim().substringBefore('@').replace('\\', '/').lowercase()
                    if (key in names || value.startsWith('@'))
                        addStyle(SpanStyle(background = accent.copy(alpha = .18f)), match.range.first, match.range.last + 1)
                }
                for (match in explicitWord.findAll(text.text)) mark(match, match.groupValues[1])
                if (!explicit) for (match in looseWord.findAll(text.text)) mark(match, match.value)
            }
        }
        return TransformedText(marked, OffsetMapping.Identity)
    }
}

@Composable internal fun PromptField(
    vm: Studio, text: String, editorKey: String, minLines: Int, label: String? = null,
    placeholder: String? = null, scope: TagScope = TagScope.ALL, change: (String) -> Unit
) {
    val context = LocalContext.current
    val prefs = remember(context) { context.heights() }
    var lines by remember(editorKey) { mutableIntStateOf(prefs.getInt(editorKey, 0)) }
    DisposableEffect(prefs, editorKey) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == editorKey) lines = prefs.getInt(editorKey, 0)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    var field by remember(editorKey) { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    val value = if (field.text == text) field else TextFieldValue(text, TextRange(text.length))
    SideEffect { if (field != value) field = value }
    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    val options = vm.preferences
    val names = if (options.wildcardsEnabled) vm.wildcards.names else emptyList()
    val dark = colors.surface.luminance() < .5f
    val accent = colors.primary
    val transform = remember(options.weightHighlight, names, options.explicitWildcards, dark, accent) {
        if (!options.weightHighlight && names.isEmpty()) VisualTransformation.None
        else PromptColoring(options.weightHighlight, names.map { it.lowercase() }.toSet(), options.explicitWildcards, dark, accent)
    }
    val token = if (focused && options.autoComplete) completionToken(value) else null
    val query = token?.query
    var choices by remember(query, scope, names) { mutableStateOf(emptyList<Completion>()) }
    LaunchedEffect(query, scope, names) {
        if (query != null) {
            delay(90)
            choices = TagCatalog.suggest(context.assets, query, scope, names)
        }
    }
    fun update(next: TextFieldValue) {
        field = next
        if (next.text != text) change(next.text)
    }
    fun adjust(increase: Boolean) = update(adjustPromptWeight(value, increase, vm.options.v3))
    var interaction by remember { mutableStateOf(false) }
    var resize by remember { mutableStateOf(false) }
    Column {
        OutlinedTextField(value, ::update,
            Modifier.fillMaxWidth().focusRequester(focus).onFocusChanged { focused = it.isFocused }
                .onPreviewKeyEvent {
                    val key = it.nativeKeyEvent
                    when {
                        key.action != KeyEvent.ACTION_DOWN -> false
                        key.isCtrlPressed && key.keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_DOWN -> {
                            adjust(key.keyCode == KeyEvent.KEYCODE_DPAD_UP)
                            true
                        }
                        key.keyCode == KeyEvent.KEYCODE_TAB && !key.isShiftPressed && token != null && choices.isNotEmpty() -> {
                            update(token.insert(value, choices.first().text))
                            true
                        }
                        else -> false
                    }
                },
            label = label?.let { { Text(it) } },
            placeholder = placeholder?.let { { Text(it, fontSize = 15.sp) } },
            minLines = lines.takeIf { it > 0 } ?: minLines, maxLines = lines.takeIf { it > 0 } ?: 10,
            shape = fieldShape, visualTransformation = transform,
            colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = colors.outlineVariant))
        if (token != null && choices.isNotEmpty()) key(query) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (item in choices) Surface(
                    onClick = { update(token.insert(value, item.text)) }, shape = fieldShape,
                    color = if (item.category == 1) colors.secondaryContainer else colors.surfaceContainerHigh
                ) {
                    Column(Modifier.padding(horizontal = 10.dp, vertical = 5.dp)) {
                        Text(item.text, style = MaterialTheme.typography.labelLarge)
                        val kind = when (item.category) {
                            -1 -> "通配符"
                            1 -> "画师"
                            3 -> "作品"
                            4 -> "角色"
                            5 -> "元标签"
                            else -> "标签"
                        }
                        Text(listOfNotNull(item.alias, kind, item.count.takeIf { it > 0 }?.pretty()).joinToString(" · "),
                            color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
        if (focused || interaction || resize) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ adjust(false) }) { Icon(Icons.Rounded.Remove, localized("降低权重")) }
                IconButton({ adjust(true) }) { Icon(Icons.Rounded.Add, localized("提高权重")) }
                Box {
                    TextButton({ interaction = true }) { Text(localized("交互")) }
                    DropdownMenu(interaction, { interaction = false }) {
                        interactionPrefixes.forEachIndexed { i, prefix ->
                            DropdownMenuItem(text = { Text(listOf("发起方", "接收方", "双方")[i] + "  " + prefix) },
                                onClick = { interaction = false; focus.requestFocus(); update(insertInteraction(value, prefix)) })
                        }
                    }
                }
                if (options.wildcardsEnabled) TextButton({ update(wrapWildcard(value)) }) { Text(localized("通配符")) }
                Box {
                    TextButton({ resize = true }) { Text(if (lines > 0) "${lines} 行" else localized("高度")) }
                    DropdownMenu(resize, { resize = false }) {
                        for (count in listOf(0, 2, 3, 4, 6, 8, 10, 12, 16)) {
                            DropdownMenuItem(text = { Text(if (count > 0) "固定 $count 行" else localized("自动高度")) },
                                onClick = {
                                    resize = false
                                    lines = count
                                    prefs.edit().putInt(editorKey, count).apply()
                                    focus.requestFocus()
                                })
                        }
                    }
                }
            }
        }
    }
}

@Composable internal fun WeightConverterSheet(vm: Studio, close: () -> Unit) {
    var source by rememberSaveable { mutableStateOf(WeightSyntax.SD) }
    var target by rememberSaveable { mutableStateOf(WeightSyntax.NUMERIC) }
    var input by remember { mutableStateOf(vm.options.positive) }
    val formats = WeightSyntax.entries
    val output = remember(input, source, target) { convertPromptWeights(input, source, target) }
    val clipboard = LocalClipboardManager.current
    Sheet(localized("权重转换"), close) {
        Choice(localized("原格式"), source.label, formats.map { it.label }) { label ->
            val next = formats.first { it.label == label }
            if (next == target) target = source
            source = next
        }
        Choice(localized("转换为"), target.label, formats.filter { it != source }.map { it.label }) { label ->
            target = formats.first { it.label == label }
        }
        if (target == WeightSyntax.CLASSIC) Hint(localized("经典格式按 1.05 倍取最近层数，零和负权重保留数字写法。"))
        OutlinedTextField(input, { input = it }, Modifier.fillMaxWidth(), shape = fieldShape,
            minLines = 3, maxLines = 7, label = { Text(localized("原文")) })
        OutlinedTextField(output, {}, Modifier.fillMaxWidth(), shape = fieldShape,
            minLines = 3, maxLines = 7, label = { Text(localized("转换结果")) }, readOnly = true)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton({
                clipboard.setText(AnnotatedString(output))
                vm.notices.trySend("已复制转换结果")
            }, Modifier.weight(1f), enabled = output.isNotBlank()) { Text(localized("复制结果")) }
            Button({ vm.update(vm.options.copy(positive = output)); close() },
                Modifier.weight(1f), enabled = output.isNotBlank()) { Text(localized("写入正面")) }
        }
        HorizontalDivider()
        Hint(localized("批量转换直接处理工作区的风格、正负和所有角色提示词，忽略上面临时编辑的原文。"))
        OutlinedButton({
            vm.update(vm.options.mapPrompts { convertPromptWeights(it, source, target) })
            vm.notices.trySend("已转换工作区提示词")
            close()
        }, Modifier.fillMaxWidth()) { Text(localized("批量转换全部提示词")) }
    }
}
