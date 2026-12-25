package com.sonneto.naitoolandroid

import android.app.KeyguardManager
import android.os.PowerManager
import android.view.KeyEvent
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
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
    var confirmed by remember(request) { mutableStateOf(false) }
    var root by remember(request) { mutableStateOf(false) }
    if (!confirmed) {
        AlertDialog(onDismissRequest = close,
            title = { Text(if (preview) "试用伪息屏" else "开启伪息屏") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.selectableGroup()) {
                        for (useRoot in listOf(false, true)) {
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .selectable(root == useRoot, role = Role.RadioButton) { root = useRoot },
                                verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(root == useRoot, onClick = null)
                                Spacer(Modifier.width(12.dp))
                                Text(if (useRoot) "Root 关闭面板" else "低亮度信息屏")
                            }
                        }
                    }
                    Text(if (root) "关闭主屏面板后不显示进度。按音量上键恢复，部分机型也支持双击屏幕。"
                        else "黑底显示额度和进度，每 30 秒换位，期间全黑 2 秒，降低烧屏风险。无需 Root。双击屏幕或按音量上键退出。")
                    Text("设备仍处于解锁状态，请留在本页。按电源键可正常锁屏。")
                    Hint(if (preview) "试用 5 秒，不发送生成请求。" else "任务结束后自动退出。提前退出不会停止任务。")
                }
            },
            confirmButton = { Button({ confirmed = true }) { Text(if (root) "请求 Root 并开启" else "开启信息屏") } },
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
        val exit by rememberUpdatedState(close)
        DisposableEffect(view, root) {
            val window = (view.parent as DialogWindowProvider).window
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            val original = window.attributes.screenBrightness
            val observer = view.viewTreeObserver
            val listener = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
                if (!focused) exit()
            }
            if (!root) {
                // Only the dialog owns this brightness override. Never change system settings.
                window.attributes = window.attributes.apply { screenBrightness = 0.025f }
                WindowCompat.getInsetsController(window, view).apply {
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    hide(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
                }
                observer.addOnWindowFocusChangeListener(listener)
            }
            onDispose {
                if (!root) {
                    if (observer.isAlive) observer.removeOnWindowFocusChangeListener(listener)
                    window.attributes = window.attributes.apply { screenBrightness = original }
                }
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
        LaunchedEffect(request, root) {
            focus.requestFocus()
            if (!root) {
                if (preview) {
                    delay(5000)
                    exit()
                }
                return@LaunchedEffect
            }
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
            if (!root) {
                DimPanel(vm, preview)
            } else if (!dark) {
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
