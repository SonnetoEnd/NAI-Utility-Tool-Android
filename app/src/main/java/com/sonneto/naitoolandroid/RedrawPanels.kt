package com.sonneto.naitoolandroid

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun RedrawCanvasSheet(
    state: RedrawState, doc: RedrawFrame, view: RedrawViewport, export: (Boolean) -> Unit, close: () -> Unit
) {
    val target = doc.size
    var w by rememberSaveable(target) { mutableIntStateOf(target.width) }
    var h by rememberSaveable(target) { mutableIntStateOf(target.height) }
    Sheet(localized("画布与底图"), close) {
        Hint("底图 ${doc.originalSize} · 偏移 ${doc.x}, ${doc.y} px。拖动底图可以选择要处理的区域。")
        Section {
            Dimensions(Options(width = w, height = h)) { w = it.width; h = it.height }
            val ratios = canvasPresets.map(::automationSize)
            Choice(localized("常用画布"), SrSize(w, h).toString(), ratios.map { it.toString() }) { key ->
                val value = ratios.first { it.toString() == key }
                w = value.width
                h = value.height
            }
            Button({ state.commit(doc.resize(SrSize(w, h))); close() }, Modifier.fillMaxWidth(),
                enabled = w != target.width || h != target.height) { Text(localized("应用画布尺寸")) }
            Hint(localized("调整画布会同步平移遮罩，超出范围的遮罩会被裁掉。底图保持原比例。"))
        }
        Section {
            Heading(Icons.Rounded.Crop, localized("底图位置"))
            Toggle(localized("锁定底图"), state.imageLocked) {
                state.imageLocked = it
                if (it && state.tool == RedrawTool.MOVE_IMAGE) state.tool = RedrawTool.PAN
            }
            Toggle(localized("移动时锁定水平或垂直方向"), state.axisLock) { state.axisLock = it }
            if (!state.imageLocked) {
                val positions = listOf("左上", "上", "右上", "左", "居中", "右", "左下", "下", "右下")
                repeat(3) { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        repeat(3) { column ->
                            OutlinedButton({
                                state.commit(doc.copy(x = (target.width - doc.image.width) * column / 2,
                                    y = (target.height - doc.image.height) * row / 2))
                            }, Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp)) {
                                Text(positions[row * 3 + column])
                            }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton({ state.fitImage(); close() }, Modifier.weight(1f)) { Text(localized("适配底图")) }
                    FilledTonalButton({
                        state.commit(doc.resize(importCanvasSize(doc.originalSize, false), trim = true))
                        close()
                    }, Modifier.weight(1f)) { Text(localized("修剪画布")) }
                }
                Hint(localized("适配会等比缩放底图。修剪按底图边界重设画布，向上对齐到 64 像素，长边最多 2048。"))
            }
        }
        Section {
            Heading(Icons.Rounded.ZoomIn, localized("视图"))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ view.reset(); close() }, Modifier.weight(1f)) { Text(localized("适应屏幕")) }
                OutlinedButton({ view.reset(actual = true); close() }, Modifier.weight(1f)) { Text(localized("实际大小")) }
            }
            OutlinedButton({ close(); export(false) }, Modifier.fillMaxWidth()) { Text(localized("导出画布 PNG")) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RedrawMaskSheet(
    state: RedrawState, doc: RedrawFrame, export: (Boolean) -> Unit, close: () -> Unit
) {
    val mask = doc.mask
    fun update(next: RedrawMask) {
        state.commit(doc.copy(mask = next))
        state.overlay = true
        close()
    }
    Sheet(localized("遮罩工具"), close) {
        Section {
            Heading(Icons.Rounded.Layers, localized("显示"))
            Toggle(localized("仅显示遮罩"), state.maskOnly) { state.maskOnly = it }
            if (!state.maskOnly) {
                Toggle(localized("显示遮罩"), state.overlay) { state.overlay = it }
                if (state.overlay) Slide(localized("不透明度（%）"), state.opacity, 10..100) { state.opacity = it }
            }
            Toggle(localized("移动时锁定水平或垂直方向"), state.axisLock) { state.axisLock = it }
            Hint(localized("显示选项不会改变发送内容。白色或彩色区域会重绘，提交时遮罩按 8 × 8 像素网格采样。"))
        }
        Section {
            Heading(Icons.Rounded.Brush, localized("编辑遮罩"))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton({ update(mask.invert()) }) { Text(localized("反选")) }
                FilledTonalButton({ update(mask.expand()) }, enabled = !mask.empty) { Text(localized("扩张 1 px")) }
                FilledTonalButton({ update(mask.shrink()) }, enabled = !mask.empty) { Text(localized("收缩 1 px")) }
                FilledTonalButton({
                    update(mask.fillMargins(doc.x, doc.y, doc.image.width, doc.image.height))
                }) { Text(localized("填充空白区域")) }
                FilledTonalButton({ update(RedrawMask(doc.size).invert()) }) { Text(localized("全选")) }
                OutlinedButton({ update(RedrawMask(doc.size)) }, enabled = !mask.empty) { Text(localized("清空遮罩")) }
            }
            Hint(localized("扩图时先移动底图或调大画布，再填充空白区域。当前底图边界外的像素将加入遮罩。"))
            OutlinedButton({ close(); export(true) }, Modifier.fillMaxWidth(), enabled = mask.hasRequestPixels) {
                Text(localized("导出黑白遮罩 PNG"))
            }
        }
    }
}

