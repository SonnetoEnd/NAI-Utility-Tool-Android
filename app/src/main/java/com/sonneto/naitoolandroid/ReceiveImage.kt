package com.sonneto.naitoolandroid

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat

internal fun sharedImage(intent: Intent?): Uri? {
    if (intent?.action != Intent.ACTION_SEND || intent.type?.startsWith("image/") != true) return null
    return runCatching {
        (IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            ?: intent.clipData?.takeIf { it.itemCount == 1 }?.getItemAt(0)?.uri)
            ?.takeIf { it.scheme == "content" && !it.authority.isNullOrBlank() }
    }.getOrNull()
}

@Composable internal fun ReceiveImage(vm: Studio, uri: Uri) {
    val close = { vm.incoming = null }
    val ready = vm.ready && !vm.importing && !vm.working
    Sheet(localized("选择图片用途"), close) {
        Hint(localized("选定后才读取这张图片，不会自动生成。"))
        if (!ready) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (ready) {
            ToolRow(Icons.Rounded.ImageSearch,localized("检视与导入提示词"),localized("生成参数 · 标签反推 · 元数据编辑")) {
                if (!vm.inspector.busy) {
                    close()
                    vm.inspector.open()
                    vm.inspector.select(uri)
                }
            }
            ToolRow(Icons.Rounded.AddPhotoAlternate,localized("添加为精确参考"),localized("使用当前模型的参考设置")) {
                close()
                vm.addReferences(listOf(uri))
            }
            ToolRow(Icons.Rounded.Brush,localized("发送到重绘"),localized("载入底图后编辑遮罩或整图降噪")) {
                if (!vm.redraw.busy) { close(); vm.redraw.open(uri) }
            }
            ToolRow(Icons.Rounded.Palette,localized("发送到后期"),localized("在本机编辑效果链")) {
                if (!vm.post.busy) { close(); vm.post.open(uri) }
            }
            ToolRow(Icons.Rounded.ZoomOutMap,localized("发送到超分"),localized("选择本地模型或官方超分")) {
                if (!vm.upscale.busy) { close(); vm.upscale.open(); vm.upscale.importUri(uri) }
            }
        }
        TextButton(close,Modifier.fillMaxWidth()) { Text(localized("取消")) }
    }
}

@Composable internal fun ChooseImage(vm: Studio, close: () -> Unit) {
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { close(); vm.incoming = uri }
    }
    ToolRow(Icons.Rounded.AddPhotoAlternate, localized("导入外部图片"), localized("选择用途，也可从其他应用分享图片到这里")) {
        runCatching { open.launch(arrayOf("image/*")) }.onFailure { vm.notices.trySend("无法打开系统文件管理器") }
    }
}
