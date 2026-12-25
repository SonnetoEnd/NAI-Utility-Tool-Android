package com.sonneto.naitoolandroid

import java.text.NumberFormat
import java.util.Locale

fun Number?.pretty() = this?.let { NumberFormat.getIntegerInstance(Locale.US).format(it) } ?: "—"

data class Protection(val enabled: Boolean = false, val dimensions: Boolean = true,
                      val steps: Boolean = true, val references: Boolean = true, val paidUpscale: Boolean = true) {
    fun check(o: Options) {
        if (!enabled) return
        require(!dimensions || o.width * o.height <= 1048576) { "额度保护已开启，请将总像素降至 1,048,576 以内" }
        require(!steps || o.steps <= 28) { "额度保护已开启，请将步数降至 28 以内" }
        require(!references || o.activeRefs.isEmpty()) { "额度保护已开启，请停用付费参考图" }
    }
}

class Quota(val accounts: List<Balance?>, val options: Options) {
    private val known = accounts.filterNotNull()
    val knownCount = known.size
    val points = known.mapNotNull { it.points }.takeIf { it.isNotEmpty() }?.sum()
    val percent = known.mapNotNull { it.percent }.takeIf { it.isNotEmpty() }?.sum()
    val v5Pictures = percent?.let { 1730L * it / 100 }
    val selected = accounts.indices.filter { i ->
        val b = accounts[i] ?: return@filter false
        (!options.v5 || !b.overdrawn && b.percent != 0) && (b.points == null || b.points >= b.cost(options))
    }.minWithOrNull(compareBy<Int> { accounts[it]!!.cost(options) }.thenByDescending {
        val b = accounts[it]!!
        if (options.v5 && b.cost(options) == 0) b.percent?.toLong() else b.points
    })
    val cost = selected?.let { accounts[it]!!.cost(options) }
        ?: if (known.isEmpty()) null else options.baseCost + options.activeRefs.size * 5
    val anlasPictures = when (cost) {
        0 -> "∞"
        null -> "—"
        else -> points?.div(cost)?.coerceAtLeast(0).pretty()
    }
}
