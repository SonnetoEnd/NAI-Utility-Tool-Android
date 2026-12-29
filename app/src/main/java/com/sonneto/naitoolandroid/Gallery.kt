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

import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.lazy.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.time.*
import java.time.format.DateTimeFormatter
import kotlin.random.Random

internal fun Record.day() = Instant.ofEpochMilli(date).atZone(ZoneId.systemDefault()).toLocalDate()

@OptIn(ExperimentalFoundationApi::class)
@Composable fun Gallery(vm: Studio, openAlbum: () -> Unit) {
    var actions by remember { mutableStateOf<Record?>(null) }
    ImageActions(vm, actions, { actions = null }, {})
    val selected = vm.selected
    var full by rememberSaveable { mutableStateOf(false) }
    var delete by remember { mutableStateOf<Record?>(null) }
    var exporting by rememberSaveable { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        val record = vm.viewable.find { it.image == exporting }
        exporting = null
        if (uri != null && record != null) vm.export(record, uri)
    }
    var day by rememberSaveable { mutableStateOf<String?>(null) }
    var dates by remember { mutableStateOf(false) }
    val history = remember(vm.history, day) { vm.history.filter { day == null || it.day().toString() == day } }
    val row = rememberLazyListState()
    var shown by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(vm.lastGenerated) {
        if (vm.preferences.autoScroll && vm.lastGenerated != null && shown != vm.lastGenerated) {
            shown = vm.lastGenerated
            day = null
            row.scrollToItem(0)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (vm.temporary.isNotEmpty()) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Hint("隐私预览 · ${vm.temporary.size} 张未保存", Modifier.weight(1f))
            TextButton({ vm.selected = vm.temporary.first(); full = true }) { Text(localized("查看临时图片")) }
        }
        Box(Modifier.fillMaxWidth().clip(shape).background(colors.surfaceContainer), contentAlignment = Alignment.Center) {
            val frame = vm.previewBytes
            if (frame != null) {
                AsyncImage(frame, localized("实时生成预览"), Modifier.fillMaxWidth().heightIn(min = 190.dp, max = 460.dp)
                    .aspectRatio(vm.options.width.toFloat() / vm.options.height))
                Text(localized("中间预览"), Modifier.align(Alignment.TopStart).padding(8.dp)
                    .background(Color(0xB017162B), fieldShape).padding(8.dp), color = Color.White)
            } else if (selected == null) {
                Landscape()
            } else {
                AsyncImage(vm.library.image(selected), localized("生成预览"), Modifier.fillMaxWidth().heightIn(min = 190.dp, max = 460.dp)
                    .aspectRatio(selected.width.toFloat() / selected.height)
                    .combinedClickable(onClick = { full = true }, onLongClick = { actions = selected }))
                FilledTonalIconButton({ actions = selected }, Modifier.align(Alignment.TopStart).padding(8.dp)) {
                    Icon(Icons.Rounded.MoreHoriz, localized("图片操作"))
                }
                FavoriteButton(vm, selected, Modifier.align(Alignment.BottomEnd).padding(6.dp))
                FilledTonalIconButton({ full = true }, Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                    Icon(Icons.Rounded.Fullscreen, localized("放大"))
                }
            }
            if (frame == null && vm.preferences.showSpinner && vm.working && !vm.upscale.running && vm.autoProgress?.waitUntil == null) {
                Row(Modifier.background(Color(0xCC17162B), RoundedCornerShape(40.dp)).padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                    Text(if (vm.autoProgress?.upscaling != null) localized("   正在超分…") else localized("   正在生成图片…"), color = Color.White, fontSize = 14.sp)
                }
            }
        }
        if (selected != null && vm.previewBytes == null) {
            val o = selected.options
            Row(Modifier.fillMaxWidth().padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${selected.width} × ${selected.height}", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Hint(selected.enlargedBy ?: "种子 ${o.seed}")
                }
                TextButton({ vm.update(selected.forReuse(vm.activeStyle != null)); vm.notices.trySend("已载入提示词和生成参数") }) { Text(localized("复用参数")) }
                IconButton({
                    exporting = selected.image
                    runCatching {
                        save.launch(android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT).apply {
                            addCategory(android.content.Intent.CATEGORY_OPENABLE)
                            type = selected.mime
                            putExtra(android.content.Intent.EXTRA_TITLE, selected.outputName())
                        })
                    }.onFailure { vm.notices.trySend("无法打开系统文件选择器") }
                }) { Icon(Icons.Rounded.FileDownload, localized("导出图片")) }
                IconButton({ delete = selected }) { Icon(Icons.Rounded.DeleteOutline, localized("删除记录")) }
            }
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.History, null, Modifier.size(19.dp), tint = colors.onSurfaceVariant)
            Text(localized("  历史记录"), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            if (vm.history.isNotEmpty()) Box {
                TextButton({ dates = true }) {
                    Icon(Icons.Rounded.DateRange, null, Modifier.size(16.dp))
                    Text("  " + (day ?: "全部日期"))
                    Icon(Icons.Rounded.ExpandMore, null, Modifier.size(16.dp))
                }
                DropdownMenu(dates, { dates = false }) {
                    DropdownMenuItem(text = { Text(localized("全部日期")) }, onClick = { day = null; dates = false })
                    vm.history.map { it.day() }.distinct().forEach { date ->
                        DropdownMenuItem(text = { Text(date.toString()) }, onClick = {
                            day = date.toString()
                            vm.selected = vm.history.firstOrNull { it.day() == date }
                            dates = false
                        })
                    }
                }
            }
            TextButton(openAlbum, contentPadding = PaddingValues(horizontal = 8.dp)) {
                Icon(Icons.Rounded.PhotoLibrary, null, Modifier.size(18.dp))
                Spacer(Modifier.width(5.dp))
                Text(localized("图库"))
            }
        }
        if (vm.history.isEmpty()) Hint(localized("暂无历史记录"))
        if (history.isNotEmpty()) LazyRow(state = row, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(history, key = { it.image }) {
                val record = it
                Box {
                    AsyncImage(vm.library.image(record), "历史图片 " + record.date, Modifier.size(82.dp)
                        .then(if (record == selected) Modifier.border(2.dp, colors.primary, fieldShape) else Modifier)
                        .padding(4.dp).clip(RoundedCornerShape(11.dp))
                        .combinedClickable(onClick = { vm.selected = record }, onLongClick = { actions = record }),
                        contentScale = ContentScale.Crop)
                    if (record.image in vm.preferences.favorites) Icon(Icons.Rounded.Favorite, localized("已收藏"), Modifier
                        .align(Alignment.TopEnd).padding(7.dp).background(Color.Black.copy(.55f),fieldShape)
                        .padding(3.dp).size(15.dp), tint = Color.White)
                }
            }
        } else if (day != null) Hint(localized("这一天没有历史记录"))
    }
    delete?.let { record ->
        AlertDialog({ delete = null }, title = { Text(localized("删除这张图片？")) }, text = { Text(localized("将同时移除本机历史记录，已导出的文件会保留。")) },
            confirmButton = { TextButton({ vm.delete(record); delete = null; day = null }) { Text(localized("删除"), color = colors.error) } },
            dismissButton = { TextButton({ delete = null }) { Text(localized("取消")) } })
    }
    if (full && selected == null) LaunchedEffect(Unit) { full = false }
    if (full && selected != null) {
        val pages = remember { if (selected.temporary) vm.temporary else if (selected in history) history else vm.history }
        PhotoViewer(vm, pages, selected, { full = false }) { full = false; actions = it }
    }
}

