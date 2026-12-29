package com.sonneto.naitoolandroid

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

@Composable internal fun ToolRow(icon: ImageVector, title: String, summary: String, action: () -> Unit) {
    Surface(onClick = action, shape = shape, color = colors.surfaceContainer) {
        Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Surface(shape = fieldShape, color = colors.secondaryContainer) {
                Icon(icon, null, Modifier.padding(12.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Hint(summary)
            }
            Icon(Icons.Rounded.ChevronRight, null)
        }
    }
}

@Composable internal fun QuickRunSheet(vm: Studio, close: () -> Unit, accounts: () -> Unit) {
    var count by remember { mutableIntStateOf(2) }
    val cost = vm.quota.cost
    Sheet(localized("快捷连发"), close) {
        Section {
            Slide(localized("生成张数"), count, 1..6) { count = it }
            Hint(localized("每张独立随机种子，保留草稿种子。间隔 0.5 秒，失败即停，运行中可随时停止。"))
            Hint(if (cost == null) localized("当前无法估算消耗。") else "按当前账号额度估算合计 ${cost * count} Anlas，实际扣点可能随账号和额度变化。")
            Button({
                if (!vm.hasGenerationKey) accounts() else { close(); vm.quickRun(count) }
            }, Modifier.fillMaxWidth(), enabled = !vm.working && !vm.checking && !vm.importing) {
                Text(if (!vm.hasGenerationKey) localized("接入 API") else "生成 $count 张")
            }
        }
    }
}

@Composable internal fun ExtraTools(vm: Studio, close: () -> Unit) {
    var tool by remember { mutableStateOf("") }
    ToolRow(Icons.Rounded.Brush, localized("重绘与增强"), localized("遮罩画布 · 整图降噪 · Enhance")) { close(); vm.redraw.open() }
    ToolRow(Icons.Rounded.Palette, localized("后期"), localized("效果链 · 本地预设 · 批量应用")) { close(); vm.post.open() }
    ToolRow(Icons.Rounded.AutoAwesome, localized("氛围迁移 · Vibe"), "已启用 ${vm.vibes.activeCount} 份 · 预编码与缓存管理") { tool = "vibe" }
    ToolRow(Icons.Rounded.Casino, localized("通配符词库"), "${vm.wildcards.names.size} 份词表 · 抽取、编辑与导入") { tool = "wildcards" }
    ToolRow(Icons.Rounded.SwapHoriz, localized("权重转换"), localized("经典括号、数值权重和 SD 格式")) { tool = "weights" }
    ToolRow(Icons.Rounded.Edit, localized("提示词辅助生成"), localized("使用 NovelAI 订阅扩写描述")) { tool = "assistant" }
    ChooseImage(vm, close)
    val back = { tool = "" }
    when (tool) {
        "assistant" -> PromptGeneratorSheet(vm, back)
        "vibe" -> VibeSheet(vm, back)
        "wildcards" -> WildcardSheet(vm, back)
        "weights" -> WeightConverterSheet(vm, back)
    }
}
