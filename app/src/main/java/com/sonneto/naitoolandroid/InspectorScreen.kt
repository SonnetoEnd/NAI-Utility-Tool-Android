package com.sonneto.naitoolandroid

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage

@Composable internal fun InspectorScreen(vm: Studio, toGenerator: () -> Unit) {
    val state = vm.inspector
    val image = state.image
    val meta = image?.info
    val back = { state.visible=false }
    BackHandler(onBack=back)
    var pickerError by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(state::select) }
    val choose = { pickerError = runCatching { pick.launch(arrayOf("image/*")) }.isFailure }
    var showModel by rememberSaveable { mutableStateOf(false) }
    var tagger by rememberSaveable(image?.file?.name) { mutableStateOf(meta==null) }
    var importing by remember { mutableStateOf(false) }
    var useActual by remember(image) { mutableStateOf(false) }
    val model = state.models
    val scroll = rememberScrollState()
    LaunchedEffect(image) { scroll.scrollTo(0) }
    fun apply(options: Options) {
        vm.update(options)
        state.visible=false
        toGenerator()
        vm.notices.trySend("已导入生成页，请检查参数后再生成")
    }
    Scaffold(topBar={
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal=8.dp,vertical=4.dp),
            verticalAlignment=Alignment.CenterVertically) {
            IconButton(back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack,"返回") }
            Text("检视",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
            if (image!=null) {
                IconButton(choose,enabled=!state.busy) { Icon(Icons.Rounded.AddPhotoAlternate,"更换图片") }
                IconButton(state::clear,enabled=!state.busy) { Icon(Icons.Rounded.DeleteOutline,"清空检视") }
            }
            IconButton({ showModel=true }) { Icon(Icons.Rounded.Settings,"反推模型设置") }
        }
    }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).imePadding(),contentAlignment=Alignment.TopCenter) {
            Column(Modifier.widthIn(max=680.dp).fillMaxWidth().verticalScroll(scroll).padding(14.dp),
                verticalArrangement=Arrangement.spacedBy(12.dp)) {
                if (image==null) {
                    Surface(shape=shape,color=colors.surfaceContainer) {
                        Column(Modifier.fillMaxWidth().padding(24.dp),horizontalAlignment=Alignment.CenterHorizontally,
                            verticalArrangement=Arrangement.spacedBy(14.dp)) {
                            Icon(Icons.Rounded.ImageSearch,null,Modifier.size(56.dp),tint=colors.primary)
                            Text("读取图片中的生成参数",style=MaterialTheme.typography.titleMedium)
                            Hint("选择 NovelAI 原图可直接导入参数。其他图片也能使用本地模型反推标签。")
                            Button(choose,enabled=!state.busy) { Text("选择图片") }
                        }
                    }
                } else {
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val height = (maxWidth * (image.height.toFloat()/image.width)).coerceIn(144.dp,270.dp)
                        AsyncImage(image.file,"检视预览",Modifier.fillMaxWidth().height(height)
                            .clip(shape).background(colors.surfaceContainer))
                    }
                    Hint("${image.width} × ${image.height}    ·    ${image.description}")
                    if (meta!=null) PairControl("生成参数","标签反推",tagger) { tagger=it }
                }
                if (pickerError) Text("无法打开系统文件管理器",color=colors.error)
                if (state.error.isNotBlank()) Text(state.error,color=colors.error)
                if (state.busy) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Hint(state.status)
                }
                if (meta!=null && !tagger) {
                    Section {
                        Heading(Icons.Rounded.Tune,"NovelAI") {
                            FilledTonalButton({ importing=true },enabled=!state.busy && !vm.working && vm.ready) {
                                Text("导入参数")
                            }
                        }
                        Text(meta.model ?: meta.source ?: "模型未记录")
                        val details = listOfNotNull(meta.width?.let { w -> meta.height?.let { h -> "$w × $h" } },
                            meta.seed?.let { "种子 $it" },meta.summary.takeIf { it.isNotEmpty() })
                        if (details.isNotEmpty()) Hint(details.joinToString(" · "))
                        if (meta.hasActual) Toggle("使用实际提示词",useActual) { useActual=it }
                        if (meta.hasReferences) Hint("含参考信息。导入时保留生成页现有的参考图片。")
                        HorizontalDivider()
                        SelectionContainer {
                            Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                                fun prompt(actual: String?, original: String?) =
                                    (if (useActual) actual ?: original else original ?: actual).orEmpty().ifBlank { "—" }
                                Hint("正面提示词")
                                Text(prompt(meta.actualPos,meta.positive))
                                Hint("负面提示词")
                                Text(prompt(meta.actualNeg,meta.negative))
                                meta.roles(useActual).forEachIndexed { i,role ->
                                    Hint("角色 ${i+1}" + if (role.custom) " · ${role.x}%, ${role.y}%" else "")
                                    Text(role.positive.ifEmpty { "—" })
                                    if (role.negative.isNotEmpty()) Text("负面  ${role.negative}")
                                }
                            }
                        }
                        var expanded by remember(image) { mutableStateOf(false) }
                        TextButton({ expanded=!expanded }) { Text(if (expanded) "收起原始数据" else "查看原始数据") }
                        if (expanded) SelectionContainer {
                            Text(meta.raw.take(16000) + if (meta.raw.length>16000) "…（仅预览前 16000 字）" else "",
                                style=MaterialTheme.typography.bodySmall)
                        }
                    }
                } else {
                    Section {
                        Heading(Icons.Rounded.AutoAwesome,"PixAI Tagger v0.9") {
                            TextButton({ showModel=true }) { Text("模型管理") }
                        }
                        if (model.busy) ModelProgress(model)
                        else if (model.tree==null) {
                            Hint("模型未配置。可使用已有文件，或下载到你选择的目录。")
                            FilledTonalButton({ showModel=true },Modifier.fillMaxWidth()) { Text("配置反推模型") }
                        } else {
                            Hint(if (vm.preferences.taggerGpu) "GPU 优先 · OpenCL · FP32" else "CPU · FP32")
                            Hint("模型位置  ${model.location}")
                            if (image!=null) Button(state::runTagger,Modifier.fillMaxWidth(),
                                enabled=!state.busy && !vm.working) {
                                Text(if (state.predictions==null) "开始反推" else "重新反推")
                            }
                        }
                        if (vm.working) Hint("当前任务完成后可反推")
                    }
                    state.predictions?.let { scores -> TagResults(state,scores,vm.options,!vm.working && !state.busy,::apply) }
                }
                Hint("图片在本机处理，不会上传。导入只会修改生成草稿。")
            }
        }
    }
    if (showModel) ModelSheet(state) { showModel=false }
    if (meta!=null && importing) ImportPanel(meta,vm.options,useActual,{ importing=false },::apply)
}

