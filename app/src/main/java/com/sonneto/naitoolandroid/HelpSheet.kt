package com.sonneto.naitoolandroid

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp

private const val PROJECT_PAGE = "https://github.com/SonnetoEnd/NAI-Utility-Tool-Android"
private const val UPSTREAM_PAGE = "https://github.com/Aeka0/NAI-Utility-Tool/tree/Release132"
private const val SAMPLE_PROMPT = "lighthouse, rocky coast, sunset, warm light, ocean waves"

internal val helpArticles = listOf(
    "写提示词与调整权重" to "输入标签或别名后，点候选词即可补全。选中一段文字，点输入框下方的 − 或 + 调整权重。没有选区时会调整光标所在的词。V3 使用括号，较新模型使用数字权重。工具里的「权重转换」支持 SD、NAI 经典和数字格式。",
    "独立风格与随机抽卡" to "正面提示词旁的分栏图标可单独编辑风格。发送时，风格排在正面开头。点「编辑」选择随机风格或指定画师，可以只写入当前组合，也可持续抽卡，让每张图片都换一组风格。",
    "角色与参考图" to "点「添加角色」分别写正负词。开启「指定位置」后，点按或拖动网格定位。需要标注动作关系时，选中文字后点「交互」。精确参考支持更换原图、保留参数和调整顺序。使用参考图可能增加消耗。",
    "快捷提示词和通配符" to "在「编辑 → 快捷提示词」中保存简写。发送时按完整词条替换。需要随机内容时，在「工具 → 通配符词库」整理词条，再输入 __词库名__。选中文字后点「通配符」也能补上双下划线。",
    "从一句描述生成提示词" to "打开「工具 → 提示词辅助生成」，选择标签、标签加自然语言或纯自然语言。填写画面描述，生成后先检查英文结果，再复制或替换正面提示词。这个功能需要有效的 NovelAI 订阅。",
    "导入外部历史" to "打开「设置 → 扫描并导入外部历史」，选择保存目录或单个日期文件夹，扫描后按日期和文件名筛选 PNG。勾选需要的图片后点「导入所选图片」。导入会保留原文件，自动跳过图库和回收站已有的相同文件。",
    "自动化与后台进度" to "在「工具 → 自动化」设定张数和间隔，检查消耗及停止条件后启动。通知可以显示后台进度。如果锁屏后任务中断，可到系统应用详情检查省电策略。",
    "伪息屏与退出" to "点「工具 → 伪息屏」可试用 5 秒。信息屏可双击或按音量上键退出。Root 关闭面板时按音量上键恢复。退出伪息屏不会停止任务，设备在此期间仍处于解锁状态。",
    "检视与标签反推" to "打开「工具 → 检视」并选图，可读取图片中的生成参数。缺少元数据时，配置反推模型后可以在本机推测标签。反推结果可能有误，写入前请检查。",
    "重绘与氛围迁移" to "在「重绘与增强」中选择底图，按需使用遮罩或调整强度。使用 Vibe 时先设置参考信息并检查编码消耗。重绘和云端编码会把相关图片发送到服务端。",
    "后期与超分" to "在「工具 → 后期」里按顺序添加效果。像素化和实色遮挡可直接在图上移动区域。预览会缩小大图，保存时按原尺寸处理。将效果链存为预设后可以用于自动化。超分可选本地模型或官方服务。",
    "图库、备份与隐私" to "应用图库随应用卸载清除，重要图片请及时导出。设置保存目录后，新图可额外复制到所选目录。隐私模式下的图片只存于临时缓存，重启应用或清理缓存后可能丢失。"
)

internal fun matchingHelp(query: String) = helpArticles.filter { (title, body) ->
    val key = query.trim()
    key.isEmpty() || title.contains(key, ignoreCase = true) || body.contains(key, ignoreCase = true)
}

