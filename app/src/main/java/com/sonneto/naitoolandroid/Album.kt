@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.sonneto.naitoolandroid

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import java.time.LocalDate
import kotlin.math.roundToInt

internal fun albumGroups(records: List<Record>, through: String?, favorites: Set<String>?) =
    records.asSequence().filter { favorites == null || it.image in favorites }
        .groupBy { it.day() }.filterKeys { through == null || it.toString() <= through }
        .toSortedMap(reverseOrder())

@Composable internal fun FavoriteButton(vm: Studio, item: Record, modifier: Modifier = Modifier) {
    if (item.temporary) return
    val favorite = item.image in vm.preferences.favorites
    IconButton({ vm.preferences.favorite(item.image, !favorite) }, modifier) {
        Icon(if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            if (favorite) localized("取消收藏") else localized("收藏"), Modifier.background(Color.Black.copy(.5f), CircleShape)
                .padding(7.dp).size(19.dp), tint = if (favorite) Color(0xFFFFA4B5) else Color.White)
    }
}

@Composable internal fun AlbumScreen(vm: Studio, close: () -> Unit) {
    val prefs = vm.preferences
    var selection by remember { mutableStateOf<Set<String>?>(null) }
    var confirmRemoval by remember { mutableStateOf<Set<String>?>(null) }
    val choosing = selection != null
    BackHandler { if (choosing) selection = null else close() }
    var only by rememberSaveable { mutableStateOf(false) }
    var through by rememberSaveable { mutableStateOf<String?>(null) }
    var showDates by remember { mutableStateOf(false) }
    var resizing by rememberSaveable { mutableStateOf(false) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var actions by remember { mutableStateOf<Record?>(null) }
    var full by remember { mutableStateOf<Record?>(null) }
    val dates = remember(vm.history) { vm.history.map { it.day().toString() }.distinct().sortedDescending() }
    val start = remember(only, through, prefs.freezeFavorites) { prefs.favorites }
    val filter = if (prefs.freezeFavorites) start + prefs.favorites else prefs.favorites
    val groups = remember(vm.history, through, only, filter) {
        albumGroups(vm.history, through, if (only) filter else null)
    }
    val contents = remember(groups) { groups.values.flatten() }
    val visibleIds = remember(contents) { contents.mapTo(linkedSetOf()) { it.image } }
    val chosen = remember(selection, visibleIds) { selection.orEmpty().intersect(visibleIds) }
    fun toggle(image: String) {
        val old = selection.orEmpty()
        selection = if (image in old) old - image else old + image
    }
    val grid = rememberLazyGridState()
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(vm) { for (notice in vm.notices) snack.showSnackbar(notice) }
    LaunchedEffect(through, only) { grid.scrollToItem(0) }
    Scaffold(snackbarHost = { SnackbarHost(snack) }, bottomBar = {
        if (choosing) Surface(color = colors.surfaceContainer, tonalElevation = 3.dp) {
            Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly) {
                TextButton({
                    prefs.favorite(chosen, true)
                    selection = null
                }, enabled = chosen.any { it !in prefs.favorites }) {
                    Icon(Icons.Rounded.Favorite, null, Modifier.size(18.dp))
                    Text(localized("收藏"), Modifier.padding(start = 4.dp))
                }
                TextButton({
                    prefs.favorite(chosen, false)
                    selection = null
                }, enabled = chosen.any { it in prefs.favorites }) {
                    Icon(Icons.Rounded.HeartBroken, null, Modifier.size(18.dp))
                    Text(localized("取消收藏"), Modifier.padding(start = 4.dp))
                }
                TextButton({ confirmRemoval = chosen }, enabled = chosen.isNotEmpty() && !vm.deleting,
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.error)) {
                    Icon(Icons.Rounded.DeleteOutline, null, Modifier.size(18.dp))
                    Text(localized("删除"), Modifier.padding(start = 4.dp))
                }
            }
        }
    }, topBar = {
        Column(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp)) {
            if (choosing) {
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ selection = null }) { Icon(Icons.Rounded.Close, localized("退出多选")) }
                    Text("已选 ${chosen.size.pretty()} 张", Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    TextButton({ selection = visibleIds }) { Text(localized("全选")) }
                    TextButton({ selection = visibleIds - chosen }) { Text(localized("反选")) }
                }
                Hint(listOfNotNull(through?.let { "$it 及以前" }, if (only) "仅收藏" else null,
                    "共 ${contents.size.pretty()} 张").joinToString(" · "), Modifier.padding(start = 12.dp, bottom = 10.dp))
                return@Column
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(close) { Icon(Icons.AutoMirrored.Rounded.ArrowBack,localized("返回生成")) }
                Text(localized("图库"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Hint("   ${contents.size.pretty()} 张", Modifier.weight(1f))
                if (contents.isNotEmpty()) IconButton({ selection = emptySet() }) {
                    Icon(Icons.Rounded.Checklist, localized("多选"))
                }
                if (contents.isNotEmpty()) IconButton({ full = vm.selected?.takeIf { it in contents } ?: contents.first() }) {
                    Icon(Icons.Rounded.Fullscreen, localized("全屏浏览"))
                }
                IconToggleButton(resizing, { resizing = it }) {
                    Icon(Icons.Rounded.GridView, localized("缩略图大小"))
                }
                IconButton({ settings = true }) { Icon(Icons.Rounded.Settings,localized("设置")) }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box {
                    FilterChip(through != null, { showDates = true }, label = { Text(through ?: "全部日期") },
                        leadingIcon = { Icon(Icons.Rounded.CalendarMonth, null, Modifier.size(18.dp)) },
                        trailingIcon = { Icon(Icons.Rounded.ExpandMore, null, Modifier.size(17.dp)) })
                    DropdownMenu(showDates, { showDates = false }) {
                        DropdownMenuItem(text = { Text(localized("全部日期")) }, onClick = { through = null; showDates = false })
                        dates.forEach { date ->
                            DropdownMenuItem(text = { Text("$date 及以前") },
                                onClick = { through = date; showDates = false })
                        }
                    }
                }
                FilterChip(only, { only = !only }, label = { Text(localized("仅收藏")) },
                    leadingIcon = { Icon(if (only) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        null, Modifier.size(18.dp)) })
            }
            if (resizing) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.GridOn, null, tint = colors.onSurfaceVariant)
                    Slider(prefs.thumbnail.toFloat(), { prefs.resize(it.roundToInt()) },
                        Modifier.padding(horizontal = 10.dp).weight(1f), valueRange = 80f..320f)
                    TextButton({ prefs.resize(120) }) { Text(localized("默认")) }
                }
            }
        }
    }) { padding ->
        if (contents.isEmpty()) {
            Column(Modifier.padding(padding).fillMaxSize().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
                Icon(if (only) Icons.Rounded.FavoriteBorder else Icons.Rounded.PhotoLibrary,
                    null, Modifier.size(44.dp), tint = colors.primary)
                Text(if (only) localized("暂无收藏") else localized("暂无图片"), style = MaterialTheme.typography.titleMedium)
                Hint(if (only) localized("点图片上的爱心即可收藏") else localized("生成的图片和自动超分结果会显示在这里"))
                if (only || through != null) OutlinedButton({ only = false; through = null }) { Text(localized("查看全部")) }
                else FilledTonalButton(close) { Text(localized("返回生成")) }
            }
        } else LazyVerticalGrid(columns = GridCells.Adaptive((prefs.thumbnail * .88f).dp),
            state = grid, modifier = Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            groups.forEach { (date, records) ->
                item(key = date.toString(), span = { GridItemSpan(maxLineSpan) }, contentType = "heading") {
                    Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 3.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(if (date == LocalDate.now()) localized("今天") else date.toString(),
                            fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Hint("${records.size.pretty()} 张")
                    }
                }
                items(records, key = { it.image }, contentType = { "photo" }) { record ->
                    val picked = record.image in chosen
                    Box(Modifier.fillMaxWidth().height(prefs.thumbnail.dp).clip(fieldShape)
                        .background(colors.surfaceContainerHigh)
                        .then(if (choosing) Modifier.semantics { selected = picked } else Modifier)
                        .combinedClickable(onClick = {
                            if (choosing) toggle(record.image) else { vm.selected = record; close() }
                        }, onLongClickLabel = "多选", onLongClick = { toggle(record.image) })) {
                        AsyncImage(vm.library.image(record), "图库图片 ${record.date}", Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop)
                        if (choosing) {
                            if (picked) Box(Modifier.matchParentSize().background(colors.primary.copy(alpha = .20f))
                                .border(3.dp, colors.primary, fieldShape))
                            Icon(if (picked) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                                null, Modifier.align(Alignment.TopEnd).padding(8.dp)
                                    .background(if (picked) colors.primary else Color.Black.copy(.45f), CircleShape)
                                    .size(26.dp), tint = if (picked) colors.onPrimary else Color.White)
                        } else {
                            FavoriteButton(vm, record, Modifier.align(Alignment.TopEnd))
                            IconButton({ actions = record }, Modifier.align(Alignment.BottomEnd)) {
                                Icon(Icons.Rounded.MoreHoriz, localized("图片操作"), Modifier.background(Color.Black.copy(.5f), CircleShape)
                                    .padding(6.dp).size(20.dp), tint = Color.White)
                            }
                        }
                        if (record.enlargedBy != null) Text(localized("超分"), Modifier.align(Alignment.BottomStart)
                            .padding(6.dp).background(Color.Black.copy(.55f), fieldShape)
                            .padding(horizontal = 7.dp, vertical = 3.dp), fontSize = 11.sp, color = Color.White)
                    }
                }
            }
        }
    }
    confirmRemoval?.let { targets ->
        AlertDialog({ confirmRemoval = null }, title = { Text("删除选中的 ${targets.size.pretty()} 张图片？") },
            text = { Text(localized("将从应用图库和历史记录中删除。已导出或另存到自定义目录的副本会保留。")) },
            dismissButton = { TextButton({ confirmRemoval = null }) { Text(localized("取消")) } },
            confirmButton = { TextButton({
                vm.deleteImages(targets)
                confirmRemoval = null
                selection = null
            }, enabled = !vm.deleting) { Text(localized("确认删除"), color = colors.error) } })
    }
    if (settings) SettingsSheet(vm) { settings = false }
    ImageActions(vm, actions, { actions = null }, close) { full = it }
    full?.let { initial ->
        val pages = remember(initial) { if (initial in contents) contents else listOf(initial) + contents }
        PhotoViewer(vm, pages, initial, { full = null }) { full = null; actions = it }
    }
}

