package com.sonneto.naitoolandroid

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlin.math.roundToInt

@Composable
internal fun RedrawScreen(vm: Studio) {
    val state = vm.redraw
    val doc = state.document
    val candidate = state.selected
    val enabled = !vm.working && !state.busy
    val editable = enabled && candidate == null
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(vm) { for (s in vm.notices) snack.showSnackbar(s) }
    var panel by rememberSaveable { mutableStateOf("") }
    var compare by remember { mutableStateOf(false) }
    var ask by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var exportMask by rememberSaveable { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let { uri -> state.open(uri) } }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) {
        it?.let { uri -> state.export(uri, exportMask) }
    }
    fun choose() {
        runCatching { picker.launch(arrayOf("image/*")) }.onFailure { state.error = "无法打开系统图片选择器" }
    }
    fun export(mask: Boolean) {
        exportMask = mask
        runCatching { create.launch(if (mask) "mask.png" else "canvas.png") }.onFailure { state.error = "无法打开保存位置" }
    }
    fun back() {
        if (vm.working || state.busy) {
            vm.notices.trySend("请等待当前操作完成")
            return
        }
        state.saveSettings()
        state.visible = false
    }
    fun inspect() {
        if (vm.inspector.busy) { state.error = "检视页正在处理图片，请稍后再试"; return }
        state.saveSettings()
        state.inspect { vm.inspector.open(it) }
    }
    BackHandler(onBack = ::back)
    val mode = state.mode
    val displaySize = if (mode == RedrawMode.ENHANCE) doc?.originalSize else doc?.size
    val view = remember(displaySize, mode) { RedrawViewport(displaySize ?: SrSize(1, 1)) }
    val request = state.request(vm.options)
    val plan = request?.let { runCatching {
        it.options(vm.options).also { o ->
            o.validate(it.strength, it.enhance)
            vm.protection.check(o)
        }
    } }
    val options = plan?.getOrNull()
    val issue = when {
        doc == null -> null
        plan?.isFailure == true -> plan.exceptionOrNull()?.message
        mode == RedrawMode.MASK && !doc.mask.hasRequestPixels ->
            if (doc.mask.empty) "请涂抹重绘区域，双指可缩放和平移。" else "遮罩过细，请扩大涂抹区域。"
        vm.ready && !vm.hasGenerationKey -> "接入 API 后即可生成。"
        vm.importing -> "参考图正在导入。"
        else -> null
    }
    val canSubmit = enabled && vm.ready && !vm.importing && !vm.checking && vm.hasGenerationKey &&
        issue == null && options != null
    val cost = if (options == null || vm.network.custom) null else
        Quota(vm.accounts, options, vm.preferences.routing, strength = request.strength).cost
    val costText = if (cost == null) "消耗未知" else "预计 ${cost.pretty()} Anlas"

    Scaffold(snackbarHost = { SnackbarHost(snack) }, topBar = {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, localized("返回")) }
            Text(localized("重绘与增强"), Modifier.weight(1f), fontSize = 19.sp, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (doc != null) {
                if (candidate == null) {
                    IconButton(state::undo, enabled = editable && state.canUndo) {
                        Icon(Icons.AutoMirrored.Rounded.Undo, localized("撤销"))
                    }
                    IconButton(state::redo, enabled = editable && state.canRedo) {
                        Icon(Icons.AutoMirrored.Rounded.Redo, localized("重做"))
                    }
                }
                IconButton(::inspect, enabled = enabled) { Icon(Icons.Rounded.ImageSearch, localized("发送到检视")) }
                Box {
                    IconButton({ menu = true }, enabled = enabled) { Icon(Icons.Rounded.MoreVert, localized("重绘菜单")) }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text(localized("更换底图")) }, { menu = false; choose() })
                        DropdownMenuItem({ Text(localized("发送到检视")) }, { menu = false; inspect() })
                        if (candidate == null) {
                            DropdownMenuItem({ Text(localized("导出画布 PNG")) }, { menu = false; export(false) },
                                enabled = mode != RedrawMode.ENHANCE)
                            DropdownMenuItem({ Text(localized("导出遮罩 PNG")) }, { menu = false; export(true) },
                                enabled = mode == RedrawMode.MASK && doc.mask.hasRequestPixels)
                        }
                        DropdownMenuItem({ Text(localized("清空工作区")) }, { menu = false; state.clear() })
                    }
                }
            }
        }
    }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 850.dp).fillMaxSize().padding(horizontal = 12.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (doc == null) {
                    EmptyRedraw(vm, ::choose)
                } else {
                    if (candidate == null) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            RedrawMode.entries.forEach { choice ->
                                FilterChip(mode == choice, { state.switch(choice) },
                                    label = { Text(localized(choice.title), maxLines = 1) }, enabled = editable,
                                    modifier = Modifier.weight(1f))
                            }
                        }
                    }
                    val preview = vm.previewBytes
                    Box(Modifier.fillMaxWidth().weight(1f).clip(fieldShape).background(Color(0xff181a20)),
                        contentAlignment = Alignment.Center) {
                        if (compare || (candidate == null && preview == null)) {
                            RedrawCanvas(state, doc, view, editable, compare, Modifier.fillMaxSize())
                        } else {
                            AsyncImage(preview ?: candidate?.file, localized("本次结果"), Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                        }
                        if (candidate == null && preview == null) {
                            Surface(Modifier.align(Alignment.BottomEnd).padding(8.dp), shape = fieldShape,
                                color = Color.Black.copy(alpha = .62f), contentColor = Color.White) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton({ view.move(androidx.compose.ui.geometry.Offset.Zero, .8f) },
                                        Modifier.size(38.dp)) { Icon(Icons.Rounded.Remove, localized("缩小视图"), Modifier.size(18.dp)) }
                                    Text("${(view.scale * 100).roundToInt()}%", Modifier.clickable { view.reset(actual = true) },
                                        fontSize = 12.sp)
                                    IconButton({ view.move(androidx.compose.ui.geometry.Offset.Zero, 1.25f) },
                                        Modifier.size(38.dp)) { Icon(Icons.Rounded.Add, localized("放大视图"), Modifier.size(18.dp)) }
                                    IconButton({ view.reset() }, Modifier.size(38.dp)) {
                                        Icon(Icons.Rounded.FitScreen, localized("适应屏幕"), Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                        if (!enabled) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
                    }

                    if (state.error.isNotBlank()) Text(state.error, color = colors.error, fontSize = 13.sp)
                    else if (state.notice.isNotBlank()) Hint(state.notice)
                    if (candidate == null) {
                        if (mode != RedrawMode.ENHANCE) RedrawTools(state, editable) { panel = it }
                        if (issue != null) Hint(issue)
                        else if (options != null)
                            Hint("${options.width} × ${options.height} · 强度 ${request.strength} · $costText")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton({ panel = "parameters" }, Modifier.weight(1f), enabled = editable) {
                                Icon(Icons.Rounded.Tune, null, Modifier.size(18.dp))
                                Text(localized(" 参数"))
                            }
                            Button({ ask = true }, Modifier.weight(1.3f), enabled = canSubmit) {
                                Text(if (vm.working) localized("生成中…") else "开始${mode.title}")
                            }
                        }
                    } else {
                        val record = candidate.record
                        val original = mode == RedrawMode.ENHANCE
                        Hint("${record.width} × ${record.height} · 种子 ${record.options.seed} · " +
                            if (record.temporary) "临时结果" else "已保存到历史记录")
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            IconButton({ state.stepResult(-1) }, enabled = enabled && state.resultCount > 1) {
                                Icon(Icons.Rounded.ChevronLeft, localized("上一张结果"))
                            }
                            Text("${state.resultIndex + 1} / ${state.resultCount}")
                            IconButton({ state.stepResult(1) }, enabled = enabled && state.resultCount > 1) {
                                Icon(Icons.Rounded.ChevronRight, localized("下一张结果"))
                            }
                            Spacer(Modifier.weight(1f))
                            Surface(shape = fieldShape, color = colors.secondaryContainer) {
                                Text(if (compare) localized("松开看结果") else localized("按住看原图"), Modifier.pointerInput(candidate) {
                                    detectTapGestures(onPress = {
                                        view.reset()
                                        compare = true
                                        try { tryAwaitRelease() } finally { compare = false }
                                    })
                                }.padding(horizontal = 14.dp, vertical = 12.dp))
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(state::discard, enabled = enabled) { Text(localized("放弃")) }
                            OutlinedButton({ ask = true }, Modifier.weight(1f), enabled = canSubmit) { Text(localized("再生成")) }
                            Button({ state.applyResult(); view.reset() }, Modifier.weight(1.2f), enabled = enabled) {
                                Text(if (original) localized("用作底图") else localized("应用结果"))
                            }
                        }
                    }
                }
            }
        }
    }

    if (doc != null && editable) when (panel) {
        "parameters" -> RedrawParameters(vm, doc) { panel = "" }
        "canvas" -> RedrawCanvasSheet(state, doc, view, ::export) { panel = "" }
        "mask" -> RedrawMaskSheet(state, doc, ::export) { panel = "" }
    }
    if (state.replacing) {
        AlertDialog({ state.confirmReplace(false) }, title = { Text(localized("替换当前工作区？")) },
            text = { Text(localized("当前画布、遮罩和撤销记录将被清空。已经保存的生成结果仍可在历史记录中查看。")) },
            confirmButton = { TextButton({ state.confirmReplace(true) }) { Text(localized("继续")) } },
            dismissButton = { TextButton({ state.confirmReplace(false) }) { Text(localized("取消")) } })
    }
    if (ask && request != null && options != null) {
        AlertDialog({ ask = false }, title = { Text("确认${mode.title}？") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${options.model.removePrefix("nai-diffusion-")} · ${options.steps} 步 · ${options.width} × ${options.height}")
                    Text("强度 ${request.strength} · 噪声 ${request.noise} · ${options.activeRefs.size} 张参考图")
                    if (mode == RedrawMode.MASK && options.v5 && vm.options.refs.any { it.enabled })
                        Text(localized("V5 局部重绘会忽略精确参考图。"))
                    if (request.enhance && (options.width != snap(options.width) || options.height != snap(options.height)))
                        Hint(localized("增强输出尺寸超出生成页常用规格。复用时请把宽高调整到 64 的倍数，最大 2048。"))
                    val prompt = options.combinePromptFields().positive
                    if (prompt.isNotBlank()) Text(prompt, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    else Hint(localized("当前没有正面提示词。"))
                    if (candidate != null) Hint(localized("本次将从原底图重新生成，保留当前候选结果。"))
                    Text(costText + if (options.v5) "，V5 额度另计。" else "。", fontWeight = FontWeight.SemiBold)
                }
            },
            confirmButton = { TextButton({
                ask = false
                state.saveSettings()
                view.reset()
                vm.generateRedraw(request)
            }, enabled = canSubmit) { Text(localized("确认生成")) } },
            dismissButton = { TextButton({ ask = false }) { Text(localized("取消")) } })
    }
}

