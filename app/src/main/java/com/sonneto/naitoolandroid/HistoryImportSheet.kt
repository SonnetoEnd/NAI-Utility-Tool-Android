@file:OptIn(ExperimentalMaterial3Api::class)

package com.sonneto.naitoolandroid

import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import java.time.LocalDate
import kotlinx.coroutines.*

@Composable internal fun HistoryImportSheet(vm: Studio, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tree by remember { mutableStateOf(vm.output.tree) }
    var catalog by remember { mutableStateOf<HistoryCatalog?>(null) }
    var chosen by remember { mutableStateOf(emptySet<String>()) }
    var done by remember { mutableStateOf(emptySet<String>()) }
    var search by remember { mutableStateOf("") }
    var day by remember { mutableStateOf<LocalDate?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var message by remember { mutableStateOf("") }
    val busy = job != null
    val canImport = !busy && vm.ready && !vm.working && !vm.deleting && !vm.preferences.privateResults
    val rows = catalog?.pictures.orEmpty()
    val dates = remember(rows) { rows.map { it.day }.distinct() }
    val filtered = remember(rows, day, search) { rows.filterHistory(day, search) }
    val listState = rememberLazyListState()
    LaunchedEffect(day, search, catalog) { listState.scrollToItem(0) }

    fun scan(uri: Uri) {
        if (busy) return
        tree = uri
        chosen = emptySet()
        search = ""
        day = null
        catalog = null
        done = emptySet()
        message = "正在读取文件夹…"
        val task = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = withContext(Dispatchers.IO) { context.contentResolver.scanHistoryFolder(uri) }
                catalog = result
                message = buildString {
                    if (result.pictures.isEmpty()) append("没有找到 PNG 图片。")
                    if (result.failed > 0) append("有 ${result.failed} 个日期目录无法读取。")
                    if (result.clipped) append("扫描达到上限，请直接选择较小的日期文件夹。")
                }
            } catch (e: CancellationException) {
                message = "已取消扫描"
                throw e
            } catch (_: Exception) {
                message = "无法读取目录，请重新选择并授予读取权限。"
            } finally { job = null }
        }
        job = task
        task.start()
    }

    fun startImport() {
        val uri = tree ?: return
        val batch = rows.filter { it.doc.id in chosen }
        if (batch.isEmpty() || !canImport) return
        val task = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = importHistory(context, vm, uri, batch) { i ->
                    message = "正在导入 $i / ${batch.size}"
                }
                message = result.summary()
                done = done + result.done
                chosen = chosen - result.done
            } catch (e: CancellationException) {
                message = "已停止，导入成功的图片已保留。"
                throw e
            } catch (_: Exception) {
                message = "导入中断，请检查文件权限和剩余空间。已完成的图片会保留。"
            } finally { job = null }
        }
        job = task
        task.start()
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scan(uri)
    }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.94f).imePadding().padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(localized("导入历史图片"), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                IconButton(close) { Icon(Icons.Rounded.Close, localized("关闭")) }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton({
                    runCatching { picker.launch(tree) }.onFailure { message = "无法打开文件管理器。" }
                }, enabled = !busy, contentPadding = PaddingValues(horizontal = 12.dp)) { Text(localized("选择目录")) }
                val destination = vm.output.tree
                if (destination != null && destination != tree) TextButton({ scan(destination) }, enabled = !busy) {
                    Text(localized("保存目录"))
                }
                Spacer(Modifier.weight(1f))
                FilledTonalButton({ tree?.let(::scan) }, enabled = !busy && tree != null,
                    contentPadding = PaddingValues(horizontal = 12.dp)) {
                    Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp))
                    Text(if (catalog == null) localized(" 扫描") else localized(" 刷新"))
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (message.isNotBlank()) Hint(message)
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState,
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    val root = tree
                    val label = if (root == null) "请选择图片目录" else if (root == vm.output.tree && vm.output.name.isNotBlank())
                        vm.output.name else runCatching { DocumentsContract.getTreeDocumentId(root) }.getOrDefault("已选目录")
                    Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                    Hint(localized("仅读取所选目录及下一级 yyyy-MM-dd 文件夹中的 PNG。导入会将副本保存到应用图库，原文件保持不变。"))
                }
                if (catalog == null || rows.isEmpty()) item {
                    Hint(localized("每次最多扫描 366 个日期目录、12,000 个条目和 3,000 张 PNG。可以直接选择单个日期目录。"))
                    Hint(localized("每批最多 200 张、512 MiB。单图上限为 32 MiB 和 2400 万像素。支持 NovelAI 与 SD WebUI 参数，缺少参数仍可导入。"))
                    Hint(localized("相同文件会自动跳过，包括已在回收站内的图片。"))
                }
                if (rows.isNotEmpty()) {
                    item {
                        OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(), shape = fieldShape,
                            singleLine = true, enabled = !busy, label = { Text(localized("按文件名或日期筛选")) },
                            leadingIcon = { Icon(Icons.Rounded.Search, null) })
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            item { FilterChip(day == null, { day = null }, { Text("全部 ${rows.size}") }, enabled = !busy) }
                            items(dates) { date ->
                                FilterChip(day == date, { day = date }, { Text(date.toString()) }, enabled = !busy)
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Hint("匹配 ${filtered.size} 张", Modifier.weight(1f))
                            TextButton({
                                val extra = filtered.asSequence().filter { it.allowed && it.doc.id !in done && it.doc.id !in chosen }
                                    .take(HISTORY_BATCH - chosen.size).map { it.doc.id }.toList()
                                chosen = chosen + extra
                            }, enabled = !busy && chosen.size < HISTORY_BATCH) { Text(localized("选中匹配项")) }
                            TextButton({ chosen = emptySet() }, enabled = !busy && chosen.isNotEmpty()) { Text(localized("清空选择")) }
                        }
                    }
                    items(filtered, key = { it.doc.id }) { item ->
                        val id = item.doc.id
                        val checked = id in chosen
                        val enabled = !busy && item.allowed && id !in done && (checked || chosen.size < HISTORY_BATCH)
                        Row(Modifier.fillMaxWidth().clip(fieldShape)
                            .clickable(enabled = enabled) { chosen = if (checked) chosen - id else chosen + id }
                            .padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (item.allowed && item.doc.size > 0) {
                                val request = remember(tree, id, item.doc.modified) {
                                    ImageRequest.Builder(context).data(historyUri(requireNotNull(tree), item)).size(160, 160)
                                        .diskCachePolicy(CachePolicy.DISABLED).memoryCachePolicy(CachePolicy.DISABLED).build()
                                }
                                AsyncImage(request, null, Modifier.size(58.dp).clip(fieldShape), contentScale = ContentScale.Crop)
                            } else Icon(Icons.Rounded.ImageNotSupported, null, Modifier.size(48.dp))
                            Column(Modifier.weight(1f)) {
                                Text(item.doc.name, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodyMedium)
                                val detail = when {
                                    id in done -> "已处理"
                                    item.doc.size == 0L -> "空文件"
                                    !item.allowed -> "超过 32 MiB"
                                    item.doc.size < 0 -> "大小未知"
                                    else -> "${(item.doc.size + 1023) / 1024} KiB"
                                }
                                Hint("${item.day} · $detail")
                            }
                            Checkbox(checked, null, enabled = enabled)
                        }
                    }
                }
            }
            if (busy) OutlinedButton({ job?.cancel() }, Modifier.fillMaxWidth()) { Text(localized("停止")) }
            else {
                when {
                    vm.preferences.privateResults -> Hint(localized("隐私模式下不写入历史。关闭隐私模式后可导入。"))
                    vm.working || vm.deleting -> Hint(localized("当前任务完成后可以导入。"))
                    rows.isNotEmpty() -> Hint(localized("每批最多 200 张、512 MiB。按内容跳过图库和回收站中的重复文件。"))
                }
                Button(::startImport, Modifier.fillMaxWidth(), enabled = canImport && chosen.isNotEmpty()) {
                    Text("导入所选图片（${chosen.size}）")
                }
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}
