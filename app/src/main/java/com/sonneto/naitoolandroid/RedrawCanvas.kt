package com.sonneto.naitoolandroid

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas as NativeCanvas
import android.graphics.Color as NativeColor
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import java.nio.ByteBuffer
import kotlin.math.*

internal class RedrawViewport(val size: SrSize) {
    var window by mutableStateOf(IntSize.Zero)
    var zoom by mutableFloatStateOf(1f)
    var offset by mutableStateOf(Offset.Zero)
    private val fit get() = min(window.width.toFloat() / size.width, window.height.toFloat() / size.height)
        .coerceAtLeast(.001f)
    val scale get() = zoom * fit
    private val center get() = Offset(window.width / 2f, window.height / 2f)
    val origin get() = center + offset - Offset(size.width / 2f, size.height / 2f) * scale
    fun point(position: Offset) = (position - origin) / scale
    fun reset(actual: Boolean = false) {
        zoom = if (actual) 1f / fit else 1f
        offset = Offset.Zero
    }
    fun move(pan: Offset, factor: Float = 1f, anchor: Offset = center) {
        val target = (zoom * factor).coerceIn(.25f, max(24f, 1f / fit))
        val adjusted = anchor - center
        val next = (offset - adjusted) * (target / zoom) + adjusted + pan
        zoom = target
        val x = (size.width * scale + window.width) * .45f
        val y = (size.height * scale + window.height) * .45f
        offset = Offset(next.x.coerceIn(-x, x), next.y.coerceIn(-y, y))
    }
}

private fun RedrawState.finishStroke(doc: RedrawFrame, tool: RedrawTool, points: List<Offset>, delta: Offset) {
    if (points.isEmpty()) return
    val a = points.first()
    val b = points.last()
    val dx = delta.x.roundToInt()
    val dy = delta.y.roundToInt()
    if (tool == RedrawTool.MOVE_IMAGE) {
        if (!imageLocked) commit(doc.move(dx, dy))
        return
    }
    if (mode != RedrawMode.MASK) return
    val mask = when (tool) {
        RedrawTool.BRUSH, RedrawTool.ERASER ->
            doc.mask.stroke(points.map { it.x to it.y }, brush, erase = tool == RedrawTool.ERASER)
        RedrawTool.RECT, RedrawTool.ERASE_RECT -> doc.mask.rectangle(a.x.roundToInt(), a.y.roundToInt(),
            b.x.roundToInt(), b.y.roundToInt(), erase = tool == RedrawTool.ERASE_RECT)
        RedrawTool.MOVE_MASK -> if (dx == 0 && dy == 0) return else doc.mask.translate(dx, dy)
        else -> return
    }
    commit(doc.copy(mask = mask))
}

private fun checkerboard(): Paint {
    val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
    bitmap.density = Bitmap.DENSITY_NONE
    val canvas = NativeCanvas(bitmap)
    canvas.drawColor(0xffb1b4bd.toInt())
    val square = Paint().apply { color = 0xffd3d5db.toInt() }
    canvas.drawRect(0f, 0f, 16f, 16f, square)
    canvas.drawRect(16f, 16f, 32f, 32f, square)
    return Paint().apply { shader = BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT) }
}