@Composable
private fun EmptyRedraw(vm: Studio, choose: () -> Unit) {
    val state = vm.redraw
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Section {
            Heading(Icons.Rounded.Brush, localized("选择底图"))
            Hint(localized("用画笔或矩形标出重绘区域，移动底图可扩图。也可以对整张图降噪或增强。"))
            Button(choose, Modifier.fillMaxWidth(), enabled = !state.busy && !vm.working) { Text(localized("从设备选择图片")) }
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (state.error.isNotBlank()) Text(state.error, color = colors.error)
        }
        val recent = vm.history.take(12)
        if (recent.isNotEmpty()) {
            Text(localized("最近生成"), fontWeight = FontWeight.SemiBold)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                recent.forEach { item ->
                    val file = vm.library.image(item)
                    AsyncImage(file, "使用 ${item.width} × ${item.height} 图片", Modifier.size(108.dp).clip(fieldShape)
                        .clickable(enabled = !state.busy && !vm.working) { state.open(file) }, contentScale = ContentScale.Crop)
                }
            }
        }
    }
}

@Composable
private fun RedrawTools(state: RedrawState, enabled: Boolean, show: (String) -> Unit) {
    val masking = state.mode == RedrawMode.MASK
    val tools = if (masking) RedrawTool.entries else listOf(RedrawTool.MOVE_IMAGE, RedrawTool.PAN)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton({ show("canvas") }, enabled = enabled) { Icon(Icons.Rounded.AspectRatio, localized("画布与底图")) }
        if (masking) IconButton({ show("mask") }, enabled = enabled) { Icon(Icons.Rounded.Layers, localized("遮罩工具")) }
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            tools.forEach { tool ->
                FilterChip(state.tool == tool, {
                    state.tool = tool
                    if (tool == RedrawTool.MOVE_IMAGE) state.maskOnly = false
                    if (tool != RedrawTool.MOVE_IMAGE && tool != RedrawTool.PAN) state.overlay = true
                }, label = { Text(localized(tool.title)) }, enabled = enabled && !(tool == RedrawTool.MOVE_IMAGE && state.imageLocked))
            }
        }
    }
    if (masking && state.tool in listOf(RedrawTool.BRUSH, RedrawTool.ERASER)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${state.brush} px", Modifier.widthIn(min = 52.dp), fontSize = 13.sp)
            Slider(state.brush.toFloat(), { state.brush = it.roundToInt() }, Modifier.weight(1f),
                valueRange = 1f..512f, enabled = enabled)
            IconButton({ state.overlay = !state.overlay; state.maskOnly = false }, enabled = enabled) {
                Icon(if (state.overlay) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff, localized("切换遮罩显示"))
            }
        }
    }
}
