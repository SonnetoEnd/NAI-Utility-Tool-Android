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

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager

import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.roundToLong

@Composable fun ToolsSheet(vm: Studio, close: () -> Unit, preview: () -> Unit, open: () -> Unit) {
    val context = LocalContext.current
    fun openSettings(intent: Intent) {
        runCatching { context.startActivity(intent) }.onFailure { vm.notices.trySend("请在系统设置中打开本应用的详情") }
    }
    Sheet("工具", close) {
        Surface(onClick = open, shape = shape, color = colors.surfaceContainer) {
            Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Surface(shape = fieldShape, color = colors.primaryContainer) {
                    Icon(Icons.Rounded.Repeat, null, Modifier.padding(12.dp))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("自动化", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                    Hint("生成 · ${vm.automation.delayText} · ${vm.automation.countText}")
                }
                Icon(Icons.Rounded.ChevronRight, null)
            }
        }
        Surface(onClick = { close(); vm.inspector.open() }, shape = shape, color = colors.surfaceContainer) {
            Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Surface(shape = fieldShape, color = colors.tertiaryContainer) {
                    Icon(Icons.Rounded.ImageSearch, null, Modifier.padding(12.dp))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("检视", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                    Hint("NovelAI 参数导入 · 标签反推")
                }
                Icon(Icons.Rounded.ChevronRight, null)
            }
        }
        Surface(onClick = { close(); vm.upscale.open() }, shape = shape, color = colors.surfaceContainer) {
            Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Surface(shape = fieldShape, color = colors.secondaryContainer) {
                    Icon(Icons.Rounded.ZoomOutMap, null, Modifier.padding(12.dp))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("超分", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                    Hint("本地模型 · NovelAI 2×")
                }
                Icon(Icons.Rounded.ChevronRight, null)
            }
        }
        Section {
            Heading(Icons.Rounded.Notifications, "后台生成")
            Hint("单张和自动化都支持息屏运行。开启通知可查看进度。如果息屏后中断，请在应用详情中将省电策略设为无限制。")
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilledTonalButton({
                    openSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                }, Modifier.weight(1f)) { Text("通知设置") }
                OutlinedButton({
                    openSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName)))
                }, Modifier.weight(1f)) { Text("应用详情") }
            }
        }
        Section {
            Heading(Icons.Rounded.Bedtime, "伪息屏")
            Hint(when {
                vm.preferences.rootPanel -> "当前使用 Root 关闭面板，按音量上键恢复。"
                vm.preferences.shadeGuard -> "低亮度信息屏 · Root 防下拉。双击屏幕或按音量上键退出。"
                else -> "低亮度信息屏 · 双击屏幕或按音量上键退出。"
            })
            Hint("可在「设置 → 伪息屏方式」更改。试用不会发起生成请求，设备仍处于解锁状态。")
            OutlinedButton(preview, Modifier.fillMaxWidth()) { Text("试用 5 秒") }
        }
    }
}

private fun seconds(ms: Long) = String.format(Locale.US, "%.1f", ms / 1000.0)

@Composable private fun NumberSetting(label: String, value: String, step: Double, min: Double, max: Double,
                                      change: (String) -> Unit) {
    val decimal = step < 1
    val n = value.toDoubleOrNull()
    val valid = n != null && n in min..max
    fun adjust(direction: Int) {
        val target = ((n ?: min) + step * direction).coerceIn(min,max)
        change(if (decimal) seconds((target * 1000).roundToLong()) else target.toInt().toString())
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        OutlinedTextField(value, { raw ->
            val text = raw.replace(',', '.')
            if (text.length <= 8 && (text.all(Char::isDigit) ||
                    decimal && text.count { it == '.' } == 1 && text.substringAfter('.').length <= 1 &&
                    text.replace(".", "").all(Char::isDigit) ||
                    min < 0 && text.startsWith("-") && text.drop(1).all(Char::isDigit))) change(text)
        }, Modifier.weight(1f), singleLine = true, shape = fieldShape, isError = !valid,
            label = { Text(label, maxLines = 1) },
            keyboardOptions = KeyboardOptions(keyboardType = if (decimal) KeyboardType.Decimal else KeyboardType.Number))
        FilledTonalIconButton({ adjust(-1) }, enabled = !valid || n!! > min) {
            Icon(Icons.Rounded.Remove, "减少$label", Modifier.size(19.dp))
        }
        FilledTonalIconButton({ adjust(1) }, enabled = !valid || n!! < max) {
            Icon(Icons.Rounded.Add, "增加$label", Modifier.size(19.dp))
        }
    }
}