@Composable private fun ImportPanel(meta: NaiData,base: Options,actual: Boolean,close: ()->Unit,
                                    apply: (Options)->Unit) {
    var parts by remember { mutableStateOf(meta.parts) }
    var append by remember { mutableStateOf(false) }
    val result = runCatching { meta.apply(base,parts,actual,append) }
    Sheet("导入生成参数",close) {
        Section {
            Hint("勾选的项目会替换当前草稿中的对应内容。")
            meta.parts.forEach { part ->
                Row(Modifier.fillMaxWidth().clickable { parts=if (part in parts) parts-part else parts+part }
                    .heightIn(min=40.dp), verticalAlignment=Alignment.CenterVertically) {
                    Checkbox(part in parts,null)
                    Spacer(Modifier.width(12.dp))
                    Text(part.title)
                }
            }
            if (Part.ROLES in parts && base.roles.isNotEmpty()) Toggle("追加到已有角色",append) { append=it }
            if (meta.model==null) Hint("模型未识别，将保留当前模型。")
            result.getOrNull()?.let { o ->
                if (Part.SIZE in parts && (meta.width!=o.width || meta.height!=o.height))
                    Hint("尺寸按可用范围调整为 ${o.width} × ${o.height}")
                if (Part.SEED in parts && o.seed=="0") Hint("种子 0 在生成页表示随机。")
            }
            result.exceptionOrNull()?.let { Text(it.message ?: "参数不兼容",color=colors.error) }
        }
        Button({ result.getOrNull()?.let(apply) },Modifier.fillMaxWidth(),enabled=parts.isNotEmpty() && result.isSuccess) {
            Text("应用到生成页")
        }
    }
}

@Composable private fun ModelProgress(model: PixaiFiles) {
    LinearProgressIndicator(progress={ model.progress },modifier=Modifier.fillMaxWidth())
    Hint("${model.status}   ${(model.progress*100).toInt()}%")
}