@Composable private fun Landscape() {
    Box(Modifier.fillMaxWidth().heightIn(max = 260.dp).aspectRatio(2.05f)
        .background(Brush.verticalGradient(listOf(Color(0xFF232449), Color(0xFF585187), Color(0xFFFFB29B))))) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val rng = Random(625)
            repeat(58) {
                drawCircle(Color.White.copy(alpha = rng.nextFloat() * .65f + .2f), (.3f + rng.nextFloat() * .65f).dp.toPx(),
                    Offset(w * rng.nextFloat(), h * rng.nextFloat() * .7f))
            }
            val moon = Offset(w * .746f, h * .43f)
            drawCircle(Brush.radialGradient(listOf(Color(0x66FFC892), Color.Transparent), moon, h * .38f), h * .39f, moon)
            drawCircle(Color(0xFFFFDEB9), h * .132f, moon)
            fun ridge(color: Long, vararg pts: Double) {
                val path = Path().apply {
                    moveTo(0f, h)
                    for (i in pts.indices step 2) lineTo(w * pts[i].toFloat(), h * pts[i+1].toFloat())
                    lineTo(w,h); close()
                }
                drawPath(path, Color(color))
            }
            ridge(0xFF75669C, 0.0,.52,.13,.4,.28,.68,.5,.51,.59,.6,.69,.43,.76,.51,.79,.47,.9,.64,1.0,.4)
            ridge(0xFF50497C, 0.0,.46,.23,.63,.32,.61,.45,.73,.56,.64,.65,.69,.78,.53,.84,.59,1.0,.39)
            ridge(0xFF36365F, 0.0,.6,.14,.67,.32,.81,.45,.78,.55,.88,.64,.8,.72,.78,.91,.55,1.0,.61)
            ridge(0xFF222443, 0.0,.69,.19,.82,.34,.85,.53,.98,.71,.86,.85,.79,1.0,.62)
            val star = Offset(w*.508f,h*.21f)
            drawLine(Color.White,star-Offset(0f,6.dp.toPx()), star+Offset(0f,6.dp.toPx()),1.dp.toPx())
            drawLine(Color.White,star-Offset(4.dp.toPx(),0f), star+Offset(4.dp.toPx(),0f),1.dp.toPx())
        }
        Column(Modifier.align(Alignment.CenterStart).padding(start = 22.dp)) {
            Text(localized("图片预览"), fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Text(localized("生成后在这里查看"), color = Color(0xFFE6E2FF), fontSize = 13.sp)
        }
    }
}
