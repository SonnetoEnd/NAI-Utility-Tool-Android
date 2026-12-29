package com.sonneto.naitoolandroid

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.math.roundToInt

@Composable internal fun PostScreen(vm: Studio) {
    val state = vm.post
    var add by rememberSaveable { mutableStateOf(false) }
    var presets by rememberSaveable { mutableStateOf(false) }
    var clear by rememberSaveable { mutableStateOf(false) }
    var zoom by rememberSaveable { mutableStateOf(false) }
    val input = state.input
    var original by remember(input) { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let { uri -> state.open(uri) } }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { it?.let(state::export) }
    val pickPreset = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(state::importPreset) }
    val savePreset = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {
        it?.let(state::exportPreset)
    }
    val choose = { pick.launch(arrayOf("image/*")) }
    BackHandler { state.close() }
    Scaffold(topBar = {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(state::close) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, localized("返回生成")) }
            Text(localized("后期"), Modifier.weight(1f), fontSize = 21.sp, fontWeight = FontWeight.Bold)
            if (input != null) {
                IconButton({ clear = true }, enabled = !state.busy) { Icon(Icons.Rounded.DeleteOutline, localized("清空后期图片")) }
                TextButton(choose, enabled = !state.busy) { Text(localized("换图")) }
            }
            FilledTonalButton({ presets = true }, enabled = !state.busy) { Text(localized("预设")) }
        }
    }, bottomBar = {
        Surface(color = colors.surfaceContainer, shadowElevation = 6.dp) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding()
                .padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (state.message.isNotEmpty()) Text(state.message,
                    color = if (state.failure) colors.error else colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
                if (state.busy) OutlinedButton(state::cancel, Modifier.fillMaxWidth()) { Text(localized("取消处理")) }
                else Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton({ save.launch("post_${System.currentTimeMillis()}.png") },
                        Modifier.weight(1f).height(48.dp), enabled = input != null) { Text(localized("导出 PNG")) }
                    Button({ state.saveToLibrary(vm::savePost) }, Modifier.weight(1f).height(48.dp), enabled = input != null) {
                        Text(if (vm.preferences.privateResults) localized("存入临时图库") else localized("存入图库"))
                    }
                }
            }
        }
    }) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding).padding(horizontal = 14.dp)) {
            @Composable fun Preview(modifier: Modifier) {
                PostPreview(state, original, modifier, choose, { original = !original }, { zoom = true })
            }
            @Composable fun Controls(modifier: Modifier) {
                PostControls(state, modifier, { add = true }, { presets = true })
            }
            if (maxWidth > maxHeight && maxWidth >= 550.dp) {
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Preview(Modifier.weight(1f).fillMaxHeight())
                    Controls(Modifier.weight(1f).fillMaxHeight())
                }
            } else {
                val previewHeight = if (input == null) minOf(maxHeight * .34f, 160.dp) else minOf(maxHeight * .46f, 500.dp)
                Column(Modifier.widthIn(max = 760.dp).fillMaxSize().align(Alignment.TopCenter)) {
                    Preview(Modifier.fillMaxWidth().height(previewHeight))
                    Controls(Modifier.weight(1f))
                }
            }
        }
    }
    if (zoom && input != null) {
        Dialog({ zoom = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            var factor by remember { mutableFloatStateOf(1f) }
            var pan by remember { mutableStateOf(Offset.Zero) }
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                val picture = if (original) input.thumb else state.preview ?: input.thumb
                Image(picture.asImageBitmap(), localized("后期全屏预览"), Modifier.fillMaxSize().pointerInput(Unit) {
                    detectTransformGestures { _, move, scale, _ ->
                        factor = (factor * scale).coerceIn(1f, 10f)
                        val dx = size.width * (factor - 1) / 2
                        val dy = size.height * (factor - 1) / 2
                        pan = Offset((pan.x + move.x).coerceIn(-dx, dx), (pan.y + move.y).coerceIn(-dy, dy))
                    }
                }.graphicsLayer(scaleX = factor, scaleY = factor, translationX = pan.x, translationY = pan.y))
                IconButton({ zoom = false }, Modifier.align(Alignment.TopEnd).statusBarsPadding()) {
                    Icon(Icons.Rounded.Close, localized("退出预览"), tint = Color.White)
                }
                FilledTonalButton({ original = !original }, Modifier.align(Alignment.BottomCenter).navigationBarsPadding()) {
                    Text(if (original) localized("查看效果") else localized("查看原图"))
                }
            }
        }
    }
    if (add) Sheet(localized("添加效果"), { add = false }) {
        MenuGroup {
            for (kind in PostKind.entries) {
                MenuItem(Icons.Rounded.Add, kind.title) {
                    add = false
                    original = false
                    state.add(kind)
                }
            }
        }
    }
    if (presets) PostPresets(state, { presets = false; original = false }, {
        pickPreset.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
    }, { savePreset.launch("${state.preset.ifEmpty { "后期预设" }}.json") })
    if (clear) AlertDialog(onDismissRequest = { clear = false },
        title = { Text(localized("清空后期图片？")) }, text = { Text(localized("保留当前效果和已保存的预设。")) },
        confirmButton = { TextButton({ clear = false; state.clearImage() }) { Text(localized("清空")) } },
        dismissButton = { TextButton({ clear = false }) { Text(localized("取消")) } })
}

