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
import androidx.compose.runtime.saveable.Saver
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
    Sheet(localized("工具"), close) {
        Surface(onClick = open, shape = shape, color = colors.surfaceContainer) {
            Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Surface(shape = fieldShape, color = colors.primaryContainer) {
                    Icon(Icons.Rounded.Repeat, null, Modifier.padding(12.dp))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(localized("自动化"), fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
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
                    Text(localized("检视"), fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                    Hint(localized("NovelAI 参数导入 · 标签反推"))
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
                    Text(localized("超分"), fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                    Hint(localized("本地模型 · NovelAI 2×"))
                }
                Icon(Icons.Rounded.ChevronRight, null)
            }
        }
        ExtraTools(vm, close)
        Section {
            Heading(Icons.Rounded.Notifications, localized("后台生成"))
            Hint(localized("单张和自动化都支持息屏运行。开启通知可查看进度。如果息屏后中断，请在应用详情中将省电策略设为无限制。"))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilledTonalButton({
                    openSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                }, Modifier.weight(1f)) { Text(localized("通知设置")) }
                OutlinedButton({
                    openSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName)))
                }, Modifier.weight(1f)) { Text(localized("应用详情")) }
            }
        }
        Section {
            Heading(Icons.Rounded.Bedtime, localized("伪息屏"))
            Hint(when {
                vm.preferences.rootPanel -> localized("当前使用 Root 关闭面板，按音量上键恢复。")
                vm.preferences.shadeGuard -> localized("低亮度信息屏 · Root 防下拉。双击屏幕或按音量上键退出。")
                else -> localized("低亮度信息屏 · 双击屏幕或按音量上键退出。")
            })
            Hint(localized("可在「设置 → 伪息屏方式」更改。试用不会发起生成请求，设备仍处于解锁状态。"))
            OutlinedButton(preview, Modifier.fillMaxWidth()) { Text(localized("试用 5 秒")) }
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

private val automationSaver = Saver<AutomationSettings, String>(
    save = { json.toJson(it) },
    restore = { runCatching { json.fromJson(it, AutomationSettings::class.java) }.getOrNull() }
)

private fun IntRange.estimate(count: Int = 1): String {
    val low = (first.toLong() * count).pretty()
    return if (first == last) low else "$low–${(last.toLong() * count).pretty()}"
}

@Composable fun AutomationSheet(vm: Studio, close: () -> Unit) {
    var base by rememberSaveable(stateSaver = automationSaver) { mutableStateOf(vm.automation) }
    var page by rememberSaveable { mutableStateOf("") }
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
    fun restore(value: AutomationSettings) {
        base = value
        low = seconds(value.minMs)
        high = seconds(value.maxMs)
        limit = value.limit.toString()
        enlarge = value.upscale
        fast = value.fastUpscale
        factor = value.upscaleTenths
        values = codes.map { (value.retries[it] ?: defaultRetries.getValue(it)).toString() }
        page = ""
    }
    val settings = base.copy(
        minMs = low.toDoubleOrNull()?.times(1000)?.roundToLong() ?: -1,
        maxMs = high.toDoubleOrNull()?.times(1000)?.roundToLong() ?: -1,
        limit = limit.toIntOrNull() ?: -1, retries = retries,
        upscale = enlarge, fastUpscale = fast, upscaleTenths = factor)
    val invalid = runCatching { settings.validate() }.exceptionOrNull()?.message
    val o = vm.options
    val style = settings.styleOverride
    var tags by remember(vm) { mutableStateOf<List<StyleTag>?>(null) }
    LaunchedEffect(style != null) {
        if (style != null && tags == null) tags = try { vm.loadStyles() }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { emptyList() }
    }
    val deck = tags
    val choices = vm.shortcuts.count { it.text.isNotBlank() }
    val candidates = remember(settings, o, vm.protection) { runCatching { settings.checkCandidates(o, vm.protection) } }
    val available = candidates.getOrNull().orEmpty()
    val costs = available.automationCosts(if (vm.network.custom) emptyList() else vm.accounts)?.let { range ->
        val extra = vm.vibes.estimate(o, settings.randomVibe)
        (range.first + extra)..(range.last + extra)
    }
    val sizeText = if (available.size > 1) "${available.size} 种尺寸"
        else available.firstOrNull()?.let { "${it.width} × ${it.height}" }.orEmpty()
    val problem = when {
        settings.postPreset.isNotBlank() && settings.postPreset !in vm.post.presets -> "后期预设已删除，请重新选择。"
        style != null && deck == null -> "正在读取风格牌库…"
        style != null && deck?.eligible(style.minimum) == 0 -> "无可用风格词，请降低最低出现次数。"
        else -> candidates.exceptionOrNull()?.message
    }
    val blocked = when {
        problem != null -> problem
        !vm.hasGenerationKey -> "接入 API 后即可运行。可以先保存设置。"
        o.positive.isBlank() && o.stylePrompt.isBlank() && !(settings.randomPrompt && choices > 0) &&
            style == null && vm.activeStyle?.let { !vm.settingsFor(it).negative } != true ->
            "请先在生成页填写正面提示词。"
        vm.importing -> "正在导入参考图。"
        else -> null
    }
    val focus = LocalFocusManager.current
    val enabled = invalid == null && blocked == null && !vm.working && !vm.checking && vm.ready
    Sheet(localized("自动化"), close) {
        Heading(Icons.Rounded.AutoAwesome, localized("生成")) {
            TextButton({ focus.clearFocus(); page = "presets" }) { Text(localized("预设")) }
            TextButton({ restore(AutomationSettings()) }) { Text(localized("恢复默认")) }
        }
        if (base.presetName.isNotEmpty()) Hint("当前预设 · ${base.presetName}")
        if (style == null) vm.styleSummary?.let { Hint("持续抽卡 · $it") }
        Section {
            Heading(Icons.Rounded.Timer, localized("请求间隔"))
            Hint(localized("首张立即生成，之后在两次请求间随机等待。"))
            NumberSetting(localized("最小间隔（秒）"), low, .5, .5, 3600.0) { low = it }
            NumberSetting(localized("最大间隔（秒）"), high, .5, .5, 3600.0) { high = it }
        }
        Section {
            Heading(Icons.Rounded.Numbers, localized("运行限制"))
            NumberSetting(localized("请求次数"), limit, 1.0, 0.0, 100000.0) { limit = it }
            Hint(localized("0 为不限次数，失败和重试也计入次数。"))
        }
        Surface(onClick = { focus.clearFocus(); page = "random" }, shape = shape, color = colors.surfaceContainer) {
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.Shuffle, null, tint = colors.primary, modifier = Modifier.size(20.dp))
                Text(localized("随机化"), fontWeight = FontWeight.SemiBold)
                Text(settings.randomSummary(choices), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                Icon(Icons.Rounded.ChevronRight, null)
            }
        }
        Surface(shape = shape, color = colors.surfaceContainer) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.heightIn(min = 50.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.SyncProblem, null, tint = colors.primary, modifier = Modifier.size(20.dp))
                    Text(localized("  错误处理"), Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                    Hint(localized("连续重试上限"))
                    Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
                }
                if (expanded) {
                    Hint(localized("按相同 HTTP 状态码连续计数。0 为立即停止，−1 为不限重试。成功或状态码改变时重新计数。"))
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
            val choices = listOf("不处理") + vm.post.presets
            Choice(localized("生成后自动后期"), base.postPreset.ifBlank { choices.first() }, choices) {
                base = base.copy(postPreset = if (it == choices.first()) "" else it)
            }
            Hint(if (vm.post.presets.isEmpty()) localized("在后期工作区保存效果预设后即可选择。") else localized("先超分再应用后期预设，保留原图。"))
            Toggle(localized("生成后自动超分"), enlarge) { enlarge = it }
            if (enlarge) {
                Choice(localized("本地模型"), if (fast) "AnimeVideo v3" else "Anime6B", listOf("Anime6B", "AnimeVideo v3")) {
                    fast = it == "AnimeVideo v3"
                }
                val largest = available.maxByOrNull { it.width * it.height }
                val target = largest?.let { SrSize(it.width, it.height).scaled(factor) }
                Text("倍率 ${factor/10.0}×" + if (target != null) "  ·  " +
                    (if (available.size > 1) "最大 " else "") + target else "")
                Slider(factor.toFloat(), { factor = it.roundToLong().toInt() }, valueRange = 10f..40f, steps = 29)
                Hint(localized("仅使用本机推理。历史记录分别保留原图和超分图，会增加耗时和存储占用。"))
            }
        }
        if (invalid != null) Text(invalid, color = colors.error, fontSize = 14.sp)
        else if (blocked != null) Hint(blocked)
        else Hint("$sizeText  ·  ${o.steps} 步  ·  每次预计 ${costs?.estimate() ?: "—"} Anlas")
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton({
                vm.saveAutomation(settings)
                vm.notices.trySend("自动化设置已保存")
                close()
            }, Modifier.weight(1f).heightIn(min = 48.dp), enabled = invalid == null) { Text(localized("保存设置")) }
            Button({ focus.clearFocus(); confirming = true }, Modifier.weight(1.25f).heightIn(min = 48.dp),
                enabled = enabled) {
                Icon(Icons.Rounded.PlayArrow, null)
                Text(localized("运行"))
            }
        }
    }

    if (page == "presets") AutomationPresetSheet(settings, invalid == null, ::restore,
        onDeleted = { if (it == base.presetName) base = base.copy(presetName = "") },
        close = { page = "" })
    if (page == "random") AutomationRandomSheet(vm, settings, deck, problem,
        update = { base = it }, close = { page = "" })
    if (confirming) {
        val estimate = when {
            costs == null -> "当前点数消耗未知。"
            settings.limit == 0 -> "每次预计消耗 ${costs.estimate()} Anlas，累计消耗没有上限。"
            else -> "按当前参数预计消耗 ${costs.estimate(settings.limit)} Anlas。"
        }
        AlertDialog(onDismissRequest = { confirming = false }, title = { Text(localized("开始自动生成？")) },
            text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("${settings.countText} · 间隔 ${settings.delayText}", fontWeight = FontWeight.SemiBold)
                Text("$sizeText · ${o.steps} 步 · ${o.model.removePrefix("nai-diffusion-")}")
                if (settings.randomPrompt) Text(if (choices > 0) "每次随机使用一条快捷提示词替换正面，共 $choices 条。"
                    else localized("无可用快捷提示词，将沿用生成页正面。"))
                if (style != null) Text("独立风格词 · 每次抽取 ${style.count} 个 · 最低出现 ${style.minimum} 次" +
                    if (style.weighted) " · 随机权重" else "")
                else vm.styleSummary?.let { Text("持续抽卡 · $it") }
                if (settings.postPreset.isNotBlank()) Text("后期 · ${settings.postPreset}")
                if (settings.randomVibe) Text("随机氛围 · 已启用 ${vm.vibes.activeCount} 份")
                if (vm.network.custom) Text("自定义生图服务 · ${vm.network.base}", color = colors.error)
                if (enlarge) Text("自动超分 · " + (if (fast) "AnimeVideo v3" else "Anime6B") + " · ${factor/10.0}×")
                Text(estimate + if (o.v5) "V5 额度另计。" else "")
                if (settings.limit == 0) Text(localized("将持续请求，直到手动停止或遇到停止条件。"), color = colors.error)
                if (o.resolvedSeedIsFixed()) Text(localized("使用固定种子，参数相同时可能重复出图。"))
                Hint(localized("每轮读取生成页当前参数。切到后台或息屏后会继续运行。进程被系统终止后不会自动恢复。"))
            } },
            confirmButton = { TextButton({
                confirming = false
                vm.startAutomation(settings)
                close()
            }, enabled = enabled) { Text(localized("开始生成")) } },
            dismissButton = { TextButton({ confirming = false }) { Text(localized("取消")) } })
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
                    progress.stopping -> localized("正在停止 · 等待当前请求结束")
                    progress.upscaling != null -> progress.upscaling
                    deadline != null -> (progress.retryStatus?.let { "HTTP $it · " } ?: "") + "${seconds(left)} 秒后继续"
                    else -> "自动生成 · 第 ${progress.completed + 1} 次"
                }, color = colors.primary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Hint("成功 ${progress.success} 张 · 失败 ${progress.completed - progress.success} 次")
            }
            Button(stop, enabled = !progress.stopping, shape = fieldShape,
                colors = ButtonDefaults.buttonColors(containerColor = colors.errorContainer, contentColor = colors.onErrorContainer),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
                Icon(Icons.Rounded.Stop, null, Modifier.size(18.dp))
                Text(if (progress.stopping) localized("停止中") else progress.remaining?.let { "停止 · 剩余 $it" } ?: "停止 · 不限")
            }
        }
        if (progress.limit > 0) LinearProgressIndicator(progress = { progress.completed.toFloat() / progress.limit },
            modifier = Modifier.fillMaxWidth())
    }
}
