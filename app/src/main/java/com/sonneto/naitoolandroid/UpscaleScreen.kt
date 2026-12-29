package com.sonneto.naitoolandroid

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import androidx.compose.ui.platform.LocalContext
import coil.request.ImageRequest
import kotlin.math.roundToInt

private fun multiplier(scale: Int) = "${scale / 10}.${scale % 10}"

@Composable internal fun PairControl(first: String, second: String, right: Boolean, select: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(fieldShape).background(colors.surfaceContainerHigh).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf(first, second).forEachIndexed { i, text ->
            val selected = (i == 1) == right
            Surface(onClick = { select(i == 1) }, modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(11.dp), color = if (selected) colors.primaryContainer else Color.Transparent) {
                Box(Modifier.heightIn(min = 44.dp), contentAlignment = Alignment.Center) {
                    Text(text, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant, fontSize = 14.sp)
                }
            }
        }
    }
}

@Composable private fun ZoomPreview(state: UpscaleState, close: () -> Unit) {
    Dialog(close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        var zoom by remember { mutableFloatStateOf(1f) }
        var offset by remember { mutableStateOf(Offset.Zero) }
        val image = if (state.showResult) state.result else state.input
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            val context = LocalContext.current
            val request = remember(image) {
                ImageRequest.Builder(context).data(image?.file).size(4096,4096)
                    .precision(coil.size.Precision.INEXACT).build()
            }
            AsyncImage(request, localized("超分全屏预览"), Modifier.fillMaxSize().pointerInput(Unit) {
                detectTransformGestures { _, pan, factor, _ ->
                    zoom = (zoom * factor).coerceIn(1f, 10f)
                    val x = size.width * (zoom - 1f) / 2
                    val y = size.height * (zoom - 1f) / 2
                    offset = Offset((offset.x + pan.x).coerceIn(-x, x), (offset.y + pan.y).coerceIn(-y, y))
                }
            }.graphicsLayer(scaleX = zoom, scaleY = zoom, translationX = offset.x, translationY = offset.y))
            IconButton(close, Modifier.align(Alignment.TopEnd).statusBarsPadding()) {
                Icon(Icons.Rounded.Close, localized("退出预览"), tint = Color.White)
            }
            if (state.result != null) FilledTonalButton({ state.showResult = !state.showResult },
                Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp)) {
                Text(if (state.showResult) localized("查看原图") else localized("查看超分结果"))
            }
        }
    }
}