@Composable fun AutomationSheet(vm: Studio, close: () -> Unit) {
    val base = vm.automation
    var low by rememberSaveable { mutableStateOf(seconds(base.minMs)) }
    var high by rememberSaveable { mutableStateOf(seconds(base.maxMs)) }
    var limit by rememberSaveable { mutableStateOf(base.limit.toString()) }
    var enlarge by rememberSaveable { mutableStateOf(base.upscale) }
    var fast by rememberSaveable { mutableStateOf(base.fastUpscale) }
    var factor by rememberSaveable { mutableIntStateOf(base.upscaleTenths) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var confirming by rememberSaveable { mutableStateOf(false) }
    val codes = defaultRetries.keys.toList()
    var values by rememberSaveable { mutableStateOf(codes.map { (base.retries[it] ?: defaultRetries.getValue(it)).toString() }) }
    val retries = codes.mapIndexed { i, code -> code to (values[i].toIntOrNull() ?: -2) }.toMap()
    val settings = AutomationSettings(
        low.toDoubleOrNull()?.times(1000)?.roundToLong() ?: -1,
        high.toDoubleOrNull()?.times(1000)?.roundToLong() ?: -1,
        limit.toIntOrNull() ?: -1, retries, enlarge, fast, factor)
    val invalid = runCatching { settings.validate() }.exceptionOrNull()?.message
    val o = vm.options
    val blocked = when {
        vm.accounts.isEmpty() -> "接入 API 后即可运行。可以先保存设置。"
        o.positive.isBlank() && vm.activeStyle?.let { !vm.settingsFor(it).negative } != true ->
            "请先在生成页填写正面提示词。"
        vm.importing -> "正在导入参考图。"
        enlarge && sizeLimit(SrSize(o.width,o.height),SrSize(o.width,o.height).scaled(factor),false) != null ->
            "超分结果过大，请降低倍率或缩小生成尺寸。"
        else -> runCatching { o.validate(); vm.protection.check(o) }.exceptionOrNull()?.message
    }
    val focus = LocalFocusManager.current
    val enabled = invalid == null && blocked == null && !vm.working && !vm.checking && vm.ready
    Sheet("自动化", close) {
        vm.styleSummary?.let { Hint("持续抽卡 · $it") }
        Heading(Icons.Rounded.AutoAwesome, "生成") {
            TextButton({
                val defaults = AutomationSettings()
                low = seconds(defaults.minMs)
                high = seconds(defaults.maxMs)
                limit = defaults.limit.toString()
                enlarge = false
                fast = false
                factor = defaults.upscaleTenths
                values = codes.map { defaults.retries.getValue(it).toString() }
            }) { Text("恢复默认") }
        }
        Section {
            Heading(Icons.Rounded.Timer, "请求间隔")
            Hint("首张立即生成。之后每次请求结束，在指定范围内随机等待。两值相同即为固定间隔。")
            NumberSetting("最小间隔（秒）", low, .5, .5, 3600.0) { low = it }
            NumberSetting("最大间隔（秒）", high, .5, .5, 3600.0) { high = it }
        }
        Section {
            Heading(Icons.Rounded.Numbers, "运行限制")
            NumberSetting("请求次数", limit, 1.0, 0.0, 100000.0) { limit = it }
            Hint("0 表示不限次数，最多可设 100,000 次。失败和重试也计入次数。")
        }
        Surface(shape = shape, color = colors.surfaceContainer) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.heightIn(min = 50.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.SyncProblem, null, tint = colors.primary, modifier = Modifier.size(20.dp))
                    Text("  错误处理", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                    Hint("连续重试上限")
                    Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
                }
                if (expanded) {
                    Hint("按相同 HTTP 状态码连续计数。0 为立即停止，−1 为不限重试。成功或状态码改变时重新计数。")
                    codes.forEachIndexed { i, code ->
                        NumberSetting("HTTP $code", values[i], 1.0, -1.0, 100000.0) { value ->
                            values = values.toMutableList().apply { set(i, value) }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                }
            }
        }
        Section {
            Toggle("生成后自动超分", enlarge) { enlarge = it }
            if (enlarge) {
                Choice("本地模型", if (fast) "AnimeVideo v3" else "Anime6B", listOf("Anime6B", "AnimeVideo v3")) {
                    fast = it == "AnimeVideo v3"
                }
                Text("倍率 ${factor/10.0}×  ·  ${SrSize(o.width,o.height).scaled(factor)}")
                Slider(factor.toFloat(), { factor = it.roundToLong().toInt() }, valueRange = 10f..40f, steps = 29)
                Hint("仅使用本机推理。历史记录分别保留原图和超分图，会增加耗时和存储占用。")
            }
        }
        if (invalid != null) Text(invalid, color = colors.error, fontSize = 14.sp)
        else if (blocked != null) Hint(blocked)
        else Hint("${o.width} × ${o.height}  ·  ${o.steps} 步  ·  每次预计 ${vm.quota.cost.pretty()} Anlas")
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton({
                vm.saveAutomation(settings)
                vm.notices.trySend("自动化设置已保存")
                close()
            }, Modifier.weight(1f).heightIn(min = 48.dp), enabled = invalid == null) { Text("保存设置") }
            Button({ focus.clearFocus(); confirming = true }, Modifier.weight(1.25f).heightIn(min = 48.dp),
                enabled = enabled) {
                Icon(Icons.Rounded.PlayArrow, null)
                Text("运行")
            }
        }
    }

    if (confirming) {
        val cost = vm.quota.cost
        val estimate = when {
            cost == null -> "当前点数消耗未知。"
            settings.limit == 0 -> "每次预计消耗 $cost Anlas，累计消耗没有上限。"
            else -> "按当前参数预计消耗 ${(cost.toLong() * settings.limit).pretty()} Anlas。"
        }
        AlertDialog(onDismissRequest = { confirming = false }, title = { Text("开始自动生成？") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("${settings.countText} · 间隔 ${settings.delayText}", fontWeight = FontWeight.SemiBold)
                if (enlarge) Text("自动超分 · " + (if (fast) "AnimeVideo v3" else "Anime6B") + " · ${factor/10.0}×")
                Text(estimate + if (o.v5) "V5 额度另计。" else "")
                if (settings.limit == 0) Text("将持续请求，直到手动停止或遇到停止条件。", color = colors.error)
                if (o.resolvedSeedIsFixed()) Text("使用固定种子，参数相同时可能重复出图。")
                Hint("每轮读取生成页当前参数。切到后台或息屏后会继续运行。进程被系统终止后不会自动恢复。")
            } },
            confirmButton = { TextButton({
                confirming = false
                vm.startAutomation(settings)
                close()
            }, enabled = enabled) { Text("开始生成") } },
            dismissButton = { TextButton({ confirming = false }) { Text("取消") } })
    }
}

