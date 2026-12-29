package com.sonneto.naitoolandroid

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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage

@Composable internal fun ImageStorageSettings(vm: Studio) {
    val prefs = vm.preferences
    var showBin by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var clear by remember { mutableStateOf(false) }
    Section {
        Heading(Icons.Rounded.Lock, localized("隐私与历史记录"))
        if (vm.working) Hint(localized("任务结束后可更改图片保存方式。"))
        else {
            Toggle(localized("隐私模式"), prefs.privateResults) { prefs.privateResults = it }
            Toggle(localized("新生成图片去除元数据"), prefs.cleanImages) { prefs.cleanImages = it }
        }
        Hint(localized("隐私模式只将图片临时放在应用缓存中，不写入历史或自定义目录。重启应用或系统清理缓存会丢失，请及时另存。"))
        Hint(localized("去除元数据会将新图重新编码为 PNG。非隐私模式下，图库仍单独保存可复用参数。"))
        if (vm.temporary.isNotEmpty()) TextButton({ clear = true }, enabled = !vm.working && !vm.deleting) {
            Text("清除 ${vm.temporary.size} 张临时预览")
        }
        Toggle(localized("记住提示词和生成参数"), prefs.rememberDraft, vm::rememberDraft)
        Hint(localized("关闭后移除已保存的草稿，本次编辑保留到退出应用。"))
        Toggle(localized("新图 1 秒内禁止删除"), prefs.protectNew) { prefs.protectNew = it }
        Toggle(localized("删除图片时移到回收站"), prefs.recycleImages) { prefs.recycleImages = it }
        Toggle(localized("刷新收藏筛选后再隐藏取消收藏的图片"), prefs.freezeFavorites) { prefs.freezeFavorites = it }
        OutlinedButton({ showBin = true }, Modifier.fillMaxWidth()) { Text("回收站 · ${vm.recycled.size} 张") }
        OutlinedButton({ importing = true }, Modifier.fillMaxWidth()) { Text(localized("扫描并导入外部历史")) }
    }
    if (importing) HistoryImportSheet(vm) { importing = false }
    if (clear) AlertDialog({ clear = false }, title = { Text(localized("清除本次所有临时图片？")) },
        text = { Text(localized("未另存的结果将无法恢复。")) },
        confirmButton = { TextButton({ vm.deleteImages(vm.temporary.map { it.image }.toSet()); clear = false }) { Text(localized("确认清除")) } },
        dismissButton = { TextButton({ clear = false }) { Text(localized("取消")) } })
    if (showBin) RecycleSheet(vm) { showBin = false }
}

@Composable private fun RecycleSheet(vm: Studio, close: () -> Unit) {
    var purge by remember { mutableStateOf<List<Record>?>(null) }
    Sheet(localized("回收站"), close) {
        if (vm.recycled.isEmpty()) Hint(localized("回收站是空的。"))
        else {
            Hint(localized("回收站中的图片仍占用存储空间，可恢复或手动永久删除。"))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton({ vm.recycleAction(vm.recycled, true) }, enabled = !vm.deleting) { Text(localized("全部恢复")) }
                TextButton({ purge = vm.recycled }, enabled = !vm.deleting) { Text(localized("清空回收站"), color = colors.error) }
            }
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(vm.recycled, key = { it.image }) { r ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        AsyncImage(vm.library.recycled(r), null, Modifier.size(62.dp).clip(fieldShape), contentScale = ContentScale.Crop)
                        Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                            Text(r.day().toString(), style = MaterialTheme.typography.labelLarge)
                            Hint("${r.width} × ${r.height}")
                        }
                        IconButton({ vm.recycleAction(listOf(r), true) }, enabled = !vm.deleting) { Icon(Icons.Rounded.Restore, localized("恢复图片")) }
                        IconButton({ purge = listOf(r) }, enabled = !vm.deleting) { Icon(Icons.Rounded.DeleteForever, localized("永久删除")) }
                    }
                }
            }
        }
    }
    purge?.let { targets ->
        AlertDialog({ purge = null }, title = { Text("永久删除 ${targets.size} 张图片？") },
            text = { Text(localized("此操作无法撤销，已导出的文件不受影响。")) },
            confirmButton = { TextButton({ vm.recycleAction(targets, false); purge = null }) { Text(localized("永久删除"), color = colors.error) } },
            dismissButton = { TextButton({ purge = null }) { Text(localized("取消")) } })
    }
}
