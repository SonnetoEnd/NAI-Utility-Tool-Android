package com.sonneto.naitoolandroid

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal enum class Reuse {
    ALL, KEEP_SEED, SEED;
    fun apply(current: Options, saved: Options): Options = when (this) {
        ALL -> saved
        KEEP_SEED -> saved.copy(seed = current.seed)
        SEED -> current.copy(seed = saved.seed)
    }
}

@Composable internal fun ImageActions(vm: Studio, record: Record?, close: () -> Unit,
                                     returnToGeneration: () -> Unit,
                                     view: ((Record) -> Unit)? = null) {
    val context = LocalContext.current
    var exporting by rememberSaveable { mutableStateOf<String?>(null) }
    var stripped by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { response ->
        val target = response.data?.data
        val source = vm.viewable.find { it.image == exporting }
        if (target != null && source != null) vm.export(source, target, stripped)
        exporting = null
    }
    record ?: return
    val o = record.options
    var panel by remember(record) { mutableStateOf("menu") }

    fun use(mode: Reuse) {
        vm.update(mode.apply(vm.options, record.forReuse(vm.activeStyle != null)))
        vm.selected = record
        close()
        returnToGeneration()
        vm.notices.trySend(when (mode) {
            Reuse.ALL -> "已载入全部生成参数"
            Reuse.KEEP_SEED -> "已载入参数并保留当前种子"
            Reuse.SEED -> "已使用种子 ${o.seed}"
        })
    }
    fun save(clean: Boolean) {
        exporting = record.image
        stripped = clean
        close()
        runCatching {
            launcher.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = if (clean) "image/png" else record.mime
                val name = record.outputName()
                putExtra(Intent.EXTRA_TITLE, if (clean) name.substringBeforeLast('.') + "-clean.png" else name)
            })
        }.onFailure { vm.notices.trySend("无法打开系统文件选择器") }
    }
    fun send(copy: Boolean) {
        close()
        runCatching {
            val uri = FileProvider.getUriForFile(context, context.packageName + ".images", vm.library.image(record))
            val clip = ClipData.newUri(context.contentResolver, "NAI", uri)
            if (copy) {
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                vm.notices.trySend("已复制图片")
            } else {
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = record.mime
                    putExtra(Intent.EXTRA_STREAM, uri)
                    clipData = clip
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(intent, "分享图片"))
            }
        }.onFailure { vm.notices.trySend("无法复制或分享此图片") }
    }
    when (panel) {
        "delete" -> AlertDialog(close, title = { Text(localized("删除这张图片？")) },
            text = { Text(localized("将移除应用图库和历史记录中的图片。自定义目录和已导出的副本会保留。")) },
            dismissButton = { TextButton(close) { Text(localized("取消")) } },
            confirmButton = { TextButton({ vm.delete(record); close() }) { Text(localized("删除"), color = colors.error) } })
        "info" -> Sheet(localized("图片信息"), close) {
            Section {
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(o.model, fontWeight = FontWeight.Bold)
                        Text("尺寸  ${record.width} × ${record.height}  ·  种子  ${o.seed}")
                        record.enlargedBy?.let { Text("超分  $it  ·  原图  ${o.width} × ${o.height}") }
                        Text("${o.steps} 步  ·  CFG ${o.scale/10.0}  ·  CFG 再缩放 ${o.rescale/100.0}")
                        Text("${o.sampler}  ·  ${o.schedule}" + if (o.variety) "  ·  Variety+" else "")
                        Text("质量词  ${if (o.quality) "开启" else "关闭"}  ·  负面质量词  ${negativeModes.getOrNull(o.uc) ?: "—"}")
                        if (o.v5) Text("透明背景  ${if (o.transparent) "允许" else "关闭"}  ·  直线 Alpha 遮罩  ${if (o.straight) "开启" else "关闭"}")
                        Hint(localized("正面提示词"))
                        Text(o.positive.ifBlank { "—" })
                        Hint(localized("负面提示词"))
                        Text(o.negative.ifBlank { "—" })
                        o.roles.forEachIndexed { index, role ->
                            Hint("角色 ${index+1}" + if (role.custom) "  ·  位置 ${role.x}%, ${role.y}%" else "")
                            Text(role.positive.ifBlank { "—" })
                            if (role.negative.isNotBlank()) Text(role.negative)
                        }
                        if (o.refs.isNotEmpty()) Hint("精确参考图  ${o.refs.size} 张")
                    }
                }
            }
            OutlinedButton({ panel = "menu" }, Modifier.fillMaxWidth()) { Text(localized("返回图片操作")) }
        }
        else -> Sheet(localized("图片操作"), close) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AsyncImage(vm.library.image(record), null, Modifier.size(64.dp).clip(fieldShape), contentScale = ContentScale.Crop)
                Column(Modifier.weight(1f)) {
                    Text("${record.width} × ${record.height}", fontWeight = FontWeight.Bold)
                    Hint(Instant.ofEpochMilli(record.date).atZone(ZoneId.systemDefault())
                        .format(DateTimeFormatter.ofPattern("yyyy-MM-dd  HH:mm:ss")))
                }
                FavoriteButton(vm,record)
            }
            MenuGroup {
                if (view != null) MenuItem(Icons.Rounded.Fullscreen, localized("全屏浏览")) { close(); view(record) }
                MenuItem(Icons.Rounded.ImageSearch, localized("检视"), !vm.inspector.busy) {
                    close()
                    vm.inspector.open(vm.library.image(record))
                }
                MenuItem(Icons.Rounded.Info, localized("图片信息")) { panel = "info" }
                MenuItem(Icons.Rounded.Brush, localized("发送到重绘"), !vm.working) {
                    close()
                    vm.redraw.open(vm.library.image(record))
                }
                MenuItem(Icons.Rounded.AutoAwesome, localized("增强 · Enhance"), !vm.working) {
                    close()
                    vm.redraw.openEnhance(vm.library.image(record))
                }
                MenuItem(Icons.Rounded.Palette, localized("发送到后期"), !vm.post.busy) {
                    close()
                    vm.post.open(vm.library.image(record))
                }
                MenuItem(Icons.Rounded.ZoomOutMap, localized("发送到超分"), !vm.upscale.busy) {
                    close()
                    vm.upscale.open(vm.library.image(record))
                }
            }
            MenuGroup {
                MenuItem(Icons.Rounded.Tune,localized("使用全部参数")) { use(Reuse.ALL) }
                MenuItem(Icons.Rounded.Restore,localized("使用参数（保留当前种子）")) { use(Reuse.KEEP_SEED) }
                MenuItem(Icons.Rounded.Casino,localized("仅使用种子"), detail = o.seed) { use(Reuse.SEED) }
            }
            MenuGroup {
                MenuItem(Icons.Rounded.ContentCopy,localized("复制图片")) { send(true) }
                MenuItem(Icons.Rounded.Share,localized("分享图片")) { send(false) }
                MenuItem(Icons.Rounded.FileDownload,localized("另存为")) { save(false) }
                MenuItem(Icons.Rounded.Image,localized("另存为无元数据 PNG")) { save(true) }
                MenuItem(Icons.Rounded.DeleteOutline,localized("删除图片"), danger = true) { panel = "delete" }
            }
        }
    }
}