@Composable
private fun EnhanceSettings(state: RedrawState, source: SrSize, v5: Boolean) {
    val usable = EnhanceScale.entries.filter { it.available(source, v5) }
    if (usable.isEmpty()) {
        Text(localized("增强输入上限为 3,145,728 像素。请先缩小底图。"), color = colors.error)
        return
    }
    fun label(scale: EnhanceScale) = "${scale.title}  ·  ${scale.output(source)}"
    val active = EnhanceScale.preferred(source, v5, state.amount)
    Choice(localized("增强倍率"), label(active), usable.map(::label)) { name -> state.amount = usable.first { label(it) == name } }
    if (active == EnhanceScale.MAX) Hint(localized("V5 将在 2× 和 3,145,728 像素的范围内自动放大。"))
    Toggle(localized("分别设置强度和噪声"), state.individual) { on ->
        if (on) {
            val (strength, noise) = enhanceValues(state.magnitude)
            state.enhanceStrength = strength
            state.enhanceNoise = noise
        }
        state.individual = on
    }
    if (state.individual) {
        Slide(localized("增强强度"), state.enhanceStrength, 1..99, 100) { state.enhanceStrength = it }
        Slide(localized("噪声"), state.enhanceNoise, 0..99, 100) { state.enhanceNoise = it }
    } else {
        Slide(localized("增强等级"), state.magnitude, 1..5) { state.magnitude = it }
        val (strength, noise) = enhanceValues(state.magnitude)
        Hint("强度 ${strength / 100.0} · 噪声 ${noise / 100.0}")
    }
    Hint(localized("增强使用完整底图和当前模型，忽略画布裁剪与遮罩。可能消耗额外点数。"))
}

