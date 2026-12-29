package com.sonneto.naitoolandroid

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import java.util.Locale
import kotlin.math.roundToInt

private fun Int.unitLabel() = String.format(Locale.US, "%.2f", this / 100.0)
private fun String.vibeLabel() = removePrefix("nai-diffusion-").replace("4-5", "4.5").let { "V$it" }
private fun VibeKey.label() = "${model.vibeLabel()} · 提取 ${extraction.unitLabel()}"

private fun VibeAsset.compatibility(o: Options, ie: Int = extraction): String? = when {
    o.v5 -> "V5 暂不支持氛围迁移"
    o.activeRefs.isNotEmpty() -> "请先停用精确参考"
    o.v3 -> if (image) null else "V3 需要原图"
    o.model !in vibeModels || VibeKey(o.model, ie) !in slots -> "缺少当前模型与提取量的编码"
    else -> null
}

@Composable private fun VibeThumbnail(library: VibeLibrary, item: VibeAsset) {
    val preview = library.thumbnail(item)
    Box(Modifier.size(64.dp).clip(fieldShape), contentAlignment = Alignment.Center) {
        if (preview != null) AsyncImage(preview, null, Modifier.fillMaxSize())
        else Icon(Icons.Rounded.Image, null, tint = colors.onSurfaceVariant)
    }
}

