package com.sonneto.naitoolandroid

import android.app.KeyguardManager
import android.os.Build
import android.os.PowerManager
import android.view.KeyEvent
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager.LayoutParams
import androidx.activity.ComponentDialog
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
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.*

internal data class PanelRequest(val generationId: Long?)

// Compose 1.7's Dialog measures against screenHeightDp and writes that size back
// to the window. It can exclude the camera strip even with decor fitting disabled.
@Composable
private fun PanelWindow(close: () -> Unit, content: @Composable (Window) -> Unit) {
    val context = LocalContext.current
    val parent = rememberCompositionContext()
    val currentContent by rememberUpdatedState(content)
    val exit by rememberUpdatedState(close)
    DisposableEffect(context, parent) {
        val dialog = ComponentDialog(context, android.R.style.Theme_Material_NoActionBar)
        val window = checkNotNull(dialog.window)
        window.setBackgroundDrawableResource(android.R.color.black)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(LayoutParams.FLAG_SECURE or LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply {
            width = LayoutParams.MATCH_PARENT
            height = LayoutParams.MATCH_PARENT
            if (Build.VERSION.SDK_INT >= 30) {
                setFitInsetsTypes(0)
                layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnCancelListener { exit() }
        dialog.setContentView(ComposeView(dialog.context).apply {
            setParentCompositionContext(parent)
            setContent { currentContent(window) }
        })
        dialog.show()
        onDispose { dialog.dismiss() }
    }
}

@Composable
internal fun PanelDialog(vm: Studio, request: PanelRequest, close: () -> Unit) {
    val preview = request.generationId == null
    fun valid() = preview || (vm.working && vm.generationId == request.generationId)
    if (!valid()) {
        LaunchedEffect(Unit) { close() }
        return
    }
    val root = remember(request) { vm.preferences.rootPanel }
    val guard = remember(request) { !root && vm.preferences.shadeGuard }

    PanelWindow(close) { window ->
        val view = LocalView.current
        val app = LocalContext.current.applicationContext as NaiApp
        val power = remember { app.getSystemService(PowerManager::class.java) }
        val keyguard = remember { app.getSystemService(KeyguardManager::class.java) }
        val focus = remember { FocusRequester() }
        var dark by remember { mutableStateOf(false) }
        var unprotected by remember { mutableStateOf(false) }
        val dim = !root && (!guard || dark || unprotected)
        val exit by rememberUpdatedState(close)
        if (dim) DisposableEffect(view, window) {
            val original = window.attributes.screenBrightness
            val observer = view.viewTreeObserver
            val controller = WindowCompat.getInsetsController(window, view)
            val bars = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            val listener = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
                if (focused) controller.hide(bars) else exit()
            }
            vm.dimPanelVisible = true
            // Only the dialog owns this brightness override. Never change system settings.
            window.attributes = window.attributes.apply { screenBrightness = 0.025f }
            controller.hide(bars)
            observer.addOnWindowFocusChangeListener(listener)
            onDispose {
                vm.dimPanelVisible = false
                if (observer.isAlive) observer.removeOnWindowFocusChangeListener(listener)
                window.attributes = window.attributes.apply { screenBrightness = original }
            }
        }
        LaunchedEffect(request, root, guard) {
            focus.requestFocus()
            if (!root && !guard) return@LaunchedEffect
            val result = try {
                val link = withContext(NonCancellable) {
                    withContext(Dispatchers.IO) { if (root) app.openPanel() else app.openShadeGuard() }
                }
                PanelSession(link).run(preview, { valid() && view.isAttachedToWindow }, {
                    view.hasWindowFocus() && power.isInteractive && !keyguard.isKeyguardLocked
                }, { dark = true })
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                PanelResult.DENIED
            }
            if (guard && result != PanelResult.DONE && valid() && power.isInteractive && !keyguard.isKeyguardLocked) {
                unprotected = true
            } else {
                exit()
                if (root && result.message.isNotEmpty()) vm.notices.trySend(result.message)
            }
        }
        LaunchedEffect(dim, preview) {
            if (dim && preview) {
                delay(5000)
                exit()
            }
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
            if (dim) {
                DimPanel(vm, preview, unprotected)
            } else if (!dark) {
                Column(horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    CircularProgressIndicator()
                    Text(localized("正在申请 Root 权限…"), color = Color.White)
                    OutlinedButton(close) { Text(localized("取消"), color = Color.White) }
                }
            }
        }
    }
}