@Composable
internal fun RedrawParameters(vm: Studio, doc: RedrawFrame, close: () -> Unit) {
    val state = vm.redraw
    val mode = state.mode
    val o = state.settings(vm.options)
    val allowed = if (mode == RedrawMode.MASK) infillModels else models
    var expanded by rememberSaveable { mutableStateOf(false) }
    fun finish() { state.saveSettings(); close() }
    fun set(value: Options) = state.changeSettings(value)
    Sheet("${mode.title}参数", ::finish) {
        Section {
            Heading(Icons.Rounded.Tune, localized("生成配置")) {
                TextButton({ set(vm.options); state.changePrompt(null) }) { Text(localized("沿用生成页")) }
            }
            Choice(localized("模型"), o.model.removePrefix("nai-diffusion-"), allowed.map { it.removePrefix("nai-diffusion-") }) {
                set(o.withModel("nai-diffusion-$it"))
            }
            when (mode) {
                RedrawMode.MASK -> {
                    if (o.v3) Hint(localized("V3 局部重绘使用固定强度 1.0，噪声为 0。"))
                    else {
                        Slide(localized("重绘强度"), state.maskStrength, 0..100, 100) { state.maskStrength = it }
                        Slide(localized("噪声"), state.maskNoise, 0..100, 100) { state.maskNoise = it }
                    }
                    if (o.v5 && o.activeRefs.isNotEmpty()) Hint(localized("V5 局部重绘不会发送精确参考图。可切换到 V4.5。"))
                }
                RedrawMode.DENOISE -> {
                    Slide(localized("降噪强度"), state.denoiseStrength, 0..100, 100) { state.denoiseStrength = it }
                    Slide(localized("噪声"), state.denoiseNoise, 0..100, 100) { state.denoiseNoise = it }
                    Hint(localized("整图降噪处理整个画布，保留遮罩供下次局部重绘使用。"))
                }
                RedrawMode.ENHANCE -> EnhanceSettings(state, doc.originalSize, o.v5)
            }
            Seed(o, ::set)
            TextButton({ expanded = !expanded }, Modifier.fillMaxWidth()) {
                Text("高级参数 · ${o.steps} 步 · CFG ${o.scale / 10.0}", Modifier.weight(1f))
                Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
            }
            if (expanded) {
                val maxSteps = if (vm.protection.enabled && vm.protection.steps) 28 else 50
                Slide(localized("步数"), o.steps, 1..maxSteps) { set(o.copy(steps = it)) }
                Choice(localized("采样器"), o.sampler, o.samplers) { set(o.copy(sampler = it)) }
                Choice(localized("调度器"), o.schedule, schedules) { set(o.copy(schedule = it)) }
                Slide(localized("CFG 缩放"), o.scale, 0..100, 10) { set(o.copy(scale = it)) }
                Slide(localized("CFG 再缩放"), o.rescale, 0..100, 100) { set(o.copy(rescale = it)) }
                Toggle(localized("添加质量词"), o.quality) { set(o.copy(quality = it)) }
                Choice(localized("负面质量词"), negativeModes[o.uc], negativeModes) { set(o.copy(uc = negativeModes.indexOf(it))) }
                if (o.v5) {
                    Toggle(localized("允许透明背景"), o.transparent) { set(o.copy(transparent = it)) }
                    Toggle(localized("直线 Alpha 遮罩"), o.straight) { set(o.copy(straight = it)) }
                }
                Toggle(localized("多样化 (Variety+)"), o.variety) { set(o.copy(variety = it)) }
            }
        }
        Section {
            Heading(Icons.AutoMirrored.Rounded.Notes, localized("提示词")) {
                if (doc.source != null) TextButton({ state.importParameters(vm.options) }, enabled = !state.busy) {
                    Text(localized("导入底图参数"))
                }
            }
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (state.error.isNotEmpty()) Text(state.error, color = colors.error)
            if (state.notice.isNotEmpty()) Hint(state.notice)
            Toggle(localized("本次单独编辑提示词"), state.ownPrompt) {
                state.changePrompt(if (it) o else null)
            }
            if (state.ownPrompt) {
                OutlinedTextField(o.stylePrompt, { state.changePrompt(o.copy(stylePrompt = it)) },
                    Modifier.fillMaxWidth(), shape = fieldShape, label = { Text(localized("风格提示词")) }, maxLines = 4)
                OutlinedTextField(o.positive, { state.changePrompt(o.copy(positive = it)) },
                    Modifier.fillMaxWidth(), shape = fieldShape, label = { Text(localized("正面提示词")) }, minLines = 2, maxLines = 8)
                OutlinedTextField(o.negative, { state.changePrompt(o.copy(negative = it)) },
                    Modifier.fillMaxWidth(), shape = fieldShape, label = { Text(localized("负面提示词")) }, maxLines = 6)
                Hint(localized("只用于当前底图。生成页草稿保持不变。"))
            } else {
                Hint(localized("沿用生成页正面、负面、风格和角色。"))
                if (o.positive.isNotBlank()) Text(o.positive, maxLines = 3, fontWeight = FontWeight.Medium)
            }
            val refs = if (mode == RedrawMode.MASK && o.v5) 0 else o.activeRefs.size
            Hint("${o.activeRoles.size} 个角色 · $refs 张精确参考图")
        }
        Button(::finish, Modifier.fillMaxWidth(), enabled = !state.busy) { Text(localized("完成")) }
    }
}