@Composable internal fun HelpSheet(vm: Studio, firstRun: Boolean, close: () -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var keyword by rememberSaveable { mutableStateOf("") }
    var expanded by rememberSaveable { mutableStateOf("") }
    val pages = listOf("快速上手", "功能指南", "关于")
    Sheet(if (firstRun) localized("欢迎使用 NAI Utility Tool") else localized("帮助与关于"), close) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            pages.forEachIndexed { i, label ->
                FilterChip(tab == i, { tab = i }, { Text(label) })
            }
        }
        when (tab) {
            0 -> {
                Section {
                    Heading(Icons.Rounded.AccountCircle, localized("1  接入 NovelAI"))
                    Text(if (vm.accounts.isEmpty()) localized("在生成页点「接入 API」，粘贴自己的 API 密钥，再点「验证并接入」。")
                        else "已接入 ${vm.accounts.size} 个账号。点生成页的额度区域可管理账号。",
                        style = MaterialTheme.typography.bodyMedium)
                    Hint(localized("密钥由 Android Keystore 保护并保存在本机。无需接入账号也可使用本地后期和超分。"))
                }
                Section {
                    Heading(Icons.Rounded.EditNote, localized("2  描述画面"))
                    Hint(localized("把英文标签写在正面提示词里，用逗号隔开。可以先试一张日落时的海岸灯塔。"))
                    Text(SAMPLE_PROMPT, style = MaterialTheme.typography.bodyMedium, color = colors.primary)
                    if (vm.options.positive.isBlank()) {
                        OutlinedButton({ vm.update(vm.options.copy(positive = SAMPLE_PROMPT)); close() },
                            Modifier.fillMaxWidth(), enabled = vm.ready && !vm.working) { Text(localized("填入示例，暂不生成")) }
                    }
                }
                Section {
                    Heading(Icons.Rounded.Image, localized("3  检查消耗再生成"))
                    Text(localized("选好模型和尺寸，确认预计消耗，再点「生成图片」。如需限制付费操作，可在账号页开启「额度保护」。"),
                        style = MaterialTheme.typography.bodyMedium)
                    Hint(localized("本应用免费。NovelAI 服务可能消耗 Anlas 或模型额度，实际扣费以服务端为准。"))
                }
                Hint(localized("以后可从「设置 → 重新查看引导」打开这份指南。"))
            }
            1 -> {
                OutlinedTextField(keyword, { keyword = it }, Modifier.fillMaxWidth(), singleLine = true,
                    shape = fieldShape, label = { Text(localized("搜索功能或关键词")) },
                    leadingIcon = { Icon(Icons.Rounded.Search, null) })
                val articles = matchingHelp(keyword)
                if (articles.isEmpty()) Hint(localized("没有匹配内容，试试「权重」「伪息屏」或「后期」。"))
                for ((title, detail) in articles) {
                    val open = expanded == title || keyword.isNotBlank()
                    Surface(shape = fieldShape, color = colors.surfaceContainer) {
                        Column(Modifier.fillMaxWidth().clickable(enabled = keyword.isBlank()) {
                            expanded = if (open) "" else title
                        }.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                if (keyword.isBlank()) Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
                            }
                            if (open) Text(detail, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
            else -> AboutTool()
        }
        Button(close, Modifier.fillMaxWidth()) { Text(if (firstRun) localized("开始使用") else localized("完成")) }
    }
}

@Composable private fun AboutTool() {
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    val version = remember(context) {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
    }
    var failed by remember { mutableStateOf(false) }
    Section {
        Heading(Icons.Rounded.Info, "NAI Utility Tool Android")
        if (!version.isNullOrBlank()) Text("Android $version", style = MaterialTheme.typography.bodyMedium)
        Hint(localized("非官方 NovelAI 客户端，基于 Aeka0 与贡献者的 Windows 版 1.3.2 移植。项目按 GPL-3.0 开源。"))
        Hint(localized("联网生成会发送提示词、必要参数和启用的参考内容。本地后期在设备上运行。请妥善保管 API 密钥。"))
    }
    Section {
        Heading(Icons.Rounded.FavoriteBorder, localized("鸣谢"))
        Hint(localized("感谢上游项目贡献者，以及 Danbooru、PixAI Labs、SmilingWolf、Real-ESRGAN 等项目和社区。"))
        for ((label, address) in listOf(
            "Android 项目主页" to PROJECT_PAGE,
            "版本记录" to "$PROJECT_PAGE/releases",
            "Windows 上游" to UPSTREAM_PAGE,
            "开源许可" to "$PROJECT_PAGE/blob/HEAD/LICENSE"
        )) {
            TextButton({
                failed = runCatching { uri.openUri(address) }.isFailure
            }, Modifier.fillMaxWidth()) {
                Text(label, Modifier.weight(1f))
                Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.size(18.dp))
            }
        }
        if (failed) Text(localized("无法打开链接，请检查浏览器设置。"), color = colors.error)
    }
}