@Composable private fun PostPreview(
    state: PostStudio, original: Boolean, modifier: Modifier, choose: () -> Unit, compare: () -> Unit, zoom: () -> Unit
) {
    val input = state.input
    val background = colors.surfaceContainerHigh
    Box(modifier.clip(shape).background(background), contentAlignment = Alignment.Center) {
        if (input == null) {
            FilledTonalButton(choose, enabled = !state.busy) {
                Icon(Icons.Rounded.AddPhotoAlternate, null, Modifier.size(20.dp))
                Text(localized(" 选择后期图片"))
            }
            return@Box
        }
        val image = if (original) input.thumb else state.preview ?: input.thumb
        val index = state.selected
        val selected = state.effects.getOrNull(index)
        val placement = selected?.takeIf { it.centerIndex >= 0 && !original && !state.busy }
        Box(Modifier.aspectRatio(image.width.toFloat() / image.height)) {
            Image(image.asImageBitmap(), if (original) localized("后期原图") else localized("后期预览"), Modifier.fillMaxSize())
            if (placement != null) {
                val latest by rememberUpdatedState(placement)
                Canvas(Modifier.fillMaxSize().clip(androidx.compose.ui.graphics.RectangleShape)
                    .pointerInput(index, placement.kind) {
                        awaitEachGesture {
                            val first = awaitFirstDown()
                            var event = first
                            while (event.pressed) {
                                event.consume()
                                val x = (event.position.x * 100 / size.width).roundToInt()
                                val y = (event.position.y * 100 / size.height).roundToInt()
                                state.edit(index, latest.reposition(x, y))
                                event = awaitPointerEvent().changes.firstOrNull { it.id == first.id } ?: break
                            }
                        }
                    }) {
                    val i = placement.centerIndex
                    val center = Offset(size.width * placement[i] / 100, size.height * placement[i + 1] / 100)
                    if (placement.region) {
                        val area = Size(size.width * placement[i + 2] / 100, size.height * placement[i + 3] / 100)
                        val origin = center - Offset(area.width / 2, area.height / 2)
                        drawRect(Color.Black.copy(alpha = .6f), origin, area, style = Stroke(3.dp.toPx()))
                        drawRect(Color.White, origin, area, style = Stroke(1.dp.toPx()))
                    } else {
                        drawCircle(Color.Black, 7.dp.toPx(), center, style = Stroke(3.dp.toPx()))
                        drawCircle(Color.White, 7.dp.toPx(), center, style = Stroke(1.dp.toPx()))
                    }
                }
            }
        }
        Row(Modifier.align(Alignment.TopEnd).padding(6.dp).clip(fieldShape).background(Color.Black.copy(alpha = .52f))) {
            TextButton(compare) { Text(if (original) localized("看效果") else localized("看原图"), color = Color.White) }
            IconButton(zoom) { Icon(Icons.Rounded.Fullscreen, localized("全屏预览"), tint = Color.White) }
        }
        Text(input.dimensions + if (original) " · 原图" else "", color = Color.White, fontSize = 12.sp,
            modifier = Modifier.align(Alignment.BottomStart).padding(8.dp).clip(fieldShape)
                .background(Color.Black.copy(alpha = .54f)).padding(horizontal = 9.dp, vertical = 4.dp))
        if (state.rendering) LinearProgressIndicator(Modifier.align(Alignment.BottomCenter).fillMaxWidth())
    }
}