@Composable internal fun PhotoViewer(vm: Studio, photos: List<Record>, initial: Record,
                                    close: () -> Unit, actions: (Record) -> Unit) {
    // Freeze browsing order while generating or toggling favorites, but remove deleted records.
    val pages = remember(photos, vm.history, vm.temporary) {
        val present = vm.viewable.mapTo(hashSetOf()) { it.image }
        photos.filter { it.image in present }
    }
    var anchor by remember { mutableStateOf(initial.image) }
    if (pages.isEmpty()) {
        LaunchedEffect(Unit) { close() }
        return
    }
    Dialog(close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        key(pages.size) {
            val start = pages.indexOfFirst { it.image == anchor }.coerceAtLeast(0)
            PhotoPages(vm, pages, start, close, actions) { index ->
                if (!vm.deleting) {
                    anchor = (pages.getOrNull(index + 1) ?: pages.getOrNull(index - 1))?.image.orEmpty()
                    vm.delete(pages[index])
                }
            }
        }
    }
}

@Composable private fun PhotoPages(vm: Studio, photos: List<Record>, start: Int, close: () -> Unit,
                                   actions: (Record) -> Unit, remove: (Int) -> Unit) {
    val pager = rememberPagerState(start) { photos.size }
    val current = photos[pager.currentPage]
    var zoomed by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(pager, userScrollEnabled = !zoomed && !vm.deleting, key = { photos[it].image }) { position ->
            val photo = photos[position]
            val context = LocalContext.current
            val request = remember(photo) {
                ImageRequest.Builder(context).data(vm.library.image(photo)).size(4096,4096)
                    .precision(coil.size.Precision.INEXACT).build()
            }
            var zoom by remember { mutableFloatStateOf(1f) }
            var offset by remember { mutableStateOf(Offset.Zero) }
            var bounds by remember { mutableStateOf(IntSize.Zero) }
            val transform = rememberTransformableState { factor, pan, _ ->
                zoom = (zoom * factor).coerceIn(1f, 10f)
                zoomed = zoom > 1f
                val dx = bounds.width * (zoom - 1) / 2
                val dy = bounds.height * (zoom - 1) / 2
                offset = Offset((offset.x + pan.x).coerceIn(-dx, dx), (offset.y + pan.y).coerceIn(-dy, dy))
            }
            AsyncImage(request, localized("全屏预览"), Modifier.fillMaxSize().onSizeChanged { bounds = it }
                .transformable(transform, canPan = { zoom > 1f })
                .combinedClickable(onClick = {}, onDoubleClick = {
                    zoom = if (zoom > 1f) 1f else 2.5f
                    zoomed = zoom > 1f
                    offset = Offset.Zero
                }, onLongClick = { actions(photo) })
                .graphicsLayer(scaleX = zoom, scaleY = zoom, translationX = offset.x, translationY = offset.y))
        }
        Row(Modifier.fillMaxWidth().statusBarsPadding().background(Color.Black.copy(.52f)),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(close) { Icon(Icons.Rounded.Close, localized("退出预览"), tint = Color.White) }
            Text("${pager.currentPage+1} / ${photos.size}   ·   ${current.width} × ${current.height}",
                Modifier.weight(1f), color = Color.White, fontSize = 14.sp)
            FavoriteButton(vm, current)
            IconButton({ actions(current) }) { Icon(Icons.Rounded.MoreVert, localized("图片操作"), tint = Color.White) }
            IconButton({
                if (!pager.isScrollInProgress && photos[pager.currentPage] == current) remove(pager.currentPage)
            }, enabled = !vm.deleting && !pager.isScrollInProgress,
                colors = IconButtonDefaults.iconButtonColors(contentColor = Color(0xFFFFB4AB),
                    disabledContentColor = Color.White.copy(alpha = .35f))) {
                Icon(Icons.Rounded.DeleteOutline, localized("直接删除当前图片"))
            }
        }
    }
}
