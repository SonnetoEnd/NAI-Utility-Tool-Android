package com.sonneto.naitoolandroid

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable internal fun NetworkSheet(vm: Studio, close: () -> Unit) {
    val config = vm.network
    val scope = rememberCoroutineScope()
    var custom by remember { mutableStateOf(config.custom) }
    var url by remember { mutableStateOf(config.base) }
    var key by remember { mutableStateOf("") }
    var port by remember { mutableStateOf(config.proxy.takeIf { it > 0 }?.toString().orEmpty()) }
    var confirm by remember { mutableStateOf(false) }
    val editable = vm.ready && !vm.working && !vm.checking && !config.loading
    fun run(test: Boolean) {
        if (!editable) return
        scope.launch {
            config.configure(custom, url, key, if (port.isBlank()) 0 else port.toIntOrNull() ?: -1, test)
            if (!test) key = ""
        }
    }
    Sheet(localized("网络与日志"), { if (!config.loading) close() }) {
        Section {
            Heading(Icons.Rounded.Language, localized("生图服务"))
            PairControl(localized("NovelAI 官方"), localized("自定义 HTTPS"), custom) { if (editable) custom = it }
            if (custom) {
                OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), singleLine = true, enabled = editable,
                    label = { Text(localized("HTTPS 基础地址")) }, placeholder = { Text("https://example.org") })
                OutlinedTextField(key,{ key = it },Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(localized("自定义接口专用密钥")) },enabled = editable,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                Hint(localized("提示词、参考图和重绘底图会发送到此地址。请仅使用可信服务及独立密钥，官方账号密钥不会转发。"))
                Hint(localized("自定义接口须兼容 /ai/generate-image。相同地址可留空沿用专用密钥。自定义计费与额度未知，辅助生成和预编码仅限官方。"))
            } else if (config.custom) Hint(localized("切回官方接口将移除已保存的自定义地址及密钥。"))
            OutlinedTextField(port,{ if (it.length <= 5 && it.all(Char::isDigit)) port = it },
                Modifier.fillMaxWidth(), enabled = editable, singleLine = true,
                label = { Text(localized("本机 HTTP 代理端口")) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            Hint(localized("填写端口后通过 127.0.0.1 连接。留空或 0 使用系统网络。连接测试只发送不带密钥的 HEAD 请求。"))
            if (config.status.isNotEmpty()) Text(config.status)
            if (config.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ run(true) },Modifier.weight(1f),enabled = editable) { Text(localized("测试连接")) }
                Button({ if (custom || config.custom) confirm = true else run(false) },
                    Modifier.weight(1f), enabled = editable) { Text(localized("保存设置")) }
            }
        }
        val log = config.log
        Section {
            Heading(Icons.Rounded.Build, localized("开发日志"))
            Toggle(localized("记录最近 100 条请求"), log.enabled, log::enable)
            Hint(localized("仅在本机记录操作、时间、HTTP 状态和耗时。关闭后停止记录，已有日志可手动清空。"))
            if (log.entries.isNotEmpty()) {
                TextButton(log::clear) { Text(localized("清空日志")) }
                SelectionContainer { Text(log.entries.joinToString("\n"), style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
    if (confirm) AlertDialog({ confirm = false }, title = { Text(localized("确认切换生图服务？")) },
        text = { Text(if (custom) "今后的生图请求会发往 $url，按该服务规则计费。" else localized("将清除自定义密钥，恢复官方生图服务。")) },
        confirmButton = { TextButton({ confirm = false; run(false) },enabled = editable) { Text(localized("确认保存")) } },
        dismissButton = { TextButton({ confirm = false }) { Text(localized("取消")) } })
}
