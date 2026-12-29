@file:OptIn(ExperimentalMaterial3Api::class)

package com.sonneto.naitoolandroid

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage

import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextAlign
import java.util.Locale
import kotlin.math.roundToInt

@Composable fun Toggle(label: String, on: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { change(!on) }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontSize = 15.sp)
        Switch(on, change)
    }
}

@Composable fun Choice(label: String, value: String, items: List<String>, choose: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Surface(onClick = { open = true }, shape = fieldShape, color = colors.surfaceContainerHigh) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Hint(label)
                    Text(value, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                }
                Icon(Icons.Rounded.ExpandMore, null, tint = colors.onSurfaceVariant)
            }
        }
        DropdownMenu(open, { open = false }) {
            items.forEach {
                DropdownMenuItem(text = { Text(it, color = if (value == it) colors.primary else colors.onSurface) },
                    onClick = { choose(it); open = false },
                    trailingIcon = { if (value == it) Icon(Icons.Rounded.Check, null, tint = colors.primary) })
            }
        }
    }
}

@Composable fun Slide(label: String, value: Int, range: IntRange, divisor: Int = 1, step: Int = 1, change: (Int) -> Unit) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), fontSize = 15.sp)
            Text(when (divisor) {
                100 -> String.format(Locale.US, "%.2f", value / 100.0)
                10 -> (value / 10.0).toString()
                else -> value.toString()
            }, color = colors.primary, fontWeight = FontWeight.Bold)
        }
        Slider(value.toFloat(), { change((it / step).roundToInt() * step) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = if (range.last - range.first <= 50) (range.last - range.first) / step - 1 else 0)
    }
}

@Composable fun SizePresets(o: Options, update: (Options) -> Unit, close: () -> Unit) {
    Sheet(localized("尺寸预设"), { close() }) {
        sizes.forEach { (group, list) ->
            Text(group, fontWeight = FontWeight.SemiBold, color = colors.primary)
            list.forEach { (w, h) ->
                Surface({ update(o.copy(width = w, height = h)); close() },
                    color = if (w == o.width && h == o.height) colors.primaryContainer else colors.surfaceContainerHigh, shape = fieldShape) {
                    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) {
                            Box(Modifier.size((22f * w / maxOf(w,h)).dp,(22f * h / maxOf(w,h)).dp)
                                .border(1.5.dp, colors.primary, RoundedCornerShape(3.dp)))
                        }
                        Text("    $w × $h", Modifier.weight(1f))
                        if (w == o.width && h == o.height) Icon(Icons.Rounded.Check, null)
                    }
                }
            }
        }
    }
}

@Composable fun Dimensions(o: Options, update: (Options) -> Unit) {
    var dialog by rememberSaveable { mutableStateOf("") }
    Heading(Icons.Rounded.AspectRatio, localized("图片尺寸")) {
        TextButton({ dialog = "预设" }, contentPadding = PaddingValues(horizontal = 6.dp)) {
            Text(localized("预设"))
            Icon(Icons.Rounded.ExpandMore, null, Modifier.size(18.dp))
        }
    }
    val compact = LocalConfiguration.current.screenWidthDp < 355 || LocalConfiguration.current.fontScale > 1.15f
    Row(verticalAlignment = Alignment.CenterVertically) {
        @Composable fun RowScope.Side(label: String, n: Int, change: (Int) -> Unit) {
            Row(Modifier.weight(1f).clip(fieldShape).background(colors.surfaceContainerHigh),
                verticalAlignment = Alignment.CenterVertically) {
                IconButton({ change(n - 64) }, Modifier.size(if (compact) 31.dp else 40.dp), enabled = n > 64) { Icon(Icons.Rounded.Remove, label + "减少", Modifier.size(18.dp)) }
                Column(Modifier.weight(1f).clickable { dialog = label }.padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Hint(localized(label))
                    Text(n.toString(), fontWeight = FontWeight.SemiBold, fontSize = if (compact) 14.sp else 16.sp, maxLines = 1)
                }
                IconButton({ change(n + 64) }, Modifier.size(if (compact) 31.dp else 40.dp), enabled = n < 2048) { Icon(Icons.Rounded.Add, label + "增加", Modifier.size(18.dp)) }
            }
        }
        Side("宽", o.width) { update(o.copy(width = it)) }
        IconButton({ update(o.copy(width = o.height, height = o.width)) }, Modifier.size(42.dp)) {
            Icon(Icons.Rounded.SwapHoriz, localized("交换宽高"), tint = colors.primary)
        }
        Side("高", o.height) { update(o.copy(height = it)) }
    }
    if (o.width * o.height > 1048576) Hint(localized("当前像素超过 1,048,576，可能消耗额外点数。"))
    if (dialog == "预设") {
        SizePresets(o, update) { dialog = "" }
    } else if (dialog != "") {
        var text by rememberSaveable { mutableStateOf((if (dialog == "宽") o.width else o.height).toString()) }
        val result = snap(text.toIntOrNull() ?: 64)
        AlertDialog(onDismissRequest = { dialog = "" }, title = { Text("设置$dialog") },
            text = { OutlinedTextField(text, { if (it.length <= 4 && it.all(Char::isDigit)) text = it },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true,
                supportingText = { Text("64–2048，步长 64，将使用 $result px") }) },
            confirmButton = { TextButton({ update(if (dialog == "宽") o.copy(width = result) else o.copy(height = result)); dialog = "" },
                enabled = text.isNotEmpty()) { Text(localized("确定")) } }, dismissButton = { TextButton({ dialog = "" }) { Text(localized("取消")) } })
    }
}

