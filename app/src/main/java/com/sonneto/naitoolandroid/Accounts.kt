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

import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.platform.LocalFocusManager
import java.time.*

@Composable private fun Meter(icon: ImageVector, label: String, value: String, fraction: Float, detail: String, accent: Color) {
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Heading(icon, label) { Text(value, fontSize = 22.sp, fontWeight = FontWeight.SemiBold) }
        LinearProgressIndicator(progress = { fraction.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().height(7.dp),
            color = accent, trackColor = colors.surfaceContainerHighest)
        Text(detail, fontSize = 14.sp)
    }
}

@Composable fun QuotaSheet(vm: Studio, close: () -> Unit, manage: () -> Unit) {
    val q = vm.quota
    val n = q.accounts.size
    Sheet(localized("额度概览"), close) {
        Section {
            Meter(Icons.Rounded.Diamond, localized("Anlas 总额"), q.points.pretty(), (q.points ?: 0L).toFloat() / (10000 * maxOf(1,n)),
                "按当前参数还能生成 ${q.anlasPictures} 张图片", colors.primary)
            Hint(if (q.cost == 0) localized("当前参数预计不扣 Anlas，V5 额度单独计算。") else "预计每张消耗 ${q.cost.pretty()} Anlas。")
            HorizontalDivider()
            Meter(Icons.Rounded.Layers, localized("V5 总额度"), q.percent.pretty() + "%", (q.percent ?: 0).toFloat() / (100 * maxOf(1,n)),
                "大约还能生成 ${q.v5Pictures.pretty()} 张图片", colors.secondary)
            Hint("已知额度 ${q.knownCount}/$n 个账号。每个账号的常规满额为 100%，单账号恢复信息请在额度管理中查看。")
        }
        if (vm.accountMessage.isNotEmpty()) Text(vm.accountMessage, color = colors.error)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(vm::refresh, Modifier.weight(1f), enabled = !vm.checking && !vm.working) {
                Icon(Icons.Rounded.Refresh,null,Modifier.size(18.dp))
                Text(if (vm.checking) localized(" 正在刷新") else localized(" 刷新"))
            }
            Button(manage, Modifier.weight(1.4f)) {
                Icon(Icons.Rounded.Diamond,null,Modifier.size(18.dp))
                Text(localized("额度管理"),Modifier.padding(start = 5.dp))
            }
        }
    }
}

@Composable fun AccountSheet(vm: Studio, close: () -> Unit) {
    var entry by remember { mutableStateOf("") }
    var remove by remember { mutableIntStateOf(-1) }
    var editing by remember { mutableIntStateOf(-1) }
    val focus = LocalFocusManager.current
    val enabled = !vm.working && !vm.checking
    Sheet(if (vm.accounts.isEmpty()) localized("接入 NovelAI") else localized("额度管理"), close) {
        if (vm.accounts.isNotEmpty()) {
            Heading(Icons.Rounded.AccountCircle, "账号 · ${vm.accounts.size}") {
                TextButton(vm::refresh, enabled = enabled) { Text(localized("刷新额度")) }
            }
            vm.accounts.forEachIndexed { i,b ->
                Section {
                    Heading(Icons.Rounded.PersonOutline, "账号 ${i+1}") {
                        Row {
                            TextButton({ editing = i; entry = "" }, enabled = enabled) { Text(localized("替换")) }
                            TextButton({ remove = i }, enabled = enabled) { Text(localized("移除")) }
                        }
                    }
                    if (b == null) Hint(localized("暂时无法读取额度")) else {
                        Text("Anlas  ${b.points.pretty()}      V5  ${b.percent.pretty()}%")
                        val tier = listOf("Paper", "Tablet", "Scroll", "Opus").getOrNull(b.tier) ?: "Tier ${b.tier}"
                        val expiry = b.expires?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate() }
                        Hint("$tier  ·  " + if (!b.active) "未激活" else if (expiry == null) "到期日未知" else "到期日 $expiry")
                        val mins = b.recoveryMinutes
                        when {
                            b.percent == 100 -> Hint(localized("V5 额度已满"))
                            (b.percent ?: 0) > 100 -> Hint(localized("V5 额度高于常规满额"))
                            mins != null -> Hint("预计 ${mins / 60} 小时 ${mins % 60} 分钟后恢复至 100%")
                        }
                    }
                }
            }
            Choice(localized("调用策略"), vm.preferences.routing.title, Routing.entries.map { it.title }) { label ->
                vm.preferences.route(Routing.entries.first { it.title == label })
            }
            Hint(localized("优先用免费账号。非 V5 免费请求轮询。付费时按 Anlas、免费 V5 按剩余百分比排序。"))
            if (editing >= 0) TextButton({ editing = -1; entry = "" }) { Text("正在替换账号 ${editing+1}，取消替换") }
        }
        OutlinedTextField(entry, { entry = it }, Modifier.fillMaxWidth(), label = { Text(localized("NovelAI API 密钥")) },
            shape = fieldShape, singleLine = true, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        Hint(localized("密钥经 Android Keystore 加密后保存在本机，仅用于请求 image.novelai.net。"))
        if (vm.accountMessage.isNotEmpty()) Text(vm.accountMessage, color = colors.error, fontSize = 14.sp)
        Button({
            focus.clearFocus()
            vm.connect(entry, editing) { entry = ""; close() }
        }, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = enabled && entry.isNotBlank()) {
            Text(if (vm.checking) localized("正在查询…") else if (editing >= 0) "验证并替换账号 ${editing+1}" else localized("验证并接入"))
        }
        val p = vm.protection
        Toggle(localized("额度保护"), p.enabled) { vm.protect(p.copy(enabled = it)) }
        if (p.enabled) {
            Toggle(localized("拦截超过 1,048,576 像素的请求"), p.dimensions) { vm.protect(p.copy(dimensions = it)) }
            Toggle(localized("拦截超过 28 步的请求"), p.steps) { vm.protect(p.copy(steps = it)) }
            Toggle(localized("拦截付费精确参考"), p.references) { vm.protect(p.copy(references = it)) }
            Toggle(localized("拦截付费氛围迁移"), p.vibe) { vm.protect(p.copy(vibe = it)) }
            Toggle(localized("拦截付费官方超分"), p.paidUpscale) { vm.protect(p.copy(paidUpscale = it)) }
            Hint(localized("仅拦截上面选中的情况，实际扣点以 NovelAI 为准。"))
        }
    }
    if (remove >= 0) AlertDialog({ remove = -1 }, title = { Text("移除账号 ${remove+1}？") },
        text = { Text(localized("将从本机移除该密钥，历史图片会保留。")) },
        confirmButton = { TextButton({ vm.remove(remove); remove = -1; editing = -1; entry = "" }) { Text(localized("移除")) } },
        dismissButton = { TextButton({ remove = -1 }) { Text(localized("取消")) } })
}
