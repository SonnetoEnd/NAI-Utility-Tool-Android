package com.sonneto.naitoolandroid

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable internal fun OnnxChoice(model: ExternalOnnx, editable: Boolean) {
    var failed by remember { mutableStateOf(false) }
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) model.browse(uri)
    }
    PairControl(if (model.tagger) "PixAI v0.9" else localized("内置模型"), localized("自定义 ONNX"), model.enabled) {
        if (editable && !model.busy) model.enable(it)
    }
    if (!model.enabled) return
    Hint(if (model.tagger) localized("支持 WD14 的 NHWC 输入和 PixAI 式 NCHW 输入。请把 selected_tags.csv 放在模型所在目录或它的上级目录。")
        else localized("支持 RGB、0–1 范围的 NCHW 模型，原生倍率 1–4×。自动分块并处理透明度，目标倍率高于原生倍率时可分两次放大。"))
    Hint(localized("仅选择可信的本地单文件模型，最大 2 GB。使用 ONNX Runtime CPU · FP32，首次推理时检查输入输出。"))
    if (model.ready) Text("当前模型  ${model.name}")
    if (model.busy) {
        LinearProgressIndicator(progress = { model.progress }, modifier = Modifier.fillMaxWidth())
        TextButton(model::cancel) { Text(localized("取消校验")) }
    } else {
        OutlinedButton({
            failed = runCatching { choose.launch(model.tree) }.isFailure
        }, Modifier.fillMaxWidth(), enabled = editable) { Text(localized("选择 ONNX 模型目录")) }
    }
    if (model.status.isNotBlank()) Hint(model.status)
    if (model.error.isNotBlank()) Text(model.error, color = colors.error)
    if (failed) Text(localized("系统文件选择器不可用"), color = colors.error)
    if (model.candidates.isNotEmpty() && !model.busy) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 220.dp)) {
            items(model.candidates) { candidate ->
                TextButton({ model.choose(candidate) }, enabled = editable, modifier = Modifier.fillMaxWidth()) {
                    Text(candidate.name)
                }
            }
        }
        TextButton(model::dropPending) { Text(localized("取消选择")) }
    }
}
