package com.sonneto.naitoolandroid

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import kotlin.random.Random

// Visit all 25 regions before repeating. Jitter within each region on every visit
// so that even the labels do not land on the same pixels on the next pass.
internal fun panelPosition(slot: Int, random: Random = Random.Default): Pair<Float, Float> {
    val i = slot % 25
    fun fraction(cell: Int) = (cell + random.nextFloat()) / 5f
    return fraction((2 * i + i / 5) % 5) to fraction(2 * i % 5)
}

@Composable
internal fun DimPanel(vm: Studio, preview: Boolean) {
    var slot by remember { mutableIntStateOf(if (preview) 6 else Random.nextInt(25)) }
    var blank by remember { mutableStateOf(false) }
    LaunchedEffect(preview) {
        while (true) {
            delay(if (preview) 2300L else 28000L)
            blank = true
            delay(if (preview) 400L else 2000L)
            slot = (slot + 1) % 25
            blank = false
        }
    }
    if (blank) return
    val (x, y) = remember(slot) { panelPosition(slot) }
    val quota = vm.quota
    val batch = vm.autoProgress
    val sr = vm.upscale
    val status = when {
        preview -> "自动生成 · 试用"
        batch?.stopping == true || sr.cancelling -> "正在停止"
        batch?.upscaling != null -> "自动超分"
        batch?.retryStatus != null -> "等待重试"
        batch?.waitUntil != null -> "等待下次请求"
        batch != null -> "自动生成"
        sr.running -> if (sr.official) "官方超分" else "本地超分"
        else -> "单张生成"
    }
    val counter = when {
        preview -> AutoProgress(vm.automation.limit).counter
        batch != null -> batch.counter
        sr.running && !sr.official -> "${(sr.progress * 100).toInt().coerceIn(0, 100)}%"
        else -> "1/1"
    }
    val faint = Color(0xFF878787)
    val ink = Color(0xFFB3B3B3)
    // Measure as a single block. Reserve travel space even in landscape, split
    // screen or with large system fonts. A change in the counter never clips it.
    Layout(modifier = Modifier.fillMaxSize().displayCutoutPadding().padding(16.dp), content = {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(status, fontSize = 14.sp, color = faint)
            Text(counter, fontSize = 38.sp, lineHeight = 50.sp, fontWeight = FontWeight.Light, color = ink)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                Text("Anlas  ${quota.points.pretty()}", fontSize = 16.sp, color = ink)
                Text("V5  " + (quota.percent?.let { "$it%" } ?: "—"), fontSize = 16.sp, color = ink)
            }
            if (batch != null && !preview) {
                Spacer(Modifier.height(4.dp))
                Text("成功 ${batch.success} 张  ·  失败 ${batch.completed - batch.success} 次",
                    fontSize = 13.sp, color = faint)
            }
        }
    }) { children, constraints ->
        val block = children.single().measure(Constraints())
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val scale = minOf(1f, width * .82f / block.width, height * .75f / block.height)
        layout(width, height) {
            block.placeWithLayer(((width - block.width * scale) * x).roundToInt(),
                ((height - block.height * scale) * y).roundToInt()) {
                transformOrigin = TransformOrigin(0f, 0f)
                scaleX = scale
                scaleY = scale
            }
        }
    }
}
