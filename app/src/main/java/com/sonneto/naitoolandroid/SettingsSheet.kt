package com.sonneto.naitoolandroid

import android.app.ActivityManager
import android.content.Intent
import android.os.Build
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable private fun InferenceMemoryStatus(gpu: Boolean) {
    val context = LocalContext.current
    var request by remember { mutableIntStateOf(0) }
    var summary by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(gpu, request) {
        summary = null
        summary = withContext(Dispatchers.IO) {
            val manager = context.getSystemService(ActivityManager::class.java)
            val info = ActivityManager.MemoryInfo().also { manager.getMemoryInfo(it) }
            val budget = MemoryBudget(info.totalMem, info.threshold)
            val (sample, plan) = InferenceMemory.preflight(manager, budget, gpu, false)
            val policy = when {
                sample.low -> "系统报告低内存"
                sample.pressure?.high == true -> "内存压力较高"
                plan.adaptive -> "动态保护"
                else -> "标准保护"
            }
            val device = if (gpu) "GPU" else "CPU"
            "${sample.compression.name} · $policy\n可用 ${sample.available/MIB} MiB · $device 冷启动需 ${plan.requiredMiB} MiB"
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Hint(summary ?: "正在检测内存…", Modifier.weight(1f))
        IconButton({ request++ }, enabled = summary != null) { Icon(Icons.Rounded.Refresh, localized("刷新内存状态")) }
    }
}

@Composable fun SettingsSheet(vm: Studio, close: () -> Unit) {
    val config = vm.preferences
    val folder = vm.output
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) folder.choose(uri)
    }
    var pickerError by remember { mutableStateOf(false) }
    val editable = !vm.working && !folder.changing
    var page by remember { mutableStateOf("") }
    val back = { page = "" }
    when (page) {
        "help" -> HelpSheet(vm, false, back)
        "guide" -> HelpSheet(vm, true, back)
        "network" -> NetworkSheet(vm, back)
        "accounts" -> AccountSheet(vm, back)
    }
    Sheet(localized("设置"), close) {
        Section {
            Heading(Icons.Rounded.Palette, localized("外观"))
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                Appearance.entries.forEachIndexed { i, mode ->
                    SegmentedButton(selected = mode == config.appearance,
                        shape = SegmentedButtonDefaults.itemShape(i, Appearance.entries.size),
                        onClick = { config.theme(mode) }, icon = {}) {
                        Text(localized(mode.title))
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= 31) {
                Toggle(localized("桌面壁纸取色"), config.dynamic, config::wallpaper)
                Hint(if (config.dynamic) localized("使用系统根据壁纸生成的 Material 3 配色。") else localized("关闭时使用应用默认配色。"))
            } else Hint(localized("桌面壁纸取色需要 Android 12 或更高版本。"))
        }
        Section {
            Heading(Icons.Rounded.Bedtime, localized("伪息屏方式"))
            PairControl(localized("低亮度信息屏"), localized("Root 关闭面板"), config.rootPanel, config::selectRootPanel)
            if (!config.rootPanel) {
                Toggle(localized("Root 防下拉"), config.shadeGuard, config::protectShade)
                Hint(if (config.shadeGuard) localized("开启信息屏时请求 Root，临时禁用通知栏和快捷设置下拉。授权失败时仍可使用普通信息屏。")
                    else localized("使用普通全屏模式，无需 Root，屏幕边缘仍可滑出系统栏。"))
            }
            Hint(if (config.rootPanel) localized("点「伪息屏」时申请 Root 并关闭主屏面板，期间不显示信息。按音量上键恢复。")
                else localized("低亮度显示进度、额度、电量和充电状态，每 30 秒换位并短暂全黑。双击屏幕或按音量上键退出。"))
            Hint(localized("伪息屏期间设备仍处于解锁状态。退出不会停止任务。"))
        }
        Section {
            Heading(Icons.Rounded.AutoAwesome, localized("生成预览"))
            Toggle(localized("流式预览"), config.streaming) { config.streaming = it }
            Hint(localized("生成期间显示中间帧，只保存最后一张。流式接口不可用时不会自动重发。"))
            Toggle(localized("新图到达时回到顶部"), config.autoScroll) { config.autoScroll = it }
            Toggle(localized("显示等待动画"), config.showSpinner) { config.showSpinner = it }
        }
        Section {
            Heading(Icons.Rounded.Edit, localized("提示词编辑"))
            Toggle(localized("标签和别名补全"), config.autoComplete) { config.autoComplete = it }
            Toggle(localized("高亮提示词权重"), config.weightHighlight) { config.weightHighlight = it }
            Toggle(localized("展开通配符"), config.wildcardsEnabled) { config.wildcardsEnabled = it }
            if (config.wildcardsEnabled) Toggle(localized("仅展开 __词库名__ 语法"), config.explicitWildcards) { config.explicitWildcards = it }
            Toggle(localized("移除角色标签中的人数 1"), config.stripRoleCounts) { config.stripRoleCounts = it }
            Hint(localized("仅处理角色正负面中的 1girl、1boy 和 1other，主提示词保留人数。"))
            TextButton({ resetPromptHeights(context) }) { Text(localized("重置输入框高度")) }
        }
        Section {
            Heading(Icons.Rounded.Memory, localized("本地推理"))
            Text(localized("标签反推设备"), style = MaterialTheme.typography.titleSmall)
            PairControl("CPU", localized("GPU 优先"), config.taggerGpu, config::taggerBackend)
            Hint(if (config.taggerGpu) localized("使用 OpenCL 加速，不支持时改用 CPU。两种模式共用原版 FP32 模型。")
                else localized("使用 CPU 运行原版 FP32 模型。超分设备可在超分页单独设置。"))
            InferenceMemoryStatus(config.taggerGpu)
            HorizontalDivider()
            Toggle(localized("推理结束后卸载模型"), config.unloadModels, config::autoUnload)
            Hint(if (config.unloadModels) localized("每次反推或本地超分完成后释放模型，保留磁盘文件。")
                else localized("连续处理时复用模型。切换模型或内存紧张时自动释放。"))
        }
        ImageStorageSettings(vm)
        LanguagePicker(vm)
        Section {
            Heading(Icons.Rounded.Language, localized("连接与帮助"))
            OutlinedButton({ page = "network" }, Modifier.fillMaxWidth()) { Text(localized("网络与日志")) }
            OutlinedButton({ page = "accounts" }, Modifier.fillMaxWidth()) { Text(localized("官方账号与额度保护")) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton({ page = "guide" }, Modifier.weight(1f)) { Text(localized("重新查看引导")) }
                TextButton({ page = "help" }, Modifier.weight(1f)) { Text(localized("帮助与关于")) }
            }
        }
        Section {
            Heading(Icons.Rounded.FolderOpen, localized("生成图片保存位置"))
            Surface(shape = fieldShape, color = colors.surfaceContainerHigh) {
                Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Rounded.Folder, null, tint = colors.primary)
                    Text(if (folder.tree == null) localized("仅应用图库") else folder.name,
                        Modifier.weight(1f), fontWeight = FontWeight.Medium)
                }
            }
            if (folder.tree != null) Hint("今日目录  ${folder.name.trimEnd('/')}/${java.time.LocalDate.now()}/")
            Hint(localized("新生成的图片和自动超分结果按日期分文件夹保存。应用图库保留独立副本，已有图片不移动。"))
            if (folder.changing) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (folder.error.isNotEmpty()) Text(folder.error, color = colors.error)
            else if (!folder.granted) Text(localized("目录授权已失效，请重新选择。"), color = colors.error)
            if (pickerError) Text(localized("系统无法打开文件管理器。"), color = colors.error)
            if (vm.working) Hint(localized("当前任务结束后可更改保存位置。"))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilledTonalButton({
                    pickerError = runCatching { picker.launch(folder.tree) }.isFailure
                }, Modifier.weight(1f), enabled = editable) {
                    Text(if (folder.tree == null) localized("选择文件夹") else localized("更换文件夹"))
                }
                folder.tree?.let { tree ->
                    OutlinedButton({
                        pickerError = runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW)
                                .setDataAndType(treeRoot(tree), DocumentsContract.Document.MIME_TYPE_DIR)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                        }.isFailure
                    }, Modifier.weight(1f)) { Text(localized("打开目录")) }
                }
            }
            if (folder.tree != null) TextButton({ folder.choose(null) }, enabled = editable) {
                Text(localized("恢复为仅应用图库"))
            }
        }
    }
}