@Composable private fun ModelSheet(state: Inspector, close: ()->Unit) {
    val model=state.models
    var download by rememberSaveable { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri!=null) model.configure(uri,download)
    }
    fun choose(fetch: Boolean) {
        download=fetch
        failed=runCatching { picker.launch(model.tree?.takeIf { it.scheme=="content" }) }.isFailure
    }
    Sheet("反推模型",close) {
        Section {
            Heading(Icons.Rounded.FolderOpen,"PixAI Tagger v0.9")
            Hint(PIXAI_ID)
            Text(if (model.tree==null) "尚未设置模型位置" else "当前目录  ${model.location}")
            Hint("请选择直接包含 model.onnx 和 selected_tags.csv 的本地目录。")
            OutlinedButton({ choose(false) },Modifier.fillMaxWidth(),enabled=!state.busy && !model.busy) {
                Text("选择已有模型目录")
            }
            if (model.localAvailable && model.tree?.scheme!="file") TextButton(model::useLocal,
                enabled=!state.busy && !model.busy) { Text("切回应用模型目录") }
            if (model.tree?.scheme=="file") Hint("已自动识别应用目录中的文件。卸载应用会移除该目录。")
            HorizontalDivider()
            Hint("从 Hugging Face 下载两个文件，约 1.27 GB。选择的文件夹将作为模型位置，校验完成后自动启用。建议连接 Wi-Fi 并保持应用在前台。")
            if (model.busy) {
                ModelProgress(model)
                TextButton(model::cancel) { Text("暂停") }
            } else {
                Button({ choose(true) },Modifier.fillMaxWidth(),enabled=!state.busy) { Text("选择目录并下载") }
                Hint("可选同一目录续传。已存在的同名文件不会被覆盖。")
                if (model.status.isNotEmpty()) Text(model.status,color=colors.primary)
            }
            if (failed) Text("系统文件选择器不可用",color=colors.error)
            if (model.error.isNotBlank()) Text(model.error,color=colors.error)
        }
        Thresholds(state)
    }
}

@Composable private fun Thresholds(state: Inspector) {
    val f=state.filter
    Section {
        Heading(Icons.Rounded.Tune,"标签筛选") {
            TextButton({state.settings(TagFilter())}) { Text("恢复默认") }
        }
        Slide("常规标签阈值",f.general,1..100,100) { state.settings(state.filter.copy(general=it)) }
        Slide("角色标签阈值",f.character,1..100,100) { state.settings(state.filter.copy(character=it)) }
        Toggle("添加角色标签",f.includeCharacters) { state.settings(state.filter.copy(includeCharacters=it)) }
        Toggle("添加作品标签",f.includeSeries) { state.settings(state.filter.copy(includeSeries=it)) }
        Toggle("下划线替换为空格",f.spaces) { state.settings(state.filter.copy(spaces=it)) }
    }
}

@Composable private fun TagResults(state: Inspector,scores: List<Prediction>,base: Options,enabled: Boolean,
                                   apply: (Options)->Unit) {
    val clipboard=LocalClipboardManager.current
    val tags=remember(scores,state.filter) { scores.tags(state.filter) }
    var text by remember(tags) { mutableStateOf(tags.joinToString(", ")) }
    var copied by remember(text) { mutableStateOf(false) }
    val ready=enabled && text.isNotBlank()
    Section {
        if (state.backend.isNotEmpty()) Hint("本次推理  ${state.backend} · FP32")
        Heading(Icons.Rounded.Sell,"反推结果 · ${tags.size} 个") {
            TextButton({ clipboard.setText(AnnotatedString(text)); copied=true },enabled=text.isNotBlank()) {
                Text(if (copied) "已复制" else "复制")
            }
        }
        if (tags.isEmpty()) Hint("没有标签达到阈值，可在下方降低阈值。")
        OutlinedTextField(text,{text=it},Modifier.fillMaxWidth(),minLines=3,maxLines=8,shape=fieldShape,
            label={ Text("正面提示词") })
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ apply(base.copy(positive=listOf(base.positive,text).filter { it.isNotBlank() }.joinToString(", "))) },
                Modifier.weight(1f),enabled=ready) { Text("追加到正面") }
            Button({ apply(base.copy(positive=text)) },Modifier.weight(1f),enabled=ready) { Text("替换正面") }
        }
        Hint("调整筛选会重新填入标签，无需再次推理。")
    }
    Thresholds(state)
}