@Composable internal fun VibeSheet(vm: Studio, close: () -> Unit) {
    val library = vm.vibes
    var selected by remember { mutableStateOf<String?>(null) }
    val item = library.items.find { it.id == selected }
    val editable = !library.busy && !vm.working && library.ready
    val o = vm.options
    val protected = vm.protection.enabled && vm.protection.vibe
    val active = library.activeCount
    var onlyActive by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var fileMode by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) library.perform("正在导入…") {
            require(uris.size <= 16) { "每次最多可导入 16 个文件" }
            val isVibe = fileMode
            var count = 0
            var error = ""
            for (uri in uris) {
                try {
                    val entry = library.importFile(uri, isVibe, o.model)
                    if (uris.size == 1) selected = entry.id
                    count++
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) {
                    error = if (e is IllegalArgumentException) e.message.orEmpty().take(120) else "请检查文件格式或大小"
                }
            }
            "已导入 $count / ${uris.size} 份" + if (error.isNotBlank()) " · $error" else ""
        }
    }
    key(item?.id) {
        Sheet(if (item == null) localized("氛围迁移") else localized("氛围详情"), { if (item != null) selected = null else close() }) {
            if (library.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (library.status.isNotBlank()) Hint(library.status)
            if (item != null) {
                VibeDetail(vm, item, editable, protected) { selected = null }
                return@Sheet
            }
            Section {
                Heading(Icons.Rounded.Palette, "已启用 $active / 16") {
                    TextButton({ library.perform("正在停用") { library.disableAll(); "已停用全部氛围" } },
                        enabled = editable && active > 0) { Text(localized("全部停用")) }
                }
                val warning = when {
                    o.v5 -> "当前为 V5，生成时会跳过氛围迁移。可以先管理缓存或预编码。"
                    o.activeRefs.isNotEmpty() -> "请先停用精确参考，再启用氛围迁移。"
                    protected && active > 4 -> "额度保护最多允许启用 4 份。"
                    else -> library.items.firstOrNull { it.enabled && it.compatibility(o) != null }
                        ?.let { "${it.name} · ${it.compatibility(o)}" }
                }
                if (warning != null) Text(warning, color = colors.error)
                else Hint("${o.model.vibeLabel()} · 当前每张额外消耗 ${library.estimate(o)} Anlas")
                Hint(localized("V3 使用图片。V4 和 4.5 需匹配的预编码，每张从第 5 份起每份加 2 Anlas。退出应用后保留缓存，重新启动需再次启用。"))
                if (vm.network.custom) Hint(localized("当前生成使用自定义接口，已启用的参考数据会一起发送。付费预编码需要切换到官方接口。"))
                if (protected) Hint(localized("额度保护已开启，禁止付费预编码，最多 4 份。"))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ fileMode = false; picker.launch(arrayOf("image/*")) },
                        Modifier.weight(1f), enabled = editable) { Text(localized("导入图片")) }
                    Button({ fileMode = true; picker.launch(arrayOf("*/*")) },
                        Modifier.weight(1f), enabled = editable) { Text(localized("导入 Vibe")) }
                }
                Hint(localized("可多选图片或 .naiv4vibe，单文件上限 20 MB。图片最长边按需缩至 2048 像素。导入只存本机，开启后才参与生成。"))
            }
            Heading(Icons.Rounded.Folder, "预编码管理 · ${library.items.size} 组") {
                IconButton({ library.perform("正在重新扫描") { library.reload(); "已重新扫描" } },
                    enabled = !library.busy) { Icon(Icons.Rounded.Refresh, localized("重新扫描")) }
            }
            if (library.items.isEmpty()) Hint(localized("导入后，点开图片即可调整强度、启用迁移或预编码。"))
            else {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), shape = fieldShape,
                    singleLine = true, label = { Text(localized("搜索文件名或图片标识")) })
                PairControl(localized("全部"), localized("已启用"), onlyActive) { onlyActive = it }
                val shown = library.items.filter { (!onlyActive || it.enabled) &&
                    (it.name.contains(query.trim(), true) || it.id.contains(query.trim(), true)) }
                if (shown.isEmpty()) Hint(localized("没有符合条件的图片"))
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp)) {
                    items(shown, key = { it.id }) { group ->
                        Row(Modifier.fillMaxWidth().clickable { selected = group.id }.padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            VibeThumbnail(library, group)
                            Column(Modifier.weight(1f)) {
                                Text(group.name, maxLines = 2)
                                Hint("${group.slots.size} 份编码 · " + if (group.image) "有图片" else "仅编码")
                                if (group.enabled) Hint(group.compatibility(o) ?: "正在使用 · 强度 ${group.strength.unitLabel()}")
                            }
                            Icon(if (group.enabled) Icons.Rounded.CheckCircle else Icons.Rounded.ChevronRight,
                                if (group.enabled) localized("已启用") else localized("查看"), tint = colors.primary)
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun VibeSlider(label: String, value: Int, enabled: Boolean, change: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label)
        Text(value.unitLabel(), color = colors.primary)
    }
    Slider(value.toFloat(), { change(it.roundToInt()) }, valueRange = 0f..100f, enabled = enabled)
}

private class VibeConfirmation(val title: String, val message: String, val button: String, val action: () -> Unit)
private class VibeExport(val id: String, val key: VibeKey, val include: Boolean)

@Composable private fun VibeDetail(vm: Studio, item: VibeAsset, editable: Boolean, protected: Boolean, back: () -> Unit) {
    val library = vm.vibes
    val o = vm.options
    var model by remember { mutableStateOf(o.model.takeIf { it in vibeModels } ?: item.slots.keys.firstOrNull()?.model ?: vibeModels.keys.first()) }
    var extraction by remember(item.extraction) { mutableIntStateOf(item.extraction) }
    var strength by remember(item.strength) { mutableIntStateOf(item.strength) }
    var include by remember { mutableStateOf(false) }
    var export by remember { mutableStateOf<VibeExport?>(null) }
    var confirm by remember { mutableStateOf<VibeConfirmation?>(null) }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val selected = export
        if (uri != null && selected != null) library.perform("正在导出") {
            library.export(uri, selected.id, selected.key, selected.include)
            "已导出 .naiv4vibe"
        }
        export = null
    }
    confirm?.let { dialog ->
        AlertDialog({ confirm = null }, title = { Text(dialog.title) }, text = { Text(dialog.message) },
            confirmButton = { TextButton({ confirm = null; dialog.action() }, enabled = editable) { Text(dialog.button) } },
            dismissButton = { TextButton({ confirm = null }) { Text(localized("取消")) } })
    }
    fun configure(enabled: Boolean) {
        library.perform("正在保存") {
            library.configure(item.id, strength, extraction, enabled)
            if (enabled) "已启用氛围迁移" else "已保存，当前未启用"
        }
    }
    fun remove(key: VibeKey?) {
        val warning = if (key == null) "将删除 ${item.name} 的应用内图片和全部缓存编码。" else
            "将删除 ${key.label()} 的本机编码。再次提取可能收费。"
        confirm = VibeConfirmation(if (key == null) "删除整组？" else "删除编码？", warning, "删除") {
            library.perform("正在删除") { library.remove(item.id, key); "已删除" }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(back) { Text(localized("返回列表")) }
        TextButton({ remove(null) }, enabled = editable) { Text(localized("删除整组"), color = colors.error) }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        VibeThumbnail(library, item)
        Column(Modifier.weight(1f)) {
            Text(item.name)
            Hint("${item.id.take(12)} · " + if (item.image) "已保存图片" else "仅含编码")
        }
    }
    Section {
        Text("生成模型 · ${o.model.vibeLabel()}", style = MaterialTheme.typography.titleMedium)
        VibeSlider(localized("迁移强度"), strength, editable) { strength = it }
        VibeSlider(localized("信息提取量"), extraction, editable) { extraction = it }
        val warning = item.compatibility(o, extraction)
            ?: if (!item.enabled && protected && library.activeCount >= 4) "额度保护最多允许启用 4 份" else null
        if (warning != null) Text(warning, color = colors.error)
        else Hint(if (o.v3) localized("生成时会向当前生成接口发送图片。") else localized("已匹配缓存，生成时仅发送编码。"))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton({ configure(false) }, enabled = editable) { Text(if (item.enabled) localized("停用") else localized("仅保存")) }
            Button({
                if (!item.enabled && !o.v3 && library.activeCount >= 4) confirm = VibeConfirmation("启用额外氛围？",
                    "启用后每次生成将额外消耗 ${library.estimate(o) + 2} Anlas，含本次新增的 2 Anlas。", "启用") { configure(true) }
                else configure(true)
            }, enabled = editable && warning == null) { Text(if (item.enabled) localized("更新并启用") else localized("启用迁移")) }
        }
    }
    if (item.image) Section {
        Text(localized("预编码"), style = MaterialTheme.typography.titleMedium)
        Choice(localized("目标模型"), model, vibeModels.keys.toList()) { model = it }
        val key = VibeKey(model, extraction)
        val cached = key in item.slots
        Hint("${key.label()} · " + when {
            cached -> "已缓存，无需再次付费"
            vm.network.custom -> "请切换至官方接口后再预编码"
            protected -> "额度保护已拦截付费预编码"
            else -> "使用上方信息提取量。更改强度不需要重新编码。"
        })
        if (!cached) Button({
            confirm = VibeConfirmation("确认付费预编码？",
                "将向 NovelAI 上传 ${item.name}，使用 ${key.label()}。本次预编码预计消耗 $VIBE_ENCODE_COST Anlas，完成后保存到本机。",
                "确认并提取") {
                library.perform("正在向 NovelAI 请求编码，请勿重复操作…") { library.encode(vm, item.id, key) }
            }
        }, Modifier.fillMaxWidth(), enabled = editable && !protected && !vm.checking && !vm.network.custom) {
            Text("预编码 · $VIBE_ENCODE_COST Anlas")
        }
    }
    if (item.slots.isNotEmpty()) {
        Text("可用编码 · ${item.slots.size}", style = MaterialTheme.typography.titleMedium)
        if (item.image || item.preview) Toggle(localized("导出时附带图片与缩略图"), include) { include = it }
        Hint(localized("选择编码会填入提取量，点击启用后应用。导出使用已保存的强度。"))
        for (slot in item.slots.keys) Section {
            Text(slot.label(), color = if (slot.model == o.model && slot.extraction == extraction) colors.primary else colors.onSurface)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton({
                    val select = { model = slot.model; extraction = slot.extraction }
                    if (o.model == slot.model) select() else confirm = VibeConfirmation("切换生成模型？",
                        "将生成模型切换到 ${slot.model.vibeLabel()} 并填入对应提取量。", "切换") {
                        vm.update(vm.options.withModel(slot.model))
                        select()
                    }
                }, enabled = editable) { Text(localized("选择")) }
                TextButton({
                    export = VibeExport(item.id, slot, include)
                    create.launch("${item.id.take(10)}-${vibeModels[slot.model]}-${slot.extraction}.naiv4vibe")
                }, enabled = editable) { Text(localized("导出")) }
                TextButton({ remove(slot) }, enabled = editable) { Text(localized("删除"), color = colors.error) }
            }
        }
    }
}