@Composable private fun PostControls(state: PostStudio, modifier: Modifier, add: () -> Unit, presets: () -> Unit) {
    val index = state.selected
    val list = rememberLazyListState()
    LaunchedEffect(index, state.effects.size) {
        if (index >= 0) list.scrollToItem(index)
    }
    var confirm by rememberSaveable { mutableStateOf(false) }
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(state.preset.ifEmpty { "效果链 · ${state.effects.size}" }, Modifier.weight(1f),
                maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
            if (state.effects.isNotEmpty()) TextButton({ confirm = true }, enabled = !state.busy) { Text(localized("清空")) }
            FilledTonalButton(add, enabled = !state.busy, contentPadding = PaddingValues(horizontal = 12.dp)) {
                Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
                Text(localized(" 添加效果"))
            }
        }
        if (state.effects.isEmpty()) Section {
            Hint(localized("按添加顺序处理图片。保存为预设后，可在自动化中批量应用。"))
            if (state.presets.isNotEmpty()) TextButton(presets, enabled = !state.busy) { Text(localized("从预设开始")) }
        }
        LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 12.dp)) {
            itemsIndexed(state.effects) { i, effect ->
                val active = index == i
                val title = effect.kind.title
                val enabled = !state.busy
                Surface(shape = fieldShape, color = if (active) colors.surfaceContainer else colors.surfaceContainerHigh) {
                    Column {
                        Row(Modifier.fillMaxWidth().clickable(enabled) { state.select(if (active) -1 else i) }
                            .padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (active) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
                            Text("${i + 1}  $title", Modifier.weight(1f), fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            if (state.effects.size > 1) {
                                IconButton({ state.move(i, i - 1) }, Modifier.size(40.dp), enabled && i > 0) {
                                    Icon(Icons.Rounded.KeyboardArrowUp, "上移$title")
                                }
                                IconButton({ state.move(i, i + 1) }, Modifier.size(40.dp), enabled && i < state.effects.lastIndex) {
                                    Icon(Icons.Rounded.KeyboardArrowDown, "下移$title")
                                }
                            }
                            IconButton({ state.remove(i) }, enabled = enabled) { Icon(Icons.Rounded.Close, "移除$title") }
                        }
                        if (active) Column(Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (effect.centerIndex >= 0) Hint(localized("点按或拖动预览图移动中心点。"))
                            if (effect.kind == PostKind.SolidBlock) {
                                var text by remember(effect.color) { mutableStateOf(effect.color) }
                                val valid = postColor(text) != null
                                OutlinedTextField(text, { value ->
                                    text = value.take(9)
                                    if (postColor(text) != null) state.edit(i, effect.copy(color = text))
                                }, Modifier.fillMaxWidth(), label = { Text(localized("颜色 Hex")) }, singleLine = true,
                                    enabled = enabled, isError = !valid, shape = fieldShape,
                                    trailingIcon = {
                                        Box(Modifier.size(26.dp).clip(fieldShape).background(Color(postColor(effect.color)!!)))
                                    })
                                if (!valid) Text("输入 #RRGGBB 或 #AARRGGBB，当前仍使用 ${effect.color}", color = colors.error)
                            }
                            for ((p, parameter) in effect.kind.params.withIndex()) {
                                if (parameter.choices.isNotEmpty()) {
                                    Choice(parameter.label, parameter.choices[effect.values[p]], parameter.choices) {
                                        state.edit(i, effect.with(p, parameter.choices.indexOf(it)))
                                    }
                                } else Slide(parameter.label, effect.values[p], parameter.range, parameter.divisor, parameter.step) {
                                    state.edit(i, effect.with(p, it))
                                }
                            }
                            TextButton({ state.edit(i, PostEffect(effect.kind)) }, enabled = enabled) { Text(localized("恢复此效果默认值")) }
                        }
                    }
                }
            }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text(localized("清空效果链？")) }, text = { Text(localized("当前图片和已保存的预设会保留。")) },
        confirmButton = { TextButton({ confirm = false; state.reset() }) { Text(localized("清空")) } },
        dismissButton = { TextButton({ confirm = false }) { Text(localized("取消")) } })
}

@Composable private fun PostPresets(state: PostStudio, close: () -> Unit, load: () -> Unit, export: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(state.preset) }
    var deleting by rememberSaveable { mutableStateOf("") }
    var overwrite by rememberSaveable { mutableStateOf(false) }
    val valid = name.isNotBlank() && name.none { it.isISOControl() } && state.effects.isNotEmpty()
    Sheet(localized("后期预设"), close) {
        if (state.effects.isNotEmpty()) {
            OutlinedTextField(name, { name = it.take(100) }, Modifier.fillMaxWidth(), shape = fieldShape, singleLine = true,
                label = { Text(localized("预设名称")) })
            Button({
                if (name.trim() in state.presets) overwrite = true else { state.savePreset(name); close() }
            }, Modifier.fillMaxWidth(), enabled = valid) { Text(localized("保存当前效果链")) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ close(); load() }, Modifier.weight(1f)) { Text(localized("导入 JSON")) }
            OutlinedButton({ close(); export() }, Modifier.weight(1f), enabled = state.effects.isNotEmpty()) { Text(localized("导出当前链")) }
        }
        Hint(localized("支持电脑版后期预设。点击预设会替换当前效果链，导入同名预设会自动重命名。"))
        if (state.presets.isEmpty()) Hint(localized("暂无已保存的预设。"))
        else MenuGroup {
            for (item in state.presets) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).clickable { state.usePreset(item); close() }.heightIn(min = 52.dp)
                        .padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(item, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (item == state.preset) Icon(Icons.Rounded.Check, localized("当前预设"), tint = colors.primary)
                    }
                    IconButton({ deleting = item }) { Icon(Icons.Rounded.DeleteOutline, "删除预设$item") }
                }
            }
        }
    }
    if (deleting.isNotEmpty() || overwrite) {
        fun dismiss() { deleting = ""; overwrite = false }
        AlertDialog(onDismissRequest = ::dismiss,
            title = { Text(if (overwrite) "覆盖预设「${name.trim()}」？" else "删除预设「$deleting」？") },
            confirmButton = { TextButton({
                if (overwrite) {
                    state.savePreset(name)
                    close()
                } else state.deletePreset(deleting)
                dismiss()
            }) { Text(if (overwrite) localized("覆盖") else localized("删除")) } },
            dismissButton = { TextButton(::dismiss) { Text(localized("取消")) } })
    }
}
