package dev.naistudio

import android.app.KeyguardManager
import android.os.PowerManager
import android.view.KeyEvent
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.*

internal data class PanelRequest(val generationId: Long?)

@Composable
internal fun PanelDialog(vm: Studio, request: PanelRequest, close: () -> Unit) {
    val preview = request.generationId == null
    fun valid() = preview || (vm.working && vm.generationId == request.generationId)
    if (!valid()) {
        LaunchedEffect(Unit) { close() }
        return
    }
    var confirmed by remember { mutableStateOf(false) }
    if (!confirmed) {
        AlertDialog(onDismissRequest = close,
            title = { Text(if (preview) "试用 Root 伪息屏？" else "本次生成启用伪息屏？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("仅关闭主屏面板，系统保持唤醒。手机仍处于解锁状态，请留在本页并妥善保管设备。长时间运行会增加耗电和发热。")
                    Text("按音量上键恢复显示。部分机型也支持双击屏幕。按电源键会正常锁屏，生成转入普通后台模式。")
                    Text(if (preview) "5 秒后自动恢复，不发送生成请求。" else "任务结束后自动恢复。退出伪息屏不会停止生成。")
                }
            },
            confirmButton = { Button({ confirmed = true }) { Text("请求 Root 并开启") } },
            dismissButton = { TextButton(close) { Text("取消") } })
        return
    }

    Dialog(onDismissRequest = close, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
        dismissOnClickOutside = false, securePolicy = SecureFlagPolicy.SecureOn
    )) {
        val view = LocalView.current
        val app = LocalContext.current.applicationContext as NaiApp
        val power = remember { app.getSystemService(PowerManager::class.java) }
        val keyguard = remember { app.getSystemService(KeyguardManager::class.java) }
        val focus = remember { FocusRequester() }
        var dark by remember { mutableStateOf(false) }
        DisposableEffect(view) {
            val window = (view.parent as DialogWindowProvider).window
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        }
        LaunchedEffect(Unit) {
            focus.requestFocus()
            val result = try {
                val link = withContext(NonCancellable) { withContext(Dispatchers.IO) { app.openPanel() } }
                PanelSession(link).run(preview, { valid() && view.isAttachedToWindow }, {
                    view.hasWindowFocus() && power.isInteractive && !keyguard.isKeyguardLocked
                }, { dark = true })
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                PanelResult.DENIED
            }
            close()
            if (result.message.isNotEmpty()) vm.notices.trySend(result.message)
        }
        Box(Modifier.fillMaxSize().background(Color.Black)
            .focusRequester(focus)
            .onPreviewKeyEvent {
                if (it.nativeKeyEvent.keyCode != KeyEvent.KEYCODE_VOLUME_UP) false
                else {
                    if (it.nativeKeyEvent.action == KeyEvent.ACTION_UP) close()
                    true
                }
            }.focusable()
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { close() }) },
            contentAlignment = Alignment.Center) {
            if (!dark) {
                Column(horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    CircularProgressIndicator()
                    Text("正在申请 Root 权限…", color = Color.White)
                    OutlinedButton(close) { Text("取消", color = Color.White) }
                }
            }
        }
    }
}
