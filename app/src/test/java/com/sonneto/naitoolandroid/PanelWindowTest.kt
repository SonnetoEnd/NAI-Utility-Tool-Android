package com.sonneto.naitoolandroid

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.view.KeyEvent
import android.view.WindowManager.LayoutParams
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.core.graphics.Insets
import androidx.core.view.DisplayCutoutCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [28, 34, 35], qualifiers = "zh-rCN-w393dp-h852dp-normal-long-notround-night-xxhdpi")
class PanelWindowTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun blackBackgroundCoversTopCameraStrip() = checkPanel(landscape = false)

    @Test
    @Config(sdk = [35], qualifiers = "zh-rCN-w852dp-h393dp-normal-long-notround-land-night-xxhdpi")
    fun blackBackgroundCoversSideCameraStrip() = checkPanel(landscape = true)

    private fun checkPanel(landscape: Boolean) = with(compose) {
        // Robolectric on Android 9 doesn't auto-grant the app's own signature permission.
        if (Build.VERSION.SDK_INT < 33) {
            shadowOf(activity.application).grantPermissions("${activity.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        }
        val vm = Studio(activity.application)
        vm.preferences.protectShade(false)
        val open = mutableStateOf(true)
        setContent { StudioTheme { if (open.value) PanelDialog(vm, PanelRequest(null)) { open.value = false } } }
        val counter = onNodeWithText("1/100").assertIsDisplayed()
        val dialog = ShadowDialog.getLatestDialog() as ComponentDialog
        val window = checkNotNull(dialog.window)
        val decor = window.decorView
        val attrs = window.attributes
        assertEquals(activity.window.decorView.width, decor.width)
        assertEquals(activity.window.decorView.height, decor.height)
        assertEquals(landscape, decor.width > decor.height)
        assertEquals(LayoutParams.MATCH_PARENT, attrs.width)
        assertEquals(LayoutParams.MATCH_PARENT, attrs.height)
        assertFalse(window.isFloating)
        assertTrue(attrs.flags and LayoutParams.FLAG_SECURE != 0)
        assertTrue(attrs.flags and LayoutParams.FLAG_KEEP_SCREEN_ON != 0)
        assertEquals(0.025f, attrs.screenBrightness, 0f)
        if (Build.VERSION.SDK_INT >= 30) {
            assertEquals(LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS, attrs.layoutInDisplayCutoutMode)
            assertEquals(0, attrs.fitInsetsTypes)
        } else {
            assertEquals(LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES, attrs.layoutInDisplayCutoutMode)
        }

        val strip = 120
        if (Build.VERSION.SDK_INT >= 30) {
            fun position() = counter.fetchSemanticsNode().boundsInRoot.let { if (landscape) it.left else it.top }
            val before = position()
            val center = minOf(decor.width, decor.height) / 2
            val safe = if (landscape) Rect(strip, 0, 0, 0) else Rect(0, strip, 0, 0)
            val camera = if (landscape) Rect(12, center - 42, 96, center + 42)
                else Rect(center - 42, 12, center + 42, 96)
            val insets = WindowInsetsCompat.Builder().setDisplayCutout(DisplayCutoutCompat(safe, listOf(camera)))
                .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(safe)).build()
            runOnIdle { ViewCompat.dispatchApplyWindowInsets(decor, insets) }
            waitForIdle()
            assertTrue("Text should move away from the cutout", position() > before)
        }
        runOnIdle {
            val image = Bitmap.createBitmap(if (landscape) strip else decor.width,
                if (landscape) decor.height else strip, Bitmap.Config.ARGB_8888)
            image.eraseColor(Color.MAGENTA)
            decor.draw(Canvas(image))
            val pixels = IntArray(image.width * image.height)
            image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
            assertTrue(pixels.all { it == Color.BLACK })
            if (landscape) {
                dialog.onBackPressedDispatcher.onBackPressed()
            } else {
                dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP))
                dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_UP))
            }
        }
        waitForIdle()
        assertFalse(open.value)
        assertFalse(dialog.isShowing)
        assertFalse(vm.dimPanelVisible)
    }
}