private fun Options.resolvedSeedIsFixed() = seed.any { it != '0' }

@Composable fun AutomationBar(progress: AutoProgress, stop: () -> Unit) {
    val deadline = progress.waitUntil
    var left by remember(deadline) { mutableLongStateOf(0L) }
    LaunchedEffect(deadline) {
        if (deadline != null) {
            do {
                left = (deadline - System.nanoTime() / 1_000_000).coerceAtLeast(0)
                if (left > 0) delay(100)
            } while (left > 0)
        }
    }
    Column(Modifier.widthIn(max = 680.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(when {
                    progress.stopping -> "正在停止 · 等待当前请求结束"
                    progress.upscaling != null -> "超分 · " + progress.upscaling
                    deadline != null -> (progress.retryStatus?.let { "HTTP $it · " } ?: "") + "${seconds(left)} 秒后继续"
                    else -> "自动生成 · 第 ${progress.completed + 1} 次"
                }, color = colors.primary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Hint("成功 ${progress.success} 张 · 失败 ${progress.completed - progress.success} 次")
            }
            Button(stop, enabled = !progress.stopping, shape = fieldShape,
                colors = ButtonDefaults.buttonColors(containerColor = colors.errorContainer, contentColor = colors.onErrorContainer),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
                Icon(Icons.Rounded.Stop, null, Modifier.size(18.dp))
                Text(if (progress.stopping) "停止中" else progress.remaining?.let { "停止 · 剩余 $it" } ?: "停止 · 不限")
            }
        }
        if (progress.limit > 0) LinearProgressIndicator(progress = { progress.completed.toFloat() / progress.limit },
            modifier = Modifier.fillMaxWidth())
    }
}