@Composable fun Seed(o: Options, update: (Options) -> Unit) {
    fun adjust(by: Int) {
        val n = (o.seed.toBigIntegerOrNull() ?: 0.toBigInteger()) + by.toBigInteger()
        update(o.copy(seed = n.max(0.toBigInteger()).toString()))
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(o.seed, { if (it.all(Char::isDigit)) update(o.copy(seed = it)) }, Modifier.weight(1f),
            label = { Text(localized("种子 · 0 随机"), maxLines = 1) }, placeholder = { Text("0") }, singleLine = true,
            shape = fieldShape, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        IconButton({ adjust(-1) }, Modifier.size(40.dp)) { Icon(Icons.Rounded.Remove, localized("种子减一")) }
        IconButton({ adjust(1) }, Modifier.size(40.dp)) { Icon(Icons.Rounded.Add, localized("种子加一")) }
        IconButton({ update(o.copy(seed = randomSeed())) }, Modifier.size(40.dp)) { Icon(Icons.Rounded.Shuffle, localized("抽取随机种子"), tint = colors.primary) }
        IconButton({ update(o.copy(seed = "0")) }, Modifier.size(40.dp)) { Icon(Icons.Rounded.RestartAlt, localized("重置种子")) }
    }
}

@Composable fun Advanced(o: Options, update: (Options) -> Unit, close: () -> Unit, protection: Protection = Protection()) {
    Sheet(localized("高级参数"), close) {
        val maxSteps = if (protection.enabled && protection.steps) 28 else 50
        Slide(localized("步数"), o.steps, 1..maxSteps) { update(o.copy(steps = it)) }
        if (maxSteps == 28) Hint(localized("额度保护已将可选步数限制在 28 步以内。"))
        if (o.steps > 28) Hint(localized("超过 28 步可能额外扣点。"))
        Choice(localized("采样器"), o.sampler, o.samplers) { update(o.copy(sampler = it)) }
        Choice(localized("调度器"), o.schedule, schedules) { update(o.copy(schedule = it)) }
        Slide(localized("CFG 缩放"), o.scale, 0..100, 10) { update(o.copy(scale = it)) }
        Slide(localized("CFG 再缩放 · 0 关闭"), o.rescale, 0..100, 100, 2) { update(o.copy(rescale = it)) }
        Toggle(localized("添加质量词"), o.quality) { update(o.copy(quality = it)) }
        Choice(localized("添加负面质量词"), negativeModes[o.uc], negativeModes) { update(o.copy(uc = negativeModes.indexOf(it))) }
        if (o.v5) {
            Toggle(localized("允许透明背景"), o.transparent) { update(o.copy(transparent = it)) }
            Toggle(localized("直线 Alpha 遮罩"), o.straight) { update(o.copy(straight = it)) }
        }
        if (o.v3) Toggle("SMEA", o.sm) { update(o.copy(sm = it)) }
        Toggle(localized("多样化  (Variety+)"), o.variety) { update(o.copy(variety = it)) }
        HorizontalDivider()
        Dimensions(o, update)
        Seed(o, update)
        Button(close, Modifier.fillMaxWidth()) { Text(localized("完成")) }
    }
}