@Composable
internal fun RedrawCanvas(
    state: RedrawState, doc: RedrawFrame, view: RedrawViewport, editable: Boolean, compare: Boolean, modifier: Modifier
) {
    val points = remember { mutableStateListOf<Offset>() }
    var delta by remember { mutableStateOf(Offset.Zero) }
    val checker = remember { checkerboard() }
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    val tool = if (editable) state.tool else RedrawTool.PAN
    val maskMode = state.mode == RedrawMode.MASK && !compare
    val maskOnly = maskMode && state.maskOnly
    val showMask = maskMode && (state.overlay || maskOnly)
    val enhanced = state.mode == RedrawMode.ENHANCE
    val size = view.size
    val imageX = if (enhanced) 0 else doc.x
    val imageY = if (enhanced) 0 else doc.y
    val mask = remember(doc.mask, showMask) {
        if (!showMask || doc.mask.empty) null else Bitmap.createBitmap(
            doc.size.width, doc.size.height, Bitmap.Config.ALPHA_8
        ).apply {
            density = Bitmap.DENSITY_NONE
            copyPixelsFromBuffer(ByteBuffer.wrap(doc.mask.alpha()))
        }
    }
    Canvas(modifier.onSizeChanged { view.window = it }
        .semantics { contentDescription = "重绘画布" }
        .pointerInput(view, doc, tool, state.axisLock, state.imageLocked) {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                var transform = false
                val start = view.point(down.position)
                var axis = 0
                val inside = start.x >= 0 && start.x < view.size.width && start.y >= 0 && start.y < view.size.height
                if (inside) points.add(start)
                try {
                    do {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.count { it.pressed }
                        if (pressed >= 2) {
                            if (!transform) {
                                points.clear()
                                delta = Offset.Zero
                                transform = true
                            }
                            val anchor = event.calculateCentroid(useCurrent = false)
                            if (anchor.x.isFinite() && anchor.y.isFinite()) {
                                view.move(event.calculatePan(), event.calculateZoom(), anchor)
                            }
                        } else if (!transform) {
                            val change = event.changes.first()
                            if (tool == RedrawTool.PAN || !inside) {
                                view.move(change.position - change.previousPosition)
                            } else {
                                val next = view.point(change.position)
                                val difference = next - start
                                if (axis == 0 && state.axisLock && difference.getDistance() > 3f)
                                    axis = if (abs(difference.x) >= abs(difference.y)) 1 else 2
                                delta = when (axis) {
                                    1 -> Offset(difference.x, 0f)
                                    2 -> Offset(0f, difference.y)
                                    else -> difference
                                }
                                if (next != points.lastOrNull()) points.add(next)
                            }
                        }
                        event.changes.forEach { it.consume() }
                    } while (pressed > 0)
                    if (editable && !transform && inside && tool != RedrawTool.PAN)
                        state.finishStroke(doc, tool, points, delta)
                } finally {
                    points.clear()
                    delta = Offset.Zero
                }
            }
        }) {
        drawIntoCanvas { target ->
            val canvas = target.nativeCanvas
            val w = view.size.width.toFloat()
            val h = view.size.height.toFloat()
            val left = view.origin.x
            val top = view.origin.y
            canvas.save()
            canvas.translate(left, top)
            canvas.scale(view.scale, view.scale)
            canvas.clipRect(0f, 0f, w, h)
            if (maskOnly) canvas.drawColor(NativeColor.BLACK)
            else {
                canvas.drawRect(0f, 0f, w, h, checker)
                val offset = if (tool == RedrawTool.MOVE_IMAGE && !state.imageLocked) delta else Offset.Zero
                paint.reset()
                paint.isFilterBitmap = view.scale < 1f
                canvas.drawBitmap(doc.image, imageX + offset.x, imageY + offset.y, paint)
            }
            if (mask != null) {
                paint.reset()
                paint.color = if (maskOnly) NativeColor.WHITE else NativeColor.argb(state.opacity * 255 / 100, 250, 51, 121)
                val offset = if (tool == RedrawTool.MOVE_MASK) delta else Offset.Zero
                canvas.drawBitmap(mask, offset.x, offset.y, paint)
            }
            if (points.isNotEmpty() && maskMode) {
                val a = points.first()
                val b = points.last()
                val erasing = tool == RedrawTool.ERASER || tool == RedrawTool.ERASE_RECT
                paint.reset()
                paint.isAntiAlias = true
                paint.color = when {
                    maskOnly -> if (erasing) NativeColor.BLACK else NativeColor.WHITE
                    erasing -> 0xbb4acbff.toInt()
                    else -> 0xccfa3379.toInt()
                }
                when (tool) {
                    RedrawTool.BRUSH, RedrawTool.ERASER -> {
                        paint.strokeWidth = state.brush.toFloat()
                        paint.strokeCap = Paint.Cap.ROUND
                        canvas.drawCircle(a.x, a.y, state.brush / 2f, paint)
                        for (i in 1 until points.size) {
                            val before = points[i - 1]
                            val after = points[i]
                            canvas.drawLine(before.x, before.y, after.x, after.y, paint)
                        }
                        paint.color = NativeColor.WHITE
                        paint.style = Paint.Style.STROKE
                        paint.strokeWidth = 2f / view.scale
                        canvas.drawCircle(b.x, b.y, state.brush / 2f, paint)
                    }
                    RedrawTool.RECT, RedrawTool.ERASE_RECT ->
                        canvas.drawRect(min(a.x, b.x), min(a.y, b.y), max(a.x, b.x), max(a.y, b.y), paint)
                    else -> Unit
                }
            }
            canvas.restore()
        }
    }
}
