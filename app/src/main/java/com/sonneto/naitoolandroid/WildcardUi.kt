package com.sonneto.naitoolandroid

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

// Keep even the largest bundled dictionaries editable without laying out thousands of lines.
// Page boundaries replace a single newline, so joining the pages is lossless.
internal fun wildcardPages(source: String): List<String> = buildList {
    var start = 0
    var lines = 0
    for (i in source.indices) {
        if (source[i] != '\n') continue
        if (++lines >= 80 || i - start >= 7000) {
            add(source.substring(start, i))
            lines = 0
            start = i + 1
        }
    }
    add(source.substring(start))
}

@Composable internal fun WildcardSheet(vm: Studio, close: () -> Unit) = WildcardSheet(vm, false, close)

@Composable internal fun WildcardSheet(vm: Studio, negativeTab: Boolean, close: () -> Unit) {
    val library = vm.wildcards
    val scope = rememberCoroutineScope()
    val prefs = vm.preferences
    var selected by remember { mutableStateOf<String?>(null) }
    var imported by remember { mutableStateOf<Pair<String, String>?>(null) }
    var query by remember { mutableStateOf("") }
    var folder by remember { mutableStateOf("全部") }
    var negative by remember { mutableStateOf(negativeTab) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var discard by remember { mutableStateOf<(() -> Unit)?>(null) }
    var dialogId by remember { mutableIntStateOf(0) }
    val entry = selected?.let(library::entry)
    val creating = selected == ""
    var name by remember(selected) { mutableStateOf(imported?.first ?: selected.orEmpty()) }
    val original = remember(entry) { wildcardPages(entry?.source.orEmpty()) }
    var pages by remember(selected, entry) { mutableStateOf(imported?.second?.let(::wildcardPages) ?: original) }
    val dirty = pages != original || creating && name.isNotBlank()
    fun leave(action: () -> Unit) {
        if (dirty) discard = action else action()
    }
    fun show(value: String?) {
        selected = value
        imported = null
        message = ""
    }
    fun perform(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = ""
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = e.message?.take(160) ?: "操作失败，请检查文件格式" }
            finally { busy = false }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) perform {
            val document = library.readDocument(uri)
            show("")
            imported = document
        }
    }
    fun cancelDiscard() { discard = null; dialogId++ }
    discard?.let { action ->
        AlertDialog(::cancelDiscard, title = { Text(localized("放弃未保存的修改？")) },
            confirmButton = { TextButton({ discard = null; action() }) { Text(localized("放弃")) } },
            dismissButton = { TextButton(::cancelDiscard) { Text(localized("继续编辑")) } })
    }
    key(dialogId, selected) {
        Sheet(if (selected == null) localized("通配符词库") else if (creating) localized("新建词库") else localized("编辑词库"),
            { leave(close) }) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (message.isNotEmpty()) Text(message, color = colors.error)
            if (selected == null) {
                Toggle(localized("展开通配符"), prefs.wildcardsEnabled) { prefs.wildcardsEnabled = it }
                Toggle(localized("仅展开双下划线语法"), prefs.explicitWildcards) { prefs.explicitWildcards = it }
                Hint(if (prefs.explicitWildcards) localized("例如 __colors__。同一种子和提示词会抽到相同结果。")
                     else localized("宽松模式还会识别用英文逗号或换行分隔的完整词库名，如 colors。"))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("${library.names.size} 份 · ${library.total} 项", Modifier.weight(1f))
                    TextButton({ show("") }, enabled = !busy) { Text(localized("新建")) }
                    TextButton({ picker.launch(arrayOf("text/plain", "text/*")) }, enabled = !busy) { Text(localized("导入 TXT")) }
                    IconButton({ perform { library.reload() } }, enabled = !busy) {
                        Icon(Icons.Rounded.Refresh, localized("重新扫描"))
                    }
                }
                if (library.error.isNotEmpty()) Text(library.error, color = colors.error)
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(localized("搜索词库名或目录")) }, shape = fieldShape)
                val folders = remember(library.names) {
                    listOf("全部", "我的", "根目录") + library.names.filter { '/' in it }
                        .map { it.substringBefore('/') }.distinct()
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (value in folders) FilterChip(folder == value, { folder = value }, label = { Text(value) })
                }
                val results = library.names.filter { item ->
                    item.contains(query.trim(), true) && when (folder) {
                        "全部" -> true
                        "我的" -> library.entry(item)?.edited == true
                        "根目录" -> '/' !in item
                        else -> item.startsWith("$folder/")
                    }
                }
                if (results.isEmpty()) Hint(if (library.names.isEmpty()) localized("暂无词库") else localized("未找到匹配的词库"))
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 330.dp)) {
                    items(results, key = { it }) { item ->
                        val info = library.entry(item) ?: return@items
                        Row(Modifier.fillMaxWidth().clickable(enabled = !busy) { show(item) }.padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(item, Modifier.weight(1f))
                            Hint(when { !info.builtIn -> "自建 · "; info.edited -> "已修改 · "; else -> "" } + "${info.count} 项")
                        }
                    }
                }
                return@Sheet
            }
            var confirmReset by remember { mutableStateOf(false) }
            var page by remember(entry) { mutableIntStateOf(0) }
            val reset = if (entry?.builtIn == true) "恢复默认" else "删除词库"
            if (confirmReset) AlertDialog({ confirmReset = false }, title = { Text("$reset？") },
                text = { Text(if (entry?.builtIn == true) "将撤销对 $name 的全部修改。" else "将永久删除自建词库 $name。") },
                confirmButton = { TextButton({
                    confirmReset = false
                    perform { library.reset(name); show(null) }
                }) { Text(localized("确认")) } },
                dismissButton = { TextButton({ confirmReset = false }) { Text(localized("取消")) } })

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton({ leave { show(null) } }, enabled = !busy) { Text(localized("返回列表")) }
                if (entry?.edited == true) TextButton({ confirmReset = true }, enabled = !busy) { Text(reset) }
                Button({ perform {
                    val label = wildcardName(name)
                    library.save(label, pages.joinToString("\n"), create = creating)
                    show(label)
                    vm.notices.trySend("已保存 $label")
                } }, enabled = dirty && !busy) { Text(localized("保存")) }
            }
            if (creating) OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), enabled = !busy,
                label = { Text(localized("词库名，如 服饰/配色")) }, singleLine = true, shape = fieldShape)
            else Text(name, style = MaterialTheme.typography.titleMedium)
            Hint(localized("每行一项，# 开头为注释。示例 blue|1.2 表示提示词权重 1.2，抽中概率不变。"))
            if (pages.size > 1) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                TextButton({ page-- }, enabled = page > 0) { Text(localized("上一页")) }
                Text("${page + 1} / ${pages.size}")
                TextButton({ page++ }, enabled = page < pages.lastIndex) { Text(localized("下一页")) }
            }
            key(page) {
                OutlinedTextField(pages[page], { value ->
                    if (value.length > 512 * 1024) message = "单个词库上限为 512 KB"
                    else {
                        val updated = if (value.length > 16384) wildcardPages(value) else listOf(value)
                        if (updated.any { it.length > 24576 }) message = "单行过长，请按行分隔"
                        else pages = pages.take(page) + updated + pages.drop(page + 1)
                    }
                }, Modifier.fillMaxWidth(), label = { Text(localized("候选词")) }, enabled = !busy,
                    minLines = 4, maxLines = 8, shape = fieldShape)
            }
            if (dirty || creating) {
                Hint(localized("保存后即可试抽和插入。"))
                return@Sheet
            }
            var suffix by remember { mutableStateOf("") }
            var preview by remember(entry) { mutableStateOf("") }
            val token = runCatching { wildcardToken(name, suffix) }
            val variable = suffix.trim().takeIf { it.isNotEmpty() && it.toIntOrNull() == null }
            OutlinedTextField(suffix, { suffix = it; preview = "" }, Modifier.fillMaxWidth(),
                singleLine = true, label = { Text(localized("多抽次数或变量名（选填）")) }, isError = token.isFailure, shape = fieldShape)
            val reuse = "__@$variable" + "__"
            if (token.isFailure) Text(token.exceptionOrNull()?.message.orEmpty(), color = colors.error)
            else Hint(token.getOrThrow() + if (variable != null) " · 后续可用 $reuse 复用" else " · 最多抽取 $WILDCARD_DRAW_LIMIT 项")
            PairControl(localized("正面提示词"), localized("负面提示词"), negative) { negative = it }
            if (!prefs.wildcardsEnabled) Toggle(localized("展开通配符"), false) { prefs.wildcardsEnabled = it }
            fun insert(text: String) {
                val current = vm.options
                val originalText = (if (negative) current.negative else current.positive).trimEnd()
                val value = when {
                    originalText.isBlank() -> text
                    originalText.endsWith(',') -> "$originalText $text"
                    else -> "$originalText, $text"
                }
                vm.update(if (negative) current.copy(negative = value) else current.copy(positive = value))
                close()
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton({ perform {
                    val options = vm.options.resolved().copy(positive = token.getOrThrow(), negative = "", roles = emptyList())
                    val sample = library.expand(options, true).positive
                    preview = "单独试抽 · 种子 ${options.seed}\n" + sample.take(1000) + if (sample.length > 1000) "…" else ""
                } }, enabled = token.isSuccess && !busy) { Text(localized("试抽")) }
                if (variable != null) TextButton({ insert(reuse) }, enabled = token.isSuccess && !busy && prefs.wildcardsEnabled) {
                    Text(localized("复用变量"))
                }
                Button({ insert(token.getOrThrow()) }, enabled = token.isSuccess && !busy && prefs.wildcardsEnabled) { Text(localized("插入")) }
            }
            if (preview.isNotEmpty()) Text(preview)
        }
    }
}
