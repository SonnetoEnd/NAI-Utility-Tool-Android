package com.sonneto.naitoolandroid

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import kotlinx.coroutines.*
import java.io.File

@Composable internal fun InspectZoom(image: Inspected, close: () -> Unit) {
    Dialog(close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        var scale by remember { mutableFloatStateOf(1f) }
        var shift by remember { mutableStateOf(Offset.Zero) }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            AsyncImage(image.file,localized("检视大图"),Modifier.fillMaxSize().pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f,12f)
                    val w = size.width * (scale - 1) / 2
                    val h = size.height * (scale - 1) / 2
                    shift = Offset((shift.x + pan.x).coerceIn(-w,w),(shift.y + pan.y).coerceIn(-h,h))
                }
            }.graphicsLayer(scaleX = scale, scaleY = scale, translationX = shift.x, translationY = shift.y))
            IconButton(close, Modifier.align(Alignment.TopEnd).statusBarsPadding()) {
                Icon(Icons.Rounded.Close, localized("关闭大图"), tint = Color.White)
            }
        }
    }
}

@Composable internal fun InspectExtras(vm: Studio, image: Inspected) {
    var open by remember(image) { mutableStateOf(false) }
    val state = vm.inspector
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({ open = true }, Modifier.weight(1f),enabled = !state.busy) { Text(localized("编辑及另存")) }
        OutlinedButton({ state.visible = false; vm.redraw.open(image.file) }, Modifier.weight(1f),
            enabled = !state.busy && !vm.working) { Text(localized("发送到重绘")) }
    }
    if (image.webUi != null && image.info == null) {
        Hint(localized("未能完整识别 parameters，以下是原始文本。"))
        SelectionContainer { Text(image.webUi.take(16000)) }
    }
    if (!open) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var action by remember(image) { mutableStateOf(if (image.png && image.comment != null) ImageEdit.RAW else ImageEdit.CLEAN) }
    var value by remember(image) { mutableStateOf(image.comment ?: "{}") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var prepared by remember { mutableStateOf<File?>(null) }
    DisposableEffect(image) { onDispose { prepared?.delete() } }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        val result = prepared
        if (uri != null && result != null) {
            busy = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        requireNotNull(context.contentResolver.openOutputStream(uri, "w")).use { out ->
                            result.inputStream().use { it.copyTo(out) }
                        }
                    }
                    message = "已另存 PNG"
                } catch (_: Exception) { message = "保存失败，请检查存储权限" }
                finally { busy = false }
            }
        }
    }
    fun prepare() {
        busy = true
        message = ""
        scope.launch {
            val file = File.createTempFile("edited-", ".png", context.cacheDir)
            try {
                withContext(Dispatchers.Default) {
                    file.outputStream().buffered().use { exportEdit(image, action, value, it) }
                }
                prepared?.delete()
                prepared = file
                message = "预览已更新，原图保持不变。"
            } catch (_: OutOfMemoryError) { message = "内存不足，请使用较小的图片" }
            catch (_: StackOverflowError) { message = "JSON 嵌套层级过深" }
            catch (_: Exception) { message = "处理失败，请检查图片或 JSON 格式" }
            finally { if (prepared != file) file.delete(); busy = false }
        }
    }
    Sheet(localized("编辑及另存"), { if (!busy) open = false }) {
        Section {
            if (!busy) Choice(localized("操作"), action.title, ImageEdit.entries.filter { image.png || it != ImageEdit.RAW }.map { it.title }) {
                action = ImageEdit.entries.first { a -> a.title == it }
                prepared?.delete()
                prepared = null
                message = ""
            }
            if (action == ImageEdit.RAW) {
                Hint(localized("写入 PNG 的 Comment 字段，保留其他数据。修改图片中的文本不会更改图库记录。"))
                OutlinedTextField(value, { value = it; prepared?.delete(); prepared = null; message = "" },
                    Modifier.fillMaxWidth(), minLines = 5, maxLines = 11, enabled = !busy, label = { Text("JSON") })
            } else if (action == ImageEdit.CLEAN) Hint(localized("去除图片文本、EXIF 和透明通道中隐藏的生成参数。"))
            else Hint(localized("按 PC 版的像素顺序混淆或还原。请保存为无损 PNG，缩放或有损压缩会破坏还原效果。"))
            prepared?.let { AsyncImage(it, localized("另存预览"), Modifier.fillMaxWidth().height(205.dp)) }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (message.isNotEmpty()) Hint(message)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ prepare() }, Modifier.weight(1f),enabled = !busy) { Text(localized("应用并预览")) }
                Button({ runCatching { save.launch("NAI-${action.name.lowercase()}.png") }.onFailure {
                    message = "未找到文件管理器"
                } }, Modifier.weight(1f), enabled = !busy && prepared != null) { Text(localized("另存为 PNG")) }
            }
        }
    }
}