@Composable fun UpscaleScreen(vm: Studio) {
    val s = vm.upscale
    val back = { s.rememberOptions(); s.visible = false }
    BackHandler(onBack = back)
    val focus = LocalFocusManager.current
    val scroll = rememberScrollState()
    val src = s.input
    val result = s.result
    val active = if (s.showResult) result else src
    var zoom by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var clear by remember { mutableStateOf(false) }
    var panel by remember { mutableStateOf<PanelRequest?>(null) }
    var entry by remember { mutableStateOf(multiplier(s.scale)) }
    val entered = entry.toDoubleOrNull()?.takeIf { it in 1.0..4.0 }
    val scaleOk = s.official || entered != null
    val cost = src?.size?.cost
    val warning = when {
        s.sizeWarning != null -> s.sizeWarning
        !scaleOk -> "请输入 1.0 到 4.0 之间的倍率"
        s.official && vm.officialBlocked -> "额度保护已拦截官方超分"
        s.official && vm.accounts.isEmpty() -> "请先在生成页接入 API"
        vm.working && !s.running -> "请等待当前生成任务结束"
        else -> null
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) s.importUri(uri)
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        if (uri != null) s.export(uri)
    }
    val choose = { pick.launch(arrayOf("image/*")) }
    val ready = src != null && !s.busy && warning == null && vm.ready && (!s.official || !vm.checking)
    LaunchedEffect(result) { if (result != null) scroll.animateScrollTo(0) }
    Scaffold(topBar = {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, localized("返回生成")) }
            Text(localized("超分"), Modifier.weight(1f), fontSize = 21.sp, fontWeight = FontWeight.Bold)
            if (s.running) TextButton({ panel = PanelRequest(vm.generationId) }) { Text(localized("伪息屏")) }
            else if (src != null) {
                IconButton({ clear = true }, enabled = !s.busy) { Icon(Icons.Rounded.DeleteOutline, localized("清空超分图片")) }
                TextButton(choose, enabled = !s.busy) {
                    Icon(Icons.Rounded.AddPhotoAlternate, null, Modifier.size(19.dp))
                    Text(localized(" 更换图片"))
                }
            }
        }
    }, bottomBar = {
        Surface(color = colors.surfaceContainer, shadowElevation = 6.dp) {
            Box(Modifier.fillMaxWidth().navigationBarsPadding().imePadding(), contentAlignment = Alignment.Center) {
                Column(Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (s.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (s.running) {
                        if (s.official || s.progress == 0f) LinearProgressIndicator(Modifier.fillMaxWidth())
                        else LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth())
                    }
                    if (s.message.isNotEmpty()) Hint(s.message)
                    if (warning != null && !s.running) Text(warning, color = colors.error, fontSize = 13.sp)
                    if (s.running) {
                        if (!s.official) OutlinedButton(s::cancel, Modifier.fillMaxWidth(), enabled = !s.cancelling) {
                            Text(if (s.cancelling) localized("正在取消…") else localized("取消超分"))
                        }
                    } else Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (result != null) FilledTonalButton({
                            save.launch("upscaled_${System.currentTimeMillis()}.png")
                        }, Modifier.weight(1f).height(50.dp), enabled = !s.busy) { Text(localized("保存 PNG")) }
                        Button({
                            focus.clearFocus()
                            if (s.official) confirm = true else vm.startUpscale()
                        }, Modifier.weight(1.2f).height(50.dp), enabled = ready, contentPadding = PaddingValues(6.dp)) {
                            Icon(Icons.Rounded.ZoomOutMap, null, Modifier.size(19.dp))
                            Text(localized(" 开始超分"))
                            if (s.official && cost != null) Text(" · $cost 点")
                        }
                    }
                }
            }
        }
    }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 680.dp).fillMaxWidth().verticalScroll(scroll)
                .padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (active == null) {
                    Surface(onClick = choose, enabled = !s.busy, shape = shape, color = colors.surfaceContainer) {
                        Column(Modifier.fillMaxWidth().height(212.dp), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically)) {
                            Icon(Icons.Rounded.AddPhotoAlternate, null, Modifier.size(42.dp), tint = colors.primary)
                            Text(localized("选择图片"), fontWeight = FontWeight.SemiBold)
                            Hint(localized("也可从生成页的编辑菜单发送图片"))
                        }
                    }
                } else {
                    Box(Modifier.fillMaxWidth().clip(shape).background(colors.surfaceContainerHigh)
                        .clickable { zoom = true }, contentAlignment = Alignment.Center) {
                        AsyncImage(active.file, localized("超分预览"), Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 350.dp)
                            .aspectRatio(active.size.width.toFloat() / active.size.height))
                        FilledTonalIconButton({ zoom = true }, Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                            Icon(Icons.Rounded.Fullscreen, localized("全屏对比"))
                        }
                    }
                    if (result != null) {
                        PairControl(localized("原图"), localized("超分结果"), s.showResult) { s.showResult = it }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton({ s.visible = false; vm.redraw.open(result.file) },
                                Modifier.weight(1f), enabled = !s.busy && !vm.working) { Text(localized("结果发往重绘")) }
                            OutlinedButton({ s.visible = false; vm.post.open(result.file) },
                                Modifier.weight(1f), enabled = !s.busy && !vm.post.busy) { Text(localized("结果发往后期")) }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Hint("结果  ${result.size}", Modifier.weight(1f))
                            TextButton({
                                s.replace(result, null)
                                s.message = "已将结果作为新原图"
                            }, enabled = !s.busy) { Text(localized("用结果继续超分")) }
                        }
                    }
                }
                Section {
                    Heading(Icons.Rounded.AspectRatio, localized("分辨率"))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Hint(localized("原图"))
                            Text(src?.size?.toString() ?: "—", fontWeight = FontWeight.SemiBold)
                        }
                        Icon(Icons.Rounded.East, null, tint = colors.primary)
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                            Hint(localized("预计输出"))
                            Text(if (scaleOk) s.target?.toString() ?: "—" else "—",
                                color = colors.primary, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                if (!s.running) Section {
                    Heading(Icons.Rounded.Tune, localized("超分设置"))
                    PairControl(localized("本地超分"), "NovelAI 2×", s.official) {
                        s.official = it
                        s.rememberOptions()
                    }
                    if (s.official) {
                        Hint(localized("官方超分固定为 2×，需要上传原图。按输入像素预计消耗 1–4 Anlas。"))
                    } else {
                        OnnxChoice(s.custom, !s.busy)
                        if (!s.custom.enabled) {
                            Choice(localized("内置模型"), s.modelName, listOf("Anime6B","AnimeVideo v3")) {
                                s.fast = it == "AnimeVideo v3"
                            }
                            Hint(if (s.fast) localized("快速模式，适合动画画面。图片仅在本机处理。") else localized("高质量模式，适合动漫插画。图片仅在本机处理。"))
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Slider(s.scale.toFloat(), { s.scale = it.roundToInt(); entry = multiplier(s.scale) },
                                Modifier.weight(1f), valueRange = 10f..40f, steps = 29)
                            OutlinedTextField(entry, { value ->
                                val next = value.replace(',', '.')
                                if (next.length <= 3 && next.all { it.isDigit() || it == '.' } &&
                                    next.count { it == '.' } <= 1 && next.substringAfter('.', "").length <= 1) {
                                    entry = next
                                    next.toDoubleOrNull()?.takeIf { it in 1.0..4.0 }?.let { s.scale = (it * 10).roundToInt() }
                                }
                            }, Modifier.width(100.dp), label = { Text(localized("倍率")) }, suffix = { Text("×") },
                                singleLine = true, shape = fieldShape, isError = !scaleOk,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(onDone = {
                                    if (scaleOk) entry = multiplier(s.scale)
                                    focus.clearFocus()
                                }))
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (v in listOf(10, 15, 20, 30, 40)) {
                                FilterChip(s.scale == v && scaleOk,
                                    { s.scale = v; entry = multiplier(v) },
                                    { Text(if (v == 15) "1.5×" else "${v/10}×", fontSize = 13.sp) },
                                    modifier = Modifier.weight(1f))
                            }
                        }
                        if (!s.custom.enabled) {
                            Toggle(localized("仅使用 CPU"), s.cpu) { s.cpu = it }
                            Hint(localized("默认优先使用 Vulkan，无法使用时切换到 CPU。"))
                        }
                    }
                }
            }
        }
    }
    if (clear) AlertDialog({ clear = false }, title = { Text(localized("清空超分图片？")) },
        text = { Text(localized("将移除超分页的原图副本和结果。生成历史与已导出的文件会保留。")) },
        dismissButton = { TextButton({ clear = false }) { Text(localized("取消")) } },
        confirmButton = { TextButton({
            clear = false
            s.replace(null, null)
            s.message = ""
        }) { Text(localized("清空"), color = colors.error) } })
    if (zoom) ZoomPreview(s) { zoom = false }
    panel?.let { PanelDialog(vm, it) { panel = null } }
    if (confirm && cost != null) AlertDialog({ confirm = false }, title = { Text(localized("使用 NovelAI 官方超分？")) },
        text = { Text("将这张 ${src.size} 的图片上传至 NovelAI，放大至 ${s.target}。预计消耗 $cost Anlas，实际扣点以服务端为准。") },
        dismissButton = { TextButton({ confirm = false }) { Text(localized("取消")) } },
        confirmButton = { Button({ confirm = false; vm.startUpscale(cost) }, enabled = ready) { Text(localized("确认上传")) } })
}
