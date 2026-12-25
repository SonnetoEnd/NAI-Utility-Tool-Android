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

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import kotlin.math.roundToInt

private fun <T> List<T>.replace(index: Int, value: T?) = toMutableList().apply {
    if (value == null) removeAt(index) else set(index, value)
}.toList()

@Composable fun Prompts(vm: Studio) {
    val o = vm.options
    var neg by rememberSaveable { mutableStateOf(false) }
    var roleIndex by rememberSaveable { mutableIntStateOf(-1) }
    var refIndex by rememberSaveable { mutableIntStateOf(-1) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var editStyle by rememberSaveable { mutableStateOf(false) }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    if (editing) EditMenu(vm, neg, close = { editing = false },
        receivers = mapOf(Destination.UPSCALE to { record ->
            vm.upscale.open(vm.library.image(record))
        }))
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), vm::addReferences)
    Section {
        Choice("模型", o.model, models) { vm.update(o.withModel(it)) }
        vm.activeStyle?.let { source ->
            if (editStyle) RandomStyleSheet(vm, source, neg) { editStyle = false }
            Surface(shape = fieldShape, color = colors.secondaryContainer) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).clickable { focus.clearFocus(); editStyle = true }
                        .heightIn(min = 48.dp).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Shuffle, null, Modifier.size(18.dp))
                        Text(vm.styleSummary.orEmpty(), Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelLarge)
                    }
                    IconButton(vm::disableStyle) { Icon(Icons.Rounded.Close, "关闭持续抽卡", Modifier.size(20.dp)) }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.weight(1f).clip(RoundedCornerShape(50)).background(colors.surfaceContainerHigh).padding(4.dp)) {
                listOf("正面提示词", "负面提示词").forEachIndexed { i, label ->
                    val active = neg == (i == 1)
                    Surface(onClick = { neg = i == 1 }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(50),
                        color = if (active) colors.primaryContainer else Color.Transparent) {
                        Row(Modifier.height(40.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                            if (active) Icon(Icons.Rounded.Check, null, Modifier.size(17.dp))
                            Text(label, modifier = Modifier.padding(start = 4.dp), fontSize = 14.sp, color = if (active) colors.onPrimaryContainer else colors.onSurfaceVariant,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
                        }
                    }
                }
            }
            FilledTonalIconButton({ focus.clearFocus(); editing = true }, Modifier.size(48.dp), shape = fieldShape) {
                Icon(Icons.Rounded.EditNote, "编辑", Modifier.size(25.dp))
            }
        }
        key(neg) {
            OutlinedTextField(if (neg) o.negative else o.positive,
                { vm.update(if (neg) o.copy(negative = it) else o.copy(positive = it)) },
                Modifier.fillMaxWidth(), placeholder = { Text(if (neg) "输入不希望出现的内容…" else "输入正面提示词…", fontSize = 15.sp) },
                minLines = 4, maxLines = 10, shape = fieldShape,
                colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = colors.outlineVariant))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            @Composable fun RowScope.Action(icon: ImageVector, title: String, enabled: Boolean, click: () -> Unit) {
                OutlinedButton(click, Modifier.weight(1f).heightIn(min = 46.dp), enabled, shape = fieldShape,
                    contentPadding = PaddingValues(4.dp)) {
                    Icon(icon, null, Modifier.size(18.dp))
                    Text(title, modifier = Modifier.padding(start = 6.dp), fontSize = 14.sp)
                }
            }
            Action(Icons.Rounded.PersonAddAlt, "添加角色", o.roles.size < o.maxRoles) {
                roleIndex = o.roles.size
                vm.update(o.copy(roles = o.roles + Role()))
            }
            Action(Icons.Rounded.AddPhotoAlternate, "精确参考", !vm.importing && (o.v5 || o.v45) && o.refs.size < 16) {
                picker.launch(arrayOf("image/*"))
            }
        }
        if (!o.v45 && !o.v5) Hint(if (o.v3) "V3 不支持角色和精确参考。" else "精确参考仅在 V4.5 和 V5 可用。")
        if (o.activeRoles.size > o.maxRoles) Hint("当前模型最多支持 ${o.maxRoles} 个角色，请暂停多余角色后再生成。")
        if (o.refs.any { it.enabled && it !in o.activeRefs })
            Hint("不兼容的项目已暂停。切回支持的模型后可继续使用。")
        o.roles.forEachIndexed { i, r ->
            ItemRow("角色 ${i + 1}", r.positive.ifBlank { "点击编辑提示词和位置" }, r.enabled && !o.v3,
                { roleIndex = i }, { vm.update(o.copy(roles = o.roles.replace(i, null))) }) {
                Icon(Icons.Rounded.PersonOutline, null, tint = colors.primary)
            }
        }
        o.refs.forEachIndexed { i, r ->
            ItemRow("参考 ${i + 1} · " + refTypes[r.type], "强度 ${r.strengthFor(o.v5) / 100.0}",
                r in o.activeRefs, { refIndex = i }, { vm.update(o.copy(refs = o.refs.replace(i, null))) }) {
                AsyncImage(vm.library.source(r), null, Modifier.size(48.dp).clip(RoundedCornerShape(9.dp)), contentScale = ContentScale.Crop)
            }
        }
    }
    o.roles.getOrNull(roleIndex)?.let { role ->
        fun change(value: Role) = vm.update(o.copy(roles = o.roles.replace(roleIndex, value)))
        Sheet("角色 ${roleIndex + 1}", { roleIndex = -1 }) {
            Toggle("启用角色", role.enabled) { change(role.copy(enabled = it)) }
            OutlinedTextField(role.positive, { change(role.copy(positive = it)) }, Modifier.fillMaxWidth(),
                label = { Text("角色正面提示词") }, minLines = 3, shape = fieldShape)
            OutlinedTextField(role.negative, { change(role.copy(negative = it)) }, Modifier.fillMaxWidth(),
                label = { Text("角色负面提示词") }, minLines = 2, shape = fieldShape)
            Toggle("指定位置", role.custom) { change(role.copy(custom = it)) }
            if (role.custom) {
                Hint("点击画布设定中心点    X ${role.x}%   Y ${role.y}%")
                val grid = colors.outlineVariant
                val dot = colors.primary
                val move by rememberUpdatedState<(Int,Int) -> Unit> { x, y -> change(role.copy(x = x, y = y)) }
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Canvas(Modifier.sizeIn(maxHeight = 235.dp).aspectRatio(o.width.toFloat() / o.height)
                        .background(colors.surfaceContainerHigh).pointerInput(Unit) {
                            detectTapGestures { move((100 * it.x / size.width).roundToInt(), (100 * it.y / size.height).roundToInt()) }
                        }) {
                        for (i in 1..4) {
                            val x = size.width * i / 5
                            val y = size.height * i / 5
                            drawLine(grid, Offset(x,0f), Offset(x,size.height))
                            drawLine(grid, Offset(0f,y), Offset(size.width,y))
                        }
                        drawCircle(dot, 8.dp.toPx(), Offset(size.width * role.x / 100, size.height * role.y / 100))
                    }
                }
            }
            Button({ roleIndex = -1 }, Modifier.fillMaxWidth()) { Text("完成") }
        }
    }
    o.refs.getOrNull(refIndex)?.let { r ->
        fun change(value: Reference) = vm.update(o.copy(refs = o.refs.replace(refIndex, value)))
        Sheet("精确参考 ${refIndex + 1}", { refIndex = -1 }) {
            AsyncImage(vm.library.source(r), "参考图", Modifier.fillMaxWidth().height(180.dp).clip(fieldShape))
            Toggle("启用参考", r.enabled) { change(r.copy(enabled = it)) }
            Choice("参考类型", refTypes[r.type], refTypes.take(if (o.v5) 4 else 3)) {
                val id = refTypes.indexOf(it)
                change(r.copy(type = id, sameOutfit = id == 0))
            }
            val max = if (o.v5) 500 else 100
            Slide("强度", r.strengthFor(o.v5), 0..max, 100) {
                change(if (o.v5) r.copy(strength = it) else r.copy(v45Strength = it))
            }
            if (o.v5 && r.type < 2) Toggle("优先相同服装", r.sameOutfit) { change(r.copy(sameOutfit = it)) }
            if (o.v45) Slide("保真度", r.fidelity, 0..100, 100) { change(r.copy(fidelity = it)) }
            Hint("生成时会将启用的参考图发送给 NovelAI。每张预计额外消耗 5 Anlas。")
            Button({ refIndex = -1 }, Modifier.fillMaxWidth()) { Text("完成") }
        }
    }
}

@Composable private fun ItemRow(title: String, subtitle: String, on: Boolean, edit: () -> Unit,
                               remove: () -> Unit, leading: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(fieldShape).background(colors.surfaceContainerHigh).clickable(onClick = edit)
        .padding(start = 12.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        leading()
        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            Text(title + if (on) "" else " · 暂停", fontWeight = FontWeight.Medium, fontSize = 14.sp)
            Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariant, fontSize = 12.sp)
        }
        IconButton(remove) { Icon(Icons.Rounded.Close, "移除$title", Modifier.size(19.dp)) }
    }
}
